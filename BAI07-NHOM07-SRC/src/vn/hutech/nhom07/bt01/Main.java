package vn.hutech.nhom07.bt01;

import vn.hutech.nhom07.bt01.protocol.ProtocolConstants;
import vn.hutech.nhom07.bt01.ui.PeerChatFrame;
import vn.hutech.nhom07.bt01.ui.RegistryServerFrame;

import javax.swing.SwingUtilities;
import javax.swing.UIManager;

/**
 * Điểm khởi chạy chính của ứng dụng BT01 - Nhóm 07.
 *
 * Cách chạy:
 * - Mặc định (Peer Chat TCP 6070 / UDP 6071): java -jar BAI07-NHOM07.jar
 * - Chạy Registry Server độc lập (UDP 6071):  java -jar BAI07-NHOM07.jar --registry
 * - Tùy chỉnh cổng để test cục bộ:            java -jar BAI07-NHOM07.jar --name MayB --tcp 6072 --udp 6073
 */
public class Main {

    public static void main(String[] args) {
        boolean registryMode = false;
        int tcpPort = ProtocolConstants.DEFAULT_TCP_PORT;
        int udpPort = ProtocolConstants.DEFAULT_UDP_PORT;
        String displayName = "";

        for (int i = 0; i < args.length; i++) {
            String arg = args[i];
            if ("--registry".equalsIgnoreCase(arg)) {
                registryMode = true;
            } else if ("--tcp".equalsIgnoreCase(arg) && i + 1 < args.length) {
                tcpPort = parsePort(args[++i], tcpPort);
            } else if (("--udp".equalsIgnoreCase(arg) || "--port".equalsIgnoreCase(arg)) && i + 1 < args.length) {
                udpPort = parsePort(args[++i], udpPort);
            } else if ("--name".equalsIgnoreCase(arg) && i + 1 < args.length) {
                displayName = args[++i];
            }
        }

        final boolean runRegistry = registryMode;
        final int finalTcp = tcpPort;
        final int finalUdp = udpPort;
        final String finalName = displayName;

        SwingUtilities.invokeLater(() -> {
            try {
                UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
            } catch (Exception ignored) {
            }
            if (runRegistry) {
                new RegistryServerFrame(finalUdp).setVisible(true);
            } else {
                new PeerChatFrame(finalName, finalTcp, finalUdp).setVisible(true);
            }
        });
    }

    private static int parsePort(String text, int fallback) {
        try {
            int p = Integer.parseInt(text);
            return (p > 0 && p <= 65535) ? p : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }
}
