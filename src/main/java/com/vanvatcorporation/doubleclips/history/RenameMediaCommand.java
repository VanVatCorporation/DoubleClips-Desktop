package com.vanvatcorporation.doubleclips.history;

import com.vanvatcorporation.doubleclips.ProjectLibrary;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;

import java.util.function.Consumer;

/**
 * Renames a clip's media: the file in the project (with its preview files, reversed copy and cut-outs) and every clip that uses it.
 * A clip finds its file by its name, so the two always change together. {@link #start} does it the first time and says why when it
 * can't (nothing is changed then); undo and redo rename the file back and forth.
 */
public final class RenameMediaCommand implements Command {
    private final Timeline timeline;
    private final String projectPath, oldName, newName, label;
    private final Runnable onRenamed;
    private final Consumer<String> onProblem;
    private boolean started;

    private RenameMediaCommand(Timeline timeline, String projectPath, String oldName, String newName, String label,
                               Runnable onRenamed, Consumer<String> onProblem) {
        this.timeline = timeline;
        this.projectPath = projectPath;
        this.oldName = oldName;
        this.newName = newName;
        this.label = label;
        this.onRenamed = onRenamed;
        this.onProblem = onProblem;
    }

    /**
     * Renames now. {@code typed} is what the user typed for the file called {@code oldName} (its folder and extension may be left out: they
     * never change). Returns null when that is the name it already has. The returned command goes into the history as it is: its first
     * {@link #execute} does nothing, the renaming is done. {@code onRenamed} runs after every renaming (the media list is another one), {@code onProblem} hears why a later undo / redo could not rename the file.
     */
    public static RenameMediaCommand start(Timeline timeline, String projectPath, String oldName, String typed, String label,
                                           Runnable onRenamed, Consumer<String> onProblem) throws ProjectLibrary.LibraryException {
        String newName = ProjectLibrary.typedMediaName(oldName, typed);
        if (newName.equals(oldName)) return null;
        RenameMediaCommand c = new RenameMediaCommand(timeline, projectPath, oldName, newName, label, onRenamed, onProblem);
        c.rename(oldName, newName);
        c.started = true;
        return c;
    }

    /** The same for another folder (which must exist; "" = Clips itself): the file keeps its name. */
    public static RenameMediaCommand move(Timeline timeline, String projectPath, String oldName, String folder, String label,
                                          Runnable onRenamed, Consumer<String> onProblem) throws ProjectLibrary.LibraryException {
        RenameMediaCommand c = new RenameMediaCommand(timeline, projectPath, oldName, ProjectLibrary.movedName(oldName, folder), label, onRenamed, onProblem);
        c.rename(oldName, c.newName);
        c.started = true;
        return c;
    }

    public String newName() { return newName; }

    private void rename(String from, String to) throws ProjectLibrary.LibraryException {
        ProjectLibrary.rename(from, to, projectPath);
        ProjectLibrary.renameInTimeline(timeline, from, to);
        if (onRenamed != null) onRenamed.run();
    }

    private void attempt(String from, String to) {
        try {
            rename(from, to);
        } catch (ProjectLibrary.LibraryException e) {
            if (onProblem != null) onProblem.accept(e.getMessage());
        }
    }

    @Override public void execute() {
        if (started) { started = false; return; }
        attempt(oldName, newName);
    }

    @Override public void undo() {
        started = false;
        attempt(newName, oldName);
    }

    @Override public String getName() { return label; }
}
