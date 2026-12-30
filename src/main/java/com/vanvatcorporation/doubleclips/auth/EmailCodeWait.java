package com.vanvatcorporation.doubleclips.auth;

/**
 * How long until another sign-in code may be emailed. The app waits a minute after each mail, or as
 * long as the server asks for (429 with Retry-After). Kept for the whole app, so leaving the sign-in screen and coming back doesn't forget it.
 */
public final class EmailCodeWait {
    public static final int AFTER_MAIL = 60;
    private static final int LONGEST = 3600;

    private static String account = "";
    private static long startedAt;
    private static int seconds;
    private static boolean mailed;

    private EmailCodeWait() {}

    /** The account signing in now: the wait of another one doesn't count for it. */
    public static synchronized void account(String who) {
        String name = who == null ? "" : who.trim().toLowerCase(java.util.Locale.ROOT);
        if (name.equals(account)) return;
        account = name;
        seconds = 0;
        mailed = false;
    }

    /** A mail is on its way. */
    public static void sent() { start(AFTER_MAIL, true, System.currentTimeMillis()); }

    /** The server refused (429). Retry-After is in seconds; without a usable one a minute is right. */
    public static void refused(String retryAfter) {
        int wait = AFTER_MAIL;
        try { wait = Integer.parseInt(retryAfter.trim()); } catch (RuntimeException ignored) { }
        start(Math.max(1, Math.min(LONGEST, wait)), mailed, System.currentTimeMillis());
    }

    static synchronized void start(int wait, boolean mail, long now) {
        startedAt = now;
        seconds = wait;
        mailed = mail;
    }

    /** Seconds left, 0 = a code can be asked for. */
    public static int left() { return left(System.currentTimeMillis()); }

    static synchronized int left(long now) {
        long passed = now - startedAt;
        if (passed < 0) return 0;      // the clock was set back: let the server decide
        return (int) Math.max(0, (seconds * 1000L - passed + 999) / 1000);
    }

    /** True while the wait comes from a mail that was really sent. */
    public static synchronized boolean justMailed() { return mailed && left() > 0; }

    /** 0:45 */
    public static String text(int left) { return left / 60 + ":" + (left % 60 < 10 ? "0" : "") + left % 60; }
}
