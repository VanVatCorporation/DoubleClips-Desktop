package com.vanvatcorporation.doubleclips.vcs;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.vanvatcorporation.doubleclips.data.editing.Timeline;
import com.vanvatcorporation.doubleclips.data.editing.VideoSettings;

import java.io.File;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * The version control of one project: save a version, look at the history, go back, branch, merge, see who changed what.
 * It works on the live {@link Timeline} (in place, so the editor keeps its objects) and keeps its data in the project's
 * {@code .vcs} folder. It never touches the media files; a version only names them.
 *
 * <p>Methods are synchronized; the live timeline itself must be read / written on the thread that owns it (the editor's UI thread).
 */
public final class Vcs {
    public static final String MAIN = "main";
    private static final int MAX_STORED_CHANGES = 200;

    private final VcsStore store;

    public Vcs(File projectDir) { this(projectDir, "origin"); }

    /** See {@link VcsStore#VcsStore(File, String)}. */
    public Vcs(File projectDir, String remoteName) {
        this.store = new VcsStore(projectDir, remoteName);
    }

    public VcsStore store() { return store; }

    // ---- state -----------------------------------------------------------------------------------------

    /** Starts the history (an "Initial version" on main) when the project has none. */
    public synchronized void ensureInit(Timeline timeline, VideoSettings settings, String author) {
        if (store.exists() && store.tip(store.head()) != null) return;
        if (!store.exists()) store.setHead(MAIN);
        commitInternal(timeline, settings, "Initial version", author, null, MAIN, new ArrayList<>());
    }

    public synchronized String currentBranch() { return store.head(); }

    public synchronized Commit tipCommit() {
        String t = store.tip(store.head());
        return t == null ? null : store.commit(t);
    }

    /** The version the working timeline is compared against (null before the first version). */
    private Snap tipSnap() {
        Commit c = tipCommit();
        return c == null ? null : store.snap(c);
    }

    /** What the live timeline has changed since the last saved version on this branch. */
    public synchronized List<Diff.Change> status(Timeline timeline, VideoSettings settings) {
        return Diff.between(tipSnap(), Snap.of(timeline, settings));
    }

    public synchronized boolean isDirty(Timeline timeline, VideoSettings settings) {
        Commit tip = tipCommit();
        if (tip == null) return true;
        return changed(tip, Snap.of(timeline, settings));
    }

    /**
     * Not only "the files differ": a project saved by a newer version of the app gets new settings written into its clips, with the
     * values they had all along. That is no change.
     */
    private boolean changed(Commit tip, Snap now) {
        return !now.treeHash().equals(treeHashOf(tip)) && !Diff.between(store.snap(tip), now).isEmpty();
    }

    private String treeHashOf(Commit c) { return c.tree; }   // a commit's tree id IS the hash of its tree object

    // ---- save a version --------------------------------------------------------------------------------

    /** Saves the live timeline as a new version on the current branch; returns null when nothing changed. */
    public synchronized Commit commit(Timeline timeline, VideoSettings settings, String message, String author, String via) {
        Commit tip = tipCommit();
        List<String> parents = new ArrayList<>();
        if (tip != null) parents.add(tip.id);
        Snap snap = Snap.of(timeline, settings);
        if (tip != null && !changed(tip, snap)) return null;
        return commitSnap(snap, message, author, via, store.head(), parents, tip == null ? null : store.snap(tip));
    }

    private Commit commitInternal(Timeline timeline, VideoSettings settings, String message, String author, String via, String branch, List<String> parents) {
        return commitSnap(Snap.of(timeline, settings), message, author, via, branch, parents, null);
    }

    private Commit commitSnap(Snap snap, String message, String author, String via, String branch, List<String> parents, Snap parentSnap) {
        Commit c = new Commit();
        c.parents.addAll(parents);
        c.author = author == null ? "" : author;
        c.via = via;
        c.message = message == null || message.trim().isEmpty() ? "Saved version" : message.trim();
        c.timeMs = System.currentTimeMillis();
        c.tree = store.put(snap.store(store::put));
        c.changes = Diff.toJson(Diff.between(parentSnap, snap), MAX_STORED_CHANGES);
        store.putCommit(c);
        store.setTip(branch, c.id);
        return c;
    }

    /** A version taken before something risky (an AI session's first change); does nothing when the timeline is unchanged. */
    public synchronized Commit autoSnapshot(Timeline timeline, VideoSettings settings, String reason, String author) {
        ensureInit(timeline, settings, author);
        return commit(timeline, settings, reason, author, null);
    }

    // ---- history ---------------------------------------------------------------------------------------

    /** The history of a branch, newest first (merges follow every parent). */
    public synchronized List<Commit> log(String branch, int limit) {
        String tip = store.tip(branch);
        List<Commit> out = new ArrayList<>();
        if (tip == null) return out;
        PriorityQueue<Commit> queue = new PriorityQueue<>((a, b) -> Long.compare(b.timeMs, a.timeMs));
        Set<String> seen = new HashSet<>();
        queue.add(store.commit(tip));
        seen.add(tip);
        while (!queue.isEmpty() && out.size() < limit) {
            Commit c = queue.poll();
            out.add(c);
            for (String p : c.parents) if (seen.add(p) && store.has(p)) queue.add(store.commit(p));
        }
        return out;
    }

    public synchronized List<String> branches() { return store.branches(); }

    /** Everything a commit changed against its first parent, as a readable list. */
    public synchronized List<Diff.Change> changesOf(Commit c) {
        Snap parent = c.parents.isEmpty() || !store.has(c.parents.get(0)) ? null : store.snap(store.commit(c.parents.get(0)));
        return Diff.between(parent, store.snap(c));
    }

    // ---- branches / going back -------------------------------------------------------------------------

    /** A new branch at the current version; the editor stays on the current one unless {@code switchTo}. */
    public synchronized void createBranch(String name, boolean switchTo) {
        String n = VcsStore.safe(name);
        if (store.tip(n) != null) throw new IllegalArgumentException("A branch named \"" + n + "\" already exists.");
        String tip = store.tip(store.head());
        if (tip == null) throw new IllegalStateException("Save a version first.");
        store.setTip(n, tip);
        if (switchTo) store.setHead(n);
    }

    public synchronized void deleteBranch(String name) {
        if (name.equals(store.head())) throw new IllegalArgumentException("You are on this branch; switch away first.");
        if (name.equals(MAIN)) throw new IllegalArgumentException("The main branch cannot be deleted.");
        store.deleteBranch(name);
    }

    /**
     * Switches to a branch: the live timeline becomes that branch's version. Unsaved changes are saved first as a version on the branch
     * you are leaving, so nothing is lost.
     */
    public synchronized void switchTo(String branch, Timeline timeline, VideoSettings settings, String author) {
        String tip = store.tip(branch);
        if (tip == null) throw new IllegalArgumentException("No branch named \"" + branch + "\".");
        if (branch.equals(store.head())) return;
        commit(timeline, settings, "Saved before switching to " + branch, author, null);
        store.setHead(branch);
        store.snap(store.commit(tip)).applyTo(timeline, settings);
    }

    /** Puts an older version back as a NEW version on the current branch (history is never rewritten). */
    public synchronized Commit restore(String commitId, Timeline timeline, VideoSettings settings, String author) {
        Commit target = store.commit(commitId);
        commit(timeline, settings, "Saved before restoring " + target.shortId(), author, null);
        Snap snap = store.snap(target);
        snap.applyTo(timeline, settings);
        List<String> parents = new ArrayList<>();
        String tip = store.tip(store.head());
        if (tip != null) parents.add(tip);
        Snap now = Snap.of(timeline, settings);
        return commitSnap(now, "Restored version " + target.shortId() + ": " + target.message, author, null, store.head(), parents,
                tip == null ? null : store.snap(store.commit(tip)));
    }

    // ---- merge -----------------------------------------------------------------------------------------

    public static final class MergeOutcome {
        public final Commit commit;           // null when there was nothing to merge
        public final boolean fastForward;
        public final List<Merge.Conflict> conflicts;
        MergeOutcome(Commit commit, boolean fastForward, List<Merge.Conflict> conflicts) {
            this.commit = commit; this.fastForward = fastForward; this.conflicts = conflicts;
        }
    }

    /** Merges another branch (or a fetched remote branch, "origin/<name>") into the current one. */
    public synchronized MergeOutcome merge(String other, Timeline timeline, VideoSettings settings, String author) {
        String theirTip = other.startsWith("origin/") ? store.remoteTip(other.substring(7)) : store.tip(other);
        if (theirTip == null) throw new IllegalArgumentException("No branch named \"" + other + "\".");
        commit(timeline, settings, "Saved before merging " + other, author, null);
        String ourTip = store.tip(store.head());
        if (ourTip.equals(theirTip) || isAncestor(theirTip, ourTip)) return new MergeOutcome(null, false, new ArrayList<>());
        if (isAncestor(ourTip, theirTip)) {   // we are behind: just move forward
            store.setTip(store.head(), theirTip);
            store.snap(store.commit(theirTip)).applyTo(timeline, settings);
            return new MergeOutcome(store.commit(theirTip), true, new ArrayList<>());
        }
        String baseId = mergeBase(ourTip, theirTip);
        if (baseId == null && isUntouchedStart(ourTip)) {   // an empty new project joining an existing history: just take theirs
            store.setTip(store.head(), theirTip);
            store.snap(store.commit(theirTip)).applyTo(timeline, settings);
            return new MergeOutcome(store.commit(theirTip), true, new ArrayList<>());
        }
        Snap base = baseId == null ? new Snap() : store.snap(store.commit(baseId));
        Snap ours = store.snap(store.commit(ourTip)), theirs = store.snap(store.commit(theirTip));
        Merge.Result r = Merge.merge(base, ours, theirs);
        r.merged.applyTo(timeline, settings);
        Snap result = Snap.of(timeline, settings);
        List<String> parents = new ArrayList<>();
        parents.add(ourTip);
        parents.add(theirTip);
        StringBuilder msg = new StringBuilder("Merged " + other + " into " + store.head());
        if (!r.conflicts.isEmpty()) {
            msg.append(" (").append(r.conflicts.size()).append(r.conflicts.size() == 1 ? " conflict" : " conflicts").append(", resolved with your version)");
        }
        Commit mc = commitSnap(result, msg.toString(), author, null, store.head(), parents, ours);
        return new MergeOutcome(mc, false, r.conflicts);
    }

    /** Is this the automatic first version of a project that never had a clip? (Nothing is lost by replacing it.) */
    private boolean isUntouchedStart(String id) {
        Commit c = store.commit(id);
        return c.parents.isEmpty() && store.snap(c).clipsById().isEmpty();
    }

    /** Is {@code ancestor} reachable from {@code descendant}? */
    public synchronized boolean isAncestor(String ancestor, String descendant) {
        return ancestorsOf(descendant).contains(ancestor);
    }

    private Set<String> ancestorsOf(String id) {
        Set<String> seen = new HashSet<>();
        List<String> stack = new ArrayList<>();
        stack.add(id);
        while (!stack.isEmpty()) {
            String c = stack.remove(stack.size() - 1);
            if (!seen.add(c) || !store.has(c)) continue;
            stack.addAll(store.commit(c).parents);
        }
        return seen;
    }

    /** The newest version both histories contain. */
    String mergeBase(String a, String b) {
        Set<String> ofA = ancestorsOf(a);
        PriorityQueue<Commit> queue = new PriorityQueue<>((x, y) -> Long.compare(y.timeMs, x.timeMs));
        Set<String> seen = new HashSet<>();
        queue.add(store.commit(b));
        seen.add(b);
        while (!queue.isEmpty()) {
            Commit c = queue.poll();
            if (ofA.contains(c.id)) return c.id;
            for (String p : c.parents) if (seen.add(p) && store.has(p)) queue.add(store.commit(p));
        }
        return null;
    }

    // ---- blame -----------------------------------------------------------------------------------------

    /**
     * Who last changed each field of a clip, and who added it. Walks the current branch back from its tip; a field is credited to
     * the newest version in which its value differs from the version before.
     */
    public synchronized JsonObject blame(String clipUid) {
        JsonObject out = new JsonObject();
        out.addProperty("clip", clipUid);
        JsonObject fields = new JsonObject();
        Map<String, JsonObject> credited = new LinkedHashMap<>();
        JsonObject added = null;
        Commit c = tipCommit();
        String name = null;
        while (c != null) {
            Snap.ClipSnap here = store.snap(c).clipsById().get(clipUid);
            Commit parent = c.parents.isEmpty() || !store.has(c.parents.get(0)) ? null : store.commit(c.parents.get(0));
            Snap.ClipSnap before = parent == null ? null : store.snap(parent).clipsById().get(clipUid);
            if (here == null) break;                         // the clip does not exist this far back
            if (name == null) name = here.name();
            if (before == null) {
                added = entry(c);
            } else {
                for (String f : Diff.changedClipFields(before.json, here.json)) if (!credited.containsKey(f)) credited.put(f, entry(c));
            }
            c = parent;
        }
        for (Map.Entry<String, JsonObject> e : credited.entrySet()) fields.add(e.getKey(), e.getValue());
        if (name != null) out.addProperty("name", name);
        if (added != null) out.add("added", added);
        out.add("lastChangedBy", fields);
        return out;
    }

    private static JsonObject entry(Commit c) {
        JsonObject o = new JsonObject();
        o.addProperty("version", c.shortId());
        o.addProperty("by", c.who());
        o.addProperty("message", c.message);
        o.addProperty("time", c.timeMs);
        return o;
    }

    /** Short list of changes as text lines (for dialogs and tool results). */
    public static JsonArray describe(List<Diff.Change> changes, int max) {
        JsonArray a = new JsonArray();
        for (int i = 0; i < changes.size() && i < max; i++) a.add(changes.get(i).describe());
        return a;
    }
}
