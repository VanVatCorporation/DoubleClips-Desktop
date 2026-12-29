package com.vanvatcorporation.doubleclips.vcs;


import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Push and pull between a project's history and a {@link RemoteStorage}.
 *
 * <p>Remote layout (plain files): {@code vsc.json} (the index: branch tips, the packs, the media map), {@code packs/<name>.json} (one per push:
 * the commits and objects that were new, each stored as its canonical text so it can be hash-checked on arrival) and
 * {@code media/<hash16>-<file name>} (a media file, named after its content so the same file is never uploaded twice).
 *
 * <p>Nothing here trusts the remote: every object is verified against its hash before it enters the local store, only JSON
 * versions are read (no archive is ever unpacked), and media are only ever copied byte for byte after their hash is checked.
 * A push is a conditional write of {@code vsc.json}: if somebody pushed in between it is refused and nothing is lost.
 */
public final class VcsRemote {
    public static final String INDEX = "vsc.json";
    public static final int FORMAT = 1;
    private static final long MAX_PACK_BYTES = 64L * 1024 * 1024;

    /** The remote's branch moved ahead of what you have, so a push would drop their work. Pull first. */
    public static final class RemoteAheadException extends IOException {
        public RemoteAheadException(String message) { super(message); }
    }

    public static final class Status {
        public boolean remoteHasData;
        public String branch;
        public String localTip, remoteTip;
        public int ahead, behind;
        public final List<String> remoteBranches = new ArrayList<>();
        /** What the working timeline changed against the remote's version of this branch. */
        public final List<Diff.Change> workingChanges = new ArrayList<>();
        public String summary() {
            if (!remoteHasData) return I18n.t("Nothing uploaded yet.");
            if (remoteTip == null) return I18n.t("This branch is not on the remote yet.");
            if (ahead == 0 && behind == 0) return I18n.t("Up to date with the remote.");
            if (behind == 0) return I18n.f(ahead == 1 ? "%s version to upload." : "%s versions to upload.", ahead);
            if (ahead == 0) return I18n.f(behind == 1 ? "%s new version on the remote." : "%s new versions on the remote.", behind);
            return I18n.f("%s to upload, %s new on the remote: pull, then push.", ahead, behind);
        }
    }

    private final Vcs vcs;
    private final VcsStore store;
    private final RemoteStorage remote;

    public VcsRemote(Vcs vcs, RemoteStorage remote) {
        this.vcs = vcs;
        this.store = vcs.store();
        this.remote = remote;
    }

    // ---- index ---------------------------------------------------------------------------------------

    private static final class Index {
        JsonObject json = new JsonObject();
        /** Hash of vsc.json as it is on the remote, or null when there is none. */
        String sha;
        JsonObject branches() { return obj("branches"); }
        JsonArray packs() { if (!json.has("packs")) json.add("packs", new JsonArray()); return json.getAsJsonArray("packs"); }
        JsonObject media() { return obj("media"); }
        private JsonObject obj(String k) { if (!json.has(k) || !json.get(k).isJsonObject()) json.add(k, new JsonObject()); return json.getAsJsonObject(k); }
    }

    private Index readIndex() throws IOException {
        Index idx = new Index();
        for (RemoteStorage.Entry e : remote.list("")) {
            if (e.name.equals(INDEX)) {
                byte[] data = remote.read(INDEX);
                idx.sha = Canon.sha256(data);
                try {
                    idx.json = JsonParser.parseString(new String(data, StandardCharsets.UTF_8)).getAsJsonObject();
                } catch (RuntimeException ex) {
                    throw new IOException(I18n.f("The remote's %s is not readable.", INDEX));
                }
                if (idx.json.has("format") && idx.json.get("format").getAsInt() > FORMAT) {
                    throw new IOException(I18n.t("The remote was made by a newer version of the app. Update the app to use it."));
                }
            }
        }
        return idx;
    }

    // ---- fetch ---------------------------------------------------------------------------------------

    /**
     * Downloads what the remote has that this computer does not (verified), and records the remote's branch tips. Blocks on the network.
     * With a null {@code timeline} it never looks at the live project, so it can run on any thread ({@link #compareWorking} fills that in).
     */
    public Status fetch(Timeline timeline, VideoSettings settings, Consumer<String> progress) throws IOException {
        say(progress, "Checking the remote...");
        Index idx = readIndex();
        JsonObject info = store.remoteInfo();
        Set<String> imported = new HashSet<>();
        if (info.has("importedPacks")) for (JsonElement p : info.getAsJsonArray("importedPacks")) imported.add(p.getAsString());
        for (JsonElement pe : idx.packs()) {
            String pack = pe.getAsString();
            if (imported.contains(pack)) continue;
            say(progress, "Downloading " + pack + "...");
            importPack(pack);
            imported.add(pack);
        }
        for (Map.Entry<String, JsonElement> b : idx.branches().entrySet()) {
            String tip = b.getValue().getAsString();
            if (!store.has(tip)) throw new IOException(I18n.f("The remote's branch \"%s\" points at a version that is missing from its packs.", b.getKey()));
            store.setRemoteTip(b.getKey(), tip);
        }
        JsonArray done = new JsonArray();
        imported.forEach(done::add);
        info.add("importedPacks", done);
        if (idx.sha != null) info.addProperty("indexSha", idx.sha); else info.remove("indexSha");
        store.setRemoteInfo(info);
        return status(idx, timeline, settings);
    }

    /** The status from what was last fetched (no network). */
    public Status localStatus(Timeline timeline, VideoSettings settings) {
        Status s = new Status();
        s.branch = store.head();
        s.localTip = store.tip(s.branch);
        s.remoteTip = store.remoteTip(s.branch);
        s.remoteHasData = !store.remoteBranches().isEmpty();
        s.remoteBranches.addAll(store.remoteBranches());
        fill(s, timeline, settings);
        return s;
    }

    private Status status(Index idx, Timeline timeline, VideoSettings settings) {
        Status s = new Status();
        s.branch = store.head();
        s.localTip = store.tip(s.branch);
        s.remoteHasData = idx.sha != null;
        for (String b : idx.branches().keySet()) s.remoteBranches.add(b);
        s.remoteTip = idx.branches().has(s.branch) ? idx.branches().get(s.branch).getAsString() : null;
        fill(s, timeline, settings);
        return s;
    }

    /** Fills in what the live timeline changed against the remote's version. No network; call it on the thread that owns the timeline. */
    public void compareWorking(Status s, Timeline timeline, VideoSettings settings) {
        s.workingChanges.clear();
        if (s.remoteTip == null || !store.has(s.remoteTip)) return;
        s.workingChanges.addAll(Diff.between(store.snap(store.commit(s.remoteTip)), Snap.of(timeline, settings)));
    }

    private void fill(Status s, Timeline timeline, VideoSettings settings) {
        if (s.localTip != null && s.remoteTip != null && store.has(s.remoteTip)) {
            s.ahead = count(s.localTip, s.remoteTip);
            s.behind = count(s.remoteTip, s.localTip);
        } else if (s.localTip != null && s.remoteTip == null) {
            s.ahead = count(s.localTip, null);
        }
        if (timeline != null) compareWorking(s, timeline, settings);
    }

    /** How many commits are reachable from {@code from} but not from {@code notFrom}. */
    private int count(String from, String notFrom) {
        Set<String> exclude = notFrom == null ? new HashSet<>() : closure(notFrom);
        return (int) closure(from).stream().filter(c -> !exclude.contains(c)).count();
    }

    private Set<String> closure(String tip) {
        Set<String> seen = new LinkedHashSet<>();
        List<String> stack = new ArrayList<>();
        stack.add(tip);
        while (!stack.isEmpty()) {
            String c = stack.remove(stack.size() - 1);
            if (!seen.add(c) || !store.has(c)) continue;
            stack.addAll(store.commit(c).parents);
        }
        return seen;
    }

    // ---- push ----------------------------------------------------------------------------------------

    public static final class PushResult {
        public int commitsUploaded, mediaUploaded;
        public boolean nothingToDo;
    }

    /**
     * Uploads the current branch. {@code mediaFiles} are the project's media (path as the project names it to file); each is uploaded once
     * under a name that holds its hash. Throws {@link RemoteAheadException} when the remote has versions this computer does not.
     */
    public PushResult push(Map<String, File> mediaFiles, Consumer<String> progress) throws IOException {
        Index idx = readIndex();
        String branch = store.head();
        String localTip = store.tip(branch);
        if (localTip == null) throw new IOException(I18n.t("There is no version to upload yet. Save a version first."));
        String remoteTip = idx.branches().has(branch) ? idx.branches().get(branch).getAsString() : null;
        PushResult result = new PushResult();

        // make sure what the remote has is known here (a push is a fast-forward of the remote branch, nothing else)
        if (remoteTip != null && !store.has(remoteTip)) throw new RemoteAheadException(I18n.t("The remote has versions you do not have. Pull first."));
        if (remoteTip != null && !vcs.isAncestor(remoteTip, localTip) && !remoteTip.equals(localTip)) {
            throw new RemoteAheadException(I18n.t("The remote has changes you do not have. Pull first, then push."));
        }

        boolean changedIndex = false;
        if (remoteTip == null || !remoteTip.equals(localTip)) {
            Set<String> exclude = remoteTip == null ? new HashSet<>() : closure(remoteTip);
            List<String> commits = new ArrayList<>();
            for (String c : closure(localTip)) if (!exclude.contains(c)) commits.add(c);
            JsonObject objects = new JsonObject();
            Set<String> knownRemote = remoteTip == null ? new HashSet<>() : objectsOf(closure(remoteTip));
            for (String c : commits) collect(c, objects, knownRemote);
            JsonObject pack = new JsonObject();
            pack.addProperty("format", FORMAT);
            JsonArray cl = new JsonArray();
            commits.forEach(cl::add);
            pack.add("commits", cl);
            pack.add("objects", objects);
            byte[] bytes = Canon.text(pack).getBytes(StandardCharsets.UTF_8);
            if (bytes.length > MAX_PACK_BYTES) throw new IOException(I18n.f("This upload is too large (%s MB of version data).", bytes.length / 1024 / 1024));
            String name = "p-" + localTip.substring(0, 12) + "-" + Long.toHexString(System.currentTimeMillis()) + ".json";
            say(progress, "Uploading " + commits.size() + (commits.size() == 1 ? " version..." : " versions..."));
            remote.write("packs/" + name, bytes, "none");
            idx.packs().add(name);
            idx.branches().addProperty(branch, localTip);
            result.commitsUploaded = commits.size();
            changedIndex = true;
        }

        // media: by content, once
        if (mediaFiles != null && !mediaFiles.isEmpty()) {
            Map<String, Long> existing = new LinkedHashMap<>();
            for (RemoteStorage.Entry e : remote.list("media")) existing.put(e.name, e.size);
            JsonObject known = idx.media();
            JsonObject cache = store.remoteInfo().has("hashCache") ? store.remoteInfo().getAsJsonObject("hashCache") : new JsonObject();
            for (Map.Entry<String, File> m : mediaFiles.entrySet()) {
                File f = m.getValue();
                if (f == null || !f.isFile()) continue;
                int before = existing.size();
                JsonObject entry = uploadMedia(f, cache, existing, progress);
                if (existing.size() > before) result.mediaUploaded++;
                if (!known.has(m.getKey()) || !known.get(m.getKey()).equals(entry)) { known.add(m.getKey(), entry); changedIndex = true; }
            }
            JsonObject info = store.remoteInfo();
            info.add("hashCache", cache);
            store.setRemoteInfo(info);
        }

        if (!changedIndex) { result.nothingToDo = true; return result; }
        idx.json.addProperty("format", FORMAT);
        idx.json.addProperty("updatedAt", System.currentTimeMillis());
        say(progress, "Finishing...");
        byte[] indexBytes = Canon.text(idx.json).getBytes(StandardCharsets.UTF_8);
        try {
            remote.write(INDEX, indexBytes, idx.sha == null ? "none" : idx.sha);   // the conditional write: refused if somebody pushed meanwhile
        } catch (RemoteStorage.PreconditionFailed e) {
            throw new RemoteAheadException(I18n.t("Somebody uploaded while you were uploading. Pull, then push again. Nothing of theirs was overwritten."));
        }
        JsonObject info = store.remoteInfo();
        info.addProperty("indexSha", Canon.sha256(indexBytes));
        store.setRemoteInfo(info);
        store.setRemoteTip(branch, localTip);
        return result;
    }

    /** Puts one media file on the remote (unless its content is already there) and returns its entry {file, sha256, size}. Blocks on the network. */
    public JsonObject uploadMedia(File f, Consumer<String> progress) throws IOException {
        Map<String, Long> existing = new LinkedHashMap<>();
        for (RemoteStorage.Entry e : remote.list("media")) existing.put(e.name, e.size);
        return uploadMedia(f, new JsonObject(), existing, progress);
    }

    private JsonObject uploadMedia(File f, JsonObject cache, Map<String, Long> existing, Consumer<String> progress) throws IOException {
        String sha = cachedHash(cache, f);
        String remoteName = sha.substring(0, 16) + "-" + safeName(f.getName());
        if (!existing.containsKey(remoteName)) {
            say(progress, "Uploading " + f.getName() + "...");
            remote.writeFile("media/" + remoteName, f, null);
            existing.put(remoteName, f.length());
        }
        JsonObject entry = new JsonObject();
        entry.addProperty("file", remoteName);
        entry.addProperty("sha256", sha);
        entry.addProperty("size", f.length());
        return entry;
    }

    private Set<String> objectsOf(Set<String> commits) {
        Set<String> out = new HashSet<>();
        for (String c : commits) {
            if (!store.has(c)) continue;
            out.add(c);
            Commit cm = store.commit(c);
            addTree(cm.tree, out);
        }
        return out;
    }

    private void addTree(String treeHash, Set<String> out) {
        if (!out.add(treeHash)) return;
        JsonObject tree = store.get(treeHash);
        if (tree.has("settings")) out.add(tree.get("settings").getAsString());
        for (JsonElement te : tree.getAsJsonArray("tracks")) for (JsonElement ce : te.getAsJsonObject().getAsJsonArray("clips")) out.add(ce.getAsString());
    }

    private void collect(String commitId, JsonObject objects, Set<String> skip) {
        put(objects, commitId, skip);
        Commit cm = store.commit(commitId);
        put(objects, cm.tree, skip);
        JsonObject tree = store.get(cm.tree);
        if (tree.has("settings")) put(objects, tree.get("settings").getAsString(), skip);
        for (JsonElement te : tree.getAsJsonArray("tracks")) {
            for (JsonElement ce : te.getAsJsonObject().getAsJsonArray("clips")) put(objects, ce.getAsString(), skip);
        }
    }

    private void put(JsonObject objects, String hash, Set<String> skip) {
        if (objects.has(hash) || skip.contains(hash)) return;
        objects.addProperty(hash, store.raw(hash));
    }

    private static String cachedHash(JsonObject cache, File f) throws IOException {
        String key = f.getAbsolutePath();
        String sig = f.length() + ":" + f.lastModified();
        if (cache.has(key) && cache.getAsJsonObject(key).get("sig").getAsString().equals(sig)) return cache.getAsJsonObject(key).get("sha").getAsString();
        java.security.MessageDigest md;
        try { md = java.security.MessageDigest.getInstance("SHA-256"); } catch (java.security.NoSuchAlgorithmException e) { throw new IOException(e); }
        try (java.io.InputStream in = Files.newInputStream(f.toPath())) {
            byte[] buf = new byte[1 << 16];
            int n;
            while ((n = in.read(buf)) > 0) md.update(buf, 0, n);
        }
        StringBuilder b = new StringBuilder();
        for (byte x : md.digest()) b.append(Character.forDigit((x >> 4) & 15, 16)).append(Character.forDigit(x & 15, 16));
        JsonObject entry = new JsonObject();
        entry.addProperty("sig", sig);
        entry.addProperty("sha", b.toString());
        cache.add(key, entry);
        return b.toString();
    }

    private static String safeName(String name) {
        String n = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        return n.isEmpty() ? I18n.t("file") : n;
    }

    // ---- pull ----------------------------------------------------------------------------------------

    public static final class PullResult {
        public Vcs.MergeOutcome merge;      // null when there was nothing to bring in
        public int mediaDownloaded;
        public Status status;
    }

    /**
     * Fetches, then brings the remote's version of the current branch into the live timeline (a fast-forward when you have nothing new, a
     * merge otherwise). Missing media listed in the remote index are downloaded to {@code mediaTargets} (index name to the file to write).
     * All in one go on the calling thread; an open editor runs the three steps itself: {@link #fetch} and {@link #downloadMissingMedia} off
     * the UI thread, {@link #applyFetched} on it.
     */
    public PullResult pull(Timeline timeline, VideoSettings settings, String author, Map<String, File> mediaTargets, Consumer<String> progress) throws IOException {
        PullResult r = new PullResult();
        r.status = fetch(null, null, progress);
        say(progress, "Merging...");
        r.merge = applyFetched(timeline, settings, author);
        r.mediaDownloaded = downloadMissingMedia(mediaTargets, progress);
        r.status = localStatus(timeline, settings);
        return r;
    }

    /**
     * Brings what the last {@link #fetch} saw of the current branch into the live timeline; null when there was nothing to bring in.
     * No network; call it on the thread that owns the timeline.
     */
    public Vcs.MergeOutcome applyFetched(Timeline timeline, VideoSettings settings, String author) {
        String branch = store.head();
        if (store.remoteTip(branch) == null) return null;
        Vcs.MergeOutcome m = vcs.merge("origin/" + branch, timeline, settings, author);
        return m.commit == null && !m.fastForward ? null : m;
    }

    /**
     * Starts a project's history from the remote (a project that has no versions yet): the remote's main branch (or its only one)
     * becomes the local branch and the live timeline becomes its version.
     */
    public void cloneInto(Timeline timeline, VideoSettings settings, Consumer<String> progress) throws IOException {
        if (store.exists() && store.tip(store.head()) != null) throw new IOException(I18n.t("This project already has a history. Use Pull."));
        fetch(timeline, settings, progress);
        List<String> branches = store.remoteBranches();
        if (branches.isEmpty()) throw new IOException(I18n.t("The remote has no versions yet."));
        String branch = branches.contains(Vcs.MAIN) ? Vcs.MAIN : branches.get(0);
        String tip = store.remoteTip(branch);
        store.setHead(branch);
        store.setTip(branch, tip);
        store.snap(store.commit(tip)).applyTo(timeline, settings);
    }

    /** Switches to a branch that only exists on the remote (makes the local branch at the remote's tip). */
    public void trackRemoteBranch(String name, Timeline timeline, VideoSettings settings, String author) {
        String tip = store.remoteTip(name);
        if (tip == null) throw new IllegalArgumentException("The remote has no branch \"" + name + "\".");
        if (store.tip(name) == null) store.setTip(name, tip);
        vcs.switchTo(name, timeline, settings, author);
    }

    /** Downloads the media in {@code targets} the remote has and this computer lacks; returns how many. Blocks on the network. */
    public int downloadMissingMedia(Map<String, File> targets, Consumer<String> progress) throws IOException {
        if (targets == null || targets.isEmpty()) return 0;
        Index idx = readIndex();
        int n = 0;
        for (Map.Entry<String, File> t : targets.entrySet()) {
            File dest = t.getValue();
            if (dest == null || dest.exists() || !idx.media().has(t.getKey())) continue;
            downloadMedia(idx.media().getAsJsonObject(t.getKey()), dest, progress);
            n++;
        }
        return n;
    }

    /** Downloads the file of a media entry to {@code dest} (which must not exist yet), after checking its content against the entry's hash. */
    public void downloadMedia(JsonObject entry, File dest, Consumer<String> progress) throws IOException {
        String file = Canon.str(entry, "file"), wanted = Canon.str(entry, "sha256");
        if (file == null || wanted == null || file.contains("/") || file.contains("\\")) throw new IOException(I18n.f("%s has no usable entry on the remote.", dest.getName()));
        say(progress, "Downloading " + dest.getName() + "...");
        File tmp = new File(dest.getPath() + ".incoming");
        if (dest.getParentFile() != null) dest.getParentFile().mkdirs();
        remote.readTo("media/" + file, tmp);
        if (!cachedHash(new JsonObject(), tmp).equalsIgnoreCase(wanted)) { tmp.delete(); throw new IOException(I18n.f("%s did not match its checksum and was not used.", dest.getName())); }
        Files.move(tmp.toPath(), dest.toPath());
    }

    // ---- packs ---------------------------------------------------------------------------------------

    private void importPack(String name) throws IOException {
        if (!name.matches("[A-Za-z0-9._-]+")) throw new IOException(I18n.t("The remote lists a pack with an unsafe name."));
        byte[] data = remote.read("packs/" + name);
        if (data.length > MAX_PACK_BYTES + 1024) throw new IOException(I18n.t("A pack on the remote is too large."));
        JsonObject pack;
        try { pack = JsonParser.parseString(new String(data, StandardCharsets.UTF_8)).getAsJsonObject(); }
        catch (RuntimeException e) { throw new IOException(I18n.f("Pack %s is not readable.", name)); }
        JsonObject objects = pack.getAsJsonObject("objects");
        for (Map.Entry<String, JsonElement> o : objects.entrySet()) {
            String text = o.getValue().getAsString();
            if (!Canon.sha256(text).equals(o.getKey())) throw new IOException(I18n.f("Pack %s failed its integrity check and was not used.", name));
            // it must be what it says it is: a JSON object
            try { if (!JsonParser.parseString(text).isJsonObject()) throw new IOException(I18n.t("bad object")); }
            catch (RuntimeException e) { throw new IOException(I18n.f("Pack %s holds an unreadable object.", name)); }
        }
        for (Map.Entry<String, JsonElement> o : objects.entrySet()) store.putRaw(o.getKey(), o.getValue().getAsString());
    }

    private static void say(Consumer<String> progress, String text) { if (progress != null) progress.accept(text); }
}
