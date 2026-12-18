package com.orangebomb123.cleanexit;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;

/**
 * Configuration for CleanExit, read from {@code config/clean-exit.properties}.
 *
 * <p>Pure Java (no Minecraft types) so it can be unit tested. Every bad value falls back to the
 * default and adds a warning instead of failing the game start.</p>
 *
 * <p>The file is parsed as plain {@code key=value} lines (comments start with {@code #} or
 * {@code !}) instead of {@link java.util.Properties}: that way regex values such as
 * {@code ignoreThreads=^Foo-\d+$} are taken literally and do not need doubled backslashes.</p>
 */
public final class CleanExitConfig {

    public static final String FILE_NAME = "clean-exit.properties";

    public static final boolean DEFAULT_ENABLED = true;
    public static final long DEFAULT_GRACE_MS = 5_000L;
    public static final long DEFAULT_INTERRUPT_WAIT_MS = 1_000L;
    public static final long DEFAULT_FORCE_TIMEOUT_MS = 3_000L;
    public static final boolean DEFAULT_LOG_STRAY_THREADS = true;
    public static final boolean DEFAULT_DRY_RUN = false;
    public static final boolean DEFAULT_INTERRUPT_STRAY_THREADS = true;
    public static final String DEFAULT_IGNORE_THREADS = "^CleanExit-.*$";
    public static final long DEFAULT_MAX_LOG_BYTES = 1_048_576L;
    public static final int DEFAULT_MAX_STACK_FRAMES = 8;

    /**
     * Safety cap for {@code graceMs + interruptWaitMs + forceTimeoutMs}. The vanilla client
     * shutdown watchdog fires roughly 15 seconds after post-main on 26.3, so the total wait must
     * stay well below that. Defaults add up to 9 seconds.
     */
    public static final long SAFE_TOTAL_MS = 12_000L;

    private static final long MAX_SINGLE_TIMING_MS = 60_000L;
    private static final long MIN_LOG_BYTES = 1_024L;
    private static final long MAX_LOG_BYTES = 64L * 1024L * 1024L;
    private static final int MIN_STACK_FRAMES = 0;
    private static final int MAX_STACK_FRAMES = 32;

    private boolean enabled = DEFAULT_ENABLED;
    private long graceMs = DEFAULT_GRACE_MS;
    private long interruptWaitMs = DEFAULT_INTERRUPT_WAIT_MS;
    private long forceTimeoutMs = DEFAULT_FORCE_TIMEOUT_MS;
    private boolean logStrayThreads = DEFAULT_LOG_STRAY_THREADS;
    private boolean dryRun = DEFAULT_DRY_RUN;
    private boolean interruptStrayThreads = DEFAULT_INTERRUPT_STRAY_THREADS;
    private String ignoreThreadsSource = DEFAULT_IGNORE_THREADS;
    private List<Pattern> ignorePatterns = compile(DEFAULT_IGNORE_THREADS, new ArrayList<>());
    private long maxLogBytes = DEFAULT_MAX_LOG_BYTES;
    private int maxStackFrames = DEFAULT_MAX_STACK_FRAMES;

    private CleanExitConfig() {
    }

    public static CleanExitConfig defaults() {
        return new CleanExitConfig();
    }

    /**
     * Loads the config. A missing file is created with the default values; an unreadable file
     * falls back to defaults; bad values fall back individually. Warnings are appended to
     * {@code warnings}.
     */
    public static CleanExitConfig load(Path file, List<String> warnings) {
        CleanExitConfig cfg = defaults();
        if (!Files.exists(file)) {
            warnings.add("config file missing, writing defaults");
            cfg.write(file, warnings);
            return cfg;
        }
        Map<String, String> values;
        try {
            values = parseLines(Files.readAllLines(file, StandardCharsets.UTF_8), warnings);
        } catch (IOException e) {
            warnings.add("config file unreadable (" + e.getClass().getSimpleName()
                    + "), falling back to defaults");
            return defaults();
        }
        cfg.apply(values, warnings);
        cfg.enforceSafetyCap(warnings);
        return cfg;
    }

    private static Map<String, String> parseLines(List<String> lines, List<String> warnings) {
        Map<String, String> values = new LinkedHashMap<>();
        int lineNo = 0;
        for (String line : lines) {
            lineNo++;
            String trimmed = line.strip();
            if (trimmed.isEmpty() || trimmed.startsWith("#") || trimmed.startsWith("!")) {
                continue;
            }
            int eq = trimmed.indexOf('=');
            if (eq < 0) {
                warnings.add("config line " + lineNo + " is not key=value, ignored");
                continue;
            }
            String key = trimmed.substring(0, eq).strip();
            if (key.isEmpty()) {
                warnings.add("config line " + lineNo + " has an empty key, ignored");
                continue;
            }
            values.put(key, trimmed.substring(eq + 1).strip());
        }
        return values;
    }

    private void apply(Map<String, String> values, List<String> warnings) {
        enabled = readBoolean(values, "enabled", DEFAULT_ENABLED, warnings);
        graceMs = readLong(values, "graceMs", DEFAULT_GRACE_MS, 0L, MAX_SINGLE_TIMING_MS, warnings);
        forceTimeoutMs = readLong(values, "forceTimeoutMs", DEFAULT_FORCE_TIMEOUT_MS, 0L, MAX_SINGLE_TIMING_MS, warnings);
        interruptWaitMs = readLong(values, "interruptWaitMs", DEFAULT_INTERRUPT_WAIT_MS, 0L, MAX_SINGLE_TIMING_MS, warnings);
        logStrayThreads = readBoolean(values, "logStrayThreads", DEFAULT_LOG_STRAY_THREADS, warnings);
        dryRun = readBoolean(values, "dryRun", DEFAULT_DRY_RUN, warnings);
        interruptStrayThreads = readBoolean(values, "interruptStrayThreads", DEFAULT_INTERRUPT_STRAY_THREADS, warnings);
        maxLogBytes = readLong(values, "maxLogBytes", DEFAULT_MAX_LOG_BYTES, MIN_LOG_BYTES, MAX_LOG_BYTES, warnings);
        maxStackFrames = (int) readLong(values, "maxStackFrames", DEFAULT_MAX_STACK_FRAMES,
                MIN_STACK_FRAMES, MAX_STACK_FRAMES, warnings);

        String raw = values.get("ignoreThreads");
        if (raw == null) {
            ignoreThreadsSource = DEFAULT_IGNORE_THREADS;
            ignorePatterns = compile(DEFAULT_IGNORE_THREADS, warnings);
        } else {
            ignoreThreadsSource = raw;
            ignorePatterns = compile(raw, warnings);
        }
    }

    /**
     * Scales the three timing values down proportionally when their sum would exceed
     * {@link #SAFE_TOTAL_MS}, so a misconfiguration can never outrun the shutdown watchdog.
     */
    private void enforceSafetyCap(List<String> warnings) {
        long total = graceMs + interruptWaitMs + forceTimeoutMs;
        if (total <= SAFE_TOTAL_MS) {
            return;
        }
        warnings.add("graceMs + interruptWaitMs + forceTimeoutMs = " + total
                + " ms exceeds the safe cap of " + SAFE_TOTAL_MS
                + " ms, scaling the values down proportionally");
        double factor = (double) SAFE_TOTAL_MS / (double) total;
        graceMs = (long) (graceMs * factor);
        interruptWaitMs = (long) (interruptWaitMs * factor);
        forceTimeoutMs = (long) (forceTimeoutMs * factor);
        long now = graceMs + interruptWaitMs + forceTimeoutMs;
        if (now > SAFE_TOTAL_MS) {
            forceTimeoutMs = Math.max(0L, forceTimeoutMs - (now - SAFE_TOTAL_MS));
        }
    }

    private void write(Path file, List<String> warnings) {
        try {
            Path parent = file.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(file, defaultFileContent(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            warnings.add("could not write default config (" + e.getClass().getSimpleName()
                    + "), using in-memory defaults");
        }
    }

    private static String defaultFileContent() {
        StringBuilder sb = new StringBuilder();
        sb.append("# CleanExit configuration (plain key=value lines, # starts a comment)\n");
        sb.append("# Total of graceMs + interruptWaitMs + forceTimeoutMs is capped at ")
                .append(SAFE_TOTAL_MS).append(" ms so it stays below the vanilla shutdown watchdog.\n");
        sb.append("\n");
        sb.append("# Master switch. false = behave exactly like vanilla.\n");
        sb.append("enabled=").append(DEFAULT_ENABLED).append('\n');
        sb.append("\n");
        sb.append("# Milliseconds to wait after the normal shutdown finished, before forcing anything.\n");
        sb.append("graceMs=").append(DEFAULT_GRACE_MS).append('\n');
        sb.append("\n");
        sb.append("# Total budget for forcing the exit: half is waited before System.exit(0),\n");
        sb.append("# the other half before Runtime.halt(0) as fallback.\n");
        sb.append("forceTimeoutMs=").append(DEFAULT_FORCE_TIMEOUT_MS).append('\n');
        sb.append("\n");
        sb.append("# Milliseconds to wait after interrupting stray threads, before forcing the exit.\n");
        sb.append("interruptWaitMs=").append(DEFAULT_INTERRUPT_WAIT_MS).append('\n');
        sb.append("\n");
        sb.append("# Log the remaining non-daemon threads (name, state, top stack frames).\n");
        sb.append("logStrayThreads=").append(DEFAULT_LOG_STRAY_THREADS).append('\n');
        sb.append("\n");
        sb.append("# Diagnostics: only log, never interrupt or force the exit.\n");
        sb.append("dryRun=").append(DEFAULT_DRY_RUN).append('\n');
        sb.append("\n");
        sb.append("# Interrupt the stray threads before forcing the exit.\n");
        sb.append("interruptStrayThreads=").append(DEFAULT_INTERRUPT_STRAY_THREADS).append('\n');
        sb.append("\n");
        sb.append("# Comma separated regexes of thread names to ignore (taken literally, no backslash escaping).\n");
        sb.append("ignoreThreads=").append(DEFAULT_IGNORE_THREADS).append('\n');
        sb.append("\n");
        sb.append("# Log file is rotated on the next start once it grows past this many bytes.\n");
        sb.append("maxLogBytes=").append(DEFAULT_MAX_LOG_BYTES).append('\n');
        sb.append("\n");
        sb.append("# Maximum number of stack frames logged per stray thread.\n");
        sb.append("maxStackFrames=").append(DEFAULT_MAX_STACK_FRAMES).append('\n');
        return sb.toString();
    }

    private static boolean readBoolean(Map<String, String> values, String key, boolean def,
                                       List<String> warnings) {
        String value = values.get(key);
        if (value == null) {
            return def;
        }
        String v = value.toLowerCase(Locale.ROOT);
        if ("true".equals(v)) {
            return true;
        }
        if ("false".equals(v)) {
            return false;
        }
        warnings.add(key + "='" + value + "' is not a boolean, using default " + def);
        return def;
    }

    private static long readLong(Map<String, String> values, String key, long def, long min, long max,
                                 List<String> warnings) {
        String value = values.get(key);
        if (value == null) {
            return def;
        }
        long parsed;
        try {
            parsed = Long.parseLong(value);
        } catch (NumberFormatException e) {
            warnings.add(key + "='" + value + "' is not a number, using default " + def);
            return def;
        }
        if (parsed < min || parsed > max) {
            warnings.add(key + "=" + parsed + " is outside [" + min + ", " + max
                    + "], using default " + def);
            return def;
        }
        return parsed;
    }

    private static List<Pattern> compile(String raw, List<String> warnings) {
        if (raw == null || raw.isBlank()) {
            return Collections.emptyList();
        }
        List<Pattern> patterns = new ArrayList<>();
        for (String part : raw.split(",")) {
            String candidate = part.strip();
            if (candidate.isEmpty()) {
                continue;
            }
            try {
                patterns.add(Pattern.compile(candidate));
            } catch (PatternSyntaxException e) {
                warnings.add("ignoreThreads entry '" + candidate + "' is not a valid regex, ignored");
            }
        }
        return Collections.unmodifiableList(patterns);
    }

    /** True when the given thread name matches one of the configured ignore regexes. */
    public boolean ignores(String threadName) {
        if (threadName == null) {
            return false;
        }
        for (Pattern pattern : ignorePatterns) {
            if (pattern.matcher(threadName).matches()) {
                return true;
            }
        }
        return false;
    }

    /** Sum of grace + interrupt wait + force budget in milliseconds. */
    public long totalTimingMs() {
        return graceMs + interruptWaitMs + forceTimeoutMs;
    }

    public String describeForLog() {
        return "enabled=" + enabled
                + ", graceMs=" + graceMs
                + ", interruptWaitMs=" + interruptWaitMs
                + ", forceTimeoutMs=" + forceTimeoutMs
                + ", logStrayThreads=" + logStrayThreads
                + ", dryRun=" + dryRun
                + ", interruptStrayThreads=" + interruptStrayThreads
                + ", ignoreThreads=" + ignoreThreadsSource
                + ", maxLogBytes=" + maxLogBytes
                + ", maxStackFrames=" + maxStackFrames;
    }

    public boolean enabled() {
        return enabled;
    }

    public long graceMs() {
        return graceMs;
    }

    public long interruptWaitMs() {
        return interruptWaitMs;
    }

    public long forceTimeoutMs() {
        return forceTimeoutMs;
    }

    public boolean logStrayThreads() {
        return logStrayThreads;
    }

    public boolean dryRun() {
        return dryRun;
    }

    public boolean interruptStrayThreads() {
        return interruptStrayThreads;
    }

    public String ignoreThreadsSource() {
        return ignoreThreadsSource;
    }

    public long maxLogBytes() {
        return maxLogBytes;
    }

    public int maxStackFrames() {
        return maxStackFrames;
    }
}
