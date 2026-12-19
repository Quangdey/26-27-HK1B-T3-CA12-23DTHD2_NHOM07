package vn.hutech.nhom07.bt01.net;

import vn.hutech.nhom07.bt01.model.ChatMessage;
import vn.hutech.nhom07.bt01.model.FileTransferStatus;
import vn.hutech.nhom07.bt01.model.PeerInfo;
import vn.hutech.nhom07.bt01.protocol.PacketValidationException;
import vn.hutech.nhom07.bt01.protocol.ProtocolConstants;
import vn.hutech.nhom07.bt01.protocol.TcpFrameCodec;
import vn.hutech.nhom07.bt01.util.AppLogger;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.security.MessageDigest;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Dịch vụ giao tiếp tin cậy qua TCP (cổng mặc định 6070):
 * - Chat 1-1 qua TCP (TCP_CHAT_DIRECT + TCP_CHAT_ACK).
 * - Chat nhóm qua TCP (TCP_CHAT_GROUP phát tới toàn bộ thành viên đang online).
 * - Truyền tệp theo khối 32 KB kèm thanh tiến trình và kiểm tra toàn vẹn SHA-256.
 * - Phản hồi gói đo đạc TCP_PROBE_REQ -> TCP_PROBE_RESP để phục vụ so sánh TCP vs UDP.
 * - Kiểm tra 4 byte định danh "G071" ở đầu mọi khung TCP; sai định danh thì từ chối và ghi log.
 */
public class TcpPeerService {

    public interface TcpEventListener {
        void onChatMessageReceived(ChatMessage message);
        void onFileTransferUpdated(FileTransferStatus status);
        void onTcpStatsChanged(long tcpInvalidMagicCount);
    }

    private static final int CONNECT_TIMEOUT_MS = 5_000;
    private static final int SOCKET_READ_TIMEOUT_MS = 30_000;

    private final String localPeerId;
    private volatile String localDisplayName;
    private final int tcpPort;
    private final AppLogger logger;
    private volatile File downloadDirectory = new File("received_files");

    private final ExecutorService workerPool = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "TCP-Peer-Worker");
        t.setDaemon(true);
        return t;
    });
    private final AtomicInteger seqCounter = new AtomicInteger(1);
    private final AtomicLong invalidMagicCount = new AtomicLong(0);
    private final Set<String> seenMessageIds = Collections.newSetFromMap(new ConcurrentHashMap<>());

    private volatile TcpEventListener listener;
    private volatile boolean running;
    private ServerSocket serverSocket;
    private Thread acceptThread;

    public TcpPeerService(String localPeerId, String localDisplayName, int tcpPort, AppLogger logger) {
        this.localPeerId = localPeerId;
        this.localDisplayName = localDisplayName;
        this.tcpPort = tcpPort;
        this.logger = logger;
        if (!downloadDirectory.exists()) {
            downloadDirectory.mkdirs();
        }
    }

    public void setListener(TcpEventListener listener) {
        this.listener = listener;
    }

    public void setLocalDisplayName(String localDisplayName) {
        this.localDisplayName = localDisplayName;
    }

    public void setDownloadDirectory(File dir) {
        if (dir != null) {
            if (!dir.exists()) {
                dir.mkdirs();
            }
            this.downloadDirectory = dir;
        }
    }

    public File getDownloadDirectory() {
        return downloadDirectory;
    }

    public void start() throws IOException {
        if (running) {
            return;
        }
        serverSocket = new ServerSocket();
        serverSocket.setReuseAddress(true);
        serverSocket.bind(new InetSocketAddress(tcpPort));
        running = true;

        acceptThread = new Thread(this::acceptLoop, "TCP-Server-Acceptor");
        acceptThread.setDaemon(true);
        acceptThread.start();

        logger.info("TCP", "Khởi động TcpPeerService lắng nghe trên cổng TCP " + tcpPort
                + " (Magic: " + ProtocolConstants.MAGIC_STRING + ")");
    }

    public void stop() {
        running = false;
        if (serverSocket != null && !serverSocket.isClosed()) {
            try {
                serverSocket.close();
            } catch (IOException ignored) {
            }
        }
        workerPool.shutdownNow();
        logger.info("TCP", "Đã dừng TcpPeerService.");
    }

    private void acceptLoop() {
        while (running && serverSocket != null && !serverSocket.isClosed()) {
            try {
                Socket client = serverSocket.accept();
                workerPool.execute(() -> handleClientConnection(client));
            } catch (IOException e) {
                if (running) {
                    logger.error("TCP", "Lỗi accept kết nối TCP: " + e.getMessage());
                }
            }
        }
    }

    private void handleClientConnection(Socket socket) {
        String remoteDesc = socket.getInetAddress().getHostAddress() + ":" + socket.getPort();
        try (Socket s = socket) {
            s.setSoTimeout(SOCKET_READ_TIMEOUT_MS);
            s.setTcpNoDelay(true);
            DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));

            while (running) {
                TcpFrameCodec.TcpFrame frame;
                try {
                    frame = TcpFrameCodec.readFrame(in);
                } catch (PacketValidationException pve) {
                    if (pve.isInvalidMagic()) {
                        long count = invalidMagicCount.incrementAndGet();
                        logger.warn("DROP-INVALID-MAGIC",
                                "Loại bỏ kết nối TCP từ " + remoteDesc + " - " + pve.getMessage());
                        notifyTcpStats(count);
                    } else {
                        logger.warn("TCP", "Khung TCP không hợp lệ từ " + remoteDesc + ": " + pve.getMessage());
                    }
                    break;
                }

                if (frame == null) {
                    break; // EOF sạch
                }

                byte type = frame.getType();
                if (type == ProtocolConstants.TCP_CHAT_DIRECT) {
                    handleIncomingDirectChat(frame, out);
                    break;
                } else if (type == ProtocolConstants.TCP_CHAT_GROUP) {
                    handleIncomingGroupChat(frame, out);
                    break;
                } else if (type == ProtocolConstants.TCP_FILE_META) {
                    handleIncomingFileTransfer(frame, in, out, remoteDesc);
                    break;
                } else if (type == ProtocolConstants.TCP_PROBE_REQ) {
                    String respPayload = localPeerId + "|" + safeField(localDisplayName) + "|" + frame.getPayloadAsUtf8();
                    TcpFrameCodec.writeFrame(out, ProtocolConstants.TCP_PROBE_RESP,
                            frame.getSeq(), frame.getTimestampNs(), respPayload);
                    // Cho phép giữ kết nối để gửi nhiều probe liên tiếp trên cùng 1 TCP session
                } else {
                    logger.warn("TCP", "Không nhận diện được loại khung TCP: "
                            + ProtocolConstants.typeName(type) + " từ " + remoteDesc);
                    break;
                }
            }
        } catch (IOException e) {
            if (running && !(e instanceof java.net.SocketTimeoutException)) {
                logger.warn("TCP", "Đóng kết nối từ " + remoteDesc + ": " + e.getMessage());
            }
        }
    }

    private void handleIncomingDirectChat(TcpFrameCodec.TcpFrame frame, DataOutputStream out) throws IOException {
        String[] parts = frame.getPayloadAsUtf8().split("\\|", 4);
        if (parts.length < 4) {
            return;
        }
        String senderId = parts[0];
        String senderName = parts[1];
        String messageId = parts[2];
        String content = parts[3];

        TcpFrameCodec.writeFrame(out, ProtocolConstants.TCP_CHAT_ACK,
                frame.getSeq(), frame.getTimestampNs(), messageId + "|OK");

        if (seenMessageIds.add(messageId)) {
            ChatMessage msg = new ChatMessage(
                    messageId, senderId, senderId, senderName, content, false, false, System.currentTimeMillis());
            logger.info("TCP-CHAT", "Nhận chat 1-1 từ " + senderName + ": " + content);
            notifyChat(msg);
        }
    }

    private void handleIncomingGroupChat(TcpFrameCodec.TcpFrame frame, DataOutputStream out) throws IOException {
        String[] parts = frame.getPayloadAsUtf8().split("\\|", 5);
        if (parts.length < 5) {
            return;
        }
        String senderId = parts[0];
        String senderName = parts[1];
        // parts[2] là roomName ("NHOM-07")
        String messageId = parts[3];
        String content = parts[4];

        TcpFrameCodec.writeFrame(out, ProtocolConstants.TCP_CHAT_ACK,
                frame.getSeq(), frame.getTimestampNs(), messageId + "|OK");

        if (seenMessageIds.add(messageId)) {
            ChatMessage msg = new ChatMessage(
                    messageId, "GROUP", senderId, senderName, content, true, false, System.currentTimeMillis());
            logger.info("TCP-GROUP", "Nhận chat nhóm từ " + senderName + ": " + content);
            notifyChat(msg);
        }
    }

    private void handleIncomingFileTransfer(TcpFrameCodec.TcpFrame metaFrame, DataInputStream in,
                                            DataOutputStream out, String remoteDesc)
            throws IOException {
        String[] parts = metaFrame.getPayloadAsUtf8().split("\\|", 6);
        if (parts.length < 6) {
            logger.warn("TCP-FILE", "TCP_FILE_META thiếu trường từ " + remoteDesc);
            return;
        }
        String transferId = parts[0];
        String senderName = parts[2];
        String rawFileName = new File(parts[3]).getName();
        long fileSize = Long.parseLong(parts[4]);
        String expectedSha256 = parts[5].trim().toLowerCase(Locale.ROOT);

        File targetFile = resolveUniqueFile(downloadDirectory, rawFileName);
        FileTransferStatus status = new FileTransferStatus(
                transferId, "NHẬN", senderName + " (" + remoteDesc + ")", rawFileName, fileSize, expectedSha256);
        status.setState("Đang nhận tệp...");
        status.setSavedPath(targetFile.getAbsolutePath());
        notifyFileTransfer(status);

        logger.info("TCP-FILE", String.format("Bắt đầu nhận tệp '%s' (%,d byte) từ %s, SHA-256 kỳ vọng=%s",
                rawFileName, fileSize, senderName, expectedSha256));

        MessageDigest digest = FileChecksumUtil.newSha256Digest();
        long startNs = System.nanoTime();
        long receivedBytes = 0L;
        long lastUiUpdateNs = startNs;

        try (BufferedOutputStream fileOut = new BufferedOutputStream(new FileOutputStream(targetFile))) {
            while (true) {
                TcpFrameCodec.TcpFrame frame;
                try {
                    frame = TcpFrameCodec.readFrame(in);
                } catch (PacketValidationException pve) {
                    status.setState("Lỗi khung tin: " + pve.getMessage());
                    notifyFileTransfer(status);
                    return;
                }
                if (frame == null) {
                    status.setState("Mất kết nối giữa chừng!");
                    notifyFileTransfer(status);
                    return;
                }

                if (frame.getType() == ProtocolConstants.TCP_FILE_CHUNK) {
                    byte[] chunk = frame.getPayload();
                    fileOut.write(chunk);
                    digest.update(chunk);
                    receivedBytes += chunk.length;
                    status.setTransferredBytes(receivedBytes);

                    long nowNs = System.nanoTime();
                    if (nowNs - lastUiUpdateNs >= 100_000_000L || receivedBytes >= fileSize) {
                        double elapsedSec = Math.max(0.001, (nowNs - startNs) / 1e9);
                        status.setSpeedMBps((receivedBytes / (1024.0 * 1024.0)) / elapsedSec);
                        notifyFileTransfer(status);
                        lastUiUpdateNs = nowNs;
                    }
                } else if (frame.getType() == ProtocolConstants.TCP_FILE_END) {
                    break;
                }
            }
            fileOut.flush();
        }

        double elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0;
        double speedMBps = (receivedBytes / (1024.0 * 1024.0)) / Math.max(0.001, elapsedMs / 1000.0);
        String actualSha256 = FileChecksumUtil.toHex(digest.digest());
        boolean matched = actualSha256.equalsIgnoreCase(expectedSha256) && receivedBytes == fileSize;

        status.setTransferredBytes(receivedBytes);
        status.setActualSha256(actualSha256);
        status.setSpeedMBps(speedMBps);
        status.setState(matched ? "HOÀN TẤT - SHA-256 KHỚP ✓" : "LỖI - SHA-256 SAI LỆCH ✗");
        notifyFileTransfer(status);

        String verifyPayload = String.format(Locale.US, "%s|%s|%s|%.2f|%.3f",
                transferId, matched ? "OK" : "FAIL", actualSha256, elapsedMs, speedMBps);
        TcpFrameCodec.writeFrame(out, ProtocolConstants.TCP_FILE_VERIFY,
                seqCounter.getAndIncrement(), System.nanoTime(), verifyPayload);

        logger.info("TCP-FILE", String.format(
                "Nhận xong '%s' (%,d byte trong %.1f ms, %.2f MB/s) -> %s | Lưu tại: %s",
                rawFileName, receivedBytes, elapsedMs, speedMBps,
                matched ? "SHA-256 KHỚP" : "SHA-256 SAI LỆCH", targetFile.getAbsolutePath()));
    }

    /**
     * Gửi tin nhắn Chat 1-1 qua TCP tới một thành viên cụ thể.
     */
    public ChatMessage sendDirectMessage(PeerInfo peer, String content) throws IOException {
        String messageId = UUID.randomUUID().toString();
        String payload = localPeerId + "|" + safeField(localDisplayName) + "|" + messageId + "|" + content;

        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(peer.getIpAddress(), peer.getTcpPort()), CONNECT_TIMEOUT_MS);
            socket.setSoTimeout(5_000);
            socket.setTcpNoDelay(true);
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));

            TcpFrameCodec.writeFrame(out, ProtocolConstants.TCP_CHAT_DIRECT,
                    seqCounter.getAndIncrement(), System.nanoTime(), payload);

            try {
                TcpFrameCodec.readFrame(in); // Chờ TCP_CHAT_ACK
            } catch (PacketValidationException ignored) {
            }
        }

        seenMessageIds.add(messageId);
        ChatMessage msg = new ChatMessage(
                messageId, peer.getPeerId(), localPeerId, localDisplayName,
                content, false, true, System.currentTimeMillis());
        logger.info("TCP-CHAT", "Đã gửi chat 1-1 tới " + peer.getDisplayName()
                + " (" + peer.getIpAddress() + ":" + peer.getTcpPort() + ")");
        return msg;
    }

    /**
     * Gửi tin nhắn Chat nhóm qua TCP tới toàn bộ thành viên đang online trong danh sách.
     * Trả về số thành viên nhận thành công.
     */
    public int sendGroupMessage(List<PeerInfo> peers, String content, ChatMessage[] outLocalMessage) {
        String messageId = UUID.randomUUID().toString();
        String payload = localPeerId + "|" + safeField(localDisplayName) + "|NHOM-07|" + messageId + "|" + content;
        seenMessageIds.add(messageId);

        int successCount = 0;
        for (PeerInfo peer : peers) {
            try (Socket socket = new Socket()) {
                socket.connect(new InetSocketAddress(peer.getIpAddress(), peer.getTcpPort()), CONNECT_TIMEOUT_MS);
                socket.setSoTimeout(5_000);
                socket.setTcpNoDelay(true);
                DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
                DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));

                TcpFrameCodec.writeFrame(out, ProtocolConstants.TCP_CHAT_GROUP,
                        seqCounter.getAndIncrement(), System.nanoTime(), payload);
                try {
                    TcpFrameCodec.readFrame(in);
                } catch (PacketValidationException ignored) {
                }
                successCount++;
            } catch (IOException e) {
                logger.warn("TCP-GROUP", "Không gửi được tin nhóm tới " + peer.getDisplayName()
                        + " (" + peer.getIpAddress() + ":" + peer.getTcpPort() + "): " + e.getMessage());
            }
        }

        ChatMessage localMsg = new ChatMessage(
                messageId, "GROUP", localPeerId, localDisplayName,
                content, true, true, System.currentTimeMillis());
        if (outLocalMessage != null && outLocalMessage.length > 0) {
            outLocalMessage[0] = localMsg;
        }
        logger.info("TCP-GROUP", "Đã gửi tin nhắn nhóm tới " + successCount + "/" + peers.size() + " thành viên.");
        return successCount;
    }

    /**
     * Gửi tệp qua TCP tới một thành viên kèm cập nhật thanh tiến trình và đối chiếu checksum SHA-256.
     */
    public FileTransferStatus sendFile(PeerInfo peer, File file) throws IOException {
        String transferId = UUID.randomUUID().toString().substring(0, 8);
        long fileSize = file.length();
        FileTransferStatus status = new FileTransferStatus(
                transferId, "GỬI", peer.getDisplayName() + " (" + peer.getIpAddress() + ":" + peer.getTcpPort() + ")",
                file.getName(), fileSize, "");
        status.setState("Đang tính SHA-256...");
        notifyFileTransfer(status);

        String sha256 = FileChecksumUtil.computeSha256(file);
        status.setExpectedSha256(sha256);
        status.setState("Đang kết nối TCP...");
        notifyFileTransfer(status);

        long startNs = System.nanoTime();
        long sentBytes = 0L;
        long lastUiUpdateNs = startNs;

        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(peer.getIpAddress(), peer.getTcpPort()), CONNECT_TIMEOUT_MS);
            socket.setSoTimeout(60_000);
            DataOutputStream out = new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
            DataInputStream in = new DataInputStream(new BufferedInputStream(socket.getInputStream()));

            String meta = transferId + "|" + localPeerId + "|" + safeField(localDisplayName)
                    + "|" + safeField(file.getName()) + "|" + fileSize + "|" + sha256;
            TcpFrameCodec.writeFrame(out, ProtocolConstants.TCP_FILE_META,
                    seqCounter.getAndIncrement(), System.nanoTime(), meta);

            status.setState("Đang truyền tệp...");
            notifyFileTransfer(status);

            byte[] buffer = new byte[ProtocolConstants.FILE_CHUNK_SIZE];
            int chunkSeq = 1;
            try (BufferedInputStream fileIn = new BufferedInputStream(new FileInputStream(file))) {
                int read;
                while ((read = fileIn.read(buffer)) != -1) {
                    TcpFrameCodec.writeFrame(out, ProtocolConstants.TCP_FILE_CHUNK,
                            chunkSeq++, System.nanoTime(), buffer, 0, read);
                    sentBytes += read;
                    status.setTransferredBytes(sentBytes);

                    long nowNs = System.nanoTime();
                    if (nowNs - lastUiUpdateNs >= 100_000_000L || sentBytes >= fileSize) {
                        double elapsedSec = Math.max(0.001, (nowNs - startNs) / 1e9);
                        status.setSpeedMBps((sentBytes / (1024.0 * 1024.0)) / elapsedSec);
                        notifyFileTransfer(status);
                        lastUiUpdateNs = nowNs;
                    }
                }
            }

            TcpFrameCodec.writeFrame(out, ProtocolConstants.TCP_FILE_END,
                    chunkSeq, System.nanoTime(), transferId + "|" + sha256);

            status.setState("Đang chờ bên nhận xác thực SHA-256...");
            notifyFileTransfer(status);

            try {
                TcpFrameCodec.TcpFrame verifyFrame = TcpFrameCodec.readFrame(in);
                if (verifyFrame != null && verifyFrame.getType() == ProtocolConstants.TCP_FILE_VERIFY) {
                    String[] vParts = verifyFrame.getPayloadAsUtf8().split("\\|", -1);
                    boolean ok = vParts.length >= 2 && "OK".equals(vParts[1]);
                    String remoteHash = vParts.length >= 3 ? vParts[2] : "";
                    double elapsedSec = Math.max(0.001, (System.nanoTime() - startNs) / 1e9);
                    status.setActualSha256(remoteHash);
                    status.setSpeedMBps((sentBytes / (1024.0 * 1024.0)) / elapsedSec);
                    status.setState(ok ? "HOÀN TẤT - SHA-256 KHỚP ✓" : "LỖI - BÊN NHẬN BÁO SAI SHA-256 ✗");
                } else {
                    status.setState("Đã gửi xong (không nhận được xác nhận SHA-256)");
                }
            } catch (PacketValidationException pve) {
                status.setState("Lỗi đọc xác nhận: " + pve.getMessage());
            }
            notifyFileTransfer(status);
        } catch (IOException e) {
            status.setState("LỖI TRUYỀN TỆP: " + e.getMessage());
            notifyFileTransfer(status);
            throw e;
        }

        logger.info("TCP-FILE", String.format("Gửi tệp '%s' tới %s -> %s (SHA-256=%s)",
                file.getName(), peer.getDisplayName(), status.getState(), sha256));
        return status;
    }

    private File resolveUniqueFile(File dir, String fileName) {
        File candidate = new File(dir, fileName);
        if (!candidate.exists()) {
            return candidate;
        }
        String base = fileName;
        String ext = "";
        int dot = fileName.lastIndexOf('.');
        if (dot > 0) {
            base = fileName.substring(0, dot);
            ext = fileName.substring(dot);
        }
        int counter = 1;
        while (candidate.exists()) {
            candidate = new File(dir, base + "_" + counter + ext);
            counter++;
        }
        return candidate;
    }

    private String safeField(String s) {
        return s == null ? "" : s.replace("|", " ").replace("\n", " ").trim();
    }

    private void notifyChat(ChatMessage message) {
        TcpEventListener l = this.listener;
        if (l != null) {
            l.onChatMessageReceived(message);
        }
    }

    private void notifyFileTransfer(FileTransferStatus status) {
        TcpEventListener l = this.listener;
        if (l != null) {
            l.onFileTransferUpdated(status);
        }
    }

    private void notifyTcpStats(long invalidCount) {
        TcpEventListener l = this.listener;
        if (l != null) {
            l.onTcpStatsChanged(invalidCount);
        }
    }
}
