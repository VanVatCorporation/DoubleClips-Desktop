package com.vanvatcorporation.doubleclips.ui.components;

import com.vanvatcorporation.doubleclips.auth.AuthRepository;
import com.vanvatcorporation.doubleclips.auth.User;
import com.vanvatcorporation.doubleclips.drive.DoubleClipsDrive;
import com.vanvatcorporation.doubleclips.drive.LegalModels;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.application.Platform;

import java.io.IOException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The OpenEditz Terms of Service rule (docs/legal-documents.md, product "doubleclips"): editing on this computer needs no account
 * and no acceptance; everything that uses a Van Vat account does (templates, cloud storage, auto captions, translation). So the
 * rule is kept where the account starts:
 *
 * <ul>
 *   <li><b>after sign-in</b> and when a saved session is restored at start-up: if the account has not accepted the current terms,
 *       the popup shows. Accepting goes on; declining (the button, or closing the window) <b>signs the user out</b>;</li>
 *   <li><b>whenever a service answers {@code 403 tos_required}</b> (new terms were published while the app was open): the same
 *       popup, then the call is repeated.</li>
 * </ul>
 *
 * Signed out = nothing is sent to any server, so there is nothing to accept. If the check itself cannot be made (no network),
 * the app does not block: the server enforces what it must, and the check is repeated at the next sign-in or service call.
 */
public final class OpenEditzTerms {
    private OpenEditzTerms() {}

    private static final ExecutorService IO = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "openeditz-terms");
        t.setDaemon(true);
        return t;
    });
    private static final Object LOCK = new Object();
    private static CompletableFuture<Boolean> inFlight;          // the check that is running: callers join it
    private static volatile String acceptedFor;                  // the account that accepted the current terms in this run
    private static volatile boolean lastCheckAccepted;           // the last check ended with "the server has the acceptance" (not a fail-open)

    /** Once, at start-up: forget the acceptance when the account changes or signs out. */
    public static void install() {
        AuthRepository.getInstance().userProperty().addListener((o, was, now) -> {
            String key = keyOf(now);
            if (key == null || !key.equals(acceptedFor)) acceptedFor = null;
        });
    }

    /** The full page on the web ({@code terms} or {@code privacy}). */
    public static String pageUrl(String slug) {
        return DoubleClipsDrive.legal.legalPageUrl(slug, null);
    }

    /**
     * Any thread. Makes sure the signed-in account accepted the current terms, showing the popup if not. The future completes
     * (never exceptionally) with true = go on (accepted, nothing to accept, signed out, or the check could not be made) and
     * false = the user declined and has been signed out.
     */
    public static CompletableFuture<Boolean> ensureAccepted() {
        if (!DoubleClipsDrive.hasSession()) return CompletableFuture.completedFuture(true);
        final String who = keyOf(AuthRepository.getInstance().getCurrentUser());
        synchronized (LOCK) {
            if (who != null && who.equals(acceptedFor)) return CompletableFuture.completedFuture(true);
            if (inFlight != null) return inFlight;
            CompletableFuture<Boolean> f = new CompletableFuture<>();
            inFlight = f;
            IO.execute(() -> check(f, who));
            return f;
        }
    }

    /**
     * For a worker thread that just got {@code 403 tos_required}: our idea of "accepted" is out of date, so ask the server again,
     * show the popup if needed and wait for the answer. True = accepted, repeat the call. Never call it on the FX thread.
     */
    public static boolean acceptNowBlocking() {
        if (Platform.isFxApplicationThread()) return false;      // would wait for a popup that this very thread has to draw
        acceptedFor = null;
        try {
            return ensureAccepted().get() && DoubleClipsDrive.hasSession() && lastCheckAccepted;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        } catch (ExecutionException e) {
            return false;
        }
    }

    // ---- the check ------------------------------------------------------------------------------------------

    private static void check(CompletableFuture<Boolean> f, String who) {
        lastCheckAccepted = false;
        final LegalModels.Status status;
        try {
            status = DoubleClipsDrive.legal.status(I18n.currentCode());
        } catch (IOException e) {
            finish(f, true);                                     // no network or a server problem: do not lock the user out of the app
            return;
        }
        if (status == null) {                                    // 401: the session is gone, nothing to ask
            finish(f, true);
            return;
        }
        if (!status.required) {
            lastCheckAccepted = true;
            accepted(who);
            finish(f, true);
            return;
        }
        Platform.runLater(() -> TermsGate.showForSignIn(null, DoubleClipsDrive.legal,
                () -> DoubleClipsDrive.legal.status(I18n.currentCode()), status, ok -> {
                    if (ok) {
                        lastCheckAccepted = true;
                        accepted(who);
                        finish(f, true);
                    } else {
                        signOut();
                        finish(f, false);
                    }
                }));
    }

    private static void accepted(String who) {
        if (who != null) acceptedFor = who;
    }

    private static void finish(CompletableFuture<Boolean> f, boolean value) {
        synchronized (LOCK) {
            if (inFlight == f) inFlight = null;
        }
        f.complete(value);
    }

    /** Declined: the account is signed out, exactly like "Log Out" (the UI follows the user property). */
    private static void signOut() {
        AuthRepository.getInstance().logout(new AuthRepository.AuthCallback<Void>() {
            @Override public void onSuccess(Void data) {}
            @Override public void onError(String message) {}
        });
    }

    private static String keyOf(User u) {
        if (u == null) return null;
        if (u.getId() != null && !u.getId().isEmpty()) return u.getId();
        return u.getUsername();
    }
}
