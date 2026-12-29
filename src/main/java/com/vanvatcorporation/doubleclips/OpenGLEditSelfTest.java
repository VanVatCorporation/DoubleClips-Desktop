package com.vanvatcorporation.doubleclips;

import com.vanvatcorporation.doubleclips.data.editing.AnimationClip;
import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipBlendMode;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.EffectTemplate;
import com.vanvatcorporation.doubleclips.data.editing.TextStyleData;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;
import com.vanvatcorporation.doubleclips.data.editing.TransitionClip;

import java.util.ArrayList;
import java.util.List;

/** Checks of what {@link OpenGLEdit} draws, without a window or GL: {@code java ...OpenGLEditSelfTest} prints "ok" or fails. */
public final class OpenGLEditSelfTest {

    private static final int W = 1080, H = 1920;
    private static int checks;

    private static void check(boolean ok, String what) {
        checks++;
        if (!ok) throw new AssertionError(what);
    }

    private static OpenGLEdit edit() {
        OpenGLEdit edit = new OpenGLEdit();
        edit.setTextMetrics((clip, w, h) -> TextLayoutEngine.measure(TextStyle.of(clip, w, null)));
        edit.setTextUnitProvider((clip, mode, w, h) -> TextLayoutEngine.toUnits(TextLayoutEngine.units(TextStyle.of(clip, w, null), mode)));
        return edit;
    }

    private static Timeline timeline(Clip... clips) {
        Timeline timeline = new Timeline();
        Track track = new Track();
        timeline.addTrack(track);
        for (Clip clip : clips) {
            track.addClip(clip);
            timeline.duration = Math.max(timeline.duration, clip.startTime + clip.duration);
        }
        return timeline;
    }

    // ── a text with a background box ─────────────────────────────────────

    private static Clip typed(String text, boolean box) {
        Clip clip = new Clip("t", 0f, 4f, 0, ClipType.TEXT, false, W, H);
        clip.textContent = text;
        clip.fontSize = 60f;
        clip.textStyle = new TextStyleData();
        if (box) {
            clip.textStyle.backgroundColorHex = "#FFFFFF";
            clip.textStyle.backgroundPadding = 20f;
        }
        clip.setTextAnimation(ClipAnimation.Direction.IN, new AnimationClip("text-type", 2f));
        return clip;
    }

    private static List<OpenGLEdit.DrawCommand> drawn(Clip clip, float t) {
        List<OpenGLEdit.DrawCommand> out = new ArrayList<>();
        for (OpenGLEdit.FrameLayer layer : edit().computeFrameForTimestamp(timeline(clip), t, W, H, false)) if (layer.simpleDraw != null) out.add(layer.simpleDraw);
        return out;
    }

    private static int visible(List<OpenGLEdit.DrawCommand> commands, String mode) {
        int n = 0;
        for (OpenGLEdit.DrawCommand c : commands) if (mode.equals(c.textUnitMode) && c.opacity > 0.5f) n++;
        return n;
    }

    private static void textBox() {
        ClipAnimationAssets.loadAll();
        List<OpenGLEdit.DrawCommand> plain = drawn(typed("typing", false), 1f), boxed = drawn(typed("typing", true), 1f);
        check(plain.size() == 6 && visible(plain, "BOX") == 0, "a letter each, no box: " + plain.size());
        check(boxed.size() == 7 && "BOX".equals(boxed.get(0).textUnitMode), "the box first, then a letter each: " + boxed.size());
        check(visible(boxed, "CHARACTER") == visible(plain, "CHARACTER"), "the letters appear as they do without a box");
        int early = visible(drawn(typed("typing", true), 0.4f), "CHARACTER"), late = visible(drawn(typed("typing", true), 1.6f), "CHARACTER");
        check(early > 0 && early < late && late <= 6, "typed one after another: " + early + ", " + late);
        for (float t = 0f; t < 2f; t += 0.25f) check(drawn(typed("typing", true), t).get(0).opacity == 1f, "the box is there all along, at " + t);
        List<OpenGLEdit.DrawCommand> rest = drawn(typed("typing", true), 3f);
        check(rest.size() == 1 && rest.get(0).textUnitMode == null, "one picture once it is typed");
        check(java.util.Arrays.equals(rest.get(0).mvpMatrix, boxed.get(0).mvpMatrix), "the box is where the finished text is");
        Clip blended = typed("typing", true);
        blended.blendMode = ClipBlendMode.MULTIPLY;
        check(drawn(blended, 1f).size() == 1, "a box that blends keeps its letters");

        TextStyle style = TextStyle.of(typed("typing", true), W, null);
        TextLayoutEngine.Bitmap whole = TextLayoutEngine.render(style, 1f), box = TextLayoutEngine.renderUnit(style, "BOX", 0, 1f);
        check(whole.width == box.width && whole.height == box.height, "the box has the whole text's size");
        int white = 0, other = 0, ink = 0;
        for (int i = 0; i < box.width * box.height; i++) {
            if ((box.rgba.get(i * 4 + 3) & 0xFF) < 250) continue;
            if ((box.rgba.get(i * 4) & 0xFF) > 250) white++; else other++;
        }
        TextLayoutEngine.Bitmap letter = TextLayoutEngine.renderUnit(style, "CHARACTER", 0, 1f);
        for (int i = 0; i < letter.width * letter.height; i++) if ((letter.rgba.get(i * 4 + 3) & 0xFF) > 250) ink++;
        check(white > box.width * box.height / 2 && other == 0, "the box alone has no letters: " + white + ", " + other);
        check(ink > 0 && ink < letter.width * letter.height / 2, "a letter alone has no box: " + ink);
    }

    // ── a clip's own effect in a transition ──────────────────────────────

    private static Clip picture(float start, String effect, double offset, float duration) {
        Clip clip = new Clip("p" + start, start, 4f, 0, ClipType.IMAGE, false, W, H);
        if (effect == null) return clip;
        clip.clipEffect = new EffectTemplate(effect, duration, 0f);
        clip.clipEffect.offset = offset;
        return clip;
    }

    /** Which of the two clips' own effects are drawn at t: "A", "B", "AB" or "". */
    private static String effects(Clip a, Clip b, String style, float t) {
        a.endTransitionEnabled = true;
        a.endTransition = new TransitionClip(a, b, 1f);
        a.endTransition.effect = new EffectTemplate(style, 1f, 0f);
        a.endTransition.setTiming(TransitionTiming.Mode.OVERLAP, 0f);
        String out = "";
        for (OpenGLEdit.FrameLayer layer : edit().computeFrameForTimestamp(timeline(a, b), t, W, H, false)) {
            if (layer.beginClipEffect != null) out += layer.beginClipEffect.clip == a ? "A" : "B";
            if (layer.transition != null) out += (layer.transition.clipAEffect != null ? "A" : "") + (layer.transition.clipBEffect != null ? "B" : "");
        }
        return out;
    }

    private static void effectInTransition() {
        String fx = "nine-screens";
        for (String style : new String[]{"fade", "circleopen", "slideleft"}) {
            for (float t = 3.55f; t < 4.5f; t += 0.1f) {
                String at = style + " at " + t + ": ";
                String both = effects(picture(0, fx, 0, 0), picture(4, fx, 0, 0), style, t);
                check(both.length() == 2 && both.contains("A") && both.contains("B"), at + "both keep their effect, got " + both);
                check(effects(picture(0, fx, 0, 4f), picture(4, null, 0, 0), style, t).equals("A"), at + "a window exactly as long as the clip lasts too");
                check(effects(picture(0, fx, 0, 2f), picture(4, null, 0, 0), style, t).isEmpty(), at + "a window that closed before stays closed");
                check(effects(picture(0, null, 0, 0), picture(4, fx, 1, 0), style, t).isEmpty(), at + "a window that opens later is not open yet");
            }
            check(effects(picture(0, fx, 0, 0), picture(4, null, 0, 0), style, 6f).isEmpty(), "gone with its clip");
        }
    }

    public static void main(String[] args) {
        effectInTransition();
        textBox();
        System.out.println("ok, " + checks + " checks");
    }
}
