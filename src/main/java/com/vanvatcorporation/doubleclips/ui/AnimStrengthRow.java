package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.AnimationChoices;
import com.vanvatcorporation.doubleclips.ClipAnimation;
import com.vanvatcorporation.doubleclips.data.editing.AnimStrength;
import com.vanvatcorporation.doubleclips.data.editing.AnimatedProperty.KeyState;
import com.vanvatcorporation.doubleclips.data.editing.AnimationClip;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.Keyframe;
import com.vanvatcorporation.doubleclips.data.editing.KeyframesSnapshot;
import com.vanvatcorporation.doubleclips.data.editing.VideoProperties.ValueType;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.util.Locale;

/**
 * The strength slider (0 ... 2, in Advanced a text box for any value; 1 = as designed) of a clip's In or Out animation, with a keyframe diamond: the "animInStrength" /
 * "animOutStrength" keyframe channel (it also shows as knots on the clip and in the keyframe list). Not animated, the slider edits
 * {@link AnimationClip#strength}; animated, it edits the key at the playhead (adding one there when none is) and follows the
 * playhead. Every change is ONE undo step that puts back the strength AND the keyframes.
 */
final class AnimStrengthRow {
    private final PropertyContext context;

    AnimStrengthRow(PropertyContext context) { this.context = context; }

    /** Does this clip have an animation there (so a strength)? */
    static boolean moves(Clip clip, boolean in) {
        AnimationClip slot = AnimStrength.slot(clip, in);
        return slot != null && !AnimationChoices.NONE.equals(AnimationChoices.normalize(slot.type));
    }

    VBox build(Clip clip, ClipAnimation.Direction dir) {
        final boolean in = dir == ClipAnimation.Direction.IN;
        final ClipPeers peers = new ClipPeers(context, c -> moves(c, in));
        final ValueType type = AnimStrength.typeOf(in);
        float shownTime = shownTime();
        float value = AnimStrength.at(clip, in, shownTime);

        Label label = new Label(I18n.t(in ? "In Animation Strength" : "Out Animation Strength"));
        label.getStyleClass().add("text-muted");
        label.setStyle("-fx-font-size: 11px;");
        final java.util.function.Function<Float, String> shown = t -> peers.text(clip, c -> text(AnimStrength.at(c, in, t)));
        Label number = new Label(shown.apply(shownTime));
        number.setStyle("-fx-font-size: 11px;");
        Slider slider = new Slider(AnimStrength.MIN, com.vanvatcorporation.doubleclips.data.PropertyRanges.max(2f, value), value);
        slider.setValue(ClipPeers.thumb(slider, ClipPeers.MIXED.equals(number.getText()), value));
        slider.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(slider, Priority.ALWAYS);

        final StrengthBox box = new StrengthBox(value, ClipPeers.MIXED.equals(number.getText()), v -> peers.each(clip, c -> commitStrength(c, in, v)));

        final boolean[] fromCode = {false};
        slider.valueProperty().addListener((o, was, now) -> {
            number.setText(text(now.floatValue()));
            if (fromCode[0]) return;
            if (!slider.isValueChanging()) peers.each(clip, c -> commitStrength(c, in, now.floatValue()));
        });
        slider.valueChangingProperty().addListener((o, was, changing) -> {
            if (!changing) peers.each(clip, c -> commitStrength(c, in, (float) slider.getValue()));
        });

        Button keyButton = new Button();
        keyButton.getStyleClass().add("tool-button");
        keyButton.setPadding(new Insets(4));
        keyButton.setMaxHeight(Double.MAX_VALUE);
        KeyDiamond diamond = new KeyDiamond();
        diamond.setState(peers.state(clip, shownTime, c -> stateAt(c, type, shownTime)));
        keyButton.setGraphic(diamond);
        keyButton.setDisable(!peers.anyInside(clip, context.getCurrentTime()));
        keyButton.setOnAction(e -> peers.toggleKeys(clip, context.getCurrentTime(), c -> stateAt(c, type, context.getCurrentTime()), c -> toggleKey(c, in)));

        context.addPropertyUpdater(() -> {
            float time = shownTime();
            float v = AnimStrength.at(clip, in, time);
            if (!slider.isValueChanging()) {
                String now = shown.apply(time);
                fromCode[0] = true;
                slider.setValue(ClipPeers.thumb(slider, ClipPeers.MIXED.equals(now), v));
                fromCode[0] = false;
                number.setText(now);
                box.show(v, ClipPeers.MIXED.equals(now));
            }
            diamond.setState(peers.state(clip, time, c -> stateAt(c, type, time)));
            keyButton.setDisable(!peers.anyInside(clip, time));
        });

        HBox row = StrengthBox.row(slider, number, box);
        row.getChildren().add(keyButton);
        row.setAlignment(Pos.CENTER_LEFT);
        return new VBox(4, label, row);
    }

    private float shownTime() { return context.getTempTime() >= 0 ? context.getTempTime() : context.getCurrentTime(); }

    private static boolean playheadInside(Clip clip, float time) {
        return time >= clip.startTime - 0.001f && time <= clip.startTime + clip.duration + 0.001f;
    }

    private static KeyState stateAt(Clip clip, ValueType type, float time) {
        return clip.keyframes == null ? KeyState.NONE : clip.keyframes.stateAt(clip, time, type);
    }

    private static String text(float v) { return String.format(Locale.ROOT, "%.2f", v); }

    private static final class Snap {
        final KeyframesSnapshot keys;
        final float inStrength, outStrength;

        Snap(Clip clip) {
            keys = KeyframesSnapshot.of(clip);
            inStrength = clip.inAnimation == null ? 1f : clip.inAnimation.strength;
            outStrength = clip.outAnimation == null ? 1f : clip.outAnimation.strength;
        }

        void restore(Clip clip) {
            keys.restore(clip);
            if (clip.inAnimation != null) clip.inAnimation.strength = inStrength;
            if (clip.outAnimation != null) clip.outAnimation.strength = outStrength;
        }
    }

    private void commitChange(Clip clip, String undoName, Runnable change) {
        final Snap before = new Snap(clip);
        context.executePropertyChange(undoName, () -> { change.run(); changed(); }, () -> { before.restore(clip); changed(); });
    }

    private void changed() {
        context.refreshTimelineUI();
        context.saveProject();
        context.updatePropertiesPaneSoon();
    }

    private void commitStrength(Clip clip, boolean in, float value) {
        final AnimationClip slot = AnimStrength.slot(clip, in);
        if (slot == null) return;
        final float clamped = AnimStrength.clamp(value);
        final float time = context.getCurrentTime();
        if (Math.abs(clamped - AnimStrength.at(clip, in, time)) < 1e-4f) return;
        final String name = in ? "Change In Animation Strength" : "Change Out Animation Strength";
        if (AnimStrength.isKeyed(clip, in)) {
            if (!playheadInside(clip, time)) return;
            final int fps = context.getVideoSettings().frameRate;
            commitChange(clip, name, () -> clip.keyframes.setKey(clip, time, AnimStrength.typeOf(in), clamped, fps));
        } else {
            commitChange(clip, name, () -> slot.strength = clamped);
        }
    }

    private void toggleKey(Clip clip, boolean in) {
        final AnimationClip slot = AnimStrength.slot(clip, in);
        if (slot == null || clip.keyframes == null) return;
        final float time = context.getCurrentTime();
        if (!playheadInside(clip, time)) return;
        final ValueType type = AnimStrength.typeOf(in);
        final int fps = context.getVideoSettings().frameRate;
        commitChange(clip, in ? "Keyframe In Animation Strength" : "Keyframe Out Animation Strength", () -> {
            Keyframe at = clip.keyframes.getKeyframeAtTime(clip, time, type);
            if (at != null) {
                float held = at.value == null ? slot.strength : at.value.getValue(type);
                boolean last = clip.keyframes.holderCount(type) == 1;
                clip.keyframes.removeKey(clip, time, type);
                if (last) slot.strength = AnimStrength.clamp(held);   // no longer animated: stays where it was
            } else {
                clip.keyframes.setKey(clip, time, type, AnimStrength.at(clip, in, time), fps);
            }
        });
    }
}
