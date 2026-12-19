package vn.hutech.nhom07.bt01.protocol;

import java.nio.charset.StandardCharsets;

/**
 * Các hằng số giao thức ứng dụng riêng của Nhóm 07 - Bài tập 07 (BT01).
 * Tham số bắt buộc:
 * - Cổng TCP: 6000 + 10 * 7 = 6070
 * - Cổng UDP: 6070 + 1 = 6071
 * - Mã định danh 4 byte đầu mỗi gói tin: "G071"
 * - Tỉ lệ mất gói giả lập riêng của nhóm: 5% * ((7 mod 3) + 1) = 10%
 */
public final class ProtocolConstants {

    private ProtocolConstants() {
    }

    public static final int GROUP_NUMBER = 7;
    public static final int DEFAULT_TCP_PORT = 6070;
    public static final int DEFAULT_UDP_PORT = 6071;
    public static final String MAGIC_STRING = "G071";
    public static final byte[] MAGIC_BYTES = MAGIC_STRING.getBytes(StandardCharsets.US_ASCII);
    public static final int MAGIC_LENGTH = 4;

    /** Tỉ lệ mất gói giả lập riêng của Nhóm 07 (%). */
    public static final double DEFAULT_SIMULATED_LOSS_PERCENT = 10.0;

    /** Chu kỳ gửi UDP broadcast / heartbeat registry (ms). */
    public static final long DISCOVERY_INTERVAL_MS = 3_000L;

    /** Ngưỡng timeout xóa thành viên nếu không nghe thấy gói tin mới (ms). */
    public static final long PEER_TIMEOUT_MS = 10_000L;

    /** Kích thước header cố định UDP: 4 (magic) + 1 (type) + 4 (seq) + 8 (timestampNs) + 2 (payloadLen). */
    public static final int UDP_HEADER_SIZE = 19;

    /** Kích thước header cố định TCP: 4 (magic) + 1 (type) + 4 (seq) + 8 (timestampNs) + 4 (payloadLen). */
    public static final int TCP_HEADER_SIZE = 21;

    /** Kích thước mỗi khối dữ liệu tệp gửi qua TCP (32 KB). */
    public static final int FILE_CHUNK_SIZE = 32 * 1024;

    /** Giới hạn kích thước payload tối đa cho 1 frame TCP (16 MB). */
    public static final int MAX_TCP_PAYLOAD_SIZE = 16 * 1024 * 1024;

    /** Giới hạn kích thước payload tối đa cho 1 gói UDP. */
    public static final int MAX_UDP_PAYLOAD_SIZE = 60_000;

    // ===== Mã loại gói tin UDP (0x01 - 0x0F) =====
    public static final byte UDP_ANNOUNCE = 0x01;
    public static final byte UDP_BYE = 0x02;
    public static final byte UDP_REG_REGISTER = 0x03;
    public static final byte UDP_REG_LIST = 0x04;
    public static final byte UDP_REG_QUERY = 0x05;
    public static final byte UDP_REG_UNREGISTER = 0x06;
    public static final byte UDP_PROBE_REQ = 0x07;
    public static final byte UDP_PROBE_RESP = 0x08;

    // ===== Mã loại khung tin TCP (0x10 - 0x3F) =====
    public static final byte TCP_CHAT_DIRECT = 0x10;
    public static final byte TCP_CHAT_GROUP = 0x11;
    public static final byte TCP_CHAT_ACK = 0x12;

    public static final byte TCP_FILE_META = 0x20;
    public static final byte TCP_FILE_CHUNK = 0x21;
    public static final byte TCP_FILE_END = 0x22;
    public static final byte TCP_FILE_VERIFY = 0x23;

    public static final byte TCP_PROBE_REQ = 0x30;
    public static final byte TCP_PROBE_RESP = 0x31;

    public static String typeName(byte type) {
        switch (type) {
            case UDP_ANNOUNCE: return "UDP_ANNOUNCE";
            case UDP_BYE: return "UDP_BYE";
            case UDP_REG_REGISTER: return "UDP_REG_REGISTER";
            case UDP_REG_LIST: return "UDP_REG_LIST";
            case UDP_REG_QUERY: return "UDP_REG_QUERY";
            case UDP_REG_UNREGISTER: return "UDP_REG_UNREGISTER";
            case UDP_PROBE_REQ: return "UDP_PROBE_REQ";
            case UDP_PROBE_RESP: return "UDP_PROBE_RESP";
            case TCP_CHAT_DIRECT: return "TCP_CHAT_DIRECT";
            case TCP_CHAT_GROUP: return "TCP_CHAT_GROUP";
            case TCP_CHAT_ACK: return "TCP_CHAT_ACK";
            case TCP_FILE_META: return "TCP_FILE_META";
            case TCP_FILE_CHUNK: return "TCP_FILE_CHUNK";
            case TCP_FILE_END: return "TCP_FILE_END";
            case TCP_FILE_VERIFY: return "TCP_FILE_VERIFY";
            case TCP_PROBE_REQ: return "TCP_PROBE_REQ";
            case TCP_PROBE_RESP: return "TCP_PROBE_RESP";
            default: return String.format("UNKNOWN(0x%02X)", type & 0xFF);
        }
    }
}
