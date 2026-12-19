package vn.hutech.nhom07.bt01.model;

/**
 * Một mẫu dữ liệu đo đạc hiệu năng (RTT / thời gian phát hiện thành viên) để ghi log CSV.
 */
public class BenchmarkSample {
    private final int seq;
    private final double valueMs;
    private final String status;
    private final String detail;

    public BenchmarkSample(int seq, double valueMs, String status, String detail) {
        this.seq = seq;
        this.valueMs = valueMs;
        this.status = status;
        this.detail = detail == null ? "" : detail;
    }

    public int getSeq() {
        return seq;
    }

    public double getValueMs() {
        return valueMs;
    }

    public String getStatus() {
        return status;
    }

    public String getDetail() {
        return detail;
    }
}
