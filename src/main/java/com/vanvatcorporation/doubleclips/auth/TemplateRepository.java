package com.vanvatcorporation.doubleclips.auth;


import com.vanvatcorporation.doubleclips.i18n.I18n;
import com.google.gson.JsonObject;
import com.vanvatcorporation.doubleclips.data.TemplateData;
import javafx.application.Platform;
import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * The Templates backend (app.vanvatcorp.com, backend v2), the only place the desktop app talks to it.
 *
 * ONE state cache: every like / bookmark / count the app learns (from a page, a like, a view...) lands in {@link #states},
 * and every screen reads it back through {@link #applyCached}. That is what keeps the grid, the preview and the Profile
 * lists showing the same numbers; {@link #addStateListener} repaints a screen that sits underneath another one.
 *
 * Everything public is called on, and calls back on, the JavaFX thread.
 */
public class TemplateRepository {

    public static final int PAGE_SIZE = 20;

    private static TemplateRepository instance;
    private final TemplateApiService api;

    /** What the server last said about one template, for this viewer. */
    public static final class State {
        public boolean isLiked, isBookmarked;
        public int viewCount, useCount, heartCount, bookmarkCount, commentCount, shareCount;

        static State of(TemplateData d) {
            State s = new State();
            s.isLiked = d.isLiked;
            s.isBookmarked = d.isBookmarked;
            s.viewCount = d.getViewCount();
            s.useCount = d.getUseCount();
            s.heartCount = d.getHeartCount();
            s.bookmarkCount = d.getBookmarkCount();
            s.commentCount = d.getCommentCount();
            s.shareCount = d.getShareCount();
            return s;
        }

        State copy() {
            State s = new State();
            s.isLiked = isLiked; s.isBookmarked = isBookmarked;
            s.viewCount = viewCount; s.useCount = useCount; s.heartCount = heartCount;
            s.bookmarkCount = bookmarkCount; s.commentCount = commentCount; s.shareCount = shareCount;
            return s;
        }

        void applyTo(TemplateData d) {
            d.isLiked = isLiked;
            d.isBookmarked = isBookmarked;
            d.setViewCount(viewCount);
            d.setUseCount(useCount);
            d.setHeartCount(heartCount);
            d.setBookmarkCount(bookmarkCount);
            d.setCommentCount(commentCount);
            d.setShareCount(shareCount);
        }
    }

    private final Map<String, State> states = new HashMap<>();
    private final CopyOnWriteArrayList<Consumer<String>> listeners = new CopyOnWriteArrayList<>();
    private final Map<String, Integer> tickets = new HashMap<>();
    private final Set<String> viewReported = new HashSet<>();
    /** The account the cached flags belong to; another one (log in / out) must not inherit them. */
    private String stateOwner = "";

    private TemplateRepository() {
        this.api = RetrofitClient.getInstance().getTemplateApi();
    }

    public static synchronized TemplateRepository getInstance() {
        if (instance == null) {
            instance = new TemplateRepository();
        }
        return instance;
    }

    // ---- who is asking -------------------------------------------------------------------------------------------

    /** The signed-in username, or null. The server also gets the account's token, which is what it actually trusts. */
    public String viewer() {
        User user = AuthRepository.getInstance().getCurrentUser();
        if (user == null || user.getUsername() == null || user.getUsername().trim().isEmpty()) return null;
        return user.getUsername().trim();
    }

    public boolean isLoggedIn() {
        return viewer() != null;
    }

    private void ensureOwner() {
        String v = viewer();
        String now = v == null ? "" : v.toLowerCase();
        if (!now.equals(stateOwner)) {
            states.clear();
            tickets.clear();
            stateOwner = now;
        }
    }

    // ---- the shared state ----------------------------------------------------------------------------------------

    public void addStateListener(Consumer<String> listener) { listeners.addIfAbsent(listener); }
    public void removeStateListener(Consumer<String> listener) { listeners.remove(listener); }

    private void notifyChanged(String templateId) {
        for (Consumer<String> l : listeners) l.accept(templateId);
    }

    private static String key(String id) { return id == null ? "" : id.toLowerCase(); }

    private State stateOf(TemplateData d) {
        State s = states.get(key(d.getTemplateId()));
        return s != null ? s : State.of(d);
    }

    /** Brings a template object up to date with the newest thing the app knows about it. */
    public void applyCached(TemplateData d) {
        ensureOwner();
        State s = states.get(key(d.getTemplateId()));
        if (s != null) s.applyTo(d);
    }

    private void remember(TemplatePage page) {
        ensureOwner();
        if (page.items == null) { page.items = new java.util.ArrayList<>(); return; }
        page.items.removeIf(t -> t == null || t.getTemplateId() == null);
        for (TemplateData t : page.items) {
            states.put(key(t.getTemplateId()), State.of(t));
            CreatorApi.learn(t.getTemplateAuthor(), t.isFollowingAuthor());
        }
    }

    // ---- lists ---------------------------------------------------------------------------------------------------

    public void fetchPage(TemplateFeedSource source, String cursor, int limit, Consumer<TemplatePage> ok, Consumer<String> fail) {
        ensureOwner();
        final String viewer = viewer();
        final String c = (cursor == null || cursor.isEmpty()) ? null : cursor;
        Call<TemplatePage> call;
        switch (source.kind) {
            case LIKED: call = api.liked(limit, c, viewer); break;
            case BOOKMARKED: call = api.bookmarked(limit, c, viewer); break;
            case SEARCH: call = api.search(source.query, limit, c, viewer); break;
            case AUTHOR: call = api.byAuthor(source.query, limit, c, viewer, "new"); break;
            case MINE:
                if (viewer == null) { fail.accept(I18n.t("Please log in first")); return; }
                call = api.byAuthor(viewer, limit, c, viewer, "new");
                break;
            case FEED:
            default: call = api.feed(limit, c, viewer); break;
        }
        call.enqueue(new Callback<TemplatePage>() {
            @Override public void onResponse(Call<TemplatePage> call, Response<TemplatePage> response) {
                if (response.isSuccessful() && response.body() != null) {
                    final TemplatePage page = response.body();
                    Platform.runLater(() -> { remember(page); ok.accept(page); });
                } else {
                    final String message = "Error " + response.code();
                    Platform.runLater(() -> fail.accept(message));
                }
            }
            @Override public void onFailure(Call<TemplatePage> call, Throwable t) {
                Platform.runLater(() -> fail.accept(I18n.t(I18n.t("No connection"))));
            }
        });
    }

    /** One template by its id (a link to it was opened). */
    public void fetchOne(String templateId, Consumer<TemplateData> ok, Consumer<String> fail) {
        ensureOwner();
        api.one(templateId, viewer()).enqueue(new Callback<JsonObject>() {
            @Override public void onResponse(Call<JsonObject> call, Response<JsonObject> response) {
                TemplatePage page = new TemplatePage();
                page.items = new java.util.ArrayList<>();
                String problem = null;
                try {
                    if (!response.isSuccessful()) problem = errorOf(response);
                    else page.items.add(new com.google.gson.Gson().fromJson(response.body().get("item"), TemplateData.class));
                } catch (RuntimeException e) {
                    problem = "Error " + response.code();
                }
                final String message = problem;
                Platform.runLater(() -> {
                    if (message == null) remember(page);
                    if (message == null && !page.items.isEmpty()) ok.accept(page.items.get(0));
                    else fail.accept(message == null ? I18n.f("Error %s", response.code()) : message);
                });
            }
            @Override public void onFailure(Call<JsonObject> call, Throwable t) {
                Platform.runLater(() -> fail.accept(I18n.t(I18n.t("No connection"))));
            }
        });
    }

    // ---- like / bookmark -----------------------------------------------------------------------------------------

    /**
     * Likes (liked == true) or unlikes. The screen answers at once; the request carries the wanted state, so a retry or
     * a double tap cannot undo itself; the server's numbers then replace ours. On failure everything goes back and
     * {@code onError} gets a message. Needs a logged-in user.
     */
    public void setLike(TemplateData d, boolean liked, Consumer<String> onError) {
        setInteraction(d, "like", liked, onError);
    }

    public void setBookmark(TemplateData d, boolean bookmarked, Consumer<String> onError) {
        setInteraction(d, "bookmark", bookmarked, onError);
    }

    private void setInteraction(TemplateData d, String kind, boolean value, Consumer<String> onError) {
        final String user = viewer();
        if (user == null) {
            if (onError != null) onError.accept(I18n.t("Please log in first"));
            return;
        }
        ensureOwner();
        final String id = d.getTemplateId();
        final String k = key(id);
        final boolean isLike = "like".equals(kind);

        // 1. the instant answer
        final State previous = stateOf(d).copy();
        State optimistic = previous.copy();
        if (isLike) {
            if (optimistic.isLiked != value) optimistic.heartCount = Math.max(0, optimistic.heartCount + (value ? 1 : -1));
            optimistic.isLiked = value;
        } else {
            if (optimistic.isBookmarked != value) optimistic.bookmarkCount = Math.max(0, optimistic.bookmarkCount + (value ? 1 : -1));
            optimistic.isBookmarked = value;
        }
        states.put(k, optimistic);
        notifyChanged(id);
        final String ticketKey = kind + "|" + k;
        final int ticket = tickets.merge(ticketKey, 1, Integer::sum);

        // 2. ask the server
        Map<String, Object> body = new HashMap<>();
        body.put("username", user);
        body.put("templateId", id);
        body.put(isLike ? "liked" : "bookmarked", value);
        Call<JsonObject> call = isLike ? api.setLike(body) : api.setBookmark(body);
        call.enqueue(new Callback<JsonObject>() {
            @Override public void onResponse(Call<JsonObject> call, Response<JsonObject> response) {
                final JsonObject answer = response.isSuccessful() ? response.body() : null;
                final int code = response.code();
                Platform.runLater(() -> {
                    boolean latest = Integer.valueOf(ticket).equals(tickets.get(ticketKey));
                    if (answer != null) {
                        // 3. the server's numbers replace ours (only if no newer tap happened meanwhile)
                        if (latest) {
                            State truth = stateOf(d).copy();
                            String flag = isLike ? "isLiked" : "isBookmarked";
                            if (answer.has(flag) && !answer.get(flag).isJsonNull()) {
                                boolean v = answer.get(flag).getAsBoolean();
                                if (isLike) truth.isLiked = v; else truth.isBookmarked = v;
                            }
                            readCounts(answer, truth);
                            states.put(k, truth);
                            notifyChanged(id);
                        }
                    } else {
                        revert(k, id, previous, latest);
                        if (onError != null) onError.accept(I18n.f("Error %s", code));
                    }
                });
            }
            @Override public void onFailure(Call<JsonObject> call, Throwable t) {
                Platform.runLater(() -> {
                    revert(k, id, previous, Integer.valueOf(ticket).equals(tickets.get(ticketKey)));
                    if (onError != null) onError.accept(I18n.t(I18n.t("No connection")));
                });
            }
        });
    }

    private void revert(String k, String id, State previous, boolean latest) {
        if (!latest) return;
        states.put(k, previous);
        notifyChanged(id);
    }

    // ---- view / use ----------------------------------------------------------------------------------------------

    /** The template was opened. The server counts it once per viewer per 30 minutes; this also skips repeats in this run. */
    public void postView(TemplateData d) {
        ensureOwner();
        if (!viewReported.add(key(d.getTemplateId()))) return;
        postCounter(api::incrementView, d, "newViewCount", (s, n) -> s.viewCount = n);
    }

    /** The template was actually used (exported). */
    public void postUse(TemplateData d) {
        ensureOwner();
        postCounter(api::incrementUse, d, "newUseCount", (s, n) -> s.useCount = n);
    }

    /** The template's link was sent to an app or copied. */
    public void postShare(TemplateData d) {
        ensureOwner();
        postCounter(body -> api.share(d.getTemplateId(), body), d, "newShareCount", (s, n) -> s.shareCount = n);
    }

    /** The same for an asset (the server counts it under "asset-<id>", like its comments). {@code onCount} gets the new number, on the FX thread. */
    public void postAssetShare(String assetId, java.util.function.IntConsumer onCount) {
        api.share("asset-" + assetId, new HashMap<>()).enqueue(new Callback<JsonObject>() {
            @Override public void onResponse(Call<JsonObject> call, Response<JsonObject> response) {
                final JsonObject answer = response.isSuccessful() ? response.body() : null;
                if (answer == null || !answer.has("newShareCount") || answer.get("newShareCount").isJsonNull()) return;
                final int n = answer.get("newShareCount").getAsInt();
                Platform.runLater(() -> onCount.accept(n));
            }
            @Override public void onFailure(Call<JsonObject> call, Throwable t) { }
        });
    }

    private interface Poster { Call<JsonObject> call(Map<String, Object> body); }
    private interface CountSetter { void set(State s, int n); }

    private void postCounter(Poster poster, TemplateData d, String answerField, CountSetter setter) {
        final String id = d.getTemplateId();
        Map<String, Object> body = new HashMap<>();
        body.put("templateId", id);
        String user = viewer();
        if (user != null) body.put("username", user);
        // Best effort: a lost counter must never bother the user.
        poster.call(body).enqueue(new Callback<JsonObject>() {
            @Override public void onResponse(Call<JsonObject> call, Response<JsonObject> response) {
                final JsonObject answer = response.isSuccessful() ? response.body() : null;
                if (answer == null || !answer.has(answerField) || answer.get(answerField).isJsonNull()) return;
                final int n = answer.get(answerField).getAsInt();
                Platform.runLater(() -> {
                    State s = stateOf(d).copy();
                    setter.set(s, n);
                    states.put(key(id), s);
                    notifyChanged(id);
                });
            }
            @Override public void onFailure(Call<JsonObject> call, Throwable t) { }
        });
    }

    // ---- comments ------------------------------------------------------------------------------------------------

    public static final int COMMENT_MAX_CHARS = 5000;
    public static final int COMMENT_MAX_FILES = 5;

    /** The server's MIME type for a file it takes as a comment attachment (by extension), else null. Same list as the web and the phones. */
    public static String commentMime(java.io.File f) {
        String n = f.getName().toLowerCase(java.util.Locale.ROOT);
        int dot = n.lastIndexOf('.');
        String ext = dot < 0 ? "" : n.substring(dot + 1);
        switch (ext) {
            case "jpg": case "jpeg": return "image/jpeg";
            case "png": return "image/png";
            case "gif": return "image/gif";
            case "webp": return "image/webp";
            case "mp4": return "video/mp4";
            case "webm": return "video/webm";
            case "mov": return "video/quicktime";
            case "mp3": return "audio/mpeg";
            case "wav": return "audio/wav";
            case "ogg": return "audio/ogg";
            default: return null;
        }
    }

    /** null = the file can be attached, else the reason (images 5 MB, video 50 MB, audio 10 MB). */
    public static String checkCommentFile(java.io.File f) {
        String mime = commentMime(f);
        if (mime == null) return "Only images, videos and audio can be attached";
        long max = mime.startsWith("video/") ? 50L << 20 : mime.startsWith("audio/") ? 10L << 20 : 5L << 20;
        if (f.length() > max) return "That file is too large (images 5 MB, video 50 MB, audio 10 MB)";
        return null;
    }

    public static final class Comment {
        public String id, username, text, replyTo;
        public long createdAt;
        public int likeCount;
        public boolean isLiked;
        /** "type|url" per attachment (shown, not posted, from the desktop app). */
        public final List<String> media = new java.util.ArrayList<>();
    }

    public static final class CommentPage {
        public final List<Comment> comments = new java.util.ArrayList<>();
        public boolean hasMore, commentsEnabled = true;
    }

    private static String str(JsonObject o, String name) {
        return o.has(name) && !o.get(name).isJsonNull() ? o.get(name).getAsString() : null;
    }

    static String errorOf(Response<?> response) {
        try {
            if (response.errorBody() != null) {
                String raw = response.errorBody().string();
                JsonObject o = com.google.gson.JsonParser.parseString(raw).getAsJsonObject();
                String m = str(o, "error");
                if (m == null) m = str(o, "message");
                if (m == null) m = str(o, "returnResult");
                if (m != null) return m;
            }
        } catch (Exception ignored) { }
        return I18n.f("Request failed (%s)", response.code());
    }

    private void setCommentCount(TemplateData d, int n) {
        State s = stateOf(d).copy();
        s.commentCount = n;
        states.put(key(d.getTemplateId()), s);
        notifyChanged(d.getTemplateId());
    }

    /** One page (1-based) of a template's comments, newest first. */
    public void fetchComments(TemplateData d, int page, Consumer<CommentPage> onDone, Consumer<String> onError) {
        ensureOwner();
        api.fetchComments(d.getTemplateId(), page, 30, viewer()).enqueue(new Callback<JsonObject>() {
            @Override public void onResponse(Call<JsonObject> call, Response<JsonObject> response) {
                final JsonObject o = response.isSuccessful() ? response.body() : null;
                if (o == null) {
                    final String msg = errorOf(response);
                    Platform.runLater(() -> onError.accept(msg));
                    return;
                }
                final CommentPage result = new CommentPage();
                result.hasMore = o.has("hasMore") && o.get("hasMore").getAsBoolean();
                result.commentsEnabled = !o.has("commentsEnabled") || o.get("commentsEnabled").isJsonNull() || o.get("commentsEnabled").getAsBoolean();
                if (o.has("comments") && o.get("comments").isJsonArray()) {
                    for (com.google.gson.JsonElement e : o.getAsJsonArray("comments")) {
                        if (!e.isJsonObject()) continue;
                        JsonObject j = e.getAsJsonObject();
                        Comment c = new Comment();
                        c.id = str(j, "commentId");
                        if (c.id == null) continue;
                        c.username = str(j, "username") == null ? "" : str(j, "username");
                        c.text = str(j, "commentText") == null ? "" : str(j, "commentText");
                        c.replyTo = str(j, "replyToCommentId");
                        if (j.has("created_at") && !j.get("created_at").isJsonNull()) c.createdAt = j.get("created_at").getAsLong();
                        if (j.has("likeCount") && !j.get("likeCount").isJsonNull()) c.likeCount = j.get("likeCount").getAsInt();
                        c.isLiked = j.has("isLiked") && !j.get("isLiked").isJsonNull() && j.get("isLiked").getAsBoolean();
                        if (j.has("media") && j.get("media").isJsonArray()) {
                            for (com.google.gson.JsonElement m : j.getAsJsonArray("media")) {
                                if (!m.isJsonObject()) continue;
                                String link = str(m.getAsJsonObject(), "mediaUrl");
                                if (link == null) continue;
                                String type = str(m.getAsJsonObject(), "mediaType");
                                c.media.add((type == null ? "file" : type) + "|" + (link.startsWith("http") ? link : "https://app.vanvatcorp.com" + link));
                            }
                        }
                        result.comments.add(c);
                    }
                }
                Platform.runLater(() -> onDone.accept(result));
            }
            @Override public void onFailure(Call<JsonObject> call, Throwable t) {
                final String msg = t.getMessage() == null ? I18n.t("No connection") : t.getMessage();
                Platform.runLater(() -> onError.accept(msg));
            }
        });
    }

    private static okhttp3.RequestBody part(String value) {
        return okhttp3.RequestBody.create(value, okhttp3.MediaType.parse("text/plain; charset=utf-8"));
    }

    /** Posts a comment (or a reply) with up to 5 attachments; the template's comment count is updated everywhere. */
    public void postComment(TemplateData d, String text, String replyTo, List<java.io.File> files, Runnable onDone, Consumer<String> onError) {
        final String user = viewer();
        if (user == null) { onError.accept(I18n.t("Please log in first")); return; }
        ensureOwner();
        List<okhttp3.MultipartBody.Part> media = new java.util.ArrayList<>();
        if (files != null) {
            for (java.io.File f : files) {
                String mime = commentMime(f);
                if (mime == null) { onError.accept(I18n.t("Only images, videos and audio can be attached")); return; }
                media.add(okhttp3.MultipartBody.Part.createFormData("mediaFiles", f.getName(),
                        okhttp3.RequestBody.create(okhttp3.MediaType.parse(mime), f)));
            }
        }
        api.postComment(part(d.getTemplateId()), part(user), part(text), replyTo == null ? null : part(replyTo), media).enqueue(new Callback<JsonObject>() {
            @Override public void onResponse(Call<JsonObject> call, Response<JsonObject> response) {
                final JsonObject o = response.isSuccessful() ? response.body() : null;
                final String msg = o == null ? errorOf(response) : null;
                Platform.runLater(() -> {
                    if (o == null) { onError.accept(msg); return; }
                    if (o.has("commentCount") && !o.get("commentCount").isJsonNull()) setCommentCount(d, o.get("commentCount").getAsInt());
                    onDone.run();
                });
            }
            @Override public void onFailure(Call<JsonObject> call, Throwable t) {
                final String msg = t.getMessage() == null ? I18n.t("No connection") : t.getMessage();
                Platform.runLater(() -> onError.accept(msg));
            }
        });
    }

    /** Sets (not flips) the viewer's like on a comment; answers the comment's new like count. */
    public void setCommentLike(String commentId, boolean liked, Consumer<Integer> onDone, Consumer<String> onError) {
        final String user = viewer();
        if (user == null) { onError.accept(I18n.t("Please log in first")); return; }
        Map<String, Object> body = new HashMap<>();
        body.put("username", user);
        body.put("commentId", commentId);
        body.put("liked", liked);
        api.setCommentLike(body).enqueue(new Callback<JsonObject>() {
            @Override public void onResponse(Call<JsonObject> call, Response<JsonObject> response) {
                final JsonObject o = response.isSuccessful() ? response.body() : null;
                final String msg = o == null ? errorOf(response) : null;
                Platform.runLater(() -> {
                    if (o == null) { onError.accept(msg); return; }
                    onDone.accept(o.has("likeCount") && !o.get("likeCount").isJsonNull() ? o.get("likeCount").getAsInt() : -1);
                });
            }
            @Override public void onFailure(Call<JsonObject> call, Throwable t) {
                final String msg = t.getMessage() == null ? I18n.t("No connection") : t.getMessage();
                Platform.runLater(() -> onError.accept(msg));
            }
        });
    }

    /** Deletes the viewer's own comment; answers every deleted id (its replies go with it). */
    public void deleteComment(TemplateData d, String commentId, Consumer<Set<String>> onDone, Consumer<String> onError) {
        final String user = viewer();
        if (user == null) { onError.accept(I18n.t("Please log in first")); return; }
        ensureOwner();
        Map<String, Object> body = new HashMap<>();
        body.put("username", user);
        body.put("commentId", commentId);
        api.deleteComment(body).enqueue(new Callback<JsonObject>() {
            @Override public void onResponse(Call<JsonObject> call, Response<JsonObject> response) {
                final JsonObject o = response.isSuccessful() ? response.body() : null;
                final String msg = o == null ? errorOf(response) : null;
                Platform.runLater(() -> {
                    if (o == null) { onError.accept(msg); return; }
                    Set<String> gone = new HashSet<>();
                    gone.add(commentId);
                    if (o.has("deletedIds") && o.get("deletedIds").isJsonArray()) {
                        for (com.google.gson.JsonElement e : o.getAsJsonArray("deletedIds")) gone.add(e.getAsString());
                    }
                    if (o.has("commentCount") && !o.get("commentCount").isJsonNull()) setCommentCount(d, o.get("commentCount").getAsInt());
                    onDone.accept(gone);
                });
            }
            @Override public void onFailure(Call<JsonObject> call, Throwable t) {
                final String msg = t.getMessage() == null ? I18n.t("No connection") : t.getMessage();
                Platform.runLater(() -> onError.accept(msg));
            }
        });
    }

    private static void readCounts(JsonObject o, State s) {
        if (o.has("viewCount") && !o.get("viewCount").isJsonNull()) s.viewCount = o.get("viewCount").getAsInt();
        if (o.has("useCount") && !o.get("useCount").isJsonNull()) s.useCount = o.get("useCount").getAsInt();
        if (o.has("heartCount") && !o.get("heartCount").isJsonNull()) s.heartCount = o.get("heartCount").getAsInt();
        if (o.has("bookmarkCount") && !o.get("bookmarkCount").isJsonNull()) s.bookmarkCount = o.get("bookmarkCount").getAsInt();
        if (o.has("commentCount") && !o.get("commentCount").isJsonNull()) s.commentCount = o.get("commentCount").getAsInt();
        if (o.has("shareCount") && !o.get("shareCount").isJsonNull()) s.shareCount = o.get("shareCount").getAsInt();
    }
}
