package g07.chat;

/**
 * Cấu hình tham số riêng của Nhóm 07 - BT03 (Hệ thống phòng chat nhiều phòng).
 */
public final class Config {
    private Config() {
    }

    public static final String GROUP_ID = "07";
    public static final String APP_NAME = "G07";
    public static final String GREETING = "[G07] G07";

    // Header bắt buộc cho mọi gói tin gửi đi (TCP và UDP)
    public static final String PACKET_HEADER = "G07";
    public static final String PACKET_DELIMITER = "|";
    public static final String PACKET_PREFIX = PACKET_HEADER + PACKET_DELIMITER;

    public static final int DEFAULT_TCP_PORT = 7007; // 7000 + 07
    public static final int DEFAULT_UDP_PORT = 8007; // 8000 + 07

    public static final String UDP_DISCOVERY_REQUEST = "WHERE_IS_CHAT_G07";
    public static final String UDP_DISCOVERY_RESPONSE_PREFIX = "[G07] G07";

    public static String wrapPacket(String payload) {
        return PACKET_PREFIX + (payload != null ? payload : "");
    }

    public static boolean hasValidHeader(String rawPacket) {
        return rawPacket != null && rawPacket.startsWith(PACKET_PREFIX);
    }

    public static String unwrapPacket(String rawPacket) {
        if (!hasValidHeader(rawPacket)) {
            return null;
        }
        return rawPacket.substring(PACKET_PREFIX.length());
    }

    public static final int MAX_USERS_PER_ROOM = 10;
    public static final int HISTORY_LIMIT = 10;
    public static final int AUTO_INTERVAL_MS = 50;

    // Timeout phục vụ xử lý lỗi mạng (R6)
    public static final int TCP_CONNECT_TIMEOUT_MS = 5000;
    public static final int UDP_DISCOVERY_TIMEOUT_MS = 3000;
    public static final int SERVER_READ_TIMEOUT_MS = 8000;
    public static final int SERVER_PONG_TIMEOUT_MS = 5000;
    public static final int CLIENT_READ_TIMEOUT_MS = 18000;

    // Cờ bật/tắt cơ chế đồng bộ (R2) - có thể thay đổi qua tham số dòng lệnh của Server
    public static boolean SAFE_MODE = true;
}
