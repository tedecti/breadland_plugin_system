package me.tedecti.phone;

import java.sql.SQLException;
import java.util.List;
import java.util.UUID;

/** Games of chess. They go on after a restart. Like PhoneStore, it must only be used inside PhoneStore#run. */
class PhoneChessStore {
    /** INVITED: the other player has not agreed yet. The names of the rest are those of {@link Chess.Result}. */
    enum State { INVITED, PLAYING, WHITE, BLACK, DRAW }

    /** @param white null for the bot, like black. @param offer who has offered a draw, null for nobody */
    record Game(long id, UUID white, UUID black, String whiteName, String blackName, int level, UUID inviter, String moves, State state, UUID offer, long at) {
        boolean has(UUID player) {
            return player.equals(white) || player.equals(black);
        }

        boolean isBot() {
            return white == null || black == null;
        }

        boolean isBlack(UUID player) {
            return player.equals(black);
        }

        UUID other(UUID player) {
            return isBlack(player) ? white : black;
        }

        String otherName(UUID player) {
            return isBot() ? "Бот" : isBlack(player) ? whiteName : blackName;
        }

        boolean isWhiteTurn() {
            return moves.isEmpty() || moves.split(" ").length % 2 == 0;
        }

        boolean isTurnOf(UUID player) {
            return state == State.PLAYING && isWhiteTurn() != isBlack(player);
        }
    }

    private static final String GAMES = "SELECT g.*, w.name AS white_name, b.name AS black_name FROM chess g LEFT JOIN players w ON w.id = g.white LEFT JOIN players b ON b.id = g.black";
    private static final PhoneStore.RowReader<Game> GAME = row -> new Game(row.getLong("id"), PhoneStore.uuid(row.getString("white")), PhoneStore.uuid(row.getString("black")),
        row.getString("white_name"), row.getString("black_name"), row.getInt("level"), PhoneStore.uuid(row.getString("inviter")), row.getString("moves"),
        State.valueOf(row.getString("state")), PhoneStore.uuid(row.getString("offer")), row.getLong("updated_at"));
    /** Finished games of a player are kept for a while. */
    private static final int KEPT = 20;

    private final PhoneStore store;

    PhoneChessStore(PhoneStore store) {
        this.store = store;
    }

    Game get(long id) throws SQLException {
        return store.first(GAME, GAMES + " WHERE g.id = ?", id);
    }

    /** Those that go on first, then the latest ones. */
    List<Game> of(UUID player) throws SQLException {
        return store.list(GAME, GAMES + " WHERE g.white = ? OR g.black = ? ORDER BY g.state IN ('INVITED', 'PLAYING') DESC, g.updated_at DESC", player, player);
    }

    int countActive(UUID player) throws SQLException {
        return store.first(row -> row.getInt(1), "SELECT COUNT(*) FROM chess WHERE (white = ? OR black = ?) AND state IN ('INVITED', 'PLAYING')", player, player);
    }

    long add(UUID white, UUID black, int level, UUID inviter, State state) throws SQLException {
        store.update("INSERT INTO chess (white, black, level, inviter, moves, state, updated_at) VALUES (?, ?, ?, ?, '', ?, ?)", white, black, level, inviter,
            state.name(), System.currentTimeMillis());
        long id = store.lastId();
        store.update("DELETE FROM chess WHERE state NOT IN ('INVITED', 'PLAYING') AND inviter = ? AND id <= (SELECT id FROM chess WHERE inviter = ?"
            + " AND state NOT IN ('INVITED', 'PLAYING') ORDER BY id DESC LIMIT 1 OFFSET ?)", inviter, inviter, KEPT);
        return id;
    }

    void update(long id, String moves, State state, UUID offer) throws SQLException {
        store.update("UPDATE chess SET moves = ?, state = ?, offer = ?, updated_at = ? WHERE id = ?", moves, state.name(), offer, System.currentTimeMillis(), id);
    }

    void delete(long id) throws SQLException {
        store.update("DELETE FROM chess WHERE id = ?", id);
    }
}
