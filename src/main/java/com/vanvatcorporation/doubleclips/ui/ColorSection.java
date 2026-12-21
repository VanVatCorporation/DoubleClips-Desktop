package com.vanvatcorporation.doubleclips.ui;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.vanvatcorporation.doubleclips.ColorGrade;
import com.vanvatcorporation.doubleclips.VideoFrameReader;
import com.vanvatcorporation.doubleclips.data.editing.AnimatedProperty.KeyState;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.Track;
import com.vanvatcorporation.doubleclips.data.storage.StorageHelper;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.Separator;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.Slider;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputDialog;
import javafx.scene.control.ToggleButton;
import javafx.scene.image.Image;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.TilePane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.FileChooser;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * The "Adjust" tab of a video or picture clip (CapCut's Adjust): Basic, HSL, Curves, Color wheel and Mask, all kept in the clip's
 * {@link ColorGrade}. A drag shows in the preview at once; letting go makes ONE undo step.
 */
final class ColorSection {

    private static final Color ACCENT = Color.web("#8b5cf6"), DARK = Color.web("#17171c");
    private static final String[] PAGES = {"Basic", "HSL", "Curves", "Color wheel", "Mask"};
    static final String[] HUE_COLORS = {"#ef4444", "#f97316", "#eab308", "#22c55e", "#06b6d4", "#3b82f6", "#8b5cf6", "#ec4899"};
    private static final Gson GSON = new GsonBuilder().excludeFieldsWithoutExposeAnnotation().create();

    private final PropertyContext context;
    private int page, hue, channel, pickedPoint = -1;
    private boolean logWheels;

    ColorSection(PropertyContext context) { this.context = context; }

    static boolean supports(Clip clip) { return clip.type == ClipType.VIDEO || clip.type == ClipType.IMAGE; }

    VBox build(Clip clip) {
        VBox box = new VBox(12);
        FlowPane pages = new FlowPane(4, 4);
        for (int i = 0; i < PAGES.length; i++) {
            final int p = i;
            pages.getChildren().add(choice(I18n.t(PAGES[i]), i == page, () -> { page = p; context.updatePropertiesPane(); }));
        }
        ColorGrade g = now(clip);
        CheckBox on = new CheckBox(I18n.t("Show the adjustments"));
        on.setSelected(g.enabled);
        on.setDisable(clip.colorGrade == null);
        on.setOnAction(e -> edit(clip, on.isSelected() ? "Show Adjustments" : "Hide Adjustments", x -> x.enabled = on.isSelected()));
        box.getChildren().addAll(pages, on);
        switch (page) {
            case 0: basic(box, clip, g); break;
            case 1: hsl(box, clip, g); break;
            case 2: curves(box, clip, g); break;
            case 3: wheels(box, clip, g); break;
            default: mask(box, clip, g); break;
        }
        box.getChildren().addAll(new Separator(), footer(clip));
        return box;
    }

    // ---- changing the clip -----------------------------------------------------------------------

    private static ColorGrade now(Clip clip) { return clip.colorGrade == null ? new ColorGrade() : ColorGrade.copy(clip.colorGrade); }

    private float shown() { return context.getTempTime() >= 0 ? context.getTempTime() : context.getCurrentTime(); }
    private double local(Clip clip) { return Math.max(0, Math.min(clip.duration, shown() - clip.startTime)); }
    private double near() { return 0.5 / Math.max(1, context.getVideoSettings().frameRate); }

    private void edit(Clip clip, String name, Consumer<ColorGrade> change) {
        ColorGrade made = now(clip);
        change.accept(made);
        put(List.of(clip), name, made.isNeutral() ? null : made);
    }

    /** One undo step that gives these clips this grade. */
    private void put(List<Clip> clips, String name, ColorGrade grade) {
        Map<Clip, ColorGrade> before = new LinkedHashMap<>();
        for (Clip c : clips) if (!ColorGrade.same(c.colorGrade, grade)) before.put(c, ColorGrade.copy(c.colorGrade));
        if (before.isEmpty()) { context.syncPreview(); return; }
        ColorGrade after = ColorGrade.copy(grade);
        context.executePropertyChange(name, () -> {
            for (Clip c : before.keySet()) c.colorGrade = ColorGrade.copy(after);
            changed();
        }, () -> {
            before.forEach((c, g) -> c.colorGrade = ColorGrade.copy(g));
            changed();
        });
    }

    private void live(Clip clip, Consumer<ColorGrade> change) {
        ColorGrade g = now(clip);
        change.accept(g);
        context.showLiveGrade(clip, g);
    }

    private void changed() {
        context.refreshTimelineUI();
        context.saveProject();
        Platform.runLater(context::updatePropertiesPane);
    }

    // ---- basic -----------------------------------------------------------------------------------

    private void basic(VBox box, Clip clip, ColorGrade g) {
        box.getChildren().addAll(
                automatic(clip, "Auto adjust", g.auto, (x, v) -> x.auto = v, px -> ColorGrade.autoFor(px, 80), "auto"),
                match(clip, g),
                automatic(clip, "Color correction", g.balance, (x, v) -> x.balance = v, px -> ColorGrade.balanceFor(px, 80), "balance"),
                hdr(clip, g), lut(clip, g), new Separator());
        for (String s : ColorGrade.SLIDERS) {
            if (s.equals(ColorGrade.EXPOSURE) || s.equals(ColorGrade.SHARPEN)) box.getChildren().add(new Separator());
            box.getChildren().add(keyed(clip, s));
        }
    }

    private Node automatic(Clip clip, String title, float[] has, BiConsumer<ColorGrade, float[]> set, Function<int[], float[]> make, String stage) {
        CheckBox on = new CheckBox(I18n.t(title));
        on.setSelected(has != null);
        on.setOnAction(e -> {
            if (!on.isSelected()) { edit(clip, "Remove " + title, x -> set.accept(x, null)); return; }
            on.setDisable(true);
            picture(clip, px -> {
                on.setDisable(false);
                if (px == null) { on.setSelected(false); return; }
                float[] made = make.apply(now(clip).before(stage, px));
                edit(clip, title, x -> set.accept(x, made));
            });
        });
        if (has == null) return on;
        return new VBox(4, on, amount(clip, title + " Amount", has[0], (x, v) -> {
            float[] a = "auto".equals(stage) ? x.auto : x.balance;
            if (a != null) a[0] = v;
        }));
    }

    private Node match(Clip clip, ColorGrade g) {
        MenuButton pick = new MenuButton(I18n.t("Pick a picture…"));
        Consumer<int[]> take = ref -> {
            if (ref == null) return;
            picture(clip, own -> { if (own != null) edit(clip, "Color Match", x -> x.match = ColorGrade.matchFor(x.before("match", own), ref, 80)); });
        };
        MenuItem file = new MenuItem(I18n.t("Import a picture…"));
        file.setOnAction(e -> {
            FileChooser fc = new FileChooser();
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter(I18n.t("Pictures"), "*.jpg", "*.jpeg", "*.png", "*.bmp", "*.gif"));
            File f = fc.showOpenDialog(pick.getScene().getWindow());
            if (f != null) background(() -> image(f), take);
        });
        pick.getItems().add(file);
        if (context.getTimeline() != null) {
            for (Track t : context.getTimeline().tracks) for (Clip c : t.clips) {
                if (c == clip || !supports(c)) continue;
                if (pick.getItems().size() == 1) pick.getItems().add(new SeparatorMenuItem());
                MenuItem item = new MenuItem(String.format(Locale.US, "%s  (%.1fs)", c.getClipName(), c.startTime));
                item.setMnemonicParsing(false);
                item.setOnAction(e -> pictureAt(c, inside(c) ? local(c) : c.duration / 2, px -> take.accept(px == null ? null : px)));
                pick.getItems().add(item);
            }
        }
        VBox v = new VBox(4, row(new Label(I18n.t("Color match")), pick));
        if (g.match != null) {
            Button off = small("Remove");
            off.setOnAction(e -> edit(clip, "Remove Color Match", x -> x.match = null));
            ((HBox) v.getChildren().get(0)).getChildren().add(off);
            v.getChildren().add(amount(clip, "Color Match Amount", g.match[0], (x, a) -> { if (x.match != null) x.match[0] = a; }));
        }
        return v;
    }

    private boolean inside(Clip c) { return shown() >= c.startTime && shown() <= c.startTime + c.duration; }

    private Node hdr(Clip clip, ColorGrade g) {
        CheckBox on = new CheckBox(I18n.t("HDR footage to normal colors"));
        on.setSelected(g.hdr != null);
        on.setOnAction(e -> edit(clip, on.isSelected() ? "Convert HDR" : "Remove HDR Conversion", x -> x.hdr = on.isSelected() ? new ColorGrade.Hdr() : null));
        if (g.hdr == null) return on;
        ComboBox<String> from = new ComboBox<>();
        from.getItems().addAll("Rec. 2100 HLG → Rec. 709", "Rec. 2100 PQ → Rec. 709");
        from.getSelectionModel().select("pq".equals(g.hdr.from) ? 1 : 0);
        from.setMaxWidth(Double.MAX_VALUE);
        from.setOnAction(e -> edit(clip, "HDR Color Space", x -> x.hdr.from = from.getSelectionModel().getSelectedIndex() == 1 ? "pq" : "hlg"));
        return new VBox(6, on, from,
                slider(clip, "Opacity", 0, 100, g.hdr.opacity, "HDR Opacity", (x, v) -> { if (x.hdr != null) x.hdr.opacity = v; }),
                slider(clip, "Peak brightness (nits)", 200, 4000, g.hdr.nits, "HDR Peak Brightness", (x, v) -> { if (x.hdr != null) x.hdr.nits = v; }));
    }

    private Node lut(Clip clip, ColorGrade g) {
        Button open = small("Import .cube…");
        open.setOnAction(e -> {
            FileChooser fc = new FileChooser();
            fc.getExtensionFilters().add(new FileChooser.ExtensionFilter("LUT", "*.cube", "*.CUBE"));
            File f = fc.showOpenDialog(open.getScene().getWindow());
            if (f == null) return;
            background(() -> ColorGrade.readCube(f.getName().replaceAll("(?i)\\.cube$", ""), new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8)), made -> {
                if (made == null) { tell("This file is not a .cube LUT."); return; }
                edit(clip, "Import LUT", x -> x.lut = made);
            });
        });
        Label title = new Label(g.lut == null ? "LUT" : "LUT: " + g.lut.name);
        VBox v = new VBox(4, row(title, open));
        if (g.lut != null) {
            Button off = small("Remove");
            off.setOnAction(e -> edit(clip, "Remove LUT", x -> x.lut = null));
            ((HBox) v.getChildren().get(0)).getChildren().add(off);
            CheckBox skin = new CheckBox(I18n.t("Protect skin tone"));
            skin.setSelected(g.lut.protectSkin);
            skin.setOnAction(e -> edit(clip, "Protect Skin Tone", x -> x.lut.protectSkin = skin.isSelected()));
            v.getChildren().addAll(amount(clip, "LUT Intensity", g.lut.amount, (x, a) -> { if (x.lut != null) x.lut.amount = a; }), skin);
        }
        return v;
    }

    /** A slider that can be keyframed: its number, a reset and the keyframe diamond. */
    private Node keyed(Clip clip, String name) {
        ColorGrade g = now(clip);
        String title = ColorGrade.title(name);
        Slider slider = new Slider(ColorGrade.min(name), 100, g.at(name, local(clip)));
        TextField number = new TextField(text(slider.getValue()));
        KeyDiamond diamond = new KeyDiamond();
        Button key = new Button();
        key.getStyleClass().add("tool-button");
        key.setPadding(new Insets(4));
        key.setGraphic(diamond);
        key.setOnAction(e -> {
            double at = local(clip);
            edit(clip, title + " Keyframe", x -> {
                int i = x.keyAt(name, at, near());
                if (i >= 0) x.removeKey(name, i); else x.putKey(name, at, x.at(name, at), near());
            });
        });
        Runnable state = () -> {
            ColorGrade c = now(clip);
            diamond.setState(!c.isKeyed(name) ? KeyState.NONE : c.keyAt(name, local(clip), near()) >= 0 ? KeyState.AT_PLAYHEAD : KeyState.ANIMATED);
            key.setDisable(!inside(clip));
        };
        state.run();
        Button reset = new Button("↺");
        reset.getStyleClass().add("tool-button");
        reset.setPadding(new Insets(4));
        reset.setAccessibleText(I18n.t("Reset"));
        reset.setVisible(g.get(name) != 0 || g.isKeyed(name));
        reset.setOnAction(e -> edit(clip, "Reset " + title, x -> x.reset(name)));
        boolean[] byCode = wire(clip, slider, number, "Change " + title, (x, v) -> x.change(name, local(clip), v, near()));
        context.addPropertyUpdater(() -> {
            state.run();
            if (slider.isValueChanging() || !now(clip).isKeyed(name)) return;
            byCode[0] = true;
            slider.setValue(now(clip).at(name, local(clip)));
            byCode[0] = false;
            if (!number.isFocused()) number.setText(text(slider.getValue()));
        });
        Label l = muted(title);
        HBox.setHgrow(l, Priority.ALWAYS);
        l.setMaxWidth(Double.MAX_VALUE);
        HBox head = new HBox(4, l, reset);
        head.setAlignment(Pos.CENTER_LEFT);
        head.setMinHeight(22);
        HBox line = new HBox(8, slider, number, key);
        line.setAlignment(Pos.CENTER_LEFT);
        return new VBox(0, head, line);
    }

    private Node amount(Clip clip, String undo, float value, BiConsumer<ColorGrade, Float> set) { return slider(clip, "Intensity", 0, 100, value, undo, set); }

    private Node slider(Clip clip, String title, float min, float max, float value, String undo, BiConsumer<ColorGrade, Float> set) {
        Slider slider = new Slider(min, max, value);
        TextField number = new TextField(text(value));
        wire(clip, slider, number, undo, set);
        HBox line = new HBox(8, slider, number);
        line.setAlignment(Pos.CENTER_LEFT);
        return new VBox(2, muted(title), line);
    }

    /** Dragging shows, letting go commits; typing commits. Returns a flag to raise around changes made by code. */
    private boolean[] wire(Clip clip, Slider slider, TextField number, String undo, BiConsumer<ColorGrade, Float> set) {
        slider.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(slider, Priority.ALWAYS);
        number.setPrefWidth(52);
        number.setMinWidth(52);
        boolean[] byCode = {false};
        slider.valueProperty().addListener((o, was, value) -> {
            if (byCode[0]) return;
            number.setText(text(value.doubleValue()));
            float v = Math.round(value.floatValue());
            if (slider.isValueChanging()) live(clip, x -> set.accept(x, v)); else edit(clip, undo, x -> set.accept(x, v));
        });
        slider.valueChangingProperty().addListener((o, was, moving) -> { if (!moving) edit(clip, undo, x -> set.accept(x, (float) Math.round(slider.getValue()))); });
        Runnable typed = () -> {
            try {
                float v = Float.parseFloat(number.getText().trim().replace(',', '.'));
                if (Math.round(v) != Math.round(slider.getValue()) && !Float.isNaN(v)) slider.setValue(v);   // the slider keeps it in range and commits
            } catch (NumberFormatException ignored) { /* not a number: the value stays */ }
            number.setText(text(slider.getValue()));
        };
        number.setOnAction(e -> typed.run());
        number.focusedProperty().addListener((o, was, focused) -> { if (!focused) typed.run(); });
        return byCode;
    }

    // ---- HSL -------------------------------------------------------------------------------------

    private void hsl(VBox box, Clip clip, ColorGrade g) {
        HBox dots = new HBox(5);
        dots.setAlignment(Pos.CENTER_LEFT);
        for (int i = 0; i < 8; i++) {
            final int h = i;
            Region dot = new Region();
            dot.setMinSize(24, 24);
            dot.setMaxSize(24, 24);
            dot.setStyle("-fx-cursor: hand; -fx-background-radius: 12; -fx-border-radius: 12; -fx-border-width: 3; -fx-background-insets: 2; -fx-background-color: "
                    + HUE_COLORS[i] + "; -fx-border-color: " + (i == hue ? "#8b5cf6" : "transparent") + ";");
            dot.setAccessibleText(ColorGrade.HUES[i]);
            dot.setOnMouseClicked(e -> { hue = h; context.updatePropertiesPane(); });
            dots.getChildren().add(dot);
        }
        Label hint = muted("");
        Button pick = small("Pick");
        pick.setOnAction(e -> pick(hint, c -> {
            double at = c.getHue();
            double[] places = {0, 30, 60, 120, 180, 240, 280, 320, 360};
            int best = 0;
            for (int i = 1; i < 9; i++) if (Math.abs(places[i] - at) < Math.abs(places[best] - at)) best = i;
            hue = best % 8;
            context.updatePropertiesPane();
        }));
        box.getChildren().addAll(dots, new HBox(8, pick, hint));
        String[] names = {"Hue", "Saturation", "Brightness"};
        for (int i = 0; i < 3; i++) {
            final int at = hue * 3 + i;
            box.getChildren().add(slider(clip, names[i], -100, 100, g.hsl == null ? 0 : g.hsl[at], "HSL " + names[i], (x, v) -> {
                if (x.hsl == null) x.hsl = new float[24];
                x.hsl[at] = v;
            }));
        }
        Button one = small("Reset this color"), all = small("Reset all");
        one.setOnAction(e -> edit(clip, "Reset HSL Color", x -> { if (x.hsl != null) for (int i = 0; i < 3; i++) x.hsl[hue * 3 + i] = 0; }));
        all.setOnAction(e -> edit(clip, "Reset HSL", x -> x.hsl = null));
        box.getChildren().add(new HBox(8, one, all));
    }

    private void pick(Label hint, Consumer<Color> take) {
        if (context.pickColorFromPreview(c -> { hint.setText(""); if (c != null) take.accept(c); })) hint.setText(I18n.t("Click a color in the preview"));
        else hint.setText(I18n.t("The preview has no picture to pick from"));
    }

    // ---- curves ----------------------------------------------------------------------------------

    private static final Color[] CURVE_COLORS = {Color.WHITE, Color.web("#f87171"), Color.web("#4ade80"), Color.web("#60a5fa")};
    private static final int GRAPH = 210;

    static float[] points(ColorGrade g, int channel) {
        float[] p = g.curves == null || channel >= g.curves.length ? null : g.curves[channel];
        return p == null || p.length < 4 ? new float[]{0, 0, 1, 1} : p;
    }

    static void setPoints(ColorGrade g, int channel, float[] p) {
        float[][] c = new float[4][];
        for (int i = 0; i < 4; i++) c[i] = g.curves != null && i < g.curves.length && g.curves[i] != null ? g.curves[i] : new float[0];
        c[channel] = Arrays.equals(p, new float[]{0, 0, 1, 1}) ? new float[0] : p;
        g.curves = c;
    }

    private void curves(VBox box, Clip clip, ColorGrade g) {
        HBox channels = new HBox(4);
        String[] names = {"Luma", "Red", "Green", "Blue"};
        for (int i = 0; i < 4; i++) {
            final int c = i;
            channels.getChildren().add(choice(I18n.t(names[i]), i == channel, () -> { channel = c; pickedPoint = -1; context.updatePropertiesPane(); }));
        }
        Canvas canvas = new Canvas(GRAPH, GRAPH);
        float[][] pts = {points(g, channel).clone()};
        boolean[] drag = {false, false};
        Runnable draw = () -> drawCurve(canvas, pts[0]);
        draw.run();
        canvas.setOnMousePressed(e -> {
            float x = clamp(e.getX() / GRAPH), y = clamp(1 - e.getY() / GRAPH);
            int best = -1;
            double near = 12;
            for (int i = 0; i < pts[0].length / 2; i++) {
                double d = Math.hypot(pts[0][i * 2] * GRAPH - e.getX(), (1 - pts[0][i * 2 + 1]) * GRAPH - e.getY());
                if (d < near) { near = d; best = i; }
            }
            drag[1] = false;
            if (best < 0) {
                best = insert(pts, x, y);
                drag[1] = best >= 0;
            } else if (e.getClickCount() == 2) {
                remove(clip, best);
                return;
            }
            pickedPoint = best;
            drag[0] = best >= 0;
            draw.run();
        });
        canvas.setOnMouseDragged(e -> {
            if (!drag[0]) return;
            drag[1] = true;
            move(pts[0], pickedPoint, clamp(e.getX() / GRAPH), clamp(1 - e.getY() / GRAPH));
            draw.run();
            live(clip, x -> setPoints(x, channel, pts[0].clone()));
        });
        canvas.setOnMouseReleased(e -> {
            if (!drag[0]) return;
            drag[0] = false;
            if (drag[1]) edit(clip, "Change " + names[channel] + " Curve", x -> setPoints(x, channel, pts[0].clone()));
        });
        Label hint = muted("Click to add a point, double-click one to delete it.");
        Button pick = small("Pick"), delete = small("Delete point"), reset = small("Reset"), all = small("Reset all");
        pick.setOnAction(e -> pick(hint, c -> {
            double tone = channel == 0 ? 0.299 * c.getRed() + 0.587 * c.getGreen() + 0.114 * c.getBlue() : channel == 1 ? c.getRed() : channel == 2 ? c.getGreen() : c.getBlue();
            float[][] p = {points(now(clip), channel).clone()};
            float[] table = ColorGrade.curveTable(p[0], 256);
            int at = insert(p, (float) tone, table[(int) Math.round(tone * 255)]);
            if (at < 0) return;
            pickedPoint = at;
            edit(clip, "Add " + names[channel] + " Curve Point", x -> setPoints(x, channel, p[0]));
        }));
        delete.setDisable(pickedPoint <= 0 || pickedPoint >= pts[0].length / 2 - 1);
        delete.setOnAction(e -> remove(clip, pickedPoint));
        reset.setOnAction(e -> { pickedPoint = -1; edit(clip, "Reset " + names[channel] + " Curve", x -> setPoints(x, channel, new float[0])); });
        all.setOnAction(e -> { pickedPoint = -1; edit(clip, "Reset Curves", x -> x.curves = null); });
        box.getChildren().addAll(channels, canvas, hint, new FlowPane(6, 6, pick, delete, reset, all));
    }

    /** Adds a point; its index, or -1 when it would sit on another one. */
    static int insert(float[][] pts, float x, float y) {
        float[] p = pts[0];
        int n = p.length / 2, at = 0;
        while (at < n && p[at * 2] < x) at++;
        if (n >= 16 || at < n && p[at * 2] - x < 0.02f || at > 0 && x - p[at * 2 - 2] < 0.02f) return -1;
        float[] out = new float[p.length + 2];
        System.arraycopy(p, 0, out, 0, at * 2);
        out[at * 2] = x;
        out[at * 2 + 1] = y;
        System.arraycopy(p, at * 2, out, at * 2 + 2, p.length - at * 2);
        pts[0] = out;
        return at;
    }

    static void move(float[] p, int i, float x, float y) {
        int n = p.length / 2;
        float low = i == 0 ? 0 : p[i * 2 - 2] + 0.02f, high = i == n - 1 ? 1 : p[i * 2 + 2] - 0.02f;
        p[i * 2] = Math.max(low, Math.min(high, x));
        p[i * 2 + 1] = y;
    }

    private void remove(Clip clip, int i) {
        float[] p = points(now(clip), channel);
        if (i <= 0 || i >= p.length / 2 - 1) return;
        float[] out = new float[p.length - 2];
        System.arraycopy(p, 0, out, 0, i * 2);
        System.arraycopy(p, i * 2 + 2, out, i * 2, out.length - i * 2);
        pickedPoint = -1;
        edit(clip, "Delete Curve Point", x -> setPoints(x, channel, out));
    }

    private void drawCurve(Canvas canvas, float[] p) {
        GraphicsContext c = canvas.getGraphicsContext2D();
        c.setFill(DARK);
        c.fillRect(0, 0, GRAPH, GRAPH);
        c.setStroke(Color.gray(0.5, 0.3));
        c.setLineWidth(1);
        for (int i = 1; i < 4; i++) {
            c.strokeLine(GRAPH * i / 4.0, 0, GRAPH * i / 4.0, GRAPH);
            c.strokeLine(0, GRAPH * i / 4.0, GRAPH, GRAPH * i / 4.0);
        }
        c.strokeLine(0, GRAPH, GRAPH, 0);
        c.setStroke(CURVE_COLORS[channel]);
        c.setLineWidth(2);
        float[] t = ColorGrade.curveTable(p, GRAPH);
        c.beginPath();
        for (int i = 0; i < GRAPH; i++) if (i == 0) c.moveTo(0, (1 - t[0]) * GRAPH); else c.lineTo(i, (1 - t[i]) * GRAPH);
        c.stroke();
        for (int i = 0; i < p.length / 2; i++) {
            double x = p[i * 2] * GRAPH, y = (1 - p[i * 2 + 1]) * GRAPH, r = i == pickedPoint ? 6 : 4.5;
            c.setFill(i == pickedPoint ? ACCENT : CURVE_COLORS[channel]);
            c.fillOval(x - r, y - r, r * 2, r * 2);
            c.setStroke(Color.WHITE);
            c.strokeOval(x - r, y - r, r * 2, r * 2);
        }
    }

    private static float clamp(double v) { return (float) Math.max(0, Math.min(1, v)); }

    // ---- colour wheels ---------------------------------------------------------------------------

    private void wheels(VBox box, Clip clip, ColorGrade g) {
        String[] names = logWheels ? new String[]{"Shadows", "Middle tone", "Highlights", "Offset"} : new String[]{"Shadows", "Middle grey", "Tint", "Offset"};
        TilePane tiles = new TilePane(8, 10);
        tiles.setPrefColumns(2);
        float[] v = logWheels ? g.log : g.primary;
        final boolean log = logWheels;
        for (int i = 0; i < 4; i++) tiles.getChildren().add(wheel(clip, names[i], i, log, v == null ? new float[16] : v));
        Button reset = small("Reset all");
        reset.setOnAction(e -> edit(clip, "Reset Color Wheels", x -> { if (log) x.log = null; else x.primary = null; }));
        box.getChildren().addAll(new HBox(4, choice(I18n.t("Primary"), !log, () -> { logWheels = false; context.updatePropertiesPane(); }),
                        choice("Log", log, () -> { logWheels = true; context.updatePropertiesPane(); })),
                tiles, slider(clip, "Intensity", 0, 100, g.wheels, "Color Wheel Intensity", (x, a) -> x.wheels = a), reset);
    }

    /** Where a colour push sits on the wheel (red to the right, green and blue a third of a turn on), and back. */
    static double[] toWheel(float r, float g, float b) { return new double[]{(2 * r - g - b) / 3, (g - b) / Math.sqrt(3)}; }

    static float[] fromWheel(double x, double y) {
        double far = Math.hypot(x, y);
        if (far > 1) { x /= far; y /= far; }
        return new float[]{(float) x, (float) (-x / 2 + y * Math.sqrt(3) / 2), (float) (-x / 2 - y * Math.sqrt(3) / 2)};
    }

    private Node wheel(Clip clip, String title, int index, boolean log, float[] all) {
        final double size = 104, mid = size / 2, radius = mid - 6;
        Canvas canvas = new Canvas(size, size);
        float[] now = Arrays.copyOfRange(all, index * 4, index * 4 + 4);
        Label numbers = muted("");
        Runnable draw = () -> {
            GraphicsContext c = canvas.getGraphicsContext2D();
            c.clearRect(0, 0, size, size);
            c.setLineWidth(5);
            for (int a = 0; a < 360; a += 4) {
                c.setStroke(Color.hsb(a, 0.85, 0.95));
                c.strokeArc(mid - radius, mid - radius, radius * 2, radius * 2, a, 5, javafx.scene.shape.ArcType.OPEN);
            }
            c.setFill(DARK);
            c.fillOval(mid - radius + 3, mid - radius + 3, radius * 2 - 6, radius * 2 - 6);
            c.setStroke(Color.gray(0.5, 0.5));
            c.setLineWidth(1);
            c.strokeLine(mid - 6, mid, mid + 6, mid);
            c.strokeLine(mid, mid - 6, mid, mid + 6);
            double[] at = toWheel(now[0], now[1], now[2]);
            double x = mid + at[0] * (radius - 8), y = mid - at[1] * (radius - 8);
            c.setFill(Color.WHITE);
            c.fillOval(x - 5, y - 5, 10, 10);
            c.setStroke(ACCENT);
            c.setLineWidth(2);
            c.strokeOval(x - 5, y - 5, 10, 10);
            numbers.setText(String.format(Locale.US, "%.2f %.2f %.2f", now[0], now[1], now[2]));
        };
        draw.run();
        Consumer<ColorGrade> set = x -> {
            float[] v = log ? x.log : x.primary;
            if (v == null) { v = new float[16]; if (log) x.log = v; else x.primary = v; }
            System.arraycopy(now, 0, v, index * 4, 4);
        };
        Consumer<javafx.scene.input.MouseEvent> to = e -> {
            float[] rgb = fromWheel((e.getX() - mid) / (radius - 8), (mid - e.getY()) / (radius - 8));
            System.arraycopy(rgb, 0, now, 0, 3);
            draw.run();
            live(clip, set);
        };
        canvas.setOnMousePressed(e -> { if (e.getClickCount() < 2) to.accept(e); });
        canvas.setOnMouseDragged(to::accept);
        canvas.setOnMouseReleased(e -> {
            if (e.getClickCount() == 2) Arrays.fill(now, 0, 3, 0);
            edit(clip, title + " Wheel", set);
        });
        Slider light = new Slider(-100, 100, now[3] * 100);
        light.setMaxWidth(size);
        light.setAccessibleText(I18n.t("Brightness"));
        light.valueProperty().addListener((o, was, value) -> {
            now[3] = Math.round(value.floatValue()) / 100f;
            if (light.isValueChanging()) live(clip, set); else edit(clip, title + " Wheel Brightness", set);
        });
        light.valueChangingProperty().addListener((o, was, moving) -> { if (!moving) edit(clip, title + " Wheel Brightness", set); });
        Button reset = new Button("↺");
        reset.getStyleClass().add("tool-button");
        reset.setPadding(new Insets(2));
        reset.setAccessibleText(I18n.t("Reset"));
        reset.setOnAction(e -> { Arrays.fill(now, 0); edit(clip, "Reset " + title + " Wheel", set); });
        HBox head = new HBox(4, new Label(I18n.t(title)), reset);
        head.setAlignment(Pos.CENTER);
        VBox v = new VBox(3, head, canvas, light, numbers);
        v.setAlignment(Pos.CENTER);
        return v;
    }

    // ---- mask ------------------------------------------------------------------------------------

    private void mask(VBox box, Clip clip, ColorGrade g) {
        box.getChildren().add(muted("The adjustments show only inside the mask."));
        FlowPane kinds = new FlowPane(4, 4);
        kinds.getChildren().add(choice(I18n.t("None"), g.mask == null, () -> edit(clip, "Remove Adjust Mask", x -> x.mask = null)));
        String[] names = {"Linear", "Mirror", "Circle", "Rectangle"};
        for (int i = 0; i < 4; i++) {
            String type = ColorGrade.Mask.TYPES[i];
            kinds.getChildren().add(choice(I18n.t(names[i]), g.mask != null && g.mask.kind() == i + 1, () -> edit(clip, "Adjust Mask", x -> {
                if (x.mask == null) x.mask = new ColorGrade.Mask();
                x.mask.type = type;
            })));
        }
        box.getChildren().add(kinds);
        if (g.mask == null) return;
        ColorGrade.Mask m = g.mask;
        box.getChildren().addAll(
                slider(clip, "Position X", 0, 100, m.x * 100, "Adjust Mask Position", (x, v) -> { if (x.mask != null) x.mask.x = v / 100; }),
                slider(clip, "Position Y", 0, 100, m.y * 100, "Adjust Mask Position", (x, v) -> { if (x.mask != null) x.mask.y = v / 100; }));
        if (m.kind() >= 3) box.getChildren().add(slider(clip, "Width", 1, 200, m.w * 100, "Adjust Mask Size", (x, v) -> { if (x.mask != null) x.mask.w = v / 100; }));
        if (m.kind() >= 2) box.getChildren().add(slider(clip, "Height", 1, 200, m.h * 100, "Adjust Mask Size", (x, v) -> { if (x.mask != null) x.mask.h = v / 100; }));
        CheckBox invert = new CheckBox(I18n.t("Invert"));
        invert.setSelected(m.invert);
        invert.setOnAction(e -> edit(clip, "Invert Adjust Mask", x -> x.mask.invert = invert.isSelected()));
        box.getChildren().addAll(
                slider(clip, "Rotation", -180, 180, m.rotation, "Adjust Mask Rotation", (x, v) -> { if (x.mask != null) x.mask.rotation = v; }),
                slider(clip, "Feather", 0, 100, m.feather, "Adjust Mask Feather", (x, v) -> { if (x.mask != null) x.mask.feather = v; }), invert);
    }

    // ---- apply to all, presets -------------------------------------------------------------------

    private Node footer(Clip clip) {
        Button all = small("Apply to all"), save = small("Save as preset"), reset = small("Reset all adjustments");
        all.setDisable(clip.colorGrade == null);
        save.setDisable(clip.colorGrade == null);
        reset.setDisable(clip.colorGrade == null);
        all.setOnAction(e -> {
            List<Clip> clips = new ArrayList<>();
            if (context.getTimeline() != null) for (Track t : context.getTimeline().tracks) for (Clip c : t.clips) if (supports(c)) clips.add(c);
            put(clips, "Apply Adjustments To All", clip.colorGrade);
        });
        reset.setOnAction(e -> put(List.of(clip), "Reset Adjustments", null));
        save.setOnAction(e -> {
            TextInputDialog ask = new TextInputDialog();
            ask.initOwner(save.getScene().getWindow());
            ask.setTitle(I18n.t("Save as preset"));
            ask.setHeaderText(null);
            ask.setContentText(I18n.t("Name"));
            ask.showAndWait().map(String::trim).filter(n -> !n.isEmpty()).ifPresent(n -> {
                try {
                    savePreset(n, clip.colorGrade.frozenAt(local(clip)));
                    context.updatePropertiesPane();
                } catch (IOException x) {
                    tell("The preset could not be saved.");
                }
            });
        });
        MenuButton presets = new MenuButton(I18n.t("Presets"));
        for (File f : presetFiles()) {
            String name = f.getName().substring(0, f.getName().length() - 5);
            MenuItem use = new MenuItem(name);
            use.setMnemonicParsing(false);
            use.setOnAction(e -> {
                ColorGrade g = readPreset(f);
                if (g != null) put(List.of(clip), "Preset " + name, g); else tell("This preset could not be read.");
            });
            presets.getItems().add(use);
        }
        if (!presets.getItems().isEmpty()) {
            javafx.scene.control.Menu delete = new javafx.scene.control.Menu(I18n.t("Delete"));
            for (File f : presetFiles()) {
                MenuItem item = new MenuItem(f.getName().substring(0, f.getName().length() - 5));
                item.setMnemonicParsing(false);
                item.setOnAction(e -> { f.delete(); context.updatePropertiesPane(); });
                delete.getItems().add(item);
            }
            presets.getItems().addAll(new SeparatorMenuItem(), delete);
        }
        presets.setDisable(presets.getItems().isEmpty());
        return new FlowPane(6, 6, all, save, presets, reset);
    }

    static File presetFolder() { return new File(StorageHelper.getAppDirectory(), "color-presets"); }

    static List<File> presetFiles() {
        File[] files = presetFolder().listFiles((d, n) -> n.endsWith(".json"));
        if (files == null) return List.of();
        Arrays.sort(files);
        return List.of(files);
    }

    static void savePreset(String name, ColorGrade grade) throws IOException {
        File dir = presetFolder();
        Files.createDirectories(dir.toPath());
        Files.write(new File(dir, name.replaceAll("[\\\\/:*?\"<>|\\x00-\\x1f]", "_") + ".json").toPath(), GSON.toJson(grade).getBytes(StandardCharsets.UTF_8));
    }

    static ColorGrade readPreset(File f) {
        try {
            return GSON.fromJson(new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8), ColorGrade.class);
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    // ---- pictures to look at ---------------------------------------------------------------------

    private interface Work<T> { T run() throws Exception; }

    private static <T> void background(Work<T> work, Consumer<T> then) {
        Thread t = new Thread(() -> {
            T made = null;
            try {
                made = work.run();
            } catch (Exception | OutOfMemoryError e) {
                System.err.println("Adjust: " + e);
            }
            final T result = made;
            Platform.runLater(() -> then.accept(result));
        }, "adjust");
        t.setDaemon(true);
        t.start();
    }

    private void picture(Clip clip, Consumer<int[]> then) { pictureAt(clip, local(clip), then); }

    /** A small copy of what the clip's own footage shows at a clip-local time; null (after saying so) when it can't be read. */
    private void pictureAt(Clip clip, double at, Consumer<int[]> then) {
        String path = clip.getAbsolutePath(context.getProject());
        double source = clip.playsBackwards() ? clip.originalDuration - clip.endClipTrim - clip.timeMap().sourceOffset(at)
                : clip.startClipTrim + clip.timeMap().sourceOffset(at);
        background(() -> clip.type == ClipType.IMAGE ? image(new File(path)) : frame(path, source), px -> {
            if (px == null) tell("This clip's picture could not be read.");
            then.accept(px);
        });
    }

    static int[] frame(String path, double second) throws IOException {
        final int w = 160, h = 90;
        int[] out = new int[w * h];
        int first = Math.max(0, (int) Math.floor(second * VideoFrameReader.FPS));
        int got = VideoFrameReader.read(path, first, 1, w, h, (i, rgb) -> {
            for (int k = 0; k < out.length; k++) out[k] = 0xff000000 | (rgb[k * 3] & 255) << 16 | (rgb[k * 3 + 1] & 255) << 8 | rgb[k * 3 + 2] & 255;
            return false;
        });
        return got > 0 ? out : null;
    }

    static int[] image(File file) {
        Image img = new Image(file.toURI().toString(), 160, 160, true, true);
        if (img.isError() || img.getPixelReader() == null) return null;
        int w = (int) img.getWidth(), h = (int) img.getHeight(), n = 0;
        int[] out = new int[w * h];
        for (int y = 0; y < h; y++) for (int x = 0; x < w; x++) {
            int p = img.getPixelReader().getArgb(x, y);
            if (p >>> 24 > 127) out[n++] = p;   // what can't be seen has no say
        }
        return n == 0 ? null : Arrays.copyOf(out, n);
    }

    // ---- small things ----------------------------------------------------------------------------

    private static void tell(String text) {
        Alert a = new Alert(Alert.AlertType.INFORMATION, I18n.t(text));
        a.setHeaderText(null);
        a.show();
    }

    private static String text(double v) { return String.valueOf(Math.round(v)); }

    private static Label muted(String text) {
        Label l = new Label(I18n.t(text));
        l.getStyleClass().add("text-muted");
        l.setStyle("-fx-font-size: 11px;");
        l.setWrapText(true);
        return l;
    }

    private static HBox row(Label title, Node control) {
        title.setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(title, Priority.ALWAYS);
        HBox h = new HBox(6, title, control);
        h.setAlignment(Pos.CENTER_LEFT);
        return h;
    }

    private static Button small(String text) {
        Button b = new Button(I18n.t(text));
        b.getStyleClass().add("tool-button");
        b.setStyle("-fx-font-size: 11px;");
        return b;
    }

    private static ToggleButton choice(String text, boolean on, Runnable click) {
        ToggleButton b = new ToggleButton(text);
        b.setSelected(on);
        b.setStyle("-fx-font-size: 11px; -fx-padding: 4 9 4 9;" + (on ? " -fx-background-color: #8b5cf6; -fx-text-fill: white;" : ""));
        b.setOnAction(e -> { b.setSelected(on); if (!on) click.run(); });
        return b;
    }
}
