package com.vanvatcorporation.doubleclips.drive;


import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Client of the text translation service (api.vanvatcorp.com/services/translate): the account's compute quota and the limits
 * ({@link #me()}), the languages, and {@link #translate} for a handful of short texts. Same auth as the other clients:
 * {@code Authorization: Bearer <account jwt>}. Every call blocks: run it off the FX thread.
 */
public final class TranslateClient {
    public static final String DEFAULT_BASE = "https://api.vanvatcorp.com/services/translate";

    private final String base;
    private final Supplier<String> tokenProvider;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(30))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    /** The server sends a fresh JWT (X-Refreshed-Token) when the current one is close to expiring: store it. */
    public volatile Consumer<String> onTokenRefreshed;
    /** Called (blocking) on {@code 403 tos_required}; returns true once the user accepted, then the call is repeated once. */
    public volatile BooleanSupplier onTosRequired;

    public TranslateClient(Supplier<String> tokenProvider) { this(DEFAULT_BASE, tokenProvider); }

    public TranslateClient(String baseUrl, Supplier<String> tokenProvider) {
        this.base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.tokenProvider = tokenProvider;
    }

    public boolean hasSession() {
        String t = tokenProvider.get();
        return t != null && !t.isEmpty();
    }

    /** GET /me: today's compute (credits), whether the engine is up, the limits of one request and the price. */
    public static final class Me {
        public double creditsUsed, creditsLimit;
        /** What usage credits can pay on top of the daily limit. */
        public double creditsExtra;
        public Instant resetsAt;
        public boolean ready;
        public int maxItems = 20, maxCharsPerItem = 500, maxCharsPerRequest = 1500;
        public double creditsPerOutputToken, estimatedTokensPerChar = 0.6;

        public double remaining() { return Math.max(0, creditsLimit - creditsUsed) + creditsExtra; }

        /** The estimate the server reserves for this many characters (it settles with the real size afterwards). */
        public double estimate(long chars) { return chars * estimatedTokensPerChar * creditsPerOutputToken; }
    }

    /** What one request produced: the translations in the order sent, and what they cost. */
    public static final class Result {
        public final List<String> items = new ArrayList<>();
        public double chargedCredits;
    }

    public Me me() throws IOException {
        JsonObject o = parse(send(builder("/me").GET().build()));
        Me m = new Me();
        JsonObject compute = DriveJson.obj(o, "compute");
        if (compute != null) {
            m.creditsUsed = DriveJson.dbl(compute, "used", 0);
            m.creditsLimit = DriveJson.dbl(compute, "limit", 0);
            m.creditsExtra = DriveJson.dbl(compute, "extra", 0);
            m.resetsAt = DriveJson.date(compute, "resetsAt");
        }
        m.ready = DriveJson.bool(o, "ready");
        JsonObject limits = DriveJson.obj(o, "limits");
        if (limits != null) {
            m.maxItems = (int) DriveJson.lng(limits, "maxItems", m.maxItems);
            m.maxCharsPerItem = (int) DriveJson.lng(limits, "maxCharsPerItem", m.maxCharsPerItem);
            m.maxCharsPerRequest = (int) DriveJson.lng(limits, "maxCharsPerRequest", m.maxCharsPerRequest);
        }
        JsonObject pricing = DriveJson.obj(o, "pricing");
        if (pricing != null) {
            m.creditsPerOutputToken = DriveJson.dbl(pricing, "creditsPerOutputToken", 0);
            m.estimatedTokensPerChar = DriveJson.dbl(pricing, "estimatedTokensPerChar", m.estimatedTokensPerChar);
        }
        return m;
    }

    public List<SttClient.Language> languages() throws IOException {
        JsonObject o = parse(send(builder("/languages").GET().build()));
        List<SttClient.Language> list = new ArrayList<>();
        JsonElement arr = o.get("languages");
        if (arr != null && arr.isJsonArray()) {
            for (JsonElement e : arr.getAsJsonArray()) {
                if (!e.isJsonObject()) continue;
                JsonObject l = e.getAsJsonObject();
                String code = DriveJson.str(l, "code");
                String name = DriveJson.str(l, "name");
                if (code != null && !code.isEmpty()) list.add(new SttClient.Language(code, name == null || name.isEmpty() ? code : name));
            }
        }
        return list;
    }

    /**
     * Translates the texts (within the limits of {@link Me}: items, characters per item and per request). {@code source} is required:
     * the model cannot detect it. A refusal for lack of quota is an {@link SttClient.SttError} with {@code quota_exceeded}.
     */
    public Result translate(String source, String target, List<String> texts) throws IOException {
        JsonObject body = new JsonObject();
        body.addProperty("source", source);
        body.addProperty("target", target);
        JsonArray arr = new JsonArray();
        for (String t : texts) arr.add(t == null ? "" : t);
        body.add("texts", arr);
        HttpRequest req = builder("/text").timeout(Duration.ofMinutes(5))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString(), StandardCharsets.UTF_8)).build();
        JsonObject o = parse(send(req));
        Result r = new Result();
        JsonElement items = o.get("items");
        if (items != null && items.isJsonArray()) {
            for (JsonElement e : items.getAsJsonArray()) r.items.add(e.isJsonObject() ? orEmpty(DriveJson.str(e.getAsJsonObject(), "text")) : "");
        }
        JsonObject usage = DriveJson.obj(o, "usage");
        if (usage != null) r.chargedCredits = DriveJson.dbl(usage, "chargedCredits", 0);
        if (r.items.size() != texts.size()) throw new DriveError(200, "bad_answer", I18n.t("The server's answer is not what was expected."));
        return r;
    }

    // ---- plumbing ----------------------------------------------------------------------------------------

    private static String orEmpty(String s) { return s == null ? "" : s; }

    private HttpRequest.Builder builder(String path) throws DriveError {
        String token = tokenProvider.get();
        if (token == null || token.isEmpty()) throw new DriveError(401, "no_session", I18n.t("You are not signed in."));
        return HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(30)).header("Authorization", "Bearer " + token);
    }

    private byte[] send(HttpRequest req) throws IOException {
        HttpResponse<byte[]> res = exchange(req);
        if (res.statusCode() == 403 && "tos_required".equals(codeOf(res.body()))) {
            BooleanSupplier accept = onTosRequired;
            if (accept != null && accept.getAsBoolean()) res = exchange(req);   // refused before it did anything: safe to repeat
        }
        int status = res.statusCode();
        String fresh = res.headers().firstValue("X-Refreshed-Token").orElse("");
        Consumer<String> onFresh = onTokenRefreshed;
        if (!fresh.isEmpty() && onFresh != null) onFresh.accept(fresh);
        if (status >= 200 && status < 300) return res.body();

        String message = status == 401 ? I18n.t("Your session expired. Please sign in again.")
                : status == 429 ? I18n.t("You do not have enough compute quota left for this.")
                : I18n.f("The translation service answered HTTP %s.", status);
        JsonObject o = tryObject(res.body());
        if (o != null) {
            String m = DriveJson.str(o, "message");
            if (m != null && !m.isEmpty()) message = m;
        }
        throw new SttClient.SttError(status, o == null ? null : DriveJson.str(o, "code"), message, o);
    }

    private HttpResponse<byte[]> exchange(HttpRequest req) throws IOException {
        try {
            return http.send(req, HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted");
        }
    }

    private static String codeOf(byte[] body) {
        JsonObject o = tryObject(body);
        return o == null ? null : DriveJson.str(o, "code");
    }

    private static JsonObject tryObject(byte[] body) {
        try {
            JsonElement e = JsonParser.parseString(new String(body, StandardCharsets.UTF_8));
            return e.isJsonObject() ? e.getAsJsonObject() : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private static JsonObject parse(byte[] body) throws IOException {
        JsonObject o = tryObject(body);
        if (o == null) throw new IOException(I18n.t("The translation service sent an answer that is not JSON."));
        return o;
    }
}
