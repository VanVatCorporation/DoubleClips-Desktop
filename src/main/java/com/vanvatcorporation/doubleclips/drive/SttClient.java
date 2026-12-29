package com.vanvatcorporation.doubleclips.drive;


import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.SequenceInputStream;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Client of the speech-to-text service (api.vanvatcorp.com/services/speech-to-text): the account's compute quota and prices
 * ({@link #me()}), the languages, and the audio jobs (send audio, poll the segments, cancel). Same auth as the Drive client:
 * {@code Authorization: Bearer <account jwt>}. Every call blocks: run it off the FX thread.
 */
public final class SttClient {
    public static final String DEFAULT_BASE = "https://api.vanvatcorp.com/services/speech-to-text";

    private final String base;
    private final Supplier<String> tokenProvider;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(30))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    /** The server sends a fresh JWT (X-Refreshed-Token) when the current one is close to expiring: store it. */
    public volatile Consumer<String> onTokenRefreshed;
    /** Called on any 401, so the app can treat the session as gone. */
    public volatile Runnable onUnauthorized;
    /**
     * Called (on the calling thread, which blocks) when the service answers {@code 403 tos_required}: the account has not accepted
     * the current Terms of Service. It returns true once the user accepted; the call is then repeated once. Null = no handling.
     */
    public volatile BooleanSupplier onTosRequired;

    public SttClient(Supplier<String> tokenProvider) { this(DEFAULT_BASE, tokenProvider); }

    public SttClient(String baseUrl, Supplier<String> tokenProvider) {
        this.base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.tokenProvider = tokenProvider;
    }

    public boolean hasSession() {
        String t = tokenProvider.get();
        return t != null && !t.isEmpty();
    }

    // ---- models ------------------------------------------------------------------------------------------

    /** GET /me: the account's compute quota (in credits), the engine state, the limits and the prices. */
    public static final class Me {
        public String planName = "";
        public double creditsUsed, creditsLimit;
        /** What usage credits can pay on top of the daily limit. */
        public double creditsExtra;
        public Instant resetsAt;
        public boolean ready, translateReady;
        public long maxUploadBytes;
        public int maxAudioSeconds;
        public double creditsPerAudioMinute, minBilledSeconds, autoDetectSurchargeCredits, wordTimestampsMultiplier = 1;
        public double translateCreditsPerAudioMinute;

        public double remaining() { return Math.max(0, creditsLimit - creditsUsed) + creditsExtra; }
    }

    public static final class Language {
        public final String code, name;
        public Language(String code, String name) { this.code = code; this.name = name; }
        @Override public String toString() { return name; }
    }

    public static final class Word {
        public final double start, end;
        public final String text;
        Word(double start, double end, String text) { this.start = start; this.end = end; this.text = text; }
    }

    public static final class Segment {
        public final int id;
        public final double start, end;
        public final String text;
        /** Null unless the job asked for word timestamps. */
        public final List<Word> words;
        Segment(int id, double start, double end, String text, List<Word> words) {
            this.id = id; this.start = start; this.end = end; this.text = text; this.words = words;
        }
    }

    /** One translated segment: {@code id} is the id of the {@link Segment} it translates. */
    public static final class TranslatedItem {
        public final int id;
        public final String text;
        TranslatedItem(int id, String text) { this.id = id; this.text = text; }
    }

    /**
     * The translation part of a job that asked for {@code translateTo}. {@code state}: pending | running | done | skipped | failed |
     * canceled. {@code skipReason} (when skipped): same_language | unknown_source | no_speech. A failed translation never fails
     * the job: the transcript stays. {@code items} holds only the NEW ones since the {@code translationSince} that was asked.
     */
    public static final class Translation {
        public String target = "", state = "", skipReason, errorCode, errorMessage;
        public int done, total, count;
        public final List<TranslatedItem> items = new ArrayList<>();

        public boolean isDone() { return "done".equals(state); }
        public boolean isSkipped() { return "skipped".equals(state); }
        public boolean isFailed() { return "failed".equals(state); }
    }

    /** One job as the server shows it. {@code segments} holds only the NEW ones since the {@code since} that was asked. */
    public static final class Job {
        public String id = "", status = "", phase = "";
        public int position;
        public double progress, audioSeconds, costCredits, chargedCredits;
        public boolean autoDetect, wordTimestamps;
        public String errorCode, errorMessage;
        public String language;
        public double languageProbability;
        public boolean partial;
        public int segmentCount;
        public final List<Segment> segments = new ArrayList<>();
        /** Null unless the job was sent with a translateTo. */
        public Translation translation;

        public boolean isDone() { return "done".equals(status); }
        public boolean isOver() { return "done".equals(status) || "failed".equals(status) || "canceled".equals(status); }
        public boolean isFailed() { return "failed".equals(status); }
        public boolean isCanceled() { return "canceled".equals(status); }
    }

    /** A refusal of the service; for a quota refusal ({@code quota_exceeded}, HTTP 429) it carries the numbers. */
    public static final class SttError extends DriveError {
        public final double neededCredits, remainingCredits, dailyLimitCredits;
        public final boolean fitsOnAnotherDay;
        public final Instant resetsAt;

        SttError(int status, String code, String message, JsonObject body) {
            super(status, code, message);
            this.neededCredits = DriveJson.dbl(body, "neededCredits", 0);
            this.remainingCredits = DriveJson.dbl(body, "remainingCredits", 0);
            this.dailyLimitCredits = DriveJson.dbl(body, "dailyLimitCredits", 0);
            this.fitsOnAnotherDay = body != null && body.has("fitsOnAnotherDay") && DriveJson.bool(body, "fitsOnAnotherDay");
            this.resetsAt = DriveJson.date(body, "resetsAt");
        }
    }

    // ---- calls -------------------------------------------------------------------------------------------

    public Me me() throws IOException {
        JsonObject o = get("/me", null, Duration.ofSeconds(20));
        Me m = new Me();
        JsonObject plan = DriveJson.obj(o, "plan");
        m.planName = plan == null ? "" : orEmpty(DriveJson.str(plan, "name"));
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
            m.maxUploadBytes = DriveJson.lng(limits, "maxUploadBytes", 0);
            m.maxAudioSeconds = (int) DriveJson.lng(limits, "maxAudioSeconds", 0);
        }
        JsonObject pricing = DriveJson.obj(o, "pricing");
        if (pricing != null) {
            m.creditsPerAudioMinute = DriveJson.dbl(pricing, "creditsPerAudioMinute", 0);
            m.minBilledSeconds = DriveJson.dbl(pricing, "minBilledSeconds", 0);
            m.autoDetectSurchargeCredits = DriveJson.dbl(pricing, "autoDetectSurchargeCredits", 0);
            m.wordTimestampsMultiplier = DriveJson.dbl(pricing, "wordTimestampsMultiplier", 1);
        }
        JsonObject translate = DriveJson.obj(o, "translate");
        if (translate != null) {
            m.translateReady = DriveJson.bool(translate, "ready");
            m.translateCreditsPerAudioMinute = DriveJson.dbl(translate, "estimatedCreditsPerAudioMinute", 0);
        }
        return m;
    }

    public List<Language> languages() throws IOException {
        JsonObject o = get("/languages", null, Duration.ofSeconds(20));
        List<Language> list = new ArrayList<>();
        JsonElement arr = o.get("languages");
        if (arr != null && arr.isJsonArray()) {
            for (JsonElement e : arr.getAsJsonArray()) {
                if (!e.isJsonObject()) continue;
                JsonObject l = e.getAsJsonObject();
                String code = DriveJson.str(l, "code");
                if (code != null && !code.isEmpty()) list.add(new Language(code, orEmpty(DriveJson.str(l, "name")).isEmpty() ? code : DriveJson.str(l, "name")));
            }
        }
        return list;
    }

    /**
     * Sends the audio and starts a job. The price is the server's own measurement of the audio; a refusal for lack of quota is
     * an {@link SttError} with {@code quota_exceeded}.
     *
     * @param language    an ISO code, or null for auto-detect
     * @param translateTo an ISO code, or null for no translation
     */
    public Job submit(File audio, String language, boolean wordTimestamps, String translateTo) throws IOException {
        String boundary = "----vanvat" + UUID.randomUUID().toString().replace("-", "");
        StringBuilder fields = new StringBuilder();
        addField(fields, boundary, "language", language == null || language.isEmpty() ? "auto" : language);
        addField(fields, boundary, "wordTimestamps", wordTimestamps ? "true" : "false");
        if (translateTo != null && !translateTo.isEmpty()) addField(fields, boundary, "translateTo", translateTo);
        fields.append("--").append(boundary).append("\r\n")
                .append("Content-Disposition: form-data; name=\"file\"; filename=\"audio.m4a\"\r\n")
                .append("Content-Type: audio/mp4\r\n\r\n");
        byte[] head = fields.toString().getBytes(StandardCharsets.UTF_8);
        byte[] tail = ("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8);
        long total = head.length + audio.length() + tail.length;

        HttpRequest.BodyPublisher body = HttpRequest.BodyPublishers.fromPublisher(HttpRequest.BodyPublishers.ofInputStream(() -> {
            try {
                InputStream file = new FileInputStream(audio);
                return new SequenceInputStream(Collections.enumeration(List.of(
                        new ByteArrayInputStream(head), file, new ByteArrayInputStream(tail))));
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }), total);

        HttpRequest req = builder("/jobs", null, Duration.ofMinutes(10))
                .header("Content-Type", "multipart/form-data; boundary=" + boundary)
                .POST(body).build();
        try {
            return job(parse(send(req)));
        } catch (UncheckedIOException e) {
            throw e.getCause();
        }
    }

    /**
     * The job now. {@code since} = how many segments the caller already has: only the newer ones come back in
     * {@link Job#segments}. A 404 ({@code not_found}) means the job expired or the server restarted.
     */
    public Job job(String id, int since) throws IOException {
        return job(id, since, 0);
    }

    /** Same, and {@code translationSince} = how many translated segments the caller already has: only the newer ones come back in {@link Translation#items}. */
    public Job job(String id, int since, int translationSince) throws IOException {
        java.util.Map<String, String> q = new java.util.LinkedHashMap<>();
        q.put("since", String.valueOf(Math.max(0, since)));
        q.put("translationSince", String.valueOf(Math.max(0, translationSince)));
        return job(get("/jobs/" + enc(id), q, Duration.ofSeconds(30)));
    }

    /** Cancel a running job (the unprocessed part is refunded), or forget a finished one. */
    public Job cancel(String id) throws IOException {
        HttpRequest req = builder("/jobs/" + enc(id), null, Duration.ofSeconds(30)).DELETE().build();
        JsonObject o = parse(send(req));
        return o.has("job") ? job(o) : new Job();
    }

    // ---- plumbing ----------------------------------------------------------------------------------------

    private static void addField(StringBuilder b, String boundary, String name, String value) {
        b.append("--").append(boundary).append("\r\n")
                .append("Content-Disposition: form-data; name=\"").append(name).append("\"\r\n\r\n")
                .append(value).append("\r\n");
    }

    private static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }

    private static String orEmpty(String s) { return s == null ? "" : s; }

    private HttpRequest.Builder builder(String path, java.util.Map<String, String> query, Duration timeout) throws DriveError {
        String token = tokenProvider.get();
        if (token == null || token.isEmpty()) throw new DriveError(401, "no_session", I18n.t("You are not signed in."));
        StringBuilder url = new StringBuilder(base).append(path);
        char sep = '?';
        if (query != null) {
            for (java.util.Map.Entry<String, String> e : query.entrySet()) {
                if (e.getValue() == null) continue;
                url.append(sep).append(enc(e.getKey())).append('=').append(enc(e.getValue()));
                sep = '&';
            }
        }
        return HttpRequest.newBuilder(URI.create(url.toString())).timeout(timeout).header("Authorization", "Bearer " + token);
    }

    private JsonObject get(String path, java.util.Map<String, String> query, Duration timeout) throws IOException {
        return parse(send(builder(path, query, timeout).GET().build()));
    }

    private byte[] send(HttpRequest req) throws IOException {
        HttpResponse<byte[]> res = exchange(req);
        if (res.statusCode() == 403 && isTosRequired(res.body())) {
            BooleanSupplier accept = onTosRequired;
            // The user accepts in a popup (or declines and is signed out); a request that was refused before it did anything is safe to repeat.
            if (accept != null && accept.getAsBoolean()) res = exchange(req);
        }
        check(res.statusCode(), res.headers(), res.body());
        return res.body();
    }

    private HttpResponse<byte[]> exchange(HttpRequest req) throws IOException {
        try {
            return http.send(req, HttpResponse.BodyHandlers.ofByteArray());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted");
        }
    }

    private static boolean isTosRequired(byte[] body) {
        JsonObject o = tryObject(body);
        return o != null && "tos_required".equals(DriveJson.str(o, "code"));
    }

    private void check(int status, HttpHeaders headers, byte[] body) throws DriveError {
        String fresh = headers.firstValue("X-Refreshed-Token").orElse("");
        Consumer<String> onFresh = onTokenRefreshed;
        if (!fresh.isEmpty() && onFresh != null) onFresh.accept(fresh);
        if (status >= 200 && status < 300) return;

        String message = status == 401 ? I18n.t("Your session expired. Please sign in again.")
                : status == 429 ? I18n.t("You do not have enough compute quota left for this.")
                : I18n.f("The speech-to-text service answered HTTP %s.", status);
        String code = null;
        JsonObject o = tryObject(body);
        if (o != null) {
            String m = DriveJson.str(o, "message");
            if (m != null && !m.isEmpty()) message = m;
            code = DriveJson.str(o, "code");
        }
        if (status == 401) {
            Runnable r = onUnauthorized;
            if (r != null) r.run();
        }
        throw new SttError(status, code, message, o);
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
        if (o == null) throw new IOException(I18n.t("The speech-to-text service sent an answer that is not JSON."));
        return o;
    }

    private static Job job(JsonObject envelope) {
        JsonObject j = DriveJson.obj(envelope, "job");
        Job job = new Job();
        if (j == null) return job;
        job.id = orEmpty(DriveJson.str(j, "id"));
        job.status = orEmpty(DriveJson.str(j, "status"));
        job.phase = orEmpty(DriveJson.str(j, "phase"));
        job.position = (int) DriveJson.lng(j, "position", 0);
        job.progress = DriveJson.dbl(j, "progress", 0);
        job.audioSeconds = DriveJson.dbl(j, "audioSeconds", 0);
        job.autoDetect = DriveJson.bool(j, "autoDetect");
        job.wordTimestamps = DriveJson.bool(j, "wordTimestamps");
        job.costCredits = DriveJson.dbl(j, "costCredits", 0);
        job.chargedCredits = DriveJson.dbl(j, "chargedCredits", 0);
        JsonObject err = DriveJson.obj(j, "error");
        if (err != null) {
            job.errorCode = DriveJson.str(err, "code");
            job.errorMessage = DriveJson.str(err, "message");
        }
        JsonObject tr = DriveJson.obj(j, "translation");
        if (tr != null) {
            Translation t = new Translation();
            t.target = orEmpty(DriveJson.str(tr, "target"));
            t.state = orEmpty(DriveJson.str(tr, "state"));
            t.skipReason = DriveJson.str(tr, "skipReason");
            t.done = (int) DriveJson.lng(tr, "done", 0);
            t.total = (int) DriveJson.lng(tr, "total", 0);
            t.count = (int) DriveJson.lng(tr, "count", 0);
            JsonObject te = DriveJson.obj(tr, "error");
            if (te != null) {
                t.errorCode = DriveJson.str(te, "code");
                t.errorMessage = DriveJson.str(te, "message");
            }
            JsonElement items = tr.get("items");
            if (items != null && items.isJsonArray()) {
                for (JsonElement e : items.getAsJsonArray()) {
                    if (!e.isJsonObject()) continue;
                    JsonObject it = e.getAsJsonObject();
                    t.items.add(new TranslatedItem((int) DriveJson.lng(it, "id", -1), orEmpty(DriveJson.str(it, "text"))));
                }
            }
            job.translation = t;
        }
        JsonObject result = DriveJson.obj(j, "result");
        if (result != null) {
            job.language = DriveJson.str(result, "language");
            job.languageProbability = DriveJson.dbl(result, "languageProbability", 0);
            job.partial = DriveJson.bool(result, "partial");
            job.segmentCount = (int) DriveJson.lng(result, "segmentCount", 0);
            JsonElement segs = result.get("segments");
            if (segs != null && segs.isJsonArray()) {
                for (JsonElement e : segs.getAsJsonArray()) {
                    if (!e.isJsonObject()) continue;
                    JsonObject s = e.getAsJsonObject();
                    List<Word> words = null;
                    JsonElement w = s.get("words");
                    if (w != null && w.isJsonArray()) {
                        words = new ArrayList<>();
                        JsonArray arr = w.getAsJsonArray();
                        for (JsonElement we : arr) {
                            if (!we.isJsonObject()) continue;
                            JsonObject wo = we.getAsJsonObject();
                            words.add(new Word(DriveJson.dbl(wo, "start", 0), DriveJson.dbl(wo, "end", 0), orEmpty(DriveJson.str(wo, "text"))));
                        }
                    }
                    job.segments.add(new Segment((int) DriveJson.lng(s, "id", job.segments.size()),
                            DriveJson.dbl(s, "start", 0), DriveJson.dbl(s, "end", 0), orEmpty(DriveJson.str(s, "text")), words));
                }
            }
        }
        return job;
    }
}
