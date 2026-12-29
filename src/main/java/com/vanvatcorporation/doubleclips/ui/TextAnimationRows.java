package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.AnimationChoices;
import com.vanvatcorporation.doubleclips.ClipAnimation;
import com.vanvatcorporation.doubleclips.ClipAnimationAssets;
import com.vanvatcorporation.doubleclips.SharedPackage;
import com.vanvatcorporation.doubleclips.data.editing.AnimationClip;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.vanvatcorporation.doubleclips.ui.components.GpuTilePreviews;
import com.vanvatcorporation.doubleclips.ui.components.TileGridDialog;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.Label;
import javafx.scene.layout.VBox;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * The In, Out and Loop rows of a text's own animations (under the clip's In / Out animation in the Animation tab, and in the
 * Captions panel): a button that opens the tiles and, once one is chosen, its length (a loop's: one round) and its strength.
 * It only shows {@code slots} and hands a new slot (null = none) to {@code change}; undo and saving are the caller's.
 */
final class TextAnimationRows extends VBox {
    private final GpuTilePreviews tiles;
    private final Function<ClipAnimation.Direction, AnimationClip> slots;
    private final BiConsumer<ClipAnimation.Direction, AnimationClip> change;
    /** Several clips are edited: what differs between them, and a length or strength on its own. Null: one text. */
    private final Several several;

    interface Several {
        /** 0 = which animation, 1 = the length, 2 = the strength: not the same on every clip? */
        boolean mixed(ClipAnimation.Direction d, int what);
        void tune(ClipAnimation.Direction d, Float duration, Float strength);
    }

    TextAnimationRows(GpuTilePreviews tiles, Function<ClipAnimation.Direction, AnimationClip> slots,
                      BiConsumer<ClipAnimation.Direction, AnimationClip> change) { this(tiles, slots, change, null); }

    TextAnimationRows(GpuTilePreviews tiles, Function<ClipAnimation.Direction, AnimationClip> slots,
                      BiConsumer<ClipAnimation.Direction, AnimationClip> change, Several several) {
        super(10);
        this.several = several;
        this.tiles = tiles;
        this.slots = slots;
        this.change = change;
        refresh();
    }

    /** Shows the slots as they are now. */
    void refresh() {
        ClipAnimationAssets.loadAll(); // the bundled and installed text animations; no-op after the first call
        getChildren().clear();
        for (ClipAnimation.Direction d : ClipAnimation.Direction.values()) addRow(d);
    }

    private static String titleOf(ClipAnimation.Direction d) {
        return d == ClipAnimation.Direction.IN ? "Text In" : d == ClipAnimation.Direction.OUT ? "Text Out" : "Text Loop";
    }

    private void addRow(ClipAnimation.Direction d) {
        AnimationClip slot = slots.apply(d);
        SharedPackage.TextAnimation current = slot == null ? null : SharedPackage.textAnimation(slot.type);
        Label label = new Label(I18n.t(titleOf(d)));
        label.getStyleClass().add("text-muted");
        label.setStyle("-fx-font-size: 11px;");
        Button open = new Button((mixed(d, 0) ? ClipPeers.MIXED : slot == null ? I18n.t("None") : current == null ? slot.type + " (not installed)" : current.title()) + "  \u25BE");
        open.setMaxWidth(Double.MAX_VALUE);
        open.setAlignment(Pos.CENTER_LEFT);
        open.setOnAction(e -> openTiles(d));
        getChildren().add(new VBox(4, label, open));
        if (slot == null) return;
        boolean loop = d == ClipAnimation.Direction.LOOP;
        PropertySlider length = new PropertySlider(I18n.t(loop ? "One round (s)" : "Duration (s)"), slot.duration, 0.1f, com.vanvatcorporation.doubleclips.data.PropertyRanges.max(loop ? 8f : 4f, 30f, slot.duration), 2, null,
                v -> edit(d, v, null));
        PropertySlider strength = new PropertySlider(I18n.t("Strength"), slot.strength, 0f, com.vanvatcorporation.doubleclips.data.PropertyRanges.max(2f, com.vanvatcorporation.doubleclips.data.editing.AnimStrength.MAX, slot.strength), 2, null, v -> edit(d, null, v));
        if (mixed(d, 1)) length.showMixed();
        if (mixed(d, 2)) strength.showMixed();
        getChildren().addAll(length, strength);
    }

    private boolean mixed(ClipAnimation.Direction d, int what) { return several != null && several.mixed(d, what); }

    private void edit(ClipAnimation.Direction d, Float duration, Float strength) {
        if (several != null) { several.tune(d, duration, strength); return; }
        AnimationClip now = slots.apply(d);
        if (now == null) return;
        AnimationClip next = new AnimationClip(now);
        if (duration != null) next.duration = duration;
        if (strength != null) next.strength = strength;
        if (next.duration != now.duration || next.strength != now.strength) change.accept(d, next);
    }

    private void openTiles(ClipAnimation.Direction d) {
        List<TileGridDialog.Tile> all = new ArrayList<>();
        all.add(tile(d, AnimationChoices.NONE, I18n.t("None"), null));
        for (SharedPackage.TextAnimation t : SharedPackage.textAnimations(d)) all.add(tile(d, t.id, t.title(), t.author));
        AnimationClip slot = slots.apply(d);
        TileGridDialog.show(getScene() == null ? null : getScene().getWindow(), I18n.t(titleOf(d)),
                List.of(new TileGridDialog.Section(titleOf(d), all)), mixed(d, 0) ? ClipPeers.MIXED : slot == null ? AnimationChoices.NONE : slot.type, new TileGridDialog.Listener() {
                    @Override public void onPick(TileGridDialog.Tile tile) {
                        AnimationClip now = slots.apply(d);
                        if (!mixed(d, 0) && tile.id.equals(now == null ? AnimationChoices.NONE : now.type)) return;
                        SharedPackage.TextAnimation t = SharedPackage.textAnimation(tile.id);
                        change.accept(d, t == null ? null : new AnimationClip(t.id, t.defaultSeconds(d)));
                    }

                    @Override public boolean onDelete(TileGridDialog.Tile tile) { return false; }
                }, null, null, GpuTilePreviews.ANIMATION_FPS);
    }

    private TileGridDialog.Tile tile(ClipAnimation.Direction d, String id, String name, String author) {
        return new TileGridDialog.Tile(id, name, author, Collections.emptySet(), () -> tiles.textStill(d, id), false, () -> tiles.textLoop(d, id));
    }
}
