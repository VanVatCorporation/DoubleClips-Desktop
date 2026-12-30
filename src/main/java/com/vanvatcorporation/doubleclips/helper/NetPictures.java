package com.vanvatcorporation.doubleclips.helper;

import com.vanvatcorporation.doubleclips.data.storage.StorageHelper;
import javafx.application.Platform;
import javafx.scene.image.Image;
import okhttp3.Cache;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

/**
 * Pictures from the server (template and asset previews), kept on disk for as long as the server says: a picture seen before is not
 * downloaded again after a restart, and one that may have changed is only asked about ("304, still the same"). JavaFX's own
 * {@code new Image(url)} keeps nothing.
 */
public final class NetPictures {
    private NetPictures() { }

    private static final long MAX_BYTES = 128L * 1024 * 1024;
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .cache(new Cache(new File(StorageHelper.getCacheDirectory(), "pictures"), MAX_BYTES)).build();
    private static final ExecutorService POOL = Executors.newFixedThreadPool(4, r -> {
        Thread t = new Thread(r, "NetPictures");
        t.setDaemon(true);
        return t;
    });

    /**
     * Loads in the background; {@code done} is called on the JavaFX thread with the picture, or null when it could not be loaded.
     * {@code width} / {@code height} bound the decoded size (0 = as the picture is), its shape is kept.
     */
    public static void load(String url, double width, double height, Consumer<Image> done) {
        POOL.execute(() -> {
            Image image = fetch(url, width, height);
            Platform.runLater(() -> done.accept(image));
        });
    }

    private static Image fetch(String url, double width, double height) {
        if (url == null || url.isEmpty()) return null;
        try (Response r = HTTP.newCall(new Request.Builder().url(url).build()).execute()) {
            if (!r.isSuccessful() || r.body() == null) return null;
            Image image = new Image(new ByteArrayInputStream(r.body().bytes()), width, height, true, true);
            return image.isError() || image.getWidth() <= 0 || image.getHeight() <= 0 ? null : image;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }
}
