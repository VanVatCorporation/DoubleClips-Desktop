package com.vanvatcorporation.doubleclips;

import java.util.List;

/** Plain-Java checks of {@link CaptionPlanner} and {@link SttPricing}: prints "ok" or fails. */
public final class CaptionPlannerSelfTest {
    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    private static boolean near(double a, double b) { return Math.abs(a - b) < 1e-3; }

    private static CaptionPlanner.Seg seg(double start, double end, String text) { return new CaptionPlanner.Seg(start, end, text); }

    private static String texts(List<CaptionPlanner.Seg> list) {
        StringBuilder b = new StringBuilder();
        for (CaptionPlanner.Seg s : list) b.append(b.length() == 0 ? "" : "|").append(s.text);
        return b.toString();
    }

    private static void splitting() {
        CaptionPlanner.Seg s = seg(10, 14, " Hello there, my   friend - don't go.");
        check(CaptionPlanner.split(s, null, 0).get(0) == s, "automatic: left alone");
        check(texts(CaptionPlanner.split(s, null, 1)).equals("Hello|there,|my|friend -|don't|go."), "one word each " + texts(CaptionPlanner.split(s, null, 1)));
        check(texts(CaptionPlanner.split(s, null, 4)).equals("Hello there, my friend -|don't go."), "four words each");
        check(CaptionPlanner.split(s, null, 50).size() == 1, "all of it fits");
        List<CaptionPlanner.Seg> even = CaptionPlanner.split(s, null, 2);
        check(near(even.get(0).start, 10) && near(even.get(2).end, 14) && near(even.get(0).end, even.get(1).start), "the time is shared out");

        // the real times; a word in two parts stays one, a short pause is bridged and a long one is not
        List<CaptionPlanner.Seg> words = List.of(seg(10.1, 10.4, " Hello"), seg(10.5, 10.8, " there,"), seg(12, 12.2, " my"), seg(12.2, 12.5, " friend"),
                seg(12.6, 12.7, " -"), seg(12.8, 12.9, " don"), seg(12.9, 13.0, "'t"), seg(13.1, 13.4, " go."));
        List<CaptionPlanner.Seg> one = CaptionPlanner.split(s, words, 1);
        check(texts(one).equals("Hello|there,|my|friend -|don't|go."), "said words " + texts(one));
        check(near(one.get(0).start, 10.1) && near(one.get(0).end, 10.5) && near(one.get(1).end, 10.8) && near(one.get(4).start, 12.8) && near(one.get(4).end, 13.1), "said times");
        check(near(CaptionPlanner.split(s, List.of(seg(0, 1, "other")), 1).get(0).start, 10), "words that aren't in the text are not used");

        // no spaces: characters
        check(texts(CaptionPlanner.split(seg(0, 4, "\u4F60\u597D\uFF0C\u4E16\u754C"), null, 2)).equals("\u4F60\u597D\uFF0C|\u4E16\u754C"), "characters count as words");

        // two lines: the original is shared out over the pieces of the translation
        List<CaptionPlanner.Seg> two = CaptionPlanner.split(new CaptionPlanner.Seg(0, 4, "one two three four", "mot hai ba bon nam sau"), null, 2);
        check(two.size() == 2 && two.get(0).above.equals("mot hai ba") && two.get(1).above.equals("bon nam sau"), "two lines");
        List<CaptionPlanner.Spec> spec = CaptionPlanner.plan(two, 0, 0, 30, 0.1f);
        check(spec.get(1).text.equals("bon nam sau\nthree four"), "the original above " + spec.get(1).text);
        check(CaptionPlanner.plan(List.of(new CaptionPlanner.Seg(0, 1, "same", "same")), 0, 0, 30, 0.1f).get(0).text.equals("same"), "the same line is not shown twice");
    }

    public static void main(String[] args) {
        CaptionPlanner.Seg a = new CaptionPlanner.Seg(0.0, 2.0, " Hello there."), b = new CaptionPlanner.Seg(2.0, 4.5, "How are  you\n today?");

        // shifted by the range start, on a track, whole frames (30 fps), text tidied
        List<CaptionPlanner.Spec> p = CaptionPlanner.plan(List.of(b, a), 10.0, 0, 30, 0.1f);
        check(p.size() == 2, "two captions");
        check(near(p.get(0).start, 10.0) && near(p.get(0).duration, 2.0) && p.get(0).text.equals("Hello there."), "first caption " + p.get(0).start + "/" + p.get(0).duration);
        check(near(p.get(1).start, 12.0) && near(p.get(1).end(), 14.5) && p.get(1).text.equals("How are you today?"), "second caption");

        // whole frames: 1.01 s at 30 fps -> 30/30 or 31/30
        List<CaptionPlanner.Spec> f = CaptionPlanner.plan(List.of(new CaptionPlanner.Seg(1.01, 2.02, "x")), 0, 0, 30, 0.1f);
        check(near(f.get(0).start * 30, Math.round(f.get(0).start * 30)) && near(f.get(0).end() * 30, Math.round(f.get(0).end() * 30)), "on whole frames");

        // blank text is dropped
        check(CaptionPlanner.plan(List.of(new CaptionPlanner.Seg(0, 1, "  \n "), new CaptionPlanner.Seg(1, 2, "ok")), 0, 0, 30, 0.1f).size() == 1, "blank dropped");

        // overlap: the previous caption is cut to where the next starts
        List<CaptionPlanner.Spec> o = CaptionPlanner.plan(List.of(new CaptionPlanner.Seg(0, 3, "one"), new CaptionPlanner.Seg(2, 4, "two")), 0, 0, 30, 0.1f);
        check(near(o.get(0).duration, 2.0) && near(o.get(1).start, 2.0), "previous cut short");
        // ... unless it would become too short: then the next one waits
        List<CaptionPlanner.Spec> w = CaptionPlanner.plan(List.of(new CaptionPlanner.Seg(0, 3, "one"), new CaptionPlanner.Seg(0.05, 4, "two")), 0, 0, 30, 0.1f);
        check(near(w.get(0).duration, 3.0) && near(w.get(1).start, 3.0), "next waits " + w.get(1).start);

        // a very short segment is lengthened to the shortest clip
        List<CaptionPlanner.Spec> s = CaptionPlanner.plan(List.of(new CaptionPlanner.Seg(1, 1.01, "hm")), 0, 0, 30, 0.1f);
        check(s.get(0).duration >= 0.1f - 1e-4f, "shortest clip");

        // the range end is a hard limit
        List<CaptionPlanner.Spec> l = CaptionPlanner.plan(List.of(new CaptionPlanner.Seg(0, 5, "long"), new CaptionPlanner.Seg(6, 7, "past the end")), 0, 4.0, 30, 0.1f);
        check(l.size() == 1 && near(l.get(0).end(), 4.0), "limit " + l.size());

        // no segments, no captions
        check(CaptionPlanner.plan(List.of(), 0, 0, 30, 0.1f).isEmpty(), "empty");

        splitting();

        // pricing: min billed seconds, per minute, surcharge, word multiplier, translation
        check(near(SttPricing.estimate(30, 2, 10, 0.5, 1.25, false, false, 3, false), 1.0), "30 s = half a minute");
        check(near(SttPricing.estimate(1, 2, 10, 0.5, 1.25, false, false, 3, false), 10 / 60.0 * 2), "minimum billed 10 s");
        check(near(SttPricing.estimate(60, 2, 10, 0.5, 1.25, true, true, 3, true), 2 * 1.25 + 0.5 + 3), "auto + words + translate");

        System.out.println("ok");
    }
}
