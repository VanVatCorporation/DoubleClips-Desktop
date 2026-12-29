package com.vanvatcorporation.doubleclips.live;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.vcs.RemoteStorage;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** A guest's way into a project somebody hosts on the local network ({@link LanHost}): its files and its live room. Calls block, except connect. */
public final class LanGuest implements RemoteStorage {
    private static final long STALL_MILLIS = 60_000;

    private final HttpClient http;
    private final String base, token;
    public final String id, project, host, branch;
    public final boolean canEdit;

    private LanGuest(HttpClient http, String base, JsonObject o) {
        this.http = http;
        this.base = base;
        token = o.get("token").getAsString();
        id = o.get("id").getAsString();
        project = LanNet.clean(o.get("project").getAsString(), 100);
        host = LanNet.clean(o.get("host").getAsString(), 40);
        branch = o.get("branch").getAsString();
        canEdit = o.get("canEdit").getAsBoolean();
    }

    /** "192.168.1.20", "192.168.1.20:17650", "anna-mac.local", "[fe80::1]:17650" as host:port; null when it is none of these. */
    static String address(String typed) {
        String t = typed == null ? "" : typed.trim().replaceFirst("(?i)^(http|ws)://", "").replaceFirst("/+$", "");
        if (!t.matches("(\\[[0-9A-Fa-f:.%a-z]+]|[\\p{Alnum}._-]+)(:\\d{1,5})?")) return null;
        boolean hasPort = t.matches(".*[^:\\[]:\\d+$") && (!t.startsWith("[") || t.contains("]:"));
        if (hasPort && Integer.parseInt(t.substring(t.lastIndexOf(':') + 1)) > 65535) return null;
        return hasPort ? t : t + ":" + LanHost.DEFAULT_PORT;
    }

    /** Asks the host to let us in. The messages of the exceptions are for the user. */
    public static LanGuest join(String typedAddress, String code, String name) throws IOException {
        String address = address(typedAddress);
        if (address == null) throw new IOException(I18n.t("That is not an address. It looks like 192.168.1.20:17650."));
        HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).proxy(HttpClient.Builder.NO_PROXY).connectTimeout(Duration.ofSeconds(8)).build();
        JsonObject o = new JsonObject();
        o.addProperty("code", code);
        o.addProperty("name", name);
        String base = "http://" + address;
        try {
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create(base + "/v1/join")).timeout(Duration.ofSeconds(15))
                    .POST(HttpRequest.BodyPublishers.ofString(o.toString())).build(), HttpResponse.BodyHandlers.ofString());
            if (r.statusCode() == 401) throw new IOException(I18n.t("That join code is not right. Ask the host for the code they see now."));
            if (r.statusCode() == 429) throw new IOException(I18n.t("Too many wrong codes. Wait a minute, then try again."));
            if (r.statusCode() != 200) throw new IOException(unreachable());
            return new LanGuest(http, base, JsonParser.parseString(r.body()).getAsJsonObject());
        } catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new java.io.InterruptedIOException(); }
        catch (RuntimeException e) { throw new IOException(unreachable()); }   // something else answers at that address
        catch (java.net.http.HttpTimeoutException | java.net.SocketException e) { throw new IOException(unreachable(), e); }
        catch (IOException e) { throw e.getMessage() == null || e.getMessage().startsWith("HTTP/1.1") ? new IOException(unreachable(), e) : e; }
    }

    static String unreachable() {
        return I18n.t("Could not reach the host. Check the address, that both computers are on the same network, and that a firewall or the system's local network permission does not block DoubleClips.");
    }

    CompletableFuture<WebSocket> connect(WebSocket.Listener listener) {
        return http.newWebSocketBuilder().connectTimeout(Duration.ofSeconds(15)).header("Authorization", "Bearer " + token)
                .buildAsync(URI.create(base.replaceFirst("^http", "ws") + "/v1/live"), listener);
    }

    // ---- files -------------------------------------------------------------------------------------------

    private HttpRequest.Builder request(String path) {
        StringBuilder b = new StringBuilder(base).append("/v1/");
        String[] parts = path.split("/", -1);
        for (int i = 0; i < parts.length; i++) b.append(i == 0 ? "" : "/").append(URLEncoder.encode(parts[i], StandardCharsets.UTF_8).replace("+", "%20"));
        return HttpRequest.newBuilder(URI.create(b.toString())).header("Authorization", "Bearer " + token).timeout(Duration.ofSeconds(30));
    }

    private <T> HttpResponse<T> call(HttpRequest r, HttpResponse.BodyHandler<T> body) throws IOException {
        try { return http.send(r, body); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new java.io.InterruptedIOException("Interrupted"); }
    }

    private static void check(int status, String path) throws IOException {
        switch (status) {
            case 200 -> { }
            case 401 -> throw new IOException(I18n.t("The host is not hosting this session any more."));
            case 403 -> throw new IOException(I18n.t("You can watch this project but not change it."));
            case 404 -> throw new java.io.FileNotFoundException(I18n.f("The host does not have this file: %s", path.substring(path.lastIndexOf('/') + 1).replaceFirst("^[0-9a-f]{16}-", "")));
            case 412 -> throw new PreconditionFailed(I18n.f("%s changed since you read it.", path));
            case 507 -> throw new IOException(I18n.t("The host's disk is full."));
            default -> throw new IOException(I18n.f("The host answered with an error (%d).", status));
        }
    }

    @Override public List<Entry> list(String dir) throws IOException {
        HttpResponse<String> r = call(request("list/" + dir).GET().build(), HttpResponse.BodyHandlers.ofString());
        check(r.statusCode(), dir);
        List<Entry> out = new ArrayList<>();
        try {
            JsonArray a = JsonParser.parseString(r.body()).getAsJsonArray();
            for (JsonElement e : a) out.add(new Entry(e.getAsJsonObject().get("name").getAsString(), e.getAsJsonObject().get("size").getAsLong(), null));
        } catch (RuntimeException e) { throw new IOException(I18n.f("The host answered with an error (%d).", r.statusCode())); }
        return out;
    }

    @Override public byte[] read(String path) throws IOException {
        File tmp = File.createTempFile("lan-read-", ".tmp");
        try { readTo(path, tmp); return Files.readAllBytes(tmp.toPath()); }
        finally { tmp.delete(); }
    }

    @Override public void readTo(String path, File dest) throws IOException {
        HttpResponse<InputStream> r = call(request("file/" + path).GET().build(), HttpResponse.BodyHandlers.ofInputStream());
        InputStream in = r.body();
        long[] last = {System.currentTimeMillis()};
        // A host that fell asleep never ends the download: give up when nothing comes for a while.
        Thread watch = Thread.ofVirtual().start(() -> {
            try {
                while (System.currentTimeMillis() - last[0] < STALL_MILLIS) Thread.sleep(2000);
                in.close();
            } catch (InterruptedException done) { /* the download ended */ }
            catch (IOException ignored) { /* closed */ }
        });
        boolean whole = false;
        try (in; OutputStream out = Files.newOutputStream(dest.toPath())) {
            check(r.statusCode(), path);
            long total = 0, wanted = r.headers().firstValueAsLong("Content-Length").orElse(-1);
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; total += n) { out.write(buf, 0, n); last[0] = System.currentTimeMillis(); }
            if (total != wanted) throw new IOException(I18n.t("The connection to the host was lost."));
            whole = true;
        } finally {
            watch.interrupt();
            if (!whole) Files.deleteIfExists(dest.toPath());
        }
    }

    @Override public void write(String path, byte[] data, String ifMatchSha256) throws IOException {
        put(path, HttpRequest.BodyPublishers.ofByteArray(data), data.length, ifMatchSha256);
    }

    @Override public void writeFile(String path, File file, String ifMatchSha256) throws IOException {
        put(path, HttpRequest.BodyPublishers.ofFile(file.toPath()), file.length(), ifMatchSha256);
    }

    private void put(String path, HttpRequest.BodyPublisher body, long size, String ifMatch) throws IOException {
        HttpRequest.Builder b = request("file/" + path).PUT(body).timeout(Duration.ofSeconds(120 + size / 200_000));
        if (ifMatch != null) b.header("X-If-Sha256", ifMatch);
        check(call(b.build(), HttpResponse.BodyHandlers.ofString()).statusCode(), path);
    }

    @Override public String describe() { return project + " (" + host + ")"; }
}
