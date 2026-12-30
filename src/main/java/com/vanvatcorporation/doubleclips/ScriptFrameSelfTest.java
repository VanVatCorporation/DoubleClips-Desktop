package com.vanvatcorporation.doubleclips;

import com.vanvatcorporation.doubleclips.data.editing.Clip;
import com.vanvatcorporation.doubleclips.data.editing.ClipType;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.Track;
import com.vanvatcorporation.doubleclips.data.editing.VideoProperties.ValueType;

/** `java ... ScriptFrameSelfTest` prints "ok" or what failed: render scripts (Script clips) and the property registry. */
public class ScriptFrameSelfTest {
    static int bad;
    static void eq(String what, float got, float want) {
        if (Math.abs(got - want) > 1e-4) { bad++; System.out.println("FAIL " + what + ": got " + got + " want " + want); }
    }
    static void yes(String what, boolean ok) { if (!ok) { bad++; System.out.println("FAIL " + what); } }

    static Timeline timeline(String... scripts) {
        Timeline tl = new Timeline();
        Track t0 = new Track(); tl.addTrack(t0);
        Clip v = new Clip("V", 0, 10, 0, ClipType.VIDEO, false, 1920, 1080);
        v.videoProperties.setValue(0.1f, ValueType.Brightness);
        v.videoProperties.setValue(5f, ValueType.PosX);
        t0.addClip(v);
        tl.duration = 10;
        for (String s : scripts) {
            Track t = new Track(); tl.addTrack(t);
            Clip c = new Clip("S", 2, 4, t.timelineIndex, ClipType.SCRIPT, false, 0, 0);
            c.scriptSource = s;
            t.addClip(c);
        }
        return tl;
    }
    static float read(Timeline tl, float t, ValueType vt) {
        Clip v = tl.tracks.get(0).clips.get(0);
        return v.keyframes.getValueAtTime(v, t, vt);
    }

    public static void main(String[] a) {
        Formulas.fps = 30;
        Formulas.enabled = true;

        String spec = "c = timeline.track(0).clipAt(timeline.time)\nif c:\n    c.brightness = 0.9\n    c.posX += 10\n";
        Timeline tl = timeline(spec);
        ScriptFrame.begin(tl, 3f);
        eq("brightness written", read(tl, 3f, ValueType.Brightness), 0.9f);
        eq("posX read-modify-write", read(tl, 3f, ValueType.PosX), 15f);
        ScriptFrame.end();
        eq("after end: plain brightness", read(tl, 3f, ValueType.Brightness), 0.1f);
        eq("project untouched: posX", tl.tracks.get(0).clips.get(0).videoProperties.getValue(ValueType.PosX), 5f);

        ScriptFrame.begin(tl, 1f);   // the script clip starts at 2
        eq("outside the script clip: plain", read(tl, 1f, ValueType.Brightness), 0.1f);
        ScriptFrame.end();
        ScriptFrame.begin(tl, 6f);   // ends at 6 (exclusive)
        eq("at the end (exclusive): plain", read(tl, 6f, ValueType.Brightness), 0.1f);
        ScriptFrame.end();

        Formulas.enabled = false;
        ScriptFrame.begin(tl, 3f);
        eq("setting off: nothing runs", read(tl, 3f, ValueType.Brightness), 0.1f);
        ScriptFrame.end();
        Formulas.enabled = true;

        // all or nothing
        Timeline bad1 = timeline("c = timeline.track(0).clipAt(timeline.time)\nc.opacity = 0.2\nx = 1 // 0\n");
        ScriptFrame.begin(bad1, 3f);
        eq("failed script writes nothing", read(bad1, 3f, ValueType.Opacity), 1f);
        ScriptFrame.end();
        yes("error is kept", ScriptFrame.errors.get(bad1.tracks.get(1).clips.get(0)) != null);
        ScriptFrame.begin(tl, 3f); ScriptFrame.end();
        yes("error cleared after a good run", ScriptFrame.errors.get(tl.tracks.get(1).clips.get(0)) == null);

        // order: the second script reads what the first wrote
        Timeline two = timeline("timeline.track(0).clipAt(timeline.time).posX = 100\n",
                "c = timeline.track(0).clipAt(timeline.time)\nc.posY = c.posX + 1\n");
        ScriptFrame.begin(two, 3f);
        eq("later script sees earlier write", read(two, 3f, ValueType.PosY), 101f);
        ScriptFrame.end();

        // script variables
        Timeline vars = timeline("timeline.track(0).clipAt(timeline.time).posX = time * 10 + progress\n");
        ScriptFrame.begin(vars, 4f);   // 2 s into a 4 s clip: progress 0.5
        eq("time and progress", read(vars, 4f, ValueType.PosX), 20.5f);
        ScriptFrame.end();

        // registry limits
        for (String bad : new String[] {
                "this.posX = 1\n",                                   // a script clip has no media properties
                "timeline.track(9).clipAt(0)\n",                     // no such track
                "c = timeline.track(0).clipAt(timeline.time)\nc.name = \"x\"\n",     // read-only
                "c = timeline.track(0).clipAt(timeline.time)\nc.zzz = 1\n",           // unknown property
                "c = timeline.track(0).clipAt(timeline.time)\nc.opacity = \"a\"\n",   // not a number
                "timeline.duration = 5\n",                           // not writable
                "x = timeline.track(0).clipAt(99)\nx.opacity = 1\n"  // None has no properties
        }) {
            Timeline t = timeline(bad);
            ScriptFrame.begin(t, 3f); ScriptFrame.end();
            yes("must fail: " + bad.trim().replace('\n', ';'), ScriptFrame.errors.get(t.tracks.get(1).clips.get(0)) != null);
        }

        // reads
        Timeline reads = timeline("timeline.track(0).clipAt(timeline.time).posX = timeline.track(0).clip(0).start + timeline.track(0).count + timeline.trackCount\n");
        ScriptFrame.begin(reads, 3f);
        eq("start + count + trackCount", read(reads, 3f, ValueType.PosX), 0f + 1f + 2f);
        ScriptFrame.end();

        // foreach over the editor's lists, with a class and an enum
        Timeline each = timeline("enum Axis:\n    X\n    Y\nclass Mover:\n    axis: Axis = Axis.X\n    def go(self, c: clip, by: number):\n        switch self.axis:\n"
                + "            case Axis.X:\n                c.posX += by\n            case Axis.Y:\n                c.posY += by\n"
                + "m = Mover()\nfor t in timeline.tracks:\n    foreach c in t.clips:\n        m.go(c, 3)\n        m.axis = Axis.Y\n        m.go(c, len(timeline.tracks))\n");
        ScriptFrame.begin(each, 3f);
        eq("foreach: posX", read(each, 3f, ValueType.PosX), 8f);
        eq("foreach: posY", read(each, 3f, ValueType.PosY), 2f);
        ScriptFrame.end();
        yes("foreach: no error", ScriptFrame.errors.get(each.tracks.get(1).clips.get(0)) == null);
        Timeline fixed = timeline("timeline.tracks.append(1)\n");
        ScriptFrame.begin(fixed, 3f); ScriptFrame.end();
        yes("the editor's lists are read-only", ScriptFrame.errors.get(fixed.tracks.get(1).clips.get(0)) != null);

        // trigger markers
        Timeline tr = timeline("t = timeline.lastTrigger(\"playhead\")\nc = timeline.track(0).clip(0)\nc.posX = t.time if t else -1\nc.posY = len(timeline.triggers)\n"
                + "x = timeline.lastTrigger()\nc.rot = x.time\n");
        Clip second = new Clip("W", 10, 5, 0, ClipType.VIDEO, false, 1920, 1080);
        tr.tracks.get(0).addClip(second);
        tr.triggers = Triggers.toggled(null, 2.5f, 30);
        ScriptFrame.begin(tr, 2.4f);
        eq("no marker yet", read(tr, 2.4f, ValueType.PosX), -1f);
        ScriptFrame.end();
        ScriptFrame.begin(tr, 2.5f);
        eq("marker reached", read(tr, 2.5f, ValueType.PosX), 2.5f);
        eq("two clips and a marker", read(tr, 2.5f, ValueType.PosY), 3f);
        eq("last of any type", read(tr, 2.5f, ValueType.Rot), 2.5f);
        ScriptFrame.end();
        java.util.function.Supplier<String> shown = () -> {
            StringBuilder b = new StringBuilder();
            for (Triggers.Trigger x : Triggers.of(tr)) b.append(x.type).append('@').append(x.time).append('=').append(x.name).append(' ');
            return b.toString().trim();
        };
        yes("clip starts: " + shown.get(), shown.get().equals("clip@0.0=V playhead@2.5=Marker 1 clip@10.0=W"));
        tr.tracks.get(0).clips.get(0).endTransition = new com.vanvatcorporation.doubleclips.data.editing.TransitionClip(tr.tracks.get(0).clips.get(0), second, 0.5f);
        tr.tracks.get(0).clips.get(0).endTransitionEnabled = true;
        yes("a cut with a transition: " + shown.get(), shown.get().equals("clip@0.0=V playhead@2.5=Marker 1 transition@10.0=W"));
        second.startTime = 11;
        yes("not touching, no transition: " + shown.get(), shown.get().equals("clip@0.0=V playhead@2.5=Marker 1 clip@11.0=W"));
        tr.triggers = Triggers.toggled(tr.triggers, 1f, 30);
        yes("sorted, next number", tr.triggers.size() == 2 && tr.triggers.get(0).name.equals("Marker 2"));
        tr.triggers = Triggers.toggled(Triggers.toggled(tr.triggers, 1.01f, 30), 2.5f, 30);
        yes("taken away, none left is null", tr.triggers == null);

        // static check
        yes("check ok", ScriptFrame.check(spec) == null);
        yes("check unknown name", ScriptFrame.check("x = tme\n") != null);
        yes("check syntax", ScriptFrame.check("if :\n") != null);

        // dry run keeps nothing
        Clip sc = tl.tracks.get(1).clips.get(0);
        yes("dry run ok", ScriptFrame.dryRun(tl, sc, 3f) == null);
        eq("dry run keeps nothing", read(tl, 3f, ValueType.Brightness), 0.1f);

        // copy keeps the source
        Clip copy = new Clip(sc);
        yes("copy keeps scriptSource", spec.equals(copy.scriptSource));

        System.out.println(bad == 0 ? "ok" : bad + " failure(s)");
        if (bad != 0) System.exit(1);
    }
}
