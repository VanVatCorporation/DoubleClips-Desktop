package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.ScriptFrame;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.TextArea;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;

import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * Advanced editing (experimental): the text editor window of a Script clip. Check = syntax and unknown names; Test run = runs the script
 * once at the playhead without keeping anything (a script never writes to the project). Save hands the new text to the caller, which
 * stores it as an undoable change.
 */
public final class ScriptEditorWindow {
    private static final String CHEAT =
            "Names:  time  frame  duration  progress  fps  this  timeline\n"
          + "timeline:  .time  .duration  .trackCount  .tracks  .track(n)  .clipNamed(name)\n"
          + "           .triggers  .lastTrigger(\"clip\" / \"transition\" / \"playhead\")\n"
          + "trigger:  .time  .type  .name   (the markers above the ruler)\n"
          + "track:  .index  .count  .clips  .clipAt(t)  .clip(i)\n"
          + "clip (read):  name start duration end track type localTime progress text\n"
          + "clip (read/write):  posX posY rot scaleX scaleY pivotX pivotY\n"
          + "                    opacity hue saturation brightness temperature\n\n"
          + "if / elif / else:   while c:   for i in range(n):   foreach x in list:\n"
          + "break   continue   switch v:  case 1, 2:  default:   (cases are indented)\n"
          + "name = value   name: number = 1   clip.prop = value   list[0] = value\n"
          + "Types: number int text bool list object any clip track trigger, your class or enum\n"
          + "def f(a, b = 1):  return a     class Ball:  x = 0  def move(self):\n"
          + "enum Mode:  IDLE  RUN   ->  Mode.RUN\n"
          + "list: [1, 2]  len(l)  .append(v)  .pop()  .contains(v)  .clear()\n"
          + "Functions: abs floor ceil round sqrt pow min max sin cos tan atan2 random\n"
          + "           clamp lerp smoothstep str int float len upper lower pad format substr\n"
          + "Tracks and clips count from 0. clipAt(t) takes timeline time (timeline.time)\n"
          + "and gives None when no clip is there.";

    private ScriptEditorWindow() {}

    public static void open(Window owner, Clip clip, Timeline timeline, Supplier<Float> playhead, Consumer<String> onSave) {
        Stage stage = new Stage();
        stage.setTitle(I18n.t("Script") + " - " + clip.getClipName());
        if (owner != null) { stage.initOwner(owner); stage.initModality(Modality.NONE); }

        final String original = clip.scriptSource == null ? "" : clip.scriptSource;
        TextArea area = new TextArea(original);
        area.setStyle("-fx-font-family: 'Consolas', 'Menlo', 'DejaVu Sans Mono', monospace; -fx-font-size: 13px;");
        area.setWrapText(false);
        VBox.setVgrow(area, Priority.ALWAYS);

        // Tab writes 4 spaces (tabs are refused by the language); Enter keeps the indent, and adds one after a ':'
        area.addEventFilter(javafx.scene.input.KeyEvent.KEY_PRESSED, e -> {
            if (e.getCode() == KeyCode.TAB && !e.isShiftDown()) {
                area.replaceSelection("    ");
                e.consume();
            } else if (e.getCode() == KeyCode.ENTER && !e.isShiftDown() && !e.isControlDown()) {
                String text = area.getText();
                int caret = area.getCaretPosition();
                int lineStart = text.lastIndexOf('\n', caret - 1) + 1;
                String line = text.substring(lineStart, caret);
                int indent = 0;
                while (indent < line.length() && line.charAt(indent) == ' ') indent++;
                String before = line.split("#", 2)[0].stripTrailing();
                String pad = " ".repeat(indent + (before.endsWith(":") ? 4 : 0));
                area.replaceSelection("\n" + pad);
                e.consume();
            }
        });

        Label status = new Label();
        status.setWrapText(true);
        Label position = new Label();
        position.getStyleClass().add("text-muted");
        area.caretPositionProperty().addListener((o, a, b) -> {
            String t = area.getText();
            int caret = Math.min(b.intValue(), t.length());
            int line = 1, col = 1;
            for (int i = 0; i < caret; i++) { if (t.charAt(i) == '\n') { line++; col = 1; } else col++; }
            position.setText(I18n.t("Line") + " " + line + ", " + I18n.t("Column") + " " + col);
        });

        Runnable check = () -> {
            String err = ScriptFrame.check(area.getText());
            show(status, err == null ? I18n.t("No problems found.") : err, err != null);
        };
        Button checkBtn = new Button(I18n.t("Check"));
        checkBtn.setOnAction(e -> check.run());
        Button testBtn = new Button(I18n.t("Test run at playhead"));
        testBtn.setOnAction(e -> {
            String err = ScriptFrame.check(area.getText());
            if (err == null) {
                // Run a copy so the unsaved text is what gets tested; nothing is kept and the project is never touched
                Clip probe = new Clip(clip);
                probe.scriptSource = area.getText();
                float t = Math.max(clip.startTime, Math.min(clip.startTime + clip.duration - 0.001f, playhead.get()));
                err = ScriptFrame.dryRun(timeline, probe, t);
                ScriptFrame.errors.remove(probe);
            }
            show(status, err == null ? I18n.t("The script ran without errors.") : err, err != null);
        });

        Button save = new Button(I18n.t("Save"));
        save.setDefaultButton(false);
        Button cancel = new Button(I18n.t("Cancel"));
        Region spacer = new Region();
        HBox.setHgrow(spacer, Priority.ALWAYS);
        HBox bar = new HBox(8, checkBtn, testBtn, position, spacer, cancel, save);
        bar.setAlignment(Pos.CENTER_LEFT);

        TextArea help = new TextArea(CHEAT);
        help.setEditable(false);
        help.setPrefRowCount(8);
        help.setStyle("-fx-font-family: 'Consolas', 'Menlo', 'DejaVu Sans Mono', monospace; -fx-font-size: 11px;");

        VBox root = new VBox(8, area, status, bar, help);
        root.setPadding(new Insets(12));
        stage.setScene(new Scene(root, 760, 640));

        save.setOnAction(e -> {
            String err = ScriptFrame.check(area.getText());
            if (err != null) {
                show(status, err, true);
                Alert a = new Alert(Alert.AlertType.CONFIRMATION, I18n.t("This script has a problem and will not run. Save it anyway?"), ButtonType.YES, ButtonType.NO);
                if (a.showAndWait().orElse(ButtonType.NO) != ButtonType.YES) return;
            }
            if (!area.getText().equals(original)) onSave.accept(area.getText());
            stage.close();
        });
        cancel.setOnAction(e -> stage.close());
        stage.setOnCloseRequest(e -> {
            if (area.getText().equals(original)) return;
            Alert a = new Alert(Alert.AlertType.CONFIRMATION, I18n.t("Close without saving your changes?"), ButtonType.YES, ButtonType.NO);
            if (a.showAndWait().orElse(ButtonType.NO) != ButtonType.YES) e.consume();
        });
        stage.show();
        area.requestFocus();
        check.run();
    }

    private static void show(Label status, String text, boolean error) {
        status.setText(text);
        status.setStyle(error ? "-fx-text-fill: #e5534b;" : "-fx-text-fill: #2f8f5b;");
    }
}
