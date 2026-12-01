package com.vanvatcorporation.doubleclips.history;

import java.util.ArrayList;
import java.util.List;

/**
 * Several commands as ONE undo step: executed in order, undone in reverse order. {@code onUpdate} runs once after the whole
 * group, so the parts should be built without their own update callbacks.
 */
public class CompositeCommand implements Command {
    private final String name;
    private final List<Command> parts;
    private final Runnable onUpdate;

    public CompositeCommand(String name, List<? extends Command> parts, Runnable onUpdate) {
        this.name = name;
        this.parts = new ArrayList<>(parts);
        this.onUpdate = onUpdate;
    }

    public boolean isEmpty() { return parts.isEmpty(); }

    @Override
    public void execute() {
        for (Command c : parts) c.execute();
        if (onUpdate != null) onUpdate.run();
    }

    @Override
    public void undo() {
        for (int i = parts.size() - 1; i >= 0; i--) parts.get(i).undo();
        if (onUpdate != null) onUpdate.run();
    }

    @Override
    public String getName() {
        return name;
    }
}
