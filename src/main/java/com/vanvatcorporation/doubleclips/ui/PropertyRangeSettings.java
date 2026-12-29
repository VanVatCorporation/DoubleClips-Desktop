package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.data.PropertyRanges;
import com.vanvatcorporation.doubleclips.data.PropertyRanges.Range;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;

/** The Settings rows that edit the Simple-mode slider ranges. */
public final class PropertyRangeSettings {

    private PropertyRangeSettings() {}

    public static void addTo(VBox group) {
        VBox rows = new VBox(8);
        fill(rows);
        Button reset = new Button(I18n.t("Reset ranges"));
        reset.setOnAction(e -> {
            PropertyRanges.reset();
            fill(rows);
        });
        Label hint = new Label(I18n.t("Slider limits of the Properties tab in Simple mode"));
        hint.getStyleClass().add("text-muted");
        hint.setWrapText(true);
        group.getChildren().addAll(hint, rows, reset);
    }

    private static void fill(VBox rows) {
        rows.getChildren().clear();
        for (Range r : Range.values()) {
            Label name = new Label(I18n.t(r.label));
            Region gap = new Region();
            HBox.setHgrow(gap, Priority.ALWAYS);
            TextField min = box(r.min());
            TextField max = box(r.max());
            Runnable commit = () -> {
                try {
                    PropertyRanges.set(r, parse(min), parse(max));
                } catch (NumberFormatException ignored) { }
                min.setText(text(r.min()));
                max.setText(text(r.max()));
            };
            for (TextField f : new TextField[]{min, max}) {
                f.setOnAction(e -> commit.run());
                f.focusedProperty().addListener((o, was, now) -> { if (!now) commit.run(); });
            }
            min.setDisable(r == Range.POSITION); // always the mirror of max
            HBox row = new HBox(8, name, gap, min, new Label("–"), max);
            row.setAlignment(Pos.CENTER_LEFT);
            rows.getChildren().add(row);
        }
    }

    private static TextField box(float v) {
        TextField f = new TextField(text(v));
        f.setPrefWidth(80);
        f.setMinWidth(Region.USE_PREF_SIZE);
        return f;
    }

    private static float parse(TextField f) { return Float.parseFloat(f.getText().trim().replace(',', '.')); }

    private static String text(float v) { return v == Math.rint(v) ? String.valueOf((int) v) : String.valueOf(v); }
}
