package com.vanvatcorporation.doubleclips;

import com.vanvatcorporation.doubleclips.manager.LoggingManager;

import java.lang.reflect.Field;
import java.util.concurrent.CountDownLatch;

/** What makes the first window come up sooner. Everything here is optional: when a part fails, the start is only slower. */
final class FastStart {
    private FastStart() {}

    /** How long the start waits for macOS to put the app in front a second time. */
    private static final long REACTIVATION_MILLIS = 400;

    /** Right before {@code launch}. */
    static void begin() {
        if (System.getProperty("os.name").toLowerCase(java.util.Locale.ROOT).contains("mac")) daemon("fast-start", FastStart::capReactivationWait);
        // The slow first uses of the start, read from disk while JavaFX comes up.
        daemon("fast-start-classes", () -> {
            Class.forName("com.sun.jna.Native");                    // the system's light / dark setting is asked through it
            Class.forName("com.vanvatcorporation.doubleclips.auth.RetrofitClient", false, FastStart.class.getClassLoader());
            new atlantafx.base.theme.CupertinoLight();
        });
    }

    /**
     * JavaFX leaves the front and comes back once at its start (the menu bar did not answer otherwise) and waits up to 5 seconds
     * for the way back. Recent versions of macOS often don't let an app come back by itself: every start then took those 5 seconds.
     * This ends the wait sooner; JavaFX goes on exactly as after its own timeout.
     */
    private static void capReactivationWait() throws Exception {
        long end = System.currentTimeMillis() + 15_000;
        Object app;
        while ((app = com.sun.glass.ui.Application.GetApplication()) == null) {
            if (System.currentTimeMillis() > end) return;
            Thread.sleep(10);
        }
        Thread.sleep(REACTIVATION_MILLIS);
        Field latch = app.getClass().getDeclaredField("reactivationLatch");
        latch.setAccessible(true);
        ((CountDownLatch) latch.get(app)).countDown();
    }

    private interface Work { void run() throws Exception; }

    private static void daemon(String name, Work work) {
        Thread t = new Thread(() -> {
            try {
                work.run();
            } catch (Exception | LinkageError e) {
                LoggingManager.LogToPersistentDataPath(name + ": " + e);
            }
        }, name);
        t.setDaemon(true);
        t.start();
    }
}
