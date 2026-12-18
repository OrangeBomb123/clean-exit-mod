package com.orangebomb123.cleanexit;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Coordinates the clean exit after Minecraft's normal shutdown finished.
 *
 * <p>Only the normal stop path ({@code Minecraft.exitWorldAndClose()} RETURN, which is reached
 * after the world was saved and the client resources were closed) starts the watcher. Crash paths
 * call {@code System.exit} inside {@code Minecraft.run()} and never reach the injection point, so
 * crash reports and non-zero exit codes stay untouched.</p>
 *
 * <p>All threads created here are daemon threads named with the {@code CleanExit-} prefix, so
 * they never keep the JVM alive on their own.</p>
 */
public final class ShutdownCoordinator {

    public static final String WATCH_THREAD_NAME = "CleanExit-Watch";
    public static final String EXIT_THREAD_NAME = "CleanExit-Exit";
    public static final String HOOK_THREAD_NAME = "CleanExit-ShutdownHook";
    static final String OWN_THREAD_PREFIX = "CleanExit-";

    /** Threads belonging to the JVM or Minecraft itself; never reported as stray, never interrupted. */
    private static final Set<String> SYSTEM_THREAD_NAMES = Set.of(
            "DestroyJavaVM",
            "Render thread",
            "main",
            "Server thread",
            "Client Shutdown Thread",
            "Reference Handler",
            "Finalizer",
            "Signal Dispatcher",
            "Notification Thread",
            "Attach Listener",
            "Common-Cleaner",
            "process reaper"
    );

    /** Vanilla 26.3 names its shutdown watchdog threads {@code Client shutdown watchdog #<n>}. */
    private static final String WATCHDOG_THREAD_PREFIX = "Client shutdown watchdog";

    private static final AtomicBoolean STARTED = new AtomicBoolean(false);
    private static volatile CleanExitConfig config = CleanExitConfig.defaults();
    private static volatile CleanExitLog log;
    private static volatile long detectedAtNanos;
    private static volatile boolean shutdownHookInstalled;

    private ShutdownCoordinator() {
    }

    /** Wires the coordinator to the loaded configuration and log. */
    public static void configure(CleanExitConfig cfg, CleanExitLog logger) {
        config = cfg != null ? cfg : CleanExitConfig.defaults();
        log = logger;
    }

    /**
     * Registers a daemon shutdown hook that only logs the moment the JVM shutdown sequence
     * starts (covers the "process exited naturally" outcome).
     */
    public static void installShutdownHook() {
        if (shutdownHookInstalled) {
            return;
        }
        synchronized (ShutdownCoordinator.class) {
            if (shutdownHookInstalled) {
                return;
            }
            try {
                Thread hook = new Thread(ShutdownCoordinator::onJvmShutdown, HOOK_THREAD_NAME);
                hook.setDaemon(true);
                Runtime.getRuntime().addShutdownHook(hook);
                shutdownHookInstalled = true;
            } catch (Throwable t) {
                safeFail(log, "could not register the shutdown hook", t);
            }
        }
    }

    private static void onJvmShutdown() {
        try {
            CleanExitLog logger = log;
            if (logger == null) {
                return;
            }
            long detected = detectedAtNanos;
            if (detected != 0L) {
                logger.info("JVM shutdown sequence started " + elapsedSinceDetection()
                        + " ms after the normal shutdown was detected");
            } else {
                logger.info("JVM shutdown sequence started without a normal shutdown detection");
            }
            logger.flush();
        } catch (Throwable ignored) {
            // never let the hook throw
        }
    }

    /**
     * Entry point for the normal shutdown hook. Safe to call repeatedly and from any thread:
     * only the first call starts the watcher thread.
     */
    public static void onNormalShutdownDetected(String source) {
        CleanExitLog logger = log;
        try {
            CleanExitConfig cfg = config;
            if (cfg == null || !cfg.enabled()) {
                if (logger != null) {
                    logger.info("normal shutdown detected (" + source
                            + ") but enabled=false; doing nothing");
                }
                return;
            }
            if (!STARTED.compareAndSet(false, true)) {
                if (logger != null) {
                    logger.info("normal shutdown detected again (" + source
                            + "); coordinator already started, ignoring the duplicate trigger");
                }
                return;
            }
            detectedAtNanos = System.nanoTime();
            if (logger != null) {
                logger.info("normal shutdown detected (source=" + source + ")");
                logger.info("config: " + cfg.describeForLog());
                logger.info("starting watcher thread '" + WATCH_THREAD_NAME + "' (daemon=true)");
            }
            Thread watcher = new Thread(() -> runWatcher(cfg, logger), WATCH_THREAD_NAME);
            watcher.setDaemon(true);
            watcher.start();
        } catch (Throwable t) {
            safeFail(logger, "failed to start the shutdown coordinator; leaving the JVM to exit normally", t);
        }
    }

    private static void runWatcher(CleanExitConfig cfg, CleanExitLog logger) {
        try {
            if (logger != null) {
                logger.info("grace period started: waiting " + cfg.graceMs()
                        + " ms for the process to exit naturally");
            }
            sleep(cfg.graceMs());
            if (logger != null) {
                logger.info("grace period ended after " + elapsedSinceDetection() + " ms");
            }

            List<StrayThread> stray = collectStrayThreads(cfg);
            if (cfg.logStrayThreads()) {
                logStrayThreads(logger, stray, cfg.maxStackFrames());
            }

            if (cfg.dryRun()) {
                if (logger != null) {
                    logger.info("dryRun=true: no interrupt, no System.exit, no halt; "
                            + "leaving the remaining threads alone");
                }
                return;
            }

            if (cfg.interruptStrayThreads() && !stray.isEmpty()) {
                int interrupted = 0;
                for (StrayThread strayThread : stray) {
                    Thread thread = strayThread.thread();
                    if (thread.isAlive()) {
                        try {
                            thread.interrupt();
                            interrupted++;
                        } catch (Throwable ignored) {
                            // a thread refusing interrupt must not stop the exit
                        }
                    }
                }
                if (logger != null) {
                    logger.info("interrupted " + interrupted + " stray thread(s); waiting "
                            + cfg.interruptWaitMs() + " ms");
                }
                sleep(cfg.interruptWaitMs());
            }

            // Force phase: wait forceTimeoutMs/2, then System.exit(0) so shutdown hooks still run,
            // wait the remaining half, then Runtime.halt(0) as the last resort.
            long beforeExit = cfg.forceTimeoutMs() / 2;
            long afterExit = cfg.forceTimeoutMs() - beforeExit;
            sleep(beforeExit);

            if (logger != null) {
                logger.info("calling System.exit(0) after " + elapsedSinceDetection() + " ms");
                logger.flush();
            }
            Thread exitThread = new Thread(() -> {
                try {
                    System.exit(0);
                } catch (Throwable ignored) {
                    // fall through to the halt fallback in the watcher thread
                }
            }, EXIT_THREAD_NAME);
            exitThread.setDaemon(true);
            exitThread.start();

            sleep(afterExit);

            if (logger != null) {
                logger.info("process still alive " + elapsedSinceDetection()
                        + " ms after the normal shutdown was detected; calling Runtime.halt(0)");
                logger.flush();
            }
            Runtime.getRuntime().halt(0);
        } catch (Throwable t) {
            safeFail(logger, "shutdown coordinator failed; leaving the JVM to exit on its own", t);
        }
    }

    /**
     * Collects the threads that would keep the JVM alive: non-daemon threads that are not the
     * watcher itself, not CleanExit threads, not the vanilla watchdog, not JVM/Minecraft system
     * threads and not matched by the configured ignore regexes.
     */
    static List<StrayThread> collectStrayThreads(CleanExitConfig cfg) {
        List<StrayThread> result = new ArrayList<>();
        Map<Thread, StackTraceElement[]> traces;
        try {
            traces = Thread.getAllStackTraces();
        } catch (Throwable t) {
            return result;
        }
        Thread self = Thread.currentThread();
        for (Map.Entry<Thread, StackTraceElement[]> entry : traces.entrySet()) {
            Thread thread = entry.getKey();
            if (thread == self || thread.isDaemon()) {
                continue;
            }
            String name = thread.getName() == null ? "" : thread.getName();
            if (isOwnThreadName(name) || isSystemThreadName(name) || cfg.ignores(name)) {
                continue;
            }
            result.add(new StrayThread(thread, name, thread.getState().name(), entry.getValue()));
        }
        result.sort(Comparator.comparing(StrayThread::name).thenComparingLong(s -> s.thread().threadId()));
        return result;
    }

    private static void logStrayThreads(CleanExitLog logger, List<StrayThread> stray, int maxFrames) {
        if (logger == null) {
            return;
        }
        if (stray.isEmpty()) {
            logger.info("stray non-daemon threads: none");
            return;
        }
        logger.info("stray non-daemon threads: " + stray.size());
        for (StrayThread strayThread : stray) {
            logger.info("  thread \"" + strayThread.name() + "\" (id="
                    + strayThread.thread().threadId() + ") state=" + strayThread.state());
            StackTraceElement[] frames = strayThread.frames();
            if (frames == null) {
                continue;
            }
            int limit = Math.min(Math.max(0, maxFrames), frames.length);
            for (int i = 0; i < limit; i++) {
                logger.info("      at " + frames[i]);
            }
            if (frames.length > limit) {
                logger.info("      ... " + (frames.length - limit) + " more frame(s)");
            }
        }
    }

    static boolean isOwnThreadName(String name) {
        return name != null && name.startsWith(OWN_THREAD_PREFIX);
    }

    static boolean isSystemThreadName(String name) {
        if (name == null) {
            return false;
        }
        return SYSTEM_THREAD_NAMES.contains(name) || name.startsWith(WATCHDOG_THREAD_PREFIX);
    }

    private static long elapsedSinceDetection() {
        long detected = detectedAtNanos;
        if (detected == 0L) {
            return -1L;
        }
        return (System.nanoTime() - detected) / 1_000_000L;
    }

    private static void sleep(long ms) {
        if (ms <= 0L) {
            return;
        }
        try {
            Thread.sleep(ms);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Logs an exception type and its stack frames only (no message, which could contain paths or
     * account data) and never rethrows.
     */
    private static void safeFail(CleanExitLog logger, String what, Throwable t) {
        if (logger == null) {
            return;
        }
        try {
            logger.info(what + ": " + t.getClass().getName());
            StackTraceElement[] frames = t.getStackTrace();
            int limit = Math.min(6, frames.length);
            for (int i = 0; i < limit; i++) {
                logger.info("      at " + frames[i]);
            }
            logger.flush();
        } catch (Throwable ignored) {
            // nothing sensible to do
        }
    }

    /** Snapshot of a stray non-daemon thread. */
    record StrayThread(Thread thread, String name, String state, StackTraceElement[] frames) {
    }
}
