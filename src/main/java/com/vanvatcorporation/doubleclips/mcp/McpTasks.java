package com.vanvatcorporation.doubleclips.mcp;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.vanvatcorporation.doubleclips.ExportFormat;
import com.vanvatcorporation.doubleclips.ProjectLibrary;
import com.vanvatcorporation.doubleclips.TranslatePlan;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;
import com.vanvatcorporation.doubleclips.drive.DriveError;
import com.vanvatcorporation.doubleclips.drive.SttClient;
import com.vanvatcorporation.doubleclips.drive.TranslateClient;
import com.vanvatcorporation.doubleclips.history.Command;
import com.vanvatcorporation.doubleclips.history.CompositeCommand;
import com.vanvatcorporation.doubleclips.history.RenameMediaCommand;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.ui.CaptionsPanel;
import com.vanvatcorporation.doubleclips.ui.TranslatePanel;
import com.vanvatcorporation.doubleclips.ui.components.QuotaUi;
import javafx.application.Platform;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static com.vanvatcorporation.doubleclips.mcp.McpArgs.*;
import static com.vanvatcorporation.doubleclips.mcp.McpWriteTools.obj;
import static com.vanvatcorporation.doubleclips.mcp.McpWriteTools.p;

/**
 * The tools the user is asked about every time ({@link McpPermission}): importing, exporting, moving media files, captions and
 * translation. They go through the same windows and panels the user has, and can take minutes, so a call that isn't over in
 * {@link #WAIT_SECONDS} answers with a task id to ask about with check_task. Called on a server thread, never the FX thread.
 */
final class McpTasks {
    private McpTasks() {}

    static final List<String> SENSITIVE = Arrays.asList("import_media", "export_video", "move_media", "generate_captions", "translate_text");
    private static final List<String> ABOUT = Arrays.asList("check_task", "cancel_task");
    /** Below the minute after which AI apps give up on a call. */
    static final int WAIT_SECONDS = 40;
    private static final long DENY_COOLDOWN_MILLIS = 30_000;

    static boolean handles(String name) { return SENSITIVE.contains(name) || ABOUT.contains(name); }

    static void definitions(JsonArray list) {
        String asks = " The user is asked first, every time, and may say no: do not ask again unless they want you to.";
        list.add(McpWriteTools.write("import_media", "Import files", "Lets the user bring files from their computer into the project. They pick the files themselves; you get the names, which you can use with add_media_clip." + asks,
                obj(p("kind", "string", "Only offer video, image or audio files (default: any)."), p("folder", "string", "Folder of the project's media they go in (default: the top)."))));
        list.add(McpWriteTools.write("export_video", "Export", "Exports the project the way the Export button does, with the project's settings. The user chooses where to save it." + asks,
                obj(p("format", "string", "mp4, mov, mkv, avi, gif, mp3, m4a or wav (default: the project's)."))));
        list.add(McpWriteTools.write("move_media", "Move media files", "Moves files into a folder of the project's media (made when it isn't there); clips keep playing them. One undo step." + asks,
                obj(p("files", "array", "Names from list_media."), p("folder", "string", "The folder, e.g. \"Trip/Day 1\"; \"\" = the top."), "files", "folder")));
        list.add(McpWriteTools.write("generate_captions", "Generate captions", "Listens to the timeline and adds its speech as text clips, timed. Spends the user's daily computing credits." + asks,
                obj(p("language", "string", "The spoken language, e.g. \"en\" (default: detect it, costs a little more)."), p("translateTo", "string", "Also translate to this language (costs more)."),
                        p("keepOriginal", "boolean", "With translateTo: show both lines."), p("wordsPerCaption", "integer", "At most this many words per caption, 1 to 15; 0 = by sentence."),
                        p("ids", "array", "Only listen to these clips (default: the whole timeline)."), p("lookFrom", "string", "A text clip whose look, place and animations the captions get."),
                        p("replaceOld", "boolean", "Take the place of the captions made before."))));
        list.add(McpWriteTools.write("translate_text", "Translate text clips", "Translates text clips with the app's translation service. Spends the user's daily computing credits; writing the translation yourself with set_text_style costs them nothing, so prefer that when you know the language." + asks,
                obj(p("from", "string", "Language of the text, e.g. \"en\"."), p("to", "string", "Language to translate to."), p("ids", "array", "The text clips (default: all)."),
                        p("keepOriginal", "boolean", "Add the translation on a new track instead of replacing the text."), "from", "to")));
        list.add(McpWriteTools.read("check_task", "How a task is going", "State of an import, export, caption or translation task; waits up to " + WAIT_SECONDS + " seconds for it to end.", obj(p("task", "string", "The task id."), "task")));
        list.add(McpWriteTools.write("cancel_task", "Stop a task", "Stops a task you started.", obj(p("task", "string", "The task id."), "task")));
    }

    // ── tasks ─────────────────────────────────────────────────────────────────────────────────────────

    private static final class Task {
        final String id, client, tool;
        volatile String state = "waiting_for_the_user";
        volatile JsonObject result;
        volatile String message;
        /** Both read / run on the FX thread. */
        volatile java.util.function.Supplier<String> progress;
        volatile Runnable cancel = () -> { };
        /** Stopped before its work began. FX thread. */
        boolean unwanted;
        final CountDownLatch over = new CountDownLatch(1);

        Task(String id, String client, String tool) { this.id = id; this.client = client; this.tool = tool; }

        /** The first end counts. */
        synchronized void end(String how, String what, JsonObject with) {
            if (over.getCount() == 0) return;
            state = how;
            message = what;
            result = with;
            over.countDown();
        }
    }

    private static final Map<String, Task> TASKS = new ConcurrentHashMap<>();
    private static final AtomicInteger NEXT = new AtomicInteger(1);
    private static final AtomicReference<Task> ASKING = new AtomicReference<>();
    private static final Map<String, Long> DENIED = new ConcurrentHashMap<>();

    /** What a tool wants to ask, and what it does after a yes (on the FX thread; it ends the task itself). */
    private interface Work { void start(Task task) throws Exception; }
    private static final class Plan {
        final McpPermission.Request ask;
        final Work work;
        Plan(McpPermission.Request ask, Work work) { this.ask = ask; this.work = work; }
    }

    static JsonObject call(String name, JsonObject args, McpCtx ctx) {
        if (ABOUT.contains(name)) {
            Task t = TASKS.get(str(args, "task", ""));
            if (t == null || !t.client.equals(ctx.client)) throw bad("There is no task \"" + str(args, "task", "") + "\".");
            if (name.equals("cancel_task")) Platform.runLater(() -> { t.unwanted = true; t.cancel.run(); });
            return report(t, name.equals("cancel_task") ? 5 : WAIT_SECONDS);
        }
        if (!McpSettings.get().allowEdits()) throw bad("The user has turned off changes by AI (Settings > AI (MCP)).");
        Long denied = DENIED.get(ctx.client + "|" + name);
        if (denied != null && System.currentTimeMillis() - denied < DENY_COOLDOWN_MILLIS) throw bad("The user said no to this a moment ago. Talk to them before you try again.");
        McpEditor e = fx(McpRegistry::active);
        if (e == null) throw bad("No project is open in the editor. Ask the user to open one.");
        Task task = new Task("task-" + NEXT.getAndIncrement(), ctx.client, name);
        if (!ASKING.compareAndSet(null, task)) throw bad("The user is already being asked about something. Wait for that answer first.");
        Plan plan;
        try {
            plan = plan(name, args, e, ctx);
        } catch (RuntimeException x) {
            ASKING.set(null);
            throw x;
        }
        TASKS.values().removeIf(t -> t.over.getCount() == 0 && TASKS.size() > 50);
        TASKS.put(task.id, task);
        Thread worker = new Thread(() -> {
            boolean yes;
            try { yes = McpPermission.ask(plan.ask, close -> task.cancel = close); }
            finally { ASKING.set(null); }
            if (!yes) {
                DENIED.put(ctx.client + "|" + name, System.currentTimeMillis());
                task.end("declined", "The user said no.", null);
                return;
            }
            task.cancel = () -> { };
            task.message = null;
            task.state = "running";
            Platform.runLater(() -> {
                try {
                    if (task.unwanted) { task.end("cancelled", "It was stopped before it began.", null); return; }
                    if (!McpRegistry.all().contains(e)) throw bad("The project was closed.");
                    plan.work.start(task);
                } catch (Exception x) {
                    task.end("failed", x.getMessage(), null);
                }
            });
        }, "mcp-task");
        worker.setDaemon(true);
        worker.start();
        return report(task, WAIT_SECONDS);
    }

    private static JsonObject report(Task t, int seconds) {
        try { t.over.await(seconds, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        JsonObject o = new JsonObject();
        o.addProperty("task", t.id);
        o.addProperty("tool", t.tool);
        o.addProperty("state", t.state);
        if (t.message != null) o.addProperty("message", t.message);
        if (t.over.getCount() > 0) {
            java.util.function.Supplier<String> progress = t.progress;
            if (progress != null) o.addProperty("progress", fx(progress));
            o.addProperty("next", "Not over yet: call check_task with this id.");
        }
        if (t.result != null) t.result.entrySet().forEach(x -> o.add(x.getKey(), x.getValue()));
        return o;
    }

    private static <T> T fx(java.util.function.Supplier<T> work) { return McpServer.onFx(work); }

    private static JsonObject result(Object... pairs) {
        JsonObject o = new JsonObject();
        for (int i = 0; i < pairs.length; i += 2) {
            if (pairs[i + 1] instanceof JsonElement) o.add((String) pairs[i], (JsonElement) pairs[i + 1]);
            else if (pairs[i + 1] instanceof Number) o.addProperty((String) pairs[i], (Number) pairs[i + 1]);
            else o.addProperty((String) pairs[i], String.valueOf(pairs[i + 1]));
        }
        return o;
    }

    private static String clock(double seconds) { return String.format(Locale.ROOT, "%d:%02d", (int) (seconds / 60), (int) Math.round(seconds) % 60); }

    private static Plan plan(String name, JsonObject args, McpEditor e, McpCtx ctx) {
        switch (name) {
            case "import_media": return importMedia(args, e, ctx);
            case "export_video": return export(args, e, ctx);
            case "move_media": return move(args, e, ctx);
            case "generate_captions": return captions(args, e, ctx);
            default: return translate(args, e, ctx);
        }
    }

    // ── files ─────────────────────────────────────────────────────────────────────────────────────────

    /** The folder as it will be called, each part cleaned like one the user types. Nothing is made yet. */
    static String folder(String typed) {
        StringBuilder path = new StringBuilder();
        for (String part : typed.replace('\\', '/').split("/")) {
            if (part.trim().isEmpty()) continue;
            if (part.trim().startsWith(".")) throw bad("A folder's name can't start with a dot.");
            try { path.append(path.length() == 0 ? "" : "/").append(ProjectLibrary.validatedName(part, "")); }
            catch (ProjectLibrary.LibraryException x) { throw bad(x.getMessage()); }
        }
        if (path.length() > 300) throw bad("\"folder\" is too long.");
        return path.toString();
    }

    private static void make(String folder, String projectPath) throws ProjectLibrary.LibraryException {
        String parent = "";
        for (String part : folder.isEmpty() ? new String[0] : folder.split("/")) {
            String path = ProjectLibrary.join(parent, part);
            if (!ProjectLibrary.folders(projectPath).contains(path)) ProjectLibrary.createFolder(part, parent, projectPath);
            parent = path;
        }
    }

    private static Plan importMedia(JsonObject args, McpEditor e, McpCtx ctx) {
        String k = choice(args, "kind", null, Arrays.asList("video", "image", "audio"));
        ProjectLibrary.Kind kind = k == null ? null : ProjectLibrary.Kind.valueOf(k.toUpperCase(Locale.ROOT));
        String folder = folder(str(args, "folder", ""));
        McpPermission.Request ask = new McpPermission.Request(ctx.client, "import_media", "Import files from your computer")
                .fact("Files", I18n.t(kind == null ? "Any video, image or audio" : kind.title));
        if (!folder.isEmpty()) ask.fact("Folder", folder);
        ask.facts.add(I18n.t("You choose the files. The AI only learns the names of what you pick."));
        ask.allowText = "Choose files...";
        return new Plan(ask, task -> {
            make(folder, e.mcpProjectPath());
            e.mcpImport(kind, folder, names -> {
                if (names == null) { task.end("declined", "The user closed the file picker without choosing anything.", null); return; }
                JsonArray files = new JsonArray();
                for (String n : names) { McpSettings.get().letUse(e.mcpProjectPath(), n); files.add(n); }
                if (names.isEmpty()) task.end("failed", "None of the files could be imported.", null);
                else task.end("done", null, result("imported", files));
            });
        });
    }

    private static Plan move(JsonObject args, McpEditor e, McpCtx ctx) {
        String folder = folder(str(args, "folder", ""));
        List<String> names = new ArrayList<>();
        StringBuilder shown = new StringBuilder();
        for (JsonElement x : array(args.get("files"), "files", 500)) {
            String n = McpTimelineTools.media(x.isJsonPrimitive() ? x.getAsString() : "", e).name;
            if (names.contains(n) || ProjectLibrary.parentOf(n).equals(folder)) continue;
            names.add(n);
            if (names.size() <= 5) shown.append(shown.length() == 0 ? "" : ", ").append(ProjectLibrary.leafOf(n));
        }
        if (names.isEmpty()) throw bad("Nothing to move: the files are in that folder already.");
        if (names.size() > 5) shown.append(" +").append(names.size() - 5);
        McpPermission.Request ask = new McpPermission.Request(ctx.client, "move_media", "Move media files inside the project")
                .fact("Files", names.size() + " (" + shown + ")").fact("To folder", folder.isEmpty() ? "Clips" : folder);
        ask.mayRemember = true;       // undo puts them back
        return new Plan(ask, task -> {
            McpWriteTools.snapshotBeforeFirstChange(e, ctx);
            make(folder, e.mcpProjectPath());
            List<Command> done = new ArrayList<>();
            JsonArray now = new JsonArray();
            try {
                for (String n : names) {
                    RenameMediaCommand c = RenameMediaCommand.move(e.mcpTimeline(), e.mcpProjectPath(), n, folder, "AI: move media", e::mediaFilesChanged, null);
                    c.execute();
                    done.add(c);
                    McpSettings.get().letUse(e.mcpProjectPath(), c.newName());
                    now.add(c.newName());
                }
            } catch (ProjectLibrary.LibraryException x) {
                for (int i = done.size() - 1; i >= 0; i--) done.get(i).undo();
                e.mcpRefresh();
                throw bad(x.getMessage() + " Nothing was moved.");
            }
            e.mcpHistory().record(new McpOps.AiStep("AI: move media (" + McpActivity.handle(ctx.client) + ")", new CompositeCommand("AI: move media", done, null)));
            e.mcpRefresh();
            task.end("done", null, result("files", now));
        });
    }

    // ── export ────────────────────────────────────────────────────────────────────────────────────────

    private static Plan export(JsonObject args, McpEditor e, McpCtx ctx) {
        VideoSettings v = e.mcpVideoSettings();
        List<String> all = new ArrayList<>();
        for (ExportFormat f : ExportFormat.values()) all.add(f.ext);
        ExportFormat format = ExportFormat.of(choice(args, "format", ExportFormat.of(v.exportFormat).ext, all));
        if (fx(() -> e.mcpTimeline().getAllClipCount()) == 0) throw bad("The timeline is empty: there is nothing to export.");
        McpPermission.Request ask = new McpPermission.Request(ctx.client, "export_video", "Export the project").fact("Project", e.mcpProjectTitle()).fact("Format", format.label);
        if (format.isVideo()) ask.fact("Picture", v.videoWidth + " x " + v.videoHeight + ", " + v.frameRate + " fps");
        ask.fact("Length", clock(e.mcpTimeline().duration));
        ask.facts.add(I18n.t("It can keep this computer busy for a while. You choose where to save the file at the end."));
        return new Plan(ask, task -> {
            McpEditor.Export run = e.mcpExport(format, outcome -> {
                if (outcome.startsWith("saved")) task.end("done", outcome.equals("saved") ? "The user saved the file." : "Exported, but the user did not choose a place: it waits in the project's folder.", null);
                else if (outcome.equals("cancelled")) task.end("cancelled", "The export was stopped.", null);
                else task.end("failed", outcome.equals("failed") ? "The export failed. The export window shows the user why." : outcome, null);
            });
            if (run == null) { task.end("failed", "The export window could not start: media is missing or another export is running.", null); return; }
            task.progress = run::progress;
            task.cancel = () -> { if (!run.cancel()) task.message = "This export can't be stopped: the FFmpeg engine runs to its end."; };
        });
    }

    // ── captions and translation ──────────────────────────────────────────────────────────────────────

    private static String credits(double c) { return QuotaUi.credits(Math.ceil(c * 10) / 10.0); }

    private static void price(McpPermission.Request ask, double estimate, double left) {
        if (estimate > left) throw bad("This needs about " + credits(estimate) + " credits and the user has " + credits(left) + " left today.");
        ask.warning = I18n.f("This can cost about %s of your computing quota (%s credits left today). Go ahead at your own risk.", credits(estimate), credits(left));
    }

    private static String language(List<SttClient.Language> all, String code, String what) {
        List<String> codes = new ArrayList<>();
        for (SttClient.Language l : all) {
            if (l.code.equalsIgnoreCase(code.trim())) return l.code;
            codes.add(l.code);
        }
        throw bad("\"" + what + "\" cannot be \"" + code + "\". Languages: " + String.join(", ", codes) + ".");
    }

    private static String named(List<SttClient.Language> all, String code) {
        for (SttClient.Language l : all) if (l.code.equals(code)) return l.name == null ? code : l.name;
        return code;
    }

    private static Plan captions(JsonObject args, McpEditor e, McpCtx ctx) {
        CaptionsPanel panel = fx(e::mcpCaptions);
        if (panel == null) throw bad("Captions are not available here.");
        if (fx(panel::isRunning)) throw bad("Captions are being made already. Wait for them to finish.");
        SttClient client = panel.client();
        if (!client.hasSession()) throw bad("The user has to sign in first (Profile tab) to use captions.");
        CaptionsPanel.Job job = new CaptionsPanel.Job();
        SttClient.Me me;
        List<SttClient.Language> all;
        try { me = client.me(); all = client.languages(); } catch (IOException x) { throw bad(DriveError.describe(x)); }
        if (!me.ready) throw bad("The speech engine is offline right now. Try again in a little while.");
        if (has(args, "language")) job.language = language(all, str(args, "language", ""), "language");
        if (has(args, "translateTo")) {
            if (!me.translateReady) throw bad("Translation is offline right now.");
            job.translateTo = language(all, str(args, "translateTo", ""), "translateTo");
        }
        job.bothLines = job.translateTo != null && bool(args, "keepOriginal", false);
        job.wordsPerClip = Math.round(num(args, "wordsPerCaption", 0, 0, 15));
        job.replaceOld = bool(args, "replaceOld", false);
        double[] range = fx(() -> {
            e.mcpTimeline().ensureIds();
            if (has(args, "ids")) for (Clip c : McpTimelineTools.clips(args, e, ctx)) {
                if (!McpSections.sounds(c)) throw bad("Clip " + c.uid + " has no sound.");
                job.sound.add(c);
            }
            if (has(args, "lookFrom")) {
                job.look = McpTimelineTools.clip(args, "lookFrom", e, ctx);
                if (job.look.type != ClipType.TEXT) throw bad("\"lookFrom\" must be a text clip.");
            }
            return panel.rangeOf(job);
        });
        double seconds = range[1] - range[0];
        if (range[1] < 0 || seconds <= 0) throw bad("There is nothing on the timeline to listen to.");
        if (me.maxAudioSeconds > 0 && seconds > me.maxAudioSeconds) throw bad("That part is longer than the " + me.maxAudioSeconds / 60 + " minutes one run can take. Use \"ids\".");
        McpPermission.Request ask = new McpPermission.Request(ctx.client, "generate_captions", "Generate captions")
                .fact("Speech", clock(seconds) + " \u00B7 " + (job.language == null ? I18n.t("Auto-detect") : named(all, job.language)));
        if (job.translateTo != null) ask.fact("Translate to", named(all, job.translateTo));
        if (job.replaceOld) ask.facts.add(I18n.t("The captions made before are replaced."));
        ask.facts.add(I18n.t("The sound of the timeline is sent to the VanVat speech service."));
        price(ask, CaptionsPanel.estimate(job, seconds, me), me.remaining());
        return new Plan(ask, task -> {
            for (Clip c : job.sound) if (!e.mcpTimeline().getAllClips().contains(c)) throw bad("One of the clips is gone.");
            if (panel.isRunning()) throw bad("The user started captions meanwhile.");
            McpWriteTools.snapshotBeforeFirstChange(e, ctx);
            task.progress = panel::runStatus;
            task.cancel = panel::cancelRun;
            panel.run(job, (outcome, message, clips, charged) -> ended(task, outcome, message, clips, charged, e));
        });
    }

    private static Plan translate(JsonObject args, McpEditor e, McpCtx ctx) {
        TranslatePanel panel = fx(e::mcpTranslate);
        if (panel == null) throw bad("Translation is not available here.");
        if (fx(panel::isRunning)) throw bad("A translation is running already. Wait for it to finish.");
        TranslateClient client = panel.client();
        if (!client.hasSession()) throw bad("The user has to sign in first (Profile tab) to use the translation service. You can translate the text yourself with set_text_style.");
        TranslateClient.Me me;
        List<SttClient.Language> all;
        try { me = client.me(); all = client.languages(); } catch (IOException x) { throw bad(DriveError.describe(x)); }
        if (!me.ready) throw bad("Translation is offline right now. Try again in a little while.");
        String from = language(all, str(args, "from", ""), "from"), to = language(all, str(args, "to", ""), "to");
        if (from.equals(to)) throw bad("Choose two different languages.");
        boolean copies = bool(args, "keepOriginal", false);
        List<Clip> clips = fx(() -> {
            e.mcpTimeline().ensureIds();
            List<Clip> texts = new ArrayList<>();
            for (Clip c : has(args, "ids") ? McpTimelineTools.clips(args, e, ctx) : e.mcpTimeline().getAllClips()) {
                if (TranslatePanel.isText(c)) texts.add(c);
                else if (has(args, "ids")) throw bad("Clip " + c.uid + " has no text.");
            }
            return texts;
        });
        TranslatePlan plan = fx(() -> TranslatePanel.plan(clips, me));
        if (plan.texts.isEmpty()) throw bad("There is no text to translate (each text can have at most " + me.maxCharsPerItem + " characters).");
        McpPermission.Request ask = new McpPermission.Request(ctx.client, "translate_text", "Translate text")
                .fact("Text clips", String.valueOf(clips.size())).fact("Languages", named(all, from) + " \u2192 " + named(all, to));
        ask.facts.add(I18n.t(copies ? "The translation goes on a new track." : "The text of the clips is replaced."));
        ask.facts.add(I18n.t("The text is sent to the VanVat translation service."));
        price(ask, me.estimate(plan.chars), me.remaining());
        return new Plan(ask, task -> {
            List<Clip> there = new ArrayList<>(clips);
            there.retainAll(e.mcpTimeline().getAllClips());
            if (there.isEmpty()) throw bad("The text clips are gone.");
            if (panel.isRunning()) throw bad("The user started a translation meanwhile.");
            McpWriteTools.snapshotBeforeFirstChange(e, ctx);
            task.progress = panel::runStatus;
            task.cancel = panel::cancelRun;
            panel.run(there, TranslatePanel.plan(there, me), from, to, copies, (outcome, message, made, charged) -> ended(task, outcome, message, made, charged, e));
        });
    }

    private static void ended(Task task, String outcome, String message, List<Clip> clips, double charged, McpEditor e) {
        e.mcpTimeline().ensureIds();
        JsonObject r = clips.isEmpty() ? new JsonObject() : McpTimelineTools.clipsResult(clips);
        if (charged > 0) r.addProperty("creditsSpent", r(charged));
        task.end(outcome, message, r);
    }
}
