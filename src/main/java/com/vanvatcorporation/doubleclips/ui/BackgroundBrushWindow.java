package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.data.ProjectData;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.helper.BackgroundCutout;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.ui.components.AppUi;
import javafx.application.Platform;
import javafx.embed.swing.SwingFXUtils;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.canvas.Canvas;
import javafx.scene.canvas.GraphicsContext;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.RadioButton;
import javafx.scene.control.Slider;
import javafx.scene.control.ToggleButton;
import javafx.scene.control.ToggleGroup;
import javafx.scene.image.Image;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.StrokeLineCap;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import javax.imageio.ImageIO;
import java.awt.BasicStroke;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BiConsumer;

/**
 * Remove Background's brush: the clip's own picture (the frame at the playhead, for a video), and the user paints over it:
 * RED where the picture must go, GREEN where it must stay. The strokes are saved as a PNG next to the cut-out
 * ({@link BackgroundCutout#strokesFile}) and are laid over the whole clip by the cut-out's finish step ({@code MaskEdge}), so for a
 * video they hold for every frame: ideal for a still camera and a subject that doesn't move across the painted spots.
 */
final class BackgroundBrushWindow {
    private static final int SAVE_EDGE = 1024;

    private static final class Stroke {
        final boolean erase;
        final double size; // fraction of the picture's width
        final List<double[]> points = new ArrayList<>(); // fractions of width / height
        Stroke(boolean erase, double size) { this.erase = erase; this.size = size; }
    }

    private final Clip clip;
    private final ProjectData project;
    private final BiConsumer<Boolean, String> onDone; // (true, the strokes' new key or null for none) when strokes were saved; the cut-out must be finished again
    private final Stage stage = new Stage();
    private final Canvas canvas = new Canvas();
    private final StackPane holder = new StackPane();
    private final List<Stroke> strokes = new ArrayList<>();
    private BufferedImage picture;      // the clip's own frame
    private BufferedImage cutPreview;   // its current cut-out, with transparency (null until asked for)
    private BufferedImage base;         // strokes saved before
    private Image fxPicture, fxCut;
    private boolean showCut;
    private final Label status = new Label();

    static void show(Window owner, Clip clip, ProjectData project, double timeInSource, BiConsumer<Boolean, String> onDone) {
        new BackgroundBrushWindow(owner, clip, project, timeInSource, onDone);
    }

    private BackgroundBrushWindow(Window owner, Clip clip, ProjectData project, double timeInSource, BiConsumer<Boolean, String> onDone) {
        this.clip = clip;
        this.project = project;
        this.onDone = onDone;

        ToggleGroup tool = new ToggleGroup();
        RadioButton erase = new RadioButton(I18n.t("Erase (red)"));
        erase.setToggleGroup(tool);
        erase.setSelected(true);
        RadioButton keep = new RadioButton(I18n.t("Keep (green)"));
        keep.setToggleGroup(tool);
        Slider size = new Slider(1, 25, 6);
        size.setPrefWidth(160);
        Label sizeLabel = new Label(I18n.t("Brush size"));
        sizeLabel.getStyleClass().add("text-muted");
        ToggleButton cut = new ToggleButton(I18n.t("Show cut-out"));
        cut.setOnAction(e -> {
            showCut = cut.isSelected();
            if (showCut && cutPreview == null) loadCutPreview(timeInSource);
            redraw();
        });
        Button undo = new Button(I18n.t("Undo"));
        undo.setOnAction(e -> {
            if (!strokes.isEmpty()) strokes.remove(strokes.size() - 1);
            redraw();
        });
        Button clear = new Button(I18n.t("Clear all"));
        clear.setOnAction(e -> {
            strokes.clear();
            base = null;
            redraw();
        });
        HBox tools = new HBox(12, erase, keep, sizeLabel, size, cut, undo, clear);
        tools.setAlignment(Pos.CENTER_LEFT);

        status.setText(I18n.t("Loading…"));
        status.getStyleClass().add("text-muted");
        holder.getChildren().add(canvas);
        holder.setStyle("-fx-background-color: #202020;");
        holder.setMinSize(200, 150);
        VBox.setVgrow(holder, Priority.ALWAYS);

        Label hint = new Label(I18n.t("Paint red where the picture must go and green where it must stay. For a video the strokes hold for every frame."));
        hint.setWrapText(true);
        hint.getStyleClass().add("text-muted");

        Button cancel = new Button(I18n.t("Cancel"));
        cancel.setOnAction(e -> stage.close());
        Button apply = new Button(I18n.t("Apply"));
        apply.setDefaultButton(true);
        apply.setOnAction(e -> save());
        Region grow = new Region();
        HBox.setHgrow(grow, Priority.ALWAYS);
        HBox bottom = new HBox(10, status, grow, cancel, apply);
        bottom.setAlignment(Pos.CENTER_LEFT);

        VBox root = new VBox(10, tools, holder, hint, bottom);
        root.setPadding(new Insets(14));

        // painting
        final Stroke[] current = {null};
        canvas.setOnMousePressed(e -> {
            if (picture == null) return;
            current[0] = new Stroke(erase.isSelected(), size.getValue() / 100.0);
            strokes.add(current[0]);
            add(current[0], e.getX(), e.getY());
            redraw();
        });
        canvas.setOnMouseDragged(e -> {
            if (current[0] == null) return;
            add(current[0], e.getX(), e.getY());
            redraw();
        });
        canvas.setOnMouseReleased(e -> current[0] = null);
        holder.widthProperty().addListener((o, a, b) -> fit());
        holder.heightProperty().addListener((o, a, b) -> fit());

        stage.setTitle(I18n.t("Brush"));
        if (owner != null) {
            stage.initOwner(owner);
            stage.initModality(Modality.WINDOW_MODAL);
        }
        Scene scene = new Scene(root, 900, 680);
        AppUi.applyAppStyles(scene);
        stage.setScene(scene);
        stage.show();
        loadPicture(timeInSource);
    }

    private void add(Stroke stroke, double x, double y) {
        stroke.points.add(new double[]{Math.max(0, Math.min(1, x / canvas.getWidth())), Math.max(0, Math.min(1, y / canvas.getHeight()))});
    }

    private void loadPicture(double timeInSource) {
        Thread t = new Thread(() -> {
            try {
                String source = clip.getAbsolutePath(project);
                BufferedImage frame = clip.type == ClipType.VIDEO ? BackgroundCutout.frameAt(source, timeInSource) : BackgroundCutout.decodeStill(source);
                File saved = BackgroundCutout.strokesFile(clip, project);
                BufferedImage before = saved != null && saved.isFile() ? ImageIO.read(saved) : null;
                Platform.runLater(() -> {
                    picture = frame;
                    base = before;
                    fxPicture = SwingFXUtils.toFXImage(frame, null);
                    status.setText("");
                    fit();
                });
            } catch (Exception e) {
                Platform.runLater(() -> status.setText(I18n.t("Could not read the picture") + ": " + e.getMessage()));
            }
        }, "brush-picture");
        t.setDaemon(true);
        t.start();
    }

    private void loadCutPreview(double timeInSource) {
        Thread t = new Thread(() -> {
            try {
                BufferedImage frame = BackgroundCutout.cutFrameAt(clip, project, timeInSource);
                if (frame == null) return;
                Platform.runLater(() -> {
                    cutPreview = frame;
                    fxCut = SwingFXUtils.toFXImage(frame, null);
                    redraw();
                });
            } catch (Exception ignored) {
                // the preview is a convenience
            }
        }, "brush-cut");
        t.setDaemon(true);
        t.start();
    }

    /** The canvas takes the picture's shape, as large as the window allows. */
    private void fit() {
        if (picture == null) return;
        double w = holder.getWidth(), h = holder.getHeight();
        if (w < 50 || h < 50) return;
        double scale = Math.min(w / picture.getWidth(), h / picture.getHeight());
        canvas.setWidth(Math.max(1, Math.floor(picture.getWidth() * scale)));
        canvas.setHeight(Math.max(1, Math.floor(picture.getHeight() * scale)));
        redraw();
    }

    private void redraw() {
        if (picture == null) return;
        GraphicsContext g = canvas.getGraphicsContext2D();
        double w = canvas.getWidth(), h = canvas.getHeight();
        g.clearRect(0, 0, w, h);
        if (showCut && fxCut != null) {
            for (int y = 0; y < h; y += 12) for (int x = 0; x < w; x += 12) {
                g.setFill(((x / 12 + y / 12) % 2 == 0) ? Color.web("#555") : Color.web("#777"));
                g.fillRect(x, y, 12, 12);
            }
            g.drawImage(fxCut, 0, 0, w, h);
        } else {
            g.drawImage(fxPicture, 0, 0, w, h);
        }
        if (base != null) g.drawImage(tinted(base), 0, 0, w, h);
        g.setLineCap(StrokeLineCap.ROUND);
        for (Stroke s : strokes) {
            g.setStroke(s.erase ? Color.rgb(255, 0, 0, 0.55) : Color.rgb(0, 220, 0, 0.55));
            g.setLineWidth(Math.max(1, s.size * w));
            double[] last = null;
            for (double[] p : s.points) {
                double px = p[0] * w, py = p[1] * h;
                if (last == null) g.strokeLine(px, py, px, py); else g.strokeLine(last[0] * w, last[1] * h, px, py);
                last = p;
            }
        }
    }

    /** The saved strokes drawn half transparent, like the new ones. */
    private static Image tinted(BufferedImage strokes) {
        BufferedImage copy = new BufferedImage(strokes.getWidth(), strokes.getHeight(), BufferedImage.TYPE_INT_ARGB);
        int[] px = strokes.getRGB(0, 0, strokes.getWidth(), strokes.getHeight(), null, 0, strokes.getWidth());
        for (int i = 0; i < px.length; i++) {
            int a = ((px[i] >>> 24) & 0xFF) * 55 / 100;
            px[i] = (a << 24) | (px[i] & 0xFFFFFF);
        }
        copy.setRGB(0, 0, copy.getWidth(), copy.getHeight(), px, 0, copy.getWidth());
        return SwingFXUtils.toFXImage(copy, null);
    }

    private void save() {
        if (picture == null) return;
        double scale = Math.min(1.0, SAVE_EDGE / (double) Math.max(picture.getWidth(), picture.getHeight()));
        int w = Math.max(1, (int) Math.round(picture.getWidth() * scale)), h = Math.max(1, (int) Math.round(picture.getHeight() * scale));
        try {
            if (strokes.isEmpty() && base == null) {
                // nothing painted and nothing before: the strokes are cleared when there were some, else nothing changed
                boolean had = clip.removeBackgroundStrokes != null;
                stage.close();
                onDone.accept(had, null);
                return;
            }
            BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
            Graphics2D g = out.createGraphics();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            if (base != null) g.drawImage(base, 0, 0, w, h, null);
            for (Stroke s : strokes) {
                g.setColor(s.erase ? new java.awt.Color(255, 0, 0, 255) : new java.awt.Color(0, 255, 0, 255));
                g.setStroke(new BasicStroke((float) Math.max(1, s.size * w), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                double[] last = null;
                for (double[] p : s.points) {
                    double px = p[0] * w, py = p[1] * h;
                    if (last == null) g.drawLine((int) Math.round(px), (int) Math.round(py), (int) Math.round(px), (int) Math.round(py));
                    else g.drawLine((int) Math.round(last[0] * w), (int) Math.round(last[1] * h), (int) Math.round(px), (int) Math.round(py));
                    last = p;
                }
            }
            g.dispose();
            java.io.ByteArrayOutputStream png = new java.io.ByteArrayOutputStream();
            ImageIO.write(out, "png", png);
            // Saved under a name made from its content: never overwrites, so the app's Undo only has to point the clip at the old key.
            String key = BackgroundCutout.saveStrokes(clip, project, png.toByteArray());
            stage.close();
            onDone.accept(!key.equals(clip.removeBackgroundStrokes), key);
        } catch (Exception e) {
            status.setText(I18n.t("Could not save the strokes") + ": " + e.getMessage());
        }
    }
}
