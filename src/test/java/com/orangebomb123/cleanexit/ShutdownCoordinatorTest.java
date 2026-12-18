package com.orangebomb123.cleanexit;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShutdownCoordinatorTest {

    @TempDir
    Path tmp;

    private static Thread startWorker(String name, boolean daemon, CountDownLatch latch) {
        Thread t = new Thread(() -> {
            try {
                latch.await();
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            }
        }, name);
        t.setDaemon(daemon);
        t.start();
        return t;
    }

    private static void stopWorker(Thread t, CountDownLatch latch) throws Exception {
        if (t == null) {
            return;
        }
        latch.countDown();
        t.interrupt();
        t.join(TimeUnit.SECONDS.toMillis(5));
        if (t.isAlive()) {
            t.interrupt();
            t.join(TimeUnit.SECONDS.toMillis(2));
        }
    }

    @Test
    void strayThreadIsCollectedAndDaemonOrOwnThreadsAreNot() throws Exception {
        CountDownLatch latch = new CountDownLatch(1);
        Thread stray = startWorker("StrayTestWorker", false, latch);
        Thread daemon = startWorker("DaemonTestWorker", true, latch);
        Thread own = startWorker("CleanExit-TestOwn", false, latch);
        try {
            CleanExitConfig cfg = CleanExitConfig.defaults();
            List<ShutdownCoordinator.StrayThread> strayThreads = ShutdownCoordinator.collectStrayThreads(cfg);

            ShutdownCoordinator.StrayThread found = strayThreads.stream()
                    .filter(s -> s.name().equals("StrayTestWorker"))
                    .findFirst()
                    .orElse(null);
            assertNotNull(found, "non-daemon thread must be reported as stray");
            assertNotNull(found.state());
            assertNotNull(found.frames());

            assertNull(strayThreads.stream().filter(s -> s.name().equals("DaemonTestWorker")).findFirst().orElse(null));
            assertNull(strayThreads.stream().filter(s -> s.name().equals("CleanExit-TestOwn")).findFirst().orElse(null));
        } finally {
            stopWorker(stray, latch);
            stopWorker(daemon, latch);
            stopWorker(own, latch);
        }
    }

    @Test
    void ignoreRegexRemovesThreadFromStrayList() throws Exception {
        Path cfgFile = tmp.resolve(CleanExitConfig.FILE_NAME);
        Files.writeString(cfgFile, "ignoreThreads=^Ignored-.*$\n", StandardCharsets.UTF_8);
        CleanExitConfig cfg = CleanExitConfig.load(cfgFile, new java.util.ArrayList<>());

        CountDownLatch latch = new CountDownLatch(1);
        Thread ignored = startWorker("Ignored-Worker", false, latch);
        try {
            List<ShutdownCoordinator.StrayThread> strayThreads = ShutdownCoordinator.collectStrayThreads(cfg);
            assertNull(strayThreads.stream().filter(s -> s.name().equals("Ignored-Worker")).findFirst().orElse(null));
        } finally {
            stopWorker(ignored, latch);
        }
    }

    @Test
    void systemThreadNamesAreRecognised() {
        assertTrue(ShutdownCoordinator.isSystemThreadName("DestroyJavaVM"));
        assertTrue(ShutdownCoordinator.isSystemThreadName("Render thread"));
        assertTrue(ShutdownCoordinator.isSystemThreadName("Server thread"));
        assertTrue(ShutdownCoordinator.isSystemThreadName("Client Shutdown Thread"));
        assertTrue(ShutdownCoordinator.isSystemThreadName("Client shutdown watchdog #1"));
        assertFalse(ShutdownCoordinator.isSystemThreadName("Timer-1"));
        assertFalse(ShutdownCoordinator.isSystemThreadName("pool-6-thread-1"));
        assertTrue(ShutdownCoordinator.isOwnThreadName("CleanExit-Watch"));
        assertFalse(ShutdownCoordinator.isOwnThreadName("Timer-1"));
    }

    @Test
    void dryRunLogsStrayThreadsAndDoesNotForceExit() throws Exception {
        Path cfgFile = tmp.resolve("dry.properties");
        Files.writeString(cfgFile, String.join("\n",
                "enabled=true",
                "graceMs=0",
                "interruptWaitMs=0",
                "forceTimeoutMs=0",
                "dryRun=true",
                "logStrayThreads=true"), StandardCharsets.UTF_8);
        CleanExitConfig cfg = CleanExitConfig.load(cfgFile, new java.util.ArrayList<>());
        CleanExitLog log = new CleanExitLog(tmp.resolve("logs"), cfg.maxLogBytes(), new java.util.ArrayList<>());
        ShutdownCoordinator.configure(cfg, log);

        CountDownLatch latch = new CountDownLatch(1);
        Thread worker = startWorker("DryRunStrayWorker", false, latch);
        try {
            ShutdownCoordinator.onNormalShutdownDetected("unit-test");

            Path logFile = tmp.resolve("logs").resolve(CleanExitLog.FILE_NAME);
            String content = "";
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < deadline) {
                if (Files.exists(logFile)) {
                    content = Files.readString(logFile, StandardCharsets.UTF_8);
                    if (content.contains("dryRun=true: no interrupt")) {
                        break;
                    }
                }
                Thread.sleep(20);
            }
            assertTrue(content.contains("normal shutdown detected (source=unit-test)"), content);
            assertTrue(content.contains("DryRunStrayWorker"), content);
            assertTrue(content.contains("dryRun=true: no interrupt"), content);
            // The test JVM is still alive: dryRun must not have called System.exit / halt.
        } finally {
            stopWorker(worker, latch);
            log.close();
        }
    }
}
