package com.vanvatcorporation.doubleclips.data;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.vanvatcorporation.doubleclips.constants.Constants;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.Track;
import com.vanvatcorporation.doubleclips.FFmpegEdit;
import com.vanvatcorporation.doubleclips.helper.IOHelper;
import javafx.beans.property.ListProperty;
import javafx.beans.property.SimpleListProperty;
import javafx.collections.FXCollections;
import javafx.application.Platform;

import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import com.vanvatcorporation.doubleclips.helper.FileHelper;

public class ProjectRepository {
    private static ProjectRepository instance;
    private final ListProperty<ProjectData> projects = new SimpleListProperty<>(FXCollections.observableArrayList());
    private final Gson gson = new Gson();
    /** Timeline and settings go through ProjectGson, which keeps the keys this build does not know (another platform's). */
    private final Gson exposeGson = com.vanvatcorporation.doubleclips.ProjectGson.forSave();
    private final Gson loadGson = com.vanvatcorporation.doubleclips.ProjectGson.forLoad();

    private ProjectRepository() {
        refreshProjects();
    }

    public static synchronized ProjectRepository getInstance() {
        if (instance == null) {
            instance = new ProjectRepository();
        }
        return instance;
    }

    public ListProperty<ProjectData> projectsProperty() {
        return projects;
    }

    public void refreshProjects() {
        List<ProjectData> loadedProjects = new ArrayList<>();
        File projectsDir = Constants.getProjectsDirectory();
        File[] folders = projectsDir.listFiles(File::isDirectory);

        if (folders != null) {
            for (File folder : folders) {
                ProjectData data = loadProjectProperties(folder);
                if (data != null) {
                    loadedProjects.add(data);
                }
            }
        }

        // Sort by timestamp descending (newest first)
        loadedProjects.sort((a, b) -> Long.compare(b.getProjectTimestamp(), a.getProjectTimestamp()));
        
        Platform.runLater(() -> projects.setAll(loadedProjects));
    }

    /** Makes the project and returns it (null when its folder could not be made). */
    public ProjectData createNewProject(String title) {
        File projectsDir = Constants.getProjectsDirectory();
        File projectFolder = new File(projectsDir, title);
        
        // Ensure unique folder name if title exists
        int count = 1;
        while (projectFolder.exists()) {
            projectFolder = new File(projectsDir, title + " (" + count + ")");
            count++;
        }

        if (projectFolder.mkdirs()) {
            // Create subdirectories mirroring Android structure
            new File(projectFolder, Constants.DEFAULT_CLIP_DIRECTORY).mkdirs();
            new File(projectFolder, Constants.DEFAULT_CLIP_TEMP_DIRECTORY).mkdirs();
            new File(projectFolder, "Clips/Temp/frames").mkdirs();
            new File(projectFolder, Constants.DEFAULT_PREVIEW_CLIP_DIRECTORY).mkdirs();

            ProjectData data = new ProjectData(
                projectFolder.getAbsolutePath(),
                projectFolder.getName(),
                new Date().getTime(),
                0, // size
                0  // duration
            );

            saveProjectProperties(data);
            // the new project starts with the app's choice of copying imported media or pointing at it
            com.vanvatcorporation.doubleclips.MediaLinks.initNewProject(projectFolder.getAbsolutePath(),
                    AppSettings.getInstance().isImportCopiesMedia());
            refreshProjects();
            return data;
        }
        return null;
    }

    /** A package (creator) project: a folder with project.properties (kind creator) and the draft package. */
    public ProjectData createCreatorProject(String title) {
        File projectsDir = Constants.getProjectsDirectory();
        File projectFolder = new File(projectsDir, title);
        int count = 1;
        while (projectFolder.exists()) {
            projectFolder = new File(projectsDir, title + " (" + count + ")");
            count++;
        }
        if (!projectFolder.mkdirs()) return null;
        ProjectData data = new ProjectData(projectFolder.getAbsolutePath(), projectFolder.getName(), new Date().getTime(), 0, 0);
        data.setProjectKind("creator");
        try {
            Files.write(new File(projectFolder, com.vanvatcorporation.doubleclips.CreatorProject.FILE).toPath(),
                    com.vanvatcorporation.doubleclips.CreatorProject.create(projectFolder.getName(), null)
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch (IOException e) {
            e.printStackTrace();
            return null;
        }
        saveProjectProperties(data);
        refreshProjects();
        return data;
    }

    public void deleteProject(ProjectData project) {
        try {
            FileHelper.deleteDirectory(Paths.get(project.getProjectPath()));
            refreshProjects();
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public void cloneProject(ProjectData project) {
        try {
            Path source = Paths.get(project.getProjectPath());
            String cloneTitle = project.getProjectTitle() + "_clone";
            Path target = Paths.get(Constants.getProjectsDirectory().getAbsolutePath(), cloneTitle);

            // Unique target path
            int count = 1;
            while (Files.exists(target)) {
                target = Paths.get(Constants.getProjectsDirectory().getAbsolutePath(), cloneTitle + " (" + count + ")");
                count++;
            }

            FileHelper.copyDirectory(source, target);

            // Update metadata for the clone
            ProjectData cloneData = loadProjectProperties(target.toFile());
            if (cloneData != null) {
                cloneData.setProjectTitle(target.getFileName().toString());
                cloneData.setProjectTimestamp(new Date().getTime());
                cloneData.setProjectPath(target.toAbsolutePath().toString());
                saveProjectProperties(cloneData);
            }

            refreshProjects();
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public void renameProject(ProjectData project, String newTitle) {
        try {
            File oldDir = new File(project.getProjectPath());
            File newDir = new File(oldDir.getParent(), newTitle);

            if (oldDir.renameTo(newDir)) {
                project.setProjectPath(newDir.getAbsolutePath());
                project.setProjectTitle(newTitle);
                saveProjectProperties(project);
                refreshProjects();
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
    }

    public void recoverLegacyProject(File folder) {
        String baseName = folder.getName();
        String recoveredTitle = baseName + " [Recovered]";
        
        ProjectData data = new ProjectData(
            folder.getAbsolutePath(),
            recoveredTitle,
            new Date().getTime(),
            0, // size - will be updated later
            0  // duration - will be updated later
        );

        saveProjectProperties(data);
        refreshProjects();
    }

    /**
     * A project folder that came from somewhere else (a template's project): named after its folder, first in the list. Null when it
     * holds no readable project.
     */
    public ProjectData adopt(File projectFolder) {
        ProjectData data = loadProjectProperties(projectFolder);
        if (data == null) return null;
        data.setProjectTitle(projectFolder.getName());
        data.setProjectTimestamp(new Date().getTime());
        saveProjectProperties(data);
        refreshProjects();
        return data;
    }

    private ProjectData loadProjectProperties(File projectFolder) {
        File propsFile = new File(projectFolder, Constants.DEFAULT_PROJECT_PROPERTIES_FILENAME);
        if (!propsFile.exists()) return null;

        try (FileReader reader = new FileReader(propsFile)) {
            ProjectData data = gson.fromJson(reader, ProjectData.class);
            // Ensure path is updated to current machine context
            if (data != null) {
                data.setProjectPath(projectFolder.getAbsolutePath());
            }
            return data;
        } catch (IOException e) {
            e.printStackTrace();
            return null;
        }
    }

    private void saveProjectProperties(ProjectData data) {
        File propsFile = new File(data.getProjectPath(), Constants.DEFAULT_PROJECT_PROPERTIES_FILENAME);
        try (FileWriter writer = new FileWriter(propsFile)) {
            gson.toJson(data, writer);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    // ==========================================
    //  Timeline & Settings Persistence Hooks
    // ==========================================
    /** Writes the project now. False: it couldn't be written (the file on disk is still the last whole one). */
    public boolean saveTimeline(ProjectData data, Timeline timeline, VideoSettings settings) {
        return snapshot(data, timeline, settings).write();
    }

    /** The project as it is now is written in the background; {@code done} hears, on that thread, whether it worked. */
    public void saveTimelineLater(ProjectData data, Timeline timeline, VideoSettings settings, java.util.function.Consumer<Boolean> done) {
        Snapshot snapshot = snapshot(data, timeline, settings);
        writer.execute(() -> done.accept(snapshot.write()));
    }

    private final java.util.concurrent.ExecutorService writer = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "project-writer");
        t.setDaemon(true);
        return t;
    });
    private final java.util.concurrent.atomic.AtomicLong snapshots = new java.util.concurrent.atomic.AtomicLong();
    /** The number of the newest snapshot each project's files were written from; also the lock around writing them. */
    private final java.util.Map<String, Long> written = new java.util.HashMap<>();

    /** What the files of a project will hold. Taken on the thread that edits the project, written on any. */
    private final class Snapshot {
        private final long number = snapshots.incrementAndGet();
        private final String folder, settings, timeline;

        Snapshot(String folder, String settings, String timeline) {
            this.folder = folder;
            this.settings = settings;
            this.timeline = timeline;
        }

        boolean write() {
            synchronized (written) {
                if (written.getOrDefault(folder, 0L) > number) return true;   // something newer is in the file already
                try {
                    if (settings != null) writeWhole(new File(folder, Constants.DEFAULT_VIDEO_SETTINGS_FILENAME), settings);
                    writeWhole(new File(folder, Constants.DEFAULT_TIMELINE_FILENAME), timeline);
                    written.put(folder, number);
                    return true;
                } catch (IOException e) {
                    e.printStackTrace();
                    return false;
                }
            }
        }
    }

    private Snapshot snapshot(ProjectData data, Timeline timeline, VideoSettings settings) {
        // Prepare timeline mathematically
        timeline.recalculateDuration();
        timeline.ensureIds();   // every clip / track carries a stable id in the file (history and the MCP bridge name them by it)

        // Update Project Data matching Android tracking logic
        data.setProjectTimestamp(new Date().getTime());
        data.setProjectDuration((long) (timeline.duration * 1000));
        // The folder size (a walk over every file of the project), project.properties and the project list are bookkeeping for the
        // Home screen: done in the background, once for a burst of saves, instead of on every edit on the UI thread.
        scheduleBookkeeping(data);

        // Generate Preview Thumbnail
        Clip nearestClip = null;
        if (timeline != null && timeline.tracks != null) {
            for (Track track : timeline.tracks) {
                if (!track.clips.isEmpty()) {
                    nearestClip = track.clips.get(0);
                    break;
                }
            }
        }

        if (nearestClip != null) {
            String previewPath = IOHelper.CombinePath(data.getProjectPath(), "preview.png");
            if (nearestClip.type == ClipType.VIDEO || nearestClip.type == ClipType.IMAGE || nearestClip.type == ClipType.SCENE_3D) {
                float at = nearestClip.type == ClipType.VIDEO ? nearestClip.startClipTrim : 0;
                // An ffmpeg run per save was queued before; only when the picture would be a different one (or is missing).
                String wanted = nearestClip.getAbsolutePath(data) + "@" + at;
                if (!wanted.equals(previewMadeFrom.get(data.getProjectPath())) || !new File(previewPath).exists()) {
                    previewMadeFrom.put(data.getProjectPath(), wanted);
                    FFmpegEdit.generateThumbnail(nearestClip.getAbsolutePath(data), previewPath, at, -1, -1);
                }
            }
        }

        return new Snapshot(data.getProjectPath(), settings == null ? null : exposeGson.toJson(settings), exposeGson.toJson(timeline));
    }

    /** Written next to the file and moved over it: a crash in the middle leaves the old project, not half of the new one. */
    private static void writeWhole(File file, String text) throws IOException {
        java.nio.file.Path target = file.toPath(), part = target.resolveSibling(file.getName() + ".part");
        java.nio.file.Files.writeString(part, text, java.nio.charset.Charset.defaultCharset());
        try {
            java.nio.file.Files.move(part, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING, java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (java.nio.file.AtomicMoveNotSupportedException e) {
            java.nio.file.Files.move(part, target, java.nio.file.StandardCopyOption.REPLACE_EXISTING);
        }
    }

    /** What each project's preview.png was last made from (path@time), so a save does not remake the same picture. */
    private final java.util.Map<String, String> previewMadeFrom = new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.concurrent.ExecutorService bookkeeper = java.util.concurrent.Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "project-bookkeeping");
        t.setDaemon(true);
        return t;
    });
    private final java.util.Set<ProjectData> bookkeepingPending = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /** Folder size, project.properties and the project list, in the background; one run covers every save made before it starts. */
    private void scheduleBookkeeping(ProjectData data) {
        if (!bookkeepingPending.add(data)) return;   // a run for this project is already waiting
        bookkeeper.execute(() -> {
            bookkeepingPending.remove(data);
            try {
                data.setProjectSize(IOHelper.getFileSize(data.getProjectPath()));
                saveProjectProperties(data);
                refreshProjects();
            } catch (RuntimeException e) {
                e.printStackTrace();
            }
        });
    }

    /**
     * Settings-only save, mirroring Android's VideoSettings.saveSettings().
     * saveTimeline() also saves settings, but recalculates duration and
     * regenerates the preview thumbnail - unnecessary work for something like
     * just flipping the render-engine radio button.
     */
    public void saveVideoSettings(ProjectData data, VideoSettings settings) {
        File settingsFile = new File(data.getProjectPath(), Constants.DEFAULT_VIDEO_SETTINGS_FILENAME);
        try (FileWriter writer = new FileWriter(settingsFile)) {
            exposeGson.toJson(settings, writer);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }

    public Timeline loadTimeline(ProjectData data) {
        File timelineFile = new File(data.getProjectPath(), Constants.DEFAULT_TIMELINE_FILENAME);
        if (!timelineFile.exists()) {
            return new Timeline();
        }

        try (FileReader reader = new FileReader(timelineFile)) {
            Timeline timeline = loadGson.fromJson(reader, Timeline.class);
            if (timeline != null) {
                timeline.prepareAfterLoad();
                return timeline;
            }
        } catch (Exception e) {
            e.printStackTrace();
            // It opens empty, and the next save would write that over the file: what is in it is kept beside it.
            try {
                java.nio.file.Files.copy(timelineFile.toPath(), timelineFile.toPath().resolveSibling(timelineFile.getName() + ".corrupt-"
                        + new java.text.SimpleDateFormat("yyyyMMdd-HHmmss", java.util.Locale.ROOT).format(new Date())));
            } catch (IOException ignored) { }
        }
        return new Timeline();
    }

    public VideoSettings loadVideoSettings(ProjectData data) {
        File settingsFile = new File(data.getProjectPath(), Constants.DEFAULT_VIDEO_SETTINGS_FILENAME);
        if (!settingsFile.exists()) {
            return VideoSettings.createDefault();
        }

        try (FileReader reader = new FileReader(settingsFile)) {
            VideoSettings settings = loadGson.fromJson(reader, VideoSettings.class);
            if (settings != null) {
                return settings;
            }
        } catch (Exception e) {
            e.printStackTrace();
        }
        return VideoSettings.createDefault();
    }
}
