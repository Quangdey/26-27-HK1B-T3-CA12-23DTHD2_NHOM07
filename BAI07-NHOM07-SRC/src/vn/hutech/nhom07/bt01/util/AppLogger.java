package vn.hutech.nhom07.bt01.util;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Bộ ghi nhật ký tập trung của ứng dụng, hiển thị theo thời gian thực lên giao diện
 * và ghi lưu vào thư mục logs/ phục vụ đối chiếu khi demo.
 */
public class AppLogger {
    private static final DateTimeFormatter TS_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");
    private final List<Consumer<String>> listeners = new CopyOnWriteArrayList<>();
    private final File logFile;

    public AppLogger(String filePrefix) {
        File dir = new File("logs");
        if (!dir.exists()) {
            dir.mkdirs();
        }
        String stamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss"));
        this.logFile = new File(dir, filePrefix + "_" + stamp + ".log");
    }

    public void addListener(Consumer<String> listener) {
        listeners.add(listener);
    }

    public void info(String category, String message) {
        log("INFO", category, message);
    }

    public void warn(String category, String message) {
        log("WARN", category, message);
    }

    public void error(String category, String message) {
        log("ERROR", category, message);
    }

    private void log(String level, String category, String message) {
        String line = String.format("[%s] [%s] [%s] %s",
                LocalDateTime.now().format(TS_FMT), level, category, message);
        System.out.println(line);
        appendToFile(line);
        for (Consumer<String> listener : listeners) {
            try {
                listener.accept(line);
            } catch (Exception ignored) {
            }
        }
    }

    private synchronized void appendToFile(String line) {
        try (PrintWriter pw = new PrintWriter(new FileWriter(logFile, true))) {
            pw.println(line);
        } catch (IOException ignored) {
        }
    }

    public File getLogFile() {
        return logFile;
    }
}
