package com.vanvatcorporation.doubleclips.drive;

import com.vanvatcorporation.doubleclips.auth.RetrofitClient;

/**
 * Van Vat Drive access for DoubleClips (iOS: DoubleClipsDrive). There is no second sign-in: the account login the app
 * already has keeps the JWT in the cookie "authToken" (auth/RetrofitClient's cookie jar), and the Drive API takes that
 * same token as {@code Authorization: Bearer}.
 */
public final class DoubleClipsDrive {
    private DoubleClipsDrive() {}

    public static final DriveClient client = new DriveClient(DoubleClipsDrive::sessionToken);

    /** The OpenEditz client: the part of the Drive API the editor needs, locked to the protected OpenEditz folder. */
    public static final OpenEditzClient openEditz = new OpenEditzClient(client);

    /** The community Assets API (the Assets tab and the editor's Assets window). Browsing needs no sign-in. */
    public static final AssetsClient assets = new AssetsClient(client);

    /** Speech-to-text (auto captions): api.vanvatcorp.com/services/speech-to-text, same account session as Drive. */
    public static final SttClient stt = new SttClient(DoubleClipsDrive::sessionToken);

    /**
     * The OpenEditz Terms of Service / Privacy Policy (app.vanvatcorp.com, product "doubleclips"): what the account still has to
     * accept, the documents and the acceptance. The Drive terms are a separate product (see {@link #client}).
     */
    /** Text translation: api.vanvatcorp.com/services/translate (captions, titles... any text clip), same account session. */
    public static final TranslateClient translate = new TranslateClient(DoubleClipsDrive::sessionToken);

    public static final LegalClient legal = new LegalClient(DoubleClipsDrive::sessionToken);

    static {
        legal.onTokenRefreshed = token -> RetrofitClient.getInstance().replaceAuthToken(token);
        // The services answer 403 tos_required until the account accepted the OpenEditz terms: show the popup, then retry once.
        stt.onTosRequired = com.vanvatcorporation.doubleclips.ui.components.OpenEditzTerms::acceptNowBlocking;
        translate.onTosRequired = com.vanvatcorporation.doubleclips.ui.components.OpenEditzTerms::acceptNowBlocking;
        translate.onTokenRefreshed = token -> RetrofitClient.getInstance().replaceAuthToken(token);
        stt.onTokenRefreshed = token -> RetrofitClient.getInstance().replaceAuthToken(token);
        // The server hands out a fresh token when the current one is close to expiring: keep it, or the session would
        // end on a date the server already moved.
        client.onTokenRefreshed = token -> RetrofitClient.getInstance().replaceAuthToken(token);
        // New terms were published while the app was open: any Drive call answers tos_required, so ask /me and show the popup.
        client.onTosRequired = com.vanvatcorporation.doubleclips.ui.components.TermsGate::checkAndShow;
    }

    public static String sessionToken() {
        return RetrofitClient.getInstance().getAuthToken();
    }

    public static boolean hasSession() {
        String t = sessionToken();
        return t != null && !t.isEmpty();
    }
}
