package vn.hutech.nhom07.bt01.net;

import vn.hutech.nhom07.bt01.model.NetworkInterfaceInfo;

import java.net.Inet4Address;
import java.net.Inet6Address;
import java.net.InetAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Quét toàn bộ giao diện mạng trên máy bằng java.net.NetworkInterface.
 * Trích xuất IP, prefix length, địa chỉ broadcast và phân loại loopback / private / Tailscale VPN / public.
 */
public final class NetworkInterfaceScanner {

    private NetworkInterfaceScanner() {
    }

    public static List<NetworkInterfaceInfo> scanAll() throws SocketException {
        List<NetworkInterfaceInfo> result = new ArrayList<>();
        Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
        if (interfaces == null) {
            return result;
        }

        for (NetworkInterface nif : Collections.list(interfaces)) {
            boolean isUp = nif.isUp();
            boolean isLoopback = nif.isLoopback();
            boolean isVirtual = nif.isVirtual();
            List<InterfaceAddress> ifaceAddrs = nif.getInterfaceAddresses();

            for (InterfaceAddress ia : ifaceAddrs) {
                InetAddress addr = ia.getAddress();
                if (addr == null) {
                    continue;
                }
                String ipVersion = (addr instanceof Inet4Address) ? "IPv4" : "IPv6";
                String ipText = stripScopeId(addr.getHostAddress());
                int prefix = ia.getNetworkPrefixLength();

                InetAddress bcast = ia.getBroadcast();
                String bcastText;
                if (bcast != null) {
                    bcastText = stripScopeId(bcast.getHostAddress());
                } else if (addr instanceof Inet6Address) {
                    bcastText = "N/A (IPv6 không dùng broadcast)";
                } else if (isLoopback) {
                    bcastText = "N/A (Loopback)";
                } else if (prefix == 32) {
                    bcastText = "N/A (Point-to-Point /32)";
                } else {
                    bcastText = "N/A";
                }

                String classification = classifyAddress(addr, nif.getDisplayName());
                result.add(new NetworkInterfaceInfo(
                        nif.getName(),
                        nif.getDisplayName(),
                        isUp,
                        isLoopback,
                        isVirtual,
                        ipVersion,
                        ipText,
                        prefix,
                        bcastText,
                        classification));
            }
        }
        return result;
    }

    /**
     * Phân loại địa chỉ IP theo chuẩn mạng: Loopback, Link-Local, Tailscale VPN (CGNAT 100.64.0.0/10),
     * Private (RFC 1918 / IPv6 ULA), hoặc Public.
     */
    public static String classifyAddress(InetAddress addr, String displayName) {
        if (addr.isLoopbackAddress()) {
            return "Loopback";
        }
        if (addr.isLinkLocalAddress()) {
            return "Link-Local";
        }
        if (addr.isMulticastAddress()) {
            return "Multicast";
        }
        if (addr instanceof Inet4Address) {
            byte[] raw = addr.getAddress();
            int b0 = raw[0] & 0xFF;
            int b1 = raw[1] & 0xFF;

            // Dải CGNAT RFC 6598 (100.64.0.0/10) mà Tailscale VPN sử dụng
            if (b0 == 100 && b1 >= 64 && b1 <= 127) {
                return "Private / Tailscale VPN (100.64.0.0/10)";
            }
            // RFC 1918 Private IPv4
            if (b0 == 10
                    || (b0 == 172 && b1 >= 16 && b1 <= 31)
                    || (b0 == 192 && b1 == 168)) {
                if (displayName != null && displayName.toLowerCase().contains("tailscale")) {
                    return "Private / Tailscale VPN";
                }
                return "Private (RFC 1918)";
            }
            return "Public";
        } else {
            byte[] raw = addr.getAddress();
            int first = raw[0] & 0xFF;
            // IPv6 Unique Local Address (fc00::/7)
            if ((first & 0xFE) == 0xFC) {
                return "Private (IPv6 ULA)";
            }
            return "Public (IPv6)";
        }
    }

    /**
     * Chọn địa chỉ IPv4 tối ưu để quảng bá cho thành viên khác:
     * Ưu tiên: Tailscale VPN (100.64.0.0/10) -> Private LAN (UP) -> Public IPv4 (UP) -> 127.0.0.1.
     */
    public static String choosePreferredLocalIp(List<NetworkInterfaceInfo> list) {
        for (NetworkInterfaceInfo info : list) {
            if (info.isUp() && info.isIpv4() && info.isTailscaleVpn()) {
                return info.getIpAddress();
            }
        }
        for (NetworkInterfaceInfo info : list) {
            if (info.isUp() && info.isIpv4() && !info.isLoopbackInterface()
                    && info.getClassification().startsWith("Private")) {
                return info.getIpAddress();
            }
        }
        for (NetworkInterfaceInfo info : list) {
            if (info.isUp() && info.isIpv4() && !info.isLoopbackInterface()
                    && info.getClassification().startsWith("Public")) {
                return info.getIpAddress();
            }
        }
        return "127.0.0.1";
    }

    /**
     * Lấy danh sách toàn bộ địa chỉ broadcast IPv4 hợp lệ của các giao diện đang hoạt động,
     * kèm theo 255.255.255.255.
     */
    public static List<InetAddress> getActiveBroadcastAddresses() {
        Set<InetAddress> addresses = new LinkedHashSet<>();
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces != null) {
                for (NetworkInterface nif : Collections.list(interfaces)) {
                    if (!nif.isUp() || nif.isLoopback()) {
                        continue;
                    }
                    for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                        InetAddress bcast = ia.getBroadcast();
                        if (bcast != null) {
                            addresses.add(bcast);
                        }
                    }
                }
            }
        } catch (SocketException ignored) {
        }
        try {
            addresses.add(InetAddress.getByName("255.255.255.255"));
        } catch (Exception ignored) {
        }
        return new ArrayList<>(addresses);
    }

    private static String stripScopeId(String ip) {
        int idx = ip.indexOf('%');
        return idx >= 0 ? ip.substring(0, idx) : ip;
    }
}
