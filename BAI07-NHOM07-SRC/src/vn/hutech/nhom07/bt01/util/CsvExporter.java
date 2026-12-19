package vn.hutech.nhom07.bt01.util;

import vn.hutech.nhom07.bt01.model.BenchmarkSample;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * Tiện ích xuất kết quả đo đạc sang tệp CSV (UTF-8) trong thư mục logs/
 * để lập bảng, vẽ biểu đồ và đối chiếu khi demo trực tiếp.
 */
public final class CsvExporter {

    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss");

    private CsvExporter() {
    }

    public static File exportSamples(String prefix, String headerLine, List<BenchmarkSample> samples,
                                     String metadataComment) throws IOException {
        File dir = new File("logs");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        String fileName = prefix + "_" + LocalDateTime.now().format(FILE_TS) + ".csv";
        File outFile = new File(dir, fileName);
        try (PrintWriter pw = new PrintWriter(new OutputStreamWriter(
                new FileOutputStream(outFile), StandardCharsets.UTF_8))) {
            if (metadataComment != null && !metadataComment.isEmpty()) {
                pw.println("# " + metadataComment);
            }
            pw.println(headerLine);
            for (BenchmarkSample sample : samples) {
                pw.printf(Locale.US, "%d,%.3f,%s,%s%n",
                        sample.getSeq(),
                        sample.getValueMs(),
                        escapeCsv(sample.getStatus()),
                        escapeCsv(sample.getDetail()));
            }
        }
        return outFile;
    }

    private static String escapeCsv(String text) {
        if (text == null) {
            return "";
        }
        if (text.contains(",") || text.contains("\"") || text.contains("\n")) {
            return "\"" + text.replace("\"", "\"\"") + "\"";
        }
        return text;
    }
}
