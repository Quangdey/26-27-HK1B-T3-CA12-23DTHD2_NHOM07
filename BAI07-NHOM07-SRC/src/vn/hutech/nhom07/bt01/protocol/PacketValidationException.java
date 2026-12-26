package vn.hutech.nhom07.bt01.protocol;

/**
 * Ngoại lệ được ném ra khi gói tin TCP/UDP không khớp 4 byte định danh "G071"
 * hoặc có cấu trúc/độ dài không hợp lệ.
 */
public class PacketValidationException extends Exception {

    private final boolean invalidMagic;
    private final String receivedMagic;

    public PacketValidationException(String message) {
        super(message);
        this.invalidMagic = false;
        this.receivedMagic = "";
    }

    public PacketValidationException(String message, boolean invalidMagic, String receivedMagic) {
        super(message);
        this.invalidMagic = invalidMagic;
        this.receivedMagic = receivedMagic;
    }

    public boolean isInvalidMagic() {
        return invalidMagic;
    }

    public String getReceivedMagic() {
        return receivedMagic;
    }
}
