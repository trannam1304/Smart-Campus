package com.smartcampus.backend.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartcampus.backend.dto.response.CheckinResponse;
import com.smartcampus.backend.entity.Booking;
import com.smartcampus.backend.entity.Booking.BookingStatus;
import com.smartcampus.backend.entity.Room;
import com.smartcampus.backend.entity.User;
import com.smartcampus.backend.exception.ConflictException;
import com.smartcampus.backend.exception.ResourceNotFoundException;
import com.smartcampus.backend.repository.BookingRepository;
import com.smartcampus.backend.repository.RoomRepository;
import com.smartcampus.backend.repository.UserRepository;
import com.smartcampus.backend.service.CheckinService;
import com.smartcampus.backend.util.QrCodeUtil;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

/**
 * Triển khai nghiệp vụ Check-in bằng mã QR tĩnh dán tại cửa phòng (FR-5.2)
 * và tự động thu hồi phòng quá hạn (FR-5.3).
 *
 * <p>Luồng xử lý xác thực Check-in (End-to-End):
 * <ol>
 *   <li>Xác thực chữ ký HMAC-SHA256 của mã QR tĩnh và danh tính sinh viên từ JWT.</li>
 *   <li>Đối chiếu đơn đặt phòng hợp lệ thỏa mãn đồng thời 4 điều kiện:
 *       (a) room_id trùng phòng trên mã QR,
 *       (b) user_id là người đặt hoặc thành viên trong nhóm,
 *       (c) status = CONFIRMED,
 *       (d) now() nằm trong cửa sổ [start_time - 15 phút, start_time + 15 phút].</li>
 *   <li>Cập nhật status = IN_USE và checkin_time = now() trong transaction với Optimistic Locking (@Version).
 *       Nếu quét lại lần thứ hai trả về 409 Conflict báo đã check-in.</li>
 *   <li>Scheduled Job (mỗi 1 phút) tự động thu hồi các đơn CONFIRMED quá 15 phút sang CANCELLED_AUTO.</li>
 * </ol>
 */
@Service
@RequiredArgsConstructor
@Transactional
public class CheckinServiceImpl implements CheckinService {

    private static final ZoneId TZ = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final int CHECKIN_WINDOW_MINUTES = 15;
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("HH:mm");

    private final BookingRepository bookingRepository;
    private final RoomRepository roomRepository;
    private final UserRepository userRepository;
    private final ObjectMapper objectMapper;
    private final NamedParameterJdbcTemplate jdbc;

    @Value("${app.qr.secret:smart-campus-room-qr-secret-key-2026}")
    private String qrSecret = "smart-campus-room-qr-secret-key-2026";

    @Override
    public CheckinResponse checkIn(String qrPayload, String userEmail) {
        if (userEmail == null || userEmail.isBlank()) {
            throw new IllegalArgumentException("Phiên đăng nhập không hợp lệ. Vui lòng đăng nhập để check-in.");
        }

        // Bước 1: Parse JSON payload và xác thực chữ ký HMAC-SHA256 của mã QR tĩnh
        ParsedRoomQr parsedQr = parseAndVerifyRoomQr(qrPayload);

        Room room = findRoomByCode(parsedQr.roomId());
        if (room.getStatus() == Room.RoomStatus.MAINTENANCE) {
            throw new ConflictException("Phòng " + room.getRoomCode() + " đang bảo trì, không thể nhận phòng.");
        }

        if (parsedQr.floor() != null) {
            Integer dbFloor = findRoomFloor(room.getId(), room.getRoomCode());
            if (dbFloor != null && !dbFloor.equals(parsedQr.floor())) {
                throw new IllegalArgumentException("Thông tin tầng trên mã QR không khớp với phòng " + room.getRoomCode() + ".");
            }
        }

        User currentUser = userRepository.findByEmail(userEmail)
                .or(() -> userRepository.findByStudentCode(userEmail))
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy tài khoản sinh viên: " + userEmail));

        // Bước 2: Đối chiếu đơn đặt phòng của người dùng (chủ phòng hoặc thành viên) tại phòng này
        LocalDateTime now = LocalDateTime.now(TZ);
        List<BookingStatus> candidateStatuses = List.of(
                BookingStatus.CONFIRMED,
                BookingStatus.IN_USE,
                BookingStatus.PENDING_APPROVAL
        );
        List<Booking> userRoomBookings = bookingRepository.findUserBookingsForRoomAndStatuses(
                room.getId(), currentUser.getId(), candidateStatuses);

        // 2.1 Kiểm tra nếu đơn đang trong khung giờ đã được check-in trước đó -> 409 Conflict
        for (Booking b : userRoomBookings) {
            if (b.getStatus() == BookingStatus.IN_USE) {
                LocalDateTime start = resolveStartDateTime(b);
                LocalDateTime end = resolveEndDateTime(b);
                LocalDateTime earliest = start.minusMinutes(CHECKIN_WINDOW_MINUTES);
                if (!now.isBefore(earliest) && !now.isAfter(end)) {
                    throw new ConflictException(
                            "Bạn đã check-in phòng " + room.getRoomCode() + " trước đó rồi.");
                }
            }
        }

        // 2.2 Tìm đơn CONFIRMED thỏa mãn cửa sổ check-in [start_time - 15m, start_time + 15m]
        Booking matchedBooking = null;
        Booking upcomingBooking = null;
        Booking expiredConfirmed = null;
        Booking pendingBooking = null;

        for (Booking b : userRoomBookings) {
            if (b.getStatus() == BookingStatus.PENDING_APPROVAL) {
                if (pendingBooking == null) {
                    pendingBooking = b;
                }
                continue;
            }
            if (b.getStatus() != BookingStatus.CONFIRMED) {
                continue;
            }

            LocalDateTime start = resolveStartDateTime(b);
            LocalDateTime end = resolveEndDateTime(b);
            LocalDateTime earliest = start.minusMinutes(CHECKIN_WINDOW_MINUTES);
            LocalDateTime latest = start.plusMinutes(CHECKIN_WINDOW_MINUTES);

            if (!now.isBefore(earliest) && !now.isAfter(latest) && !now.isAfter(end)) {
                matchedBooking = b;
                break;
            }

            if (now.isAfter(latest) && !now.isAfter(end.plusHours(12))) {
                // Đã quá 15 phút so với giờ hẹn -> đánh dấu quá hạn để tự động thu hồi
                b.setStatus(BookingStatus.CANCELLED_AUTO);
                bookingRepository.save(b);
                if (expiredConfirmed == null) {
                    expiredConfirmed = b;
                }
            } else if (now.isBefore(earliest)) {
                if (upcomingBooking == null || start.isBefore(resolveStartDateTime(upcomingBooking))) {
                    upcomingBooking = b;
                }
            }
        }

        if (matchedBooking == null) {
            if (expiredConfirmed != null) {
                LocalDateTime start = resolveStartDateTime(expiredConfirmed);
                throw new ConflictException(
                        "Đã quá thời hạn check-in (+15 phút so với giờ hẹn lúc " + start.format(TIME_FMT) +
                        "). Lượt đặt phòng " + room.getRoomCode() + " đã bị tự động hủy và trả phòng.");
            }
            if (upcomingBooking != null) {
                LocalDateTime start = resolveStartDateTime(upcomingBooking);
                LocalDateTime earliest = start.minusMinutes(CHECKIN_WINDOW_MINUTES);
                throw new ConflictException(
                        "Chưa đến giờ check-in phòng " + room.getRoomCode() + ". Bạn có thể nhận phòng từ " +
                        earliest.format(TIME_FMT) + " ngày " + start.toLocalDate() +
                        " (sớm 15 phút trước giờ bắt đầu " + start.format(TIME_FMT) + ").");
            }
            if (pendingBooking != null) {
                throw new ConflictException(
                        "Đơn đặt phòng " + room.getRoomCode() + " đang chờ Ban quản lý duyệt, chưa thể nhận phòng.");
            }
            throw new ConflictException(
                    "Bạn không có đơn đặt phòng hợp lệ (CONFIRMED) cho phòng " + room.getRoomCode() +
                    " trong khung giờ hiện tại.");
        }

        // Bước 3: Cập nhật trạng thái sang IN_USE và ghi nhận thời điểm check-in (Optimistic Locking @Version)
        matchedBooking.setStatus(BookingStatus.IN_USE);
        if (matchedBooking.getCheckinTime() == null) {
            matchedBooking.setCheckinTime(now);
        }

        try {
            matchedBooking = bookingRepository.save(matchedBooking);
        } catch (OptimisticLockingFailureException ex) {
            throw new ConflictException(
                    "Lượt đặt phòng " + room.getRoomCode() + " vừa được check-in bởi thành viên khác.");
        }

        return toResponse(matchedBooking, currentUser);
    }

    @Override
    @Transactional
    public CheckinResponse checkOut(Long bookingId) {
        Booking booking = bookingRepository.findById(bookingId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy lượt đặt với ID: " + bookingId));

        if (booking.getStatus() == BookingStatus.COMPLETED || booking.getStatus() == BookingStatus.COMPLETED_FORCE) {
            CheckinResponse res = toResponse(booking, null);
            res.setStatus(BookingStatus.COMPLETED.name());
            res.setMessage("Lượt đặt này đã được hoàn tất hoặc đã trả phòng trước đó.");
            return res;
        }

        if (booking.getStatus() == BookingStatus.CANCELLED_AUTO ||
            booking.getStatus() == BookingStatus.CANCELLED_USER ||
            booking.getStatus() == BookingStatus.CANCELLED_ADMIN) {
            CheckinResponse res = toResponse(booking, null);
            res.setMessage("Lượt đặt này đã bị hủy trước đó.");
            return res;
        }

        LocalDateTime now = LocalDateTime.now(TZ);
        booking.setStatus(BookingStatus.COMPLETED);
        if (booking.getEndTime() != null && now.isBefore(booking.getEndTime())) {
            booking.setEndTime(now);
        }
        booking = bookingRepository.save(booking);

        CheckinResponse res = toResponse(booking, null);
        res.setStatus(BookingStatus.COMPLETED.name());
        res.setMessage("Trả phòng thành công. Cảm ơn bạn đã sử dụng dịch vụ!");
        return res;
    }

    @Override
    @Transactional
    public int autoReleaseExpiredBookings() {
        LocalDateTime now = LocalDateTime.now(TZ);
        LocalDateTime checkinCutoff = now.minusMinutes(CHECKIN_WINDOW_MINUTES);

        int count = 0;

        // 1. Tự động hủy và thu hồi phòng cho các đơn CONFIRMED quá 15 phút sau giờ bắt đầu mà chưa check-in
        List<Booking> overdueConfirmed = bookingRepository.findByStatusAndStartTimeBefore(BookingStatus.CONFIRMED, checkinCutoff);
        for (Booking b : overdueConfirmed) {
            b.setStatus(BookingStatus.CANCELLED_AUTO);
            bookingRepository.save(b);
            count++;
        }

        // 2. Tự động trả phòng cho các đơn IN_USE đã hết giờ sử dụng (endTime < now)
        List<Booking> overdueInUse = bookingRepository.findByStatusAndEndTimeBefore(BookingStatus.IN_USE, now);
        for (Booking b : overdueInUse) {
            b.setStatus(BookingStatus.COMPLETED);
            bookingRepository.save(b);
            count++;
        }

        // 3. Tự động hủy các đơn PENDING_APPROVAL quá giờ bắt đầu (+15 phút) mà chưa được duyệt
        List<Booking> overduePending = bookingRepository.findByStatusAndStartTimeBefore(BookingStatus.PENDING_APPROVAL, checkinCutoff);
        for (Booking b : overduePending) {
            b.setStatus(BookingStatus.CANCELLED_AUTO);
            bookingRepository.save(b);
            count++;
        }

        return count;
    }

    private ParsedRoomQr parseAndVerifyRoomQr(String qrPayload) {
        if (qrPayload == null || qrPayload.isBlank()) {
            throw new IllegalArgumentException("Vui lòng quét mã QR tại cửa phòng.");
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(qrPayload.trim());
        } catch (Exception ex) {
            throw new IllegalArgumentException(
                    "Mã QR không hợp lệ hoặc sai định dạng. Vui lòng quét đúng mã QR tĩnh tại cửa phòng.");
        }

        if (root == null || !root.isObject()) {
            throw new IllegalArgumentException("Nội dung mã QR không đúng cấu trúc JSON hợp lệ.");
        }

        String roomId = root.hasNonNull("roomId") ? root.get("roomId").asText("").trim() : "";
        String sig = root.hasNonNull("sig") ? root.get("sig").asText("").trim() : "";
        Integer floor = (root.has("floor") && !root.get("floor").isNull() && root.get("floor").canConvertToInt())
                ? root.get("floor").asInt()
                : null;

        if (roomId.isEmpty() || sig.isEmpty()) {
            throw new IllegalArgumentException("Mã QR thiếu thông tin phòng (roomId) hoặc chữ ký xác thực (sig).");
        }

        if (!QrCodeUtil.verifyRoomSignature(roomId, sig, qrSecret)) {
            throw new IllegalArgumentException(
                    "Chữ ký mã QR không hợp lệ. Vui lòng quét mã QR chính thức do thư viện phát hành.");
        }

        return new ParsedRoomQr(roomId, floor);
    }

    private Room findRoomByCode(String roomId) {
        return roomRepository.findByRoomCodeIgnoreCase(roomId)
                .or(() -> {
                    if (roomId.contains("-")) {
                        return roomRepository.findByRoomCodeIgnoreCase(roomId.replace('-', '.'));
                    }
                    return java.util.Optional.empty();
                })
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy phòng có mã: " + roomId));
    }

    private Integer findRoomFloor(Long roomId, String roomCode) {
        try {
            List<Integer> floors = jdbc.query(
                    "SELECT f.floor_number FROM rooms r JOIN floors f ON f.floor_id = r.floor_id WHERE r.room_id = :roomId",
                    Map.of("roomId", roomId),
                    (rs, rowNum) -> rs.getInt("floor_number")
            );
            if (!floors.isEmpty()) {
                return floors.get(0);
            }
        } catch (Exception ignored) {}

        if (roomCode != null && roomCode.length() >= 3 && (roomCode.startsWith("L.") || roomCode.startsWith("L-"))) {
            try {
                return Integer.parseInt(roomCode.substring(2, 3));
            } catch (NumberFormatException ignored) {}
        }
        return null;
    }

    private LocalDateTime resolveStartDateTime(Booking b) {
        LocalDate d = b.getBookingDate() != null ? b.getBookingDate() : b.getStartTime().toLocalDate();
        return LocalDateTime.of(d, b.getStartTime().toLocalTime());
    }

    private LocalDateTime resolveEndDateTime(Booking b) {
        LocalDate d = b.getBookingDate() != null ? b.getBookingDate() : b.getEndTime().toLocalDate();
        return LocalDateTime.of(d, b.getEndTime().toLocalTime());
    }

    private CheckinResponse toResponse(Booking booking, User actor) {
        CheckinResponse res = new CheckinResponse();
        res.setBookingId(booking.getId());
        res.setRoomCode(booking.getRoom() != null ? booking.getRoom().getRoomCode() : null);
        res.setStartTime(booking.getStartTime());
        res.setEndTime(booking.getEndTime());
        res.setStatus(booking.getStatus().name());
        res.setCheckinTime(booking.getCheckinTime());
        res.setMessage("Check-in thành công. Phòng đang được sử dụng.");

        User displayUser = actor != null ? actor : booking.getUser();
        if (displayUser != null) {
            res.setStudentCode(displayUser.getStudentCode());
            res.setStudentName(displayUser.getFullName());
        }

        int totalMembers = (booking.getBookingMembers() != null && !booking.getBookingMembers().isEmpty())
                ? booking.getBookingMembers().size()
                : (booking.getNumberOfPeople() != null ? booking.getNumberOfPeople() : 1);
        res.setTotalMembers(totalMembers);
        res.setCheckedInCount(1);
        return res;
    }

    private record ParsedRoomQr(String roomId, Integer floor) {
    }
}
