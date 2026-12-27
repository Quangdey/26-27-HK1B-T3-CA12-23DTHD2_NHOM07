package g07.chat;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.ConcurrentModificationException;
import java.util.Deque;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Semaphore;

/**
 * Đại diện một phòng chat dùng chung trên Server.
 * - Khi SAFE_MODE = true: bảo vệ danh sách thành viên, lịch sử 10 tin gần nhất bằng synchronized
 *   và giới hạn tối đa 10 người/phòng bằng Semaphore.
 * - Khi SAFE_MODE = false: tắt đồng bộ để chứng minh lỗi ConcurrentModificationException
 *   hoặc mất tin nhắn khi demo (Bước 6).
 */
public class ChatRoom {
    private final String name;
    private final boolean safeMode;
    private final Semaphore capacitySemaphore;
    private final Set<ClientHandler> members;
    private final Deque<String> history;

    public ChatRoom(String name, boolean safeMode) {
        this.name = name;
        this.safeMode = safeMode;
        this.capacitySemaphore = new Semaphore(Config.MAX_USERS_PER_ROOM, true);
        this.members = new LinkedHashSet<>();
        this.history = new ArrayDeque<>(Config.HISTORY_LIMIT);
    }

    public String getName() {
        return name;
    }

    /**
     * Thêm thành viên vào phòng, kiểm tra giới hạn tối đa 10 người/phòng.
     *
     * @return true nếu thêm thành công, false nếu phòng đã đủ 10 người.
     */
    public boolean tryAddMember(ClientHandler client) {
        if (safeMode) {
            if (!capacitySemaphore.tryAcquire()) {
                return false;
            }
            synchronized (this) {
                if (members.contains(client)) {
                    capacitySemaphore.release();
                    return true;
                }
                members.add(client);
                return true;
            }
        } else {
            if (members.size() >= Config.MAX_USERS_PER_ROOM) {
                return false;
            }
            members.add(client);
            return true;
        }
    }

    /**
     * Xóa thành viên khỏi phòng.
     *
     * @return true nếu sau khi xóa phòng không còn thành viên nào.
     */
    public boolean removeMember(ClientHandler client) {
        if (safeMode) {
            synchronized (this) {
                boolean removed = members.remove(client);
                if (removed) {
                    capacitySemaphore.release();
                }
                return members.isEmpty();
            }
        } else {
            members.remove(client);
            return members.isEmpty();
        }
    }

    public int getMemberCount() {
        if (safeMode) {
            synchronized (this) {
                return members.size();
            }
        }
        return members.size();
    }

    public List<String> getMemberNames() {
        if (safeMode) {
            synchronized (this) {
                List<String> names = new ArrayList<>(members.size());
                for (ClientHandler member : members) {
                    names.add(member.getNick());
                }
                return names;
            }
        }
        List<String> names = new ArrayList<>();
        for (ClientHandler member : members) {
            names.add(member.getNick());
        }
        return names;
    }

    public List<String> getHistorySnapshot() {
        if (safeMode) {
            synchronized (history) {
                return new ArrayList<>(history);
            }
        }
        return new ArrayList<>(history);
    }

    private void addHistory(String message) {
        if (safeMode) {
            synchronized (history) {
                if (history.size() >= Config.HISTORY_LIMIT) {
                    history.removeFirst();
                }
                history.addLast(message);
            }
        } else {
            if (history.size() >= Config.HISTORY_LIMIT) {
                history.removeFirst();
            }
            history.addLast(message);
        }
    }

    /**
     * Gửi tin nhắn tới mọi thành viên trong phòng.
     */
    public void broadcast(String message, boolean saveToHistory, ChatServer server) {
        if (saveToHistory) {
            addHistory(message);
        }

        if (safeMode) {
            synchronized (this) {
                for (ClientHandler member : members) {
                    member.sendLine(message);
                }
            }
        } else {
            // Không đồng bộ khi SAFE_MODE = false: duyệt trực tiếp tập members mà không khóa
            // nên dễ xảy ra ConcurrentModificationException hoặc bỏ sót tin khi có người /join, /leave.
            try {
                for (ClientHandler member : members) {
                    try {
                        Thread.sleep(15);
                    } catch (InterruptedException ignored) {
                        Thread.currentThread().interrupt();
                    }
                    member.sendLineUnsafe(message);
                }
            } catch (ConcurrentModificationException ex) {
                server.logSystem("[UNSAFE_MODE ERROR] ConcurrentModificationException khi duyệt gửi tin phòng '"
                        + name + "': " + ex);
            }
        }
    }
}
