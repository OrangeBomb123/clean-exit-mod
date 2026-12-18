package com.orangebomb123.cleanexit;

import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Dedicated log file {@code logs/clean-exit.log}.
 *
 * <p>The file handle is opened lazily on the first write, every line is flushed immediately, and
 * the file is rotated to {@code clean-exit.log.1} on startup once it grows past the configured
 * size. Writing never throws into the caller.</p>
 */
public final class CleanExitLog {

    public static final String FILE_NAME = "clean-exit.log";
    private static final DateTimeFormatter TIMESTAMP = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS");

    private final Path file;
    private final Path backup;
    private final long maxBytes;
    private final Object lock = new Object();
    private BufferedWriter writer;

    public CleanExitLog(Path logsDir, long maxBytes, List<String> warnings) {
        this.file = logsDir.resolve(FILE_NAME);
        this.backup = logsDir.resolve(FILE_NAME + ".1");
        this.maxBytes = Math.max(1_024L, maxBytes);
        try {
            Files.createDirectories(logsDir);
        } catch (IOException e) {
            warnings.add("could not create log directory (" + e.getClass().getSimpleName() + ")");
        }
        rotateIfNeeded(warnings);
    }

    private void rotateIfNeeded(List<String> warnings) {
        try {
            if (Files.exists(file) && Files.size(file) > maxBytes) {
                Files.move(file, backup, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            warnings.add("could not rotate log file (" + e.getClass().getSimpleName() + ")");
        }
    }

    public void info(String message) {
        write("INFO", message);
    }

    public void warn(String message) {
        write("WARN", message);
    }

    private void write(String level, String message) {
        String line = "[" + LocalDateTime.now().format(TIMESTAMP) + "] [" + level + "] " + message;
        synchronized (lock) {
            try {
                if (writer == null) {
                    writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8,
                            StandardOpenOption.CREATE, StandardOpenOption.WRITE, StandardOpenOption.APPEND);
                }
                writer.write(line);
                writer.newLine();
                writer.flush();
            } catch (IOException e) {
                // Logging must never take the game down.
                System.err.println("[CleanExit] log write failed: " + e.getClass().getSimpleName());
            }
        }
    }

    public void flush() {
        synchronized (lock) {
            try {
                if (writer != null) {
                    writer.flush();
                }
            } catch (IOException ignored) {
                // nothing sensible to do while shutting down
            }
        }
    }

    public void close() {
        synchronized (lock) {
            try {
                if (writer != null) {
                    writer.flush();
                    writer.close();
                }
            } catch (IOException ignored) {
                // nothing sensible to do while shutting down
            }
            writer = null;
        }
    }

    public Path file() {
        return file;
    }
}
