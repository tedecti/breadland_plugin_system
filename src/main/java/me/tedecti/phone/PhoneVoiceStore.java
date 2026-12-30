package me.tedecti.phone;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The files of voice messages, next to the database. In a chat of two they are locked by the mod like texts, see PhoneSecrets.
 * When there is no more room the oldest go away: the message stays, but there is nothing to listen to.
 * Like PhoneStore, it must only be used inside PhoneStore#run.
 */
class PhoneVoiceStore {
    /** The first byte of a file that is not locked; then two samples in a byte, {@link #RATE} samples a second. */
    static final byte OPEN = 2;
    static final int RATE = 16_000;

    private record Old(long id, long size) {}

    private final PhoneStore store;
    private final Path folder;

    PhoneVoiceStore(PhoneStore store, File folder) {
        this.store = store;
        this.folder = folder.toPath();
    }

    /** @return how large a file may be, locked or not */
    static int maxBytes(int seconds) {
        return 1 + seconds * RATE / 2 + PhoneSecrets.AROUND;
    }

    /** @return its number, random like those of videos: the mod remembers what it has heard */
    long add(UUID owner, byte[] file, long now) throws SQLException {
        long id = ThreadLocalRandom.current().nextLong(1, Long.MAX_VALUE);
        store.update("INSERT INTO voices (id, owner, size, sent_at) VALUES (?, ?, ?, ?)", id, owner, file.length, now);
        try {
            Files.createDirectories(folder);
            Files.write(file(id), file);
        } catch (IOException e) {
            throw new SQLException("Could not save voice " + id, e);
        }
        return id;
    }

    /** Lets the oldest go, first of this player, then of all, until the rest fits. */
    void trim(UUID owner, long maxOwn, long maxAll) throws SQLException {
        trim(maxOwn, store.list(row -> new Old(row.getLong(1), row.getLong(2)), "SELECT id, size FROM voices WHERE owner = ? ORDER BY sent_at DESC, rowid DESC", owner));
        long all = store.first(row -> row.getLong(1), "SELECT COALESCE(SUM(size), 0) FROM voices");
        while (all > maxAll) {
            Old oldest = store.first(row -> new Old(row.getLong(1), row.getLong(2)), "SELECT id, size FROM voices ORDER BY sent_at, rowid LIMIT 1");
            if (oldest == null) return;
            delete(oldest.id());
            all -= oldest.size();
        }
    }

    private void trim(long max, List<Old> newestFirst) throws SQLException {
        long sum = 0;
        for (Old each : newestFirst) {
            sum += each.size();
            if (sum > max) delete(each.id());
        }
    }

    /** @return null if there is no such message for this player, or its sound is gone */
    byte[] load(UUID player, long id) throws SQLException {
        if (!store.exists("SELECT 1 FROM messages m JOIN members me ON me.chat = m.chat AND me.player = ? JOIN voices v ON v.id = m.voice WHERE m.voice = ? AND m.id > me.since_id", player, id)) return null;
        try {
            return Files.readAllBytes(file(id));
        } catch (IOException e) {
            return null;
        }
    }

    /** Before the messages of a chat are deleted. */
    void deleteOf(long chat) throws SQLException {
        for (long id : store.list(row -> row.getLong(1), "SELECT v.id FROM messages m JOIN voices v ON v.id = m.voice WHERE m.chat = ?", chat)) delete(id);
    }

    private void delete(long id) throws SQLException {
        store.update("DELETE FROM voices WHERE id = ?", id);
        try {
            Files.deleteIfExists(file(id));
        } catch (IOException e) {
            throw new SQLException("Could not delete voice " + id, e);
        }
    }

    private Path file(long id) {
        return folder.resolve(id + ".voice");
    }
}
