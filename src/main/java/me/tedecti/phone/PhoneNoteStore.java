package me.tedecti.phone;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

/** The notes of the players. Like PhoneStore, it must only be used inside PhoneStore#run. */
class PhoneNoteStore {
    record Note(long id, String text, long at, boolean pinned) {}

    private static final PhoneStore.RowReader<Note> NOTE = row -> new Note(row.getLong("id"), row.getString("text"), row.getLong("updated_at"), row.getBoolean("pinned"));

    private final PhoneStore store;

    PhoneNoteStore(PhoneStore store) {
        this.store = store;
    }

    /** Those held at the top first, then the latest ones. */
    List<Note> of(UUID owner) throws SQLException {
        return store.list(NOTE, "SELECT * FROM notes WHERE owner = ? ORDER BY pinned DESC, updated_at DESC, id DESC", owner);
    }

    /** @return null if the player has no such note */
    Note get(UUID owner, long id) throws SQLException {
        return store.first(NOTE, "SELECT * FROM notes WHERE owner = ? AND id = ?", owner, id);
    }

    /** @return the id of an empty note, 0 if there are too many */
    long add(UUID owner, int max) throws SQLException {
        deleteEmpty(owner);
        if (store.first(row -> row.getInt(1), "SELECT COUNT(*) FROM notes WHERE owner = ?", owner) >= max) return 0;
        store.update("INSERT INTO notes (owner, text, updated_at) VALUES (?, '', ?)", owner, System.currentTimeMillis());
        return store.lastId();
    }

    void save(UUID owner, long id, String text) throws SQLException {
        store.update("UPDATE notes SET text = ?, updated_at = ? WHERE owner = ? AND id = ? AND text <> ?", text, System.currentTimeMillis(), owner, id, text);
    }

    void togglePin(UUID owner, long id) throws SQLException {
        store.update("UPDATE notes SET pinned = 1 - pinned WHERE owner = ? AND id = ?", owner, id);
    }

    void delete(UUID owner, long id) throws SQLException {
        store.update("DELETE FROM notes WHERE owner = ? AND id = ?", owner, id);
    }

    /** Begun and left without a word. */
    void deleteEmpty(UUID owner) throws SQLException {
        store.update("DELETE FROM notes WHERE owner = ? AND TRIM(text, ' ' || char(10)) = ''", owner);
    }
}
