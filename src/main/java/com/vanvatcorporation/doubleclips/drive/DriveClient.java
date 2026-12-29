package com.vanvatcorporation.doubleclips.drive;


import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpHeaders;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.LongConsumer;
import java.util.function.Supplier;

/**
 * Typed client for the Van Vat Drive API v2 (docs/vanvat-drive-internal-api.md), the part the editor needs. Same
 * contract as iOS's DriveClient: auth is {@code Authorization: Bearer <jwt>} (the account JWT the app already has),
 * cookies are never sent. Every call blocks: run it off the FX thread.
 */
public final class DriveClient implements LegalSource {
    public static final String DEFAULT_DRIVE = "https://drive.vanvatcorp.com";
    public static final String DEFAULT_ACCOUNT = "https://account.vanvatcorp.com";

    private final String base;
    /** The site root (no path), for the legal API which lives next to /api/v2/drive. */
    private final String root;
    private final String account;
    private final Supplier<String> tokenProvider;
    private final HttpClient http = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(30))
            .followRedirects(HttpClient.Redirect.NORMAL)
            .build();

    /** The server sends a fresh JWT (X-Refreshed-Token) when the current one is close to expiring: store it. */
    public volatile Consumer<String> onTokenRefreshed;
    /** Called on any 401, so the app can treat the session as gone. */
    public volatile Runnable onUnauthorized;
    /** Called on 403 tos_required: new terms were published; the app should re-read /me (its `legal` then shows the popup). */
    public volatile Runnable onTosRequired;

    public DriveClient(Supplier<String> tokenProvider) { this(DEFAULT_DRIVE, tokenProvider); }

    public DriveClient(String driveBaseUrl, Supplier<String> tokenProvider) { this(driveBaseUrl, DEFAULT_ACCOUNT, tokenProvider); }

    public DriveClient(String driveBaseUrl, String accountBaseUrl, Supplier<String> tokenProvider) {
        this.account = accountBaseUrl;
        String b = driveBaseUrl.endsWith("/") ? driveBaseUrl.substring(0, driveBaseUrl.length() - 1) : driveBaseUrl;
        this.root = b;
        this.base = b + "/api/v2/drive";
        this.tokenProvider = tokenProvider;
    }

    public boolean hasSession() {
        String t = tokenProvider.get();
        return t != null && !t.isEmpty();
    }

    // ---- plumbing ----------------------------------------------------------------------------------------

    private static String enc(String s) { return URLEncoder.encode(s, StandardCharsets.UTF_8); }

    private HttpRequest.Builder builder(String path, Map<String, String> query, Duration timeout) throws DriveError {
        return builderAt(base, path, query, timeout, true);
    }

    private HttpRequest.Builder builderAt(String prefix, String path, Map<String, String> query, Duration timeout, boolean authed) throws DriveError {
        String token = tokenProvider.get();
        if (authed && (token == null || token.isEmpty())) throw new DriveError(401, "no_session", I18n.t("You are not signed in."));
        StringBuilder url = new StringBuilder(prefix).append(path);
        char sep = '?';
        if (query != null) {
            for (Map.Entry<String, String> e : query.entrySet()) {
                if (e.getValue() == null) continue;
                url.append(sep).append(enc(e.getKey())).append('=').append(enc(e.getValue()));
                sep = '&';
            }
        }
        HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(url.toString())).timeout(timeout);
        if (authed) rb.header("Authorization", "Bearer " + token);
        return rb;
    }

    private <T> HttpResponse<T> exec(HttpRequest req, HttpResponse.BodyHandler<T> handler) throws IOException {
        try {
            return http.send(req, handler);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new InterruptedIOException("Interrupted");
        }
    }

    private static String defaultMessage(int code) {
        switch (code) {
            case 401: return I18n.t("Your session expired. Please sign in again.");
            case 403: return I18n.t("You are not allowed to do that.");
            case 404: return I18n.t("Not found.");
            case 409: return I18n.t("That name is already taken.");
            case 413: return I18n.t("Not enough storage space left.");
            case 429: return I18n.t("The daily transfer limit is reached. Try again later.");
            default: return I18n.f("Van Vat Drive answered HTTP %s.", code);
        }
    }

    /** Stores a refreshed token, and turns a non-2xx answer into a {@link DriveError}. */
    private void check(int status, HttpHeaders headers, byte[] body) throws DriveError {
        String fresh = headers.firstValue("X-Refreshed-Token").orElse("");
        Consumer<String> onFresh = onTokenRefreshed;
        if (!fresh.isEmpty() && onFresh != null) onFresh.accept(fresh);
        if (status >= 200 && status < 300) return;

        String message = defaultMessage(status);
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
        if (status == 403 && "tos_required".equals(code)) {
            Runnable r = onTosRequired;
            if (r != null) r.run();
        }
        throw new DriveError(status, code, message);
    }

    private static JsonObject tryObject(byte[] body) {
        if (body == null || body.length == 0) return null;
        try {
            JsonElement e = JsonParser.parseString(new String(body, StandardCharsets.UTF_8));
            return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /** One JSON call. Returns the answer's object, or an empty object when the answer has no body (204). */
    private JsonObject call(String method, String path, Map<String, String> query, String jsonBody) throws IOException {
        HttpRequest.Builder b = builder(path, query, Duration.ofSeconds(60));
        if (jsonBody != null) {
            b.header("Content-Type", "application/json");
            b.method(method, HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
        } else {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        }
        HttpResponse<byte[]> r = exec(b.build(), HttpResponse.BodyHandlers.ofByteArray());
        check(r.statusCode(), r.headers(), r.body());
        JsonObject o = tryObject(r.body());
        return o != null ? o : new JsonObject();
    }

    /**
     * One JSON call to any route under /api/v2/drive (the Assets API uses it). {@code authed} = false is for the anonymous
     * /public/... routes: no token is needed (or sent), so browsing works signed out.
     */
    JsonObject json(String method, String path, Map<String, String> query, String jsonBody, boolean authed) throws IOException {
        return json(builderAt(base, path, query, Duration.ofSeconds(60), authed), method, jsonBody);
    }

    private JsonObject json(HttpRequest.Builder b, String method, String jsonBody) throws IOException {
        if (jsonBody != null) {
            b.header("Content-Type", "application/json");
            b.method(method, HttpRequest.BodyPublishers.ofString(jsonBody, StandardCharsets.UTF_8));
        } else {
            b.method(method, HttpRequest.BodyPublishers.noBody());
        }
        HttpResponse<byte[]> r = exec(b.build(), HttpResponse.BodyHandlers.ofByteArray());
        check(r.statusCode(), r.headers(), r.body());
        JsonObject o = tryObject(r.body());
        return o != null ? o : new JsonObject();
    }

    /** Sends raw bytes with a PUT (an asset's preview JPEG). */
    void putBinary(String path, byte[] body, String contentType) throws IOException {
        HttpRequest req = builderAt(base, path, null, Duration.ofSeconds(60), true)
                .header("Content-Type", contentType)
                .PUT(HttpRequest.BodyPublishers.ofByteArray(body))
                .build();
        HttpResponse<byte[]> r = exec(req, HttpResponse.BodyHandlers.ofByteArray());
        check(r.statusCode(), r.headers(), r.body());
    }

    /** A link the server gave as a path ("/api/v2/drive/public/assets/x/preview") made absolute; absolute links stay as they are. */
    public String absoluteUrl(String url) {
        if (url == null || url.isEmpty()) return null;
        if (url.startsWith("http://") || url.startsWith("https://")) return url;
        return root + (url.startsWith("/") ? "" : "/") + url;
    }

    private static JsonObject need(JsonObject o, String key) throws DriveError {
        if (o.has(key) && o.get(key).isJsonObject()) return o.getAsJsonObject(key);
        throw new DriveError(0, "bad_answer", I18n.t("The server's answer is not what was expected."));
    }

    // ---- account -----------------------------------------------------------------------------------------

    public DriveMe me() throws IOException { return new DriveMe(call("GET", "/me", null, null)); }

    /** Prepaid usage credits, which pay for what goes over a daily limit. The app shows and spends them; it does not sell them. */
    public record Credits(double balance, boolean autoSpend) {}

    public Credits credits() throws IOException {
        JsonObject o = json(creditsRequest(), "GET", null);
        return new Credits(DriveJson.dbl(o, "balance", 0), DriveJson.bool(o, "autoSpend"));
    }

    public void setAutoSpend(boolean on) throws IOException { json(creditsRequest(), "PUT", "{\"autoSpend\":" + on + "}"); }

    private HttpRequest.Builder creditsRequest() throws DriveError {
        return builderAt(account + "/api/v2/account", "/credits", null, Duration.ofSeconds(30), true);
    }

    /** The protected OpenEditz folder at the top of the user's space (created on first call). */
    // ---- legal (Terms of Service / Privacy Policy) --------------------------------------------------------

    /** Public. The language falls back: lang -> Accept-Language -> English. */
    public LegalModels.Document legalDocument(String key, String lang) throws IOException {
        Map<String, String> q = new java.util.LinkedHashMap<>();
        if (lang != null && !lang.isEmpty()) q.put("lang", lang);
        HttpRequest.Builder b = builderAt(root + "/api/v2/legal", "/documents/" + key, q, Duration.ofSeconds(30), false);
        HttpResponse<byte[]> r = exec(b.GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        check(r.statusCode(), r.headers(), r.body());
        JsonObject o = tryObject(r.body());
        if (o == null || !o.has("document")) throw new DriveError(r.statusCode(), null, I18n.t("The document could not be read."));
        return new com.google.gson.Gson().fromJson(o.get("document"), LegalModels.Document.class);
    }

    /** Records that the user accepted exactly the versions they were shown. 409 version_changed = new terms were published meanwhile. */
    public void acceptLegal(Map<String, String> versions, String lang) throws IOException {
        Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("versions", versions);
        body.put("lang", lang);
        HttpRequest.Builder b = builderAt(root + "/api/v2/legal", "/accept", null, Duration.ofSeconds(30), true);
        b.header("Content-Type", "application/json").header("X-Client", "desktop");
        b.POST(HttpRequest.BodyPublishers.ofString(new com.google.gson.Gson().toJson(body), StandardCharsets.UTF_8));
        HttpResponse<byte[]> r = exec(b.build(), HttpResponse.BodyHandlers.ofByteArray());
        check(r.statusCode(), r.headers(), r.body());
    }

    /** The full page in the web app: /terms or /privacy. */
    public String legalPageUrl(String slug, String lang) {
        return root + "/" + slug + (lang == null || lang.isEmpty() ? "" : "?lang=" + lang.replaceAll("[^A-Za-z-]", ""));
    }

    /** Turns image thumbnails on/off for this account. */
    public void updateSettings(boolean previewThumbnails) throws IOException {
        call("PUT", "/settings", null, "{\"previewThumbnails\":" + previewThumbnails + "}");
    }

    /**
     * The image itself, served inline: the server has no thumbnail endpoint, so this spends a little of the daily download
     * allowance (the caller keeps the result on disk, so it happens once per image).
     */
    public byte[] inlineContent(DriveNode node) throws IOException {
        HttpRequest.Builder b = builder("/files/" + node.id + "/content", java.util.Collections.singletonMap("inline", "1"), Duration.ofSeconds(60));
        HttpResponse<byte[]> r = exec(b.GET().build(), HttpResponse.BodyHandlers.ofByteArray());
        check(r.statusCode(), r.headers(), r.body());
        return r.body();
    }

    public DriveNode ensureOpenEditz() throws IOException {
        return DriveNode.fromJson(need(call("POST", "/system/openeditz", null, null), "node"));
    }

    // ---- browse ------------------------------------------------------------------------------------------

    /** Everything directly inside a folder (all pages). parentId null = my root. */
    public List<DriveNode> list(String parentId) throws IOException {
        List<DriveNode> all = new ArrayList<>();
        int offset = 0;
        while (true) {
            Map<String, String> q = new LinkedHashMap<>();
            q.put("parentId", parentId);
            q.put("limit", "500");
            q.put("offset", String.valueOf(offset));
            JsonObject o = call("GET", "/nodes", q, null);
            int before = all.size();
            if (o.has("items") && o.get("items").isJsonArray()) {
                for (JsonElement e : o.getAsJsonArray("items")) {
                    if (e.isJsonObject()) all.add(DriveNode.fromJson(e.getAsJsonObject()));
                }
            }
            if (!DriveJson.bool(o, "hasMore") || all.size() == before || all.size() > 20_000) break;
            offset = all.size();
        }
        return all;
    }

    // ---- change ------------------------------------------------------------------------------------------

    public DriveNode createFolder(String parentId, String name) throws IOException {
        String body = "{" + (parentId == null ? "" : "\"parentId\":" + DriveJson.quote(parentId) + ",") + "\"name\":" + DriveJson.quote(name) + "}";
        return DriveNode.fromJson(need(call("POST", "/folders", null, body), "node"));
    }

    public DriveNode rename(DriveNode node, String name) throws IOException {
        return DriveNode.fromJson(need(call("PATCH", "/nodes/" + node.id, null, "{\"name\":" + DriveJson.quote(name) + "}"), "node"));
    }

    /** To the trash: the space is NOT freed until it is purged. */
    public void trash(DriveNode node) throws IOException { call("DELETE", "/nodes/" + node.id, null, null); }

    /** Deletes a trashed item for good and frees its space. */
    public void purge(DriveNode node) throws IOException { call("DELETE", "/trash/" + node.id, null, null); }

    // ---- download ----------------------------------------------------------------------------------------

    /**
     * Downloads a file to {@code dest} (written as dest.part first, so a failed download leaves no half file).
     * {@code progress} gets the bytes received so far; {@code cancel} stops it (CancellationException).
     */
    public void download(DriveNode node, File dest, LongConsumer progress, AtomicBoolean cancel) throws IOException {
        downloadPath("/files/" + node.id + "/content", dest, progress, cancel);
    }

    /** The same download for any signed-in content route under /api/v2/drive (a community asset's file is one). */
    public void downloadPath(String path, File dest, LongConsumer progress, AtomicBoolean cancel) throws IOException {
        HttpRequest req = builder(path, null, Duration.ofSeconds(60)).GET().build();
        HttpResponse<InputStream> r = exec(req, HttpResponse.BodyHandlers.ofInputStream());
        try (InputStream in = r.body()) {
            if (r.statusCode() < 200 || r.statusCode() > 299) {
                check(r.statusCode(), r.headers(), in.readNBytes(64 * 1024));
                return;
            }
            check(r.statusCode(), r.headers(), null); // only to pick up a refreshed token
            File parent = dest.getAbsoluteFile().getParentFile();
            if (parent != null) parent.mkdirs();
            File part = new File(dest.getPath() + ".part");
            long total = 0;
            try (java.io.OutputStream out = Files.newOutputStream(part.toPath())) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) > 0) {
                    if (cancel != null && cancel.get()) throw new CancellationException(I18n.t("Download stopped."));
                    out.write(buf, 0, n);
                    total += n;
                    if (progress != null) progress.accept(total);
                }
            } catch (IOException | RuntimeException e) {
                //noinspection ResultOfMethodCallIgnored
                part.delete();
                throw e;
            }
            Files.move(part.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
        }
    }

    // ---- resumable upload primitives (used by ResumableUpload) -----------------------------------------------

    public static final class UploadSession {
        public final String uploadId;
        public final int chunkSize;
        public final long received;
        UploadSession(String uploadId, int chunkSize, long received) { this.uploadId = uploadId; this.chunkSize = chunkSize; this.received = received; }
    }

    UploadSession createUpload(String parentId, String name, long size, String mimeType) throws IOException {
        return createUpload(parentId, name, size, mimeType, false, null);
    }

    /**
     * {@code overwrite}: a FILE of that name is replaced in place (same node id) instead of a name_conflict.
     * {@code ifMatchSha256}: a conditional write, only for servers that know it (see the backend patch "ifMatchSha256"): the upload is
     * refused with 412 {@code precondition_failed} when the file's current hash differs; "none" means "only if the file does not exist".
     * A server that does not know the field ignores it.
     */
    UploadSession createUpload(String parentId, String name, long size, String mimeType, boolean overwrite, String ifMatchSha256) throws IOException {
        StringBuilder b = new StringBuilder("{");
        if (parentId != null) b.append("\"parentId\":").append(DriveJson.quote(parentId)).append(',');
        b.append("\"name\":").append(DriveJson.quote(name)).append(",\"size\":").append(size);
        if (mimeType != null) b.append(",\"mimeType\":").append(DriveJson.quote(mimeType));
        if (overwrite) b.append(",\"overwrite\":true");
        if (ifMatchSha256 != null) b.append(",\"ifMatchSha256\":").append(DriveJson.quote(ifMatchSha256));
        b.append('}');
        JsonObject o = call("POST", "/uploads", null, b.toString());
        String id = DriveJson.str(o, "uploadId");
        if (id == null) throw new DriveError(0, "bad_answer", I18n.t("The server did not start the upload."));
        return new UploadSession(id, (int) Math.max(64 * 1024, DriveJson.lng(o, "chunkSize", 4L * 1024 * 1024)), DriveJson.lng(o, "received", 0));
    }

    long uploadReceived(String uploadId) throws IOException {
        return DriveJson.lng(call("GET", "/uploads/" + uploadId, null, null), "received", 0);
    }

    DriveNode completeUpload(String uploadId) throws IOException {
        return DriveNode.fromJson(need(call("POST", "/uploads/" + uploadId + "/complete", null, null), "node"));
    }

    /** One item by id (null when it is gone). */
    public DriveNode node(String id) throws IOException {
        try {
            return DriveNode.fromJson(need(call("GET", "/nodes/" + id, null, null), "node"));
        } catch (DriveError e) {
            if (e.getStatus() == 404) return null;
            throw e;
        }
    }

    // ---- sharing with people ---------------------------------------------------------------------------------

    /** Something another account shared with me. */
    public record Shared(DriveNode node, String permissionId, String sharedBy) {}

    /** Somebody who has access to one of my items. */
    public record Person(String permissionId, String username, String email, String role) {}

    /** What other people shared with me directly. */
    public List<Shared> shared() throws IOException {
        List<Shared> out = new ArrayList<>();
        JsonObject o = call("GET", "/shared", null, null);
        if (o.has("items") && o.get("items").isJsonArray()) for (JsonElement e : o.getAsJsonArray("items")) {
            JsonObject i = e.getAsJsonObject();
            out.add(new Shared(DriveNode.fromJson(need(i, "node")), DriveJson.str(i, "permissionId"), DriveJson.str(i, "sharedBy")));
        }
        return out;
    }

    /** Who has access to an item (its owner and managers may ask). */
    public List<Person> people(String nodeId) throws IOException {
        List<Person> out = new ArrayList<>();
        JsonObject o = call("GET", "/nodes/" + enc(nodeId) + "/access", null, null);
        if (o.has("people") && o.get("people").isJsonArray()) for (JsonElement e : o.getAsJsonArray("people")) {
            JsonObject p = e.getAsJsonObject();
            out.add(new Person(DriveJson.str(p, "permissionId"), DriveJson.str(p, "username"), DriveJson.str(p, "email"), DriveJson.str(p, "role")));
        }
        return out;
    }

    /** Gives an account (by email or username) a role: viewer or editor. Doing it again changes the role. */
    public void share(String nodeId, String emailOrUsername, String role) throws IOException {
        call("POST", "/nodes/" + enc(nodeId) + "/permissions", null,
                "{\"identifier\":" + DriveJson.quote(emailOrUsername) + ",\"role\":" + DriveJson.quote(role) + "}");
    }

    public void unshare(String permissionId) throws IOException { call("DELETE", "/permissions/" + enc(permissionId), null, null); }

    /** Opens the live editing connection of a shared project folder (docs: vanvat-drive-internal-api.md, "Live editing"). */
    public java.util.concurrent.CompletableFuture<java.net.http.WebSocket> live(String folderId, java.net.http.WebSocket.Listener listener) {
        String token = tokenProvider.get();
        return http.newWebSocketBuilder()
                .connectTimeout(Duration.ofSeconds(20))
                .header("Authorization", "Bearer " + (token == null ? "" : token))
                .buildAsync(URI.create(base.replaceFirst("^http", "ws") + "/nodes/" + enc(folderId) + "/live"), listener);
    }

    /** Best effort: a failed cancel only leaves a session that expires by itself. */
    void cancelUpload(String uploadId) {
        try { call("DELETE", "/uploads/" + uploadId, null, null); } catch (IOException | RuntimeException ignored) { /* expires */ }
    }

    /** The answer to one chunk: either the new offset, or "the server has {received}, continue from there". */
    static final class ChunkResult {
        final boolean mismatch;
        final long offset;
        ChunkResult(boolean mismatch, long offset) { this.mismatch = mismatch; this.offset = offset; }
    }

    private static final class CountingInputStream extends FilterInputStream {
        private final LongConsumer onRead;
        private long total;
        CountingInputStream(InputStream in, LongConsumer onRead) { super(in); this.onRead = onRead; }
        @Override public int read() throws IOException {
            int b = super.read();
            if (b >= 0) onRead.accept(++total);
            return b;
        }
        @Override public int read(byte[] buf, int off, int len) throws IOException {
            int n = super.read(buf, off, len);
            if (n > 0) { total += n; onRead.accept(total); }
            return n;
        }
    }

    /** Sends {@code data[0..length)} starting at {@code offset}. {@code sent} gets the bytes of THIS chunk sent so far. */
    ChunkResult putChunk(String uploadId, long offset, byte[] data, int length, LongConsumer sent) throws IOException {
        HttpRequest.BodyPublisher body = HttpRequest.BodyPublishers.fromPublisher(
                HttpRequest.BodyPublishers.ofInputStream(() -> new CountingInputStream(new java.io.ByteArrayInputStream(data, 0, length), sent)),
                length);
        HttpRequest req = builder("/uploads/" + uploadId, null, Duration.ofMinutes(5))
                .header("Upload-Offset", String.valueOf(offset))
                .header("Content-Type", "application/octet-stream")
                .PUT(body)
                .build();
        HttpResponse<byte[]> r = exec(req, HttpResponse.BodyHandlers.ofByteArray());

        if (r.statusCode() == 409) {
            JsonObject o = tryObject(r.body());
            if (o != null && "offset_mismatch".equals(DriveJson.str(o, "code"))) {
                return new ChunkResult(true, DriveJson.lng(o, "received", 0));
            }
        }
        check(r.statusCode(), r.headers(), r.body());
        long next = offset + length;
        String header = r.headers().firstValue("Upload-Offset").orElse("");
        try { if (!header.isEmpty()) next = Long.parseLong(header.trim()); } catch (NumberFormatException ignored) { /* keep our own count */ }
        return new ChunkResult(false, next);
    }
}
