package com.vanvatcorporation.doubleclips.live;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.vanvatcorporation.doubleclips.vcs.LiveDoc;
import com.vanvatcorporation.doubleclips.vcs.RemoteStorage;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URI;
import java.net.URLDecoder;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Hosts one project on the local network: this computer takes the place of the Drive server. Guests need no account and there is no limit on
 * how many join. The host's own editor is a client like any other, over the loopback address.
 *
 * <p>Plain HTTP/1.1 on one port (no library; the JDK's HttpServer cannot do WebSockets and is not in the packaged app's runtime):
 * <ul>
 * <li>{@code POST /v1/join} {code, name} gives {token, id, project, host, branch, canEdit}. The code is sent once; everything after uses the token.
 * <li>{@code GET /v1/list/<dir>}, {@code GET|PUT /v1/file/<path>}: the project's shared copy, see {@link LanStore}.
 * <li>{@code GET /v1/live}: a WebSocket that speaks the same messages as the Drive server's LiveHub.
 * </ul>
 *
 * <p>Who gets in: there are two codes, one to edit and one to watch, new every time. Guessing is slowed down, browsers and addresses outside
 * the local network are refused. The traffic is NOT encrypted: somebody who can listen in on the network can read it.
 */
public final class LanHost {
    public static final int DEFAULT_PORT = 17650;
    static final String ENDED = "The host stopped hosting. Your copy of the project stays on this computer.";
    static final String REMOVED = "The host removed you from this project.";

    private static final String CODE_LETTERS = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";   // no 0/O, 1/I/L
    private static final int MAX_MESSAGE = 1024 * 1024, MAX_HOST_MESSAGE = 64 * 1024 * 1024;
    private static final long MAX_ROOM_CHARS = 64L * 1024 * 1024, MAX_PACK = 65L * 1024 * 1024, MAX_INDEX = 16L * 1024 * 1024;
    private static final int MAX_KEYS = 400_000, MESSAGES_PER_TEN_SECONDS = 1000, WRONG_CODES_PER_MINUTE = 5;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final byte[] GOODBYE = new byte[0];

    private static final class Person {
        final String id = random(6), token = random(24), name;
        final boolean canEdit, host;
        final Set<Socket> sockets = ConcurrentHashMap.newKeySet();
        Person(String name, boolean canEdit, boolean host) { this.name = name; this.canEdit = canEdit; this.host = host; }
    }

    private static final class Peer {
        final String id = random(6);
        final Person person;
        final Socket socket;
        /** Frames waiting to go out. A guest that cannot keep up is cut off; it reconnects and gets the whole state. */
        final BlockingQueue<byte[]> out = new ArrayBlockingQueue<>(512);
        String here;
        boolean hasState;
        Peer(Person person, Socket socket) { this.person = person; this.socket = socket; }
        void post(byte[] frame) { if (!out.offer(frame)) quietClose(socket); }
        void post(JsonObject m) { post(text(m)); }
    }

    private final LanStore store;
    private final String project, branch, hostName;
    private final Person me;
    private final Map<String, Person> people = new ConcurrentHashMap<>();          // by token
    private final Map<InetAddress, long[]> wrong = new HashMap<>();                // {how many, since}; guarded by itself
    private volatile String editCode = newCode(), viewCode = newCode();
    private ServerSocket server;
    private LanDiscovery.Advert advert;
    private volatile boolean closing;
    private final Thread onExit = new Thread(() -> close(300), "lan-host-exit");

    // The room. Everything below is guarded by `peers`.
    private final List<Peer> peers = new ArrayList<>();
    private final TreeMap<String, JsonElement> doc = new TreeMap<>();
    private long chars, seq;
    private boolean seeded;

    LanHost(File projectDir, String branch, String project, String hostName) throws IOException {
        this.store = new LanStore(projectDir, branch);
        this.project = LanNet.clean(project, 100);
        this.branch = branch;
        this.hostName = guestName(hostName);
        this.me = new Person(this.hostName, true, true);
        people.put(me.token, me);
    }

    LanStore store() { return store; }
    public String editCode() { return editCode; }
    public String viewCode() { return viewCode; }
    public int port() { return server == null ? 0 : server.getLocalPort(); }

    /** What guests can type, the most likely address first. */
    public List<String> addresses() { return LanNet.addresses().stream().map(a -> a + ":" + port()).toList(); }

    /** Opens the door. The shared copy must be complete by now. */
    void open() throws IOException {
        store.forgetLostMedia();
        ServerSocket s = new ServerSocket();
        int wanted = Integer.getInteger("doubleclips.lan.port", DEFAULT_PORT);
        try { s.bind(new InetSocketAddress(wanted), 100); }
        catch (IOException taken) { s.close(); s = new ServerSocket(0, 100); }   // another project is hosted on this computer
        server = s;
        Thread.ofVirtual().name("lan-accept").start(this::acceptLoop);
        Thread.ofVirtual().name("lan-heartbeat").start(this::heartbeat);
        advert = LanDiscovery.advertise(store.id(), project, hostName, port());
        Runtime.getRuntime().addShutdownHook(onExit);
    }

    CompletableFuture<WebSocket> connectHost(WebSocket.Listener listener) {
        return HttpClient.newBuilder().proxy(HttpClient.Builder.NO_PROXY).build().newWebSocketBuilder().connectTimeout(Duration.ofSeconds(10))
                .header("Authorization", "Bearer " + me.token).buildAsync(URI.create("ws://127.0.0.1:" + port() + "/v1/live"), listener);
    }

    /** Tells everybody and closes. Blocks for a moment; not on the UI thread. */
    void close() {
        try { Runtime.getRuntime().removeShutdownHook(onExit); } catch (IllegalStateException exiting) { return; }   // the hook does it
        close(2000);
    }

    private void close(long patience) {
        if (advert != null) advert.close();
        long end = System.currentTimeMillis() + patience;
        synchronized (peers) {
            // The host's last changes are still on their way to the others.
            while (peers.stream().anyMatch(p -> p.person.host)) if (!waitUntil(end)) break;
            closing = true;
            for (Peer p : peers) { p.post(error("host_left", ENDED)); p.post(GOODBYE); }
            end = System.currentTimeMillis() + patience;
            while (!peers.isEmpty()) if (!waitUntil(end)) break;
        }
        try { if (server != null) server.close(); } catch (IOException ignored) { /* closed anyway */ }
        for (Person p : people.values()) p.sockets.forEach(LanHost::quietClose);
        people.clear();
    }

    private boolean waitUntil(long end) {
        long left = end - System.currentTimeMillis();
        if (left <= 0) return false;
        try { peers.wait(left); return true; } catch (InterruptedException e) { Thread.currentThread().interrupt(); return false; }
    }

    /** Puts a guest out. They know the code they came in with, so that one is replaced. */
    public void remove(String peerId) {
        Person p = null;
        synchronized (peers) { for (Peer x : peers) if (x.id.equals(peerId)) p = x.person; }
        if (p == null || p.host) return;
        people.remove(p.token);
        if (p.canEdit) editCode = newCode(); else viewCode = newCode();
        Set<Socket> live = ConcurrentHashMap.newKeySet();
        synchronized (peers) {
            for (Peer x : peers) if (x.person == p) { live.add(x.socket); x.post(error("no_access", REMOVED)); x.post(GOODBYE); }
        }
        for (Socket s : p.sockets) if (!live.contains(s)) quietClose(s);   // a file transfer in progress
    }

    // ---- codes and names -----------------------------------------------------------------------------------

    private static String newCode() {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < 8; i++) { if (i == 4) b.append('-'); b.append(CODE_LETTERS.charAt(RANDOM.nextInt(CODE_LETTERS.length()))); }
        return b.toString();
    }

    private static String random(int bytes) { byte[] b = new byte[bytes]; RANDOM.nextBytes(b); return HexFormat.of().formatHex(b); }

    private static boolean sameCode(String typed, String code) {
        return MessageDigest.isEqual(plain(typed).getBytes(StandardCharsets.UTF_8), plain(code).getBytes(StandardCharsets.UTF_8));
    }

    private static String plain(String code) { return code.toUpperCase(Locale.ROOT).replaceAll("[^A-Z0-9]", ""); }

    private static String guestName(String name) {
        String n = LanNet.clean(name, 40);
        while (n.startsWith("@")) n = n.substring(1).trim();
        return n.isEmpty() ? "guest" : n;
    }

    /** Guests choose their own name, so a second "anna" is shown as "anna 2". */
    private String freeName(String wanted) {
        Set<String> used = new java.util.HashSet<>();
        used.add(hostName.toLowerCase(Locale.ROOT));
        synchronized (peers) { for (Peer p : peers) used.add(p.person.name.toLowerCase(Locale.ROOT)); }
        String n = wanted;
        for (int i = 2; used.contains(n.toLowerCase(Locale.ROOT)); i++) n = wanted + " " + i;
        return n;
    }

    /** True when this address guessed wrong too often in the last minute. */
    private boolean blocked(InetAddress from, boolean countWrong) {
        long now = System.currentTimeMillis();
        synchronized (wrong) {
            wrong.values().removeIf(w -> now - w[1] > 60_000);
            long[] w = wrong.get(from);
            if (countWrong) { if (w == null) wrong.put(from, w = new long[]{0, now}); w[0]++; }
            return w != null && w[0] >= WRONG_CODES_PER_MINUTE && !countWrong;
        }
    }

    // ---- HTTP ------------------------------------------------------------------------------------------------

    private void acceptLoop() {
        while (!server.isClosed()) {
            try {
                Socket s = server.accept();
                if (!LanNet.isNear(s.getInetAddress())) { quietClose(s); continue; }
                Thread.ofVirtual().name("lan-guest").start(() -> serve(s));
            } catch (IOException e) {
                if (server.isClosed()) return;
                try { Thread.sleep(100); } catch (InterruptedException x) { return; }   // out of files, for example: do not spin
            }
        }
    }

    private record Request(String method, String path, Map<String, String> headers, long length) {}

    private static final class Refusal extends IOException {
        final int status;
        final String code;
        Refusal(int status, String code) { super(code); this.status = status; this.code = code; }
    }

    private void serve(Socket s) {
        Person who = null;
        try (s) {
            s.setTcpNoDelay(true);
            s.setSoTimeout(15_000);
            InputStream in = new BufferedInputStream(s.getInputStream(), 1 << 16);
            OutputStream out = s.getOutputStream();
            try {
                Request r = readRequest(in);
                if (r.headers().containsKey("origin")) throw new Refusal(403, "no_browsers");   // a web page must not reach this
                if (closing) throw new Refusal(503, "closing");
                if (r.path().equals("/v1/join") && r.method().equals("POST")) { join(s, r, in, out); return; }
                String auth = r.headers().getOrDefault("authorization", "");
                who = auth.startsWith("Bearer ") ? people.get(auth.substring(7).trim()) : null;
                if (who == null) throw new Refusal(401, "unknown_guest");
                who.sockets.add(s);
                if (!people.containsKey(who.token)) throw new Refusal(401, "unknown_guest");   // removed just now
                if (r.path().equals("/v1/live")) live(s, who, r, in, out);
                else if (r.path().startsWith("/v1/list/") && r.method().equals("GET")) list(r.path().substring(9), out);
                else if (r.path().startsWith("/v1/file/") && r.method().equals("GET")) send(s, r.path().substring(9), out);
                else if (r.path().startsWith("/v1/file/") && r.method().equals("PUT")) receive(s, who, r, in, out);
                else throw new Refusal(404, "not_found");
            } catch (Refusal e) {
                JsonObject o = new JsonObject();
                o.addProperty("code", e.code);
                answer(out, e.status, o);
                s.shutdownOutput();
                // Reads what is still coming, or the answer would be lost when the connection is reset.
                byte[] rest = new byte[1 << 16];
                long end = System.currentTimeMillis() + 3000;
                s.setSoTimeout(1000);
                while (System.currentTimeMillis() < end && in.read(rest) > 0) { /* dropped */ }
            }
        } catch (IOException | RuntimeException gone) { /* the guest went away, or sent nonsense */ }
        finally { if (who != null) who.sockets.remove(s); }
    }

    private static Request readRequest(InputStream in) throws IOException {
        ByteArrayOutputStream head = new ByteArrayOutputStream();
        for (int c, ends = 0; ends < 2; ) {
            if ((c = in.read()) < 0) throw new EOFException();
            if (head.size() > 16_384) throw new Refusal(431, "too_large");
            head.write(c);
            if (c == '\n') ends++; else if (c != '\r') ends = 0;
        }
        String[] lines = head.toString(StandardCharsets.UTF_8).split("\r?\n");
        String[] first = lines[0].split(" ");
        if (first.length != 3 || !first[1].startsWith("/")) throw new Refusal(400, "bad_request");
        Map<String, String> headers = new HashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int colon = lines[i].indexOf(':');
            if (colon > 0) headers.put(lines[i].substring(0, colon).trim().toLowerCase(Locale.ROOT), lines[i].substring(colon + 1).trim());
        }
        if (headers.containsKey("transfer-encoding")) throw new Refusal(411, "length_required");
        long length;
        String path;
        try {
            length = Long.parseLong(headers.getOrDefault("content-length", "0"));
            path = URLDecoder.decode(first[1].replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException e) { throw new Refusal(400, "bad_request"); }
        if (length < 0) throw new Refusal(400, "bad_request");
        return new Request(first[0], path, headers, length);
    }

    private static void head(OutputStream out, int status, String type, long length) throws IOException {
        String reason = switch (status) { case 200 -> "OK"; case 401 -> "Unauthorized"; case 403 -> "Forbidden"; case 404 -> "Not Found"; case 412 -> "Precondition Failed"; case 429 -> "Too Many Requests"; default -> "Error"; };
        out.write(("HTTP/1.1 " + status + " " + reason + "\r\nContent-Type: " + type + "\r\nContent-Length: " + length
                + "\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
    }

    private static void answer(OutputStream out, int status, JsonElement body) throws IOException {
        byte[] b = body.toString().getBytes(StandardCharsets.UTF_8);
        head(out, status, "application/json; charset=utf-8", b.length);
        out.write(b);
        out.flush();
    }

    private void join(Socket s, Request r, InputStream in, OutputStream out) throws IOException {
        if (blocked(s.getInetAddress(), false)) throw new Refusal(429, "too_many_tries");
        if (r.length() > 4096) throw new Refusal(413, "too_large");
        String code, name;
        try {
            JsonObject o = JsonParser.parseString(new String(in.readNBytes((int) r.length()), StandardCharsets.UTF_8)).getAsJsonObject();
            code = o.get("code").getAsString();
            name = o.has("name") ? o.get("name").getAsString() : "";
        } catch (RuntimeException e) { throw new Refusal(400, "bad_request"); }
        boolean edit = sameCode(code, editCode), view = sameCode(code, viewCode);
        if (!edit && !view) { blocked(s.getInetAddress(), true); throw new Refusal(401, "wrong_code"); }
        Person p = new Person(freeName(guestName(name)), edit, false);
        people.put(p.token, p);
        JsonObject o = new JsonObject();
        o.addProperty("token", p.token);
        o.addProperty("id", store.id());
        o.addProperty("project", project);
        o.addProperty("host", hostName);
        o.addProperty("branch", branch);
        o.addProperty("canEdit", edit);
        answer(out, 200, o);
    }

    private void list(String dir, OutputStream out) throws IOException {
        JsonArray a = new JsonArray();
        for (RemoteStorage.Entry e : store.list(dir)) {
            JsonObject o = new JsonObject();
            o.addProperty("name", e.name);
            o.addProperty("size", e.size);
            a.add(o);
        }
        answer(out, 200, a);
    }

    private void send(Socket s, String path, OutputStream out) throws IOException {
        File f = store.find(path);
        if (f == null) throw new Refusal(404, "not_found");
        try (InputStream file = Files.newInputStream(f.toPath())) {
            long left = f.length();
            head(out, 200, "application/octet-stream", left);
            byte[] buf = new byte[1 << 16];
            for (int n; left > 0 && (n = file.read(buf, 0, (int) Math.min(buf.length, left))) > 0; left -= n) out.write(buf, 0, n);
            out.flush();
        }
    }

    private void receive(Socket s, Person who, Request r, InputStream in, OutputStream out) throws IOException {
        if (!who.canEdit) throw new Refusal(403, "read_only");
        String path = r.path().substring(9);
        if (!LanStore.validPath(path)) throw new Refusal(400, "bad_name");
        if (!LanStore.isMedia(path) && r.length() > (path.equals(LanStore.INDEX) ? MAX_INDEX : MAX_PACK)) throw new Refusal(413, "too_large");
        File tmp;
        try { tmp = store.incoming(r.length()); } catch (IOException e) { throw new Refusal(507, "disk_full"); }
        try {
            s.setSoTimeout(60_000);
            try (OutputStream file = Files.newOutputStream(tmp.toPath())) {
                byte[] buf = new byte[1 << 16];
                for (long left = r.length(); left > 0; ) {
                    int n = in.read(buf, 0, (int) Math.min(buf.length, left));
                    if (n < 0) throw new EOFException();
                    file.write(buf, 0, n);
                    left -= n;
                }
            }
            try { store.accept(path, tmp, r.headers().get("x-if-sha256")); }
            catch (RemoteStorage.PreconditionFailed e) { throw new Refusal(412, "changed"); }
            catch (IllegalArgumentException e) { throw new Refusal(400, "bad_file"); }
        } finally { tmp.delete(); }
        answer(out, 200, new JsonObject());
    }

    // ---- WebSocket ---------------------------------------------------------------------------------------------

    private static byte[] frame(int opcode, byte[] data) {
        int n = data.length, extra = n < 126 ? 0 : n < 65536 ? 2 : 8;
        byte[] f = new byte[2 + extra + n];
        f[0] = (byte) (0x80 | opcode);
        f[1] = (byte) (extra == 0 ? n : extra == 2 ? 126 : 127);
        for (int i = 0; i < extra; i++) f[2 + i] = (byte) ((long) n >>> 8 * (extra - 1 - i));
        System.arraycopy(data, 0, f, 2 + extra, n);
        return f;
    }

    private static byte[] text(JsonObject m) { return frame(1, m.toString().getBytes(StandardCharsets.UTF_8)); }

    private void live(Socket s, Person who, Request r, InputStream in, OutputStream out) throws IOException {
        String key = r.headers().get("sec-websocket-key");
        if (key == null || !"websocket".equalsIgnoreCase(r.headers().get("upgrade"))) throw new Refusal(400, "not_a_websocket");
        String accept;
        try { accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.US_ASCII))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IOException(e); }
        out.write(("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: " + accept + "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
        out.flush();
        s.setSoTimeout(60_000);   // a client answers our pings, every 20 s
        Peer peer = new Peer(who, s);
        synchronized (peers) {
            if (closing || !people.containsKey(who.token)) return;
            enter(peer);
        }
        Thread writer = Thread.ofVirtual().name("lan-send").start(() -> sendLoop(peer, out));
        try {
            JsonObject problem = receiveLoop(peer, in);
            if (problem != null) { peer.post(problem); peer.post(GOODBYE); writer.join(2000); }
        } catch (IOException gone) { /* left without a goodbye */ }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        finally {
            synchronized (peers) {
                peers.remove(peer);
                broadcast(text(peersMessage()));
                peers.notifyAll();
            }
            writer.interrupt();
        }
    }

    private static void sendLoop(Peer peer, OutputStream out) {
        try {
            for (;;) {
                byte[] f = peer.out.take();
                if (f == GOODBYE) {
                    out.write(frame(8, new byte[]{3, (byte) 0xE8}));
                    out.flush();
                    peer.socket.shutdownOutput();
                    peer.socket.setSoTimeout(2000);   // the other side's goodbye, then it is over
                    return;
                }
                out.write(f);
                if (peer.out.isEmpty()) out.flush();
            }
        } catch (IOException e) { quietClose(peer.socket); }
        catch (InterruptedException over) { /* the connection ended */ }
    }

    /** Returns an error to send before closing, or null when the guest left. */
    private JsonObject receiveLoop(Peer peer, InputStream in) throws IOException {
        int max = peer.person.host ? MAX_HOST_MESSAGE : MAX_MESSAGE;
        ByteArrayOutputStream message = new ByteArrayOutputStream();
        boolean inText = false;
        long window = System.currentTimeMillis();
        int count = 0;
        for (;;) {
            int b0 = in.read(), b1 = in.read();
            if (b1 < 0) return null;
            int op = b0 & 15;
            long n = b1 & 127;
            if ((b1 & 128) == 0 || (b0 & 0x70) != 0) return error("bad_message", "Not a message.");   // clients always mask
            if (n == 126) n = number(in, 2); else if (n == 127) n = number(in, 8);
            if (n < 0 || n + message.size() > max || op >= 8 && n > 125) return error("too_large", "That change is too large for live editing.");
            byte[] mask = in.readNBytes(4), data = in.readNBytes((int) n);
            if (data.length < n || mask.length < 4) return null;
            for (int i = 0; i < data.length; i++) data[i] ^= mask[i & 3];
            if (op == 8) { peer.post(GOODBYE); return null; }
            if (op == 9) { peer.post(frame(10, data)); continue; }
            if (op == 10) continue;
            if (op == 1 ? inText : op != 0 || !inText) return error("bad_message", "Text messages only.");
            message.write(data);
            inText = (b0 & 128) == 0;
            if (inText) continue;
            if (System.currentTimeMillis() - window > 10_000) { window = System.currentTimeMillis(); count = 0; }
            if (++count > MESSAGES_PER_TEN_SECONDS) return error("too_fast", "Too many changes at once.");
            JsonObject problem;
            try { problem = handle(peer, JsonParser.parseString(message.toString(StandardCharsets.UTF_8)).getAsJsonObject()); }
            catch (RuntimeException e) { problem = error("bad_message", "Not a message."); }
            if (problem != null) return problem;
            message.reset();
        }
    }

    private static long number(InputStream in, int bytes) throws IOException {
        long n = 0;
        for (byte b : in.readNBytes(bytes)) n = n << 8 | b & 255;
        return n;
    }

    private void heartbeat() {
        JsonObject ping = new JsonObject();
        ping.addProperty("t", "ping");
        byte[] hello = text(ping), check = frame(9, new byte[0]);
        while (!server.isClosed()) {
            try { Thread.sleep(20_000); } catch (InterruptedException e) { return; }
            synchronized (peers) { broadcast(hello); broadcast(check); }
        }
    }

    // ---- the room: the same rules as the Drive server's LiveHub. Guarded by `peers` ------------------------------

    private void enter(Peer peer) {
        peers.add(peer);
        JsonObject w = new JsonObject();
        w.addProperty("t", "welcome");
        w.addProperty("you", peer.id);
        w.addProperty("canEdit", peer.person.canEdit);
        peer.post(w);
        if (seeded) sendState(peer);
        else if (peer.person.host) {   // the room starts from the host's project, nobody else's
            JsonObject seed = new JsonObject();
            seed.addProperty("t", "seed");
            peer.post(seed);
        }
        for (Peer p : peers) if (p != peer && p.here != null) peer.post(JsonParser.parseString(p.here).getAsJsonObject());
        broadcast(text(peersMessage()));
    }

    private void sendState(Peer peer) {
        peer.hasState = true;
        JsonObject all = new JsonObject(), m = new JsonObject();
        doc.forEach(all::add);
        m.addProperty("t", "state");
        m.addProperty("seq", seq);
        m.add("state", all);
        peer.post(m);
    }

    private void broadcast(byte[] frame) { for (Peer p : peers) p.post(frame); }

    private JsonObject peersMessage() {
        JsonArray a = new JsonArray();
        for (Peer p : peers) {
            JsonObject o = new JsonObject();
            o.addProperty("id", p.id);
            o.addProperty("user", p.person.id);
            o.addProperty("name", p.person.name);
            o.addProperty("canEdit", p.person.canEdit);
            o.addProperty("host", p.person.host);
            a.add(o);
        }
        JsonObject m = new JsonObject();
        m.addProperty("t", "peers");
        m.add("peers", a);
        return m;
    }

    private static boolean validKey(String k) {
        return k.length() > 2 && k.length() <= 512 && k.charAt(1) == '/' && "ctsm".indexOf(k.charAt(0)) >= 0 && k.charAt(2) != '/' && k.chars().noneMatch(Character::isISOControl);
    }

    private static long size(Map<String, JsonElement> set) {
        long n = 0;
        for (Map.Entry<String, JsonElement> e : set.entrySet()) n += e.getKey().length() + e.getValue().toString().length();
        return n;
    }

    private JsonObject handle(Peer peer, JsonObject m) {
        String type = m.get("t").getAsString();
        if (type.equals("here")) {
            JsonObject o = new JsonObject();
            o.addProperty("t", "here");
            o.addProperty("from", peer.id);
            double at = m.has("playhead") ? m.get("playhead").getAsDouble() : 0;
            o.addProperty("playhead", Double.isFinite(at) ? Math.round(at * 1000) / 1000.0 : 0);
            JsonArray sel = new JsonArray();
            if (m.has("sel")) for (JsonElement e : m.getAsJsonArray("sel")) if (sel.size() < 50 && e.getAsString().length() <= 64) sel.add(e.getAsString());
            o.add("sel", sel);
            byte[] f = text(o);
            synchronized (peers) {
                peer.here = o.toString();
                for (Peer p : peers) if (p != peer) p.post(f);
            }
            return null;
        }
        if (!type.equals("op") && !type.equals("seed")) return null;   // a newer client: ignore what we do not know
        TreeMap<String, JsonElement> set = new TreeMap<>();
        for (Map.Entry<String, JsonElement> e : m.getAsJsonObject("set").entrySet()) {
            if (!validKey(e.getKey())) return error("bad_key", "That change has a key that is not allowed.");
            set.put(e.getKey(), e.getValue());
        }
        long size = size(set);
        synchronized (peers) {
            if (!peer.person.canEdit) return error("read_only", "You can watch this project but not change it.");
            boolean seed = type.equals("seed");
            if (seed ? seeded || !peer.person.host : !peer.hasState) return null;
            if (chars + size > MAX_ROOM_CHARS) chars = size(doc);   // an upper bound until now: replaced values were counted too
            if (chars + size > MAX_ROOM_CHARS || doc.size() + set.size() > MAX_KEYS) return error("too_large", "This project is too large for live editing.");
            LiveDoc.apply(doc, set);
            chars += size;
            if (seed) {
                seeded = true;
                for (Peer p : peers) if (!p.hasState) sendState(p);
                return null;
            }
            JsonObject o = new JsonObject();
            o.addProperty("t", "op");
            o.addProperty("seq", ++seq);
            o.addProperty("from", peer.id);
            o.addProperty("n", m.has("n") ? m.get("n").getAsLong() : 0);
            o.add("set", m.getAsJsonObject("set"));
            broadcast(text(o));
        }
        return null;
    }

    private static JsonObject error(String code, String message) {
        JsonObject o = new JsonObject();
        o.addProperty("t", "error");
        o.addProperty("code", code);
        o.addProperty("message", message);
        return o;
    }

    private static void quietClose(Socket s) { try { s.close(); } catch (IOException ignored) { /* gone */ } }
}
