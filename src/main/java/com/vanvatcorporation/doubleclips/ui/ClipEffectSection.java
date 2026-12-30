package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.i18n.I18n;

import com.vanvatcorporation.doubleclips.EffectCatalog;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.AnimatedProperty.KeyState;
import com.vanvatcorporation.doubleclips.data.editing.EffectTemplate;
import com.vanvatcorporation.doubleclips.data.editing.Keyframe;
import com.vanvatcorporation.doubleclips.data.editing.KeyframesSnapshot;
import com.vanvatcorporation.doubleclips.data.editing.VideoProperties;
import javafx.geometry.Insets;
import com.vanvatcorporation.doubleclips.ui.components.TileGridDialog;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.control.TextField;
import javafx.scene.image.Image;
import javafx.scene.image.PixelWriter;
import javafx.scene.image.WritableImage;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * The "Effect" tab of the properties panel: an effect for THIS clip only ({@link Clip#clipEffect}), as opposed to an
 * effect clip, which filters every layer below it. The same styles and the same tile picker (with its live GPU previews)
 * as an effect clip, plus a "None" tile to take the effect off, a start / duration for when it shows inside the clip
 * (duration 0 = until the clip ends, so the window keeps following the clip when it is trimmed) and the strength.
 *
 * <p>The strength can be animated like any other property: the diamond beside it keys the strength at the playhead (the
 * "strength" keyframe channel, the same one Android and iOS use, so the keyframes also show as knots on the clip in the
 * timeline). Not animated, the slider edits the plain value; animated, it edits the keyframe at the playhead (adding one
 * there when none is).
 *
 * <p>Every change is ONE undo step that puts back the clip's effect AND its keyframes (copies, so a later edit never touches
 * what undo holds).
 */
final class ClipEffectSection {

    private static final String NONE = "none";

    private final PropertyContext context;
    private final ClipPeers peers;
    private Image noneTile;

    ClipEffectSection(PropertyContext context) {
        this.context = context;
        this.peers = new ClipPeers(context, c -> c.type == ClipType.VIDEO || c.type == ClipType.IMAGE || c.type == ClipType.TEXT);
    }

    VBox build(Clip clip) {
        VBox box = new VBox(10);
        EffectTemplate fx = clip.clipEffect;
        EffectCatalog.Style style = fx == null ? null : EffectCatalog.find(fx.style);

        Label label = new Label(I18n.t("Clip effect"));
        label.getStyleClass().add("text-muted");
        label.setStyle("-fx-font-size: 11px;");
        String shown = fx == null ? "None" : (style != null ? style.title : fx.style + " (not installed)");
        Button open = new Button((peers.mixed(clip, c -> c.clipEffect == null ? NONE : c.clipEffect.style) ? ClipPeers.MIXED : shown) + "   \u25B8");
        open.getStyleClass().add("tool-button");
        open.setMaxWidth(Double.MAX_VALUE);
        open.setOnAction(e -> showBrowser(clip, open));
        box.getChildren().add(new VBox(4, label, open));

        if (fx == null) {
            box.getChildren().add(note(I18n.t("Pick an effect that touches only this clip. The clips on the other tracks stay as they are.")));
            return box;
        }
        if (style == null) {
            box.getChildren().add(note(I18n.t("This effect comes from a newer version of the app, so it isn't drawn here. It is kept in the project until you pick another.")));
            return box;
        }

        // ---- when it shows inside the clip
        float start = fx.offset == null ? 0f : Math.max(0f, fx.offset.floatValue());
        if (start >= clip.duration) start = 0f;
        float room = Math.max(0f, clip.duration - start);
        float length = fx.duration > 0f ? Math.min(fx.duration, room) : room;
        final float shownStart = start, shownLength = length;
        final boolean many = peers.of(clip).size() > 1;
        TextField startField = new TextField(peers.text(clip, c -> c.clipEffect == null ? null : trim(window(c)[0])));
        TextField lengthField = new TextField(peers.text(clip, c -> c.clipEffect == null ? null : trim(window(c)[1])));
        Runnable applyTiming = () -> {
            if (many) {
                // a box still showing "-" leaves that value of each clip alone; so does one that was not touched
                String s = startField.getText(), l = lengthField.getText();
                boolean newStart = !s.equals(peers.text(clip, c -> c.clipEffect == null ? null : trim(window(c)[0])));
                boolean newLength = !l.equals(peers.text(clip, c -> c.clipEffect == null ? null : trim(window(c)[1])));
                if (newStart || newLength) peers.each(clip, c -> {
                    if (c.clipEffect == null) return;
                    float[] w = window(c);
                    // a window that lasts until the clip ends keeps doing so
                    float lasts = newLength ? parse(lengthField, w[1]) : c.clipEffect.duration > 0f ? w[1] : 0f;
                    commitTiming(c, newStart ? parse(startField, w[0]) : w[0], lasts);
                });
                return;
            }
            if (!commitTiming(clip, parse(startField, shownStart), parse(lengthField, shownLength))) {
                startField.setText(trim(shownStart));   // nothing changed (or the typed value was out of range): show what is kept
                lengthField.setText(trim(shownLength));
            }
        };
        wire(startField, applyTiming);
        wire(lengthField, applyTiming);
        box.getChildren().addAll(row(I18n.t("Start (s)"), startField), row(I18n.t("Duration (s)"), lengthField));

        // ---- strength (with its keyframe diamond)
        if (style.hasIntensity()) {
            float shownTime = context.getTempTime() >= 0 ? context.getTempTime() : context.getCurrentTime();
            float value = EffectCatalog.clampIntensity(style, strengthAt(clip, shownTime));
            Label strengthLabel = new Label(style.intensityLabel);
            strengthLabel.getStyleClass().add("text-muted");
            strengthLabel.setStyle("-fx-font-size: 11px;");
            Label number = new Label(peers.text(clip, c -> strengthLabel(c, shownTime)));
            number.setStyle("-fx-font-size: 11px;");
            Slider slider = new Slider(style.intensityMin, com.vanvatcorporation.doubleclips.data.PropertyRanges.max(style.intensityMax, value), value);
            slider.setValue(ClipPeers.thumb(slider, ClipPeers.MIXED.equals(number.getText()), value));
            slider.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(slider, Priority.ALWAYS);
            final StrengthBox strengthBox = new StrengthBox(value, ClipPeers.MIXED.equals(number.getText()), v -> peers.each(clip, c -> commitStrength(c, v)));
            final boolean[] fromCode = {false};
            // Dragging only moves the number; the change is made (one undo step) when the slider is let go.
            slider.valueProperty().addListener((o, was, now) -> {
                number.setText(strengthText(now.floatValue()));
                if (fromCode[0]) return;
                if (!slider.isValueChanging()) peers.each(clip, c -> commitStrength(c, now.floatValue()));
            });
            slider.valueChangingProperty().addListener((o, was, changing) -> {
                if (!changing) peers.each(clip, c -> commitStrength(c, (float) slider.getValue()));
            });

            Button keyButton = new Button();
            keyButton.getStyleClass().add("tool-button");
            keyButton.setPadding(new Insets(4));
            keyButton.setMaxHeight(Double.MAX_VALUE);
            KeyDiamond diamond = new KeyDiamond();
            diamond.setState(peers.state(clip, shownTime, c -> strengthState(c, shownTime)));
            keyButton.setGraphic(diamond);
            keyButton.setDisable(!peers.anyInside(clip, context.getCurrentTime()));
            keyButton.setOnAction(e -> peers.toggleKeys(clip, context.getCurrentTime(), c -> strengthState(c, context.getCurrentTime()), this::toggleStrengthKey));

            // Follows the playhead (scrubbing, playing): the strength there and the diamond's state.
            context.addPropertyUpdater(() -> {
                float time = context.getTempTime() >= 0 ? context.getTempTime() : context.getCurrentTime();
                if (clip.clipEffect == null) return;
                float v = EffectCatalog.clampIntensity(style, strengthAt(clip, time));
                if (!slider.isValueChanging()) {
                    String now = peers.text(clip, c -> strengthLabel(c, time));
                    fromCode[0] = true;
                    slider.setValue(ClipPeers.thumb(slider, ClipPeers.MIXED.equals(now), v));
                    fromCode[0] = false;
                    number.setText(now);
                    strengthBox.show(v, ClipPeers.MIXED.equals(now));
                }
                diamond.setState(peers.state(clip, time, c -> strengthState(c, time)));
                keyButton.setDisable(!peers.anyInside(clip, time));
            });

            HBox strengthRow = StrengthBox.row(slider, number, strengthBox);
            strengthRow.getChildren().add(keyButton);
            strengthRow.setAlignment(Pos.CENTER_LEFT);
            box.getChildren().add(new VBox(4, strengthLabel, strengthRow));
        }

        box.getChildren().add(note(I18n.t("Filters this clip only, after its mask and before its blend mode. The diamond animates the strength over the clip. Drawn by the OpenGL engine (the FFmpeg export skips it).")));
        return box;
    }

    /** When the clip's effect shows inside the clip: start and length in seconds. */
    private static float[] window(Clip clip) {
        EffectTemplate fx = clip.clipEffect;
        float start = fx.offset == null ? 0f : Math.max(0f, fx.offset.floatValue());
        if (start >= clip.duration) start = 0f;
        float room = Math.max(0f, clip.duration - start);
        return new float[]{start, fx.duration > 0f ? Math.min(fx.duration, room) : room};
    }

    /** The strength as the slider writes it; null for a clip without an effect that has one. */
    private static String strengthLabel(Clip clip, float time) {
        EffectCatalog.Style s = clip.clipEffect == null ? null : EffectCatalog.find(clip.clipEffect.style);
        return s == null || !s.hasIntensity() ? null : strengthText(EffectCatalog.clampIntensity(s, strengthAt(clip, time)));
    }

    private static KeyState strengthState(Clip clip, float time) {
        return clip.keyframes == null ? KeyState.NONE : clip.keyframes.stateAt(clip, time, VideoProperties.ValueType.Strength);
    }

    // ---- edits ---------------------------------------------------------------------------------

    /** What one undo step puts back: the clip's effect and every keyframe (the strength keys live in the clip's keyframes). */
    private static final class Snap {
        private final KeyframesSnapshot keys;
        private final EffectTemplate effect;

        private Snap(KeyframesSnapshot keys, EffectTemplate effect) {
            this.keys = keys;
            this.effect = effect;
        }

        static Snap of(Clip clip) {
            return new Snap(KeyframesSnapshot.of(clip), clip.clipEffect == null ? null : new EffectTemplate(clip.clipEffect));
        }

        void restore(Clip clip) {
            keys.restore(clip);
            clip.clipEffect = effect == null ? null : new EffectTemplate(effect);
        }
    }

    /** One undo step: runs {@code change} on the clip (again on redo); undo puts the effect and the keyframes back as they were. */
    private void commitChange(Clip clip, String undoName, Runnable change) {
        final Snap before = Snap.of(clip);
        context.executePropertyChange(undoName, () -> {
            change.run();
            changed();
        }, () -> {
            before.restore(clip);
            changed();
        });
    }

    /** One undo step: the clip's effect becomes {@code after} (null = none; the strength keyframes then go too). */
    private void commit(Clip clip, String undoName, EffectTemplate after) {
        final EffectTemplate next = after == null ? null : new EffectTemplate(after);
        commitChange(clip, undoName, () -> {
            clip.clipEffect = next == null ? null : new EffectTemplate(next);
            if (next == null) dropStrengthKeys(clip);
        });
    }

    /** The clip no longer has an effect to animate: its keyframes let go of "strength" (a keyframe left holding nothing is deleted). */
    private static void dropStrengthKeys(Clip clip) {
        if (clip.keyframes == null) return;
        for (Keyframe k : new java.util.ArrayList<>(clip.keyframes.keyframes)) {
            if (!k.holds(VideoProperties.ValueType.Strength)) continue;
            k.setHolds(VideoProperties.ValueType.Strength, false);
            if (k.holdsNothing()) clip.keyframes.keyframes.remove(k);
        }
    }

    private void changed() {
        context.refreshTimelineUI();
        context.saveProject();
        context.updatePropertiesPaneSoon();
    }

    private static boolean playheadInside(Clip clip, float time) {
        return time >= clip.startTime - 0.001f && time <= clip.startTime + clip.duration + 0.001f;
    }

    /** The strength at a global time: the keyframed value when some keyframe holds it, else the effect's own. */
    private static float strengthAt(Clip clip, float time) {
        if (clip.keyframes != null && clip.keyframes.isAnimated(VideoProperties.ValueType.Strength)) {
            return clip.keyframes.getValueAtTime(clip, time, VideoProperties.ValueType.Strength);
        }
        return clip.clipEffect == null ? 1f : clip.clipEffect.intensity();
    }

    /**
     * The slider / typed strength. Not animated: the effect's plain strength. Animated: the keyframe at the playhead (one is
     * added there when none is), because a value that no keyframe holds would be overruled by the curve at once.
     */
    private void commitStrength(Clip clip, float value) {
        if (clip.clipEffect == null) return;
        EffectCatalog.Style style = EffectCatalog.find(clip.clipEffect.style);
        if (style == null) return;
        final float clamped = EffectCatalog.clampIntensity(style, value);
        final float time = context.getCurrentTime();
        if (Math.abs(clamped - EffectCatalog.clampIntensity(style, strengthAt(clip, time))) < 1e-4f) return; // the slider reports a change twice on release
        if (clip.keyframes != null && clip.keyframes.isAnimated(VideoProperties.ValueType.Strength)) {
            if (!playheadInside(clip, time)) return; // a keyframe can't be placed outside the clip
            final int fps = context.getVideoSettings().frameRate;
            commitChange(clip, "Change Clip Effect Strength", () ->
                    clip.keyframes.setKey(clip, time, VideoProperties.ValueType.Strength, clamped, fps));
        } else {
            commitChange(clip, "Change Clip Effect Strength", () -> clip.clipEffect.setIntensity(clamped));
        }
    }

    /** The diamond: animate the strength from here on (a key at the playhead), or take the key there off. */
    private void toggleStrengthKey(Clip clip) {
        if (clip.clipEffect == null || clip.keyframes == null) return;
        final float time = context.getCurrentTime();
        if (!playheadInside(clip, time)) return;
        final int fps = context.getVideoSettings().frameRate;
        final VideoProperties.ValueType type = VideoProperties.ValueType.Strength;
        commitChange(clip, "Keyframe Clip Effect Strength", () -> {
            Keyframe at = clip.keyframes.getKeyframeAtTime(clip, time, type);
            if (at != null) {
                float held = at.value == null ? clip.clipEffect.intensity() : at.value.getValue(type);
                boolean last = clip.keyframes.holderCount(type) == 1;
                clip.keyframes.removeKey(clip, time, type);
                if (last) clip.clipEffect.setIntensity(held); // no longer animated: the strength stays where it was
            } else {
                clip.keyframes.setKey(clip, time, type, strengthAt(clip, time), fps);
            }
        });
    }

    /**
     * The typed start / duration. A window that reaches the end of the clip is stored as duration 0 = "until the clip's
     * end", so it keeps following the clip when the clip is trimmed or stretched.
     */
    private boolean commitTiming(Clip clip, float start, float length) {
        if (clip.clipEffect == null) return false;
        if (Float.isNaN(start) || start < 0f) start = 0f;
        if (start >= clip.duration) start = 0f; // it would never show: back to the beginning
        float room = clip.duration - start;
        float storedLength = (length <= 0f || length >= room - 0.001f) ? 0f : length;
        Double storedStart = start <= 0f ? null : Double.valueOf(start);
        EffectTemplate current = clip.clipEffect;
        float currentStart = current.offset == null ? 0f : current.offset.floatValue();
        if (Math.abs(currentStart - start) < 1e-4f && Math.abs(current.duration - storedLength) < 1e-4f) return false;
        EffectTemplate after = new EffectTemplate(current);
        after.offset = storedStart;
        after.duration = storedLength;
        commit(clip, "Change Clip Effect Timing", after);
        return true;
    }

    // ---- the picker ----------------------------------------------------------------------------

    private void showBrowser(Clip clip, Button owner) {
        List<TileGridDialog.Tile> tiles = new ArrayList<>();
        tiles.add(new TileGridDialog.Tile(NONE, I18n.t("None"), null, Collections.<String>emptySet(), this::noneTile, false));
        for (EffectCatalog.Style st : EffectCatalog.styles()) {
            Set<String> engines = new LinkedHashSet<>();
            for (String engine : st.engines()) {
                engines.add(EffectCatalog.ENGINE_FFMPEG.equals(engine) ? TileGridDialog.ENGINE_FFMPEG : TileGridDialog.ENGINE_OPENGL);
            }
            tiles.add(new TileGridDialog.Tile(st.key, st.title, st.author, engines,
                    () -> context.tilePreviews().effectStill(st.key, 1f),
                    false,
                    () -> context.tilePreviews().effectLoop(st.key, 1f)));
        }
        List<TileGridDialog.Section> sections = new ArrayList<>();
        sections.add(new TileGridDialog.Section(I18n.t("Clip effect"), tiles));
        Window window = owner.getScene() != null ? owner.getScene().getWindow() : null;
        String selected = peers.text(clip, c -> c.clipEffect == null ? NONE : c.clipEffect.style);
        TileGridDialog.show(window, I18n.t("Clip effect"), sections, selected, new TileGridDialog.Listener() {
            @Override
            public void onPick(TileGridDialog.Tile tile) { peers.each(clip, c -> pick(c, tile)); }

            private void pick(Clip clip, TileGridDialog.Tile tile) {
                if (NONE.equals(tile.id)) {
                    if (clip.clipEffect != null) commit(clip, "Remove Clip Effect", null);
                    return;
                }
                EffectCatalog.Style chosen = EffectCatalog.find(tile.id);
                if (chosen == null || (clip.clipEffect != null && chosen.key.equals(clip.clipEffect.style))) return;
                // A new effect starts at its own default strength; the window it shows in stays as it was.
                EffectTemplate after = clip.clipEffect == null ? new EffectTemplate(chosen.key, 0f, 0f) : new EffectTemplate(clip.clipEffect);
                after.style = chosen.key;
                after.params = null;
                commit(clip, "Change Clip Effect", after);
            }

            @Override
            public boolean onDelete(TileGridDialog.Tile tile) {
                return false;
            }
        }, null, null);
    }

    private Image noneTile() {
        if (noneTile == null) {
            int side = 96;
            WritableImage image = new WritableImage(side, side);
            PixelWriter out = image.getPixelWriter();
            for (int y = 0; y < side; y++) for (int x = 0; x < side; x++) out.setArgb(x, y, 0xFF26262B);
            noneTile = image;
        }
        return noneTile;
    }

    // ---- small pieces --------------------------------------------------------------------------

    private static Label note(String text) {
        Label l = new Label(text);
        l.setWrapText(true);
        l.getStyleClass().add("text-muted");
        l.setStyle("-fx-font-size: 11px;");
        return l;
    }

    private static HBox row(String title, TextField field) {
        Label l = new Label(title);
        l.getStyleClass().add("text-muted");
        l.setStyle("-fx-font-size: 11px;");
        l.setMinWidth(90);
        field.setPrefWidth(80);
        HBox r = new HBox(8, l, field);
        r.setAlignment(Pos.CENTER_LEFT);
        return r;
    }

    private static TextField field(float seconds) {
        return new TextField(trim(seconds));
    }

    /** Applies when Enter is pressed or the field loses focus. */
    private static void wire(TextField field, Runnable apply) {
        field.setOnAction(e -> apply.run());
        field.focusedProperty().addListener((o, was, focused) -> {
            if (!focused) apply.run();
        });
    }

    private static float parse(TextField field, float fallback) {
        try {
            return Float.parseFloat(field.getText().trim().replace(',', '.'));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static String trim(float v) {
        String s = String.format(Locale.ROOT, "%.2f", v);
        if (s.contains(".")) s = s.replaceAll("0+$", "").replaceAll("\\.$", "");
        return s.isEmpty() ? "0" : s;
    }

    private static String strengthText(float v) {
        return String.format(Locale.ROOT, "%.2f", v);
    }
}
