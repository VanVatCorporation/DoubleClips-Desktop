package com.vanvatcorporation.doubleclips.history;

import java.util.Stack;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.SimpleBooleanProperty;

public class HistoryManager {
    private final Stack<Command> undoStack = new Stack<>();
    private final Stack<Command> redoStack = new Stack<>();

    private final BooleanProperty canUndo = new SimpleBooleanProperty(false);
    private final BooleanProperty canRedo = new SimpleBooleanProperty(false);

    /** Runs before every execute / undo / redo (the editor ends a running voiceover take with it). May be null. */
    private Runnable beforeChange;

    public void setBeforeChange(Runnable r) { beforeChange = r; }

    private void fireBeforeChange() { if (beforeChange != null) beforeChange.run(); }

    /**
     * Live editing takes undo over: other people change the same project, so a step is taken back field by field instead of by the
     * command's own undo (which would put back objects as they were before the others touched them).
     */
    public interface Journal {
        /** A command has run. */
        void done(Command command);
        /** Takes it back / does it again; false = the journal does not know this command, use its own undo / execute. */
        boolean undo(Command command);
        boolean redo(Command command);
    }

    private Journal journal;

    public void setJournal(Journal j) { journal = j; }
    public Journal journal() { return journal; }

    public void execute(Command command) {
        fireBeforeChange();
        command.execute();
        if (journal != null) journal.done(command);
        undoStack.push(command);
        redoStack.clear();
        updateProperties();
    }

    /**
     * Puts a command that has ALREADY been carried out on the undo stack (an AI request that changed the project step by step,
     * where each step needed the one before to have run). Undo / redo then work on it like on any other command.
     */
    public void record(Command alreadyExecuted) {
        fireBeforeChange();
        if (journal != null) journal.done(alreadyExecuted);
        undoStack.push(alreadyExecuted);
        redoStack.clear();
        updateProperties();
    }

    /** The command an undo would undo, or null. */
    public Command peekUndo() { return undoStack.isEmpty() ? null : undoStack.peek(); }

    /** The command a redo would redo, or null. */
    public Command peekRedo() { return redoStack.isEmpty() ? null : redoStack.peek(); }

    public void undo() {
        if (undoStack.isEmpty()) return;
        fireBeforeChange();
        Command command = undoStack.pop();
        if (journal == null || !journal.undo(command)) command.undo();
        redoStack.push(command);
        updateProperties();
    }

    public void redo() {
        if (redoStack.isEmpty()) return;
        fireBeforeChange();
        Command command = redoStack.pop();
        if (journal == null || !journal.redo(command)) command.execute();
        undoStack.push(command);
        updateProperties();
    }

    private void updateProperties() {
        canUndo.set(!undoStack.isEmpty());
        canRedo.set(!redoStack.isEmpty());
    }

    public BooleanProperty canUndoProperty() { return canUndo; }
    public BooleanProperty canRedoProperty() { return canRedo; }

    public void clear() {
        undoStack.clear();
        redoStack.clear();
        updateProperties();
    }
}
