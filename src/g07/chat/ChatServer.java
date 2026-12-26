package g07.chat;

import java.io.IOException;
import java.io.PrintStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Server phòng chat nhiều phòng - Nhóm 07 (BT03).
 * - TCP đa tuyến: mỗi client một tuyến riêng (R1).
 * - UDP lắng nghe gói broadcast "WHERE_IS_CHAT_G07" trên cổng 8007 (Nâng cao).
 * - Đồng bộ dữ liệu dùng chung theo cờ SAFE_MODE (R2).
 * - Ghi nhật ký chi tiết có thời điểm, tên tuyến, IP, tên máy và cổng client (R4).
 */
public class ChatServer {
    private static final DateTimeFormatter TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    private final int tcpPort;
    private final int udpPort;
    private final boolean safeMode;

    private final Map<String, ChatRoom> rooms;
    private final Map<String, ClientHandler> clientsByNick;
    private final Map<String, String> hostNameCache = new ConcurrentHashMap<>();
    private final AtomicInteger clientSequence = new AtomicInteger(0);

    private volatile boolean running = true;
    private ServerSocket serverSocket;
    private DatagramSocket udpSocket;

    public ChatServer(int tcpPort, int udpPort, boolean safeMode) {
        this.tcpPort = tcpPort;
        this.udpPort = udpPort;
        this.safeMode = safeMode;
        if (safeMode) {
            this.rooms = new ConcurrentHashMap<>();
            this.clientsByNick = new ConcurrentHashMap<>();
        } else {
            this.rooms = new HashMap<>();
            this.clientsByNick = new HashMap<>();
        }
    }

    public boolean isSafeMode() {
        return safeMode;
    }

    public void start() {
        Thread.currentThread().setName("Server-TCP-Main");

        System.out.println("============================================================");
        System.out.println(Config.GREETING);
        System.out.println("Bài tập     : BT03 - Hệ thống phòng chat nhiều phòng");
        System.out.println("Mã nhóm     : " + Config.GROUP_ID);
        System.out.println("Cổng TCP    : " + tcpPort);
        System.out.println("Cổng UDP    : " + udpPort + " (Discovery: " + Config.wrapPacket(Config.UDP_DISCOVERY_REQUEST) + ")");
        System.out.println("Header gói  : " + Config.PACKET_PREFIX + " (mọi gói tin TCP/UDP đều có header " + Config.PACKET_HEADER + ")");
        System.out.println("SAFE_MODE   : " + safeMode);
        System.out.println("Giới hạn    : " + Config.MAX_USERS_PER_ROOM + " người/phòng | Lịch sử: "
                + Config.HISTORY_LIMIT + " tin gần nhất");
        printNetworkInfo();
        System.out.println("============================================================");

        // Khởi chạy tuyến lắng nghe UDP broadcast tìm Server
        Thread udpThread = new Thread(this::runUdpDiscoveryListener, "Server-UDP-Discovery");
        udpThread.setDaemon(true);
        udpThread.start();

        // Hook dừng gọn khi nhấn Ctrl+C
        Runtime.getRuntime().addShutdownHook(new Thread(this::shutdown, "Server-Shutdown"));

        try (ServerSocket ss = new ServerSocket()) {
            ss.setReuseAddress(true);
            ss.bind(new java.net.InetSocketAddress(tcpPort));
            this.serverSocket = ss;
            logSystem("Server TCP đang lắng nghe trên cổng " + tcpPort + "...");

            while (running) {
                try {
                    Socket clientSocket = ss.accept();
                    int id = clientSequence.incrementAndGet();
                    InetAddress addr = clientSocket.getInetAddress();
                    String threadName = "Client-" + id + "-" + addr.getHostAddress();
                    logClient(addr, clientSocket.getPort(), "Chấp nhận kết nối mới -> cấp tuyến " + threadName);

                    ClientHandler handler = new ClientHandler(this, clientSocket);
                    Thread t = new Thread(handler, threadName);
                    t.start();
                } catch (SocketException se) {
                    if (!running) {
                        break;
                    }
                    logSystem("Lỗi Socket khi accept(): " + se.getMessage());
                } catch (IOException ioe) {
                    logSystem("Lỗi I/O khi accept(): " + ioe.getMessage());
                }
            }
        } catch (IOException e) {
            logSystem("Không thể mở ServerSocket cổng " + tcpPort + ": " + e.getMessage());
        }
    }

    private void runUdpDiscoveryListener() {
        try (DatagramSocket ds = new DatagramSocket(null)) {
            ds.setReuseAddress(true);
            ds.setBroadcast(true);
            ds.bind(new java.net.InetSocketAddress(udpPort));
            this.udpSocket = ds;
            ds.setSoTimeout(1000);
            logSystem("Server UDP discovery đang lắng nghe trên cổng " + udpPort
                    + " (chờ chuỗi '" + Config.UDP_DISCOVERY_REQUEST + "')...");

            byte[] buffer = new byte[512];
            while (running) {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                try {
                    ds.receive(packet);
                    String rawMsg = new String(packet.getData(), packet.getOffset(), packet.getLength(),
                            StandardCharsets.UTF_8).trim();
                    InetAddress clientAddr = packet.getAddress();
                    int clientPort = packet.getPort();
                    logClient(clientAddr, clientPort, "Nhận gói UDP: '" + rawMsg + "'");

                    if (!Config.hasValidHeader(rawMsg)) {
                        logClient(clientAddr, clientPort, "Bỏ qua gói UDP không có header " + Config.PACKET_HEADER + ": '" + rawMsg + "'");
                        continue;
                    }
                    String msg = Config.unwrapPacket(rawMsg);
                    if (Config.UDP_DISCOVERY_REQUEST.equals(msg)) {
                        String replyPayload = Config.UDP_DISCOVERY_RESPONSE_PREFIX + " TCP=" + tcpPort;
                        String replyPacketStr = Config.wrapPacket(replyPayload);
                        byte[] replyBytes = replyPacketStr.getBytes(StandardCharsets.UTF_8);
                        DatagramPacket replyPacket = new DatagramPacket(
                                replyBytes, replyBytes.length, clientAddr, clientPort);
                        ds.send(replyPacket);
                        logClient(clientAddr, clientPort, "Đã phản hồi UDP discovery: '" + replyPacketStr + "'");
                    }
                } catch (SocketTimeoutException ignored) {
                    // Kiểm tra cờ running định kỳ
                } catch (IOException e) {
                    if (running) {
                        logSystem("Lỗi nhận/gửi UDP discovery: " + e.getMessage());
                    }
                }
            }
        } catch (SocketException e) {
            logSystem("Không thể mở UDP cổng " + udpPort + ": " + e.getMessage());
        }
    }

    public void shutdown() {
        if (!running) {
            return;
        }
        running = false;
        logSystem("Đang dừng Server...");
        try {
            if (serverSocket != null && !serverSocket.isClosed()) {
                serverSocket.close();
            }
        } catch (IOException ignored) {
        }
        if (udpSocket != null && !udpSocket.isClosed()) {
            udpSocket.close();
        }
    }

    private void printNetworkInfo() {
        try {
            InetAddress local = InetAddress.getLocalHost();
            System.out.println("Tên máy     : " + local.getHostName());
            List<String> ips = new ArrayList<>();
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces.hasMoreElements()) {
                NetworkInterface nif = interfaces.nextElement();
                if (!nif.isUp() || nif.isLoopback()) {
                    continue;
                }
                Enumeration<InetAddress> addrs = nif.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address) {
                        ips.add(a.getHostAddress() + " (" + nif.getDisplayName() + ")");
                    }
                }
            }
            if (!ips.isEmpty()) {
                System.out.println("Địa chỉ IPv4:");
                for (String ip : ips) {
                    System.out.println("  - " + ip);
                }
            }
        } catch (Exception e) {
            System.out.println("Không đọc được thông tin mạng cục bộ: " + e.getMessage());
        }
    }

    // ==================== Quản lý Nick ====================

    public boolean registerNick(String newNick, ClientHandler client) {
        String newKey = normalizeKey(newNick);
        String oldNick = client.getNick();
        String oldKey = (oldNick != null) ? normalizeKey(oldNick) : null;

        if (safeMode) {
            if (newKey.equals(oldKey)) {
                client.setNick(newNick);
                return true;
            }
            ClientHandler existing = clientsByNick.putIfAbsent(newKey, client);
            if (existing != null && existing != client) {
                return false;
            }
            if (oldKey != null) {
                clientsByNick.remove(oldKey, client);
            }
            client.setNick(newNick);
            return true;
        } else {
            if (newKey.equals(oldKey)) {
                client.setNick(newNick);
                return true;
            }
            if (clientsByNick.containsKey(newKey)) {
                return false;
            }
            if (oldKey != null) {
                clientsByNick.remove(oldKey);
            }
            clientsByNick.put(newKey, client);
            client.setNick(newNick);
            return true;
        }
    }

    public void unregisterNick(ClientHandler client) {
        String nick = client.getNick();
        if (nick == null) {
            return;
        }
        String key = normalizeKey(nick);
        if (safeMode) {
            clientsByNick.remove(key, client);
        } else {
            clientsByNick.remove(key);
        }
    }

    public ClientHandler findClientByNick(String nick) {
        if (nick == null) {
            return null;
        }
        return clientsByNick.get(normalizeKey(nick));
    }

    private String normalizeKey(String nick) {
        return nick.trim().toLowerCase(Locale.ROOT);
    }

    // ==================== Quản lý Phòng ====================

    /**
     * Cho client vào phòng đích (tạo mới nếu chưa có, giới hạn 10 người/phòng),
     * tự động rời phòng cũ và xóa phòng cũ nếu trống.
     */
    public String joinRoom(ClientHandler client, String targetRoomName) {
        ChatRoom currentRoom = client.getCurrentRoom();
        if (currentRoom != null && currentRoom.getName().equals(targetRoomName)) {
            return "OK Đã ở trong phòng " + targetRoomName;
        }

        final boolean[] joined = {false};
        final ChatRoom[] targetHolder = {null};
        final boolean[] created = {false};

        if (safeMode) {
            rooms.compute(targetRoomName, (k, existing) -> {
                ChatRoom room = existing;
                if (room == null) {
                    room = new ChatRoom(k, true);
                    created[0] = true;
                }
                if (room.tryAddMember(client)) {
                    joined[0] = true;
                    targetHolder[0] = room;
                    return room;
                }
                // Phòng đã đầy: giữ nguyên phòng cũ nếu đã tồn tại, không tạo phòng rỗng mới
                return existing;
            });
        } else {
            ChatRoom room = rooms.get(targetRoomName);
            if (room == null) {
                room = new ChatRoom(targetRoomName, false);
                rooms.put(targetRoomName, room);
                created[0] = true;
            }
            if (room.tryAddMember(client)) {
                joined[0] = true;
                targetHolder[0] = room;
            }
        }

        if (!joined[0]) {
            return "ERR Phòng " + targetRoomName + " đã đầy (tối đa " + Config.MAX_USERS_PER_ROOM + " người)";
        }

        if (created[0]) {
            logClient(client.getInetAddress(), client.getPort(), "Tạo phòng mới: " + targetRoomName);
        }

        // Tự động rời phòng cũ sau khi đã vào phòng mới thành công
        if (currentRoom != null) {
            leaveSpecificRoom(client, currentRoom, "đã chuyển sang phòng " + targetRoomName);
        }

        ChatRoom targetRoom = targetHolder[0];
        client.setCurrentRoom(targetRoom);

        // Phản hồi OK và gửi lại 10 tin gần nhất (nếu có) trước khi thông báo cho cả phòng
        client.sendLine("OK Đã vào phòng " + targetRoomName);
        List<String> recentMessages = targetRoom.getHistorySnapshot();
        if (!recentMessages.isEmpty()) {
            client.sendLine("HISTORY --- " + recentMessages.size() + " tin gần nhất của phòng " + targetRoomName + " ---");
            for (String h : recentMessages) {
                client.sendLine("HISTORY " + h);
            }
            client.sendLine("HISTORY --- Hết lịch sử ---");
        }

        String joinNotice = "[" + targetRoomName + "] * " + client.getNick()
                + " đã vào phòng (" + targetRoom.getMemberCount() + "/" + Config.MAX_USERS_PER_ROOM + ")";
        targetRoom.broadcast(joinNotice, false, this);
        logClient(client.getInetAddress(), client.getPort(),
                client.getNick() + " đã vào phòng '" + targetRoomName + "' (hiện có " + targetRoom.getMemberCount() + " người)");
        return null; // Đã gửi OK trực tiếp
    }

    public String leaveCurrentRoom(ClientHandler client, String reason) {
        ChatRoom room = client.getCurrentRoom();
        if (room == null) {
            return "ERR Bạn chưa vào phòng nào";
        }
        String roomName = room.getName();
        client.setCurrentRoom(null);
        leaveSpecificRoom(client, room, reason);
        return "OK Đã rời phòng " + roomName;
    }

    private void leaveSpecificRoom(ClientHandler client, ChatRoom room, String reason) {
        String roomName = room.getName();
        final boolean[] deleted = {false};

        if (safeMode) {
            rooms.computeIfPresent(roomName, (k, existing) -> {
                if (existing != room) {
                    return existing;
                }
                boolean empty = existing.removeMember(client);
                if (empty) {
                    deleted[0] = true;
                    return null; // Tự động xóa phòng khi không còn ai
                }
                return existing;
            });
        } else {
            boolean empty = room.removeMember(client);
            if (empty) {
                rooms.remove(roomName);
                deleted[0] = true;
            }
        }

        String nickDisplay = (client.getNick() != null) ? client.getNick() : "(chưa đặt tên)";
        logClient(client.getInetAddress(), client.getPort(),
                nickDisplay + " rời phòng '" + roomName + "' (" + reason + ")");

        if (deleted[0]) {
            logClient(client.getInetAddress(), client.getPort(),
                    "Phòng '" + roomName + "' trống -> đã tự động xóa phòng");
        } else {
            String notice = "[" + roomName + "] * " + nickDisplay + " " + reason
                    + " (còn " + room.getMemberCount() + "/" + Config.MAX_USERS_PER_ROOM + ")";
            room.broadcast(notice, false, this);
        }
    }

    public String formatRoomsList() {
        List<String> entries = new ArrayList<>();
        if (safeMode) {
            for (Map.Entry<String, ChatRoom> entry : rooms.entrySet()) {
                int count = entry.getValue().getMemberCount();
                if (count > 0) {
                    entries.add(entry.getKey() + "(" + count + ")");
                }
            }
        } else {
            try {
                for (Map.Entry<String, ChatRoom> entry : rooms.entrySet()) {
                    entries.add(entry.getKey() + "(" + entry.getValue().getMemberCount() + ")");
                }
            } catch (Exception ex) {
                logSystem("[UNSAFE_MODE ERROR] Lỗi khi liệt kê phòng: " + ex);
            }
        }
        Collections.sort(entries);
        if (entries.isEmpty()) {
            return "ROOMS (chưa có phòng nào)";
        }
        return "ROOMS " + String.join(" ", entries);
    }

    // ==================== Nhật ký (R4) ====================

    public synchronized void logSystem(String message) {
        String ts = LocalDateTime.now().format(TIME_FMT);
        String threadName = Thread.currentThread().getName();
        System.out.println("[SERVER] [" + ts + "] [Thread=" + threadName + "] " + message);
    }

    public String resolveHostNameNonBlocking(InetAddress addr) {
        if (addr == null) {
            return "unknown";
        }
        String ip = addr.getHostAddress();
        String cached = hostNameCache.get(ip);
        if (cached != null) {
            return cached;
        }
        hostNameCache.putIfAbsent(ip, ip);
        Thread resolver = new Thread(() -> {
            String resolved = addr.getHostName();
            if (resolved != null && !resolved.isEmpty()) {
                hostNameCache.put(ip, resolved);
            }
        }, "DNS-Resolve-" + ip);
        resolver.setDaemon(true);
        resolver.start();
        return ip;
    }

    public synchronized void logClient(InetAddress addr, int port, String message) {
        String ts = LocalDateTime.now().format(TIME_FMT);
        String threadName = Thread.currentThread().getName();
        String ip = (addr != null) ? addr.getHostAddress() : "unknown";
        String host = resolveHostNameNonBlocking(addr);
        System.out.println("[SERVER] [" + ts + "] [Thread=" + threadName + "] [Client=" + ip + "(" + host + "):" + port + "] "
                + message);
    }

    public static void main(String[] args) {
        System.setOut(new PrintStream(System.out, true, StandardCharsets.UTF_8));
        System.setErr(new PrintStream(System.err, true, StandardCharsets.UTF_8));

        int tcpPort = Config.DEFAULT_TCP_PORT;
        int udpPort = Config.DEFAULT_UDP_PORT;
        boolean safeMode = Config.SAFE_MODE;

        for (String arg : args) {
            if ("--unsafe".equalsIgnoreCase(arg) || "unsafe".equalsIgnoreCase(arg) || "false".equalsIgnoreCase(arg)) {
                safeMode = false;
            } else if ("--safe".equalsIgnoreCase(arg) || "safe".equalsIgnoreCase(arg) || "true".equalsIgnoreCase(arg)) {
                safeMode = true;
            } else if (arg.startsWith("--tcp=")) {
                tcpPort = Integer.parseInt(arg.substring("--tcp=".length()));
            } else if (arg.startsWith("--udp=")) {
                udpPort = Integer.parseInt(arg.substring("--udp=".length()));
            } else {
                try {
                    tcpPort = Integer.parseInt(arg);
                } catch (NumberFormatException ignored) {
                }
            }
        }

        Config.SAFE_MODE = safeMode;
        ChatServer server = new ChatServer(tcpPort, udpPort, safeMode);
        server.start();
    }
}
