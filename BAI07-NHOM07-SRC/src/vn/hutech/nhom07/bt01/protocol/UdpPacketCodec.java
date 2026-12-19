package vn.hutech.nhom07.bt01.protocol;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Bộ mã hóa và giải mã gói tin UDP theo giao thức nhị phân Big-Endian của Nhóm 07.
 *
 * Cấu trúc gói UDP (Header cố định 19 byte):
 * - [0..3]   magic       (4 byte ASCII): "G071"
 * - [4]      msgType     (1 byte uint8): Loại thông điệp UDP
 * - [5..8]   seq         (4 byte int32): Số thứ tự gói tin
 * - [9..16]  timestampNs (8 byte int64): Thời điểm gửi bằng System.nanoTime()
 * - [17..18] payloadLen  (2 byte uint16): Độ dài phần payload (byte)
 * - [19..]   payload     (payloadLen byte): Dữ liệu UTF-8 / nhị phân
 */
public final class UdpPacketCodec {

    private UdpPacketCodec() {
    }

    public static final class UdpMessage {
        private final byte type;
        private final int seq;
        private final long timestampNs;
        private final byte[] payload;

        public UdpMessage(byte type, int seq, long timestampNs, byte[] payload) {
            this.type = type;
            this.seq = seq;
            this.timestampNs = timestampNs;
            this.payload = payload == null ? new byte[0] : payload;
        }

        public byte getType() {
            return type;
        }

        public int getSeq() {
            return seq;
        }

        public long getTimestampNs() {
            return timestampNs;
        }

        public byte[] getPayload() {
            return payload;
        }

        public String getPayloadAsUtf8() {
            return new String(payload, StandardCharsets.UTF_8);
        }
    }

    public static byte[] encode(byte type, int seq, long timestampNs, String utf8Payload) {
        byte[] payloadBytes = utf8Payload == null ? new byte[0] : utf8Payload.getBytes(StandardCharsets.UTF_8);
        return encode(type, seq, timestampNs, payloadBytes);
    }

    public static byte[] encode(byte type, int seq, long timestampNs, byte[] payload) {
        byte[] safePayload = payload == null ? new byte[0] : payload;
        if (safePayload.length > ProtocolConstants.MAX_UDP_PAYLOAD_SIZE) {
            throw new IllegalArgumentException("UDP payload quá lớn: " + safePayload.length + " byte");
        }

        ByteBuffer buffer = ByteBuffer.allocate(ProtocolConstants.UDP_HEADER_SIZE + safePayload.length);
        buffer.order(ByteOrder.BIG_ENDIAN);
        buffer.put(ProtocolConstants.MAGIC_BYTES);
        buffer.put(type);
        buffer.putInt(seq);
        buffer.putLong(timestampNs);
        buffer.putShort((short) (safePayload.length & 0xFFFF));
        buffer.put(safePayload);
        return buffer.array();
    }

    /**
     * Tạo gói UDP cố ý sai 4 byte định danh để kiểm thử cơ chế lọc gói sai header.
     */
    public static byte[] encodeWithCustomMagic(String customMagic4Chars, byte type, int seq, long timestampNs, String utf8Payload) {
        byte[] packet = encode(type, seq, timestampNs, utf8Payload);
        byte[] badMagic = customMagic4Chars.getBytes(StandardCharsets.US_ASCII);
        System.arraycopy(badMagic, 0, packet, 0, Math.min(4, badMagic.length));
        return packet;
    }

    public static UdpMessage decode(byte[] data, int offset, int length) throws PacketValidationException {
        if (data == null || length < ProtocolConstants.UDP_HEADER_SIZE) {
            throw new PacketValidationException(
                    "Gói UDP quá ngắn (" + length + " byte, tối thiểu " + ProtocolConstants.UDP_HEADER_SIZE + " byte)");
        }

        byte[] receivedMagic = Arrays.copyOfRange(data, offset, offset + ProtocolConstants.MAGIC_LENGTH);
        if (!Arrays.equals(receivedMagic, ProtocolConstants.MAGIC_BYTES)) {
            String magicStr = sanitizeAscii(receivedMagic);
            throw new PacketValidationException(
                    "Sai mã định danh UDP: nhận '" + magicStr + "', mong đợi '" + ProtocolConstants.MAGIC_STRING + "'",
                    true,
                    magicStr);
        }

        ByteBuffer buffer = ByteBuffer.wrap(data, offset, length);
        buffer.order(ByteOrder.BIG_ENDIAN);
        buffer.position(offset + ProtocolConstants.MAGIC_LENGTH);

        byte type = buffer.get();
        int seq = buffer.getInt();
        long timestampNs = buffer.getLong();
        int payloadLen = Short.toUnsignedInt(buffer.getShort());

        int available = length - ProtocolConstants.UDP_HEADER_SIZE;
        if (payloadLen > available) {
            throw new PacketValidationException(
                    "Gói UDP khai báo payloadLen=" + payloadLen + " nhưng chỉ có " + available + " byte");
        }

        byte[] payload = new byte[payloadLen];
        buffer.get(payload);
        return new UdpMessage(type, seq, timestampNs, payload);
    }

    private static String sanitizeAscii(byte[] bytes) {
        StringBuilder sb = new StringBuilder(bytes.length);
        for (byte b : bytes) {
            int c = b & 0xFF;
            if (c >= 32 && c <= 126) {
                sb.append((char) c);
            } else {
                sb.append(String.format("\\x%02X", c));
            }
        }
        return sb.toString();
    }
}
