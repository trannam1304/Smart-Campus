package com.smartcampus.backend;

import com.smartcampus.backend.controller.BookingCheckinController;
import com.smartcampus.backend.dto.response.CheckinResponse;
import com.smartcampus.backend.exception.ConflictException;
import com.smartcampus.backend.exception.GlobalExceptionHandler;
import com.smartcampus.backend.security.JwtAuthFilter;
import com.smartcampus.backend.service.CheckinService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDateTime;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(BookingCheckinController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import(GlobalExceptionHandler.class)
class BookingCheckinControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockBean
    private CheckinService checkinService;

    @MockBean
    private JwtAuthFilter jwtAuthFilter;

    @Test
    @WithMockUser(username = "52100888@student.tdtu.edu.vn", roles = "STUDENT")
    @DisplayName("[FR-5.2] POST /api/bookings/check-in nhận qrPayload và trả về 200 OK")
    void checkInAcceptsQrPayload() throws Exception {
        String payload = "{\"roomId\":\"L.302\",\"floor\":3,\"sig\":\"abc\"}";

        CheckinResponse resp = new CheckinResponse();
        resp.setBookingId(100L);
        resp.setRoomCode("L.302");
        resp.setStatus("IN_USE");
        resp.setCheckinTime(LocalDateTime.of(2026, 11, 30, 14, 0));
        resp.setStudentCode("52100888");
        resp.setStudentName("La Thái Thành");
        resp.setMessage("Check-in thành công. Phòng đang được sử dụng.");

        when(checkinService.checkIn(eq(payload), eq("52100888@student.tdtu.edu.vn"))).thenReturn(resp);

        mockMvc.perform(post("/api/bookings/check-in")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"qrPayload\":\"{\\\"roomId\\\":\\\"L.302\\\",\\\"floor\\\":3,\\\"sig\\\":\\\"abc\\\"}\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.roomCode").value("L.302"))
                .andExpect(jsonPath("$.data.status").value("IN_USE"));
    }

    @Test
    @WithMockUser(username = "52100888@student.tdtu.edu.vn", roles = "STUDENT")
    @DisplayName("[FR-5.2] Quét lại lần 2 khi đã check-in -> trả về 409 Conflict")
    void checkInReturns409OnDuplicateScan() throws Exception {
        String payload = "{\"roomId\":\"L.302\",\"floor\":3,\"sig\":\"abc\"}";

        when(checkinService.checkIn(eq(payload), eq("52100888@student.tdtu.edu.vn")))
                .thenThrow(new ConflictException("Bạn đã check-in phòng L.302 trước đó rồi."));

        mockMvc.perform(post("/api/bookings/check-in")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"qrPayload\":\"{\\\"roomId\\\":\\\"L.302\\\",\\\"floor\\\":3,\\\"sig\\\":\\\"abc\\\"}\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(409));
    }

    @Test
    @DisplayName("[FR-5.2] Thiếu qrPayload và qrCode -> trả về 400 Bad Request")
    void checkInRejectsEmptyPayload() throws Exception {
        mockMvc.perform(post("/api/bookings/check-in")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.errorCode").value("ERR_VALIDATION"));
    }
}
