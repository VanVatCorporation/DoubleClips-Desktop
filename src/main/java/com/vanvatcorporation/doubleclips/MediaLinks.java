package com.vanvatcorporation.doubleclips;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Imported media that stays where it is: a project can keep a POINTER to the original file instead of a copy in {@code Clips/}.
 * <p>
 * The pointers live in {@code <project>/MediaLinks.json} (same file on Android and iOS), next to the project's setting "copy imported
 * media into the project" (default: yes, which is how every project has always worked). A pointer has the NAME the clips use
 * ({@code clip.clipName}, a path inside Clips such as "Intro/a.mp4"), so the timeline, the media tab and PreviewClips (proxies,
 * preview sound, thumbnails, all named after that name) don't know the difference: only the place the bytes are read from changes
 * ({@link #resolveFile}). A file that really exists in Clips always wins over a pointer of the same name.
 * <p>
 * While the project is open every valid pointer's file is held open, so on Windows it can't be deleted or moved under the editor
 * (other systems let the file go; the next load notices, see {@link #lostLinks}). A pointer is "lost" when its file is gone or its
 * size is no longer the one recorded; the Link media dialog then offers to point it at the file's new place.
 */
public final class MediaLinks {

    public static final String FILE_NAME = "MediaLinks.json";

    /** One pointer. */
    public static final class Link {
        /** The name clips use (a path inside Clips). */
        public String name;
        /** Where the original file was last seen. */
        public String path;
        public long size;
        public long modified;
        /** Seconds (video and audio), for the Link media dialog; 0 for a picture. */
        public double duration;

        public Link() {}

        Link(String name, String path, long size, long modified, double duration) {
            this.name = name;
            this.path = path;
            this.size = size;
            this.modified = modified;
            this.duration = duration;
        }
    }

    private static final class Data {
        int version = 1;
        boolean copyImports = true;
        List<Link> links = new ArrayList<>();
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Map<String, MediaLinks> OPEN = new ConcurrentHashMap<>();
    /** How long "is this file still there" is remembered (the timeline asks for every clip on every redraw). */
    private static final long CHECK_MILLIS = 1500;

    private final File project;
    private Data data = new Data();
    private final Map<String, RandomAccessFile> held = new HashMap<>();
    private final Map<String, long[]> checked = new HashMap<>();   // name -> {checkedAt, lost (1/0)}

    private MediaLinks(File project) {
        this.project = project;
    }

    /** The links of a project (loaded once, then kept until {@link #close}). */
    public static MediaLinks of(String projectPath) {
        if (projectPath == null) return new MediaLinks(new File("."));
        return OPEN.computeIfAbsent(new File(projectPath).getAbsolutePath(), p -> {
            MediaLinks links = new MediaLinks(new File(p));
            links.load();
            return links;
        });
    }

    /** The project is closed (or deleted): the held files are let go. */
    public static void close(String projectPath) {
        if (projectPath == null) return;
        MediaLinks links = OPEN.remove(new File(projectPath).getAbsolutePath());
        if (links != null) links.releaseAll();
    }

    /** A new project: its setting starts as the app's. Nothing is written for the default (copy), like every project before this. */
    public static void initNewProject(String projectPath, boolean copyImports) {
        if (copyImports) return;
        MediaLinks links = of(projectPath);
        links.setCopyImportsOnly(false);
    }

    private File file() {
        return new File(project, FILE_NAME);
    }

    private synchronized void load() {
        File f = file();
        if (!f.isFile()) return;
        try {
            Data read = GSON.fromJson(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8), Data.class);
            if (read != null) {
                if (read.links == null) read.links = new ArrayList<>();
                read.links.removeIf(l -> l == null || l.name == null || l.path == null);
                data = read;
            }
        } catch (IOException | RuntimeException e) {
            System.err.println("[MediaLinks] couldn't read " + f + ": " + e);
        }
    }

    private synchronized void save() {
        File f = file();
        try {
            if (data.copyImports && data.links.isEmpty()) {            // the default: no file, as for a project that never had one
                Files.deleteIfExists(f.toPath());
                return;
            }
            Files.write(f.toPath(), GSON.toJson(data).getBytes(StandardCharsets.UTF_8));
        } catch (IOException e) {
            System.err.println("[MediaLinks] couldn't write " + f + ": " + e);
        }
    }

    // ---- the setting ----------------------------------------------------------------------------------

    public synchronized boolean copyImports() {
        return data.copyImports;
    }

    private synchronized void setCopyImportsOnly(boolean copy) {
        data.copyImports = copy;
        save();
    }

    /**
     * Sets "copy imported media into the project". Off: what is copied stays copied, new imports become pointers. On: every VALID pointer is
     * copied into Clips now and stops being one (a lost pointer stays a pointer: there is nothing to copy). Returns {copied, left as
     * pointers}, for a message; run it off the UI thread for big files.
     */
    public synchronized int[] setCopyImports(boolean copy) {
        data.copyImports = copy;
        int copied = 0, left = 0;
        if (copy) {
            for (Link link : new ArrayList<>(data.links)) {
                File source = new File(link.path);
                File target = new File(new File(project, "Clips"), link.name);
                try {
                    if (target.exists()) { remove(link.name); continue; }   // a real file of that name wins already
                    if (!source.isFile() || source.length() != link.size) { left++; continue; }   // lost or changed: nothing valid to copy
                    File parent = target.getParentFile();
                    if (parent != null) parent.mkdirs();
                    release(link.name);
                    Files.copy(source.toPath(), target.toPath(), StandardCopyOption.COPY_ATTRIBUTES);
                    data.links.remove(link);
                    checked.remove(link.name);
                    copied++;
                } catch (IOException e) {
                    System.err.println("[MediaLinks] couldn't copy " + source + ": " + e);
                    hold(link);
                    left++;
                }
            }
        }
        save();
        return new int[]{copied, left};
    }

    // ---- pointers -------------------------------------------------------------------------------------

    public synchronized List<Link> links() {
        return new ArrayList<>(data.links);
    }

    public synchronized Link get(String name) {
        for (Link l : data.links) if (l.name.equals(name)) return l;
        return null;
    }

    public synchronized boolean isLink(String name) {
        return get(name) != null;
    }

    /** Where the pointer named {@code name} reads from, or null when there is no such pointer. */
    public synchronized String linkPath(String name) {
        Link l = get(name);
        return l == null ? null : l.path;
    }

    /** Is the name already used (by a file in Clips or by a pointer)? */
    public synchronized boolean nameTaken(String name) {
        return get(name) != null || new File(new File(project, "Clips"), name).exists();
    }

    /** Adds (or replaces) the pointer called {@code name} to {@code source}. */
    public synchronized Link add(String name, File source, double duration) {
        remove(name);
        Link link = new Link(name, source.getAbsolutePath(), source.length(), source.lastModified(), duration);
        data.links.add(link);
        hold(link);
        save();
        return link;
    }

    /** The pointer called {@code name} to this very file, if there is one (importing the same file twice reuses it). */
    public synchronized Link find(File source) {
        String path = source.getAbsolutePath();
        for (Link l : data.links) if (l.path.equals(path)) return l;
        return null;
    }

    public synchronized void remove(String name) {
        Link l = get(name);
        if (l == null) return;
        release(name);
        data.links.remove(l);
        checked.remove(name);
        save();
    }

    public synchronized void rename(String oldName, String newName) {
        Link l = get(oldName);
        if (l == null) return;
        l.name = newName;
        RandomAccessFile f = held.remove(oldName);
        if (f != null) held.put(newName, f);
        checked.remove(oldName);
        save();
    }

    /** Points the pointer at another file (the Link media dialog), refreshing what is recorded about it. */
    public synchronized void relink(String name, File newFile, double duration) {
        Link l = get(name);
        if (l == null) return;
        release(name);
        l.path = newFile.getAbsolutePath();
        l.size = newFile.length();
        l.modified = newFile.lastModified();
        if (duration > 0) l.duration = duration;
        checked.remove(name);
        hold(l);
        save();
    }

    // ---- is it still there? ---------------------------------------------------------------------------

    /** The file is gone, or isn't the one that was linked (its size changed). */
    public synchronized boolean isLost(String name) {
        Link l = get(name);
        if (l == null) return false;
        long now = System.currentTimeMillis();
        long[] c = checked.get(name);
        if (c != null && now - c[0] < CHECK_MILLIS) return c[1] == 1;
        File f = new File(l.path);
        boolean lost = !f.isFile() || f.length() != l.size;
        checked.put(name, new long[]{now, lost ? 1 : 0});
        return lost;
    }

    /** True when the clip's media is a pointer whose file is lost (a name that is not a pointer is never lost here). */
    public static boolean isLost(String projectPath, String name) {
        if (projectPath == null || name == null) return false;
        MediaLinks links = OPEN.get(new File(projectPath).getAbsolutePath());
        if (links == null) return false;
        return !new File(new File(projectPath, "Clips"), name).exists() && links.isLost(name);
    }

    public synchronized List<Link> lostLinks() {
        List<Link> lost = new ArrayList<>();
        for (Link l : data.links) {
            if (new File(new File(project, "Clips"), l.name).exists()) continue;
            checked.remove(l.name);
            if (isLost(l.name)) lost.add(l);
        }
        return lost;
    }

    // ---- reading the bytes ------------------------------------------------------------------------------

    /** The file clip media {@code name} is read from: the copy in Clips if there is one, else its pointer's file, else (missing) Clips/name. */
    public static File resolveFile(String projectPath, String name) {
        File real = new File(new File(projectPath, "Clips"), name);
        if (real.exists()) return real;
        String path = of(projectPath).linkPath(name);
        return path != null ? new File(path) : real;
    }

    // ---- holding the files while the project is open ------------------------------------------------------

    /** Opens every valid pointer's file so it can't be deleted or moved (on Windows) while the project is open. */
    public synchronized void holdAll() {
        for (Link l : data.links) hold(l);
    }

    private void hold(Link l) {
        if (held.containsKey(l.name)) return;
        File f = new File(l.path);
        if (!f.isFile() || f.length() != l.size) return;
        try {
            held.put(l.name, new RandomAccessFile(f, "r"));   // java.io holds a file without delete sharing on Windows
        } catch (IOException | RuntimeException ignored) {
            // can't be held (permissions, a network drive): it is only protected by the check at the next load
        }
    }

    private void release(String name) {
        RandomAccessFile f = held.remove(name);
        if (f != null) try { f.close(); } catch (IOException ignored) { }
    }

    public synchronized void releaseAll() {
        for (RandomAccessFile f : held.values()) try { f.close(); } catch (IOException ignored) { }
        held.clear();
    }
}
