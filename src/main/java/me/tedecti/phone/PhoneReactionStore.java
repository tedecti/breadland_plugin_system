package me.tedecti.phone;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Reactions to messages of chats, one from each player to a message. Used only inside {@link PhoneStore#run}. */
final class PhoneReactionStore {
    /** How many kinds there are; the client mod has a picture for each: heart, thumb, laughter, surprise, tears, fire. */
    static final int KINDS = 6;

    /** @param mine whether the reader is among them */
    record Reaction(int kind, int count, boolean mine) {}

    private final PhoneStore store;

    PhoneReactionStore(PhoneStore store) {
        this.store = store;
    }

    /**
     * The same reaction again takes it back, another one replaces it.
     *
     * @return false if this player may not react to this message
     */
    boolean toggle(UUID player, long chatId, long message, int kind) throws SQLException {
        if (kind < 0 || kind >= KINDS || !isAllowed(player, chatId)) return false;
        // What was written before the player came to the group they do not see
        if (!store.exists("SELECT 1 FROM messages m JOIN members me ON me.chat = m.chat AND me.player = ? WHERE m.id = ? AND m.chat = ? AND m.id > me.since_id AND m.sender IS NOT NULL",
            player, message, chatId)) return false;
        if (store.update("DELETE FROM reactions WHERE message = ? AND player = ? AND kind = ?", message, player, kind) == 0) {
            store.update("INSERT INTO reactions VALUES (?, ?, ?) ON CONFLICT (message, player) DO UPDATE SET kind = excluded.kind", message, player, kind);
        }
        return true;
    }

    /** Only in a chat that has been accepted, and not with someone who is blocked. */
    boolean isAllowed(UUID player, long chatId) throws SQLException {
        PhoneStore.Chat chat = store.getChat(player, chatId);
        if (chat == null || !store.isAccepted(player, chatId)) return false;
        return chat.group() || chat.other() != null && !store.isBlocked(player, chat.other()) && !store.isBlocked(chat.other(), player);
    }

    /** @param from the oldest message that is shown. @return by message, the most popular first. Those who are blocked are not counted */
    Map<Long, List<Reaction>> of(UUID reader, long chatId, long from) throws SQLException {
        record Found(long message, Reaction reaction) {}
        Map<Long, List<Reaction>> result = new HashMap<>();
        for (Found each : store.list(row -> new Found(row.getLong("message"), new Reaction(row.getInt("kind"), row.getInt("amount"), row.getBoolean("mine"))),
            "SELECT r.message, r.kind, COUNT(*) AS amount, MAX(r.player = ?) AS mine FROM messages m JOIN reactions r ON r.message = m.id WHERE m.chat = ? AND m.id >= ?"
                + " AND NOT EXISTS (SELECT 1 FROM blocks b WHERE b.owner = ? AND b.blocked = r.player) GROUP BY r.message, r.kind ORDER BY r.message, amount DESC, r.kind",
            reader, chatId, from, reader)) {
            result.computeIfAbsent(each.message(), key -> new ArrayList<>()).add(each.reaction());
        }
        return result;
    }
}
