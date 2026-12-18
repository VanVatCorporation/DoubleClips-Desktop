package com.vanvatcorporation.doubleclips.live;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.drive.DoubleClipsDrive;
import com.vanvatcorporation.doubleclips.drive.DriveNode;
import com.vanvatcorporation.doubleclips.drive.OpenEditzClient;
import com.vanvatcorporation.doubleclips.history.Command;
import com.vanvatcorporation.doubleclips.history.HistoryManager;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.mcp.McpEditor;
import com.vanvatcorporation.doubleclips.vcs.DriveRemote;
import com.vanvatcorporation.doubleclips.vcs.LiveDoc;
import com.vanvatcorporation.doubleclips.vcs.ProjectSync;
import com.vanvatcorporation.doubleclips.vcs.Snap;
import com.vanvatcorporation.doubleclips.vcs.Vcs;
import com.vanvatcorporation.doubleclips.vcs.VcsAuthor;
import com.vanvatcorporation.doubleclips.vcs.VcsRemote;
import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Platform;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringProperty;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.collections.ObservableList;
import javafx.util.Duration;

import java.io.File;
import java.io.IOException;
import java.net.http.WebSocket;
import java.net.http.WebSocketHandshakeException;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.WeakHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Editing one project together with other people, live. Everything here is on the JavaFX thread except the network.
 *
 * <p>How it works: the project is a flat map ({@link LiveDoc}). After every save the timeline is compared with how it was; the difference is
 * sent as one change. So no feature needs to know about live editing: dragging, undo, an AI's edit, a restored version all travel the same
 * way. The server puts everybody's changes in one order and sends them to all; {@link #confirmed} is that shared map. What is on screen is
 * always {@code confirmed} plus {@link #pending} (my changes the server has not confirmed yet), so my own edits never jump back.
 *
 * <p>Undo takes back MY change only: while live, an undo step is the reverse of the fields it changed, not the old object.
 *
 * <p>The connection may drop: changes made meanwhile wait in {@code pending} and are sent when it is back.
 */
public final class LiveSession {
    public enum State { OFF, SYNCING, CONNECTING, LIVE, RECONNECTING }

    public record Person(String id, String name, boolean canEdit, boolean me) {}

    private static final int MAX_CHANGE_CHARS = 600_000;                    // the server refuses messages over 1 MB
    private static final long MAX_AUTO_MEDIA = 200L * 1024 * 1024;
    private static final long SILENCE_MILLIS = 60_000;                      // the server speaks at least every 20 s

    private static final Map<McpEditor, LiveSession> SESSIONS = new WeakHashMap<>();

    public static LiveSession of(McpEditor editor) { return SESSIONS.computeIfAbsent(editor, e -> new LiveSession(e, DoubleClipsDrive.openEditz)); }

    private final java.lang.ref.WeakReference<McpEditor> editorRef;
    private final OpenEditzClient drive;
    private final Vcs vcs;

    private final ReadOnlyObjectWrapper<State> state = new ReadOnlyObjectWrapper<>(State.OFF);
    private final ReadOnlyStringWrapper message = new ReadOnlyStringWrapper("");
    private final ObservableList<Person> people = FXCollections.observableArrayList();
    private final Set<String> metNames = new LinkedHashSet<>();

    /** The shared map, as the server has it. */
    private TreeMap<String, JsonElement> confirmed = new TreeMap<>();
    /** My changes the server has not confirmed, by number, oldest first. */
    private final TreeMap<Long, TreeMap<String, JsonElement>> pending = new TreeMap<>();
    /** The live timeline as it was when last looked at. */
    private TreeMap<String, JsonElement> shadow = new TreeMap<>();
    /** confirmed + pending, as last put into the timeline. */
    private TreeMap<String, JsonElement> shown = new TreeMap<>();
    private long nextNumber = 1;

    private boolean canEdit = true, needApply, needCapture, applying;
    private String folderId, myId;
    private VcsRemote remote;
    private ExecutorService worker;

    private WebSocket socket;
    private CompletableFuture<?> sendTail = CompletableFuture.completedFuture(null);
    /** Counts connections: whatever an older one still says is ignored. */
    private int generation;
    private boolean ready;
    private int retries;
    private long lastHeard;
    private String lastHere = "";
    private final Set<String> mediaBusy = new HashSet<>();
    private final Timeline tick = new Timeline(new KeyFrame(Duration.millis(500), e -> onTick()));

    public LiveSession(McpEditor editor, OpenEditzClient drive) {
        this.editorRef = new java.lang.ref.WeakReference<>(editor);
        this.drive = drive;
        this.vcs = new Vcs(new File(editor.mcpProjectPath()));
        tick.setCycleCount(Timeline.INDEFINITE);
        editor.mcpOnSaved(this::localChanged);
    }

    public ReadOnlyObjectProperty<State> stateProperty() { return state.getReadOnlyProperty(); }
    public State state() { return state.get(); }
    public boolean isOn() { return state.get() != State.OFF; }
    public ReadOnlyStringProperty messageProperty() { return message.getReadOnlyProperty(); }
    public ObservableList<Person> people() { return people; }
    public boolean canEdit() { return canEdit; }
    /** Nothing of mine is waiting and I see everything the others did. */
    public boolean isSettled() { return state.get() == State.LIVE && ready && pending.isEmpty() && !needApply && !needCapture; }
    /** The shared map (for tests). */
    public Map<String, JsonElement> sharedState() { return new TreeMap<>(confirmed); }

    private McpEditor editor() { return editorRef.get(); }

    // ---- start / leave ---------------------------------------------------------------------------------

    /** Brings the project and its Drive copy to the same version (uploading it the first time), then joins the live room of its folder. */
    public void start() {
        McpEditor e = editor();
        if (e == null || state.get() != State.OFF) return;
        state.set(State.SYNCING);
        message.set(I18n.t("Syncing with your Drive..."));
        int g = ++generation;
        worker = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "live-media"); t.setDaemon(true); return t; });
        DriveRemote files = ProjectSync.remote(drive, vcs.store(), e.mcpProjectTitle());
        remote = new VcsRemote(vcs, files);
        ExecutorService w = worker;
        VcsRemote r = remote;
        w.execute(() -> {
            try {
                DriveNode folder = files.projectFolder();
                boolean edit = ProjectSync.canEdit(folder);
                Map<String, JsonElement> mine = ProjectSync.syncBoth(e, vcs, r, edit, this::say);
                ProjectSync.link(vcs.store(), folder);
                Platform.runLater(() -> { if (g == generation) begin(folder.id, edit, mine); });
            } catch (IOException | RuntimeException ex) {
                Platform.runLater(() -> { if (g == generation) stop(friendly(ex)); });
            }
        });
    }

    private void begin(String folder, boolean edit, Map<String, JsonElement> mine) {
        McpEditor e = editor();
        if (e == null) return;
        folderId = folder;
        canEdit = edit;
        confirmed = new TreeMap<>();
        pending.clear();
        shadow = flat(e);
        shown = new TreeMap<>(shadow);
        if (edit && !mine.isEmpty()) pending.put(nextNumber++, new TreeMap<>(mine));   // what I did while away, for a room that is already running
        retries = 0;
        e.mcpHistory().clear();            // older undo steps hold objects that others may replace
        e.mcpHistory().setJournal(journal);
        state.set(State.CONNECTING);
        message.set(I18n.t("Connecting..."));
        tick.play();
        connect();
    }

    /** Leaves the room; the result is saved as a version and uploaded, so the next person starts from it. */
    public void leave() { leave(I18n.t("You left the live session."), true); }

    /** The editor is closing. */
    public void editorClosing() { if (isOn()) leave("", false); }

    private void leave(String why, boolean editorStays) {
        McpEditor e = editor();
        if (e == null || state.get() == State.OFF) return;
        boolean wasLive = state.get() == State.LIVE || state.get() == State.RECONNECTING;
        if (wasLive) capture();
        boolean upload = wasLive && canEdit;
        VcsRemote r = remote;
        ExecutorService w = worker;
        Set<String> with = new LinkedHashSet<>(metNames);
        // What is still waiting goes out before the goodbye.
        CompletableFuture<?> sent = sendTail;
        WebSocket s = socket;
        socket = null;
        if (s != null) sent.whenComplete((v, x) -> s.sendClose(WebSocket.NORMAL_CLOSURE, "bye").exceptionally(y -> null));
        stop(why);
        if (!wasLive) return;
        vcs.ensureInit(e.mcpTimeline(), e.mcpVideoSettings(), VcsAuthor.current());
        vcs.commit(e.mcpTimeline(), e.mcpVideoSettings(), with.isEmpty() ? "Live session" : "Live session with " + String.join(", ", with), VcsAuthor.current(), null);
        if (!upload) return;
        Map<String, File> media = ProjectSync.mediaFiles(e.mcpProjectPath(), e.mcpTimeline());
        media.values().removeIf(f -> f.length() > MAX_AUTO_MEDIA);
        Thread t = new Thread(() -> {
            try {
                w.awaitTermination(60, java.util.concurrent.TimeUnit.SECONDS);   // a media transfer may still be running on the same remote
                if (editorStays) ProjectSync.syncBoth(e, vcs, r, true, null);
                else r.push(media, null);
            } catch (IOException | RuntimeException ex) {
                // Nothing is lost: the version is saved here and goes up with the next upload.
                if (editorStays) Platform.runLater(() -> { if (state.get() == State.OFF) message.set(I18n.t("Saved here, but not uploaded:") + " " + friendly(ex)); });
            } catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
        }, "live-leave");
        t.setDaemon(true);
        t.start();
    }

    private void stop(String why) {
        generation++;
        tick.stop();
        if (socket != null) { socket.abort(); socket = null; }
        if (worker != null) { worker.shutdown(); worker = null; }
        McpEditor e = editor();
        if (e != null && e.mcpHistory().journal() == journal) { e.mcpHistory().setJournal(null); e.mcpHistory().clear(); }
        undoSets.clear();
        pending.clear();
        unreadable.clear();
        mediaBusy.clear();
        metNames.clear();
        people.clear();
        ready = needApply = needCapture = false;
        lastHere = "";
        state.set(State.OFF);
        message.set(why);
    }

    private void say(String text) { Platform.runLater(() -> { if (state.get() == State.SYNCING) message.set(text); }); }

    private static String friendly(Throwable ex) {
        if (ex instanceof java.net.ConnectException || ex instanceof java.net.http.HttpTimeoutException) return I18n.t("Could not reach your Drive.");
        String m = ex.getMessage();
        return m == null || m.isEmpty() ? ex.getClass().getSimpleName() : m;
    }

    // ---- connection ------------------------------------------------------------------------------------

    private void connect() {
        int g = ++generation;
        ready = false;
        sendTail = CompletableFuture.completedFuture(null);
        lastHeard = System.currentTimeMillis();
        drive.drive().live(folderId, new Ears(g)).whenComplete((ws, ex) -> Platform.runLater(() -> {
            if (g != generation) { if (ws != null) ws.abort(); return; }
            if (ex == null) { socket = ws; return; }
            Throwable cause = ex;
            while (cause.getCause() != null && !(cause instanceof WebSocketHandshakeException)) cause = cause.getCause();
            int code = cause instanceof WebSocketHandshakeException h && h.getResponse() != null ? h.getResponse().statusCode() : 0;
            if (code == 401) stop(I18n.t("Your session expired. Please sign in again."));
            else if (code == 403 || code == 404) stop(I18n.t("Live editing is not available: the project is not shared with you, or the server does not support it yet."));
            else retry();
        }));
    }

    /** Waits a little longer each time, up to half a minute. */
    private void retry() {
        int g = ++generation;
        if (socket != null) { socket.abort(); socket = null; }
        ready = false;
        people.clear();
        state.set(State.RECONNECTING);
        message.set(I18n.t("Connection lost. You can keep editing; your changes are sent when it is back."));
        long wait = Math.min(30_000, 1000L << Math.min(retries++, 5)) + (long) (Math.random() * 500);
        javafx.animation.PauseTransition p = new javafx.animation.PauseTransition(Duration.millis(wait));
        p.setOnFinished(x -> { if (g == generation) connect(); });
        p.play();
    }

    private final class Ears implements WebSocket.Listener {
        private final int g;
        private final StringBuilder text = new StringBuilder();
        Ears(int g) { this.g = g; }
        @Override public CompletionStage<?> onText(WebSocket ws, CharSequence data, boolean last) {
            text.append(data);
            if (last) {
                String whole = text.toString();
                text.setLength(0);
                try {
                    JsonObject m = JsonParser.parseString(whole).getAsJsonObject();
                    Platform.runLater(() -> { if (g == generation) { if (socket == null) socket = ws; heard(m); } });
                } catch (RuntimeException e) { ws.abort(); gone(); }
            }
            ws.request(1);
            return null;
        }
        @Override public CompletionStage<?> onClose(WebSocket ws, int code, String reason) { gone(); return null; }
        @Override public void onError(WebSocket ws, Throwable error) { gone(); }
        private void gone() { Platform.runLater(() -> { if (g == generation) retry(); }); }
    }

    private void heard(JsonObject m) {
        lastHeard = System.currentTimeMillis();
        switch (m.get("t").getAsString()) {
            case "welcome" -> { myId = m.get("you").getAsString(); setCanEdit(m.get("canEdit").getAsBoolean()); if (state.get() != State.LIVE) message.set(I18n.t("Waiting for someone who can edit to join...")); }
            case "role" -> setCanEdit(m.get("canEdit").getAsBoolean());
            case "seed" -> seed();
            case "state" -> gotState(m.getAsJsonObject("state"));
            case "op" -> gotChange(m);
            case "peers" -> gotPeople(m.getAsJsonArray("peers"));
            case "error" -> {
                String code = m.get("code").getAsString(), text = m.get("message").getAsString();
                if (code.equals("too_fast")) retry();
                else leave(I18n.t(text), true);
            }
            default -> { }
        }
    }

    private void setCanEdit(boolean edit) {
        if (canEdit && !edit) pending.clear();
        canEdit = edit;
        needApply = true;
        Platform.runLater(this::applyIfNeeded);
    }

    /** The room is empty: it starts from my project. */
    private void seed() {
        capture();
        TreeMap<String, JsonElement> all = new TreeMap<>(confirmed);
        all.keySet().removeIf(k -> !k.startsWith("m/"));
        all.putAll(shadow);
        pending.clear();
        JsonObject o = new JsonObject();
        o.addProperty("t", "seed");
        o.add("set", toJson(all));
        send(o);
        ready = true;   // what I change from here on comes after it
    }

    private void gotState(JsonObject all) {
        confirmed = new TreeMap<>();
        for (String k : all.keySet()) confirmed.put(k, all.get(k));
        retries = 0;
        state.set(State.LIVE);
        message.set(canEdit ? "" : I18n.t("You can watch this project but not change it."));
        if (!ready) {
            ready = true;
            if (canEdit) pending.forEach(this::sendChange);   // made before joining, or while the connection was down
        }
        needApply = true;
        applyIfNeeded();
        shareMedia();
    }

    private void gotChange(JsonObject m) {
        TreeMap<String, JsonElement> set = new TreeMap<>();
        JsonObject s = m.getAsJsonObject("set");
        for (String k : s.keySet()) set.put(k, s.get(k));
        LiveDoc.apply(confirmed, set);
        if (m.get("from").getAsString().equals(myId)) pending.remove(m.get("n").getAsLong());
        if (!needApply) { needApply = true; Platform.runLater(this::applyIfNeeded); }   // several changes that arrive together are drawn once
    }

    private void gotPeople(JsonArray list) {
        java.util.ArrayList<Person> now = new java.util.ArrayList<>();
        for (JsonElement e : list) {
            JsonObject p = e.getAsJsonObject();
            boolean me = p.get("id").getAsString().equals(myId);
            now.add(new Person(p.get("id").getAsString(), "@" + p.get("name").getAsString(), p.get("canEdit").getAsBoolean(), me));
            if (!me) metNames.add("@" + p.get("name").getAsString());
        }
        people.setAll(now);
    }

    private void onTick() {
        McpEditor e = editor();
        if (e == null) { stop(""); return; }
        if (socket != null && System.currentTimeMillis() - lastHeard > SILENCE_MILLIS) { retry(); return; }
        if (needCapture || needApply) applyIfNeeded();
        if (state.get() != State.LIVE || people.size() < 2) return;
        JsonObject here = new JsonObject();
        here.addProperty("t", "here");
        here.addProperty("playhead", e.mcpPlayhead());
        JsonArray sel = new JsonArray();
        for (Clip c : e.mcpSelectedClips()) if (c.uid != null && sel.size() < 50) sel.add(c.uid);
        here.add("sel", sel);
        String text = here.toString();
        if (!text.equals(lastHere)) { lastHere = text; send(here); }
    }

    private void send(JsonObject o) {
        WebSocket ws = socket;
        if (ws == null) return;
        String text = o.toString();
        sendTail = sendTail.thenCompose(v -> ws.sendText(text, true));   // a failed send ends in onError / onClose
    }

    private static JsonObject toJson(Map<String, JsonElement> set) {
        JsonObject o = new JsonObject();
        set.forEach(o::add);
        return o;
    }

    private void sendChange(long number, Map<String, JsonElement> set) {
        JsonObject o = new JsonObject();
        o.addProperty("t", "op");
        o.addProperty("n", number);
        o.add("set", toJson(set));
        send(o);
    }

    // ---- my changes ------------------------------------------------------------------------------------

    private static TreeMap<String, JsonElement> flat(McpEditor e) { return LiveDoc.flatten(Snap.of(e.mcpTimeline(), e.mcpVideoSettings())); }

    /** The editor saved: something may have changed. */
    private void localChanged() {
        if (applying || (state.get() != State.LIVE && state.get() != State.RECONNECTING && state.get() != State.CONNECTING)) return;
        capture();
    }

    private record Change(TreeMap<String, JsonElement> forward, TreeMap<String, JsonElement> back) {}

    /** Compares the timeline with how it was and queues the difference; null when nothing changed. */
    private Change capture() {
        McpEditor e = editor();
        if (e == null) return null;
        if (e.mcpGestureRunning()) { needCapture = true; return null; }   // half a drag is not a change
        needCapture = false;
        TreeMap<String, JsonElement> now = flat(e);
        TreeMap<String, JsonElement> set = LiveDoc.diff(shadow, now);
        if (set.isEmpty()) return null;
        if (!canEdit) {                    // only watching: put it back
            shadow = now;
            shown = now;
            needApply = true;
            Platform.runLater(this::applyIfNeeded);
            return null;
        }
        Change change = new Change(set, LiveDoc.diff(now, shadow));
        shadow = now;
        LiveDoc.apply(shown, set);
        queue(set);
        shareMedia();
        return change;
    }

    private void queue(TreeMap<String, JsonElement> set) {
        TreeMap<String, JsonElement> part = new TreeMap<>();
        long chars = 0;
        for (Map.Entry<String, JsonElement> k : set.entrySet()) {   // sorted, so a clip's own key is sent before its fields
            long size = k.getKey().length() + k.getValue().toString().length() + 8L;
            if (chars + size > MAX_CHANGE_CHARS && !part.isEmpty()) { queuePart(part); part = new TreeMap<>(); chars = 0; }
            part.put(k.getKey(), k.getValue());
            chars += size;
        }
        if (!part.isEmpty()) queuePart(part);
    }

    private void queuePart(TreeMap<String, JsonElement> part) {
        long n = nextNumber++;
        pending.put(n, part);
        if (ready) sendChange(n, part);
    }

    // ---- everybody's changes ---------------------------------------------------------------------------

    private void applyIfNeeded() {
        McpEditor e = editor();
        if (e == null || !isOn() || e.mcpGestureRunning()) return;   // the tick comes back to it when the mouse is released
        if (needCapture || needApply) capture();
        if (!needApply || state.get() == State.CONNECTING) return;
        needApply = false;
        TreeMap<String, JsonElement> target = new TreeMap<>(confirmed);
        for (TreeMap<String, JsonElement> mine : pending.values()) LiveDoc.apply(target, mine);
        if (confirmed.isEmpty()) return;                              // nothing known yet
        put(e, target);
        fetchMedia();
    }

    /** Clips this app cannot read (made by a newer version, or nonsense), by id. */
    private final Set<String> unreadable = new HashSet<>();

    /**
     * A clip that cannot be read must not break the session, and must not look deleted either (the next saved version would delete it for
     * everybody): the last state this computer could read stays, and a clip that was never readable is left out here only.
     */
    private void keepReadable(McpEditor e, Snap next, Set<String> touched) {
        Map<String, Snap.ClipSnap> now = null;
        for (Snap.TrackSnap t : next.tracks) {
            for (java.util.ListIterator<Snap.ClipSnap> it = t.clips.listIterator(); it.hasNext(); ) {
                Snap.ClipSnap c = it.next();
                if (!touched.contains(c.uid) && !unreadable.contains(c.uid)) continue;
                if (c.isReadable()) { unreadable.remove(c.uid); continue; }
                unreadable.add(c.uid);
                if (now == null) now = Snap.of(e.mcpTimeline(), e.mcpVideoSettings()).clipsById();
                if (now.containsKey(c.uid)) it.set(now.get(c.uid)); else it.remove();
            }
        }
    }

    /** Makes the timeline show {@code target}; only what differs is touched. */
    private void put(McpEditor e, TreeMap<String, JsonElement> target) {
        TreeMap<String, JsonElement> was = new TreeMap<>(shown), will = new TreeMap<>(target);
        was.keySet().removeIf(k -> k.startsWith("m/"));
        will.keySet().removeIf(k -> k.startsWith("m/"));
        shown = target;
        Map<String, JsonElement> changed = LiveDoc.diff(was, will);
        if (changed.isEmpty()) return;
        applying = true;
        try {
            Snap next = LiveDoc.build(target);
            Set<String> touched = LiveDoc.clipsOf(changed);
            keepReadable(e, next, touched);
            next.applyTo(e.mcpTimeline(), e.mcpVideoSettings());
            e.mcpLiveApplied(touched);
        } finally {
            applying = false;
            shadow = flat(e);
        }
    }

    // ---- undo: only what I did ---------------------------------------------------------------------------

    private final Map<Command, Change> undoSets = new IdentityHashMap<>();

    private final HistoryManager.Journal journal = new HistoryManager.Journal() {
        @Override public void done(Command command) {
            Change c = capture();
            if (c != null) undoSets.put(command, c);
        }
        @Override public boolean undo(Command command) { return replay(command, true); }
        @Override public boolean redo(Command command) { return replay(command, false); }
    };

    private boolean replay(Command command, boolean back) {
        McpEditor e = editor();
        Change c = undoSets.get(command);
        if (e == null || c == null) return false;
        capture();
        TreeMap<String, JsonElement> target = new TreeMap<>(shown);
        TreeMap<String, JsonElement> set = back ? c.back() : c.forward();
        LiveDoc.apply(target, set);
        TreeMap<String, JsonElement> before = shown;
        put(e, target);
        TreeMap<String, JsonElement> sent = LiveDoc.diff(before, target);
        if (!sent.isEmpty()) queue(sent);
        return true;
    }

    // ---- media -------------------------------------------------------------------------------------------

    /** Files the project uses that the others cannot get yet go to the project's folder in the Drive, one after the other. */
    private void shareMedia() {
        McpEditor e = editor();
        if (e == null || !ready || !canEdit || worker == null) return;
        VcsRemote r = remote;
        for (Map.Entry<String, File> f : ProjectSync.mediaFiles(e.mcpProjectPath(), e.mcpTimeline()).entrySet()) {
            String key = "m/" + f.getKey();
            if (confirmed.containsKey(key) || key.length() > 500 || !mediaBusy.add(key)) continue;
            if (f.getValue().length() > MAX_AUTO_MEDIA) {
                message.set(I18n.t("%s is larger than 200 MB, so it is not sent by itself. Use Upload in Versions.").replace("%s", f.getKey()));
                continue;
            }
            worker.execute(() -> {
                try {
                    JsonObject entry = r.uploadMedia(f.getValue(), null);
                    Platform.runLater(() -> {
                        if (!isOn() || !canEdit) return;
                        TreeMap<String, JsonElement> set = new TreeMap<>();
                        set.put(key, entry);
                        LiveDoc.apply(shown, set);
                        queue(set);
                    });
                } catch (IOException | RuntimeException ex) {
                    Platform.runLater(() -> { if (isOn()) message.set(f.getKey() + ": " + friendly(ex)); });
                }
            });
        }
    }

    /** Files the others added that this computer lacks. */
    private void fetchMedia() {
        McpEditor e = editor();
        if (e == null || worker == null) return;
        VcsRemote r = remote;
        ProjectSync.mediaTargets(e.mcpProjectPath(), e.mcpTimeline()).forEach((name, dest) -> {
            JsonElement entry = shown.get("m/" + name);
            if (entry == null || !entry.isJsonObject() || !mediaBusy.add("get " + name + entry)) return;
            JsonObject copy = entry.getAsJsonObject().deepCopy();
            worker.execute(() -> {
                try {
                    r.downloadMedia(copy, dest, null);
                    Platform.runLater(() -> {
                        McpEditor ed = editor();
                        if (ed != null && isOn()) ed.mcpRefresh();
                    });
                } catch (IOException | RuntimeException ex) {
                    Platform.runLater(() -> { if (isOn()) message.set(name + ": " + friendly(ex)); });
                }
            });
        });
    }

    /** The names of the others in the room. */
    public List<String> others() { return people.stream().filter(p -> !p.me()).map(Person::name).distinct().toList(); }
}
