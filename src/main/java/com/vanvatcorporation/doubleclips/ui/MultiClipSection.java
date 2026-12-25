package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.data.PropertyRanges;
import com.vanvatcorporation.doubleclips.data.PropertyRanges.Range;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.KeyframesSnapshot;
import com.vanvatcorporation.doubleclips.data.editing.VideoProperties.ValueType;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.data.editing.AnimatedProperty.KeyState;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Predicate;

/**
 * The properties pane for several selected clips. A field whose value differs across the clips shows "-"; setting it gives every
 * selected clip (the ones the field applies to) that value, as ONE undo step. Properties with keyframes are read and keyed at the
 * playhead, like the single-clip pane.
 */
final class MultiClipSection extends VBox {

    private final PropertyContext context;
    private final List<Clip> clips;
    private final List<Runnable> refreshers = new ArrayList<>();

    /** {@code shared} adds the fields only texts or effect clips have, built for one of them and editing all of them. */
    MultiClipSection(PropertyContext context, List<Clip> clips, java.util.function.BiConsumer<VBox, Clip> shared) {
        super(10);
        this.context = context;
        this.clips = new ArrayList<>(clips);

        Label title = new Label(String.format(I18n.t("%d clips selected"), clips.size()));
        title.getStyleClass().add("inspector-title");
        Label hint = new Label(I18n.t("A \"-\" means the clips differ. Changing a field sets it on every selected clip."));
        hint.setWrapText(true);
        hint.getStyleClass().add("text-muted");
        hint.setStyle("-fx-font-size: 11px;");
        getChildren().addAll(title, hint, modeSwitch());

        Predicate<Clip> visual = c -> c.type != ClipType.EFFECT;
        Predicate<Clip> hasAudio = c -> c.type == ClipType.AUDIO || (c.type == ClipType.VIDEO && c.isClipHasAudio());

        if (any(visual)) {
            section("Transform", visual, ValueType.PosX, ValueType.PosY, ValueType.Rot, ValueType.ScaleX, ValueType.ScaleY, ValueType.PivotX, ValueType.PivotY);
            number("Position X", ValueType.PosX, visual);
            number("Position Y", ValueType.PosY, visual);
            number("Rotation", ValueType.Rot, visual);
            CheckBox uniform = new CheckBox(I18n.t("Uniform Scale"));
            uniform.setSelected(PropertyRanges.isUniformScale());
            uniform.setOnAction(e -> PropertyRanges.setUniformScale(uniform.isSelected()));
            getChildren().add(uniform);
            number("Scale X", ValueType.ScaleX, visual);
            number("Scale Y", ValueType.ScaleY, visual);
            number("Pivot X", ValueType.PivotX, visual);
            number("Pivot Y", ValueType.PivotY, visual);
            section("Color & Effects", visual, ValueType.Opacity, ValueType.Speed, ValueType.Hue, ValueType.Saturation, ValueType.Brightness, ValueType.Temperature);
            number("Opacity", ValueType.Opacity, visual);
            number("Speed", ValueType.Speed, visual);
            number("Hue", ValueType.Hue, visual);
            number("Saturation", ValueType.Saturation, visual);
            number("Brightness", ValueType.Brightness, visual);
            number("Temperature", ValueType.Temperature, visual);
        }
        if (any(hasAudio)) {
            section(I18n.t("Audio"));
            getChildren().add(new AudioVolumeRow(context).build(where(hasAudio).get(0)));
        }
        if (any(c -> c.type == ClipType.TEXT)) {
            section(I18n.t("Text"));
            fontSize();
            share(shared, ClipType.TEXT);
        }
        share(shared, ClipType.EFFECT);
        section(I18n.t("Toggles"));
        toggle("Lock for Template", c -> true, c -> c.isLockedForTemplate, (c, v) -> c.isLockedForTemplate = v, null);
        toggle("Let template users change font and color", c -> c.type == ClipType.TEXT, c -> c.allowTemplateStyle, (c, v) -> c.allowTemplateStyle = v, null);
        toggle("Mute Audio", c -> c.type == ClipType.VIDEO || c.type == ClipType.AUDIO, c -> c.isMute, (c, v) -> c.isMute = v, null);
        toggle("Reverse", c -> c.type == ClipType.VIDEO || c.type == ClipType.AUDIO, c -> c.isReverse, (c, v) -> c.isReverse = v,
                c -> context.applyReverse(c));

        Label single = new Label(I18n.t("Name, start time, duration, trim, text content and the keyframe list belong to one clip: select a single clip to change them."));
        single.setWrapText(true);
        single.getStyleClass().add("text-muted");
        single.setStyle("-fx-font-size: 11px;");
        getChildren().add(single);

        context.addPropertyUpdater(this::refresh);
    }

    /** Simple (sliders; a mixed value shows "-") / Advanced (text boxes; a mixed value shows "-"), the same switch as the single-clip pane. */
    private HBox modeSwitch() {
        ToggleGroup group = new ToggleGroup();
        HBox row = new HBox(4);
        for (boolean advanced : new boolean[]{false, true}) {
            ToggleButton b = new ToggleButton(I18n.t(advanced ? "Advanced" : "Simple"));
            b.setToggleGroup(group);
            b.getStyleClass().add("inspector-tab");
            b.setMaxWidth(Double.MAX_VALUE);
            HBox.setHgrow(b, Priority.ALWAYS);
            b.setSelected(PropertyRanges.isAdvanced() == advanced);
            b.setOnAction(e -> {
                b.setSelected(true);
                if (PropertyRanges.isAdvanced() == advanced) return;
                PropertyRanges.setAdvanced(advanced);
                context.updatePropertiesPaneSoon();
            });
            row.getChildren().add(b);
        }
        return row;
    }

    private boolean any(Predicate<Clip> p) {
        for (Clip c : clips) if (p.test(c)) return true;
        return false;
    }

    private List<Clip> where(Predicate<Clip> p) {
        List<Clip> out = new ArrayList<>();
        for (Clip c : clips) if (p.test(c)) out.add(c);
        return out;
    }

    private void share(java.util.function.BiConsumer<VBox, Clip> shared, ClipType type) {
        List<Clip> some = where(c -> c.type == type && (type != ClipType.EFFECT || c.effect != null));
        if (some.isEmpty()) return;
        VBox fields = new VBox(10);
        shared.accept(fields, some.get(0));
        getChildren().add(fields);
    }

    // ---- keyframes: one diamond for all the clips under the playhead --------------------------------------------

    /** Several properties of one clip count as keyed only when all of them are. */
    private static KeyState stateOf(Clip clip, float time, List<ValueType> types) {
        return types.size() == 1 ? clip.keyframes.stateAt(clip, time, types.get(0)) : clip.keyframes.stateOfAll(clip, time, types);
    }

    private Button keyButton(String label, List<Clip> targets, List<ValueType> types) {
        final Clip first = targets.get(0);
        final ClipPeers peers = new ClipPeers(context, targets::contains);
        KeyDiamond diamond = new KeyDiamond();
        Button b = new Button();
        b.getStyleClass().add("tool-button");
        b.setPadding(new Insets(4));
        b.setGraphic(diamond);
        Runnable show = () -> {
            float t = time();
            diamond.setState(peers.state(first, t, c -> stateOf(c, t, types)));
            b.setDisable(!peers.anyInside(first, t));
        };
        show.run();
        refreshers.add(show);
        b.setOnAction(e -> {
            final float at = context.getCurrentTime();
            final int fps = context.getVideoSettings().frameRate;
            peers.toggleKeys(first, at, c -> stateOf(c, at, types), c -> {
                KeyframesSnapshot before = KeyframesSnapshot.of(c);
                context.executePropertyChange("Keyframe " + label, () -> {
                    if (types.size() == 1) c.keyframes.toggleKeyLinked(c, at, types.get(0), fps);
                    else c.keyframes.toggleKeys(c, at, types, fps);
                    changed();
                }, () -> {
                    before.restore(c);
                    changed();
                });
            });
        });
        return b;
    }

    private void changed() {
        context.refreshTimelineUI();
        context.saveProject();
        context.updatePropertiesPane();
    }

    private void refresh() {
        for (Runnable r : refreshers) r.run();
    }

    private void section(String label, Predicate<Clip> applies, ValueType... types) {
        Label l = new Label(I18n.t(label));
        l.getStyleClass().add("inspector-section");
        l.setStyle("-fx-font-weight: bold;");
        l.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(l, Priority.ALWAYS);
        HBox row = new HBox(8, l, keyButton(label, where(applies), List.of(types)));
        row.setAlignment(Pos.CENTER_LEFT);
        getChildren().add(row);
    }

    private void section(String label) {
        Label l = new Label(label);
        l.getStyleClass().add("inspector-section");
        l.setStyle("-fx-font-weight: bold; -fx-padding: 6 0 0 0;");
        getChildren().add(l);
    }

    private float valueOf(Clip clip, ValueType type, float time) {
        return clip.keyframes != null ? clip.keyframes.getValueAtTime(clip, time, type) : clip.videoProperties.getValue(type);
    }

    private float time() {
        float t = context.getTempTime();
        return t >= 0 ? t : context.getCurrentTime();
    }

    /** The common value of {@code type} over the clips, or NaN when they differ. */
    private float common(List<Clip> targets, ValueType type) {
        float t = time();
        float first = Float.NaN;
        for (Clip c : targets) {
            float v = valueOf(c, type, t);
            if (Float.isNaN(first)) first = v;
            else if (Math.abs(v - first) > 1e-4f) return Float.NaN;
        }
        return first;
    }

    private static Range rangeOf(ValueType type) {
        return switch (type) {
            case PosX, PosY -> Range.POSITION;
            case Rot -> Range.ROTATION;
            case ScaleX, ScaleY -> Range.SCALE;
            case PivotX, PivotY -> Range.PIVOT;
            case Speed -> Range.SPEED;
            case Hue -> Range.HUE;
            case Saturation -> Range.SATURATION;
            case Brightness -> Range.BRIGHTNESS;
            case Temperature -> Range.TEMPERATURE;
            default -> Range.OPACITY;
        };
    }

    private void number(String label, ValueType type, Predicate<Clip> applies) {
        final List<Clip> targets = where(applies);
        if (targets.isEmpty()) return;
        Range range = rangeOf(type);
        float min = range.min(), max = range.max();
        if (range == Range.POSITION) {
            var vs = context.getVideoSettings();
            float side = type == ValueType.PosX ? vs.videoWidth : vs.videoHeight;
            min *= side;
            max *= side;
        }
        if (PropertyRanges.isAdvanced()) {
            VBox box = new VBox(4);
            Label l = new Label(I18n.t(label));
            l.getStyleClass().add("text-muted");
            l.setStyle("-fx-font-size: 11px;");
            TextField tf = new TextField();
            tf.getStyleClass().add("editor-textfield");
            Runnable show = () -> {
                if (tf.isFocused()) return;
                float v = common(targets, type);
                tf.setText(Float.isNaN(v) ? "-" : shortNumber(v));
            };
            Consumer<String> commit = text -> {
                String t = text.trim().replace(',', '.');
                if (t.isEmpty() || t.equals("-")) return;
                try {
                    float val = Float.parseFloat(t);
                    float old = common(targets, type);
                    if (!Float.isFinite(val) || (!Float.isNaN(old) && Math.abs(val - old) < 1e-6f)) return;
                    apply(label, targets, type, val);
                } catch (NumberFormatException ignored) { }
            };
            tf.setOnAction(e -> commit.accept(tf.getText()));
            tf.focusedProperty().addListener((o, was, now) -> { if (!now) commit.accept(tf.getText()); });
            show.run();
            refreshers.add(show);
            box.getChildren().addAll(l, tf);
            withKey(box, label, targets, type);
            return;
        }
        float shown = common(targets, type);
        PropertySlider slider = new PropertySlider(I18n.t(label), Float.isNaN(shown) ? Math.max(min, Math.min(max, valueOf(targets.get(0), type, time()))) : shown, min, max, range.decimals, null,
                v -> apply(label, targets, type, v));
        if (Float.isNaN(shown)) slider.showMixed();
        refreshers.add(() -> {
            float v = common(targets, type);
            if (Float.isNaN(v)) slider.showMixed(); else slider.show(v);
        });
        withKey(slider, label, targets, type);
    }

    private void withKey(VBox control, String label, List<Clip> targets, ValueType type) {
        HBox.setHgrow(control, Priority.ALWAYS);
        HBox row = new HBox(8, control, keyButton(label, targets, List.of(type)));
        row.setAlignment(Pos.CENTER_LEFT);
        getChildren().add(row);
    }

    private void fontSize() {
        final List<Clip> targets = where(c -> c.type == ClipType.TEXT);
        Range range = Range.FONT_SIZE;
        float shown = Float.NaN;
        boolean same = true;
        for (Clip c : targets) {
            if (Float.isNaN(shown)) shown = c.fontSize;
            else if (Math.abs(shown - c.fontSize) > 1e-4f) same = false;
        }
        final float current = same ? shown : Float.NaN;
        PropertySlider slider = new PropertySlider(I18n.t("Font Size"), Float.isNaN(current) ? range.min() : current,
                range.min(), range.max(), range.decimals, null, v -> {
            Map<Clip, Float> before = new LinkedHashMap<>();
            for (Clip c : targets) before.put(c, c.fontSize);
            context.executePropertyChange("Change Font Size", () -> {
                for (Clip c : targets) c.fontSize = v;
                context.refreshTimelineUI();
                context.saveProject();
            }, () -> {
                before.forEach((c, old) -> c.fontSize = old);
                context.refreshTimelineUI();
                context.saveProject();
            });
        });
        if (Float.isNaN(current)) slider.showMixed();
        getChildren().add(slider);
    }

    private interface Getter { boolean get(Clip c); }
    private interface Setter { void set(Clip c, boolean v); }

    private void toggle(String label, Predicate<Clip> applies, Getter get, Setter set, Consumer<Clip> after) {
        final List<Clip> targets = where(applies);
        if (targets.isEmpty()) return;
        CheckBox box = new CheckBox(I18n.t(label));
        box.setAllowIndeterminate(true);
        Runnable show = () -> {
            int on = 0;
            for (Clip c : targets) if (get.get(c)) on++;
            if (on == 0) { box.setIndeterminate(false); box.setSelected(false); }
            else if (on == targets.size()) { box.setIndeterminate(false); box.setSelected(true); }
            else box.setIndeterminate(true);
        };
        show.run();
        box.setOnAction(e -> {
            // The click moved the box to checked / unchecked (or indeterminate); anything but indeterminate is the new value for all.
            boolean value = box.isSelected();
            if (box.isIndeterminate()) { box.setIndeterminate(false); value = true; box.setSelected(true); }
            final boolean v = value;
            Map<Clip, Boolean> before = new LinkedHashMap<>();
            for (Clip c : targets) before.put(c, get.get(c));
            context.executePropertyChange("Toggle " + label, () -> {
                for (Clip c : targets) { set.set(c, v); if (after != null) after.accept(c); }
                context.refreshTimelineUI();
                context.saveProject();
                context.updatePropertiesPane();
            }, () -> {
                before.forEach((c, old) -> { set.set(c, old); if (after != null) after.accept(c); });
                context.refreshTimelineUI();
                context.saveProject();
                context.updatePropertiesPane();
            });
        });
        getChildren().add(box);
    }

    /** Sets {@code type} to {@code val} on every target as one undo step (a key at the playhead for animated ones). */
    private void apply(String label, List<Clip> targets, ValueType type, float val) {
        final float time = context.getCurrentTime();
        final int frameRate = context.getVideoSettings().frameRate;
        final boolean uniform = (type == ValueType.ScaleX || type == ValueType.ScaleY) && PropertyRanges.isUniformScale();
        final boolean refit = type == ValueType.Speed;
        final Map<Clip, KeyframesSnapshot> before = new LinkedHashMap<>();
        final Map<Clip, Float> oldDuration = new LinkedHashMap<>();
        final Map<Clip, Map<ValueType, Float>> plan = new LinkedHashMap<>();
        for (Clip c : targets) {
            Map<ValueType, Float> values = new java.util.EnumMap<>(ValueType.class);
            values.put(type, val);
            if (uniform) {
                ValueType other = type == ValueType.ScaleX ? ValueType.ScaleY : ValueType.ScaleX;
                float old = valueOf(c, type, time), otherOld = valueOf(c, other, time);
                values.put(other, Math.abs(old) < 1e-4f ? val : otherOld * (val / old));
            }
            boolean animated = values.keySet().stream().anyMatch(c.keyframes::isAnimated);
            if (animated && !(time >= c.startTime - 0.001f && time <= c.startTime + c.duration + 0.001f)) continue; // nowhere to put a key
            plan.put(c, values);
            before.put(c, KeyframesSnapshot.of(c));
            oldDuration.put(c, c.duration);
        }
        if (plan.isEmpty()) return;
        context.executePropertyChange("Change " + label, () -> {
            plan.forEach((c, values) -> {
                values.forEach((t, v) -> {
                    if (c.keyframes.isAnimated(t)) c.keyframes.setKey(c, time, t, v, frameRate);
                    else c.videoProperties.setValue(v, t);
                });
                if (refit && (c.type == ClipType.VIDEO || c.type == ClipType.AUDIO)) c.refitDuration();
            });
            context.refreshTimelineUI();
            context.saveProject();
            context.updatePropertiesPane();
        }, () -> {
            plan.keySet().forEach(c -> {
                before.get(c).restore(c);
                if (refit) c.duration = oldDuration.get(c);
            });
            context.refreshTimelineUI();
            context.saveProject();
            context.updatePropertiesPane();
        });
    }

    private static String shortNumber(float v) {
        if (v == (long) v) return String.valueOf((long) v);
        return String.format(Locale.ROOT, "%.2f", v).replaceAll("0*$", "").replaceAll("\\.$", "");
    }
}
