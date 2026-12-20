package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.TemplateGroupEditor;
import com.vanvatcorporation.doubleclips.TemplateGrouping;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.ui.components.AppUi;
import com.vanvatcorporation.doubleclips.ui.components.MediaThumbnails;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.control.MenuButton;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ScrollPane;
import javafx.scene.image.ImageView;
import javafx.scene.input.KeyCode;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Rectangle;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import org.kordamp.ikonli.javafx.FontIcon;
import org.kordamp.ikonli.materialdesign2.MaterialDesignC;
import org.kordamp.ikonli.materialdesign2.MaterialDesignL;
import org.kordamp.ikonli.materialdesign2.MaterialDesignP;

import java.io.File;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

/**
 * "Custom group" of a template that is about to be posted (iOS: TemplateCustomGroupView): every replaceable clip is a tile, numbered
 * like its slot and coloured like its group. Click tiles to select them, then group them, add them to a group or take them out.
 * The rules are in {@link TemplateGroupEditor}. Done hands the grouping over; Cancel (or closing) changes nothing.
 */
public final class TemplateCustomGroupWindow extends Stage {
    private static final double TILE = 116;

    private final List<TemplateGrouping.Item> items;
    private final List<File> media;
    private final TemplateGroupEditor editor;
    private final MediaThumbnails thumbs = new MediaThumbnails();

    private final FlowPane chips = new FlowPane(8, 8);
    private final FlowPane tiles = new FlowPane(12, 12);
    private final Label selected = new Label();
    private final Button clearBtn = new Button(I18n.t("Clear selection"));
    private final Button resetBtn = new Button(I18n.t("Reset to automatic"));
    private final Button groupBtn = AppUi.button(I18n.t("Group"), MaterialDesignL.LINK, true);
    private final MenuButton addBtn = new MenuButton(I18n.t("Add to group"), new FontIcon(MaterialDesignP.PLUS_CIRCLE_OUTLINE));
    private final Button ungroupBtn = AppUi.button(I18n.t("Ungroup"), MaterialDesignL.LINK_OFF, false);

    /** @param initial the grouping of an earlier visit, null = automatic. {@code onDone} gets null when it is the automatic one again. */
    public static void show(Window owner, List<TemplateGrouping.Item> items, List<File> media, String[] initial, Consumer<String[]> onDone) {
        new TemplateCustomGroupWindow(owner, items, media, initial, onDone).show();
    }

    private TemplateCustomGroupWindow(Window owner, List<TemplateGrouping.Item> items, List<File> media, String[] initial, Consumer<String[]> onDone) {
        this.items = items;
        this.media = media;
        this.editor = new TemplateGroupEditor(items, initial);
        if (owner != null) initOwner(owner);
        initModality(Modality.WINDOW_MODAL);
        setTitle(I18n.t("Custom group"));

        Label hint = new Label(I18n.t("Click clips to select them, then group them. Clips in one group take the same media when someone uses the template."));
        hint.setWrapText(true);
        hint.setMinHeight(Region.USE_PREF_SIZE);
        hint.getStyleClass().add("tpl-hint");
        VBox content = new VBox(14, hint, chips, tiles);
        content.setPadding(new Insets(16));
        ScrollPane scroll = new ScrollPane(content);
        scroll.setFitToWidth(true);
        VBox.setVgrow(scroll, Priority.ALWAYS);

        clearBtn.getStyleClass().add("app-button");
        clearBtn.setOnAction(e -> { editor.clearSelection(); render(); });
        resetBtn.getStyleClass().add("app-button");
        resetBtn.setOnAction(e -> { editor.reset(); render(); });
        groupBtn.setOnAction(e -> { editor.group(); render(); });
        ungroupBtn.setOnAction(e -> { editor.ungroup(); render(); });
        addBtn.getStyleClass().add("app-button");

        Button cancel = new Button(I18n.t("Cancel"));
        cancel.getStyleClass().add("app-button");
        cancel.setOnAction(e -> close());
        Button done = new Button(I18n.t("Done"));
        done.getStyleClass().add("app-button-primary");
        done.setOnAction(e -> {
            onDone.accept(editor.isAutomatic() ? null : editor.labels());
            close();
        });

        HBox about = new HBox(8, selected, gap(), clearBtn, resetBtn);
        about.setAlignment(Pos.CENTER_LEFT);
        HBox actions = new HBox(8, groupBtn, addBtn, ungroupBtn, gap(), cancel, done);
        actions.setAlignment(Pos.CENTER_LEFT);
        VBox bar = new VBox(10, about, actions);
        bar.setPadding(new Insets(12, 16, 16, 16));

        Scene scene = new Scene(new VBox(scroll, bar), 700, 560);
        AppUi.applyAppStyles(scene);
        scene.setOnKeyPressed(e -> { if (e.getCode() == KeyCode.ESCAPE) close(); });
        setScene(scene);
        setMinWidth(620);
        setMinHeight(380);
        setOnHidden(e -> thumbs.shutdown());
        render();
    }

    private static Region gap() {
        Region r = new Region();
        HBox.setHgrow(r, Priority.ALWAYS);
        return r;
    }

    private static String groupTitle(TemplateGroupEditor.Group group) {
        return I18n.f("Group %d · %d clips", group.colorIndex + 1, group.members.size());
    }

    private static Color color(int index) { return TemplateUseWindow.PALETTE[index % TemplateUseWindow.PALETTE.length]; }

    private void render() {
        List<TemplateGroupEditor.Group> groups = editor.groups();
        chips.getChildren().clear();
        addBtn.getItems().clear();
        for (TemplateGroupEditor.Group group : groups) {
            Button chip = new Button(groupTitle(group), new Circle(5, color(group.colorIndex)));
            chip.getStyleClass().add("app-button");
            chip.setOnAction(e -> { editor.select(group); render(); });
            chips.getChildren().add(chip);

            MenuItem into = new MenuItem(groupTitle(group), new Circle(5, color(group.colorIndex)));
            into.setOnAction(e -> { editor.addTo(group); render(); });
            addBtn.getItems().add(into);
        }
        chips.setVisible(!groups.isEmpty());
        chips.setManaged(!groups.isEmpty());

        tiles.getChildren().clear();
        for (int i = 0; i < items.size(); i++) tiles.getChildren().add(tile(i));

        int count = editor.selectedCount();
        selected.setText(count == 0 ? I18n.t("Nothing selected") : I18n.f("%d selected", count));
        clearBtn.setDisable(count == 0);
        resetBtn.setDisable(editor.isAutomatic());
        groupBtn.setDisable(!editor.canGroup());
        addBtn.setDisable(!editor.canAddToGroup());
        ungroupBtn.setDisable(!editor.canUngroup());
    }

    private StackPane tile(int index) {
        TemplateGrouping.Item item = items.get(index);
        boolean isSelected = editor.isSelected(index);
        int group = editor.colorIndexOf(index);

        ImageView picture = new ImageView();
        picture.setFitWidth(TILE);
        picture.setFitHeight(TILE);
        picture.setPreserveRatio(false);
        if (index < media.size() && media.get(index).isFile()) {
            thumbs.load(media.get(index).getPath(), !item.isImage, item.mediaTime, img -> {
                if (img == null) return;
                picture.setImage(img);
                picture.setViewport(MediaThumbnails.coverSquare(img));
            });
        }
        Region shade = new Region();
        shade.setStyle("-fx-background-color: rgba(0,0,0," + (isSelected ? "0.45" : "0") + ");");

        Label number = new Label(String.valueOf(item.number));
        number.getStyleClass().add("tpl-pill");
        Label length = new Label(String.format(Locale.ROOT, "%.1fs", item.duration));
        length.getStyleClass().add("tpl-pill");
        FontIcon check = new FontIcon(isSelected ? MaterialDesignC.CHECK_CIRCLE : MaterialDesignC.CIRCLE_OUTLINE);
        check.setIconSize(20);
        check.setIconColor(isSelected ? Color.web("#4DA3FF") : Color.WHITE);
        check.setEffect(new javafx.scene.effect.DropShadow(4, Color.rgb(0, 0, 0, 0.7)));

        StackPane face = new StackPane(picture, shade, number, length, check);
        place(number, Pos.BOTTOM_LEFT);
        place(length, Pos.BOTTOM_RIGHT);
        place(check, Pos.TOP_RIGHT);
        face.getStyleClass().addAll("tpl-tile", "tpl-group-tile");
        face.setMinSize(TILE, TILE);
        face.setPrefSize(TILE, TILE);
        face.setMaxSize(TILE, TILE);
        Rectangle round = new Rectangle(TILE, TILE);
        round.setArcWidth(20);
        round.setArcHeight(20);
        face.setClip(round);
        if (group >= 0) {
            Circle dot = new Circle(6, color(group));
            dot.setStroke(Color.WHITE);
            dot.setStrokeWidth(1.5);
            Rectangle ring = new Rectangle(TILE - 4, TILE - 4, Color.TRANSPARENT);
            ring.setArcWidth(18);
            ring.setArcHeight(18);
            ring.setStroke(color(group));
            ring.setStrokeWidth(4);
            ring.setMouseTransparent(true);
            face.getChildren().addAll(ring, dot);
            place(dot, Pos.TOP_LEFT);
        }
        face.setFocusTraversable(true);
        face.setAccessibleText(I18n.f("Clip %d", item.number));
        face.setOnMouseClicked(e -> { editor.toggle(index); render(); });
        face.setOnKeyPressed(e -> {
            if (e.getCode() != KeyCode.SPACE && e.getCode() != KeyCode.ENTER) return;
            e.consume();
            editor.toggle(index);
            render();
            tiles.getChildren().get(index).requestFocus();
        });
        return face;
    }

    private static void place(javafx.scene.Node node, Pos where) {
        StackPane.setAlignment(node, where);
        StackPane.setMargin(node, new Insets(8));
    }
}
