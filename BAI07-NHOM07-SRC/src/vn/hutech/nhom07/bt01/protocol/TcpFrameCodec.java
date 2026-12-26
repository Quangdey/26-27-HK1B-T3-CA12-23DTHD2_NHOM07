package vn.hutech.nhom07.bt01.protocol;

import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/**
 * Bộ đọc/ghi khung tin TCP theo giao thức nhị phân Big-Endian của Nhóm 07.
 *
 * Cấu trúc khung TCP (Header cố định 21 byte):
 * - [0..3]   magic       (4 byte ASCII): "G071"
 * - [4]      msgType     (1 byte uint8): Loại thông điệp TCP
 * - [5..8]   seq         (4 byte int32): Số thứ tự thông điệp / số thứ tự chunk
 * - [9..16]  timestampNs (8 byte int64): Thời điểm gửi bằng System.nanoTime()
 * - [17..20] payloadLen  (4 byte int32): Độ dài phần payload (byte)
 * - [21..]   payload     (payloadLen byte): Dữ liệu UTF-8 hoặc byte thô của tệp
 */
public final class TcpFrameCodec {

    private TcpFrameCodec() {
    }

    public static final class TcpFrame {
        private final byte type;
        private final int seq;
        private final long timestampNs;
        private final byte[] payload;

        public TcpFrame(byte type, int seq, long timestampNs, byte[] payload) {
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

    public static void writeFrame(DataOutputStream out, byte type, int seq, long timestampNs, String utf8Payload)
            throws IOException {
        byte[] payload = utf8Payload == null ? new byte[0] : utf8Payload.getBytes(StandardCharsets.UTF_8);
        writeFrame(out, type, seq, timestampNs, payload, 0, payload.length);
    }

    public static void writeFrame(DataOutputStream out, byte type, int seq, long timestampNs, byte[] payload)
            throws IOException {
        byte[] safe = payload == null ? new byte[0] : payload;
        writeFrame(out, type, seq, timestampNs, safe, 0, safe.length);
    }

    public static void writeFrame(DataOutputStream out, byte type, int seq, long timestampNs,
                                  byte[] payload, int offset, int length) throws IOException {
        if (length < 0 || length > ProtocolConstants.MAX_TCP_PAYLOAD_SIZE) {
            throw new IOException("TCP payloadLen không hợp lệ: " + length);
        }
        out.write(ProtocolConstants.MAGIC_BYTES);
        out.writeByte(type);
        out.writeInt(seq);
        out.writeLong(timestampNs);
        out.writeInt(length);
        if (length > 0) {
            out.write(payload, offset, length);
        }
        out.flush();
    }

    /**
     * Ghi một khung TCP cố ý sai 4 byte định danh để kiểm thử lọc gói sai header.
     */
    public static void writeInvalidMagicFrame(DataOutputStream out, String badMagic4Chars,
                                              byte type, int seq, long timestampNs, String utf8Payload)
            throws IOException {
        byte[] magic = Arrays.copyOf(badMagic4Chars.getBytes(StandardCharsets.US_ASCII), 4);
        byte[] payload = utf8Payload == null ? new byte[0] : utf8Payload.getBytes(StandardCharsets.UTF_8);
        out.write(magic);
        out.writeByte(type);
        out.writeInt(seq);
        out.writeLong(timestampNs);
        out.writeInt(payload.length);
        out.write(payload);
        out.flush();
    }

    /**
     * Đọc một khung TCP hoàn chỉnh từ luồng. Trả về null nếu phía kia đóng kết nối sạch (EOF ở đầu frame).
     */
    public static TcpFrame readFrame(DataInputStream in) throws IOException, PacketValidationException {
        byte[] magic = new byte[ProtocolConstants.MAGIC_LENGTH];
        int firstByte = in.read();
        if (firstByte == -1) {
            return null; // EOF sạch
        }
        magic[0] = (byte) firstByte;
        try {
            in.readFully(magic, 1, ProtocolConstants.MAGIC_LENGTH - 1);
        } catch (EOFException e) {
            throw new PacketValidationException("Luồng TCP bị ngắt giữa 4 byte định danh");
        }

        if (!Arrays.equals(magic, ProtocolConstants.MAGIC_BYTES)) {
            String magicStr = sanitizeAscii(magic);
            throw new PacketValidationException(
                    "Sai mã định danh TCP: nhận '" + magicStr + "', mong đợi '" + ProtocolConstants.MAGIC_STRING + "'",
                    true,
                    magicStr);
        }

        byte type = in.readByte();
        int seq = in.readInt();
        long timestampNs = in.readLong();
        int payloadLen = in.readInt();

        if (payloadLen < 0 || payloadLen > ProtocolConstants.MAX_TCP_PAYLOAD_SIZE) {
            throw new PacketValidationException("TCP payloadLen vượt giới hạn cho phép: " + payloadLen);
        }

        byte[] payload = new byte[payloadLen];
        if (payloadLen > 0) {
            in.readFully(payload);
        }
        return new TcpFrame(type, seq, timestampNs, payload);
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
