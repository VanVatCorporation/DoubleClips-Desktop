package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.i18n.I18n;

import com.vanvatcorporation.doubleclips.data.editing.AnimatedProperty.KeyState;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipMask;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Line;
import javafx.scene.shape.Polygon;
import javafx.scene.shape.Rectangle;
import javafx.scene.shape.Shape;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * The "Mask" part of the properties panel (CapCut style): a tab per mask (Mask1 Rectangle, Mask2 Circle ... and a
 * plus to add one), the shape tiles, then the selected mask's settings - position, size, rotation, feather, corner,
 * how it combines with the masks before it, invert - each animatable with the same keyframe diamond as the clip's own
 * properties.
 *
 * <p>Every change is ONE undo step that swaps the clip's whole {@link Clip#masks} list (copies, so a later edit never
 * touches what undo holds). A parameter that has keyframes is edited AT THE PLAYHEAD (it keys there); one that has
 * none is edited as a plain value, exactly like the clip's Transform rows.
 */
final class MaskSection {

    private static final Color ICON = Color.web("#d8d8dc");

    private final PropertyContext context;
    private final ClipPeers peers;
    private Clip lastClip;
    /** Which of the clip's masks the shape tiles and rows edit. */
    private int selected;
    /** Whether the canvas shows the selected mask's shape and handles (instead of the clip's own box). */
    private boolean canvasEdit;

    /** Updates the open Mask tab's rows (number, slider, diamond); cleared and refilled by every build(). */
    private final List<Runnable> rowRefreshers = new ArrayList<>();
    /** The clip's masks before a slider drag began; the clip is put back to them before the drag commits as one undo step. */
    private List<ClipMask> dragOriginal;

    MaskSection(PropertyContext context) {
        this.context = context;
        this.peers = new ClipPeers(context, c -> c.type == ClipType.VIDEO || c.type == ClipType.IMAGE || c.type == ClipType.TEXT);
        // An edit in flight elsewhere (a canvas drag) moves the numbers and sliders here too.
        context.maskEditState().setOnLiveChange(() -> {
            for (Runnable r : new ArrayList<>(rowRefreshers)) r.run();
        });
    }

    /** The Mask tab is not showing: the canvas gives the clip's own box back. */
    void suspend(Clip clip) {
        context.maskEditState().set(clip, selected, false);
    }

    VBox build(Clip clip) {
        rowRefreshers.clear();
        dragOriginal = null;
        if (clip != lastClip) { lastClip = clip; selected = 0; canvasEdit = true; } // the Mask tab is open: show the handles
        List<ClipMask> masks = clip.masks == null ? new ArrayList<>() : clip.masks;
        if (selected >= masks.size()) selected = Math.max(0, masks.size() - 1);
        final boolean many = peers.several(clip); // the handles on the canvas belong to one clip
        context.maskEditState().set(clip, selected, canvasEdit && !many && !masks.isEmpty());

        VBox box = new VBox(10);
        if (!masks.isEmpty()) {
            box.getChildren().add(buildTabs(clip, masks));
            if (!many) box.getChildren().add(buildCanvasToggle());
        }
        box.getChildren().add(buildShapeTiles(clip, masks));
        if (!masks.isEmpty()) box.getChildren().add(buildSettings(clip, masks.get(selected)));
        return box;
    }

    // ---- tabs: Mask1 Rectangle | Mask2 Circle | + ----------------------------------------

    private Node buildTabs(Clip clip, List<ClipMask> masks) {
        FlowPane row = new FlowPane(6, 6);
        for (int i = 0; i < masks.size(); i++) {
            final int index = i;
            ToggleButton tab = new ToggleButton(I18n.t("Mask") + " " + (i + 1) + " " + peers.text(clip, c -> has(c, index) ? I18n.t(c.masks.get(index).shape.title) : null));
            tab.setSelected(i == selected);
            styleChip(tab, i == selected);
            tab.setOnAction(e -> { selected = index; canvasEdit = true; context.updatePropertiesPane(); });
            row.getChildren().add(tab);
        }
        Button add = new Button("+");
        add.getStyleClass().add("tool-button");
        add.setDisable(masks.size() >= ClipMask.MAX_MASKS);
        add.setOnAction(e -> {
            int newIndex = masks.size();
            editAll(clip, "Add Mask", list -> {
                if (list.size() >= ClipMask.MAX_MASKS) return;
                ClipMask m = new ClipMask(ClipMask.Shape.CIRCLE);
                if (!list.isEmpty()) m.mode = ClipMask.Mode.ADD;
                list.add(m);
            });
            selected = newIndex;
            canvasEdit = true;
            context.updatePropertiesPane();
        });
        row.getChildren().add(add);
        return row;
    }

    /** "Edit on canvas": the preview shows the mask's shape and handles; off gives the clip's own move / scale / rotate box back. */
    private Node buildCanvasToggle() {
        Label lbl = new Label(I18n.t("Edit on canvas"));
        lbl.getStyleClass().add("text-muted");
        lbl.setStyle("-fx-font-size: 11px;");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        ToggleButton toggle = new ToggleButton();
        toggle.getStyleClass().add("pill-toggle");
        toggle.setSelected(canvasEdit);
        toggle.setOnAction(e -> {
            canvasEdit = toggle.isSelected();
            context.updatePropertiesPane();
        });
        HBox row = new HBox(8, lbl, spacer, toggle);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }

    private static void styleChip(ToggleButton b, boolean on) {
        b.setStyle("-fx-background-radius: 14; -fx-padding: 4 10 4 10; -fx-font-size: 11px; -fx-text-fill: white;"
                + "-fx-background-color: " + (on ? "#007AFF" : "#3a3a40") + ";");
    }

    // ---- the shape tiles --------------------------------------------------------------------

    private Node buildShapeTiles(Clip clip, List<ClipMask> masks) {
        FlowPane grid = new FlowPane(8, 8);
        ClipMask.Shape current = masks.isEmpty() || peers.mixed(clip, c -> has(c, selected) ? c.masks.get(selected).shape : "") ? null : masks.get(selected).shape;
        for (ClipMask.Shape shape : ClipMask.Shape.values()) {
            VBox tile = new VBox(4, new StackPane(icon(shape)), caption(I18n.t(shape.title)));
            tile.setAlignment(Pos.CENTER);
            tile.setPadding(new Insets(8, 6, 6, 6));
            tile.setPrefSize(74, 70);
            boolean on = shape == current;
            tile.setStyle("-fx-background-color: #2a2a2e; -fx-background-radius: 8; -fx-border-radius: 8; -fx-border-width: 2;"
                    + "-fx-border-color: " + (on ? "#007AFF" : "transparent") + "; -fx-cursor: hand;");
            tile.setOnMouseClicked(e -> {
                if (masks.isEmpty()) {
                    editAll(clip, "Add Mask", list -> list.add(new ClipMask(shape)));
                    selected = 0;
                    canvasEdit = true;
                } else {
                    final int index = selected;
                    editAll(clip, "Change Mask Shape", list -> {
                        if (index < list.size()) list.get(index).changeShape(shape);
                        else if (index == list.size()) list.add(new ClipMask(shape)); // a clip without this mask gets one
                    });
                }
                context.updatePropertiesPane();
            });
            grid.getChildren().add(tile);
        }
        return grid;
    }

    private static Label caption(String text) {
        Label l = new Label(text);
        l.setStyle("-fx-font-size: 10px; -fx-text-fill: #b8b8c0;");
        return l;
    }

    /** A 30 x 30 picture of a shape, drawn from JavaFX shapes (no icon font needed). */
    private static Node icon(ClipMask.Shape shape) {
        javafx.scene.layout.Pane pane = new javafx.scene.layout.Pane();
        pane.setMinSize(30, 30);
        pane.setPrefSize(30, 30);
        pane.setMaxSize(30, 30);
        Shape s;
        switch (shape) {
            case LINEAR: {
                // a half-filled square cut by a straight edge
                Rectangle half = new Rectangle(3, 3, 24, 12);
                half.setFill(ICON);
                Line edge = new Line(0, 15, 30, 15);
                edge.setStroke(ICON);
                edge.setStrokeWidth(1.5);
                pane.getChildren().addAll(half, edge);
                return pane;
            }
            case MIRROR: {
                Rectangle band = new Rectangle(3, 9, 24, 12);
                band.setFill(ICON);
                Line a = new Line(0, 9, 30, 9), b = new Line(0, 21, 30, 21);
                a.setStroke(ICON); b.setStroke(ICON);
                pane.getChildren().addAll(band, a, b);
                return pane;
            }
            case CIRCLE:
                s = new Circle(15, 15, 12);
                break;
            case RECTANGLE:
                s = new Rectangle(3, 6, 24, 18);
                break;
            case HEART: {
                Polygon p = new Polygon();
                for (int i = 0; i < 40; i++) {
                    double t = i / 40.0 * 2 * Math.PI;
                    double x = 16 * Math.pow(Math.sin(t), 3);
                    double y = 13 * Math.cos(t) - 5 * Math.cos(2 * t) - 2 * Math.cos(3 * t) - Math.cos(4 * t);
                    p.getPoints().addAll(15 + x / 16 * 13, 15 - (y + 2.6) / 14.4 * 13);
                }
                s = p;
                break;
            }
            default: {
                Polygon p = new Polygon();
                for (int k = 0; k < 10; k++) {
                    double angle = -Math.PI / 2 + k * Math.PI / 5;
                    double r = (k % 2 == 0 ? 1.0 : 0.42) * 14;
                    p.getPoints().addAll(15 + Math.cos(angle) * r, 15 + Math.sin(angle) * r);
                }
                s = p;
                break;
            }
        }
        s.setFill(ICON);
        pane.getChildren().add(s);
        return pane;
    }

    // ---- the selected mask's settings ----------------------------------------------------------

    private Node buildSettings(Clip clip, ClipMask mask) {
        final int index = selected;
        VBox rows = new VBox(10);

        List<ClipMask.Param> params = new ArrayList<>();
        params.add(ClipMask.Param.X);
        params.add(ClipMask.Param.Y);
        if (mask.shape.hasWidth) params.add(ClipMask.Param.WIDTH);
        if (mask.shape.hasHeight) params.add(ClipMask.Param.HEIGHT);
        params.add(ClipMask.Param.ROTATION);
        params.add(ClipMask.Param.FEATHER);
        if (mask.shape == ClipMask.Shape.RECTANGLE) params.add(ClipMask.Param.ROUNDNESS);
        for (ClipMask.Param p : params) rows.getChildren().add(buildParamRow(clip, index, p, mask.shape));

        if (index > 0) {
            ComboBox<ClipMask.Mode> modeBox = new ComboBox<>();
            modeBox.getItems().addAll(ClipMask.Mode.values());
            modeBox.setPromptText(ClipPeers.MIXED);
            if (!peers.mixed(clip, c -> has(c, index) ? c.masks.get(index).mode : null)) modeBox.setValue(mask.mode);
            modeBox.setConverter(new javafx.util.StringConverter<>() {
                @Override public String toString(ClipMask.Mode m) { return m == null ? "" : m.title; }
                @Override public ClipMask.Mode fromString(String s) { return null; }
            });
            modeBox.setOnAction(e -> {
                ClipMask.Mode chosen = modeBox.getValue();
                if (chosen == null) return;
                editAll(clip, "Change Mask Mode", list -> { if (index < list.size()) list.get(index).mode = chosen; });
                context.updatePropertiesPane();
            });
            Label lbl = new Label(I18n.t("Combine with previous"));
            lbl.getStyleClass().add("text-muted");
            lbl.setStyle("-fx-font-size: 11px;");
            Region spacer = new Region();
            HBox.setHgrow(spacer, Priority.ALWAYS);
            HBox modeRow = new HBox(8, lbl, spacer, modeBox);
            modeRow.setAlignment(Pos.CENTER_LEFT);
            rows.getChildren().add(modeRow);
        }

        Label invertLbl = new Label(I18n.t("Invert"));
        invertLbl.getStyleClass().add("text-muted");
        invertLbl.setStyle("-fx-font-size: 11px;");
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        ToggleButton invert = new ToggleButton();
        invert.getStyleClass().add("pill-toggle");
        ClipPeers.show(invert, invertLbl, peers.mixed(clip, c -> has(c, index) ? c.masks.get(index).invert : null), mask.invert);
        invert.setOnAction(e -> {
            boolean on = invert.isSelected();
            editAll(clip, "Invert Mask", list -> { if (index < list.size()) list.get(index).invert = on; });
            context.updatePropertiesPane();
        });
        HBox invertRow = new HBox(8, invertLbl, spacer, invert);
        invertRow.setAlignment(Pos.CENTER_LEFT);
        rows.getChildren().add(invertRow);

        Button delete = new Button(I18n.t("Delete mask"));
        delete.getStyleClass().add("tool-button");
        delete.setOnAction(e -> {
            editAll(clip, "Delete Mask", list -> { if (index < list.size()) list.remove(index); });
            selected = Math.max(0, index - 1);
            context.updatePropertiesPane();
        });
        rows.getChildren().add(delete);
        return rows;
    }

    private float localTime(Clip clip, float globalTime) {
        return Math.max(0f, Math.min(globalTime - clip.startTime, clip.duration));
    }

    private boolean playheadInside(Clip clip, float time) {
        return time >= clip.startTime - 0.001f && time <= clip.startTime + clip.duration + 0.001f;
    }

    private static String number(float v) {
        return v == (long) v ? String.format("%d", (long) v)
                : String.format("%.2f", v).replaceAll("0*$", "").replaceAll("\\.$", "");
    }

    private static boolean has(Clip clip, int index) { return clip.masks != null && index < clip.masks.size(); }

    /** One parameter of the mask at {@code index} as the row writes it (at the playhead); null for a clip whose mask lacks it. */
    private String paramText(Clip clip, int index, ClipMask.Param p, float time) {
        List<ClipMask> masks = shown(clip);
        return masks == null || index >= masks.size() || !takes(masks.get(index).shape, p) ? null : number(masks.get(index).valueAt(p, localTime(clip, time)));
    }

    private static boolean takes(ClipMask.Shape shape, ClipMask.Param p) {
        return p == ClipMask.Param.WIDTH ? shape.hasWidth : p == ClipMask.Param.HEIGHT ? shape.hasHeight : p != ClipMask.Param.ROUNDNESS || shape == ClipMask.Shape.RECTANGLE;
    }

    private KeyState paramState(Clip clip, int index, ClipMask.Param p, float time) {
        List<ClipMask> masks = shown(clip);
        return masks == null || index >= masks.size() ? KeyState.NONE : masks.get(index).stateAt(p, localTime(clip, time));
    }

    /** The masks to read values from: the edit in flight if there is one, else the clip's own. */
    private List<ClipMask> shown(Clip clip) {
        List<ClipMask> live = context.maskEditState().liveFor(clip);
        return live != null ? live : clip.masks;
    }

    /**
     * One parameter: a ruler slider and a value field (both the value AT THE PLAYHEAD) and the keyframe diamond.
     * Dragging the slider streams to the preview and the canvas handles as it goes and commits ONE undo step on
     * release; typing commits on Enter / leaving the field.
     */
    private HBox buildParamRow(Clip clip, int index, ClipMask.Param p, ClipMask.Shape shape) {
        String label = p.titleFor(shape);
        ClipMask mask = clip.masks.get(index);
        float startLocal = localTime(clip, context.getCurrentTime());

        Label lbl = new Label(label);
        lbl.getStyleClass().add("text-muted");
        lbl.setStyle("-fx-font-size: 11px;");
        TextField tf = new TextField(peers.text(clip, c -> paramText(c, index, p, context.getCurrentTime())));
        tf.getStyleClass().add("editor-textfield");
        tf.setPrefWidth(64);
        tf.setMinWidth(64);
        Slider slider = new Slider(p.min, p.max, mask.valueAt(p, startLocal));
        slider.setValue(ClipPeers.thumb(slider, ClipPeers.MIXED.equals(tf.getText()), mask.valueAt(p, startLocal)));
        slider.setShowTickMarks(true);
        slider.setMajorTickUnit((p.max - p.min) / 4.0);
        slider.setMinorTickCount(4);
        HBox.setHgrow(slider, Priority.ALWAYS);
        HBox control = new HBox(8, slider, tf);
        control.setAlignment(Pos.CENTER_LEFT);
        VBox field = new VBox(2, lbl, control);
        HBox.setHgrow(field, Priority.ALWAYS);

        // Typed value: one undo step.
        Consumer<String> commitText = text -> {
            try {
                float typed = Float.parseFloat(text.trim());
                if (peers.several(clip) && text.equals(peers.text(clip, c -> paramText(c, index, p, context.getCurrentTime())))) return; // only shown, not typed
                commitAll(clip, index, p, label, typed);
            } catch (NumberFormatException ignored) {
                // not a number: the field is put back on the next refresh
            }
        };
        tf.setOnAction(e -> commitText.accept(tf.getText()));
        tf.focusedProperty().addListener((obs, was, now) -> { if (!now) commitText.accept(tf.getText()); });

        // Slider: live while dragging, one undo step at the end.
        final boolean[] fromCode = {false};
        slider.valueProperty().addListener((obs, old, now) -> {
            if (fromCode[0]) return;
            float v = now.floatValue();
            if (slider.isValueChanging()) liveValue(clip, index, p, v);
            else commitAll(clip, index, p, label, v); // a click on the track or the keyboard
        });
        slider.valueChangingProperty().addListener((obs, was, changing) -> {
            if (!changing) commitAll(clip, index, p, label, (float) slider.getValue());
        });

        Button keyButton = new Button();
        keyButton.getStyleClass().add("tool-button");
        keyButton.setPadding(new Insets(4));
        keyButton.setMaxHeight(Double.MAX_VALUE);
        KeyDiamond diamond = new KeyDiamond();
        diamond.setState(peers.state(clip, context.getCurrentTime(), c -> paramState(c, index, p, context.getCurrentTime())));
        keyButton.setGraphic(diamond);
        keyButton.setDisable(!peers.anyInside(clip, context.getCurrentTime()));
        keyButton.setOnAction(e -> {
            float time = context.getCurrentTime();
            int fps = context.getVideoSettings().frameRate;
            peers.toggleKeys(clip, time, c -> paramState(c, index, p, time), c -> {
                if (!playheadInside(c, time) || !has(c, index) || !takes(c.masks.get(index).shape, p)) return;
                float local = localTime(c, time);
                edit(c, "Keyframe Mask " + label, list -> list.get(index).toggleKey(p, local, fps));
            });
            context.updatePropertiesPane();
        });

        // Follows the playhead (scrubbing, playing) and an edit in flight (a canvas drag): number, slider and diamond.
        Runnable refresh = () -> {
            List<ClipMask> masks = shown(clip);
            if (masks == null || index >= masks.size()) return;
            float time = context.getTempTime() >= 0 ? context.getTempTime() : context.getCurrentTime();
            float local = localTime(clip, time);
            ClipMask m = masks.get(index);
            float value = m.valueAt(p, local);
            String now = peers.text(clip, c -> paramText(c, index, p, time));
            if (!tf.isFocused()) tf.setText(now);
            if (!slider.isValueChanging()) {
                fromCode[0] = true;
                slider.setValue(ClipPeers.thumb(slider, ClipPeers.MIXED.equals(now), value));
                fromCode[0] = false;
            }
            diamond.setState(peers.state(clip, time, c -> paramState(c, index, p, time)));
            keyButton.setDisable(!peers.anyInside(clip, time));
        };
        context.addPropertyUpdater(refresh);
        rowRefreshers.add(refresh);

        return new HBox(8, field, keyButton);
    }

    /** Applies a parameter value to a copy of the clip's masks the way a commit would (a keyframe at the playhead when it is animated). */
    private List<ClipMask> withValue(Clip clip, int index, ClipMask.Param p, float value, List<ClipMask> base) {
        float time = context.getCurrentTime();
        float local = localTime(clip, time);
        List<ClipMask> next = ClipMask.copyAll(base);
        ClipMask m = next.get(index);
        float clamped = Math.max(p.min, Math.min(p.max, value));
        if (m.isAnimated(p)) {
            if (!playheadInside(clip, time)) return null; // nowhere to put a keyframe
            m.setKey(p, local, clamped, context.getVideoSettings().frameRate);
        } else {
            p.set(m, clamped);
        }
        return next;
    }

    /** A slider drag in progress: preview + canvas + the other rows follow; the clip is not touched. */
    private void liveValue(Clip clip, int index, ClipMask.Param p, float value) {
        if (clip.masks == null || index >= clip.masks.size()) return;
        if (dragOriginal == null) dragOriginal = ClipMask.copyAll(clip.masks);
        List<ClipMask> next = withValue(clip, index, p, value, dragOriginal);
        if (next == null) return;
        context.maskEditState().setLive(clip, next);
        context.showLiveMasks(clip, ClipMask.copyAll(next));
    }

    /** The same value on the same mask of every selected clip that has it; one undo step. */
    private void commitAll(Clip clip, int index, ClipMask.Param p, String label, float value) {
        peers.each(clip, c -> { if (c == clip || has(c, index) && takes(c.masks.get(index).shape, p)) commitValue(c, index, p, label, value); });
        if (peers.several(clip)) context.updatePropertiesPane();
    }

    /** The end of an edit of one parameter: one undo step (or nothing when the value did not change). */
    private void commitValue(Clip clip, int index, ClipMask.Param p, String label, float value) {
        if (dragOriginal != null && clip == lastClip) {
            // the preview may have written the live masks into the clip (legacy preview): start from what it was
            clip.masks = ClipMask.copyAll(dragOriginal);
            dragOriginal = null;
        }
        context.maskEditState().setLive(null, null);
        if (clip.masks == null || index >= clip.masks.size()) return;
        float time = context.getCurrentTime();
        float local = localTime(clip, time);
        float old = clip.masks.get(index).valueAt(p, local);
        float clamped = Math.max(p.min, Math.min(p.max, value));
        List<ClipMask> next = clamped == old ? null : withValue(clip, index, p, clamped, clip.masks);
        if (next == null) {
            context.syncPreview(); // the worker may still hold the live copy
            return;
        }
        edit(clip, "Change Mask " + label, list -> {
            list.clear();
            list.addAll(next);
        });
        context.updatePropertiesPane();
    }

    // ---- editing: one undo step per change ------------------------------------------------------

    private void editAll(Clip clip, String name, Consumer<List<ClipMask>> change) { peers.each(clip, c -> edit(c, name, change)); }

    /** Runs {@code change} on a copy of the clip's masks and records the swap as one undo step (nothing when nothing changed). */
    private void edit(Clip clip, String name, Consumer<List<ClipMask>> change) {
        List<ClipMask> before = clip.copyOfMasks();
        List<ClipMask> after = clip.copyOfMasks();
        if (after == null) after = new ArrayList<>();
        change.accept(after);
        if (after.isEmpty()) after = null;
        if (java.util.Objects.equals(before, after)) return;
        List<ClipMask> redoState = copy(after);
        List<ClipMask> undoState = copy(before);
        context.executePropertyChange(name, () -> {
            clip.masks = copy(redoState);
            changed();
        }, () -> {
            clip.masks = copy(undoState);
            changed();
        });
    }

    private void changed() {
        context.refreshTimelineUI();
        context.saveProject();
        context.updatePropertiesPane();
    }

    private static List<ClipMask> copy(List<ClipMask> src) {
        if (src == null) return null;
        List<ClipMask> out = new ArrayList<>();
        for (ClipMask m : src) out.add(new ClipMask(m));
        return out;
    }
}
