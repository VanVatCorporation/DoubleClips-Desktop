package com.vanvatcorporation.doubleclips.live;


import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.vanvatcorporation.doubleclips.vcs.Canon;
import com.vanvatcorporation.doubleclips.vcs.RemoteStorage;
import com.vanvatcorporation.doubleclips.vcs.VcsStore;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The shared copy of a project hosted on the local network, on the host's own disk: {@code .vcs/lan/<branch>/}. It looks like the project's
 * folder in the Drive (vsc.json, packs/, media/), so versions are synced by the same code. Each branch is a share of its own.
 *
 * <p>The host's own media are not copied: they are read from where they are. Only files that guests bring are kept here, by content hash.
 */
final class LanStore implements RemoteStorage {
    static final String INDEX = "vsc.json";
    private static final long KEEP_FREE = 1024L * 1024 * 1024;

    private record Source(File file, long size, long modified) {
        boolean same() { return file.isFile() && file.length() == size && file.lastModified() == modified; }
    }

    private final File root;
    private final String id;
    /** The host's media by the first 16 digits of their hash. */
    private final Map<String, Source> own = new ConcurrentHashMap<>();

    LanStore(File projectDir, String branch) throws IOException {
        root = new File(projectDir, ".vcs/lan/" + VcsStore.safe(branch));
        Files.createDirectories(new File(root, "packs").toPath());
        Files.createDirectories(new File(root, "media").toPath());
        id = identity(projectDir.getCanonicalPath());
    }

    /** Guests recognise the project by this id when they come back. */
    String id() { return id; }

    private String identity(String path) throws IOException {
        File f = new File(root, "id.json");
        JsonObject o = readJson(f);
        String known = Canon.str(o, "id"), at = Canon.str(o, "path");
        if (known != null && (path.equals(at) || at == null || !sameShareAt(at, known))) {
            if (!path.equals(at)) writeId(f, known, path);   // the project was renamed or moved
            return known;
        }
        // New, or a clone of a project that still exists: that is another project, so it starts its own share.
        if (known != null) {
            new File(root, INDEX).delete();
            for (String d : new String[]{"packs", "media"}) { File[] old = new File(root, d).listFiles(); if (old != null) for (File x : old) x.delete(); }
        }
        String fresh = UUID.randomUUID().toString();
        writeId(f, fresh, path);
        return fresh;
    }

    private boolean sameShareAt(String otherProject, String known) {
        return known.equals(Canon.str(readJson(new File(otherProject, ".vcs/lan/" + root.getName() + "/id.json")), "id"));
    }

    private static JsonObject readJson(File f) {
        try { return f.isFile() ? JsonParser.parseString(Files.readString(f.toPath())).getAsJsonObject() : new JsonObject(); }
        catch (IOException | RuntimeException e) { return new JsonObject(); }
    }

    private static void writeId(File f, String id, String path) throws IOException {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("path", path);
        Files.writeString(f.toPath(), o.toString());
    }

    // ---- names: they also come from guests, so nothing but these shapes is accepted ----------------------

    static boolean validPath(String path) {
        return path.equals(INDEX) || path.matches("packs/p-[A-Za-z0-9-]{1,100}\\.json") || isMedia(path);
    }

    static boolean isMedia(String path) { return path.matches("media/[0-9a-f]{16}-[^/\\\\\\p{Cntrl}]{1,255}"); }

    private static String hashOf(String media) { return media.substring(6, 22); }

    /** The file behind a name, or null when there is none. */
    File find(String path) {
        if (!validPath(path)) return null;
        if (!isMedia(path)) { File f = new File(root, path); return f.isFile() ? f : null; }
        Source s = own.get(hashOf(path));
        if (s != null && s.same()) return s.file();
        File f = new File(root, "media/" + hashOf(path));
        return f.isFile() ? f : null;
    }

    /** A new empty file to receive a guest's upload in. */
    File incoming(long size) throws IOException {
        if (size > root.getUsableSpace() - KEEP_FREE) throw new IOException("disk_full");
        return File.createTempFile("in-", ".tmp", root);
    }

    /** Takes a received file in. {@code tmp} is moved or deleted. */
    void accept(String path, File tmp, String ifMatch) throws IOException {
        try {
            if (!validPath(path)) throw new IllegalArgumentException("Not an allowed name.");
            if (isMedia(path)) {
                if (!sha256(tmp).startsWith(hashOf(path))) throw new IllegalArgumentException("The file is not what its name says.");
                if (find(path) == null) Files.move(tmp.toPath(), new File(root, "media/" + hashOf(path)).toPath(), StandardCopyOption.REPLACE_EXISTING);
                return;
            }
            synchronized (this) {
                File t = new File(root, path);
                if (path.equals(INDEX)) {   // always a conditional write: nobody may drop what somebody else just added
                    boolean ok = "none".equals(ifMatch) ? !t.exists() : t.isFile() && Canon.sha256(Files.readAllBytes(t.toPath())).equalsIgnoreCase(String.valueOf(ifMatch));
                    if (!ok) throw new PreconditionFailed(I18n.f("%s changed since you read it.", INDEX));
                } else if (t.exists()) throw new PreconditionFailed(I18n.f("%s already exists.", t.getName()));
                Files.move(tmp.toPath(), t.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } finally { tmp.delete(); }
    }

    private static String sha256(File f) throws IOException {
        try (java.io.InputStream in = Files.newInputStream(f.toPath())) {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            byte[] buf = new byte[1 << 16];
            for (int n; (n = in.read(buf)) > 0; ) md.update(buf, 0, n);
            return java.util.HexFormat.of().formatHex(md.digest());
        } catch (java.security.NoSuchAlgorithmException e) { throw new IOException(e); }
    }

    /** Drops the index's entries for media this computer no longer has: a guest could not get them. Call it before anybody can join. */
    synchronized void forgetLostMedia() throws IOException {
        File f = new File(root, INDEX);
        JsonObject o = readJson(f);
        if (!o.has("media") || !o.get("media").isJsonObject()) return;
        boolean changed = o.getAsJsonObject("media").entrySet().removeIf(e -> {
            String file = e.getValue().isJsonObject() ? Canon.str(e.getValue().getAsJsonObject(), "file") : null;
            return file == null || find("media/" + file) == null;
        });
        if (changed) Files.write(f.toPath(), Canon.text(o).getBytes(StandardCharsets.UTF_8));
    }

    // ---- the host's own use --------------------------------------------------------------------------------

    @Override public List<Entry> list(String dir) {
        List<Entry> out = new ArrayList<>();
        if (dir.equals("media")) {
            // Names in the index are <hash>-<name>; the content is found by hash alone.
            JsonElement media = readJson(new File(root, INDEX)).get("media");
            if (media != null && media.isJsonObject()) for (Map.Entry<String, JsonElement> e : media.getAsJsonObject().entrySet()) {
                String name = e.getValue().isJsonObject() ? Canon.str(e.getValue().getAsJsonObject(), "file") : null;
                File f = name == null ? null : find("media/" + name);
                if (f != null) out.add(new Entry(name, f.length(), null));
            }
            return out;
        }
        if (!dir.isEmpty() && !dir.equals("packs")) return out;
        File[] files = (dir.isEmpty() ? root : new File(root, dir)).listFiles();
        if (files != null) for (File f : files) if (f.isFile() && validPath(dir.isEmpty() ? f.getName() : dir + "/" + f.getName())) out.add(new Entry(f.getName(), f.length(), null));
        return out;
    }

    @Override public byte[] read(String path) throws IOException { return Files.readAllBytes(existing(path).toPath()); }

    private File existing(String path) throws IOException {
        File f = find(path);
        if (f == null) throw new java.io.FileNotFoundException("Not found in the shared project: " + path);
        return f;
    }

    @Override public void readTo(String path, File dest) throws IOException {
        File f = existing(path);
        Files.deleteIfExists(dest.toPath());
        try { Files.createLink(dest.toPath(), f.toPath()); }   // a guest's file is on this disk already: no second copy of it
        catch (IOException | UnsupportedOperationException e) { Files.copy(f.toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING); }
    }

    @Override public void write(String path, byte[] data, String ifMatchSha256) throws IOException {
        File tmp = incoming(data.length);
        Files.write(tmp.toPath(), data);
        accept(path, tmp, ifMatchSha256);
    }

    @Override public void writeFile(String path, File file, String ifMatchSha256) throws IOException {
        if (!isMedia(path)) { write(path, Files.readAllBytes(file.toPath()), ifMatchSha256); return; }
        own.put(hashOf(path), new Source(file, file.length(), file.lastModified()));
    }

    @Override public String describe() { return root.getPath(); }
}
