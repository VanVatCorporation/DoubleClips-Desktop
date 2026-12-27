package com.vanvatcorporation.doubleclips.vcs;


import com.vanvatcorporation.doubleclips.i18n.I18n;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;

/** A remote that is a folder on disk (a synced folder, or a test). The conditional write is checked, not atomic across processes. */
public class FileRemote implements RemoteStorage {
    private final File root;

    public FileRemote(File root) { this.root = root; }

    private File file(String path) {
        File f = new File(root, path);
        try {
            if (!f.getCanonicalPath().startsWith(root.getCanonicalPath())) throw new IllegalArgumentException("Path leaves the remote folder: " + path);
        } catch (IOException e) { throw new IllegalArgumentException(e); }
        return f;
    }

    @Override public List<Entry> list(String dir) throws IOException {
        File d = dir == null || dir.isEmpty() ? root : file(dir);
        List<Entry> out = new ArrayList<>();
        File[] files = d.listFiles();
        if (files == null) return out;
        for (File f : files) if (f.isFile()) out.add(new Entry(f.getName(), f.length(), Canon.sha256(Files.readAllBytes(f.toPath()))));
        return out;
    }

    @Override public byte[] read(String path) throws IOException { return Files.readAllBytes(file(path).toPath()); }

    @Override public void readTo(String path, File dest) throws IOException {
        if (dest.getParentFile() != null) dest.getParentFile().mkdirs();
        Files.copy(file(path).toPath(), dest.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    private void check(File target, String ifMatch) throws IOException {
        if (ifMatch == null) return;
        if (ifMatch.equals("none")) {
            if (target.exists()) throw new PreconditionFailed(I18n.f("%s already exists.", target.getName()));
        } else if (!target.isFile() || !Canon.sha256(Files.readAllBytes(target.toPath())).equals(ifMatch)) {
            throw new PreconditionFailed(I18n.f("%s changed since you read it.", target.getName()));
        }
    }

    @Override public synchronized void write(String path, byte[] data, String ifMatchSha256) throws IOException {
        File t = file(path);
        check(t, ifMatchSha256);
        t.getParentFile().mkdirs();
        Files.write(t.toPath(), data);
    }

    @Override public synchronized void writeFile(String path, File src, String ifMatchSha256) throws IOException {
        File t = file(path);
        check(t, ifMatchSha256);
        t.getParentFile().mkdirs();
        Files.copy(src.toPath(), t.toPath(), StandardCopyOption.REPLACE_EXISTING);
    }

    @Override public String describe() { return root.getAbsolutePath(); }
}
