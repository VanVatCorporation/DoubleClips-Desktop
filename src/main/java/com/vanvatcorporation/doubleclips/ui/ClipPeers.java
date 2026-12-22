package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.data.editing.AnimatedProperty.KeyState;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ContentDisplay;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.control.ToggleButton;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * The clips a tab of the properties panel edits together. A tab is built for ONE clip (what it shows); when several clips are
 * selected, every change is made on each selected clip the tab applies to, as one undo step, and a control whose value differs
 * across them shows "-". With one clip selected everything here is just that clip.
 */
final class ClipPeers {

    static final String MIXED = "-";

    private final PropertyContext context;
    private final Predicate<Clip> applies;

    ClipPeers(PropertyContext context, Predicate<Clip> applies) {
        this.context = context;
        this.applies = applies;
    }

    /** Is the panel showing {@code clip} for a selection of several clips? */
    static boolean several(PropertyContext context, Clip clip) {
        List<Clip> all = context.getSelectedClips();
        return all.size() > 1 && all.contains(clip);
    }

    boolean several(Clip clip) { return several(context, clip); }

    /** {@code clip} first, then the other selected clips this applies to. */
    List<Clip> of(Clip clip) {
        List<Clip> out = new ArrayList<>();
        out.add(clip);
        if (several(clip)) for (Clip c : context.getSelectedClips()) if (c != clip && applies.test(c)) out.add(c);
        return out;
    }

    /** Makes the edit on each of the clips; together they are one undo step. */
    void each(Clip clip, Consumer<Clip> edit) {
        List<Clip> all = of(clip);
        if (all.size() == 1) edit.accept(clip);
        else context.asOneStep(() -> all.forEach(edit));
    }

    /** Do the clips differ in this? Clips for which it is null (they don't have it) are left out. */
    boolean mixed(Clip clip, Function<Clip, ?> value) {
        Object first = null;
        for (Clip c : of(clip)) {
            Object v = value.apply(c);
            if (v == null) continue;
            if (first == null) first = v;
            else if (first instanceof Float a && v instanceof Float b ? Math.abs(a - b) > 1e-4f : !Objects.equals(first, v)) return true;
        }
        return false;
    }

    /** What a control writes: the clip's own text, or "-" when the clips would not all write the same. */
    String text(Clip clip, Function<Clip, String> shown) { return mixed(clip, shown) ? MIXED : shown.apply(clip); }

    // ---- keyframe diamonds ------------------------------------------------------------------------

    static boolean inside(Clip clip, float time) {
        return time >= clip.startTime - 0.001f && time <= clip.startTime + clip.duration + 0.001f;
    }

    /** Is the playhead over at least one of them (a key can be placed)? */
    boolean anyInside(Clip clip, float time) {
        for (Clip c : of(clip)) if (inside(c, time)) return true;
        return false;
    }

    /** The diamond for all of them: filled when every clip under the playhead has a key there. */
    KeyState state(Clip clip, float time, Function<Clip, KeyState> stateOf) {
        boolean animated = false, under = false, all = true;
        for (Clip c : of(clip)) {
            KeyState s = stateOf.apply(c);
            if (s != KeyState.NONE) animated = true;
            if (!inside(c, time)) continue;
            under = true;
            if (s != KeyState.AT_PLAYHEAD) all = false;
        }
        return under && all ? KeyState.AT_PLAYHEAD : animated ? KeyState.ANIMATED : KeyState.NONE;
    }

    /** The click on that diamond: a key on every clip under the playhead that lacks one, or (all have one) every key taken off. */
    void toggleKeys(Clip clip, float time, Function<Clip, KeyState> stateOf, Consumer<Clip> toggle) {
        final boolean remove = state(clip, time, stateOf) == KeyState.AT_PLAYHEAD;
        each(clip, c -> {
            if (of(clip).size() == 1 || inside(c, time) && (stateOf.apply(c) == KeyState.AT_PLAYHEAD) == remove) toggle.accept(c);
        });
    }

    // ---- showing "-" ------------------------------------------------------------------------------

    /** The thumb rests in the middle, away from both ends, when there is no one value to show. */
    static double thumb(Slider slider, boolean mixed, double value) { return mixed ? (slider.getMin() + slider.getMax()) / 2 : value; }

    /** A "-" after the name of a switch or colour that is not the same on every clip. */
    static void mark(Label label, boolean mixed) {
        Label dash = mixed ? new Label(MIXED) : null;
        label.setGraphic(dash);
        label.setContentDisplay(ContentDisplay.RIGHT);
    }

    /** On only when it is on for all of them; the next click then switches it on everywhere. */
    static void show(ToggleButton toggle, Label label, boolean mixed, boolean on) {
        toggle.setSelected(on && !mixed);
        mark(label, mixed);
    }

    static void show(CheckBox box, boolean mixed, boolean on) {
        box.setSelected(on && !mixed);
        box.setIndeterminate(mixed);
    }
}
