package com.orangebomb123.cleanexit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CleanExitLogTest {

    @TempDir
    Path tmp;

    @Test
    void writesPrefixedLinesAndFlushes() throws Exception {
        List<String> warnings = new ArrayList<>();
        CleanExitLog log = new CleanExitLog(tmp.resolve("logs"), 1_048_576L, warnings);
        log.info("hello world");
        log.flush();

        Path file = tmp.resolve("logs").resolve(CleanExitLog.FILE_NAME);
        assertTrue(Files.isRegularFile(file));
        String content = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(content.contains("[INFO] hello world"), content);
        assertTrue(warnings.isEmpty(), "warnings: " + warnings);
        log.close();
    }

    @Test
    void oversizedLogIsRotatedOnStartup() throws Exception {
        Path logsDir = tmp.resolve("logs");
        Files.createDirectories(logsDir);
        Path file = logsDir.resolve(CleanExitLog.FILE_NAME);
        Files.writeString(file, "x".repeat(4096), StandardCharsets.UTF_8);

        CleanExitLog log = new CleanExitLog(logsDir, 1024L, new ArrayList<>());
        log.info("fresh start");

        Path backup = logsDir.resolve(CleanExitLog.FILE_NAME + ".1");
        assertTrue(Files.isRegularFile(backup), "old log should be rotated to .1");
        assertEquals(4096L, Files.size(backup));
        String content = Files.readString(file, StandardCharsets.UTF_8);
        assertFalse(content.contains("x".repeat(100)));
        assertTrue(content.contains("fresh start"));
        log.close();
    }

    @Test
    void smallLogIsAppendedNotRotated() throws Exception {
        Path logsDir = tmp.resolve("logs");
        Files.createDirectories(logsDir);
        Path file = logsDir.resolve(CleanExitLog.FILE_NAME);
        Files.writeString(file, "previous line\n", StandardCharsets.UTF_8);

        CleanExitLog log = new CleanExitLog(logsDir, 1_048_576L, new ArrayList<>());
        log.info("appended");

        assertFalse(Files.exists(logsDir.resolve(CleanExitLog.FILE_NAME + ".1")));
        String content = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(content.startsWith("previous line"));
        assertTrue(content.contains("appended"));
        log.close();
    }
}
