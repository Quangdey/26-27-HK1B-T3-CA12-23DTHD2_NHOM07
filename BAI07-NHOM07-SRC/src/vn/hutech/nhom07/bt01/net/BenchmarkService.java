package vn.hutech.nhom07.bt01.net;

import vn.hutech.nhom07.bt01.model.BenchmarkSample;
import vn.hutech.nhom07.bt01.protocol.PacketValidationException;
import vn.hutech.nhom07.bt01.protocol.ProtocolConstants;
import vn.hutech.nhom07.bt01.protocol.TcpFrameCodec;
import vn.hutech.nhom07.bt01.protocol.UdpPacketCodec;
import vn.hutech.nhom07.bt01.util.AppLogger;
import vn.hutech.nhom07.bt01.util.CsvExporter;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.File;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * Module đo đạc hiệu năng và kiểm thử thực nghiệm chuẩn cho BT01 (Nhóm 07).
 * - Mọi phép đo thời gian đều dùng System.nanoTime() và đo khứ hồi (RTT) trên cùng 1 đồng hồ.
 * - Xuất tệp CSV tự động trong thư mục logs/ để lập bảng, vẽ biểu đồ và đối chiếu khi demo.
 */
public class BenchmarkService {

    public static final class BenchmarkSummary {
        public final String title;
        public final int sentCount;
        public final int receivedCount;
        public final double minMs;
        public final double avgMs;
        public final double maxMs;
        public final double jitterMs;
        public final double lossPercent;
        public final double totalElapsedMs;
        public final int spikesOver200Ms;
        public final File csvFile;
        public final String reportText;

        public BenchmarkSummary(String title, int sentCount, int receivedCount,
                                double minMs, double avgMs, double maxMs, double jitterMs,
                                double lossPercent, double totalElapsedMs, int spikesOver200Ms,
                                File csvFile, String reportText) {
            this.title = title;
            this.sentCount = sentCount;
            this.receivedCount = receivedCount;
            this.minMs = minMs;
            this.avgMs = avgMs;
            this.maxMs = maxMs;
            this.jitterMs = jitterMs;
            this.lossPercent = lossPercent;
            this.totalElapsedMs = totalElapsedMs;
            this.spikesOver200Ms = spikesOver200Ms;
            this.csvFile = csvFile;
            this.reportText = reportText;
        }
    }

    private final AppLogger logger;

    public BenchmarkService(AppLogger logger) {
        this.logger = logger;
    }

    /**
     * 1. Đo RTT, jitter và tỉ lệ mất gói thực tế qua UDP (cổng đích mặc định 6071).
     */
    public BenchmarkSummary runUdpProbe(String targetHost, int udpPort, int count, int timeoutMs,
                                        String conditionTag, Consumer<String> progress) throws IOException {
        List<BenchmarkSample> samples = new ArrayList<>();
        InetAddress targetAddr = InetAddress.getByName(targetHost);
        byte[] recvBuf = new byte[4096];

        long totalStartNs = System.nanoTime();
        int received = 0;

        try (DatagramSocket ds = new DatagramSocket()) {
            ds.setSoTimeout(timeoutMs);
            for (int seq = 1; seq <= count; seq++) {
                long sentNs = System.nanoTime();
                byte[] pktData = UdpPacketCodec.encode(
                        ProtocolConstants.UDP_PROBE_REQ, seq, sentNs, "PROBE_" + conditionTag);
                ds.send(new DatagramPacket(pktData, pktData.length, targetAddr, udpPort));

                boolean matched = false;
                long deadlineNs = sentNs + (long) timeoutMs * 1_000_000L;
                while (System.nanoTime() < deadlineNs) {
                    long remainMs = Math.max(1L, (deadlineNs - System.nanoTime()) / 1_000_000L);
                    ds.setSoTimeout((int) Math.min(Integer.MAX_VALUE, remainMs));
                    try {
                        DatagramPacket reply = new DatagramPacket(recvBuf, recvBuf.length);
                        ds.receive(reply);
                        UdpPacketCodec.UdpMessage msg = UdpPacketCodec.decode(
                                reply.getData(), reply.getOffset(), reply.getLength());
                        if (msg.getType() == ProtocolConstants.UDP_PROBE_RESP && msg.getSeq() == seq) {
                            double rttMs = (System.nanoTime() - msg.getTimestampNs()) / 1_000_000.0;
                            samples.add(new BenchmarkSample(seq, rttMs, "OK", targetHost + ":" + udpPort));
                            received++;
                            matched = true;
                            break;
                        }
                    } catch (SocketTimeoutException ste) {
                        break;
                    } catch (PacketValidationException ignored) {
                    }
                }
                if (!matched) {
                    samples.add(new BenchmarkSample(seq, -1.0, "LOST", "Timeout " + timeoutMs + "ms"));
                }
                if (progress != null && (seq % Math.max(1, count / 10) == 0 || seq == count)) {
                    progress.accept("UDP Probe: " + seq + "/" + count + " (nhận " + received + ")");
                }
            }
        }

        double totalElapsedMs = (System.nanoTime() - totalStartNs) / 1_000_000.0;
        String meta = String.format(Locale.US,
                "UDP Probe | target=%s:%d | count=%d | condition=%s | magic=%s",
                targetHost, udpPort, count, conditionTag, ProtocolConstants.MAGIC_STRING);
        File csv = CsvExporter.exportSamples("udp_probe_" + sanitizeTag(conditionTag),
                "seq,rtt_ms,status,detail", samples, meta);

        BenchmarkSummary summary = buildSummary("UDP Probe (" + conditionTag + ")", count, received,
                samples, totalElapsedMs, csv);
        logger.info("BENCHMARK", summary.reportText);
        return summary;
    }

    /**
     * 2. Đo RTT TCP trên cùng đích (cổng mặc định 6070), hỗ trợ chế độ giữ kết nối (persistent)
     * hoặc mở kết nối mới cho mỗi lần (mô phỏng bắt tay TCP khi phát hiện thành viên).
     */
    public BenchmarkSummary runTcpProbe(String targetHost, int tcpPort, int count, int timeoutMs,
                                        boolean newConnectionPerProbe, String conditionTag,
                                        Consumer<String> progress) throws IOException {
        List<BenchmarkSample> samples = new ArrayList<>();
        long totalStartNs = System.nanoTime();
        int received = 0;

        if (newConnectionPerProbe) {
            for (int seq = 1; seq <= count; seq++) {
                long sentNs = System.nanoTime();
                try (Socket s = new Socket()) {
                    s.connect(new InetSocketAddress(targetHost, tcpPort), timeoutMs);
                    s.setSoTimeout(timeoutMs);
                    s.setTcpNoDelay(true);
                    DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));
                    DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));

                    TcpFrameCodec.writeFrame(out, ProtocolConstants.TCP_PROBE_REQ,
                            seq, sentNs, "TCP_DISCOVERY_" + conditionTag);
                    TcpFrameCodec.TcpFrame resp = TcpFrameCodec.readFrame(in);
                    if (resp != null && resp.getType() == ProtocolConstants.TCP_PROBE_RESP && resp.getSeq() == seq) {
                        double rttMs = (System.nanoTime() - sentNs) / 1_000_000.0;
                        samples.add(new BenchmarkSample(seq, rttMs, "OK", "NewConn " + targetHost + ":" + tcpPort));
                        received++;
                    } else {
                        samples.add(new BenchmarkSample(seq, -1.0, "FAIL", "No valid response"));
                    }
                } catch (IOException | PacketValidationException e) {
                    samples.add(new BenchmarkSample(seq, -1.0, "ERROR", e.getMessage()));
                }
                if (progress != null && (seq % Math.max(1, count / 10) == 0 || seq == count)) {
                    progress.accept("TCP Discovery/Handshake: " + seq + "/" + count + " (thành công " + received + ")");
                }
            }
        } else {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(targetHost, tcpPort), timeoutMs);
                s.setSoTimeout(timeoutMs);
                s.setTcpNoDelay(true);
                DataOutputStream out = new DataOutputStream(new BufferedOutputStream(s.getOutputStream()));
                DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));

                for (int seq = 1; seq <= count; seq++) {
                    long sentNs = System.nanoTime();
                    try {
                        TcpFrameCodec.writeFrame(out, ProtocolConstants.TCP_PROBE_REQ,
                                seq, sentNs, "TCP_PING_" + conditionTag);
                        TcpFrameCodec.TcpFrame resp = TcpFrameCodec.readFrame(in);
                        if (resp != null && resp.getType() == ProtocolConstants.TCP_PROBE_RESP && resp.getSeq() == seq) {
                            double rttMs = (System.nanoTime() - resp.getTimestampNs()) / 1_000_000.0;
                            samples.add(new BenchmarkSample(seq, rttMs, "OK", "KeepAlive " + targetHost + ":" + tcpPort));
                            received++;
                        } else {
                            samples.add(new BenchmarkSample(seq, -1.0, "FAIL", "Unexpected EOF/frame"));
                            break;
                        }
                    } catch (IOException | PacketValidationException e) {
                        samples.add(new BenchmarkSample(seq, -1.0, "ERROR", e.getMessage()));
                        break;
                    }
                    if (progress != null && (seq % Math.max(1, count / 10) == 0 || seq == count)) {
                        progress.accept("TCP Ping: " + seq + "/" + count + " (nhận " + received + ")");
                    }
                }
            }
        }

        double totalElapsedMs = (System.nanoTime() - totalStartNs) / 1_000_000.0;
        String modeTag = newConnectionPerProbe ? "tcp_discovery_" : "tcp_probe_";
        String meta = String.format(Locale.US,
                "TCP %s | target=%s:%d | count=%d | condition=%s | magic=%s",
                newConnectionPerProbe ? "NewConnDiscovery" : "KeepAliveProbe",
                targetHost, tcpPort, count, conditionTag, ProtocolConstants.MAGIC_STRING);
        File csv = CsvExporter.exportSamples(modeTag + sanitizeTag(conditionTag),
                "seq,rtt_ms,status,detail", samples, meta);

        String title = newConnectionPerProbe
                ? "TCP Discovery - Mở kết nối mới (" + conditionTag + ")"
                : "TCP Probe - Kết nối duy trì (" + conditionTag + ")";
        BenchmarkSummary summary = buildSummary(title, count, received, samples, totalElapsedMs, csv);
        logger.info("BENCHMARK", summary.reportText);
        return summary;
    }

    /**
     * 3. Đo thời gian phát hiện thành viên qua UDP Registry (gửi UDP_REG_QUERY, nhận UDP_REG_LIST)
     * so sánh trực tiếp với TCP Discovery (mở kết nối TCP + bắt tay ứng dụng).
     */
    public BenchmarkSummary runUdpRegistryDiscoveryBenchmark(String registryHost, int udpPort, int trials,
                                                             int timeoutMs, String conditionTag,
                                                             Consumer<String> progress) throws IOException {
        List<BenchmarkSample> samples = new ArrayList<>();
        InetAddress regAddr = InetAddress.getByName(registryHost);
        byte[] recvBuf = new byte[65535];
        long totalStartNs = System.nanoTime();
        int received = 0;

        try (DatagramSocket ds = new DatagramSocket()) {
            ds.setSoTimeout(timeoutMs);
            for (int seq = 1; seq <= trials; seq++) {
                long sentNs = System.nanoTime();
                byte[] query = UdpPacketCodec.encode(
                        ProtocolConstants.UDP_REG_QUERY, seq, sentNs, "BENCHMARK_CLIENT");
                ds.send(new DatagramPacket(query, query.length, regAddr, udpPort));

                boolean ok = false;
                long deadlineNs = sentNs + (long) timeoutMs * 1_000_000L;
                while (System.nanoTime() < deadlineNs) {
                    long remainMs = Math.max(1L, (deadlineNs - System.nanoTime()) / 1_000_000L);
                    ds.setSoTimeout((int) Math.min(Integer.MAX_VALUE, remainMs));
                    try {
                        DatagramPacket reply = new DatagramPacket(recvBuf, recvBuf.length);
                        ds.receive(reply);
                        UdpPacketCodec.UdpMessage msg = UdpPacketCodec.decode(
                                reply.getData(), reply.getOffset(), reply.getLength());
                        if (msg.getType() == ProtocolConstants.UDP_REG_LIST && msg.getSeq() == seq) {
                            double ms = (System.nanoTime() - sentNs) / 1_000_000.0;
                            int peersCount = countNonEmptyLines(msg.getPayloadAsUtf8());
                            samples.add(new BenchmarkSample(seq, ms, "OK", "peers=" + peersCount));
                            received++;
                            ok = true;
                            break;
                        }
                    } catch (SocketTimeoutException ste) {
                        break;
                    } catch (PacketValidationException ignored) {
                    }
                }
                if (!ok) {
                    samples.add(new BenchmarkSample(seq, -1.0, "TIMEOUT", "No UDP_REG_LIST"));
                }
                if (progress != null) {
                    progress.accept("UDP Registry Discovery: " + seq + "/" + trials);
                }
            }
        }

        double totalElapsedMs = (System.nanoTime() - totalStartNs) / 1_000_000.0;
        String meta = String.format(Locale.US,
                "UDP Registry Discovery | registry=%s:%d | trials=%d | condition=%s",
                registryHost, udpPort, trials, conditionTag);
        File csv = CsvExporter.exportSamples("udp_discovery_" + sanitizeTag(conditionTag),
                "trial,discovery_ms,status,detail", samples, meta);
        BenchmarkSummary summary = buildSummary("UDP Registry Discovery (" + conditionTag + ")",
                trials, received, samples, totalElapsedMs, csv);
        logger.info("BENCHMARK", summary.reportText);
        return summary;
    }

    /**
     * 4. Thử nghiệm thực tế cho Câu hỏi phân tích 1 (BT01):
     * So sánh gửi UDP Broadcast (255.255.255.255:6071) với Unicast tới IP Tailscale (100.x.y.z:6071).
     */
    public String runTailscaleBroadcastExperiment(String remoteTailscaleIp, int udpPort, int packets,
                                                  int timeoutMs, Consumer<String> progress) throws IOException {
        List<BenchmarkSample> samples = new ArrayList<>();
        byte[] recvBuf = new byte[4096];
        int bcastReceived = 0;
        int unicastReceived = 0;

        InetAddress bcastAddr = InetAddress.getByName("255.255.255.255");
        InetAddress remoteAddr = InetAddress.getByName(remoteTailscaleIp);

        try (DatagramSocket ds = new DatagramSocket()) {
            ds.setBroadcast(true);
            ds.setSoTimeout(timeoutMs);

            // Pha 1: Broadcast tới 255.255.255.255:6071 (chỉ tính phản hồi đến từ remoteTailscaleIp)
            for (int i = 1; i <= packets; i++) {
                long sentNs = System.nanoTime();
                byte[] pkt = UdpPacketCodec.encode(ProtocolConstants.UDP_PROBE_REQ, i, sentNs, "BCAST_TEST");
                ds.send(new DatagramPacket(pkt, pkt.length, bcastAddr, udpPort));

                boolean gotFromRemote = false;
                long deadlineNs = sentNs + (long) timeoutMs * 1_000_000L;
                while (System.nanoTime() < deadlineNs) {
                    long remainMs = Math.max(1L, (deadlineNs - System.nanoTime()) / 1_000_000L);
                    ds.setSoTimeout((int) Math.min(Integer.MAX_VALUE, remainMs));
                    try {
                        DatagramPacket reply = new DatagramPacket(recvBuf, recvBuf.length);
                        ds.receive(reply);
                        String fromIp = reply.getAddress().getHostAddress();
                        UdpPacketCodec.UdpMessage msg = UdpPacketCodec.decode(
                                reply.getData(), reply.getOffset(), reply.getLength());
                        if (msg.getType() == ProtocolConstants.UDP_PROBE_RESP
                                && msg.getSeq() == i
                                && fromIp.equals(remoteAddr.getHostAddress())) {
                            double rttMs = (System.nanoTime() - msg.getTimestampNs()) / 1_000_000.0;
                            samples.add(new BenchmarkSample(i, rttMs, "BCAST_OK", fromIp));
                            bcastReceived++;
                            gotFromRemote = true;
                            break;
                        }
                    } catch (SocketTimeoutException ste) {
                        break;
                    } catch (PacketValidationException ignored) {
                    }
                }
                if (!gotFromRemote) {
                    samples.add(new BenchmarkSample(i, -1.0, "BCAST_NO_REPLY", "255.255.255.255 -> " + remoteTailscaleIp));
                }
                if (progress != null) {
                    progress.accept("Thử nghiệm Broadcast: " + i + "/" + packets);
                }
            }

            // Pha 2: Unicast trực tiếp tới IP Tailscale
            for (int i = 1; i <= packets; i++) {
                int seq = packets + i;
                long sentNs = System.nanoTime();
                byte[] pkt = UdpPacketCodec.encode(ProtocolConstants.UDP_PROBE_REQ, seq, sentNs, "UNICAST_TEST");
                ds.send(new DatagramPacket(pkt, pkt.length, remoteAddr, udpPort));

                boolean gotReply = false;
                long deadlineNs = sentNs + (long) timeoutMs * 1_000_000L;
                while (System.nanoTime() < deadlineNs) {
                    long remainMs = Math.max(1L, (deadlineNs - System.nanoTime()) / 1_000_000L);
                    ds.setSoTimeout((int) Math.min(Integer.MAX_VALUE, remainMs));
                    try {
                        DatagramPacket reply = new DatagramPacket(recvBuf, recvBuf.length);
                        ds.receive(reply);
                        UdpPacketCodec.UdpMessage msg = UdpPacketCodec.decode(
                                reply.getData(), reply.getOffset(), reply.getLength());
                        if (msg.getType() == ProtocolConstants.UDP_PROBE_RESP && msg.getSeq() == seq) {
                            double rttMs = (System.nanoTime() - msg.getTimestampNs()) / 1_000_000.0;
                            samples.add(new BenchmarkSample(seq, rttMs, "UNICAST_OK", remoteTailscaleIp));
                            unicastReceived++;
                            gotReply = true;
                            break;
                        }
                    } catch (SocketTimeoutException ste) {
                        break;
                    } catch (PacketValidationException ignored) {
                    }
                }
                if (!gotReply) {
                    samples.add(new BenchmarkSample(seq, -1.0, "UNICAST_LOST", remoteTailscaleIp));
                }
                if (progress != null) {
                    progress.accept("Thử nghiệm Unicast Tailscale: " + i + "/" + packets);
                }
            }
        }

        File csv = CsvExporter.exportSamples("tailscale_broadcast_vs_unicast",
                "seq,rtt_ms,status,detail", samples,
                "Tailscale Broadcast vs Unicast | remote=" + remoteTailscaleIp + ":" + udpPort);

        String report = String.format(Locale.US,
                "=== THỬ NGHIỆM BROADCAST TRÊN TAILSCALE VPN ===\n"
                        + "Đích kiểm chứng: %s:%d (%d gói mỗi chế độ)\n"
                        + "- UDP Broadcast (255.255.255.255:%d): nhận %d/%d gói từ máy đích (tỉ lệ nhận %.1f%%)\n"
                        + "- UDP Unicast   (%s:%d): nhận %d/%d gói từ máy đích (tỉ lệ nhận %.1f%%)\n"
                        + "File CSV đã lưu: %s\n",
                remoteTailscaleIp, udpPort, packets,
                udpPort, bcastReceived, packets, 100.0 * bcastReceived / Math.max(1, packets),
                remoteTailscaleIp, udpPort, unicastReceived, packets, 100.0 * unicastReceived / Math.max(1, packets),
                csv.getAbsolutePath());
        logger.info("BENCHMARK", report.replace('\n', ' '));
        return report;
    }

    /**
     * 5. Gửi gói UDP và khung TCP cố ý sai mã định danh ("XXXX" thay vì "G071") để chứng minh
     * cơ chế kiểm tra header hoạt động chính xác và ghi log loại bỏ.
     */
    public String sendInvalidMagicTest(String targetHost, int tcpPort, int udpPort) {
        StringBuilder sb = new StringBuilder();
        sb.append("=== KIỂM THỬ LỌC GÓI SAI ĐỊNH DANH (GỬI 'XXXX' THAY VÌ 'G071') ===\n");
        try (DatagramSocket ds = new DatagramSocket()) {
            byte[] badUdp = UdpPacketCodec.encodeWithCustomMagic(
                    "XXXX", ProtocolConstants.UDP_ANNOUNCE, 999, System.nanoTime(), "INVALID_TEST");
            ds.send(new DatagramPacket(badUdp, badUdp.length, InetAddress.getByName(targetHost), udpPort));
            sb.append("- Đã gửi gói UDP sai header 'XXXX' tới ").append(targetHost).append(":").append(udpPort)
                    .append(" -> Kiểm tra Nhật ký máy đích phải có [DROP-INVALID-MAGIC].\n");
        } catch (IOException e) {
            sb.append("- Lỗi gửi UDP sai header: ").append(e.getMessage()).append('\n');
        }

        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(targetHost, tcpPort), 3_000);
            DataOutputStream out = new DataOutputStream(s.getOutputStream());
            TcpFrameCodec.writeInvalidMagicFrame(out, "XXXX",
                    ProtocolConstants.TCP_PROBE_REQ, 999, System.nanoTime(), "INVALID_TEST");
            sb.append("- Đã gửi khung TCP sai header 'XXXX' tới ").append(targetHost).append(":").append(tcpPort)
                    .append(" -> Kiểm tra Nhật ký máy đích phải có [DROP-INVALID-MAGIC] và đóng kết nối.\n");
        } catch (IOException e) {
            sb.append("- Lỗi gửi TCP sai header: ").append(e.getMessage()).append('\n');
        }
        logger.info("TEST-MAGIC", "Đã gửi gói kiểm thử sai định danh 'XXXX' tới " + targetHost);
        return sb.toString();
    }

    /**
     * Bảng tính toán số gói tin & số kết nối cho N máy (tham khảo Câu hỏi phân tích 2 của BT01).
     */
    public static String buildScalingComparisonTable() {
        int[] ns = {2, 5, 10, 20, 50, 100};
        StringBuilder sb = new StringBuilder();
        sb.append("=== SO SÁNH CHI PHÍ PHÁT HIỆN THÀNH VIÊN VỚI N MÁY (CHU KỲ 3 GIÂY) ===\n");
        sb.append(String.format("%-6s | %-18s | %-18s | %-20s | %-20s%n",
                "N máy", "UDP Broadcast/3s", "UDP Registry/3s", "TCP Mesh kết nối", "TCP 3-way handshake"));
        sb.append("-----------------------------------------------------------------------------------------\n");
        for (int n : ns) {
            int udpBcast = n;             // Mỗi máy gửi 1 gói broadcast mỗi 3s
            int udpReg = 2 * n;           // Mỗi máy gửi 1 REGISTER + nhận 1 LIST từ Registry
            int tcpPairs = n * (n - 1) / 2; // Số kết nối TCP song công giữa mọi cặp máy
            int tcpHandshakePackets = tcpPairs * 3; // 3 gói SYN/SYN-ACK/ACK để thiết lập
            sb.append(String.format("%-6d | %-18d | %-18d | %-20d | %-20d%n",
                    n, udpBcast, udpReg, tcpPairs, tcpHandshakePackets));
        }
        return sb.toString();
    }

    private BenchmarkSummary buildSummary(String title, int sent, int received,
                                          List<BenchmarkSample> samples, double totalElapsedMs, File csvFile) {
        double min = Double.MAX_VALUE;
        double max = 0.0;
        double sum = 0.0;
        double jitterSum = 0.0;
        double prev = -1.0;
        int jitterCount = 0;
        int spikes = 0;

        for (BenchmarkSample s : samples) {
            if ("OK".equals(s.getStatus()) && s.getValueMs() >= 0.0) {
                double v = s.getValueMs();
                min = Math.min(min, v);
                max = Math.max(max, v);
                sum += v;
                if (v > 200.0) {
                    spikes++;
                }
                if (prev >= 0.0) {
                    jitterSum += Math.abs(v - prev);
                    jitterCount++;
                }
                prev = v;
            }
        }

        if (received == 0) {
            min = 0.0;
        }
        double avg = received > 0 ? (sum / received) : 0.0;
        double jitter = jitterCount > 0 ? (jitterSum / jitterCount) : 0.0;
        double lossPct = sent > 0 ? (100.0 * (sent - received) / sent) : 0.0;

        String text = String.format(Locale.US,
                "=== %s ===\n"
                        + "- Đã gửi: %d | Nhận thành công: %d | Mất gói thực tế: %.2f%%\n"
                        + "- RTT / Thời gian (ms): Min = %.3f | Trung bình = %.3f | Max = %.3f | Jitter = %.3f\n"
                        + "- Số lần độ trễ > 200 ms: %d | Tổng thời gian phiên đo: %.1f ms (%.3f s)\n"
                        + "- Tệp CSV: %s\n",
                title, sent, received, lossPct, min, avg, max, jitter,
                spikes, totalElapsedMs, totalElapsedMs / 1000.0, csvFile.getAbsolutePath());

        return new BenchmarkSummary(title, sent, received, min, avg, max, jitter,
                lossPct, totalElapsedMs, spikes, csvFile, text);
    }

    private int countNonEmptyLines(String text) {
        if (text == null || text.trim().isEmpty()) {
            return 0;
        }
        int c = 0;
        for (String line : text.split("\\r?\\n")) {
            if (!line.trim().isEmpty()) {
                c++;
            }
        }
        return c;
    }

    private String sanitizeTag(String s) {
        if (s == null || s.trim().isEmpty()) {
            return "run";
        }
        return s.trim().replaceAll("[^a-zA-Z0-9_-]", "_");
    }
}
