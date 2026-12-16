package com.telepathicgrunt.fullstackwatchdog.test;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import net.fabricmc.fabric.api.client.gametest.v1.FabricClientGameTest;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.ReportType;
import net.minecraft.server.dedicated.ServerWatchdog;

public class WatchdogClientTest implements FabricClientGameTest {
    @Override
    public void runTest(ClientGameTestContext context) {
        try {
            checkWatchdog(context);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static void checkWatchdog(ClientGameTestContext context) throws InterruptedException {
        require(FabricLoader.getInstance().isModLoaded("fullstackwatchdog"), "Mod must be loaded");
        require(!FabricLoader.getInstance().isModLoaded("fabric-crash-report-info-v1"),
                "Exclude Fabric API crash reporter so only this mod expands watchdog dumps");
        CountDownLatch ready = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        Thread worker = new Thread(() -> outerMarker(ready, release), "FullStackWatchdog-depth-test");
        worker.setDaemon(true);
        worker.start();
        try {
            require(ready.await(10, TimeUnit.SECONDS), "Worker did not reach deep stack");
            ThreadInfo info = null;
            for (int attempt = 0; attempt < 100; attempt++) {
                info = ManagementFactory.getThreadMXBean().getThreadInfo(worker.threadId(), Integer.MAX_VALUE);
                if (info.getThreadState() == Thread.State.WAITING) break;
                Thread.sleep(10);
            }
            require(info != null && info.getThreadState() == Thread.State.WAITING, "Worker must be parked");
            require(info.getStackTrace().length > 8, "Fixture must exceed eight frames");
            String vanilla = info.toString();
            require(vanilla.lines().filter(line -> line.startsWith("\tat ")).count() == 8,
                    "Vanilla ThreadInfo must truncate at eight frames");
            require(!vanilla.contains(".outerMarker("), "Vanilla must omit the outer frame");
            String report = ServerWatchdog.createWatchdogCrashReport("FullStackWatchdog test", Thread.currentThread().threadId())
                    .getFriendlyReport(ReportType.CRASH);
            int start = report.indexOf("\"" + worker.getName() + "\"");
            require(start >= 0, "Watchdog must include worker in thread dump");
            String dump = report.substring(start, report.indexOf("\n\n", start));
            long frames = dump.lines().filter(line -> line.startsWith("\tat ")).count();
            require(dump.contains(".outerMarker("), "Watchdog dump must contain outerMarker beyond frame eight; got " + frames + " frames");
            require(frames == info.getStackTrace().length, "Watchdog must print all " + info.getStackTrace().length + " frames, got " + frames);
            require(dump.contains(" daemon") && dump.contains("WAITING"), "Thread metadata must be preserved");
            require(dump.contains("waiting on"), "Waiting lock detail must be preserved");
            System.out.println("FullStackWatchdog assertions passed: vanilla=8, watchdog=" + frames + ", outerMarker present, metadata and waiting lock preserved");
            context.takeScreenshot("fullstackwatchdog-loaded");
        } finally {
            release.countDown();
            worker.join(10000);
        }
    }

    private static void outerMarker(CountDownLatch ready, CountDownLatch release) {
        deepFrame(24, ready, release);
    }

    private static void deepFrame(int depth, CountDownLatch ready, CountDownLatch release) {
        if (depth > 0) {
            deepFrame(depth - 1, ready, release);
        } else {
            ready.countDown();
            try {
                release.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new AssertionError(e);
            }
        }
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}