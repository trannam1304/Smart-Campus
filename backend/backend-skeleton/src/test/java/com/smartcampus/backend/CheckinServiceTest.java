package com.smartcampus.backend;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.smartcampus.backend.dto.response.CheckinResponse;
import com.smartcampus.backend.entity.Booking;
import com.smartcampus.backend.entity.Booking.BookingStatus;
import com.smartcampus.backend.entity.Room;
import com.smartcampus.backend.entity.User;
import com.smartcampus.backend.exception.ConflictException;
import com.smartcampus.backend.repository.BookingRepository;
import com.smartcampus.backend.repository.RoomRepository;
import com.smartcampus.backend.repository.UserRepository;
import com.smartcampus.backend.service.impl.CheckinServiceImpl;
import com.smartcampus.backend.util.QrCodeUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CheckinServiceTest {

    private static final String SECRET = "smart-campus-room-qr-secret-key-2026";
    private static final ZoneId TZ = ZoneId.of("Asia/Ho_Chi_Minh");

    @Mock
    private BookingRepository bookingRepository;

    @Mock
    private RoomRepository roomRepository;

    @Mock
    private UserRepository userRepository;

    @Mock
    private NamedParameterJdbcTemplate jdbc;

    private CheckinServiceImpl checkinService;

    private Room roomL302;
    private User studentUser;

    @BeforeEach
    void setUp() {
        checkinService = new CheckinServiceImpl(
                bookingRepository,
                roomRepository,
                userRepository,
                new ObjectMapper(),
                jdbc
        );
        ReflectionTestUtils.setField(checkinService, "qrSecret", SECRET);

        roomL302 = new Room();
        roomL302.setId(17L);
        roomL302.setRoomCode("L.302");
        roomL302.setCapacity(4);
        roomL302.setStatus(Room.RoomStatus.AVAILABLE);

        studentUser = new User();
        studentUser.setId(10L);
        studentUser.setEmail("52100888@student.tdtu.edu.vn");
        studentUser.setStudentCode("52100888");
        studentUser.setFullName("La Thái Thành");
    }

    @Test
    @DisplayName("[Static QR] Check-in thành công khi chữ ký HMAC hợp lệ và nằm trong cửa sổ [start-15m, start+15m]")
    void checkInSucceedsWithValidStaticRoomQr() {
        String payload = QrCodeUtil.buildStaticRoomPayload("L.302", 3, SECRET);
        LocalDateTime now = LocalDateTime.now(TZ);

        Booking booking = buildBooking(100L, BookingStatus.CONFIRMED, now.minusMinutes(5), now.plusMinutes(85));

        when(roomRepository.findByRoomCodeIgnoreCase("L.302")).thenReturn(Optional.of(roomL302));
        when(jdbc.query(anyString(), anyMap(), any(RowMapper.class))).thenReturn(List.of(3));
        when(userRepository.findByEmail(studentUser.getEmail())).thenReturn(Optional.of(studentUser));
        when(bookingRepository.findUserBookingsForRoomAndStatuses(eq(17L), eq(10L), anyList()))
                .thenReturn(List.of(booking));
        when(bookingRepository.save(any(Booking.class))).thenAnswer(inv -> inv.getArgument(0));

        CheckinResponse res = checkinService.checkIn(payload, studentUser.getEmail());

        assertEquals(100L, res.getBookingId());
        assertEquals("L.302", res.getRoomCode());
        assertEquals("IN_USE", res.getStatus());
        assertEquals("52100888", res.getStudentCode());
        assertNotNull(booking.getCheckinTime());
        verify(bookingRepository).save(booking);
    }

    @Test
    @DisplayName("[Static QR] Từ chối chuỗi mã phòng thuần hoặc mã không có chữ ký HMAC")
    void checkInRejectsPlainRoomCodeWithoutSignature() {
        assertThrows(IllegalArgumentException.class,
                () -> checkinService.checkIn("L.302", studentUser.getEmail()));

        assertThrows(IllegalArgumentException.class,
                () -> checkinService.checkIn("QR-abc123", studentUser.getEmail()));
    }

    @Test
    @DisplayName("[Static QR] Từ chối mã QR bị giả mạo chữ ký HMAC")
    void checkInRejectsForgedHmacSignature() {
        String forgedPayload = "{\"roomId\":\"L.302\",\"floor\":3,\"sig\":\"deadbeef0000\"}";

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class,
                () -> checkinService.checkIn(forgedPayload, studentUser.getEmail()));

        assertTrue(ex.getMessage().contains("Chữ ký mã QR không hợp lệ"));
        verifyNoInteractions(bookingRepository);
    }

    @Test
    @DisplayName("[Static QR] Từ chối khi sinh viên không có đơn đặt phòng hợp lệ cho phòng trên QR")
    void checkInRejectsWhenUserHasNoMatchingBooking() {
        String payload = QrCodeUtil.buildStaticRoomPayload("L.302", 3, SECRET);

        when(roomRepository.findByRoomCodeIgnoreCase("L.302")).thenReturn(Optional.of(roomL302));
        when(jdbc.query(anyString(), anyMap(), any(RowMapper.class))).thenReturn(List.of(3));
        when(userRepository.findByEmail(studentUser.getEmail())).thenReturn(Optional.of(studentUser));
        when(bookingRepository.findUserBookingsForRoomAndStatuses(eq(17L), eq(10L), anyList()))
                .thenReturn(List.of());

        assertThrows(ConflictException.class,
                () -> checkinService.checkIn(payload, studentUser.getEmail()));
    }

    @Test
    @DisplayName("[Static QR] Quét lại lần thứ hai khi đã IN_USE -> trả về ConflictException (409)")
    void checkInReturnsConflictWhenAlreadyCheckedIn() {
        String payload = QrCodeUtil.buildStaticRoomPayload("L.302", 3, SECRET);
        LocalDateTime now = LocalDateTime.now(TZ);

        Booking activeBooking = buildBooking(101L, BookingStatus.IN_USE, now.minusMinutes(10), now.plusMinutes(80));

        when(roomRepository.findByRoomCodeIgnoreCase("L.302")).thenReturn(Optional.of(roomL302));
        when(jdbc.query(anyString(), anyMap(), any(RowMapper.class))).thenReturn(List.of(3));
        when(userRepository.findByEmail(studentUser.getEmail())).thenReturn(Optional.of(studentUser));
        when(bookingRepository.findUserBookingsForRoomAndStatuses(eq(17L), eq(10L), anyList()))
                .thenReturn(List.of(activeBooking));

        ConflictException ex = assertThrows(ConflictException.class,
                () -> checkinService.checkIn(payload, studentUser.getEmail()));

        assertTrue(ex.getMessage().contains("đã check-in"));
        verify(bookingRepository, never()).save(any());
    }

    @Test
    @DisplayName("[Static QR] Xung đột Optimistic Locking khi 2 người quét cùng lúc -> trả về ConflictException (409)")
    void checkInHandlesOptimisticLockingConflict() {
        String payload = QrCodeUtil.buildStaticRoomPayload("L.302", 3, SECRET);
        LocalDateTime now = LocalDateTime.now(TZ);

        Booking booking = buildBooking(102L, BookingStatus.CONFIRMED, now.minusMinutes(2), now.plusMinutes(88));

        when(roomRepository.findByRoomCodeIgnoreCase("L.302")).thenReturn(Optional.of(roomL302));
        when(jdbc.query(anyString(), anyMap(), any(RowMapper.class))).thenReturn(List.of(3));
        when(userRepository.findByEmail(studentUser.getEmail())).thenReturn(Optional.of(studentUser));
        when(bookingRepository.findUserBookingsForRoomAndStatuses(eq(17L), eq(10L), anyList()))
                .thenReturn(List.of(booking));
        when(bookingRepository.save(any(Booking.class))).thenThrow(new OptimisticLockingFailureException("version mismatch"));

        assertThrows(ConflictException.class,
                () -> checkinService.checkIn(payload, studentUser.getEmail()));
    }

    @Test
    @DisplayName("[Static QR] Quét sớm hơn 15 phút -> từ chối check-in")
    void checkInRejectsTooEarly() {
        String payload = QrCodeUtil.buildStaticRoomPayload("L.302", 3, SECRET);
        LocalDateTime now = LocalDateTime.now(TZ);

        Booking booking = buildBooking(103L, BookingStatus.CONFIRMED, now.plusMinutes(30), now.plusMinutes(120));

        when(roomRepository.findByRoomCodeIgnoreCase("L.302")).thenReturn(Optional.of(roomL302));
        when(jdbc.query(anyString(), anyMap(), any(RowMapper.class))).thenReturn(List.of(3));
        when(userRepository.findByEmail(studentUser.getEmail())).thenReturn(Optional.of(studentUser));
        when(bookingRepository.findUserBookingsForRoomAndStatuses(eq(17L), eq(10L), anyList()))
                .thenReturn(List.of(booking));

        ConflictException ex = assertThrows(ConflictException.class,
                () -> checkinService.checkIn(payload, studentUser.getEmail()));

        assertTrue(ex.getMessage().contains("Chưa đến giờ check-in"));
    }

    @Test
    @DisplayName("[Static QR] Quét trễ hơn 15 phút -> tự động hủy CANCELLED_AUTO và từ chối")
    void checkInAutoCancelsWhenPastGracePeriod() {
        String payload = QrCodeUtil.buildStaticRoomPayload("L.302", 3, SECRET);
        LocalDateTime now = LocalDateTime.now(TZ);

        Booking booking = buildBooking(104L, BookingStatus.CONFIRMED, now.minusMinutes(20), now.plusMinutes(70));

        when(roomRepository.findByRoomCodeIgnoreCase("L.302")).thenReturn(Optional.of(roomL302));
        when(jdbc.query(anyString(), anyMap(), any(RowMapper.class))).thenReturn(List.of(3));
        when(userRepository.findByEmail(studentUser.getEmail())).thenReturn(Optional.of(studentUser));
        when(bookingRepository.findUserBookingsForRoomAndStatuses(eq(17L), eq(10L), anyList()))
                .thenReturn(List.of(booking));
        when(bookingRepository.save(any(Booking.class))).thenAnswer(inv -> inv.getArgument(0));

        ConflictException ex = assertThrows(ConflictException.class,
                () -> checkinService.checkIn(payload, studentUser.getEmail()));

        assertEquals(BookingStatus.CANCELLED_AUTO, booking.getStatus());
        assertTrue(ex.getMessage().contains("Đã quá thời hạn check-in"));
    }

    @Test
    @DisplayName("[Auto-Release] Scheduled job chuyển đơn quá 15p sang CANCELLED_AUTO và hoàn tất đơn hết giờ")
    void autoReleaseExpiredBookingsReleasesOverdue() {
        LocalDateTime now = LocalDateTime.now(TZ);
        Booking overdue = buildBooking(201L, BookingStatus.CONFIRMED, now.minusMinutes(25), now.plusMinutes(65));
        Booking finished = buildBooking(202L, BookingStatus.IN_USE, now.minusMinutes(100), now.minusMinutes(5));

        when(bookingRepository.findByStatusAndStartTimeBefore(eq(BookingStatus.CONFIRMED), any(LocalDateTime.class)))
                .thenReturn(List.of(overdue));
        when(bookingRepository.findByStatusAndEndTimeBefore(eq(BookingStatus.IN_USE), any(LocalDateTime.class)))
                .thenReturn(List.of(finished));
        when(bookingRepository.findByStatusAndStartTimeBefore(eq(BookingStatus.PENDING_APPROVAL), any(LocalDateTime.class)))
                .thenReturn(List.of());
        when(bookingRepository.save(any(Booking.class))).thenAnswer(inv -> inv.getArgument(0));

        int count = checkinService.autoReleaseExpiredBookings();

        assertEquals(2, count);
        assertEquals(BookingStatus.CANCELLED_AUTO, overdue.getStatus());
        assertEquals(BookingStatus.COMPLETED, finished.getStatus());
    }

    private Booking buildBooking(Long id, BookingStatus status, LocalDateTime start, LocalDateTime end) {
        Booking b = new Booking();
        b.setId(id);
        b.setUser(studentUser);
        b.setRoom(roomL302);
        b.setBookingDate(start.toLocalDate());
        b.setStartTime(start);
        b.setEndTime(end);
        b.setNumberOfPeople(2);
        b.setStatus(status);
        b.setVersion(0L);
        return b;
    }
}
