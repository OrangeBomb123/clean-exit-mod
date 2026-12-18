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

class CleanExitConfigTest {

    @TempDir
    Path tmp;

    @Test
    void missingFileIsCreatedWithDefaults() throws Exception {
        Path file = tmp.resolve("config").resolve(CleanExitConfig.FILE_NAME);
        List<String> warnings = new ArrayList<>();

        CleanExitConfig cfg = CleanExitConfig.load(file, warnings);

        assertTrue(Files.isRegularFile(file), "default config should be written");
        String content = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(content.contains("enabled=true"));
        assertTrue(content.contains("graceMs=5000"));
        assertTrue(content.contains("forceTimeoutMs=3000"));
        assertTrue(content.contains("ignoreThreads=^CleanExit-.*$"));
        assertTrue(cfg.enabled());
        assertEquals(5000L, cfg.graceMs());
        assertEquals(3000L, cfg.forceTimeoutMs());
        assertEquals(9000L, cfg.totalTimingMs());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("missing")));
    }

    @Test
    void validCustomValuesAreParsed() throws Exception {
        Path file = tmp.resolve("custom.properties");
        Files.writeString(file, String.join("\n",
                "enabled=false",
                "graceMs=2000",
                "forceTimeoutMs=4000",
                "interruptWaitMs=500",
                "logStrayThreads=false",
                "dryRun=true",
                "interruptStrayThreads=false",
                "ignoreThreads=^Foo.*$,^Bar-\\d+$",
                "maxStackFrames=5",
                "maxLogBytes=2048"), StandardCharsets.UTF_8);
        List<String> warnings = new ArrayList<>();

        CleanExitConfig cfg = CleanExitConfig.load(file, warnings);

        assertFalse(cfg.enabled());
        assertEquals(2000L, cfg.graceMs());
        assertEquals(4000L, cfg.forceTimeoutMs());
        assertEquals(500L, cfg.interruptWaitMs());
        assertFalse(cfg.logStrayThreads());
        assertTrue(cfg.dryRun());
        assertFalse(cfg.interruptStrayThreads());
        assertEquals(5, cfg.maxStackFrames());
        assertEquals(2048L, cfg.maxLogBytes());
        assertTrue(cfg.ignores("FooBar"));
        assertTrue(cfg.ignores("Bar-42"));
        assertFalse(cfg.ignores("Baz"));
        assertEquals(6500L, cfg.totalTimingMs());
        assertTrue(warnings.isEmpty(), "no warnings expected, got: " + warnings);
    }

    @Test
    void badValuesFallBackToDefaultsWithWarnings() throws Exception {
        Path file = tmp.resolve("bad.properties");
        Files.writeString(file, String.join("\n",
                "enabled=maybe",
                "graceMs=abc",
                "forceTimeoutMs=-5",
                "ignoreThreads=[unclosed"), StandardCharsets.UTF_8);
        List<String> warnings = new ArrayList<>();

        CleanExitConfig cfg = CleanExitConfig.load(file, warnings);

        assertTrue(cfg.enabled());
        assertEquals(CleanExitConfig.DEFAULT_GRACE_MS, cfg.graceMs());
        assertEquals(CleanExitConfig.DEFAULT_FORCE_TIMEOUT_MS, cfg.forceTimeoutMs());
        assertEquals(4, warnings.size(), "one warning per bad value: " + warnings);
        assertFalse(cfg.ignores("[unclosed"));
    }

    @Test
    void timingSumOverCapIsScaledDown() throws Exception {
        Path file = tmp.resolve("slow.properties");
        Files.writeString(file, String.join("\n",
                "graceMs=10000",
                "interruptWaitMs=5000",
                "forceTimeoutMs=5000"), StandardCharsets.UTF_8);
        List<String> warnings = new ArrayList<>();

        CleanExitConfig cfg = CleanExitConfig.load(file, warnings);

        assertTrue(cfg.totalTimingMs() <= CleanExitConfig.SAFE_TOTAL_MS,
                "scaled total should fit the cap, was " + cfg.totalTimingMs());
        assertTrue(cfg.graceMs() > 0 && cfg.forceTimeoutMs() > 0, "ratios are kept");
        assertTrue(warnings.stream().anyMatch(w -> w.contains("safe cap")));
    }

    @Test
    void malformedLinesAreReportedAndOtherKeysStillWork() throws Exception {
        Path file = tmp.resolve("malformed.properties");
        Files.writeString(file, "enabled=false\nthis line has no equals\ngraceMs=oops\n", StandardCharsets.UTF_8);
        List<String> warnings = new ArrayList<>();

        CleanExitConfig cfg = CleanExitConfig.load(file, warnings);

        assertFalse(cfg.enabled());
        assertEquals(CleanExitConfig.DEFAULT_GRACE_MS, cfg.graceMs());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("not key=value")), "warnings: " + warnings);
        assertTrue(warnings.stream().anyMatch(w -> w.contains("not a number")), "warnings: " + warnings);
    }

    @Test
    void unreadableConfigPathFallsBackToDefaults() throws Exception {
        Path file = tmp.resolve("a-directory-not-a-file");
        Files.createDirectory(file);
        List<String> warnings = new ArrayList<>();

        CleanExitConfig cfg = CleanExitConfig.load(file, warnings);

        assertTrue(cfg.enabled());
        assertEquals(CleanExitConfig.DEFAULT_GRACE_MS, cfg.graceMs());
        assertTrue(warnings.stream().anyMatch(w -> w.contains("unreadable")), "warnings: " + warnings);
    }

    @Test
    void ignoreThreadsEmptyDisablesPatterns() throws Exception {
        Path file = tmp.resolve("empty-ignore.properties");
        Files.writeString(file, "ignoreThreads=\n", StandardCharsets.UTF_8);
        List<String> warnings = new ArrayList<>();

        CleanExitConfig cfg = CleanExitConfig.load(file, warnings);

        assertFalse(cfg.ignores("anything"));
        assertTrue(warnings.isEmpty(), "empty ignoreThreads is valid, got: " + warnings);
    }
}
