package com.vanvatcorporation.doubleclips.auth;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.vanvatcorporation.doubleclips.i18n.I18n;
import javafx.application.Platform;
import retrofit2.Call;
import retrofit2.Callback;
import retrofit2.Response;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * The people behind the templates, assets and comments: their page (name, bio, links, numbers), who follows whom, and following
 * (Android and iOS: CreatorApi). Contract: docs/doubleclips-template-api-v2.md, "Creators".
 *
 * Who the signed-in account follows is kept in ONE place ({@link #isFollowing}), so the plus of a template, the button of a page and
 * the rows of a list always agree. An older server says nothing about following: the answer is then null and no follow button is
 * shown. Everything is called on, and calls back on, the JavaFX thread.
 */
public final class CreatorApi {
    private CreatorApi() { }

    public static final int MAX_NAME = 40, MAX_BIO = 300, MAX_LINKS = 5;
    private static final String AVATARS = "https://app.vanvatcorp.com/doubleclips/api/templates/creators/";
    private static final Gson GSON = new Gson();

    /** A creator's page, as everybody sees it. Everything the person did not write is null / empty. */
    public static final class Creator {
        public String username, displayName, bio;
        private List<String> links;
        public int followerCount, followingCount;
        public long likeCount;
        /** null = an older server. */
        public Boolean isFollowing;
        public boolean isMe;

        /** The name they chose, else the username. */
        public String title() { return displayName == null || displayName.isBlank() ? username : displayName; }
        public List<String> links() { return links == null ? List.of() : links; }
    }

    /** One page of followers / following. */
    public static final class People {
        public List<Creator> items = new ArrayList<>();
        public String nextCursor;
        public boolean hasMore;
    }

    // ---- who I follow ----------------------------------------------------------------------------------------------

    private static final Map<String, Boolean> FOLLOWS = new HashMap<>();
    private static final Map<String, Integer> TICKETS = new HashMap<>();
    private static final CopyOnWriteArrayList<Consumer<String>> LISTENERS = new CopyOnWriteArrayList<>();
    private static String owner = "";

    public static String key(String username) { return username == null ? "" : username.trim().toLowerCase(Locale.ROOT); }
    public static boolean same(String a, String b) { return !key(a).isEmpty() && key(a).equals(key(b)); }

    /** Another account (or none) signed in: its follows are not the last one's. */
    private static void ensureOwner() {
        String now = key(TemplateRepository.getInstance().viewer());
        if (now.equals(owner)) return;
        owner = now;
        FOLLOWS.clear();
        TICKETS.clear();
    }

    /** null = not known (an older server). */
    public static Boolean isFollowing(String username) {
        ensureOwner();
        return FOLLOWS.get(key(username));
    }

    /** A follow button makes sense: the server knows about following and it is someone else. */
    public static boolean canFollow(String username) {
        return isFollowing(username) != null && !key(username).equals(owner);
    }

    /** Told (with the username) whenever following somebody changed. */
    public static void addListener(Consumer<String> l) { LISTENERS.addIfAbsent(l); }
    public static void removeListener(Consumer<String> l) { LISTENERS.remove(l); }

    /** What a server answer said about following somebody. */
    static void learn(String username, Boolean following) {
        if (following == null || key(username).isEmpty()) return;
        ensureOwner();
        set(username, following);
    }

    private static void set(String username, boolean following) {
        Boolean was = FOLLOWS.put(key(username), following);
        if (was == null || was != following) for (Consumer<String> l : LISTENERS) l.accept(username);
    }

    /**
     * Follow / unfollow: every button answers at once, the request carries the wanted state (a retry cannot undo itself), and a
     * refusal puts the buttons back. {@code ok} gets the creator's new number of followers.
     */
    public static void setFollowing(String username, boolean want, Consumer<Integer> ok, Consumer<String> fail) {
        ensureOwner();
        if (owner.isEmpty()) { fail.accept(I18n.t("Log in to follow creators")); return; }
        final Boolean before = FOLLOWS.get(key(username));
        final Integer ticket = TICKETS.merge(key(username), 1, Integer::sum);
        set(username, want);
        Map<String, Object> body = new HashMap<>();
        body.put("following", want);
        call(api().followCreator(username, body), o -> {
            if (ticket.equals(TICKETS.get(key(username)))) ok.accept(o.get("followerCount").getAsInt());
        }, message -> {
            if (!ticket.equals(TICKETS.get(key(username)))) return;     // a newer click decides
            set(username, before != null && before);
            fail.accept(message);
        });
    }

    // ---- pages -----------------------------------------------------------------------------------------------------

    private static TemplateApiService api() { return RetrofitClient.getInstance().getTemplateApi(); }

    /** The picture. The address works for any username; it answers 404 when the person has none (see AvatarCircle). */
    public static String avatarUrl(String username) {
        return AVATARS + URLEncoder.encode(username, StandardCharsets.UTF_8).replace("+", "%20") + "/avatar";
    }

    public static void fetch(String username, Consumer<Creator> ok, Consumer<String> fail) {
        call(api().creator(username, TemplateRepository.getInstance().viewer()), o -> {
            Creator c = GSON.fromJson(o.get("creator"), Creator.class);
            learn(c.username, c.isFollowing);
            ok.accept(c);
        }, fail);
    }

    /** The people who follow {@code username} ({@code followers}), or whom they follow; newest first. */
    public static void fetchPeople(String username, boolean followers, String cursor, Consumer<People> ok, Consumer<String> fail) {
        call(api().creatorPeople(username, followers ? "followers" : "following", 30, cursor, TemplateRepository.getInstance().viewer()), o -> {
            People p = GSON.fromJson(o, People.class);
            if (p.items == null) p.items = new ArrayList<>();
            for (Creator c : p.items) learn(c.username, c.isFollowing);
            ok.accept(p);
        }, fail);
    }

    /** Saves my page (all three parts are replaced). */
    public static void saveMine(String displayName, String bio, List<String> links, Runnable ok, Consumer<String> fail) {
        Map<String, Object> body = new HashMap<>();
        body.put("displayName", displayName);
        body.put("bio", bio);
        body.put("links", links);
        call(api().saveMyCreatorPage(body), o -> ok.run(), fail);
    }

    private static void call(Call<JsonObject> call, Consumer<JsonObject> ok, Consumer<String> fail) {
        call.enqueue(new Callback<JsonObject>() {
            @Override public void onResponse(Call<JsonObject> c, Response<JsonObject> response) {
                final JsonObject body = response.isSuccessful() ? response.body() : null;
                final String error = body == null ? TemplateRepository.errorOf(response) : null;
                Platform.runLater(() -> { if (body != null) ok.accept(body); else fail.accept(error); });
            }
            @Override public void onFailure(Call<JsonObject> c, Throwable t) {
                Platform.runLater(() -> fail.accept(I18n.t("No connection")));
            }
        });
    }
}
