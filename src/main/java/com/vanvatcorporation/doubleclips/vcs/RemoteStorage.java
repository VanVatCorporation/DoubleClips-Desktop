package com.vanvatcorporation.doubleclips.vcs;

import java.io.File;
import java.io.IOException;
import java.util.List;

/**
 * Where a project's remote copy lives: a plain folder of files, nothing more. Van Vat Drive is one ({@link DriveRemote}); a folder on
 * disk is another (tests, or a synced Dropbox / Google Drive folder). All the version logic stays in the app: the storage only lists,
 * reads and writes files, and can refuse a write when the file is no longer what the writer saw (a conditional write).
 */
public interface RemoteStorage {

    final class Entry {
        public final String name;
        public final long size;
        /** SHA-256 of the content (hex), when the storage knows it. */
        public final String sha256;
        public Entry(String name, long size, String sha256) { this.name = name; this.size = size; this.sha256 = sha256; }
    }

    /** The write was refused because the file is not what the writer expected ("someone else changed it first"). */
    final class PreconditionFailed extends IOException {
        public PreconditionFailed(String message) { super(message); }
    }

    /** Files directly inside {@code dir} ("" = the project's remote folder itself, "packs", "media"); empty when the folder is not there yet. */
    List<Entry> list(String dir) throws IOException;

    byte[] read(String path) throws IOException;

    void readTo(String path, File dest) throws IOException;

    /**
     * Writes a file, making folders as needed. {@code ifMatchSha256}: null = replace whatever is there; "none" = only if there is no such
     * file yet; a hash = only if the file there has this hash. Otherwise {@link PreconditionFailed}.
     */
    void write(String path, byte[] data, String ifMatchSha256) throws IOException;

    void writeFile(String path, File file, String ifMatchSha256) throws IOException;

    /** A name for the place, for messages ("OpenEditz/Remote/My project"). */
    String describe();
}
