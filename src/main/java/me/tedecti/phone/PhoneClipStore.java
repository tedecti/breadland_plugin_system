package me.tedecti.phone;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The files of the video app, next to the database. A clip belongs to one post, which has its text, likes and comments.
 * Like PhoneStore, it must only be used inside PhoneStore#run.
 */
class PhoneClipStore {
    private final PhoneStore store;
    private final Path folder;

    PhoneClipStore(PhoneStore store, File folder) {
        this.store = store;
        this.folder = folder.toPath();
    }

    /** Where an administrator puts files to add with a command. */
    Path imports() {
        return folder.resolve("import");
    }

    /** @return the number of the clip. It is random: players keep the files, and the numbers of two servers must not meet */
    long add(byte[] file, ClipFile.Info info) throws SQLException {
        long id = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
        store.update("INSERT INTO clips (id, size, millis, width, height) VALUES (?, ?, ?, ?, ?)", id, file.length, info.millis(), info.width(), info.height());
        try {
            Files.createDirectories(folder);
            Files.write(file(id), file);
        } catch (IOException e) {
            throw new SQLException("Could not save clip " + id, e);
        }
        return id;
    }

    /** Videos of one author. @param today how many were uploaded since the given moment, the deleted ones too */
    record Count(int all, int today) {}

    Count count(UUID owner, long since) throws SQLException {
        return new Count(store.first(row -> row.getInt(1), "SELECT COUNT(*) FROM posts WHERE author = ? AND clip IS NOT NULL", owner),
            store.first(row -> row.getInt(1), "SELECT COUNT(*) FROM clip_uploads WHERE owner = ? AND uploaded_at >= ?", owner, since));
    }

    void countUpload(UUID owner, long now) throws SQLException {
        store.update("INSERT INTO clip_uploads (owner, uploaded_at) VALUES (?, ?)", owner, now);
        // Only today matters, two days are enough for any time zone
        store.update("DELETE FROM clip_uploads WHERE uploaded_at < ?", now - 172_800_000L);
    }

    /** Of all the clips together, in bytes. */
    long used() throws SQLException {
        return store.first(row -> row.getLong(1), "SELECT COALESCE(SUM(size), 0) FROM clips");
    }

    /** @return null if the file is lost */
    byte[] load(long id) {
        try {
            return Files.readAllBytes(file(id));
        } catch (IOException e) {
            return null;
        }
    }

    void delete(long id) throws SQLException {
        store.update("DELETE FROM clips WHERE id = ?", id);
        try {
            Files.deleteIfExists(file(id));
        } catch (IOException e) {
            throw new SQLException("Could not delete clip " + id, e);
        }
    }

    private Path file(long id) {
        return folder.resolve(id + ".clip");
    }
}
