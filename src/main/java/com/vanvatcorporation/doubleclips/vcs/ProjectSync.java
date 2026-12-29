package com.vanvatcorporation.doubleclips.vcs;


import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.google.gson.JsonObject;
import com.vanvatcorporation.doubleclips.MediaLinks;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;
import com.vanvatcorporation.doubleclips.drive.DriveNode;
import com.vanvatcorporation.doubleclips.drive.OpenEditzClient;
import com.vanvatcorporation.doubleclips.mcp.McpEditor;
import com.vanvatcorporation.doubleclips.mcp.McpRegistry;
import javafx.application.Platform;

import java.io.File;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.function.Consumer;

/** Which Drive folder a project's history lives in, its media files, and "bring both sides to the same version". */
public final class ProjectSync {
    private ProjectSync() {}

    // ---- the folder in the Drive ---------------------------------------------------------------------

    /** Where this project's remote copy is: the folder it was linked to, else the one named after the project. */
    public static DriveRemote remote(OpenEditzClient client, VcsStore store, String projectTitle) {
        JsonObject info = store.remoteInfo();
        JsonObject d = info.has("drive") && info.get("drive").isJsonObject() ? info.getAsJsonObject("drive") : new JsonObject();
        return new DriveRemote(client, projectTitle, Canon.str(d, "id"), d.has("shared") && d.get("shared").getAsBoolean());
    }

    /** Remembers the folder by id, so renaming the project or the folder does not lose it. */
    public static void link(VcsStore store, DriveNode folder) {
        JsonObject info = store.remoteInfo();
        JsonObject d = new JsonObject();
        d.addProperty("id", folder.id);
        d.addProperty("shared", !"owner".equals(folder.myRole));
        info.add("drive", d);
        store.setRemoteInfo(info);
    }

    /** The id of the folder a project is linked to, or null. */
    public static String linkedId(File projectDir) {
        JsonObject info = new VcsStore(projectDir).remoteInfo();
        return info.has("drive") && info.get("drive").isJsonObject() ? Canon.str(info.getAsJsonObject("drive"), "id") : null;
    }

    // ---- the project on the local network this one is a copy of -------------------------------------------

    /** The name of the remote a guest's copy has ({@link VcsStore#VcsStore(File, String)}); a host's own is "lan-host". */
    public static final String LAN = "lan", LAN_HOST = "lan-host";

    public static void linkLan(File projectDir, String shareId) {
        VcsStore store = new VcsStore(projectDir, LAN);
        JsonObject info = store.remoteInfo();
        info.addProperty("share", shareId);
        store.setRemoteInfo(info);
    }

    /** The id of the project somebody hosted that this one is a copy of, or null. */
    public static String linkedLanId(File projectDir) { return Canon.str(new VcsStore(projectDir, LAN).remoteInfo(), "share"); }

    public static boolean canEdit(DriveNode folder) { return !"viewer".equals(folder.myRole); }

    // ---- media ---------------------------------------------------------------------------------------

    private static boolean hasMedia(Clip c) {
        return (c.type == ClipType.VIDEO || c.type == ClipType.AUDIO || c.type == ClipType.IMAGE) && c.getClipName() != null && !c.getClipName().isEmpty();
    }

    /** The media the project uses, by the name the project gives it, to the file on this computer (only the ones that exist). */
    public static Map<String, File> mediaFiles(String projectPath, Timeline timeline) {
        Map<String, File> out = new LinkedHashMap<>();
        for (Track t : timeline.tracks) for (Clip c : t.clips) {
            if (!hasMedia(c) || out.containsKey(c.getClipName())) continue;
            File f = MediaLinks.resolveFile(projectPath, c.getClipName());
            if (f != null && f.isFile()) out.put(c.getClipName(), f);
        }
        return out;
    }

    /** Where media this computer lacks would be written: the project's own Clips folder, under the same name. */
    public static Map<String, File> mediaTargets(String projectPath, Timeline timeline) {
        Map<String, File> out = new LinkedHashMap<>();
        for (Track t : timeline.tracks) for (Clip c : t.clips) {
            if (!hasMedia(c) || out.containsKey(c.getClipName())) continue;
            File f = MediaLinks.resolveFile(projectPath, c.getClipName());
            File target = insideClips(projectPath, c.getClipName());
            if (target != null && (f == null || !f.exists())) out.put(c.getClipName(), target);
        }
        return out;
    }

    /** The file {@code name} (a path inside Clips) stands for, or null when it would land outside Clips (a name from the remote is not trusted). */
    private static File insideClips(String projectPath, String name) {
        java.nio.file.Path clips = new File(projectPath, "Clips").toPath().toAbsolutePath().normalize();
        try {
            java.nio.file.Path p = clips.resolve(name).normalize();
            return p.startsWith(clips) && !p.equals(clips) ? p.toFile() : null;
        } catch (java.nio.file.InvalidPathException e) { return null; }
    }

    // ---- both sides to the same version ----------------------------------------------------------------

    /** The project was closed while a job was running. */
    public static final class ClosedException extends IOException { ClosedException() { super(I18n.t("The project was closed.")); } }

    /** Runs {@code work} on the UI thread and waits for it (from a worker thread). The live project is only touched in here. */
    public static <T> T onFx(McpEditor editor, Callable<T> work) throws IOException {
        FutureTask<T> task = new FutureTask<>(() -> {
            if (!McpRegistry.all().contains(editor)) throw new ClosedException();
            return work.call();
        });
        Platform.runLater(task);
        try { return task.get(); }
        catch (InterruptedException e) { Thread.currentThread().interrupt(); throw new java.io.InterruptedIOException("Interrupted"); }
        catch (ExecutionException e) {
            if (e.getCause() instanceof IOException io) throw io;
            if (e.getCause() instanceof RuntimeException re) throw re;
            throw new IOException(e.getCause());
        }
    }

    /**
     * Downloads and merges what the remote has, then uploads what it lacks (media too), until both are the same. Call it from a worker thread.
     * Returns what this computer had that the remote did not before (as a live change set, see LiveDoc), to hand to people already editing live.
     */
    public static Map<String, com.google.gson.JsonElement> syncBoth(McpEditor editor, Vcs vcs, VcsRemote remote, boolean upload, Consumer<String> say) throws IOException {
        for (int round = 0; ; round++) {
            remote.fetch(null, null, say);
            Map<String, com.google.gson.JsonElement> mine = onFx(editor, () -> {
                Timeline tl = editor.mcpTimeline();
                vcs.autoSnapshot(tl, editor.mcpVideoSettings(), "Saved before syncing", VcsAuthor.current());
                String theirs = vcs.store().remoteTip(vcs.currentBranch());
                Snap before = theirs == null ? null : vcs.store().snap(vcs.store().commit(theirs));
                if (remote.applyFetched(tl, editor.mcpVideoSettings(), VcsAuthor.current()) != null) {
                    editor.mcpHistory().clear();
                    editor.mcpRefresh();
                }
                return before == null ? new TreeMap<>() : LiveDoc.diff(LiveDoc.flatten(before), LiveDoc.flatten(Snap.of(tl, editor.mcpVideoSettings())));
            });
            Map<String, File> missing = onFx(editor, () -> mediaTargets(editor.mcpProjectPath(), editor.mcpTimeline()));
            if (!missing.isEmpty() && remote.downloadMissingMedia(missing, say) > 0) onFx(editor, () -> { editor.mcpRefresh(); return null; });
            if (!upload) return new TreeMap<>();
            Map<String, File> media = onFx(editor, () -> mediaFiles(editor.mcpProjectPath(), editor.mcpTimeline()));
            try { remote.push(media, say); return mine; }
            catch (VcsRemote.RemoteAheadException e) { if (round >= 4) throw e; }   // somebody was faster: take theirs in and try again
        }
    }
}
