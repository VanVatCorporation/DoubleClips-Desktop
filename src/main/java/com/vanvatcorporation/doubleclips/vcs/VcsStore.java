package com.vanvatcorporation.doubleclips.vcs;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * The version history of one project, kept in the project folder under {@code .vcs/}: content-addressed objects
 * ({@code objects/ab/abcdef...json}: trees, clips, settings and commits), branches ({@code refs/heads/<name>}), what the last
 * fetch from the remote saw ({@code refs/remotes/origin/<name>}), HEAD (the branch in use) and {@code remote.json}.
 * Every write goes to a temp file first, then is moved into place, so a crash never leaves half an object.
 */
public final class VcsStore {
    private final File root;
    /** Which remote {@link #remoteTip}, {@link #remoteInfo}... are about. */
    private final String remoteName;

    public VcsStore(File projectDir) { this(projectDir, "origin"); }

    /** The same history with another remote's bookkeeping: "origin" is the Drive copy, live editing on the local network has its own. */
    public VcsStore(File projectDir, String remoteName) {
        this.root = new File(projectDir, ".vcs");
        this.remoteName = remoteName;
    }

    public File root() { return root; }

    public boolean exists() { return new File(root, "HEAD").isFile(); }

    // ---- objects ---------------------------------------------------------------------------------------

    private File objectFile(String hash) {
        return new File(new File(new File(root, "objects"), hash.substring(0, 2)), hash + ".json");
    }

    public boolean has(String hash) { return hash != null && hash.length() > 2 && objectFile(hash).isFile(); }

    /** Stores a JSON value under its hash (a no-op when it is already there) and returns the hash. */
    public String put(JsonElement value) {
        String text = Canon.text(value);
        String hash = Canon.sha256(text);
        putRaw(hash, text);
        return hash;
    }

    /** Stores a commit; its id is the hash of its content. */
    public String putCommit(Commit commit) {
        JsonObject o = commit.toJson();
        String id = Commit.idOf(o);
        commit.id = id;
        putRaw(id, Canon.text(o));
        return id;
    }

    public void putRaw(String hash, String canonicalText) {
        File f = objectFile(hash);
        if (f.isFile()) return;
        writeAtomic(f, canonicalText.getBytes(StandardCharsets.UTF_8));
    }

    public JsonObject get(String hash) {
        File f = objectFile(hash);
        if (!f.isFile()) throw new IllegalStateException("Version data is missing: " + hash);
        try {
            return JsonParser.parseString(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read " + hash, e);
        }
    }

    public String raw(String hash) {
        try {
            return new String(Files.readAllBytes(objectFile(hash).toPath()), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot read " + hash, e);
        }
    }

    public Commit commit(String id) {
        return Commit.fromJson(id, get(id));
    }

    public Snap snap(Commit c) {
        return Snap.load(get(c.tree), this::get);
    }

    // ---- refs ------------------------------------------------------------------------------------------

    private File headFile() { return new File(root, "HEAD"); }

    public String head() {
        String h = readText(headFile());
        return h == null || h.isEmpty() ? "main" : h;
    }

    public void setHead(String branch) { writeAtomic(headFile(), branch.getBytes(StandardCharsets.UTF_8)); }

    private File branchFile(String name) { return new File(new File(root, "refs/heads"), safe(name)); }
    private File remoteFile(String name) { return new File(new File(root, "refs/remotes/" + remoteName), safe(name)); }

    public String tip(String branch) { return readText(branchFile(branch)); }
    public void setTip(String branch, String commitId) { writeAtomic(branchFile(branch), commitId.getBytes(StandardCharsets.UTF_8)); }
    public void deleteBranch(String branch) { branchFile(branch).delete(); }

    public String remoteTip(String branch) { return readText(remoteFile(branch)); }
    public void setRemoteTip(String branch, String commitId) { writeAtomic(remoteFile(branch), commitId.getBytes(StandardCharsets.UTF_8)); }

    public List<String> branches() { return names(new File(root, "refs/heads")); }
    public List<String> remoteBranches() { return names(new File(root, "refs/remotes/" + remoteName)); }

    private static List<String> names(File dir) {
        String[] n = dir.list();
        if (n == null) return new ArrayList<>();
        List<String> out = new ArrayList<>();
        for (String s : n) if (!s.endsWith(".tmp")) out.add(s);
        Collections.sort(out);
        return out;
    }

    /** A branch name that is safe as a file name. */
    public static String safe(String name) {
        String n = name == null ? "" : name.trim().replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}\\s]+", "-");
        while (n.startsWith(".") || n.startsWith("-")) n = n.substring(1);
        return n.isEmpty() ? "branch" : n;
    }

    // ---- remote.json (what is remembered about the Drive copy) ----------------------------------------

    private File infoFile() { return new File(root, remoteName.equals("origin") ? "remote.json" : "remote-" + remoteName + ".json"); }

    public JsonObject remoteInfo() {
        String t = readText(infoFile());
        if (t == null || t.isEmpty()) return new JsonObject();
        try { return JsonParser.parseString(t).getAsJsonObject(); } catch (RuntimeException e) { return new JsonObject(); }
    }

    public void setRemoteInfo(JsonObject o) {
        writeAtomic(infoFile(), Canon.text(o).getBytes(StandardCharsets.UTF_8));
    }

    // ---- files -----------------------------------------------------------------------------------------

    private static String readText(File f) {
        if (!f.isFile()) return null;
        try {
            return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8).trim();
        } catch (IOException e) {
            return null;
        }
    }

    private static void writeAtomic(File target, byte[] data) {
        try {
            File dir = target.getParentFile();
            if (!dir.isDirectory() && !dir.mkdirs() && !dir.isDirectory()) throw new IOException("Cannot create " + dir);
            File tmp = new File(dir, target.getName() + "." + Long.toHexString(System.nanoTime()) + ".tmp");
            Files.write(tmp.toPath(), data);
            Files.move(tmp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING);
        } catch (IOException e) {
            throw new IllegalStateException("Cannot write " + target, e);
        }
    }

    /** Every object hash in the store (used by the remote to know what exists). */
    public List<String> allObjects() {
        List<String> out = new ArrayList<>();
        File[] dirs = new File(root, "objects").listFiles();
        if (dirs == null) return out;
        for (File d : dirs) {
            String[] files = d.list();
            if (files == null) continue;
            for (String f : files) if (f.endsWith(".json")) out.add(f.substring(0, f.length() - 5));
        }
        return out;
    }

}
