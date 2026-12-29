package com.vanvatcorporation.doubleclips.ui;

import com.vanvatcorporation.doubleclips.data.editing.Clip;

/**
 * What the handles on the preview do for the selected clip: move / scale / turn its box, or pull its corners into a perspective. The
 * pivot's cross is there in both. The properties panel sets it, the preview gizmo reads it. It belongs to one clip: any other clip has the plain box.
 */
public enum GizmoMode {
    BOX, PERSPECTIVE;

    private static Clip clip;
    private static GizmoMode mode = BOX;
    private static Runnable onChange = () -> {};

    /** Called whenever the mode changes; the gizmo redraws. */
    public static void setOnChange(Runnable listener) { onChange = listener == null ? () -> {} : listener; }

    public static void set(Clip c, GizmoMode m) {
        clip = m == BOX ? null : c;
        mode = m;
        onChange.run();
    }

    public static GizmoMode of(Clip c) { return c != null && c == clip ? mode : BOX; }
}
