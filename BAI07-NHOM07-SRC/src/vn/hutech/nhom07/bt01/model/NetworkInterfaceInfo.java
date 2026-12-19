package vn.hutech.nhom07.bt01.model;

/**
 * Thông tin một địa chỉ IP gắn trên một giao diện mạng (NetworkInterface).
 */
public class NetworkInterfaceInfo {
    private final String interfaceName;
    private final String displayName;
    private final boolean up;
    private final boolean loopbackInterface;
    private final boolean virtualInterface;
    private final String ipVersion;
    private final String ipAddress;
    private final int prefixLength;
    private final String broadcastAddress;
    private final String classification;

    public NetworkInterfaceInfo(String interfaceName, String displayName, boolean up,
                                boolean loopbackInterface, boolean virtualInterface,
                                String ipVersion, String ipAddress, int prefixLength,
                                String broadcastAddress, String classification) {
        this.interfaceName = interfaceName;
        this.displayName = displayName;
        this.up = up;
        this.loopbackInterface = loopbackInterface;
        this.virtualInterface = virtualInterface;
        this.ipVersion = ipVersion;
        this.ipAddress = ipAddress;
        this.prefixLength = prefixLength;
        this.broadcastAddress = broadcastAddress;
        this.classification = classification;
    }

    public String getInterfaceName() {
        return interfaceName;
    }

    public String getDisplayName() {
        return displayName;
    }

    public boolean isUp() {
        return up;
    }

    public boolean isLoopbackInterface() {
        return loopbackInterface;
    }

    public boolean isVirtualInterface() {
        return virtualInterface;
    }

    public String getIpVersion() {
        return ipVersion;
    }

    public String getIpAddress() {
        return ipAddress;
    }

    public int getPrefixLength() {
        return prefixLength;
    }

    public String getBroadcastAddress() {
        return broadcastAddress;
    }

    public String getClassification() {
        return classification;
    }

    public boolean isIpv4() {
        return "IPv4".equals(ipVersion);
    }

    public boolean isTailscaleVpn() {
        return classification != null && classification.contains("Tailscale");
    }

    @Override
    public String toString() {
        return ipAddress + " (" + interfaceName + " - " + classification + ")";
    }
}
