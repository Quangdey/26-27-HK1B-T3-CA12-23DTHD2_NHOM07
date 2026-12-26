package g07.chat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintStream;
import java.io.PrintWriter;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Client phòng chat nhiều phòng - Nhóm 07 (BT03).
 * - Có đúng 2 tuyến:
 *   1) Tuyến chính (Client-Input): đọc bàn phím, xử lý /auto n và gửi tới Server.
 *   2) Tuyến phụ (Client-Receiver): liên tục nhận và in tin từ Server, đếm tin /auto từ các máy khác.
 * - Hỗ trợ tìm Server bằng UDP broadcast "WHERE_IS_CHAT_G07" (có setSoTimeout) và khắc phục
 *   bằng phân giải tên máy (VPN / tệp hosts) qua InetAddress.
 * - Báo rõ khi mất kết nối và cho phép kết nối lại (R6).
 */
public class ChatClient {
    private static final String INTERNAL_PING = "__PING__";
    private static final String INTERNAL_PONG = "__PONG__";

    // Khớp định dạng tin nhắn /auto: [<phòng>] <tên>: AUTO #<seq>/<total>
    private static final Pattern AUTO_MSG_PATTERN =
            Pattern.compile("^\\[([^\\]]+)]\\s+([^:]+):\\s+AUTO #(\\d+)/(\\d+)$");

    private final BufferedReader consoleIn;
    private final Object outLock = new Object();

    private Socket socket;
    private BufferedReader serverIn;
    private PrintWriter serverOut;
    private Thread receiverThread;

    private String serverHost;
    private int serverTcpPort;

    private volatile boolean connected = false;
    private volatile boolean userQuitting = false;
    private volatile String myNick = null;
    private volatile String currentRoom = null;

    // Theo dõi thống kê tin /auto nhận từ các máy khác
    private final Object autoStatsLock = new Object();
    private final Map<String, List<Integer>> autoSeqBySender = new LinkedHashMap<>();
    private final Map<String, Integer> autoExpectedBySender = new LinkedHashMap<>();
    private long lastAutoReceivedAt = 0L;

    public ChatClient() {
        this.consoleIn = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
    }

    public void run(String initialHost, int initialTcpPort, int udpPort, boolean tryUdpFirst) {
        Thread.currentThread().setName("Client-Input");

        System.out.println("============================================================");
        System.out.println(Config.GREETING + " - CLIENT PHÒNG CHAT");
        System.out.println("Lệnh hỗ trợ: /nick <tên>, /rooms, /join <phòng>, /who, /whois <tên>,");
        System.out.println("             /pm <tên> <nội dung>, /auto <n>, /leave, /quit");
        System.out.println("============================================================");

        try {
            if (tryUdpFirst) {
                DiscoveryResult discovered = discoverServerViaUdp(udpPort);
                if (discovered != null) {
                    this.serverHost = discovered.host;
                    this.serverTcpPort = discovered.tcpPort;
                } else {
                    if (!promptForServerAddress(initialTcpPort)) {
                        return;
                    }
                }
            } else if (initialHost != null && !initialHost.isEmpty()) {
                this.serverHost = initialHost;
                this.serverTcpPort = initialTcpPort;
            } else {
                System.out.print("Chọn cách tìm Server: nhập 'udp' để tìm bằng UDP broadcast ("
                        + Config.UDP_DISCOVERY_REQUEST + "), hoặc nhập trực tiếp IP/tên máy Server: ");
                System.out.flush();
                String choice = consoleIn.readLine();
                if (choice == null) {
                    return;
                }
                choice = choice.trim();
                if ("udp".equalsIgnoreCase(choice)) {
                    DiscoveryResult discovered = discoverServerViaUdp(udpPort);
                    if (discovered != null) {
                        this.serverHost = discovered.host;
                        this.serverTcpPort = discovered.tcpPort;
                    } else if (!promptForServerAddress(initialTcpPort)) {
                        return;
                    }
                } else if (!choice.isEmpty()) {
                    this.serverHost = choice;
                    this.serverTcpPort = initialTcpPort;
                } else if (!promptForServerAddress(initialTcpPort)) {
                    return;
                }
            }

            while (!userQuitting) {
                if (!connectToServer(this.serverHost, this.serverTcpPort)) {
                    if (!askReconnectOrChangeServer(udpPort)) {
                        break;
                    }
                    continue;
                }

                // Tuyến chính đọc bàn phím và gửi lệnh
                inputLoop();

                closeConnection();

                if (userQuitting) {
                    break;
                }

                // Mất kết nối bất ngờ -> cho phép kết nối lại (R6)
                if (!askReconnectOrChangeServer(udpPort)) {
                    break;
                }
            }
        } catch (IOException e) {
            System.err.println("[LỖI] Lỗi đọc bàn phím: " + e.getMessage());
        } finally {
            closeConnection();
            System.out.println("Đã thoát chương trình Client.");
        }
    }

    private boolean promptForServerAddress(int defaultTcpPort) throws IOException {
        System.out.print("Nhập IP hoặc tên máy Server (tên VPN / tệp hosts) để phân giải bằng InetAddress: ");
        System.out.flush();
        String host = consoleIn.readLine();
        if (host == null || host.trim().isEmpty()) {
            return false;
        }
        System.out.print("Nhập cổng TCP Server (Enter để dùng mặc định " + defaultTcpPort + "): ");
        System.out.flush();
        String portStr = consoleIn.readLine();
        int port = defaultTcpPort;
        if (portStr != null && !portStr.trim().isEmpty()) {
            try {
                port = Integer.parseInt(portStr.trim());
            } catch (NumberFormatException e) {
                System.out.println("Cổng không hợp lệ, dùng mặc định " + defaultTcpPort);
            }
        }
        this.serverHost = host.trim();
        this.serverTcpPort = port;
        return true;
    }

    /**
     * Yêu cầu nâng cao: Tìm Server bằng UDP broadcast "WHERE_IS_CHAT_G07" với setSoTimeout().
     */
    private DiscoveryResult discoverServerViaUdp(int udpPort) {
        String udpRequestPacket = Config.wrapPacket(Config.UDP_DISCOVERY_REQUEST);
        System.out.println("[UDP Discovery] Đang gửi broadcast '" + udpRequestPacket
                + "' tới cổng UDP " + udpPort + " (timeout " + Config.UDP_DISCOVERY_TIMEOUT_MS + " ms)...");
        try (DatagramSocket udpSocket = new DatagramSocket()) {
            udpSocket.setBroadcast(true);
            udpSocket.setSoTimeout(Config.UDP_DISCOVERY_TIMEOUT_MS);

            byte[] reqBytes = udpRequestPacket.getBytes(StandardCharsets.UTF_8);
            Set<InetAddress> broadcastTargets = collectBroadcastAddresses();
            for (InetAddress target : broadcastTargets) {
                try {
                    DatagramPacket packet = new DatagramPacket(reqBytes, reqBytes.length, target, udpPort);
                    udpSocket.send(packet);
                } catch (IOException ignored) {
                }
            }

            byte[] respBuf = new byte[512];
            DatagramPacket respPacket = new DatagramPacket(respBuf, respBuf.length);
            udpSocket.receive(respPacket);

            String rawResp = new String(respPacket.getData(), respPacket.getOffset(), respPacket.getLength(),
                    StandardCharsets.UTF_8).trim();
            if (!Config.hasValidHeader(rawResp)) {
                System.out.println("[UDP Discovery] Bỏ qua gói phản hồi không đúng header " + Config.PACKET_HEADER + ": '" + rawResp + "'");
                return null;
            }
            String resp = Config.unwrapPacket(rawResp);
            String foundIp = respPacket.getAddress().getHostAddress();
            int foundPort = Config.DEFAULT_TCP_PORT;
            int idx = resp.indexOf("TCP=");
            if (idx >= 0) {
                try {
                    foundPort = Integer.parseInt(resp.substring(idx + 4).trim());
                } catch (NumberFormatException ignored) {
                }
            }
            System.out.println("[UDP Discovery] THÀNH CÔNG! Nhận gói '" + rawResp + "' từ "
                    + foundIp + ":" + respPacket.getPort() + " (cùng mạng LAN).");
            return new DiscoveryResult(foundIp, foundPort);
        } catch (SocketTimeoutException ste) {
            System.out.println("[UDP Discovery] THẤT BẠI (timeout " + Config.UDP_DISCOVERY_TIMEOUT_MS + " ms): "
                    + "Không nhận được phản hồi từ Server.");
            System.out.println("[UDP Discovery] Giải thích: Gói UDP broadcast chỉ đi trong cùng mạng LAN và bị router chặn giữa 2 mạng khác nhau.");
            System.out.println("[UDP Discovery] Khắc phục: Kết nối trực tiếp theo tên máy (VPN / tệp hosts) hoặc IP, phân giải bằng InetAddress.");
            return null;
        } catch (IOException e) {
            System.out.println("[UDP Discovery] Lỗi gửi/nhận UDP: " + e.getMessage());
            return null;
        }
    }

    private Set<InetAddress> collectBroadcastAddresses() {
        Set<InetAddress> targets = new LinkedHashSet<>();
        try {
            targets.add(InetAddress.getByName("255.255.255.255"));
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface nif = interfaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) {
                    continue;
                }
                for (InterfaceAddress ia : nif.getInterfaceAddresses()) {
                    InetAddress bc = ia.getBroadcast();
                    if (bc != null) {
                        targets.add(bc);
                    }
                }
            }
        } catch (IOException ignored) {
        }
        return targets;
    }

    private boolean connectToServer(String host, int tcpPort) {
        try {
            System.out.println("[Kết nối] Đang phân giải tên máy/IP '" + host + "' bằng InetAddress...");
            InetAddress resolvedServer = InetAddress.getByName(host);
            System.out.println("[Kết nối] Đã phân giải Server: HostName=" + resolvedServer.getHostName()
                    + " | IP=" + resolvedServer.getHostAddress() + " | Port=" + tcpPort);

            Socket s = new Socket();
            s.connect(new InetSocketAddress(resolvedServer, tcpPort), Config.TCP_CONNECT_TIMEOUT_MS);
            s.setSoTimeout(Config.CLIENT_READ_TIMEOUT_MS);
            s.setKeepAlive(true);

            this.socket = s;
            this.serverIn = new BufferedReader(new InputStreamReader(s.getInputStream(), StandardCharsets.UTF_8));
            this.serverOut = new PrintWriter(new OutputStreamWriter(s.getOutputStream(), StandardCharsets.UTF_8), true);
            this.connected = true;
            this.myNick = null;
            this.currentRoom = null;
            resetAutoStats();

            // R4: In địa chỉ cục bộ của Client và địa chỉ Server đã phân giải
            System.out.println("------------------------------------------------------------");
            System.out.println("[CLIENT] Kết nối TCP thành công!");
            System.out.println("[CLIENT] Địa chỉ cục bộ Client (Socket.getLocalAddress()): "
                    + s.getLocalAddress().getHostAddress() + ":" + s.getLocalPort());
            System.out.println("[CLIENT] Địa chỉ Server đã phân giải (InetAddress)       : "
                    + s.getInetAddress().getHostName() + " (" + s.getInetAddress().getHostAddress() + "):" + s.getPort());
            System.out.println("------------------------------------------------------------");

            // Tuyến phụ: nhận và in tin từ Server
            receiverThread = new Thread(this::receiveLoop, "Client-Receiver");
            receiverThread.start();
            return true;
        } catch (IOException e) {
            System.out.println("[LỖI KẾT NỐI] Không thể kết nối tới " + host + ":" + tcpPort + " - " + e.getMessage());
            return false;
        }
    }

    private void inputLoop() throws IOException {
        while (connected && !userQuitting) {
            String input = consoleIn.readLine();
            if (input == null) {
                userQuitting = true;
                break;
            }
            if (!connected) {
                break;
            }
            String trimmed = input.trim();
            if (trimmed.isEmpty()) {
                continue;
            }

            if (trimmed.toLowerCase().startsWith("/auto")) {
                handleAutoCommand(trimmed);
                continue;
            }

            if ("/quit".equalsIgnoreCase(trimmed)) {
                userQuitting = true;
                sendToServer("/quit");
                break;
            }

            sendToServer(trimmed);
        }
    }

    /**
     * Chế độ tự động /auto n: gửi n tin có số thứ tự liên tiếp, khoảng cách 50 ms,
     * sau đó chờ ngắn để tổng hợp số tin nhận được từ các máy khác.
     */
    private void handleAutoCommand(String trimmed) {
        String[] parts = trimmed.split("\\s+");
        if (parts.length != 2) {
            System.out.println("[Client] Cú pháp: /auto <n> (ví dụ: /auto 20)");
            return;
        }
        int n;
        try {
            n = Integer.parseInt(parts[1]);
        } catch (NumberFormatException e) {
            System.out.println("[Client] Số lượng tin không hợp lệ: " + parts[1]);
            return;
        }
        if (n <= 0) {
            System.out.println("[Client] n phải lớn hơn 0.");
            return;
        }
        if (myNick == null) {
            System.out.println("[Client] Bạn cần đặt tên bằng /nick <tên> trước khi chạy /auto.");
            return;
        }
        if (currentRoom == null) {
            System.out.println("[Client] Bạn cần vào phòng (ví dụ /join lop) trước khi chạy /auto.");
            return;
        }

        System.out.println("[AUTO] Bắt đầu gửi " + n + " tin liên tiếp (khoảng cách "
                + Config.AUTO_INTERVAL_MS + " ms) trong phòng '" + currentRoom + "'...");
        for (int i = 1; i <= n && connected; i++) {
            sendToServer("AUTO #" + i + "/" + n);
            if (i < n) {
                try {
                    Thread.sleep(Config.AUTO_INTERVAL_MS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
        }
        System.out.println("[AUTO] Đã gửi xong " + n + " tin. Đang chờ nhận nốt tin từ các máy khác...");

        // Chờ đến khi yên ắng 2 giây sau tin AUTO cuối cùng (tối đa 8 giây) rồi in thống kê
        long waitStart = System.currentTimeMillis();
        while (connected) {
            long now = System.currentTimeMillis();
            long lastRx;
            synchronized (autoStatsLock) {
                lastRx = lastAutoReceivedAt;
            }
            if (lastRx > 0 && (now - lastRx) >= 2000L) {
                break;
            }
            if (lastRx == 0 && (now - waitStart) >= 2500L) {
                break;
            }
            if ((now - waitStart) >= 8000L) {
                break;
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        printAutoSummary(n);
    }

    private void receiveLoop() {
        try {
            String rawLine;
            while (connected && (rawLine = serverIn.readLine()) != null) {
                if (!Config.hasValidHeader(rawLine)) {
                    System.out.println("[CLIENT] Bỏ qua gói tin không có header " + Config.PACKET_HEADER + ": " + rawLine);
                    continue;
                }
                String line = Config.unwrapPacket(rawLine);
                if (INTERNAL_PING.equals(line)) {
                    sendToServer(INTERNAL_PONG);
                    continue;
                }

                updateClientStateFromResponse(line);
                trackAutoMessage(line);

                System.out.println(line);
            }
        } catch (SocketTimeoutException ste) {
            if (!userQuitting) {
                System.out.println("\n[MẤT KẾT NỐI] Quá thời gian chờ phản hồi từ Server (timeout "
                        + Config.CLIENT_READ_TIMEOUT_MS + " ms).");
            }
        } catch (IOException e) {
            if (!userQuitting) {
                System.out.println("\n[MẤT KẾT NỐI] Mất kết nối tới Server: " + e.getMessage());
            }
        } finally {
            boolean unexpected = !userQuitting && connected;
            connected = false;
            if (unexpected) {
                System.out.println("[MẤT KẾT NỐI] Nhấn Enter để chọn kết nối lại hoặc gõ /quit để thoát.");
            }
        }
    }

    private void updateClientStateFromResponse(String line) {
        if (line.startsWith("OK Đã đặt tên: ")) {
            myNick = line.substring("OK Đã đặt tên: ".length()).trim();
        } else if (line.startsWith("OK Đã vào phòng ")) {
            currentRoom = line.substring("OK Đã vào phòng ".length()).trim();
            resetAutoStats();
        } else if (line.startsWith("OK Đã ở trong phòng ")) {
            currentRoom = line.substring("OK Đã ở trong phòng ".length()).trim();
        } else if (line.startsWith("OK Đã rời phòng ")) {
            currentRoom = null;
            resetAutoStats();
        }
    }

    private void trackAutoMessage(String line) {
        // Bỏ qua các dòng lịch sử khi mới vào phòng
        if (line.startsWith("HISTORY ")) {
            return;
        }
        Matcher m = AUTO_MSG_PATTERN.matcher(line);
        if (!m.matches()) {
            return;
        }
        String sender = m.group(2).trim();
        int seq = Integer.parseInt(m.group(3));
        int expectedTotal = Integer.parseInt(m.group(4));

        // Chỉ đếm tin nhận được từ các máy khác (không tính tin của chính mình)
        if (myNick != null && myNick.equals(sender)) {
            return;
        }

        synchronized (autoStatsLock) {
            List<Integer> list = autoSeqBySender.computeIfAbsent(sender, k -> new ArrayList<>());
            // Nếu người gửi bắt đầu lượt /auto mới (seq == 1 và đã có dữ liệu cũ), làm mới danh sách của người đó
            if (seq == 1 && !list.isEmpty()) {
                list.clear();
            }
            list.add(seq);
            autoExpectedBySender.put(sender, expectedTotal);
            lastAutoReceivedAt = System.currentTimeMillis();
        }
    }

    private void resetAutoStats() {
        synchronized (autoStatsLock) {
            autoSeqBySender.clear();
            autoExpectedBySender.clear();
            lastAutoReceivedAt = 0L;
        }
    }

    private void printAutoSummary(int mySentCount) {
        synchronized (autoStatsLock) {
            System.out.println("================ KẾT QUẢ THỐNG KÊ /auto ================");
            int otherSenders = autoSeqBySender.size();
            int totalReceived = 0;
            boolean allValid = true;

            if (otherSenders == 0) {
                System.out.println("Chưa nhận được tin AUTO nào từ các máy khác.");
            } else {
                for (Map.Entry<String, List<Integer>> entry : autoSeqBySender.entrySet()) {
                    String sender = entry.getKey();
                    List<Integer> seqs = entry.getValue();
                    int expected = autoExpectedBySender.getOrDefault(sender, mySentCount);
                    totalReceived += seqs.size();

                    boolean inOrder = isStrictSequence(seqs, expected);
                    if (!inOrder) {
                        allValid = false;
                    }
                    String status = inOrder
                            ? "ĐÚNG THỨ TỰ (1.." + expected + ")"
                            : "LỖI (thiếu hoặc sai thứ tự: " + seqs + ")";
                    System.out.println(" - Từ '" + sender + "': nhận " + seqs.size() + "/" + expected + " tin | " + status);
                }
            }

            int expectedTotal = mySentCount * otherSenders;
            System.out.println("Tổng số tin nhận từ các máy khác: " + totalReceived
                    + " (công thức " + mySentCount + " x " + otherSenders + " máy khác = " + expectedTotal + ")");
            if (otherSenders > 0 && totalReceived == expectedTotal && allValid) {
                System.out.println("ĐÁNH GIÁ: ĐỦ TIN VÀ ĐÚNG THỨ TỰ TỪNG NGƯỜI GỬI.");
            } else if (otherSenders > 0) {
                System.out.println("ĐÁNH GIÁ: PHÁT HIỆN THIẾU TIN HOẶC SAI THỨ TỰ!");
            }
            System.out.println("========================================================");
        }
    }

    private boolean isStrictSequence(List<Integer> seqs, int expected) {
        if (seqs.size() != expected) {
            return false;
        }
        for (int i = 0; i < expected; i++) {
            if (seqs.get(i) != i + 1) {
                return false;
            }
        }
        return true;
    }

    private void sendToServer(String line) {
        String packet = Config.wrapPacket(line);
        synchronized (outLock) {
            if (serverOut != null) {
                serverOut.println(packet);
                if (serverOut.checkError()) {
                    connected = false;
                }
            }
        }
    }

    private boolean askReconnectOrChangeServer(int udpPort) throws IOException {
        System.out.print("Bạn có muốn kết nối lại? (y = kết nối lại " + serverHost + ":" + serverTcpPort
                + " | c = đổi địa chỉ/UDP | n = thoát): ");
        System.out.flush();
        String ans = consoleIn.readLine();
        if (ans == null) {
            return false;
        }
        ans = ans.trim().toLowerCase();
        if ("y".equals(ans) || ans.isEmpty()) {
            return true;
        }
        if ("c".equals(ans)) {
            System.out.print("Nhập 'udp' để tìm lại bằng UDP broadcast hoặc nhập IP/tên máy mới: ");
            System.out.flush();
            String target = consoleIn.readLine();
            if (target == null || target.trim().isEmpty()) {
                return false;
            }
            target = target.trim();
            if ("udp".equalsIgnoreCase(target)) {
                DiscoveryResult discovered = discoverServerViaUdp(udpPort);
                if (discovered != null) {
                    this.serverHost = discovered.host;
                    this.serverTcpPort = discovered.tcpPort;
                    return true;
                }
                return promptForServerAddress(Config.DEFAULT_TCP_PORT);
            } else {
                this.serverHost = target;
                return true;
            }
        }
        return false;
    }

    private void closeConnection() {
        connected = false;
        try {
            if (socket != null && !socket.isClosed()) {
                socket.close();
            }
        } catch (IOException ignored) {
        }
        if (receiverThread != null && receiverThread.isAlive() && receiverThread != Thread.currentThread()) {
            try {
                receiverThread.join(1000);
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static class DiscoveryResult {
        final String host;
        final int tcpPort;

        DiscoveryResult(String host, int tcpPort) {
            this.host = host;
            this.tcpPort = tcpPort;
        }
    }

    public static void main(String[] args) {
        System.setOut(new PrintStream(System.out, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(System.err, true, StandardCharsets.UTF_8));

        String host = null;
        int tcpPort = Config.DEFAULT_TCP_PORT;
        int udpPort = Config.DEFAULT_UDP_PORT;
        boolean tryUdpFirst = false;

        if (args.length >= 1) {
            if ("udp".equalsIgnoreCase(args[0]) || "--udp".equalsIgnoreCase(args[0])) {
                tryUdpFirst = true;
                if (args.length >= 2) {
                    udpPort = Integer.parseInt(args[1]);
                }
            } else {
                host = args[0];
                if (args.length >= 2) {
                    tcpPort = Integer.parseInt(args[1]);
                }
            }
        }

        ChatClient client = new ChatClient();
        client.run(host, tcpPort, udpPort, tryUdpFirst);
    }
}
