package com.vanvatcorporation.doubleclips;

import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.VideoProperties.ValueType;

/** `java ... FormulasSelfTest` prints "ok" or what failed. */
public class FormulasSelfTest {
    static int bad;
    static void eq(String what, float got, float want) {
        if (Math.abs(got - want) > 1e-4) { bad++; System.out.println("FAIL " + what + ": got " + got + " want " + want); }
    }
    public static void main(String[] a) {
        Clip c = new Clip();
        c.startTime = 2f; c.duration = 4f;
        c.videoProperties = new com.vanvatcorporation.doubleclips.data.editing.VideoProperties();
        c.videoProperties.setValue(0.5f, ValueType.Opacity);
        Formulas.fps = 30;

        Formulas.enabled = false;
        Formulas.set(c, "Opacity", "progress");
        eq("off: plain value", c.keyframes.getValueAtTime(c, 4f, ValueType.Opacity), 0.5f);

        Formulas.enabled = true;
        eq("on: progress at middle", c.keyframes.getValueAtTime(c, 4f, ValueType.Opacity), 0.5f);
        eq("on: progress at 3/4", c.keyframes.getValueAtTime(c, 5f, ValueType.Opacity), 0.75f);
        Formulas.set(c, "Opacity", "value * 2");
        eq("value variable", c.keyframes.getValueAtTime(c, 4f, ValueType.Opacity), 1f);
        Formulas.set(c, "PosX", "frame");
        eq("frame = time * fps", c.keyframes.getValueAtTime(c, 3f, ValueType.PosX), 30f);
        Formulas.set(c, "PosX", "1 / 0");
        eq("failing formula falls back", c.keyframes.getValueAtTime(c, 3f, ValueType.PosX), c.videoProperties.getValue(ValueType.PosX));
        Formulas.set(c, "PosX", "\"text\"");
        eq("a text result for a number falls back", c.keyframes.getValueAtTime(c, 3f, ValueType.PosX), c.videoProperties.getValue(ValueType.PosX));
        Formulas.set(c, "PosX", null);
        if (Formulas.get(c, "PosX") != null) { bad++; System.out.println("FAIL remove"); }

        if (Formulas.check(c, "PosX", "frme + 1") == null) { bad++; System.out.println("FAIL unknown name not reported"); }
        if (Formulas.check(c, "PosX", "time * 2") != null) { bad++; System.out.println("FAIL good formula rejected"); }
        if (Formulas.check(c, "PosX", "1 +") == null) { bad++; System.out.println("FAIL syntax error not reported"); }

        Clip copy = new Clip(c);
        eq("copy keeps formulas", copy.keyframes.getValueAtTime(copy, 4f, ValueType.Opacity), 1f);
        Formulas.set(copy, "Opacity", null);
        if (Formulas.get(c, "Opacity") == null) { bad++; System.out.println("FAIL copy shares the map"); }

        // plain value is what a new keyframe records
        Formulas.set(c, "Opacity", "99");
        eq("plain value ignores formula", c.keyframes.plainValueAtTime(c, 4f, ValueType.Opacity), 0.5f);
        Clip keyed = new Clip(c);
        keyed.keyframes.toggleKeyLinked(keyed, 4f, ValueType.Opacity, 30);
        eq("the diamond records the plain value", keyed.keyframes.plainValueAtTime(keyed, 4f, ValueType.Opacity), 0.5f);
        keyed = new Clip(c);
        keyed.keyframes.toggleKeys(keyed, 4f, java.util.List.of(ValueType.Opacity), 30);
        eq("a section's diamond too", keyed.keyframes.plainValueAtTime(keyed, 4f, ValueType.Opacity), 0.5f);
        // text formula
        Clip t = new Clip();
        t.startTime = 0f; t.duration = 4f; t.textContent = "plain"; t.type = com.vanvatcorporation.doubleclips.data.editing.ClipType.TEXT;
        Formulas.enabled = true;
        Formulas.set(t, "text", "\"Frame: \" + str(frame)");
        if (!"Frame: 45".equals(Formulas.text(t, 1.5f, "plain"))) { bad++; System.out.println("FAIL text formula: " + Formulas.text(t, 1.5f, "plain")); }
        String a1 = TextStyle.of(t, 1280, null, 1f).key(), a2 = TextStyle.of(t, 1280, null, 2f).key();
        if (a1.equals(a2)) { bad++; System.out.println("FAIL style key should change with the formula text"); }
        Formulas.enabled = false;
        if (!TextStyle.of(t, 1280, null, 2f).key().equals(TextStyle.of(t, 1280, null, 1f).key())) { bad++; System.out.println("FAIL off: style must be the plain one"); }
        System.out.println(bad == 0 ? "ok" : bad + " failure(s)");
        if (bad != 0) System.exit(1);
    }
}
