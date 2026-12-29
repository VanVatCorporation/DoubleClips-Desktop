package com.vanvatcorporation.doubleclips.mcp;

import com.google.gson.JsonObject;
import com.vanvatcorporation.doubleclips.history.Command;
import com.vanvatcorporation.doubleclips.vcs.ClipSnapshot;
import com.vanvatcorporation.doubleclips.data.editing.Clip;

import java.util.ArrayList;
import java.util.List;

/** The small command types the AI tools are built from, and the recorder that makes a whole request ONE undo step. */
final class McpOps {
    private McpOps() {}

    /** Marks a step as made by an AI, so "undo" from an AI can only take back what an AI did. */
    static final class AiStep implements Command {
        final Command inner;
        final String name;
        AiStep(String name, Command inner) { this.name = name; this.inner = inner; }
        @Override public void execute() { inner.execute(); }
        @Override public void undo() { inner.undo(); }
        @Override public String getName() { return name; }
    }

    /** One clip changed in any way: the whole clip before and after (see {@link ClipSnapshot}). Built after the change is made. */
    static final class ClipState implements Command {
        private final String name;
        private final Clip clip;
        private final JsonObject before, after;
        ClipState(String name, Clip clip, JsonObject before, JsonObject after) {
            this.name = name; this.clip = clip; this.before = before; this.after = after;
        }
        @Override public void execute() { ClipSnapshot.apply(clip, after); }
        @Override public void undo() { ClipSnapshot.apply(clip, before); }
        @Override public String getName() { return name; }
    }

    /** Runs commands one by one (each may depend on the last) and remembers them, to record or roll back together. */
    static final class Recorder {
        final List<Command> done = new ArrayList<>();

        void run(Command c) { c.execute(); done.add(c); }

        /** Changes a clip with {@code change}; records one command when something really changed. */
        boolean edit(String name, Clip clip, Runnable change) {
            JsonObject before = ClipSnapshot.capture(clip);
            change.run();
            JsonObject after = ClipSnapshot.capture(clip);
            if (before.equals(after)) return false;
            done.add(new ClipState(name, clip, before, after));
            return true;
        }

        void rollback() {
            for (int i = done.size() - 1; i >= 0; i--) {
                try { done.get(i).undo(); } catch (RuntimeException ignored) { /* best effort */ }
            }
            done.clear();
        }
    }
}
