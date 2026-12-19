package vn.hutech.nhom07.bt01.net;

import java.io.BufferedInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/**
 * Tiện ích tính mã kiểm tra toàn vẹn SHA-256 theo kiểu streaming (không nạp toàn bộ tệp vào RAM).
 */
public final class FileChecksumUtil {

    private FileChecksumUtil() {
    }

    public static MessageDigest newSha256Digest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("JVM không hỗ trợ thuật toán SHA-256", e);
        }
    }

    public static String computeSha256(File file) throws IOException {
        MessageDigest digest = newSha256Digest();
        byte[] buffer = new byte[64 * 1024];
        try (BufferedInputStream bis = new BufferedInputStream(new FileInputStream(file))) {
            int read;
            while ((read = bis.read(buffer)) != -1) {
                digest.update(buffer, 0, read);
            }
        }
        return toHex(digest.digest());
    }

    public static String toHex(byte[] hashBytes) {
        StringBuilder sb = new StringBuilder(hashBytes.length * 2);
        for (byte b : hashBytes) {
            sb.append(String.format("%02x", b & 0xFF));
        }
        return sb.toString();
    }
}
