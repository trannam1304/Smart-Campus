package com.smartcampus.backend.util;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.client.j2se.MatrixToImageWriter;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.InvalidKeyException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Map;

/**
 * Tiện ích ký HMAC-SHA256 và sinh ảnh mã QR tĩnh dán tại cửa phòng.
 *
 * <p>Cấu trúc payload mã QR tĩnh của mỗi phòng:
 * {@code {"roomId":"L.302","floor":3,"sig":"<hmac_sha256_hex>"}}
 */
public final class QrCodeUtil {

    private static final String HMAC_ALGORITHM = "HmacSHA256";

    private QrCodeUtil() {
    }

    /**
     * Tính chữ ký HMAC-SHA256 dạng hex chữ thường cho {@code roomId} với {@code secretKey}.
     */
    public static String hmacSha256Hex(String roomId, String secretKey) {
        if (roomId == null || secretKey == null) {
            throw new IllegalArgumentException("roomId và secretKey không được null.");
        }
        try {
            Mac mac = Mac.getInstance(HMAC_ALGORITHM);
            SecretKeySpec keySpec = new SecretKeySpec(secretKey.getBytes(StandardCharsets.UTF_8), HMAC_ALGORITHM);
            mac.init(keySpec);
            byte[] rawHmac = mac.doFinal(roomId.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder(rawHmac.length * 2);
            for (byte b : rawHmac) {
                hex.append(String.format("%02x", b));
            }
            return hex.toString();
        } catch (NoSuchAlgorithmException | InvalidKeyException ex) {
            throw new IllegalStateException("Không thể khởi tạo HMAC-SHA256", ex);
        }
    }

    /**
     * Xác thực chữ ký HMAC-SHA256 bằng phép so sánh constant-time để tránh timing attack.
     */
    public static boolean verifyRoomSignature(String roomId, String signatureHex, String secretKey) {
        if (roomId == null || roomId.isBlank() || signatureHex == null || signatureHex.isBlank() || secretKey == null) {
            return false;
        }
        String expected = hmacSha256Hex(roomId, secretKey);
        return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                signatureHex.trim().toLowerCase().getBytes(StandardCharsets.UTF_8)
        );
    }

    /**
     * Tạo chuỗi JSON payload chuẩn dán vào mã QR tĩnh của phòng.
     */
    public static String buildStaticRoomPayload(String roomCode, int floor, String secretKey) {
        String sig = hmacSha256Hex(roomCode, secretKey);
        return String.format("{\"roomId\":\"%s\",\"floor\":%d,\"sig\":\"%s\"}",
                escapeJson(roomCode), floor, sig);
    }

    /**
     * Sinh ảnh PNG mã QR từ chuỗi nội dung bằng thư viện ZXing.
     */
    public static byte[] generateQrCode(String content, int width, int height) {
        try {
            QRCodeWriter writer = new QRCodeWriter();
            Map<EncodeHintType, Object> hints = Map.of(
                    EncodeHintType.CHARACTER_SET, StandardCharsets.UTF_8.name(),
                    EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M,
                    EncodeHintType.MARGIN, 2
            );
            BitMatrix matrix = writer.encode(content, BarcodeFormat.QR_CODE, width, height, hints);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            MatrixToImageWriter.writeToStream(matrix, "PNG", out);
            return out.toByteArray();
        } catch (WriterException | IOException ex) {
            throw new IllegalStateException("Không thể sinh ảnh mã QR: " + ex.getMessage(), ex);
        }
    }

    private static String escapeJson(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
