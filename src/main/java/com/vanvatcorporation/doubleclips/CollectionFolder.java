package com.vanvatcorporation.doubleclips;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * The folder a collection was added to a project in (Clips/&lt;collection&gt;/&lt;asset name_author&gt;/), and which of its assets are there.
 * A small hidden file in the folder remembers it, so adding the same collection again can offer to update that folder. It goes with the
 * folder when that is moved or renamed. Plain Java, the same file on Android and Desktop (iOS: CollectionFolder.swift, same format).
 */
public final class CollectionFolder {
    static final String FILE = ".collection.json";
    /** How deep under Clips a moved collection folder is still found. */
    private static final int MAX_DEPTH = 5;

    /** The folder's path inside Clips, "/" separated. */
    public final String root;
    private final File dir;
    private final String collectionId;
    /** Asset id -> the name of its folder; only assets that were added completely. */
    private final Map<String, String> assets = new LinkedHashMap<>();

    private CollectionFolder(File clips, String root, String collectionId) {
        this.root = root;
        this.dir = new File(clips, root);
        this.collectionId = collectionId;
    }

    /** Marks the (new) folder {@code root} as the one of this collection. */
    public static CollectionFolder create(File clips, String root, String collectionId) throws IOException {
        CollectionFolder f = new CollectionFolder(clips, root, collectionId);
        f.save();
        return f;
    }

    /** The folder this collection was added in before, or null. */
    public static CollectionFolder find(File clips, String collectionId) {
        return find(clips, "", collectionId, 1);
    }

    private static CollectionFolder find(File clips, String parent, String collectionId, int depth) {
        File[] children = (parent.isEmpty() ? clips : new File(clips, parent)).listFiles(File::isDirectory);
        if (children == null) return null;
        Arrays.sort(children);
        for (File child : children) {
            String path = parent.isEmpty() ? child.getName() : parent + "/" + child.getName();
            CollectionFolder found = read(clips, path, collectionId);
            if (found == null && depth < MAX_DEPTH) found = find(clips, path, collectionId, depth + 1);
            if (found != null) return found;
        }
        return null;
    }

    private static CollectionFolder read(File clips, String root, String collectionId) {
        File file = new File(new File(clips, root), FILE);
        if (!file.isFile()) return null;
        try {
            JsonObject o = JsonParser.parseString(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)).getAsJsonObject();
            if (!collectionId.equals(o.get("collection").getAsString())) return null;
            CollectionFolder f = new CollectionFolder(clips, root, collectionId);
            for (Map.Entry<String, JsonElement> e : o.getAsJsonObject("assets").entrySet()) f.assets.put(e.getKey(), e.getValue().getAsString());
            return f;
        } catch (IOException | RuntimeException unreadable) {
            return null;        // not a file of ours: the collection is added as a new one
        }
    }

    /** The asset was added, and its folder is still there. */
    public boolean has(String assetId) {
        String name = assets.get(assetId);
        return name != null && !name.isEmpty() && new File(dir, name).isDirectory();
    }

    /** The folder for an asset: {@code name} ("Title_Author"), with the asset's id behind it when another asset has that name. */
    public String folderFor(String assetId, String name) {
        for (Map.Entry<String, String> e : assets.entrySet()) {
            if (!e.getKey().equals(assetId) && e.getValue().equalsIgnoreCase(name)) return name + "_" + assetId;
        }
        return name;
    }

    /** An earlier try that was stopped already brought this file ({@code path} is inside this folder). */
    public boolean hasFile(String path, long size) {
        File f = new File(dir, path);
        return f.isFile() && f.length() == size;
    }

    /** Every file of the asset is in {@code folder} now. */
    public void added(String assetId, String folder) throws IOException {
        assets.put(assetId, folder);
        save();
    }

    private void save() throws IOException {
        JsonObject list = new JsonObject();
        for (Map.Entry<String, String> e : assets.entrySet()) list.addProperty(e.getKey(), e.getValue());
        JsonObject o = new JsonObject();
        o.addProperty("collection", collectionId);
        o.add("assets", list);
        File part = new File(dir, FILE + ".part");
        Files.write(part.toPath(), o.toString().getBytes(StandardCharsets.UTF_8));
        Files.move(part.toPath(), new File(dir, FILE).toPath(), StandardCopyOption.REPLACE_EXISTING);
    }
}
