package com.vanvatcorporation.doubleclips.vcs;


import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.drive.DriveError;
import com.vanvatcorporation.doubleclips.drive.DriveNode;
import com.vanvatcorporation.doubleclips.drive.OpenEditzClient;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * A project's remote copy in Van Vat Drive, as plain files under {@code OpenEditz/Remote/<project>/} (vsc.json, packs/, media/).
 * The Drive is only storage here: it never reads a version, never unzips anything, and all the logic stays in the app.
 * The editor can only reach the OpenEditz folder ({@link OpenEditzClient} enforces it). Every call blocks: run it off the UI thread.
 *
 * <p>Conditional writes: the client checks the file's hash before replacing it, and also sends it to the server (field
 * {@code ifMatchSha256}), which refuses with 412 when it supports the field. Without server support there is a small window between
 * the check and the upload; see the backend patch.
 */
public final class DriveRemote implements RemoteStorage {
    private final OpenEditzClient client;
    private final String projectFolder;
    private final Map<String, DriveNode> folders = new HashMap<>();
    /** The folder this project is known to live in (its id), or null: then it is found by the project's name under my OpenEditz folder. */
    private final String linkedId;
    /** The linked folder belongs to somebody else: if it is gone there is no falling back to a folder of mine. */
    private final boolean shared;

    public DriveRemote(OpenEditzClient client, String projectFolderName) { this(client, projectFolderName, null, false); }

    public DriveRemote(OpenEditzClient client, String projectFolderName, String linkedId, boolean shared) {
        this.client = client;
        this.projectFolder = OpenEditzClient.safeFileName(projectFolderName);
        this.linkedId = linkedId;
        this.shared = shared;
    }

    /** The project's folder in the Drive, made when there is none. */
    public DriveNode projectFolder() throws IOException { return folder("", true); }

    private DriveNode folder(String dir, boolean create) throws IOException {
        String key = dir == null ? "" : dir;
        DriveNode cached = folders.get(key);
        if (cached != null) return cached;
        DriveNode node;
        DriveNode linked = null;
        if (linkedId != null) {
            linked = folders.get("");
            if (linked == null) linked = client.project(linkedId);
            if (linked == null && shared) throw new DriveError(404, "not_shared", I18n.t("This project is no longer shared with you."));
        }
        if (linked != null) {
            folders.put("", linked);
            if (key.isEmpty()) return linked;
            node = null;
            for (DriveNode c : client.list(linked)) if (c.isFolder && c.name.equalsIgnoreCase(key)) { node = c; break; }
            if (node == null && create) node = client.createFolder(key, linked);
        } else if (create) {
            node = key.isEmpty() ? client.ensureFolder("Remote", projectFolder) : client.ensureFolder("Remote", projectFolder, key);
        } else {
            node = find(key);
        }
        if (node != null) folders.put(key, node);
        return node;
    }

    private DriveNode find(String key) throws IOException {
        DriveNode current = client.root();
        List<String> parts = new ArrayList<>();
        parts.add("Remote");
        parts.add(projectFolder);
        if (!key.isEmpty()) parts.add(key);
        for (String p : parts) {
            DriveNode next = null;
            for (DriveNode c : client.list(current)) if (c.isFolder && c.name.equalsIgnoreCase(p)) { next = c; break; }
            if (next == null) return null;
            current = next;
        }
        return current;
    }

    private static String dirOf(String path) { int i = path.lastIndexOf('/'); return i < 0 ? "" : path.substring(0, i); }
    private static String leafOf(String path) { int i = path.lastIndexOf('/'); return i < 0 ? path : path.substring(i + 1); }

    private DriveNode fileNode(String path) throws IOException {
        DriveNode dir = folder(dirOf(path), false);
        if (dir == null) return null;
        for (DriveNode n : client.list(dir)) if (!n.isFolder && n.name.equals(leafOf(path))) return n;
        return null;
    }

    @Override public List<Entry> list(String dir) throws IOException {
        DriveNode d = folder(dir, false);
        List<Entry> out = new ArrayList<>();
        if (d == null) return out;
        for (DriveNode n : client.list(d)) if (!n.isFolder) out.add(new Entry(n.name, n.size, n.sha256));
        return out;
    }

    @Override public byte[] read(String path) throws IOException {
        File tmp = File.createTempFile("vcs-read-", ".tmp");
        try {
            readTo(path, tmp);
            return Files.readAllBytes(tmp.toPath());
        } finally { tmp.delete(); }
    }

    @Override public void readTo(String path, File dest) throws IOException {
        DriveNode n = fileNode(path);
        if (n == null) throw new DriveError(404, "not_found", I18n.f("Not found in the remote: %s", path));
        client.downloadTo(n, dest, null, null);
    }

    @Override public void write(String path, byte[] data, String ifMatchSha256) throws IOException {
        File tmp = File.createTempFile("vcs-write-", ".tmp");
        try {
            Files.write(tmp.toPath(), data);
            writeFile(path, tmp, ifMatchSha256);
        } finally { tmp.delete(); }
    }

    @Override public void writeFile(String path, File file, String ifMatchSha256) throws IOException {
        DriveNode dir = folder(dirOf(path), true);
        DriveNode existing = null;
        for (DriveNode n : client.list(dir)) if (!n.isFolder && n.name.equals(leafOf(path))) { existing = n; break; }
        if ("none".equals(ifMatchSha256) && existing != null) throw new PreconditionFailed(I18n.f("%s already exists in the remote.", leafOf(path)));
        if (ifMatchSha256 != null && !"none".equals(ifMatchSha256)) {
            if (existing == null || existing.sha256 == null || !existing.sha256.equalsIgnoreCase(ifMatchSha256)) {
                throw new PreconditionFailed(I18n.f("%s changed in the remote since you read it.", leafOf(path)));
            }
        }
        try {
            client.replace(file, dir, leafOf(path), ifMatchSha256, null, null);
        } catch (DriveError e) {
            if (e.getStatus() == 412 || "precondition_failed".equals(e.getCode())) throw new PreconditionFailed(e.getMessage());
            throw e;
        }
    }

    @Override public String describe() { return "OpenEditz/Remote/" + projectFolder; }
}
