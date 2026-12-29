package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.data.AppSettings;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.Slider;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;

/** The height of every track: a slider with its value and a reset, in a track's menu and in Settings. The timeline follows at once. */
public final class TrackHeightRow {
    private TrackHeightRow() { }

    public static HBox build() {
        AppSettings settings = AppSettings.getInstance();
        Slider slider = new Slider(AppSettings.TRACK_HEIGHT_MIN, AppSettings.TRACK_HEIGHT_MAX, settings.getTrackHeight());
        slider.setId("track-height");
        slider.setBlockIncrement(2);
        slider.setPrefWidth(130);
        Label value = new Label(I18n.f("%d px", settings.getTrackHeight()));
        value.setMinWidth(46);
        slider.valueProperty().addListener((o, was, now) -> {
            settings.setTrackHeight((int) Math.round(now.doubleValue()));
            value.setText(I18n.f("%d px", settings.getTrackHeight()));
        });
        Button reset = new Button("\u21BA");
        reset.getStyleClass().add("button-transparent");
        reset.setTooltip(new Tooltip(I18n.t("Reset")));
        reset.setOnAction(e -> slider.setValue(AppSettings.TRACK_HEIGHT_DEFAULT));
        HBox row = new HBox(8, new Label(I18n.t("Track height")), slider, value, reset);
        row.setAlignment(Pos.CENTER_LEFT);
        return row;
    }
}
