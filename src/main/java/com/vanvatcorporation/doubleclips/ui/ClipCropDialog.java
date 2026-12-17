package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.VideoProperties;
import javafx.geometry.Insets;
import javafx.scene.control.*;
import javafx.scene.layout.*;

/**
 * Internal crop / zoom / pan of ONE clip (right-click the clip). It magnifies the clip's own picture inside its frame; the media
 * file and every other clip of the same file are untouched. The preview follows live; OK commits as one undo step.
 */
public final class ClipCropDialog {
    private final PropertyContext context;
    private final Clip clip;

    public ClipCropDialog(PropertyContext context, Clip clip) {
        this.context = context;
        this.clip = clip;
    }

    public void show() {
        final VideoProperties vp = clip.videoProperties;
        final float oz = vp.valueCropZoom, ox = vp.valueCropPanX, oy = vp.valueCropPanY;

        Slider zoom = slider(1, 8, oz);
        Slider panX = slider(-1, 1, ox);
        Slider panY = slider(-1, 1, oy);
        Label zl = new Label(), xl = new Label(), yl = new Label();
        Runnable refreshLabels = () -> {
            zl.setText(String.format("%.2fx", zoom.getValue()));
            xl.setText(String.format("%.0f%%", panX.getValue() * 100));
            yl.setText(String.format("%.0f%%", panY.getValue() * 100));
            boolean can = zoom.getValue() > 1.0001;
            panX.setDisable(!can);
            panY.setDisable(!can);
        };
        Runnable live = () -> {
            vp.valueCropZoom = (float) zoom.getValue();
            vp.valueCropPanX = (float) panX.getValue();
            vp.valueCropPanY = (float) panY.getValue();
            refreshLabels.run();
            context.syncPreview();
        };
        zoom.valueProperty().addListener((o, a, b) -> live.run());
        panX.valueProperty().addListener((o, a, b) -> live.run());
        panY.valueProperty().addListener((o, a, b) -> live.run());
        refreshLabels.run();

        GridPane grid = new GridPane();
        grid.setHgap(10);
        grid.setVgap(10);
        grid.setPadding(new Insets(12));
        grid.addRow(0, new Label(I18n.t("Zoom")), zoom, zl);
        grid.addRow(1, new Label(I18n.t("Pan X")), panX, xl);
        grid.addRow(2, new Label(I18n.t("Pan Y")), panY, yl);
        Label hint = new Label(I18n.t("Crops this clip only, not the media file. The clip's frame on the canvas stays the same."));
        hint.setWrapText(true);
        hint.setMaxWidth(380);
        grid.add(hint, 0, 3, 3, 1);

        Dialog<ButtonType> dialog = new Dialog<>();
        dialog.setTitle(I18n.t("Crop / Zoom / Pan"));
        dialog.getDialogPane().setContent(grid);
        ButtonType reset = new ButtonType(I18n.t("Reset"), ButtonBar.ButtonData.LEFT);
        dialog.getDialogPane().getButtonTypes().addAll(reset, ButtonType.OK, ButtonType.CANCEL);
        Button resetBtn = (Button) dialog.getDialogPane().lookupButton(reset);
        resetBtn.addEventFilter(javafx.event.ActionEvent.ACTION, ev -> {
            ev.consume();
            zoom.setValue(1);
            panX.setValue(0);
            panY.setValue(0);
        });

        java.util.Optional<ButtonType> result = dialog.showAndWait();
        final float nz = (float) zoom.getValue(), nx = (float) panX.getValue(), ny = (float) panY.getValue();
        if (result.isPresent() && result.get() == ButtonType.OK && (nz != oz || nx != ox || ny != oy)) {
            vp.valueCropZoom = oz; vp.valueCropPanX = ox; vp.valueCropPanY = oy;   // so the command's redo is the one that applies it
            context.executePropertyChange("Crop / Zoom / Pan", () -> {
                clip.videoProperties.valueCropZoom = nz; clip.videoProperties.valueCropPanX = nx; clip.videoProperties.valueCropPanY = ny;
                context.syncPreview();
            }, () -> {
                clip.videoProperties.valueCropZoom = oz; clip.videoProperties.valueCropPanX = ox; clip.videoProperties.valueCropPanY = oy;
                context.syncPreview();
            });
        } else {
            vp.valueCropZoom = oz; vp.valueCropPanX = ox; vp.valueCropPanY = oy;
            context.syncPreview();
        }
    }

    private static Slider slider(double min, double max, double value) {
        Slider s = new Slider(min, max, value);
        s.setPrefWidth(260);
        return s;
    }
}
