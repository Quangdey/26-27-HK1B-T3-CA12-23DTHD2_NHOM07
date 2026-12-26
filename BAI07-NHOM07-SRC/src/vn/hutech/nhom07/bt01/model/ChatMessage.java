package vn.hutech.nhom07.bt01.model;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * Mô hình tin nhắn Chat 1-1 hoặc Chat nhóm qua TCP.
 */
public class ChatMessage {
    private static final DateTimeFormatter TIME_FMT =
            DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

    private final String messageId;
    private final String conversationKey; // peerId cho chat 1-1, hoặc "GROUP" cho chat nhóm
    private final String senderId;
    private final String senderName;
    private final String content;
    private final boolean groupMessage;
    private final boolean outgoing;
    private final long timestampMs;

    public ChatMessage(String messageId, String conversationKey, String senderId, String senderName,
                       String content, boolean groupMessage, boolean outgoing, long timestampMs) {
        this.messageId = messageId;
        this.conversationKey = conversationKey;
        this.senderId = senderId;
        this.senderName = senderName;
        this.content = content;
        this.groupMessage = groupMessage;
        this.outgoing = outgoing;
        this.timestampMs = timestampMs;
    }

    public String getMessageId() {
        return messageId;
    }

    public String getConversationKey() {
        return conversationKey;
    }

    public String getSenderId() {
        return senderId;
    }

    public String getSenderName() {
        return senderName;
    }

    public String getContent() {
        return content;
    }

    public boolean isGroupMessage() {
        return groupMessage;
    }

    public boolean isOutgoing() {
        return outgoing;
    }

    public long getTimestampMs() {
        return timestampMs;
    }

    public String formatForDisplay() {
        String timeStr = TIME_FMT.format(Instant.ofEpochMilli(timestampMs));
        String prefix = outgoing ? "Tôi (" + senderName + ")" : senderName;
        if (groupMessage) {
            return String.format("[%s] [NHÓM] %s: %s", timeStr, prefix, content);
        }
        return String.format("[%s] %s: %s", timeStr, prefix, content);
    }
}
