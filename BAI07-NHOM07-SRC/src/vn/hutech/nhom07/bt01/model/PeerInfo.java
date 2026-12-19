package vn.hutech.nhom07.bt01.model;

import java.util.Objects;

/**
 * Thông tin một thành viên (peer) đang hoạt động trong mạng LAN hoặc qua Tailscale Registry.
 */
public class PeerInfo {
    private final String peerId;
    private volatile String displayName;
    private volatile String ipAddress;
    private volatile int tcpPort;
    private volatile String discoverySource; // "LAN Broadcast" hoặc "UDP Registry"
    private volatile long firstSeenMs;
    private volatile long lastSeenMs;

    public PeerInfo(String peerId, String displayName, String ipAddress, int tcpPort,
                    String discoverySource, long nowMs) {
        this.peerId = peerId;
        this.displayName = displayName;
        this.ipAddress = ipAddress;
        this.tcpPort = tcpPort;
        this.discoverySource = discoverySource;
        this.firstSeenMs = nowMs;
        this.lastSeenMs = nowMs;
    }

    public String getPeerId() {
        return peerId;
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public String getIpAddress() {
        return ipAddress;
    }

    public void setIpAddress(String ipAddress) {
        this.ipAddress = ipAddress;
    }

    public int getTcpPort() {
        return tcpPort;
    }

    public void setTcpPort(int tcpPort) {
        this.tcpPort = tcpPort;
    }

    public String getDiscoverySource() {
        return discoverySource;
    }

    public void setDiscoverySource(String discoverySource) {
        this.discoverySource = discoverySource;
    }

    public long getFirstSeenMs() {
        return firstSeenMs;
    }

    public long getLastSeenMs() {
        return lastSeenMs;
    }

    public void touch(long nowMs) {
        this.lastSeenMs = nowMs;
    }

    public long getIdleSeconds(long nowMs) {
        return Math.max(0L, (nowMs - lastSeenMs) / 1000L);
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof PeerInfo)) return false;
        PeerInfo peerInfo = (PeerInfo) o;
        return Objects.equals(peerId, peerInfo.peerId);
    }

    @Override
    public int hashCode() {
        return Objects.hash(peerId);
    }

    @Override
    public String toString() {
        return displayName + " (" + ipAddress + ":" + tcpPort + ") [" + discoverySource + "]";
    }
}
