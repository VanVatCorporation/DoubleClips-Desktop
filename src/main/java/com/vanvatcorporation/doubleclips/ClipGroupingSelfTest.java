package com.vanvatcorporation.doubleclips;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Plain-Java checks of {@link ClipGrouping}: {@code java ...ClipGroupingSelfTest} prints "ok" or fails. */
public final class ClipGroupingSelfTest {
    private static final class C {
        String id;
        final String name;
        C(String name, String id) { this.name = name; this.id = id; }
        public String toString() { return name; }
    }

    private static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }

    public static void main(String[] args) {
        C a = new C("a", "g1"), b = new C("b", "g1"), c = new C("c", "g2"), d = new C("d", null), e = new C("e", "");
        List<C> all = List.of(a, b, c, d, e);

        // a group needs two members: c carries an id nobody shares
        Map<String, Integer> counts = ClipGrouping.counts(all, x -> x.id);
        check(counts.get("g1") == 2 && counts.get("g2") == 1 && counts.size() == 2, "counts " + counts);
        check(ClipGrouping.isGrouped(a, counts, x -> x.id), "a grouped");
        check(!ClipGrouping.isGrouped(c, counts, x -> x.id), "c alone is not grouped");
        check(!ClipGrouping.isGrouped(d, counts, x -> x.id) && !ClipGrouping.isGrouped(e, counts, x -> x.id), "null / empty id");

        check(ClipGrouping.membersOf(a, all, x -> x.id).equals(List.of(a, b)), "members of a");
        check(ClipGrouping.membersOf(c, all, x -> x.id).equals(List.of(c)), "members of a lone id");
        check(ClipGrouping.membersOf(d, all, x -> x.id).equals(List.of(d)), "members of ungrouped");

        // expand: picking one member picks the group; picked order is kept; lone ids add nothing
        Set<C> ex = ClipGrouping.expand(List.of(b, d), all, x -> x.id);
        check(new ArrayList<>(ex).equals(List.of(b, d, a)), "expand " + ex);
        check(new ArrayList<>(ClipGrouping.expand(List.of(c), all, x -> x.id)).equals(List.of(c)), "expand lone id");

        // group / ungroup
        check(ClipGrouping.planGroup(List.of(a)).isEmpty(), "one clip cannot be grouped");
        Map<C, String> g = ClipGrouping.planGroup(List.of(c, d, e));
        check(g.size() == 3 && g.values().stream().distinct().count() == 1 && g.get(c).startsWith("g-"), "group plan " + g);
        Map<C, String> u = ClipGrouping.planUngroup(List.of(a, b, c, d), all, x -> x.id);
        check(u.size() == 2 && u.containsKey(a) && u.containsKey(b) && u.get(a) == null, "ungroup plan only touches real groups " + u);

        // copies never merge with their originals
        C a2 = new C("a2", "g1"), b2 = new C("b2", "g1"), c2 = new C("c2", "g2"), x2 = new C("x2", "g3"), y2 = new C("y2", "g3");
        List<C> copies = List.of(a2, b2, c2, x2, y2);
        ClipGrouping.remapForCopy(copies, x -> x.id, (x, id) -> x.id = id);
        check(a2.id != null && a2.id.equals(b2.id) && !a2.id.equals("g1"), "copied pair shares a NEW id");
        check(x2.id.equals(y2.id) && !x2.id.equals(a2.id) && !x2.id.equals("g3"), "second copied pair has its own new id");
        check(c2.id == null, "a lone copy loses its id");
        check("g1".equals(a.id), "originals untouched");

        // right halves after a multi-split
        C l1 = new C("l1", "g1"), l2 = new C("l2", "g1"), r1 = new C("r1", "g1"), r2 = new C("r2", "g1");
        ClipGrouping.separateRightHalves(List.of(r1, r2), x -> x.id, (x, id) -> x.id = id);
        check(r1.id.equals(r2.id) && !r1.id.equals("g1") && "g1".equals(l1.id) && "g1".equals(l2.id), "two right halves form their own group");
        C s1 = new C("s1", "g1");
        ClipGrouping.separateRightHalves(List.of(s1), x -> x.id, (x, id) -> x.id = id);
        check("g1".equals(s1.id), "a lone right half stays in the group");

        System.out.println("ok");
    }
}
