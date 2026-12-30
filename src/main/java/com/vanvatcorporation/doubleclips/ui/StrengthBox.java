package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.data.PropertyRanges;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.control.TextField;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.function.Consumer;

/** The text box that stands in for a slider and its number while Advanced is on, so any value can be typed. */
final class StrengthBox extends TextField {

    private String shown = "";

    /** @param commit gets the number once the user is done with it (Enter, or leaving the box); it keeps it in range itself */
    StrengthBox(float value, boolean mixed, Consumer<Float> commit) {
        getStyleClass().add("editor-textfield");
        setMaxWidth(Double.MAX_VALUE);
        HBox.setHgrow(this, Priority.ALWAYS);
        show(value, mixed);
        Runnable done = () -> {
            if (getText().equals(shown)) return;
            Float v = parse(getText());
            if (v == null) { setText(shown); return; }
            v = Math.max(0f, v);
            shown = text(v);
            setText(shown);
            commit.accept(v);
        };
        setOnAction(e -> done.run());
        focusedProperty().addListener((o, was, focused) -> { if (!focused) done.run(); });
    }

    /** Follows the playhead / undo; what is being typed is left alone. */
    void show(float value, boolean mixed) {
        if (isFocused() && !getText().equals(shown)) return;
        String text = mixed ? ClipPeers.MIXED : text(value);
        if (text.equals(shown)) return;
        shown = text;
        setText(text);
    }

    /** The slider with its number, or in Advanced this box: the start of a strength's row. */
    static HBox row(Slider slider, Label number, StrengthBox box) {
        return PropertyRanges.isAdvanced() ? new HBox(8, box) : new HBox(8, slider, number);
    }

    static Float parse(String s) {
        try {
            float v = Float.parseFloat(s.trim().replace(',', '.'));
            return Float.isFinite(v) ? v : null;
        } catch (NumberFormatException notANumber) {
            return null;
        }
    }

    static String text(float v) {
        if (!Float.isFinite(v)) return ClipPeers.MIXED;
        return new BigDecimal(v).setScale(3, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString();
    }
}
