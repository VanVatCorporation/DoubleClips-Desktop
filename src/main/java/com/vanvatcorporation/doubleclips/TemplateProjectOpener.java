package com.vanvatcorporation.doubleclips;

import com.vanvatcorporation.doubleclips.constants.Constants;
import com.vanvatcorporation.doubleclips.data.AppSettings;
import com.vanvatcorporation.doubleclips.data.ProjectData;
import com.vanvatcorporation.doubleclips.data.ProjectRepository;
import com.vanvatcorporation.doubleclips.helper.ProjectRestore;
import com.vanvatcorporation.doubleclips.i18n.I18n;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.time.Duration;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

/** "Edit template" on the preview: the author's shared project ({@link TemplateProjectZip}) becomes a project of the viewer's own. */
public final class TemplateProjectOpener {

    private TemplateProjectOpener() { }

    public interface Progress {
        /** A negative fraction = working, no percentage. */
        void post(String text, double fraction);
    }

    /** Blocking. An existing project is never overwritten: the new one gets a free name. */
    public static ProjectData open(String link, File projectsDir, Progress progress, AtomicBoolean cancel) throws IOException {
        File zip = File.createTempFile("template-project", ".zip");
        try {
            download(link, zip, progress, cancel);
            ProjectRestore.Result restored = ProjectRestore.restore(zip, projectsDir, Constants.DEFAULT_PROJECT_PROPERTIES_FILENAME,
                    (f, entry) -> progress.post(I18n.t("Opening the project\u2026"), f), cancel);
            File folder = restored.folder;
            ProjectData project = null;
            if (new File(folder, Constants.DEFAULT_TIMELINE_FILENAME).isFile()) {
                // A list of linked files only means something on the device that made it: never follow someone else's.
                Files.deleteIfExists(new File(folder, MediaLinks.FILE_NAME).toPath());
                //noinspection ResultOfMethodCallIgnored
                new File(folder, "Clips/Temp/frames").mkdirs();
                //noinspection ResultOfMethodCallIgnored
                new File(folder, Constants.DEFAULT_PREVIEW_CLIP_DIRECTORY).mkdirs();
                MediaLinks.initNewProject(folder.getAbsolutePath(), AppSettings.getInstance().isImportCopiesMedia());
                try {
                    project = ProjectRepository.getInstance().adopt(folder);
                } catch (RuntimeException e) {
                    project = null;         // properties nobody can read
                }
            }
            if (project == null || project.isCreator()) {
                deleteFolder(folder);
                ProjectRepository.getInstance().refreshProjects();
                throw new IOException(I18n.t("There is no project in the template's file."));
            }
            return project;
        } finally {
            Files.deleteIfExists(zip.toPath());
        }
    }

    private static void download(String link, File target, Progress progress, AtomicBoolean cancel) throws IOException {
        progress.post(I18n.t("Downloading the project\u2026"), -1);
        HttpClient http = HttpClient.newBuilder().followRedirects(HttpClient.Redirect.NORMAL).connectTimeout(Duration.ofSeconds(20)).build();
        HttpResponse<InputStream> response;
        try {
            response = http.send(HttpRequest.newBuilder(URI.create(link)).timeout(Duration.ofSeconds(60)).GET().build(),
                    HttpResponse.BodyHandlers.ofInputStream());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new CancellationException(I18n.t("Stopped."));
        } catch (IllegalArgumentException e) {
            throw new IOException(I18n.t("The template's project address isn't valid."));
        }
        try (InputStream in = response.body(); OutputStream out = Files.newOutputStream(target.toPath())) {
            if (response.statusCode() < 200 || response.statusCode() > 299) {
                throw new IOException(I18n.f("The project couldn't be downloaded (error %d).", response.statusCode()));
            }
            long total = response.headers().firstValueAsLong("Content-Length").orElse(-1);
            byte[] buffer = new byte[128 * 1024];
            long done = 0;
            int n;
            while ((n = in.read(buffer)) > 0) {
                if (cancel != null && cancel.get()) throw new CancellationException(I18n.t("Stopped."));
                out.write(buffer, 0, n);
                done += n;
                String percent = total > 0 ? " " + Math.min(100, done * 100 / total) + "%" : "";
                progress.post(I18n.t("Downloading the project\u2026") + percent, total > 0 ? (double) done / total : -1);
            }
        }
    }

    private static void deleteFolder(File folder) {
        File[] children = folder.listFiles();
        if (children != null) for (File c : children) if (!Files.isSymbolicLink(c.toPath())) deleteFolder(c); else c.delete();
        //noinspection ResultOfMethodCallIgnored
        folder.delete();
    }
}
