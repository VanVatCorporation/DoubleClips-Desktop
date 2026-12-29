package com.vanvatcorporation.doubleclips.manager;

import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * Notices when the window stops answering and writes down what it was busy with (logs/freezes.txt in the app's folder, and the console).
 * After {@link #SHORT_MS} the UI thread's stack; after {@link #LONG_MS} every thread's, with the locks they wait for: a hang that never
 * ends is usually two threads waiting for each other. Nothing leaves the computer.
 */
public final class FreezeWatch {
    static final long SHORT_MS = 2000, LONG_MS = 8000;
    private static final long STEP_MS = 250;
    private static boolean started;

    private FreezeWatch() { }

    /** @param ui runs something on the UI thread @param uiThread that thread */
    public static synchronized void start(Consumer<Runnable> ui, Thread uiThread) {
        if (started) return;
        started = true;
        watch(ui, uiThread, text -> {
            System.err.println("[Freeze] " + text);
            LoggingManager.LogToExternalDisk("freezes.txt", new java.util.Date() + "\n" + text + "\n");
        });
    }

    static void watch(Consumer<Runnable> ui, Thread uiThread, Consumer<String> report) {
        Thread watcher = new Thread(() -> {
            try {
                while (true) look(ui, uiThread, report);
            } catch (InterruptedException | IllegalStateException stop) {
                // the app is closing
            }
        }, "freeze-watch");
        watcher.setDaemon(true);
        watcher.setPriority(Thread.MAX_PRIORITY);   // it must get to run while everything else is busy
        watcher.start();
    }

    private static void look(Consumer<Runnable> ui, Thread uiThread, Consumer<String> report) throws InterruptedException {
        AtomicBoolean answered = new AtomicBoolean();
        ui.accept(() -> answered.set(true));
        long waited = 0, last = System.nanoTime();
        boolean toldShort = false, toldLong = false;
        while (true) {
            Thread.sleep(STEP_MS);
            long now = System.nanoTime();
            // Counted in small steps: a computer that slept, or a debugger's pause, stops this thread as well and isn't a freeze.
            waited += Math.min(2 * STEP_MS, (now - last) / 1_000_000);
            last = now;
            if (answered.get()) break;
            if (!toldShort && waited >= SHORT_MS) {
                toldShort = true;
                report.accept("The window hasn't answered for " + waited + " ms. It is busy with:\n" + stack(framesOf(uiThread)));
            }
            if (!toldLong && waited >= LONG_MS) {
                toldLong = true;
                report.accept("Still no answer after " + waited + " ms. All threads:\n" + allThreads());
            }
        }
        if (toldShort) report.accept("The window answers again, after about " + waited + " ms.");
    }

    /** Java sometimes hands out an empty trace for a thread that is running at full speed. */
    private static StackTraceElement[] framesOf(Thread t) throws InterruptedException {
        StackTraceElement[] frames = t.getStackTrace();
        for (int i = 0; i < 20 && frames.length == 0; i++) {
            Thread.sleep(10);
            frames = t.getStackTrace();
        }
        return frames;
    }

    private static String stack(StackTraceElement[] frames) {
        StringBuilder out = new StringBuilder();
        for (StackTraceElement f : frames) out.append("    at ").append(f).append('\n');
        return out.toString();
    }

    private static String allThreads() {
        var threads = ManagementFactory.getThreadMXBean();
        StringBuilder out = new StringBuilder();
        long[] stuck = threads.findDeadlockedThreads();
        if (stuck != null) out.append("Waiting for each other: ").append(java.util.Arrays.toString(stuck)).append('\n');
        for (ThreadInfo t : threads.dumpAllThreads(true, true)) {
            if (t.getStackTrace().length == 0) continue;
            out.append('"').append(t.getThreadName()).append("\" #").append(t.getThreadId()).append(' ').append(t.getThreadState());
            if (t.getLockName() != null) out.append(" on ").append(t.getLockName());
            if (t.getLockOwnerName() != null) out.append(" held by \"").append(t.getLockOwnerName()).append('"');
            out.append('\n').append(stack(t.getStackTrace()));
        }
        return out.toString();
    }
}
