package me.tedecti.phone;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

/**
 * The part of the database with music. Like PhoneStore, it must only be used inside PhoneStore#run. The tracks themselves
 * are files next to the database, named by their numbers.
 */
class PhoneMusicStore {
    record Track(long id, String title, int seconds) {}

    private static final PhoneStore.RowReader<Track> TRACK = row -> new Track(row.getLong("id"), row.getString("title"), row.getInt("seconds"));

    private final PhoneStore store;
    private final Path folder;

    PhoneMusicStore(PhoneStore store, File folder) {
        this.store = store;
        this.folder = folder.toPath();
    }

    /** From new to old: they are played in this order. */
    List<Track> getTracks(UUID owner) throws SQLException {
        return store.list(TRACK, "SELECT id, title, seconds FROM tracks WHERE owner = ? ORDER BY id DESC", owner);
    }

    Track getTrack(UUID owner, long id) throws SQLException {
        return store.first(TRACK, "SELECT id, title, seconds FROM tracks WHERE owner = ? AND id = ?", owner, id);
    }

    /** Deleted tracks count too, or the limit would mean nothing. */
    int countUploads(UUID owner, long since) throws SQLException {
        return store.first(row -> row.getInt(1), "SELECT COUNT(*) FROM uploads WHERE owner = ? AND uploaded_at >= ?", owner, since);
    }

    long add(UUID owner, String title, MusicTrack track, byte[] data, long now) throws SQLException {
        store.update("INSERT INTO tracks (owner, title, seconds, added_at) VALUES (?, ?, ?, ?)", owner, title, track.seconds(), now);
        long id = store.lastId();
        store.update("INSERT INTO uploads (owner, uploaded_at) VALUES (?, ?)", owner, now);
        // Only today matters, two days are enough for any time zone
        store.update("DELETE FROM uploads WHERE uploaded_at < ?", now - 172_800_000L);
        try {
            Files.createDirectories(folder);
            Files.write(file(id), data);
        } catch (IOException e) {
            throw new SQLException("Could not save track " + id, e);
        }
        return id;
    }

    /** @return null if the file is lost or damaged */
    MusicTrack load(long id) {
        try {
            return MusicTrack.read(Files.readAllBytes(file(id)));
        } catch (IOException e) {
            return null;
        }
    }

    void rename(UUID owner, long id, String title) throws SQLException {
        store.update("UPDATE tracks SET title = ? WHERE owner = ? AND id = ?", title, owner, id);
    }

    void delete(UUID owner, long id) throws SQLException {
        if (store.update("DELETE FROM tracks WHERE owner = ? AND id = ?", owner, id) == 0) return;
        try {
            Files.deleteIfExists(file(id));
        } catch (IOException e) {
            throw new SQLException("Could not delete track " + id, e);
        }
    }

    private Path file(long id) {
        return folder.resolve(id + ".track");
    }
}
