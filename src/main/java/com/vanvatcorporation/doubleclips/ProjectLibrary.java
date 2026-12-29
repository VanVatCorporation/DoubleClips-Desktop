package com.vanvatcorporation.doubleclips;

import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.constants.Constants;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;

import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The project's media library: the files in {@code <project>/Clips}, and what can be done to them without
 * breaking the clips that use them. Same rules as the iOS editor's library (iOS is the source of truth).
 * <p>
 * Nothing here draws anything. The file operations (import, rename, replace, delete, solid colour) and the
 * timeline updates that must go with them (a rename or delete has to reach the clips in the same step) are
 * plain Java so they can be tested; the Media tab only calls them.
 * <p>
 * Proxies: the preview proxies of a clip live in {@code <project>/PreviewClips}, in the same sub-folder as the clip file has in
 * Clips, and are named after the clip file ({@code clip.mp4} -> {@code clip.mp4}, {@code clip.wav}, and the thumbnail {@code clip.mp4.jpg}), so
 * rename / delete / replace keep them in step.
 */
public final class ProjectLibrary {

    private ProjectLibrary() {}

    // ---- kinds -----------------------------------------------------------------------------

    public enum Kind {
        VIDEO("Video"), IMAGE("Image"), AUDIO("Audio"), OTHER("File");

        public final String title;

        Kind(String title) {
            this.title = title;
        }

        static final Set<String> VIDEO_EXT = setOf("mp4", "mov", "m4v", "3gp", "3g2", "mkv", "webm", "avi");
        static final Set<String> IMAGE_EXT = setOf("png", "jpg", "jpeg", "heic", "heif", "gif", "webp", "bmp", "tif", "tiff");
        static final Set<String> AUDIO_EXT = setOf("mp3", "m4a", "aac", "wav", "aif", "aiff", "caf", "flac", "ogg", "opus");

        public static Kind ofName(String fileName) {
            String ext = extensionOf(fileName).toLowerCase(Locale.ROOT);
            if (VIDEO_EXT.contains(ext)) return VIDEO;
            if (IMAGE_EXT.contains(ext)) return IMAGE;
            if (AUDIO_EXT.contains(ext)) return AUDIO;
            return OTHER;
        }

        /** For a file chooser that only takes this kind. */
        public javafx.stage.FileChooser.ExtensionFilter chooserFilter() {
            List<String> patterns = new ArrayList<>();
            for (String ext : this == AUDIO ? AUDIO_EXT : this == IMAGE ? IMAGE_EXT : VIDEO_EXT) {
                patterns.add("*." + ext);
                patterns.add("*." + ext.toUpperCase(Locale.ROOT));
            }
            return new javafx.stage.FileChooser.ExtensionFilter(com.vanvatcorporation.doubleclips.i18n.I18n.t(title), patterns);
        }

        /** The clip type a file of this kind becomes on the timeline. */
        public ClipType clipType() {
            return this == AUDIO ? ClipType.AUDIO : this == IMAGE ? ClipType.IMAGE : ClipType.VIDEO;
        }
    }

    private static Set<String> setOf(String... values) {
        Set<String> set = new HashSet<>();
        for (String v : values) set.add(v);
        return set;
    }

    // ---- items ---------------------------------------------------------------------------------

    public static final class Item {
        public final String name;
        public final File file;
        public final Kind kind;
        public final long bytes;
        public final long modified;
        /** Seconds, for video and audio; null until read (reading it opens the file). */
        public Double duration;

        public Item(String name, File file, Kind kind, long bytes, long modified) {
            this.name = name;
            this.file = file;
            this.kind = kind;
            this.bytes = bytes;
            this.modified = modified;
        }
    }

    /** A library operation failed in a way worth telling the user; the message is written for them. */
    public static final class LibraryException extends Exception {
        public LibraryException(String message) {
            super(message);
        }

        public LibraryException(String message, Throwable cause) {
            super(message, cause);
        }
    }

    public static File clipsDirectory(String projectPath) {
        return new File(projectPath, Constants.DEFAULT_CLIP_DIRECTORY);
    }

    public static File previewDirectory(String projectPath) {
        return new File(projectPath, Constants.DEFAULT_PREVIEW_CLIP_DIRECTORY);
    }

    /** Every media file in Clips; folders, hidden files and files that are not media are not part of the library. */
    public static List<Item> scan(String projectPath) {
        List<Item> items = new ArrayList<>();
        scanInto(clipsDirectory(projectPath), "", items, null);
        // Media imported as a pointer is part of the library too: its Item reads from the original file (which may be lost: the
        // Media tab marks those, see MediaLinks.isLost).
        MediaLinks links = MediaLinks.of(projectPath);
        for (MediaLinks.Link link : links.links()) {
            boolean shadowed = false;
            for (Item item : items) if (item.name.equals(link.name)) { shadowed = true; break; }
            if (shadowed) continue;                  // a real file of that name wins
            Kind kind = Kind.ofName(link.name);
            if (kind == Kind.OTHER) continue;
            File original = new File(link.path);
            Item item = new Item(link.name, original, kind, original.isFile() ? original.length() : link.size,
                    original.isFile() ? original.lastModified() : link.modified);
            if (link.duration > 0) item.duration = link.duration;
            items.add(item);
        }
        return items;
    }

    /**
     * "Keep the original file where it is": registers a pointer to {@code source} under a name of the library (made unique among the
     * files and the other pointers) and returns that name. The same file imported again reuses its pointer. Nothing is copied.
     */
    public static String linkIn(File source, String projectPath, String folder, double duration) throws LibraryException {
        File directory = folder == null || folder.isEmpty() ? clipsDirectory(projectPath) : new File(clipsDirectory(projectPath), folder);
        if (!directory.isDirectory() && !directory.mkdirs()) throw new LibraryException(I18n.t("Couldn't open the project's Clips folder."));
        MediaLinks links = MediaLinks.of(projectPath);
        MediaLinks.Link existing = links.find(source);
        if (existing != null && existing.name.equals(join(folder, existing.name.substring(existing.name.lastIndexOf('/') + 1)))) {
            return existing.name;
        }
        String safe = safeFileName(source.getName());
        String name = join(folder, safe);
        for (int i = 1; links.nameTaken(name); i++) {
            String ext = extensionOf(safe), stem = stemOf(safe);
            name = join(folder, ext.isEmpty() ? stem + " (" + i + ")" : stem + " (" + i + ")." + ext);
        }
        links.add(name, source, duration);
        return name;
    }

    /** Every folder under Clips as a path inside Clips ("Intro", "Intro/B-roll"). */
    public static List<String> folders(String projectPath) {
        List<String> folders = new ArrayList<>();
        scanInto(clipsDirectory(projectPath), "", new ArrayList<>(), folders);
        java.util.Collections.sort(folders, String.CASE_INSENSITIVE_ORDER);
        return folders;
    }

    private static void scanInto(File directory, String prefix, List<Item> items, List<String> folders) {
        File[] files = directory.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.getName().startsWith(".")) continue;
            String name = join(prefix, f.getName());
            if (f.isDirectory()) {
                if (folders != null) folders.add(name);
                scanInto(f, name, items, folders);
                continue;
            }
            Kind kind = Kind.ofName(f.getName());
            if (kind == Kind.OTHER) continue;
            items.add(new Item(name, f, kind, f.length(), f.lastModified()));
        }
    }

    // ---- folders (a file's name is its path inside Clips: "Intro/a.mp4") --------------------------------------

    public static String parentOf(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash);
    }

    public static String leafOf(String path) {
        return path.substring(path.lastIndexOf('/') + 1);
    }

    public static String join(String folder, String name) {
        return folder == null || folder.isEmpty() ? name : folder + "/" + name;
    }

    /** Makes {@code parent/name} under Clips and returns its path inside Clips. */
    public static String createFolder(String name, String parent, String projectPath) throws LibraryException {
        String clean = validatedName(name, "");
        File dir = new File(clipsDirectory(projectPath), join(parent, clean));
        if (dir.exists()) throw new LibraryException(I18n.f("There is already a folder or file called \"%s\" here.", clean));
        if (!dir.mkdirs()) throw new LibraryException(I18n.t("Couldn't create the folder."));
        return join(parent, clean);
    }

    /** Deletes a folder, everything in it and the preview files of those files. */
    public static void deleteFolder(String folder, String projectPath) {
        for (Item item : scan(projectPath)) {
            if (item.name.startsWith(folder + "/")) for (File preview : previewFiles(item.name, projectPath)) preview.delete();
        }
        deleteTree(new File(clipsDirectory(projectPath), folder));
        deleteTree(new File(previewDirectory(projectPath), folder));   // the mirrored folder in PreviewClips
    }

    private static void deleteTree(File f) {
        File[] kids = f.listFiles();
        if (kids != null) for (File k : kids) deleteTree(k);
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }

    /** The name a file would have in another folder. */
    public static String movedName(String name, String folder) {
        return join(folder, leafOf(name));
    }

    // ---- names -----------------------------------------------------------------------------------

    static String extensionOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 && dot < fileName.length() - 1 ? fileName.substring(dot + 1) : "";
    }

    static String stemOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        return dot > 0 ? fileName.substring(0, dot) : fileName;
    }

    /**
     * The name for the rename field: trimmed, characters file systems reject replaced by "_", leading dots
     * dropped, and the file's own extension kept. {@code typed} is the name WITHOUT the extension, though a
     * typed extension that matches is tolerated.
     */
    public static String validatedName(String typed, String extension) throws LibraryException {
        String stem = typed == null ? "" : typed.trim();
        String ext = extension == null ? "" : extension;
        if (!ext.isEmpty() && stem.toLowerCase(Locale.ROOT).endsWith("." + ext.toLowerCase(Locale.ROOT))) {
            stem = stem.substring(0, stem.length() - ext.length() - 1);
        }
        StringBuilder clean = new StringBuilder();
        for (char c : stem.toCharArray()) {
            boolean forbidden = "/\\:*?\"<>|".indexOf(c) >= 0 || Character.isISOControl(c);
            clean.append(forbidden ? '_' : c);
        }
        stem = clean.toString().trim();
        while (stem.startsWith(".")) stem = stem.substring(1);
        if (stem.isEmpty()) throw new LibraryException(I18n.t("The name can't be empty."));
        return ext.isEmpty() ? stem : stem + "." + ext;
    }

    /** What a file name can't have in it on one of the systems a project can be opened on. */
    private static final String FORBIDDEN = "/\\:*?\"<>|";

    /**
     * The new name (its path inside Clips) for the media called {@code oldName}, from what the user typed as the clip's name. The folder
     * and the extension never change, and may be typed or left out. Nothing is put right behind the user's back: a name that can't be used
     * is refused, with the reason.
     */
    public static String typedMediaName(String oldName, String typed) throws LibraryException {
        String folder = parentOf(oldName), ext = extensionOf(leafOf(oldName));
        String stem = typed == null ? "" : typed.trim();
        if (!folder.isEmpty() && stem.startsWith(folder + "/")) stem = stem.substring(folder.length() + 1);
        if (!ext.isEmpty() && stem.toLowerCase(Locale.ROOT).endsWith("." + ext.toLowerCase(Locale.ROOT))) {
            stem = stem.substring(0, stem.length() - ext.length() - 1);
        }
        if (stem.trim().isEmpty()) throw new LibraryException(I18n.t("The name can't be empty."));
        for (char c : stem.toCharArray()) {
            if (FORBIDDEN.indexOf(c) >= 0 || Character.isISOControl(c)) throw new LibraryException(I18n.t("A file name can't contain / \\ : * ? \" < > |"));
        }
        if (stem.startsWith(".")) throw new LibraryException(I18n.t("A file name can't start with a dot."));
        String leaf = ext.isEmpty() ? stem : stem + "." + ext;
        if (leaf.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > 200) throw new LibraryException(I18n.t("The name is too long."));
        return join(folder, leaf);
    }

    /** "name.ext" if free, otherwise "name (1).ext", "name (2).ext"... */
    public static String uniqueName(String name, File directory) {
        if (!new File(directory, name).exists()) return name;
        String ext = extensionOf(name), stem = stemOf(name);
        for (int i = 1; ; i++) {
            String candidate = ext.isEmpty() ? stem + " (" + i + ")" : stem + " (" + i + ")." + ext;
            if (!new File(directory, candidate).exists()) return candidate;
        }
    }

    /**
     * A copy of a media file next to it ("a copy.mp4", "a copy (1).mp4"...) as a real file in Clips; returns its name. For media kept as a
     * pointer, {@code source} is the original file, so this also makes a local copy of it.
     */
    public static String duplicate(String name, File source, String projectPath) throws LibraryException {
        String folder = parentOf(name), leaf = leafOf(name);
        File directory = folder.isEmpty() ? clipsDirectory(projectPath) : new File(clipsDirectory(projectPath), folder);
        if (!source.isFile()) throw new LibraryException(I18n.t("The file is missing, so it can't be copied."));
        if (!directory.isDirectory() && !directory.mkdirs()) throw new LibraryException(I18n.t("Couldn't open the project's Clips folder."));
        String ext = extensionOf(leaf), stem = stemOf(leaf);
        String unique = uniqueName(ext.isEmpty() ? stem + " copy" : stem + " copy." + ext, directory);
        copy(source, new File(directory, unique));
        return join(folder, unique);
    }

    // ---- import ---------------------------------------------------------------------------------------

    /**
     * Copies a file into Clips and returns the name it has there. The same file imported again (same name AND
     * same size) is reused; a DIFFERENT file whose name is taken becomes "name (1).ext" rather than silently
     * standing in for the old one (and so changing every clip that uses it).
     */
    public static String copyIn(File source, String projectPath) throws LibraryException {
        return copyIn(source, projectPath, "");
    }

    /** Same, into a folder under Clips; the returned name is the path inside Clips ("Intro/a.mp4"). */
    public static String copyIn(File source, String projectPath, String folder) throws LibraryException {
        return copyIn(source, projectPath, folder, safeFileName(source.getName()));
    }

    /** Same, under a name of the caller's choosing (already made safe). */
    public static String copyIn(File source, String projectPath, String folder, String safeName) throws LibraryException {
        File directory = folder == null || folder.isEmpty() ? clipsDirectory(projectPath) : new File(clipsDirectory(projectPath), folder);
        if (!directory.isDirectory() && !directory.mkdirs()) throw new LibraryException(I18n.t("Couldn't open the project's Clips folder."));
        String name = safeName;   // the same name for the same file, so re-importing still reuses it
        File target = new File(directory, name);
        if (target.exists()) {
            if (sameLocation(source, target) || target.length() == source.length()) return join(folder, name);
            String unique = uniqueName(name, directory);
            copy(source, new File(directory, unique));
            return join(folder, unique);
        }
        copy(source, target);
        return join(folder, name);
    }

    /**
     * A file name that every tool in the pipeline (ffmpeg command lines, the preview worker, the exporter) can open:
     * letters of any script, digits, spaces and . _ - ( ) [ ] stay (so "Cảnh đẹp.mp4" is untouched); emoji and other
     * symbols, control characters and characters a file system rejects are dropped. A name left with nothing becomes "media".
     */
    public static String safeFileName(String name) {
        String normalized = java.text.Normalizer.normalize(name == null ? "" : name, java.text.Normalizer.Form.NFC);
        int dot = normalized.lastIndexOf('.');
        String stem = dot > 0 ? normalized.substring(0, dot) : normalized;
        String ext = dot > 0 ? normalized.substring(dot + 1) : "";
        stem = cleanPart(stem).replaceAll("^[ .]+|[ .]+$", "");
        ext = cleanPart(ext).replace(" ", "");
        if (stem.isEmpty()) stem = "media";
        return ext.isEmpty() ? stem : stem + "." + ext;
    }

    private static String cleanPart(String text) {
        StringBuilder out = new StringBuilder();
        text.codePoints().forEach(cp -> {
            if (cp == '\u200D' || cp == '\u20E3' || (cp >= 0xFE00 && cp <= 0xFE0F)) return;   // emoji joiners / variation selectors
            if (Character.isLetterOrDigit(cp) || "._-()[]".indexOf(cp) >= 0) out.appendCodePoint(cp);
            else if (Character.isWhitespace(cp) || cp == '\u00A0') out.append(' ');
            else if (Character.getType(cp) == Character.NON_SPACING_MARK || Character.getType(cp) == Character.COMBINING_SPACING_MARK) out.appendCodePoint(cp);
        });
        return out.toString().replaceAll(" {2,}", " ");
    }

    private static boolean sameLocation(File a, File b) {
        try {
            return a.getCanonicalFile().equals(b.getCanonicalFile());
        } catch (IOException e) {
            return false;
        }
    }

    /** One file to import and the folder of the library it goes to. */
    public static final class Incoming {
        public final File file;
        public final String folder;

        Incoming(File file, String folder) {
            this.file = file;
            this.folder = folder;
        }
    }

    /**
     * What an import of {@code chosen} brings into {@code folder}: the files as they are, and for a folder every media file in it and in
     * the folders inside it, each going to a folder of the same name. Hidden files and files that aren't media are left out of folders.
     */
    public static List<Incoming> incoming(List<File> chosen, String folder) {
        List<Incoming> out = new ArrayList<>();
        for (File f : chosen) {
            if (f.isDirectory()) walk(f, join(folder, folderName(f)), new HashSet<>(), out);
            else out.add(new Incoming(f, folder));
        }
        return out;
    }

    /** {@code path}: the real folders above this one, so a link that leads back up is not followed for ever. */
    private static void walk(File directory, String folder, Set<File> path, List<Incoming> out) {
        File real;
        try { real = directory.getCanonicalFile(); } catch (IOException e) { return; }
        File[] files = directory.listFiles();
        if (files == null || !path.add(real)) return;
        java.util.Arrays.sort(files, (a, b) -> naturalCompare(a.getName(), b.getName()));
        for (File f : files) if (!f.getName().startsWith(".") && f.isFile() && Kind.ofName(f.getName()) != Kind.OTHER) out.add(new Incoming(f, folder));
        for (File f : files) if (!f.getName().startsWith(".") && f.isDirectory()) walk(f, join(folder, folderName(f)), path, out);
        path.remove(real);
    }

    /** A folder's name as {@link #safeFileName} would have it; its dots are no extension. */
    private static String folderName(File directory) {
        String name = cleanPart(java.text.Normalizer.normalize(directory.getName(), java.text.Normalizer.Form.NFC)).trim();
        while (name.startsWith(".")) name = name.substring(1);
        return name.isEmpty() ? "Folder" : name;
    }

    static void copy(File source, File destination) throws LibraryException {
        try {
            Files.copy(source.toPath(), destination.toPath(), StandardCopyOption.COPY_ATTRIBUTES);
        } catch (IOException e) {
            throw new LibraryException(I18n.f("Couldn't copy %s: %s", source.getName(), e.getMessage()), e);
        }
    }

    // ---- proxies, rename, delete, replace ---------------------------------------------------------------

    /**
     * The preview files in PreviewClips that belong to a clip file: they sit in the same sub-folder as the clip file does in Clips,
     * with the same base name, plus "<name>.jpg" (the thumbnail).
     */
    public static List<File> previewFiles(String name, String projectPath) {
        List<File> found = new ArrayList<>();
        String rel = PreviewMedia.nested(name);
        File dir = new File(previewDirectory(projectPath), parentOf(rel));
        File[] files = dir.listFiles();
        if (files == null) return found;
        String leaf = leafOf(rel);
        String stem = stemOf(leaf);
        for (File f : files) {
            if (f.isDirectory() || f.getName().startsWith(".")) continue;
            if (f.getName().equals(leaf + ".jpg") || stemOf(f.getName()).equals(stem)) found.add(f);
        }
        return found;
    }

    private static File renamedPreview(String projectPath, File preview, String oldName, String newName) {
        String fileName = preview.getName();
        String oldLeaf = leafOf(PreviewMedia.nested(oldName)), newRel = PreviewMedia.nested(newName), newLeaf = leafOf(newRel);
        String renamed = fileName.equals(oldLeaf + ".jpg") ? newLeaf + ".jpg"
                : stemOf(newLeaf) + (extensionOf(fileName).isEmpty() ? "" : "." + extensionOf(fileName));
        // it follows the clip file into its new folder
        return new File(new File(previewDirectory(projectPath), parentOf(newRel)), renamed);
    }

    public static void rename(String oldName, String newName, String projectPath) throws LibraryException {
        File directory = clipsDirectory(projectPath);
        File source = new File(directory, oldName), target = new File(directory, newName);
        MediaLinks links = MediaLinks.of(projectPath);
        boolean pointer = !source.exists() && links.isLink(oldName);
        if (!source.exists() && !pointer) throw new LibraryException(I18n.f("\"%s\" is no longer in the project.", oldName));
        if (pointer) {                                // only the name changes; the original file isn't touched
            if (links.nameTaken(newName)) throw new LibraryException(I18n.f("There is already a file called \"%s\".", newName));
            links.rename(oldName, newName);
            followRename(oldName, newName, projectPath);
            return;
        }

        // On a case-insensitive disk "clip.MP4" -> "clip.mp4" looks like an existing file: go through a temporary
        // name. Any other existing target is a real clash.
        boolean caseOnly = oldName.equalsIgnoreCase(newName);
        if (!caseOnly && target.exists()) throw new LibraryException(I18n.f("There is already a file called \"%s\".", newName));

        try {
            File targetParent = target.getParentFile();
            if (targetParent != null && !targetParent.isDirectory()) targetParent.mkdirs();
            if (caseOnly) {
                File temporary = new File(source.getParentFile(), ".rename-" + System.nanoTime());
                Files.move(source.toPath(), temporary.toPath());
                Files.move(temporary.toPath(), target.toPath());
            } else {
                Files.move(source.toPath(), target.toPath());
            }
        } catch (IOException e) {
            throw new LibraryException(I18n.f("Couldn't rename the file: %s", e.getMessage()), e);
        }
        followRename(oldName, newName, projectPath);
    }

    /**
     * What is named after a media file goes along with it: its preview files, the cleaned copies of its sound, its reversed copy and its
     * cut-outs with their brush strokes. Another media file with the same name but another extension shares some of them: those are copied.
     */
    private static void followRename(String oldName, String newName, String projectPath) {
        String oldRel = PreviewMedia.nested(oldName), newRel = PreviewMedia.nested(newName);
        String oldStem = stemOf(leafOf(oldRel)), newStem = stemOf(leafOf(newRel));
        boolean shared = false;
        for (Item other : scan(projectPath)) {
            if (!other.name.equals(newName) && stemOf(leafOf(other.name)).equals(oldStem) && parentOf(other.name).equals(parentOf(oldName))) shared = true;
        }
        for (File preview : previewFiles(oldName, projectPath)) follow(preview, renamedPreview(projectPath, preview, oldName, newName), false);
        File[] sounds = new File(previewDirectory(projectPath), parentOf(oldRel)).listFiles((d, n) -> n.startsWith(oldStem + ".vc-"));
        if (sounds != null) for (File f : sounds) {
            follow(f, new File(new File(previewDirectory(projectPath), parentOf(newRel)), newStem + f.getName().substring(oldStem.length())), shared);
        }
        follow(new File(clipsDirectory(projectPath), ReverseMap.cacheName(oldName)), new File(clipsDirectory(projectPath), ReverseMap.cacheName(newName)), false);
        String oldBase = Clip.cutoutBaseOf(oldName), newBase = Clip.cutoutBaseOf(newName);
        File[] cutouts = new File(projectPath, "Cutouts").listFiles((d, n) -> n.startsWith(oldBase + "_cutout") || n.startsWith(oldBase + "_strokes_"));
        if (cutouts != null) for (File f : cutouts) follow(f, new File(f.getParentFile(), newBase + f.getName().substring(oldBase.length())), shared);
    }

    private static void follow(File from, File to, boolean copy) {
        if (from.equals(to) || !from.exists() || (copy && from.isDirectory())) return;
        try {
            if (to.getParentFile() != null) to.getParentFile().mkdirs();
            boolean same = to.exists() && Files.isSameFile(from.toPath(), to.toPath());   // only upper / lower case changes
            if (!same && to.isDirectory()) deleteTree(to);
            if (copy && !same) Files.copy(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);
            else if (same) {                                                    // moving a file onto itself does nothing: by way of another name
                File temporary = new File(from.getParentFile(), ".rename-" + System.nanoTime());
                Files.move(from.toPath(), temporary.toPath());
                Files.move(temporary.toPath(), to.toPath());
            }
            else Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING);   // over a stale one of an older file
        } catch (IOException ignored) {
            // one that can't follow is made again from the original
        }
    }

    public static void delete(String name, String projectPath) {
        MediaLinks.of(projectPath).remove(name);     // a pointer goes; the original file is never touched
        new File(clipsDirectory(projectPath), name).delete();
        for (File preview : previewFiles(name, projectPath)) preview.delete();
    }

    /**
     * Puts {@code source} in the project in place of {@code oldName} and returns the name clips should use now.
     * A file with the SAME name overwrites the old one (its old proxies are dropped, they are stale); a different
     * name is imported like any file and the caller deletes the old one once the clips point at the new one.
     */
    public static String replace(String oldName, File source, String projectPath) throws LibraryException {
        File directory = clipsDirectory(projectPath);
        File oldFile = new File(directory, oldName);
        MediaLinks links = MediaLinks.of(projectPath);
        if (!oldFile.exists() && links.isLink(oldName)) {
            // the old media is a pointer: the new file is brought in the way the project imports (a pointer or a copy) under its own name
            if (sameLocation(source, new File(links.linkPath(oldName)))) throw new LibraryException(I18n.t("That is the file already in the project."));
            links.remove(oldName);
            return links.copyImports() ? copyIn(source, projectPath, parentOf(oldName))
                    : linkIn(source, projectPath, parentOf(oldName), 0);
        }
        if (sameLocation(source, oldFile)) throw new LibraryException(I18n.t("That is the file already in the project."));

        if (source.getName().equalsIgnoreCase(oldName)) {
            File temporary = new File(directory, ".replace-" + System.nanoTime());
            copy(source, temporary);
            try {
                Files.move(temporary.toPath(), oldFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            } catch (IOException e) {
                temporary.delete();
                throw new LibraryException(I18n.f("Couldn't replace the file: %s", e.getMessage()), e);
            }
            for (File preview : previewFiles(oldName, projectPath)) preview.delete();
            return oldName;
        }
        return copyIn(source, projectPath, parentOf(oldName));
    }

    // ---- solid colour ---------------------------------------------------------------------------------

    public static final int SOLID_WIDTH = 1920, SOLID_HEIGHT = 1080;

    /**
     * A solid-colour PNG (transparency kept) named like Android's: solid_color_0.png, solid_color_1.png...
     * 1920x1080 so that, as an image clip, it fills a 16:9 canvas without being scaled up.
     */
    public static String createSolidColorImage(Color color, String projectPath) throws LibraryException {
        File directory = clipsDirectory(projectPath);
        if (!directory.isDirectory() && !directory.mkdirs()) throw new LibraryException(I18n.t("Couldn't open the project's Clips folder."));
        int index = 0;
        String name;
        do {
            name = "solid_color_" + index++ + ".png";
        } while (new File(directory, name).exists());

        BufferedImage image = new BufferedImage(SOLID_WIDTH, SOLID_HEIGHT, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = image.createGraphics();
        try {
            g.setComposite(java.awt.AlphaComposite.Src); // write the colour AND its alpha, don't blend with nothing
            g.setColor(color);
            g.fillRect(0, 0, SOLID_WIDTH, SOLID_HEIGHT);
        } finally {
            g.dispose();
        }
        try {
            if (!ImageIO.write(image, "png", new File(directory, name))) throw new LibraryException(I18n.t("Couldn't save the image."));
        } catch (IOException e) {
            throw new LibraryException(I18n.f("Couldn't save the image: %s", e.getMessage()), e);
        }
        return name;
    }

    // ---- usage on the timeline ------------------------------------------------------------------------------

    private static boolean isFileClip(Clip clip) {
        return clip.type == ClipType.VIDEO || clip.type == ClipType.IMAGE || clip.type == ClipType.AUDIO;
    }

    public static boolean usesFile(Clip clip, String name) {
        return clip.isMedia() && name.equals(clip.getClipName());
    }

    /** The pictures and models in a 3D scene clip. */
    public static Collection<String> sceneFiles(Clip clip) {
        return clip.type == ClipType.SCENE_3D && clip.sceneConfig != null ? com.vanvatcorporation.doubleclips.scene3d.Scene3d.parse(clip.sceneConfig).files() : java.util.Collections.emptyList();
    }

    /** Is the file in a 3D scene? Deleting it leaves the scene without it; the clip stays. */
    public static boolean inScene(Timeline timeline, String name) {
        for (Track track : timeline.tracks) for (Clip clip : track.clips) if (sceneFiles(clip).contains(name)) return true;
        return false;
    }

    /** How many clips use each file, by file name. */
    public static Map<String, Integer> usage(Timeline timeline) {
        Map<String, Integer> counts = new HashMap<>();
        for (Track track : timeline.tracks) {
            for (Clip clip : track.clips) {
                if (isFileClip(clip)) counts.merge(clip.getClipName(), 1, Integer::sum);
                for (String file : sceneFiles(clip)) counts.merge(file, 1, Integer::sum);
            }
        }
        return counts;
    }

    public enum Filter { ALL, VIDEO, IMAGE, AUDIO, UNUSED }

    public enum Sort { NEWEST, NAME, SIZE }

    public static List<Item> visible(List<Item> items, Filter filter, Sort sort, Map<String, Integer> usage) {
        List<Item> list = new ArrayList<>();
        for (Item item : items) {
            boolean show;
            switch (filter) {
                case VIDEO: show = item.kind == Kind.VIDEO; break;
                case IMAGE: show = item.kind == Kind.IMAGE; break;
                case AUDIO: show = item.kind == Kind.AUDIO; break;
                case UNUSED: show = usage.getOrDefault(item.name, 0) == 0; break;
                default: show = true;
            }
            if (show) list.add(item);
        }
        switch (sort) {
            case NAME: list.sort((a, b) -> naturalCompare(a.name, b.name)); break;
            case SIZE: list.sort(Comparator.comparingLong((Item i) -> i.bytes).reversed()); break;
            default: list.sort(Comparator.comparingLong((Item i) -> i.modified).reversed());
        }
        return list;
    }

    public static List<Item> unused(List<Item> items, Map<String, Integer> usage) {
        return visible(items, Filter.UNUSED, Sort.NAME, usage);
    }

    /** "clip2" before "clip10", ignoring case. */
    static int naturalCompare(String a, String b) {
        int i = 0, j = 0;
        while (i < a.length() && j < b.length()) {
            char x = a.charAt(i), y = b.charAt(j);
            if (Character.isDigit(x) && Character.isDigit(y)) {
                int si = i, sj = j;
                while (i < a.length() && Character.isDigit(a.charAt(i))) i++;
                while (j < b.length() && Character.isDigit(b.charAt(j))) j++;
                String na = a.substring(si, i).replaceFirst("^0+(?=.)", ""), nb = b.substring(sj, j).replaceFirst("^0+(?=.)", "");
                if (na.length() != nb.length()) return Integer.compare(na.length(), nb.length());
                int c = na.compareTo(nb);
                if (c != 0) return c;
            } else {
                int c = Character.compare(Character.toLowerCase(x), Character.toLowerCase(y));
                if (c != 0) return c;
                i++;
                j++;
            }
        }
        return Integer.compare(a.length() - i, b.length() - j);
    }

    // ---- timeline updates that go with file operations ---------------------------------------------------------

    /** Points every clip that used {@code oldName} at {@code newName}. Returns how many. */
    public static int renameInTimeline(Timeline timeline, String oldName, String newName) {
        int changed = 0;
        for (Track track : timeline.tracks) {
            for (Clip clip : track.clips) {
                if (sceneFiles(clip).contains(oldName)) {
                    com.vanvatcorporation.doubleclips.scene3d.Scene3d scene = com.vanvatcorporation.doubleclips.scene3d.Scene3d.parse(clip.sceneConfig);
                    scene.renameFile(oldName, newName);
                    clip.sceneConfig = scene.toJson();
                    changed++;
                }
                if (usesFile(clip, oldName)) {
                    clip.setClipName(newName);
                    if (ReverseMap.cacheName(oldName).equals(clip.reversedCopy)) clip.reversedCopy = ReverseMap.cacheName(newName);
                    changed++;
                }
            }
        }
        return changed;
    }

    /** Removes every clip that uses any of {@code names} (their file is going away). Returns how many. */
    public static int removeClipsUsing(Timeline timeline, Collection<String> names) {
        int removed = 0;
        for (Track track : timeline.tracks) {
            List<Clip> doomed = new ArrayList<>();
            for (Clip clip : track.clips) {
                for (String name : names) {
                    if (usesFile(clip, name)) {
                        doomed.add(clip);
                        break;
                    }
                }
            }
            for (Clip clip : doomed) track.removeClip(clip);
            removed += doomed.size();
        }
        timeline.recalculateDuration();
        return removed;
    }

    /** What a replacement file turned out to be (read by the caller; this class never opens media). */
    public static final class Probe {
        public final Kind kind;
        public final float duration;
        public final int width, height;
        public final boolean hasAudio;

        public Probe(Kind kind, float duration, int width, int height, boolean hasAudio) {
            this.kind = kind;
            this.duration = duration;
            this.width = width;
            this.height = height;
            this.hasAudio = hasAudio;
        }
    }

    /**
     * Points a clip at a new file, keeping its place on the timeline. A new file shorter than the clip's trim
     * shortens the clip to fit. Returns true when the clip had to be shortened.
     */
    public static boolean repoint(Clip clip, String name, Probe info) {
        clip.setClipName(name);
        boolean shortened = false;
        if (info.kind == Kind.VIDEO || info.kind == Kind.AUDIO) {
            float source = info.duration;
            clip.originalDuration = source;
            if (clip.startClipTrim >= source - 0.1f) clip.startClipTrim = 0f;
            float room = Math.max(0.1f, source - clip.startClipTrim);
            double used = clip.timeMapSnapshot().sourceOffset(clip.duration);   // seconds of the file the clip plays at its speed
            if (used > room + 0.0005) {
                clip.duration = (float) (clip.duration * room / used);
                used = clip.timeMapSnapshot().sourceOffset(clip.duration);
                shortened = true;
            }
            clip.endClipTrim = (float) Math.max(0, source - clip.startClipTrim - used);
        }
        if (info.kind != Kind.AUDIO) {
            if (clip.mediaWidth > 0 && clip.mediaHeight > 0) {   // a template's frame: it stays, the new picture is cut to it
                clip.mediaWidth = info.width;
                clip.mediaHeight = info.height;
            } else {
                clip.width = info.width;
                clip.height = info.height;
            }
        }
        if (info.kind == Kind.VIDEO) clip.isClipHasAudio = info.hasAudio;
        return shortened;
    }
}
