package vn.hutech.nhom07.bt01.net;

import vn.hutech.nhom07.bt01.model.PeerInfo;
import vn.hutech.nhom07.bt01.protocol.PacketValidationException;
import vn.hutech.nhom07.bt01.protocol.ProtocolConstants;
import vn.hutech.nhom07.bt01.protocol.UdpPacketCodec;
import vn.hutech.nhom07.bt01.util.AppLogger;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Máy chủ đăng ký (UDP Registry Server) dành cho môi trường liên mạng (Tailscale VPN / Internet),
 * nơi gói tin UDP Broadcast không thể đi qua router hoặc tunnel tầng 3.
 *
 * Hỗ trợ 2 chế độ hoạt động:
 * 1. Chạy độc lập trên cổng UDP (mặc định 6071) qua phương thức startStandalone(port).
 * 2. Chạy tích hợp bên trong PeerDiscoveryService trên cùng cổng UDP 6071 (để demo 2 máy không đụng cổng).
 */
public class RegistryServer {

    public interface RegistryListener {
        void onRegistryUpdated(List<PeerInfo> registeredPeers);
    }

    private final AppLogger logger;
    private final Map<String, PeerInfo> registryMap = new ConcurrentHashMap<>();
    private final AtomicInteger seqCounter = new AtomicInteger(1);
    private final AtomicLong totalRequests = new AtomicLong(0);
    private final AtomicLong invalidMagicCount = new AtomicLong(0);

    private volatile RegistryListener listener;
    private volatile boolean running;
    private DatagramSocket standaloneSocket;
    private Thread receiveThread;
    private ScheduledExecutorService cleanupScheduler;

    public RegistryServer(AppLogger logger) {
        this.logger = logger;
    }

    public void setListener(RegistryListener listener) {
        this.listener = listener;
    }

    public void startStandalone(int udpPort) throws SocketException {
        if (running) {
            return;
        }
        standaloneSocket = new DatagramSocket(udpPort);
        standaloneSocket.setReuseAddress(true);
        running = true;

        startCleanupTask();

        receiveThread = new Thread(this::receiveLoop, "Registry-UDP-Receiver");
        receiveThread.setDaemon(true);
        receiveThread.start();

        logger.info("REGISTRY", "Khởi động UDP Registry Server độc lập trên cổng " + udpPort
                + " (Magic: " + ProtocolConstants.MAGIC_STRING + ")");
    }

    public void startEmbeddedCleanup() {
        if (cleanupScheduler == null || cleanupScheduler.isShutdown()) {
            startCleanupTask();
        }
    }

    private void startCleanupTask() {
        cleanupScheduler = Executors.newSingleThreadScheduledExecutor(r -> {
            Thread t = new Thread(r, "Registry-Cleanup");
            t.setDaemon(true);
            return t;
        });
        cleanupScheduler.scheduleAtFixedRate(this::evictExpiredPeers, 1, 1, TimeUnit.SECONDS);
    }

    public void stop() {
        running = false;
        if (standaloneSocket != null && !standaloneSocket.isClosed()) {
            standaloneSocket.close();
        }
        if (cleanupScheduler != null) {
            cleanupScheduler.shutdownNow();
        }
        registryMap.clear();
        notifyListener();
        logger.info("REGISTRY", "Đã dừng UDP Registry Server.");
    }

    private void receiveLoop() {
        byte[] buffer = new byte[65535];
        while (running && standaloneSocket != null && !standaloneSocket.isClosed()) {
            try {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                standaloneSocket.receive(packet);
                try {
                    UdpPacketCodec.UdpMessage msg = UdpPacketCodec.decode(
                            packet.getData(), packet.getOffset(), packet.getLength());
                    handleMessage(standaloneSocket, packet.getAddress(), packet.getPort(), msg);
                } catch (PacketValidationException pve) {
                    if (pve.isInvalidMagic()) {
                        invalidMagicCount.incrementAndGet();
                        logger.warn("DROP-INVALID-MAGIC",
                                "[Registry] Loại bỏ gói UDP từ " + packet.getAddress().getHostAddress()
                                        + ":" + packet.getPort() + " - " + pve.getMessage());
                    } else {
                        logger.warn("REGISTRY", "Gói UDP lỗi cấu trúc từ "
                                + packet.getAddress().getHostAddress() + ": " + pve.getMessage());
                    }
                }
            } catch (IOException e) {
                if (running) {
                    logger.error("REGISTRY", "Lỗi nhận gói UDP: " + e.getMessage());
                }
            }
        }
    }

    /**
     * Xử lý gói tin thuộc nhóm Registry (có thể gọi từ standalone hoặc từ PeerDiscoveryService tích hợp).
     * Trả về true nếu gói tin đã được Registry xử lý.
     */
    public boolean handleMessage(DatagramSocket replySocket, InetAddress senderAddr, int senderPort,
                                 UdpPacketCodec.UdpMessage msg) {
        byte type = msg.getType();
        long now = System.currentTimeMillis();

        if (type == ProtocolConstants.UDP_REG_REGISTER) {
            totalRequests.incrementAndGet();
            String payload = msg.getPayloadAsUtf8();
            String[] parts = payload.split("\\|", -1);
            if (parts.length >= 4) {
                String peerId = parts[0].trim();
                String displayName = parts[1].trim();
                String advertisedIp = parts[2].trim();
                int tcpPort = parsePort(parts[3].trim(), ProtocolConstants.DEFAULT_TCP_PORT);

                String observedIp = senderAddr.getHostAddress();
                String effectiveIp = chooseEffectivePeerIp(advertisedIp, observedIp);

                PeerInfo existing = registryMap.get(peerId);
                boolean isNew = (existing == null);
                if (isNew) {
                    PeerInfo info = new PeerInfo(peerId, displayName, effectiveIp, tcpPort, "UDP Registry", now);
                    registryMap.put(peerId, info);
                    logger.info("REGISTRY", "Đăng ký thành viên mới: " + displayName + " ("
                            + effectiveIp + ":" + tcpPort + ") từ endpoint " + observedIp + ":" + senderPort);
                } else {
                    existing.setDisplayName(displayName);
                    existing.setIpAddress(effectiveIp);
                    existing.setTcpPort(tcpPort);
                    existing.touch(now);
                }
                notifyListener();
                sendPeerList(replySocket, senderAddr, senderPort, msg.getSeq(), msg.getTimestampNs());
            }
            return true;
        }

        if (type == ProtocolConstants.UDP_REG_QUERY) {
            totalRequests.incrementAndGet();
            sendPeerList(replySocket, senderAddr, senderPort, msg.getSeq(), msg.getTimestampNs());
            return true;
        }

        if (type == ProtocolConstants.UDP_REG_UNREGISTER) {
            totalRequests.incrementAndGet();
            String peerId = msg.getPayloadAsUtf8().trim();
            PeerInfo removed = registryMap.remove(peerId);
            if (removed != null) {
                logger.info("REGISTRY", "Thành viên hủy đăng ký: " + removed.getDisplayName()
                        + " (" + removed.getIpAddress() + ")");
                notifyListener();
            }
            return true;
        }

        if (type == ProtocolConstants.UDP_PROBE_REQ && replySocket == standaloneSocket) {
            totalRequests.incrementAndGet();
            byte[] resp = UdpPacketCodec.encode(
                    ProtocolConstants.UDP_PROBE_RESP, msg.getSeq(), msg.getTimestampNs(), msg.getPayload());
            try {
                replySocket.send(new DatagramPacket(resp, resp.length, senderAddr, senderPort));
            } catch (IOException e) {
                logger.warn("REGISTRY", "Không gửi được UDP_PROBE_RESP: " + e.getMessage());
            }
            return true;
        }

        return false;
    }

    /**
     * Đăng ký trực tiếp máy cục bộ vào bảng Registry (khi bật Registry tích hợp trên máy Peer).
     */
    public void upsertLocalPeer(String peerId, String displayName, String ip, int tcpPort) {
        long now = System.currentTimeMillis();
        PeerInfo existing = registryMap.get(peerId);
        if (existing == null) {
            registryMap.put(peerId, new PeerInfo(peerId, displayName, ip, tcpPort, "UDP Registry (Local)", now));
        } else {
            existing.setDisplayName(displayName);
            existing.setIpAddress(ip);
            existing.setTcpPort(tcpPort);
            existing.touch(now);
        }
        notifyListener();
    }

    private void sendPeerList(DatagramSocket socket, InetAddress targetAddr, int targetPort,
                              int requestSeq, long requestTimestampNs) {
        long now = System.currentTimeMillis();
        StringBuilder sb = new StringBuilder();
        for (PeerInfo p : getRegisteredPeersSnapshot()) {
            long ageMs = Math.max(0L, now - p.getLastSeenMs());
            sb.append(p.getPeerId()).append('|')
                    .append(p.getDisplayName().replace("|", " ")).append('|')
                    .append(p.getIpAddress()).append('|')
                    .append(p.getTcpPort()).append('|')
                    .append(ageMs).append('\n');
        }
        int seqToUse = requestSeq > 0 ? requestSeq : seqCounter.getAndIncrement();
        byte[] bytes = UdpPacketCodec.encode(
                ProtocolConstants.UDP_REG_LIST, seqToUse, requestTimestampNs, sb.toString());
        try {
            socket.send(new DatagramPacket(bytes, bytes.length, targetAddr, targetPort));
        } catch (IOException e) {
            logger.error("REGISTRY", "Lỗi gửi UDP_REG_LIST tới " + targetAddr.getHostAddress()
                    + ":" + targetPort + ": " + e.getMessage());
        }
    }

    private void evictExpiredPeers() {
        long now = System.currentTimeMillis();
        boolean changed = false;
        Iterator<Map.Entry<String, PeerInfo>> it = registryMap.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, PeerInfo> entry = it.next();
            PeerInfo peer = entry.getValue();
            if (now - peer.getLastSeenMs() > ProtocolConstants.PEER_TIMEOUT_MS) {
                it.remove();
                changed = true;
                logger.info("REGISTRY-TIMEOUT", "Xóa thành viên quá hạn >10s: "
                        + peer.getDisplayName() + " (" + peer.getIpAddress() + ")");
            }
        }
        if (changed) {
            notifyListener();
        }
    }

    private String chooseEffectivePeerIp(String advertisedIp, String observedIp) {
        // Khi chạy qua Tailscale VPN, endpoint nhìn thấy trong DatagramPacket (100.x.y.z) luôn chính xác
        if (observedIp != null && !observedIp.startsWith("127.") && !observedIp.equals("0:0:0:0:0:0:0:1")) {
            if (observedIp.startsWith("100.") || advertisedIp == null || advertisedIp.isEmpty()
                    || advertisedIp.equalsIgnoreCase("AUTO") || advertisedIp.startsWith("127.")) {
                return observedIp;
            }
        }
        return (advertisedIp == null || advertisedIp.isEmpty()) ? observedIp : advertisedIp;
    }

    private int parsePort(String text, int fallback) {
        try {
            int p = Integer.parseInt(text);
            return (p > 0 && p <= 65535) ? p : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public List<PeerInfo> getRegisteredPeersSnapshot() {
        List<PeerInfo> list = new ArrayList<>(registryMap.values());
        list.sort(Comparator.comparing(PeerInfo::getDisplayName, String.CASE_INSENSITIVE_ORDER));
        return list;
    }

    public long getTotalRequests() {
        return totalRequests.get();
    }

    public long getInvalidMagicCount() {
        return invalidMagicCount.get();
    }

    private void notifyListener() {
        RegistryListener l = this.listener;
        if (l != null) {
            l.onRegistryUpdated(getRegisteredPeersSnapshot());
        }
    }
}
