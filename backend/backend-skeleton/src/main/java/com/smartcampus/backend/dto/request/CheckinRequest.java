package com.smartcampus.backend.dto.request;

import jakarta.validation.constraints.AssertTrue;
import lombok.Getter;
import lombok.Setter;

// FR-5.2: Quét mã QR tĩnh tại cửa phòng để check-in
@Getter @Setter
public class CheckinRequest {

    /**
     * Chuỗi JSON payload quét được từ mã QR tĩnh dán tại cửa phòng:
     * {@code {"roomId":"L.302","floor":3,"sig":"..."}}
     */
    private String qrPayload;

    /**
     * Trường tương thích ngược cho client cũ gửi key {@code qrCode}.
     */
    private String qrCode;

    public String resolveQrPayload() {
        if (qrPayload != null && !qrPayload.isBlank()) {
            return qrPayload.trim();
        }
        if (qrCode != null && !qrCode.isBlank()) {
            return qrCode.trim();
        }
        return "";
    }

    @AssertTrue(message = "Vui lòng quét mã QR tại cửa phòng.")
    public boolean isPayloadPresent() {
        return !resolveQrPayload().isEmpty();
    }
}
