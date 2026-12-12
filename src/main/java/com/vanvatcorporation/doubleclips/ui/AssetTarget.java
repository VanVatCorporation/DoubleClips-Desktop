package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.AssetLibrary;
import com.vanvatcorporation.doubleclips.drive.AssetKind;
import javafx.stage.Window;

import java.io.File;

/**
 * Where downloaded media and fonts go when the Assets browser is opened from the editor: straight into the open project (no project
 * picker), as on iOS. The main window's Assets tab has no target: effects and packs are still installed, the rest is saved as a file.
 */
public interface AssetTarget {
    /** The editor window (the owner of the Assets window). */
    Window window();

    /** The open project's title, for the button ("Add to My Video"). */
    String projectTitle();

    /** The open project (a folder asset is added under its Clips folder). */
    com.vanvatcorporation.doubleclips.data.ProjectData project();

    /** Files were added to the project's Clips (a folder asset): redraw the Media tab and make the preview files. Called on the FX thread. */
    default void onFilesAdded() { }

    /**
     * Adds a downloaded video / image / audio / font to the project. Called on the FX thread; may show its own progress.
     * @return a short line for the user ("Added to the Media tab")
     */
    String add(File file, AssetKind kind) throws AssetLibrary.InstallException;

    /**
     * Advanced editing (experimental): applies a script's formulas to the selected clip (after the warnings were accepted). Undoable.
     * @return a short line for the user
     */
    default String applyScript(com.vanvatcorporation.doubleclips.ScriptAsset script) throws AssetLibrary.InstallException {
        throw new AssetLibrary.InstallException(com.vanvatcorporation.doubleclips.i18n.I18n.t("Open the editor, select a clip, and apply the script from Assets there."));
    }

    /** The name of the clip a script would be applied to, or null when no clip is selected. */
    default String scriptClipName() { return null; }
}
