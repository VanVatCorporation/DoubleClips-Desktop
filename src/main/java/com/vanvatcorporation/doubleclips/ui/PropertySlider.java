package com.vanvatcorporation.doubleclips.ui;

import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

import java.util.Locale;
import java.util.function.Consumer;

/**
 * A labelled slider with its value beside the label. {@code live} is called while it is being dragged, {@code commit}
 * once when it is let go (or at once for a keyboard step). A value outside the range parks the thumb at the end; the
 * readout still shows the true value and nothing is changed. One made by {@link #open} is a text box in Advanced.
 */
final class PropertySlider extends VBox {

    private final Slider slider;
    private final Label readout = new Label();
    private final int decimals;
    private StrengthBox box;
    private boolean syncing, edited;

    PropertySlider(String title, float value, float min, float max, int decimals,
                   Consumer<Float> live, Consumer<Float> commit) {
        super(4);
        this.decimals = decimals;
        Label label = new Label(title);
        label.getStyleClass().add("text-muted");
        label.setStyle("-fx-font-size: 11px;");
        readout.setStyle("-fx-font-size: 11px;");
        HBox gap = new HBox();
        HBox.setHgrow(gap, Priority.ALWAYS);
        HBox head = new HBox(6, label, gap, readout);
        head.setAlignment(Pos.CENTER_LEFT);

        slider = new Slider(min, max, Math.max(min, Math.min(max, value)));
        slider.setBlockIncrement(Math.max((max - min) / 100.0, Math.pow(10, -decimals)));
        slider.setMaxWidth(Double.MAX_VALUE);
        readout.setText(format(value));

        Runnable finish = () -> {
            if (!edited) return;
            edited = false;
            commit.accept(rounded());
        };
        slider.valueProperty().addListener((o, was, now) -> {
            if (syncing) return;
            edited = true;
            readout.setText(format(rounded()));
            if (live != null) live.accept(rounded());
            if (!slider.isValueChanging() && !slider.isPressed()) finish.run();
        });
        slider.valueChangingProperty().addListener((o, was, changing) -> { if (!changing) finish.run(); });
        slider.pressedProperty().addListener((o, was, pressed) -> { if (!pressed) finish.run(); });

        getChildren().addAll(head, slider);
    }

    /** A slider up to {@code simpleMax}, in Advanced a text box that takes anything up to {@code most}. {@code commit} gets a value in that range. */
    static PropertySlider open(String title, float value, float min, float simpleMax, float most, Consumer<Float> commit) {
        PropertySlider row = new PropertySlider(title, value, min, com.vanvatcorporation.doubleclips.data.PropertyRanges.max(simpleMax, value), 2, null, commit);
        if (!com.vanvatcorporation.doubleclips.data.PropertyRanges.isAdvanced()) return row;
        row.box = new StrengthBox(value, false, v -> commit.accept(Math.max(min, Math.min(most, v))));
        row.readout.setVisible(false);
        row.getChildren().set(1, row.box);
        return row;
    }

    /** Follows the playhead / undo; ignored while the user holds the slider. */
    void show(float value) {
        if (edited || slider.isValueChanging() || slider.isPressed()) return;
        syncing = true;
        slider.setValue(Math.max(slider.getMin(), Math.min(slider.getMax(), value)));
        syncing = false;
        readout.setText(format(value));
        if (box != null) box.show(value, false);
    }

    /** Several clips with different values: the readout says "-" and the thumb rests in the middle until the user drags it. */
    void showMixed() {
        if (edited || slider.isValueChanging() || slider.isPressed()) return;
        syncing = true;
        slider.setValue((slider.getMin() + slider.getMax()) / 2.0);
        syncing = false;
        readout.setText("-");
        if (box != null) box.show(0f, true);
    }

    private float rounded() {
        double f = Math.pow(10, decimals);
        return (float) (Math.round(slider.getValue() * f) / f);
    }

    private String format(float v) {
        return String.format(Locale.ROOT, "%." + decimals + "f", v);
    }
}
