package vn.hutech.nhom07.bt01.model;

/**
 * Trạng thái một phiên truyền hoặc nhận tệp qua TCP kèm kiểm tra checksum SHA-256.
 */
public class FileTransferStatus {
    private final String transferId;
    private final String direction; // "GỬI" hoặc "NHẬN"
    private final String peerLabel;
    private final String fileName;
    private final long totalBytes;
    private volatile long transferredBytes;
    private volatile String expectedSha256;
    private volatile String actualSha256;
    private volatile String state;
    private volatile double speedMBps;
    private volatile String savedPath;

    public FileTransferStatus(String transferId, String direction, String peerLabel,
                              String fileName, long totalBytes, String expectedSha256) {
        this.transferId = transferId;
        this.direction = direction;
        this.peerLabel = peerLabel;
        this.fileName = fileName;
        this.totalBytes = totalBytes;
        this.expectedSha256 = expectedSha256 == null ? "" : expectedSha256;
        this.actualSha256 = "";
        this.state = "Đang khởi tạo...";
        this.savedPath = "";
    }

    public String getTransferId() {
        return transferId;
    }

    public String getDirection() {
        return direction;
    }

    public String getPeerLabel() {
        return peerLabel;
    }

    public String getFileName() {
        return fileName;
    }

    public long getTotalBytes() {
        return totalBytes;
    }

    public long getTransferredBytes() {
        return transferredBytes;
    }

    public void setTransferredBytes(long transferredBytes) {
        this.transferredBytes = transferredBytes;
    }

    public int getPercent() {
        if (totalBytes <= 0) {
            return 100;
        }
        return (int) Math.min(100L, (transferredBytes * 100L) / totalBytes);
    }

    public String getExpectedSha256() {
        return expectedSha256;
    }

    public void setExpectedSha256(String expectedSha256) {
        this.expectedSha256 = expectedSha256;
    }

    public String getActualSha256() {
        return actualSha256;
    }

    public void setActualSha256(String actualSha256) {
        this.actualSha256 = actualSha256;
    }

    public String getState() {
        return state;
    }

    public void setState(String state) {
        this.state = state;
    }

    public double getSpeedMBps() {
        return speedMBps;
    }

    public void setSpeedMBps(double speedMBps) {
        this.speedMBps = speedMBps;
    }

    public String getSavedPath() {
        return savedPath;
    }

    public void setSavedPath(String savedPath) {
        this.savedPath = savedPath;
    }
}
