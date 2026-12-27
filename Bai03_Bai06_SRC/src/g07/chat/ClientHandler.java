package g07.chat;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * Tuyến phục vụ riêng cho từng Client trên Server (R1).
 * Đọc/ghi văn bản UTF-8 bằng BufferedReader/PrintWriter (R5), xử lý mất mạng đột ngột (R6).
 */
public class ClientHandler implements Runnable {
    private static final String INTERNAL_PING = "__PING__";
    private static final String INTERNAL_PONG = "__PONG__";

    private final ChatServer server;
    private final Socket socket;
    private final InetAddress clientAddress;
    private final int clientPort;
    private final Object sendLock = new Object();

    private BufferedReader in;
    private PrintWriter out;

    private volatile String nick;
    private volatile ChatRoom currentRoom;
    private volatile boolean gracefulQuit = false;

    public ClientHandler(ChatServer server, Socket socket) {
        this.server = server;
        this.socket = socket;
        this.clientAddress = socket.getInetAddress();
        this.clientPort = socket.getPort();
    }

    public String getNick() {
        return nick;
    }

    public void setNick(String nick) {
        this.nick = nick;
    }

    public ChatRoom getCurrentRoom() {
        return currentRoom;
    }

    public void setCurrentRoom(ChatRoom currentRoom) {
        this.currentRoom = currentRoom;
    }

    public InetAddress getInetAddress() {
        return clientAddress;
    }

    public int getPort() {
        return clientPort;
    }

    public void sendLine(String line) {
        String packet = Config.wrapPacket(line);
        synchronized (sendLock) {
            if (out != null) {
                out.println(packet);
            }
        }
    }

    public void sendLineUnsafe(String line) {
        if (out != null) {
            out.println(Config.wrapPacket(line));
        }
    }

    @Override
    public void run() {
        String disconnectReason = "đã ngắt kết nối đột ngột";
        try {
            socket.setKeepAlive(true);
            socket.setSoTimeout(Config.SERVER_READ_TIMEOUT_MS);

            in = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8));
            out = new PrintWriter(new OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8), true);

            // Gửi dòng chào bắt buộc của nhóm
            sendLine(Config.GREETING);

            boolean awaitingPong = false;
            while (true) {
                String line;
                try {
                    line = in.readLine();
                } catch (SocketTimeoutException ste) {
                    if (!awaitingPong) {
                        // Gửi gói kiểm tra kết nối khi im lặng lâu để phát hiện mất mạng 4G/VPN (R6)
                        awaitingPong = true;
                        sendLine(INTERNAL_PING);
                        if (out.checkError()) {
                            disconnectReason = "mất kết nối mạng (lỗi ghi socket)";
                            break;
                        }
                        socket.setSoTimeout(Config.SERVER_PONG_TIMEOUT_MS);
                        continue;
                    } else {
                        disconnectReason = "mất kết nối mạng (timeout không phản hồi)";
                        server.logClient(clientAddress, clientPort,
                                "Phát hiện client mất mạng (quá thời gian phản hồi keepalive)");
                        break;
                    }
                }

                if (line == null) {
                    disconnectReason = gracefulQuit ? "đã thoát" : "đã đóng kết nối đột ngột (EOF)";
                    break;
                }

                if (awaitingPong) {
                    awaitingPong = false;
                    socket.setSoTimeout(Config.SERVER_READ_TIMEOUT_MS);
                }

                if (!Config.hasValidHeader(line)) {
                    server.logClient(clientAddress, clientPort,
                            "Từ chối gói tin sai header (yêu cầu '" + Config.PACKET_PREFIX + "'): " + line);
                    sendLine("ERR Sai header gói tin (yêu cầu header " + Config.PACKET_HEADER + ")");
                    continue;
                }

                String payload = Config.unwrapPacket(line);
                if (INTERNAL_PONG.equals(payload)) {
                    continue;
                }

                String trimmed = payload.trim();
                if (trimmed.isEmpty()) {
                    continue;
                }

                boolean keepRunning = handleLine(trimmed);
                if (!keepRunning) {
                    gracefulQuit = true;
                    disconnectReason = "đã thoát (/quit)";
                    break;
                }
            }
        } catch (IOException e) {
            disconnectReason = "mất kết nối đột ngột (" + e.getClass().getSimpleName() + ": " + e.getMessage() + ")";
            server.logClient(clientAddress, clientPort, "Lỗi I/O với client: " + e.getMessage());
        } finally {
            cleanup(disconnectReason);
        }
    }

    private boolean handleLine(String line) {
        if (line.startsWith("/")) {
            return handleCommand(line);
        }

        // Gửi tin nhắn văn bản tới mọi thành viên trong phòng hiện tại
        if (nick == null) {
            sendLine("ERR Bạn cần đặt tên bằng /nick <tên> trước");
            return true;
        }
        ChatRoom room = currentRoom;
        if (room == null) {
            sendLine("ERR Bạn cần vào phòng bằng /join <phòng> trước");
            return true;
        }

        String formatted = "[" + room.getName() + "] " + nick + ": " + line;
        server.logClient(clientAddress, clientPort, "Gửi tin vào phòng '" + room.getName() + "': " + formatted);
        room.broadcast(formatted, true, server);
        return true;
    }

    private boolean handleCommand(String line) {
        String[] parts = line.split("\\s+", 3);
        String cmd = parts[0].toLowerCase();

        switch (cmd) {
            case "/nick": {
                if (parts.length < 2 || parts[1].isEmpty() || parts.length > 2) {
                    sendLine("ERR Cú pháp: /nick <tên> (không chứa khoảng trắng)");
                    return true;
                }
                String requestedNick = parts[1];
                if (server.registerNick(requestedNick, this)) {
                    sendLine("OK Đã đặt tên: " + requestedNick);
                    server.logClient(clientAddress, clientPort, "Đặt tên thành công: " + requestedNick);
                } else {
                    sendLine("ERR tên đã tồn tại");
                    server.logClient(clientAddress, clientPort, "Đặt tên thất bại (trùng): " + requestedNick);
                }
                return true;
            }

            case "/rooms": {
                String resp = server.formatRoomsList();
                sendLine(resp);
                server.logClient(clientAddress, clientPort, "Yêu cầu /rooms -> " + resp);
                return true;
            }

            case "/join": {
                if (nick == null) {
                    sendLine("ERR Bạn cần đặt tên bằng /nick <tên> trước");
                    return true;
                }
                if (parts.length < 2 || parts[1].isEmpty() || parts.length > 2) {
                    sendLine("ERR Cú pháp: /join <phòng> (không chứa khoảng trắng)");
                    return true;
                }
                String roomName = parts[1];
                String errOrOk = server.joinRoom(this, roomName);
                if (errOrOk != null) {
                    sendLine(errOrOk);
                }
                return true;
            }

            case "/who": {
                ChatRoom room = currentRoom;
                if (room == null) {
                    sendLine("ERR Bạn chưa vào phòng nào");
                    return true;
                }
                List<String> names = room.getMemberNames();
                String resp = "WHO " + room.getName() + "(" + names.size() + "/" + Config.MAX_USERS_PER_ROOM + "): "
                        + String.join(", ", names);
                sendLine(resp);
                server.logClient(clientAddress, clientPort, "Yêu cầu /who -> " + resp);
                return true;
            }

            case "/whois": {
                if (parts.length < 2 || parts[1].isEmpty()) {
                    sendLine("ERR Cú pháp: /whois <tên>");
                    return true;
                }
                String targetName = parts[1];
                ClientHandler target = server.findClientByNick(targetName);
                if (target == null) {
                    sendLine("ERR Không tìm thấy người dùng: " + targetName);
                    return true;
                }
                InetAddress addr = target.getInetAddress();
                String roomInfo = (target.getCurrentRoom() != null)
                        ? target.getCurrentRoom().getName()
                        : "(chưa vào phòng)";
                String resp = "WHOIS " + target.getNick()
                        + " | IP=" + addr.getHostAddress()
                        + " | Host=" + addr.getHostName()
                        + " | Port=" + target.getPort()
                        + " | Room=" + roomInfo;
                sendLine(resp);
                server.logClient(clientAddress, clientPort, "Yêu cầu /whois " + targetName + " -> " + resp);
                return true;
            }

            case "/pm": {
                if (nick == null) {
                    sendLine("ERR Bạn cần đặt tên bằng /nick <tên> trước");
                    return true;
                }
                if (parts.length < 3 || parts[2].trim().isEmpty()) {
                    sendLine("ERR Cú pháp: /pm <tên> <nội dung>");
                    return true;
                }
                String targetName = parts[1];
                String content = parts[2];
                ClientHandler target = server.findClientByNick(targetName);
                if (target == null) {
                    sendLine("ERR Không tìm thấy người dùng: " + targetName);
                    return true;
                }
                target.sendLine("[PM từ " + nick + "] " + content);
                sendLine("OK [PM tới " + target.getNick() + "] " + content);
                server.logClient(clientAddress, clientPort,
                        "PM từ " + nick + " tới " + target.getNick() + ": " + content);
                return true;
            }

            case "/leave": {
                String resp = server.leaveCurrentRoom(this, "đã rời phòng");
                sendLine(resp);
                return true;
            }

            case "/quit": {
                sendLine("BYE");
                server.logClient(clientAddress, clientPort,
                        "Client " + (nick != null ? nick : "(chưa đặt tên)") + " gửi /quit");
                return false;
            }

            default:
                sendLine("ERR Lệnh không hợp lệ: " + cmd);
                return true;
        }
    }

    private void cleanup(String reason) {
        if (currentRoom != null) {
            server.leaveCurrentRoom(this, reason);
        }
        server.unregisterNick(this);
        try {
            if (!socket.isClosed()) {
                socket.close();
            }
        } catch (IOException ignored) {
        }
        server.logClient(clientAddress, clientPort,
                "Đã dọn dẹp và đóng kết nối client " + (nick != null ? nick : "(chưa đặt tên)") + " (" + reason + ")");
    }
}
