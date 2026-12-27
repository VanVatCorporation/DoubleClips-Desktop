package com.vanvatcorporation.doubleclips.drive;


import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * The Terms of Service / Privacy Policy API of the OpenEditz product ("doubleclips") on app.vanvatcorp.com
 * (docs/legal-documents.md): what the signed-in account still has to accept, the documents as blocks, and the acceptance.
 * Auth is {@code Authorization: Bearer <account jwt>} like the Drive and speech-to-text clients; the documents are public.
 * Every call blocks: run it off the FX thread.
 */
public final class LegalClient implements LegalSource {
    public static final String DEFAULT_ROOT = "https://app.vanvatcorp.com";
    /** The OpenEditz pages on the website (they follow the visitor's language themselves). */
    public static final String PAGE_BASE = "/double-clips/";

    private final String root;
    private final Supplier<String> tokenProvider;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(20))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    /** The server sends a fresh JWT (X-Refreshed-Token) when the current one is close to expiring: store it. */
    public volatile Consumer<String> onTokenRefreshed;

    public LegalClient(Supplier<String> tokenProvider) { this(DEFAULT_ROOT, tokenProvider); }

    public LegalClient(String rootUrl, Supplier<String> tokenProvider) {
        this.root = rootUrl.endsWith("/") ? rootUrl.substring(0, rootUrl.length() - 1) : rootUrl;
        this.tokenProvider = tokenProvider;
    }

    /**
     * What the signed-in user still has to accept. {@code null} when the server says the user is not signed in (401): there is
     * nothing to ask. Any other failure (no network, a 5xx) is an exception: the caller decides whether to go on.
     */
    public LegalModels.Status status(String lang) throws IOException {
        Map<String, String> q = new LinkedHashMap<>();
        if (lang != null && !lang.isEmpty()) q.put("lang", lang);
        HttpRequest.Builder b = request("/status", q, true);
        Reply r = exec(b.GET().build());
        if (r.status == 401) return null;
        r.throwIfError();
        JsonObject o = r.object();
        if (o == null || !o.has("status") || !o.get("status").isJsonObject())
            throw new DriveError(r.status, "bad_answer", I18n.t("The server's answer is not what was expected."));
        return new Gson().fromJson(o.get("status"), LegalModels.Status.class);
    }

    @Override
    public LegalModels.Document legalDocument(String key, String lang) throws IOException {
        Map<String, String> q = new LinkedHashMap<>();
        if (lang != null && !lang.isEmpty()) q.put("lang", lang);
        Reply r = exec(request("/documents/" + enc(key), q, false).GET().build());
        r.throwIfError();
        JsonObject o = r.object();
        if (o == null || !o.has("document")) throw new DriveError(r.status, "bad_answer", I18n.t("The document could not be read."));
        return new Gson().fromJson(o.get("document"), LegalModels.Document.class);
    }

    @Override
    public void acceptLegal(Map<String, String> versions, String lang) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("versions", versions);
        body.put("lang", lang);
        HttpRequest.Builder b = request("/accept", null, true)
                .header("Content-Type", "application/json")
                .header("X-Client", "desktop")
                .POST(HttpRequest.BodyPublishers.ofString(new Gson().toJson(body), StandardCharsets.UTF_8));
        exec(b.build()).throwIfError();
    }

    @Override
    public String legalPageUrl(String slug, String lang) {
        return root + PAGE_BASE + slug.replaceAll("[^A-Za-z-]", "");
    }

    // ---- plumbing ----------------------------------------------------------------------------------------

    private static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }

    private HttpRequest.Builder request(String path, Map<String, String> query, boolean authed) throws DriveError {
        String token = tokenProvider.get();
        if (authed && (token == null || token.isEmpty())) throw new DriveError(401, "no_session", I18n.t("You are not signed in."));
        StringBuilder url = new StringBuilder(root).append("/api/v2/legal").append(path);
        char sep = '?';
        if (query != null) {
            for (Map.Entry<String, String> e : query.entrySet()) {
                if (e.getValue() == null) continue;
                url.append(sep).append(enc(e.getKey())).append('=').append(enc(e.getValue()));
                sep = '&';
            }
        }
        HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(url.toString())).timeout(Duration.ofSeconds(30));
        if (authed) rb.header("Authorization", "Bearer " + token);
        return rb;
    }

    private Reply exec(HttpRequest req) throws IOException {
        HttpResponse<byte[]> res;
        try {
            res = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted");
        }
        String fresh = res.headers().firstValue("X-Refreshed-Token").orElse("");
        Consumer<String> onFresh = onTokenRefreshed;
        if (!fresh.isEmpty() && onFresh != null) onFresh.accept(fresh);
        return new Reply(res.statusCode(), res.body());
    }

    /** One answer: its HTTP status and body, with the server's {success:false, message, code} turned into a {@link DriveError}. */
    private static final class Reply {
        final int status;
        final byte[] body;

        Reply(int status, byte[] body) { this.status = status; this.body = body; }

        JsonObject object() {
            if (body == null || body.length == 0) return null;
            try {
                JsonElement e = JsonParser.parseString(new String(body, StandardCharsets.UTF_8));
                return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
            } catch (RuntimeException ex) {
                return null;
            }
        }

        void throwIfError() throws DriveError {
            if (status >= 200 && status < 300) return;
            String message = status == 401 ? I18n.t("Your session expired. Please sign in again.")
                    : status == 409 ? I18n.t("New terms were published. Please read them again.")
                    : I18n.f("The terms service answered HTTP %s.", status);
            String code = null;
            JsonObject o = object();
            if (o != null) {
                String m = DriveJson.str(o, "message");
                if (m != null && !m.isEmpty()) message = m;
                code = DriveJson.str(o, "code");
            }
            throw new DriveError(status, code, message);
        }
    }
}
