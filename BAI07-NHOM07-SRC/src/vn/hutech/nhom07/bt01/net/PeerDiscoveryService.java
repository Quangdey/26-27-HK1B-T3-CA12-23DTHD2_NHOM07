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
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Dịch vụ phát hiện thành viên qua UDP (cổng mặc định 6071):
 * - Gửi UDP Broadcast "tôi đang online" mỗi 3 giây trên mạng LAN.
 * - Gửi UDP Registry Heartbeat mỗi 3 giây khi chạy liên mạng qua Tailscale VPN.
 * - Tự động xóa thành viên khỏi danh sách nếu quá 10 giây không nhận được gói mới.
 * - Hỗ trợ bật UDP Registry Server tích hợp ngay trên cùng cổng 6071 (tiện demo 2 máy).
 * - Hỗ trợ công tắc giả lập mất gói UDP (mặc định 10% - tham số riêng Nhóm 07).
 * - Lọc và ghi log mọi gói tin sai 4 byte định danh "G071".
 */
public class PeerDiscoveryService {

    public interface PeerListListener {
        void onPeerListChanged(List<PeerInfo> peers);
        void onStatsChanged(long udpSent, long udpRecv, long invalidMagic, long simDropped);
    }

    private final String localPeerId;
    private volatile String localDisplayName;
    private volatile String advertisedIp;
    private final int localTcpPort;
    private final int localUdpPort;
    private final AppLogger logger;

    private volatile boolean broadcastEnabled = true;
    private volatile String registryHost = "";
    private volatile int registryPort = ProtocolConstants.DEFAULT_UDP_PORT;
    private volatile boolean embeddedRegistryEnabled = false;
    private volatile boolean simulatedLossEnabled = false;
    private volatile double simulatedLossPercent = ProtocolConstants.DEFAULT_SIMULATED_LOSS_PERCENT;

    private final Map<String, PeerInfo> peers = new ConcurrentHashMap<>();
    private final RegistryServer embeddedRegistry;
    private final AtomicInteger seqGenerator = new AtomicInteger(1);

    private final AtomicLong udpSentCount = new AtomicLong(0);
    private final AtomicLong udpRecvCount = new AtomicLong(0);
    private final AtomicLong invalidMagicCount = new AtomicLong(0);
    private final AtomicLong simDroppedCount = new AtomicLong(0);

    private volatile PeerListListener listener;
    private volatile boolean running;
    private DatagramSocket socket;
    private Thread receiveThread;
    private ScheduledExecutorService scheduler;

    public PeerDiscoveryService(String localPeerId, String localDisplayName, String advertisedIp,
                                int localTcpPort, int localUdpPort, AppLogger logger) {
        this.localPeerId = localPeerId;
        this.localDisplayName = localDisplayName;
        this.advertisedIp = advertisedIp;
        this.localTcpPort = localTcpPort;
        this.localUdpPort = localUdpPort;
        this.logger = logger;
        this.embeddedRegistry = new RegistryServer(logger);
    }

    public void setListener(PeerListListener listener) {
        this.listener = listener;
    }

    public void start() throws SocketException {
        if (running) {
            return;
        }
        socket = new DatagramSocket(localUdpPort);
        socket.setBroadcast(true);
        socket.setReuseAddress(true);
        running = true;

        embeddedRegistry.startEmbeddedCleanup();

        receiveThread = new Thread(this::receiveLoop, "UDP-Discovery-Receiver");
        receiveThread.setDaemon(true);
        receiveThread.start();

        scheduler = Executors.newScheduledThreadPool(2, r -> {
            Thread t = new Thread(r, "UDP-Discovery-Scheduler");
            t.setDaemon(true);
            return t;
        });

        // Gửi broadcast + registry heartbeat ngay lập tức và lặp lại mỗi 3 giây
        scheduler.scheduleAtFixedRate(this::sendDiscoveryTick, 0,
                ProtocolConstants.DISCOVERY_INTERVAL_MS, TimeUnit.MILLISECONDS);

        // Kiểm tra timeout 10 giây mỗi 1 giây
        scheduler.scheduleAtFixedRate(this::evictExpiredPeers, 1, 1, TimeUnit.SECONDS);

        logger.info("UDP", "Khởi động PeerDiscoveryService trên cổng UDP " + localUdpPort
                + " (TCP=" + localTcpPort + ", IP=" + advertisedIp + ", Magic=" + ProtocolConstants.MAGIC_STRING + ")");
    }

    public void stop() {
        if (!running) {
            return;
        }
        sendByeAndUnregister();
        running = false;
        if (scheduler != null) {
            scheduler.shutdownNow();
        }
        embeddedRegistry.stop();
        if (socket != null && !socket.isClosed()) {
            socket.close();
        }
        logger.info("UDP", "Đã dừng PeerDiscoveryService.");
    }

    public void triggerImmediateDiscovery() {
        if (running && scheduler != null && !scheduler.isShutdown()) {
            scheduler.execute(this::sendDiscoveryTick);
        }
    }

    private void sendDiscoveryTick() {
        if (!running || socket == null || socket.isClosed()) {
            return;
        }
        String payload = localPeerId + "|" + safeField(localDisplayName) + "|" + advertisedIp + "|" + localTcpPort;

        if (embeddedRegistryEnabled) {
            embeddedRegistry.upsertLocalPeer(localPeerId, localDisplayName, advertisedIp, localTcpPort);
        }

        if (broadcastEnabled) {
            int seq = seqGenerator.getAndIncrement();
            byte[] data = UdpPacketCodec.encode(
                    ProtocolConstants.UDP_ANNOUNCE, seq, System.nanoTime(), payload);
            List<InetAddress> bcastTargets = NetworkInterfaceScanner.getActiveBroadcastAddresses();
            for (InetAddress target : bcastTargets) {
                try {
                    DatagramPacket pkt = new DatagramPacket(data, data.length, target, localUdpPort);
                    socket.send(pkt);
                    udpSentCount.incrementAndGet();
                } catch (IOException e) {
                    logger.warn("UDP-BCAST", "Không gửi được broadcast tới "
                            + target.getHostAddress() + ":" + localUdpPort + " (" + e.getMessage() + ")");
                }
            }
        }

        String regHost = this.registryHost;
        if (regHost != null && !regHost.trim().isEmpty()) {
            try {
                InetAddress regAddr = InetAddress.getByName(regHost.trim());
                int seq = seqGenerator.getAndIncrement();
                byte[] data = UdpPacketCodec.encode(
                        ProtocolConstants.UDP_REG_REGISTER, seq, System.nanoTime(), payload);
                socket.send(new DatagramPacket(data, data.length, regAddr, registryPort));
                udpSentCount.incrementAndGet();
            } catch (IOException e) {
                logger.warn("UDP-REG", "Không gửi được đăng ký tới Registry "
                        + regHost + ":" + registryPort + " (" + e.getMessage() + ")");
            }
        }
        notifyStats();
    }

    private void sendByeAndUnregister() {
        if (socket == null || socket.isClosed()) {
            return;
        }
        try {
            if (broadcastEnabled) {
                byte[] bye = UdpPacketCodec.encode(
                        ProtocolConstants.UDP_BYE, seqGenerator.getAndIncrement(), System.nanoTime(),
                        localPeerId + "|" + safeField(localDisplayName));
                for (InetAddress target : NetworkInterfaceScanner.getActiveBroadcastAddresses()) {
                    try {
                        socket.send(new DatagramPacket(bye, bye.length, target, localUdpPort));
                    } catch (IOException ignored) {
                    }
                }
            }
            if (registryHost != null && !registryHost.trim().isEmpty()) {
                InetAddress regAddr = InetAddress.getByName(registryHost.trim());
                byte[] unreg = UdpPacketCodec.encode(
                        ProtocolConstants.UDP_REG_UNREGISTER, seqGenerator.getAndIncrement(),
                        System.nanoTime(), localPeerId);
                socket.send(new DatagramPacket(unreg, unreg.length, regAddr, registryPort));
            }
        } catch (Exception ignored) {
        }
    }

    private void receiveLoop() {
        byte[] buf = new byte[65535];
        while (running && socket != null && !socket.isClosed()) {
            try {
                DatagramPacket pkt = new DatagramPacket(buf, buf.length);
                socket.receive(pkt);
                udpRecvCount.incrementAndGet();

                // Giả lập mất gói ở tầng ứng dụng (10% mặc định của Nhóm 07) để kiểm thử
                if (simulatedLossEnabled && simulatedLossPercent > 0.0) {
                    double roll = ThreadLocalRandom.current().nextDouble() * 100.0;
                    if (roll < simulatedLossPercent) {
                        simDroppedCount.incrementAndGet();
                        logger.warn("SIM-LOSS", String.format(
                                "Giả lập mất gói UDP (%.1f%%) từ %s:%d (%d byte)",
                                simulatedLossPercent, pkt.getAddress().getHostAddress(),
                                pkt.getPort(), pkt.getLength()));
                        notifyStats();
                        continue;
                    }
                }

                UdpPacketCodec.UdpMessage msg;
                try {
                    msg = UdpPacketCodec.decode(pkt.getData(), pkt.getOffset(), pkt.getLength());
                } catch (PacketValidationException pve) {
                    if (pve.isInvalidMagic()) {
                        invalidMagicCount.incrementAndGet();
                        logger.warn("DROP-INVALID-MAGIC",
                                "Loại bỏ gói UDP từ " + pkt.getAddress().getHostAddress()
                                        + ":" + pkt.getPort() + " - " + pve.getMessage());
                    } else {
                        logger.warn("UDP", "Gói UDP lỗi cấu trúc từ "
                                + pkt.getAddress().getHostAddress() + ": " + pve.getMessage());
                    }
                    notifyStats();
                    continue;
                }

                handleIncomingMessage(pkt.getAddress(), pkt.getPort(), msg);
                notifyStats();
            } catch (IOException e) {
                if (running) {
                    logger.error("UDP", "Lỗi luồng nhận UDP: " + e.getMessage());
                }
            }
        }
    }

    private void handleIncomingMessage(InetAddress senderAddr, int senderPort, UdpPacketCodec.UdpMessage msg) {
        byte type = msg.getType();
        String sourceIp = senderAddr.getHostAddress();

        if (type == ProtocolConstants.UDP_ANNOUNCE) {
            handleAnnounce(sourceIp, msg.getPayloadAsUtf8());
            return;
        }

        if (type == ProtocolConstants.UDP_BYE) {
            String[] parts = msg.getPayloadAsUtf8().split("\\|", -1);
            if (parts.length >= 1) {
                PeerInfo removed = peers.remove(parts[0].trim());
                if (removed != null) {
                    logger.info("PEER-BYE", "Thành viên rời mạng chủ động: " + removed.getDisplayName()
                            + " (" + removed.getIpAddress() + ")");
                    notifyPeerList();
                }
            }
            return;
        }

        if (type == ProtocolConstants.UDP_REG_LIST) {
            handleRegistryList(msg.getPayloadAsUtf8());
            return;
        }

        if (type == ProtocolConstants.UDP_PROBE_REQ) {
            String replyPayload = localPeerId + "|" + safeField(localDisplayName) + "|" + msg.getPayloadAsUtf8();
            byte[] resp = UdpPacketCodec.encode(
                    ProtocolConstants.UDP_PROBE_RESP, msg.getSeq(), msg.getTimestampNs(), replyPayload);
            try {
                socket.send(new DatagramPacket(resp, resp.length, senderAddr, senderPort));
                udpSentCount.incrementAndGet();
            } catch (IOException e) {
                logger.warn("UDP-PROBE", "Không gửi được phản hồi UDP_PROBE_RESP: " + e.getMessage());
            }
            return;
        }

        if (embeddedRegistryEnabled
                && (type == ProtocolConstants.UDP_REG_REGISTER
                || type == ProtocolConstants.UDP_REG_QUERY
                || type == ProtocolConstants.UDP_REG_UNREGISTER)) {
            embeddedRegistry.handleMessage(socket, senderAddr, senderPort, msg);
            syncPeersFromEmbeddedRegistry();
        }
    }

    private void handleAnnounce(String observedIp, String payload) {
        String[] parts = payload.split("\\|", -1);
        if (parts.length < 4) {
            return;
        }
        String peerId = parts[0].trim();
        if (peerId.isEmpty() || peerId.equals(localPeerId)) {
            return;
        }
        String displayName = parts[1].trim();
        String reportedIp = parts[2].trim();
        int tcpPort = parsePort(parts[3].trim(), ProtocolConstants.DEFAULT_TCP_PORT);

        String effectiveIp = (!observedIp.startsWith("127.")) ? observedIp
                : (reportedIp.isEmpty() ? observedIp : reportedIp);

        upsertDiscoveredPeer(peerId, displayName, effectiveIp, tcpPort, "LAN Broadcast");
    }

    private void handleRegistryList(String payload) {
        if (payload == null || payload.trim().isEmpty()) {
            return;
        }
        String[] lines = payload.split("\\r?\\n");
        for (String line : lines) {
            if (line.trim().isEmpty()) {
                continue;
            }
            String[] parts = line.split("\\|", -1);
            if (parts.length < 4) {
                continue;
            }
            String peerId = parts[0].trim();
            if (peerId.isEmpty() || peerId.equals(localPeerId)) {
                continue;
            }
            String displayName = parts[1].trim();
            String ip = parts[2].trim();
            int tcpPort = parsePort(parts[3].trim(), ProtocolConstants.DEFAULT_TCP_PORT);
            upsertDiscoveredPeer(peerId, displayName, ip, tcpPort, "UDP Registry");
        }
    }

    private void syncPeersFromEmbeddedRegistry() {
        for (PeerInfo regPeer : embeddedRegistry.getRegisteredPeersSnapshot()) {
            if (!regPeer.getPeerId().equals(localPeerId)) {
                upsertDiscoveredPeer(regPeer.getPeerId(), regPeer.getDisplayName(),
                        regPeer.getIpAddress(), regPeer.getTcpPort(), "UDP Registry (Embedded)");
            }
        }
    }

    private void upsertDiscoveredPeer(String peerId, String displayName, String ip, int tcpPort, String source) {
        long now = System.currentTimeMillis();
        PeerInfo existing = peers.get(peerId);
        if (existing == null) {
            PeerInfo info = new PeerInfo(peerId, displayName, ip, tcpPort, source, now);
            peers.put(peerId, info);
            logger.info("DISCOVERY", "Phát hiện thành viên mới: " + displayName
                    + " (" + ip + ":" + tcpPort + ") qua " + source);
            notifyPeerList();
        } else {
            boolean changed = !existing.getDisplayName().equals(displayName)
                    || !existing.getIpAddress().equals(ip)
                    || existing.getTcpPort() != tcpPort
                    || !existing.getDiscoverySource().equals(source);
            existing.setDisplayName(displayName);
            existing.setIpAddress(ip);
            existing.setTcpPort(tcpPort);
            existing.setDiscoverySource(source);
            existing.touch(now);
            if (changed) {
                notifyPeerList();
            }
        }
    }

    private void evictExpiredPeers() {
        long now = System.currentTimeMillis();
        boolean removedAny = false;
        Iterator<Map.Entry<String, PeerInfo>> it = peers.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<String, PeerInfo> entry = it.next();
            PeerInfo peer = entry.getValue();
            if (now - peer.getLastSeenMs() > ProtocolConstants.PEER_TIMEOUT_MS) {
                it.remove();
                removedAny = true;
                logger.warn("PEER-TIMEOUT", "Quá 10 giây không nhận tín hiệu -> xóa thành viên: "
                        + peer.getDisplayName() + " (" + peer.getIpAddress() + ":" + peer.getTcpPort() + ")");
            }
        }
        // Luôn cập nhật UI mỗi giây để người dùng thấy bộ đếm giây "Lần cuối thấy" chạy theo thời gian thực
        if (removedAny || !peers.isEmpty()) {
            notifyPeerList();
        }
    }

    public List<PeerInfo> getPeersSnapshot() {
        List<PeerInfo> list = new ArrayList<>(peers.values());
        list.sort(Comparator.comparing(PeerInfo::getDisplayName, String.CASE_INSENSITIVE_ORDER));
        return list;
    }

    public PeerInfo findPeerById(String peerId) {
        return peers.get(peerId);
    }

    public void setLocalDisplayName(String localDisplayName) {
        this.localDisplayName = localDisplayName;
    }

    public void setAdvertisedIp(String advertisedIp) {
        this.advertisedIp = advertisedIp;
    }

    public void setBroadcastEnabled(boolean broadcastEnabled) {
        this.broadcastEnabled = broadcastEnabled;
    }

    public void setRegistryConfig(String host, int port) {
        this.registryHost = host == null ? "" : host.trim();
        this.registryPort = port;
    }

    public void setEmbeddedRegistryEnabled(boolean enabled) {
        this.embeddedRegistryEnabled = enabled;
        logger.info("REGISTRY", (enabled ? "Bật" : "Tắt") + " UDP Registry Server tích hợp trên cổng " + localUdpPort);
        if (enabled) {
            embeddedRegistry.upsertLocalPeer(localPeerId, localDisplayName, advertisedIp, localTcpPort);
        }
    }

    public void setSimulatedLoss(boolean enabled, double percent) {
        this.simulatedLossEnabled = enabled;
        this.simulatedLossPercent = Math.max(0.0, Math.min(100.0, percent));
        logger.info("SIM-LOSS", "Cập nhật giả lập mất gói UDP ứng dụng: "
                + (enabled ? String.format("BẬT (%.1f%%)", this.simulatedLossPercent) : "TẮT"));
    }

    public boolean isSimulatedLossEnabled() {
        return simulatedLossEnabled;
    }

    public double getSimulatedLossPercent() {
        return simulatedLossPercent;
    }

    private int parsePort(String text, int fallback) {
        try {
            int p = Integer.parseInt(text);
            return (p > 0 && p <= 65535) ? p : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private String safeField(String s) {
        return s == null ? "" : s.replace("|", " ").replace("\n", " ").trim();
    }

    private void notifyPeerList() {
        PeerListListener l = this.listener;
        if (l != null) {
            l.onPeerListChanged(getPeersSnapshot());
        }
    }

    private void notifyStats() {
        PeerListListener l = this.listener;
        if (l != null) {
            l.onStatsChanged(udpSentCount.get(), udpRecvCount.get(),
                    invalidMagicCount.get(), simDroppedCount.get());
        }
    }
}
