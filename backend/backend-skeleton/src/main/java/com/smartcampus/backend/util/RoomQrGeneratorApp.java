package com.smartcampus.backend.util;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tiện ích sinh bộ ảnh mã QR tĩnh cho toàn bộ 33 phòng Tòa L (phục vụ dán cửa phòng & demo).
 * Chạy bằng: mvn compile exec:java (hoặc chạy trực tiếp main với classpath có zxing).
 */
public final class RoomQrGeneratorApp {

    private static final String DEFAULT_SECRET = "smart-campus-room-qr-secret-key-2026";

    private record RoomDef(String roomCode, int floor, String floorLabel) {
    }

    private static final List<RoomDef> ROOMS = List.of(
            new RoomDef("L.001", 0, "Tang G"),
            new RoomDef("L.002", 0, "Tang G"),
            new RoomDef("L.003", 0, "Tang G"),
            new RoomDef("L.004", 0, "Tang G"),
            new RoomDef("L.005", 0, "Tang G"),
            new RoomDef("L.101", 1, "Tang 1"),
            new RoomDef("L.102", 1, "Tang 1"),
            new RoomDef("L.103", 1, "Tang 1"),
            new RoomDef("L.104", 1, "Tang 1"),
            new RoomDef("L.105", 1, "Tang 1"),
            new RoomDef("L.106", 1, "Tang 1"),
            new RoomDef("L.201", 2, "Tang 2"),
            new RoomDef("L.202", 2, "Tang 2"),
            new RoomDef("L.203", 2, "Tang 2"),
            new RoomDef("L.204", 2, "Tang 2"),
            new RoomDef("L.301", 3, "Tang 3"),
            new RoomDef("L.302", 3, "Tang 3"),
            new RoomDef("L.303", 3, "Tang 3"),
            new RoomDef("L.304", 3, "Tang 3"),
            new RoomDef("L.305", 3, "Tang 3"),
            new RoomDef("L.306", 3, "Tang 3"),
            new RoomDef("L.401", 4, "Tang 4"),
            new RoomDef("L.402", 4, "Tang 4"),
            new RoomDef("L.403", 4, "Tang 4"),
            new RoomDef("L.404", 4, "Tang 4"),
            new RoomDef("L.405", 4, "Tang 4"),
            new RoomDef("L.406", 4, "Tang 4"),
            new RoomDef("L.501", 5, "Tang 5"),
            new RoomDef("L.502", 5, "Tang 5"),
            new RoomDef("L.503", 5, "Tang 5"),
            new RoomDef("L.504", 5, "Tang 5"),
            new RoomDef("L.505", 5, "Tang 5"),
            new RoomDef("L.506", 5, "Tang 5")
    );

    private RoomQrGeneratorApp() {
    }

    public static void main(String[] args) throws IOException {
        String outputDirArg = args.length > 0 ? args[0] : "d:\\SE_CK\\demo-qr-codes";
        String secret = args.length > 1 ? args[1] : System.getenv().getOrDefault("QR_SECRET_KEY", DEFAULT_SECRET);

        Path outputDir = Paths.get(outputDirArg).toAbsolutePath().normalize();
        Files.createDirectories(outputDir);

        StringBuilder jsonPayloads = new StringBuilder("{\n");
        Map<String, String> generated = new LinkedHashMap<>();

        for (RoomDef room : ROOMS) {
            String payload = QrCodeUtil.buildStaticRoomPayload(room.roomCode(), room.floor(), secret);
            byte[] qrBytes = QrCodeUtil.generateQrCode(payload, 380, 380);
            BufferedImage qrImage = ImageIO.read(new ByteArrayInputStream(qrBytes));

            int width = 420;
            int height = 470;
            BufferedImage canvas = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
            Graphics2D g = canvas.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);

            g.setColor(Color.WHITE);
            g.fillRect(0, 0, width, height);

            g.drawImage(qrImage, 20, 15, null);

            g.setColor(new Color(15, 23, 42));
            g.setFont(new Font("SansSerif", Font.BOLD, 22));
            String title = "PHONG " + room.roomCode() + " - " + room.floorLabel().toUpperCase();
            FontMetrics fmTitle = g.getFontMetrics();
            int titleX = (width - fmTitle.stringWidth(title)) / 2;
            g.drawString(title, titleX, 425);

            g.setColor(new Color(100, 116, 139));
            g.setFont(new Font("SansSerif", Font.PLAIN, 13));
            String subtitle = "TDTU Smart Campus - Quet de Check-in";
            FontMetrics fmSub = g.getFontMetrics();
            int subX = (width - fmSub.stringWidth(subtitle)) / 2;
            g.drawString(subtitle, subX, 450);

            g.dispose();

            Path outFile = outputDir.resolve(room.roomCode() + ".png");
            ImageIO.write(canvas, "PNG", outFile.toFile());
            generated.put(room.roomCode(), payload);
        }

        int idx = 0;
        for (Map.Entry<String, String> entry : generated.entrySet()) {
            jsonPayloads.append("  \"").append(entry.getKey()).append("\": ").append(entry.getValue());
            if (++idx < generated.size()) {
                jsonPayloads.append(",");
            }
            jsonPayloads.append("\n");
        }
        jsonPayloads.append("}\n");

        Files.writeString(outputDir.resolve("qr-payloads.json"), jsonPayloads.toString(), StandardCharsets.UTF_8);
        System.out.println("Generated " + generated.size() + " static room QR PNGs in: " + outputDir);
    }
}
