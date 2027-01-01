package me.tedecti.phone;

import java.io.File;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Contacts, chats and messages in plugins/BreadlandPlugin/phone.db.
 *
 * <p>All SQL runs one by one on a thread of its own, see {@link #run}: the methods below must only be called
 * from there. Each call is one transaction. Methods that act for a player check that the player is allowed to.</p>
 */
public class PhoneStore {
    public record Person(UUID id, String name) {}

    /** @param other the second player of a direct chat, null in a group; title is their name then */
    public record Chat(long id, boolean group, String title, UUID owner, UUID other) {}

    public record Summary(Chat chat, String lastSender, String lastText, long lastAt, int unread, boolean pinned) {}

    /**
     * @param sender null for notes like "Steve вышел"
     * @param image  id of a photo in PhoneMediaStore, 0 if there is none
     * @param post   a post or a video sent here, null if there is none
     * @param secret the text locked by the mod of the sender, null if it is not; then the text is empty
     * @param voice  a voice message, null if it is not one
     */
    public record Message(long id, UUID sender, String senderName, String text, long at, long image, SharedPost post, byte[] secret, PhonePage.Voice voice) {}

    /** @param author null if the post is deleted or the reader may not see it */
    public record SharedPost(long id, UUID author, String authorName, String text, boolean video) {}

    /** WAIT: the chat is only a request yet, and there are enough messages in it. TEXT_ONLY: no pictures in a request. KEY: the text must be locked, and with the present keys. */
    public enum Status { OK, NOT_FOUND, ALREADY, FULL, BLOCKED, BLOCKED_BY_YOU, WAIT, TEXT_ONLY, KEY, TOO_MANY }

    /**
     * @param unread   how many unread messages each recipient has now; those who have blocked the sender are left out
     * @param requests those of them who have not accepted this chat yet
     * @param first    this is the first message of the request
     */
    public record Sent(Status status, Chat chat, Map<UUID, Integer> unread, Set<UUID> requests, boolean first) {
        static Sent failed(Status status) {
            return new Sent(status, null, Map.of(), Set.of(), false);
        }
    }

    @FunctionalInterface
    public interface Query<T> {
        T run(PhoneStore store) throws SQLException;
    }

    private static final String[] SCHEMA = {
        "CREATE TABLE IF NOT EXISTS players (id TEXT PRIMARY KEY, name TEXT NOT NULL COLLATE NOCASE, seen_at INTEGER NOT NULL)",
        "CREATE INDEX IF NOT EXISTS players_name ON players (name)",
        "CREATE TABLE IF NOT EXISTS contacts (owner TEXT NOT NULL, contact TEXT NOT NULL, PRIMARY KEY (owner, contact)) WITHOUT ROWID",
        "CREATE TABLE IF NOT EXISTS blocks (owner TEXT NOT NULL, blocked TEXT NOT NULL, PRIMARY KEY (owner, blocked)) WITHOUT ROWID",
        // direct_key: both ids of a direct chat in order, so that two players never get two chats
        "CREATE TABLE IF NOT EXISTS chats (id INTEGER PRIMARY KEY AUTOINCREMENT, title TEXT, owner TEXT, direct_key TEXT UNIQUE)",
        // since_id: a new member of a group does not see what was written before; read_id: the last message read
        "CREATE TABLE IF NOT EXISTS members (chat INTEGER NOT NULL REFERENCES chats (id) ON DELETE CASCADE, player TEXT NOT NULL,"
            + " since_id INTEGER NOT NULL, read_id INTEGER NOT NULL, PRIMARY KEY (chat, player)) WITHOUT ROWID",
        "CREATE INDEX IF NOT EXISTS members_player ON members (player)",
        "CREATE TABLE IF NOT EXISTS messages (id INTEGER PRIMARY KEY AUTOINCREMENT, chat INTEGER NOT NULL REFERENCES chats (id) ON DELETE CASCADE,"
            + " sender TEXT, text TEXT NOT NULL, sent_at INTEGER NOT NULL)",
        "CREATE INDEX IF NOT EXISTS messages_chat ON messages (chat, id)",
    };

    /** Changes since the first version, in order. PRAGMA user_version remembers how many versions the file has gone through. */
    private static final String[][] UPGRADES = {
        {},
        {
            // Pictures never change, so one is shared by a gallery, chats, posts and maps
            "CREATE TABLE images (id INTEGER PRIMARY KEY AUTOINCREMENT, data BLOB NOT NULL)",
            "ALTER TABLE messages ADD COLUMN image INTEGER",
            "CREATE INDEX messages_image ON messages (image) WHERE image IS NOT NULL",
            "CREATE TABLE photos (id INTEGER PRIMARY KEY AUTOINCREMENT, owner TEXT NOT NULL, image INTEGER NOT NULL, taken_at INTEGER NOT NULL)",
            "CREATE INDEX photos_owner ON photos (owner, id)",
            "CREATE INDEX photos_image ON photos (image)",
            "CREATE TABLE prints (map INTEGER PRIMARY KEY, image INTEGER NOT NULL)",
            "CREATE TABLE posts (id INTEGER PRIMARY KEY AUTOINCREMENT, author TEXT NOT NULL, text TEXT NOT NULL, image INTEGER, posted_at INTEGER NOT NULL)",
            "CREATE TABLE likes (post INTEGER NOT NULL REFERENCES posts (id) ON DELETE CASCADE, player TEXT NOT NULL, PRIMARY KEY (post, player)) WITHOUT ROWID",
            "CREATE TABLE comments (id INTEGER PRIMARY KEY AUTOINCREMENT, post INTEGER NOT NULL REFERENCES posts (id) ON DELETE CASCADE,"
                + " author TEXT NOT NULL, text TEXT NOT NULL, posted_at INTEGER NOT NULL)",
            "CREATE INDEX comments_post ON comments (post, id)",
        },
        {
            "CREATE TABLE calls (id INTEGER PRIMARY KEY AUTOINCREMENT, owner TEXT NOT NULL, peer TEXT, title TEXT NOT NULL, chat INTEGER NOT NULL,"
                + " kind TEXT NOT NULL, seconds INTEGER NOT NULL, called_at INTEGER NOT NULL)",
            "CREATE INDEX calls_owner ON calls (owner, id)",
        },
        {
            // Which posts a player has seen in the feed: they go down in it
            "CREATE TABLE views (player TEXT NOT NULL, post INTEGER NOT NULL REFERENCES posts (id) ON DELETE CASCADE, seen_at INTEGER NOT NULL,"
                + " PRIMARY KEY (player, post)) WITHOUT ROWID",
            "CREATE INDEX views_post ON views (post)",
            "CREATE INDEX posts_posted ON posts (posted_at)",
            "CREATE INDEX likes_player ON likes (player)",
            "CREATE INDEX comments_author ON comments (author)",
        },
        {
            // The sound is in files, see PhoneMusicStore. The uploads are kept apart: a deleted track still counts for its day
            "CREATE TABLE tracks (id INTEGER PRIMARY KEY AUTOINCREMENT, owner TEXT NOT NULL, title TEXT NOT NULL, seconds INTEGER NOT NULL, added_at INTEGER NOT NULL)",
            "CREATE INDEX tracks_owner ON tracks (owner, id)",
            "CREATE TABLE uploads (id INTEGER PRIMARY KEY AUTOINCREMENT, owner TEXT NOT NULL, uploaded_at INTEGER NOT NULL)",
            "CREATE INDEX uploads_owner ON uploads (owner, uploaded_at)",
        },
        {
            // What others are told about reading. Apart from read_id: someone in GodVanish reads without being noticed
            "ALTER TABLE members ADD COLUMN seen_id INTEGER NOT NULL DEFAULT 0",
            "ALTER TABLE members ADD COLUMN seen_at INTEGER NOT NULL DEFAULT 0",
            "UPDATE members SET seen_id = read_id",
        },
        {
            // A video is a post of its own feed, with the same likes and comments. The files are apart, see PhoneClipStore
            "CREATE TABLE clips (id INTEGER PRIMARY KEY, size INTEGER NOT NULL, millis INTEGER NOT NULL, width INTEGER NOT NULL, height INTEGER NOT NULL)",
            "ALTER TABLE posts ADD COLUMN clip INTEGER",
            "CREATE INDEX posts_clip ON posts (clip) WHERE clip IS NOT NULL",
            // Apart from the clips: a deleted one still counts for its day
            "CREATE TABLE clip_uploads (id INTEGER PRIMARY KEY AUTOINCREMENT, owner TEXT NOT NULL, uploaded_at INTEGER NOT NULL)",
            "CREATE INDEX clip_uploads_owner ON clip_uploads (owner, uploaded_at)",
        },
        {
            "CREATE TABLE reports (id INTEGER PRIMARY KEY AUTOINCREMENT, author TEXT NOT NULL, category TEXT NOT NULL, target TEXT NOT NULL, text TEXT NOT NULL,"
                + " happened TEXT NOT NULL, place TEXT NOT NULL, links TEXT NOT NULL, status TEXT NOT NULL, reply TEXT NOT NULL, handler TEXT, created_at INTEGER NOT NULL)",
            "CREATE INDEX reports_author ON reports (author, id)",
            "CREATE INDEX reports_status ON reports (status, id)",
            // Evidence stays when the photo is deleted from the gallery
            "CREATE TABLE report_images (report INTEGER NOT NULL REFERENCES reports (id) ON DELETE CASCADE, image INTEGER NOT NULL, PRIMARY KEY (report, image))",
            "CREATE INDEX report_images_image ON report_images (image)",
        },
        {
            // A chat with a stranger is a request until it is accepted. Everything from before is accepted
            "ALTER TABLE members ADD COLUMN accepted INTEGER NOT NULL DEFAULT 1",
            "ALTER TABLE members ADD COLUMN pinned_at INTEGER NOT NULL DEFAULT 0",
            // A post or a video sent to a chat. It may be deleted later, the message stays
            "ALTER TABLE messages ADD COLUMN post INTEGER",
            // Of the blog, see PhoneFeed: 0 posts, 1 trade, 2 work
            "ALTER TABLE posts ADD COLUMN category INTEGER NOT NULL DEFAULT 0",
            "CREATE TABLE notes (id INTEGER PRIMARY KEY AUTOINCREMENT, owner TEXT NOT NULL, text TEXT NOT NULL, updated_at INTEGER NOT NULL, pinned INTEGER NOT NULL DEFAULT 0)",
            "CREATE INDEX notes_owner ON notes (owner)",
            // Moves are kept, the position is made of them. One of the players is null in a game with the bot
            "CREATE TABLE chess (id INTEGER PRIMARY KEY AUTOINCREMENT, white TEXT, black TEXT, level INTEGER NOT NULL, inviter TEXT NOT NULL, moves TEXT NOT NULL,"
                + " state TEXT NOT NULL, offer TEXT, updated_at INTEGER NOT NULL)",
            "CREATE INDEX chess_white ON chess (white)",
            "CREATE INDEX chess_black ON chess (black)",
        },
        {
            // The kinds are those of PhoneReactionStore
            "CREATE TABLE reactions (message INTEGER NOT NULL REFERENCES messages (id) ON DELETE CASCADE, player TEXT NOT NULL, kind INTEGER NOT NULL,"
                + " PRIMARY KEY (message, player)) WITHOUT ROWID",
            "CREATE TABLE comment_likes (comment INTEGER NOT NULL REFERENCES comments (id) ON DELETE CASCADE, player TEXT NOT NULL, PRIMARY KEY (comment, player)) WITHOUT ROWID",
        },
        {
            // Texts that the server cannot read, and the open keys they are locked with. See PhoneSecrets
            "CREATE TABLE chat_keys (player TEXT PRIMARY KEY, key BLOB NOT NULL, changed_at INTEGER NOT NULL) WITHOUT ROWID",
            "ALTER TABLE messages ADD COLUMN secret BLOB",
        },
        {
            // The sound is in files, see PhoneVoiceStore. A message whose file is gone keeps its number
            "CREATE TABLE voices (id INTEGER PRIMARY KEY, owner TEXT NOT NULL, size INTEGER NOT NULL, sent_at INTEGER NOT NULL)",
            "CREATE INDEX voices_owner ON voices (owner, sent_at)",
            "CREATE INDEX voices_sent ON voices (sent_at)",
            "ALTER TABLE messages ADD COLUMN voice INTEGER",
            "CREATE INDEX messages_voice ON messages (voice) WHERE voice IS NOT NULL",
        },
        {
            // Who has invited to a group, and who did not want it: they are not invited by the same player again for a while
            "ALTER TABLE members ADD COLUMN inviter TEXT",
            "CREATE INDEX members_inviter ON members (inviter) WHERE inviter IS NOT NULL",
            "CREATE INDEX chats_owner ON chats (owner) WHERE owner IS NOT NULL",
            "CREATE TABLE refusals (player TEXT NOT NULL, inviter TEXT NOT NULL, refused_at INTEGER NOT NULL, PRIMARY KEY (player, inviter)) WITHOUT ROWID",
        },
    };

    private static final int KEPT_CALLS = 100;
    /** Unanswered calls of the same player in this time are one line of the history. */
    private static final long SAME_CALL = 10 * 60_000;
    static final int MAX_OWN_GROUPS = 20, MAX_INVITED = 20;
    /** How long an invitation that was turned down is not repeated. */
    private static final long REFUSED = 7 * 24 * 3_600_000L;
    /** Nobody looks at a larger number, and counting takes time. */
    static final int MAX_UNREAD = 999;
    private static final String IS_UNREAD = "m.id > me.read_id AND m.sender IS NOT NULL AND m.sender <> me.player"
        + " AND NOT EXISTS (SELECT 1 FROM blocks b WHERE b.owner = me.player AND b.blocked = m.sender)";

    private final Logger logger;
    private final ExecutorService executor;
    private final PhoneMediaStore media = new PhoneMediaStore(this);
    private final PhoneMusicStore music;
    private final PhoneClipStore clips;
    private final PhoneVoiceStore voices;
    private final PhoneReportStore reports = new PhoneReportStore(this);
    private final PhoneNoteStore notes = new PhoneNoteStore(this);
    private final PhoneReactionStore reactions = new PhoneReactionStore(this);
    private final PhoneChessStore chess = new PhoneChessStore(this);
    private Connection connection;
    /** Null in tests. */
    private PhoneStats stats;

    public PhoneStore(File file, Logger logger) {
        this.logger = logger;
        this.music = new PhoneMusicStore(this, new File(file.getParentFile(), "music"));
        this.clips = new PhoneClipStore(this, new File(file.getParentFile(), "video"));
        this.voices = new PhoneVoiceStore(this, new File(file.getParentFile(), "voice"));
        this.executor = Executors.newSingleThreadExecutor(runnable -> new Thread(runnable, "breadland-phone-db"));
        try {
            file.getParentFile().mkdirs();
            connection = DriverManager.getConnection("jdbc:sqlite:" + file.getAbsolutePath());
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA journal_mode = WAL");
                // Does not wait for the disk after every message. A crash of the server loses nothing; if the power goes out,
                // the last messages may be lost, but the file stays whole
                statement.execute("PRAGMA synchronous = NORMAL");
                statement.execute("PRAGMA foreign_keys = ON");
                for (String sql : SCHEMA) {
                    statement.execute(sql);
                }
            }
            connection.setAutoCommit(false);
            upgrade();
        } catch (SQLException e) {
            logger.log(Level.SEVERE, "Could not open " + file + ", chats and contacts on phones will not work", e);
            closeConnection();
        }
    }

    void setStats(PhoneStats stats) {
        this.stats = stats;
    }

    private void upgrade() throws SQLException {
        int version = first(row -> row.getInt(1), "PRAGMA user_version");
        for (int next = version; next < UPGRADES.length; next++) {
            for (String sql : UPGRADES[next]) {
                update(sql);
            }
        }
        update("PRAGMA user_version = " + Math.max(version, UPGRADES.length));
        connection.commit();
    }

    /** Photos and the blog, in the same file. */
    public PhoneMediaStore media() {
        return media;
    }

    PhoneMusicStore music() {
        return music;
    }

    PhoneVoiceStore voices() {
        return voices;
    }

    PhoneClipStore clips() {
        return clips;
    }

    PhoneReportStore reports() {
        return reports;
    }

    PhoneReactionStore reactions() {
        return reactions;
    }

    PhoneNoteStore notes() {
        return notes;
    }

    PhoneChessStore chess() {
        return chess;
    }

    public boolean isOpen() {
        return connection != null;
    }

    public <T> void run(Query<T> query, Consumer<T> onDone) {
        run(query, onDone, () -> { });
    }

    /**
     * Runs a query on the database thread. onDone gets the result there, or onFail is called if the query fails. Whatever goes
     * wrong, an Error too, nothing of the query stays: the next one must not save the half of it.
     */
    public <T> void run(Query<T> query, Consumer<T> onDone, Runnable onFail) {
        if (!isOpen()) {
            onFail.run();
            return;
        }
        long asked = System.nanoTime();
        try {
            executor.execute(() -> {
                if (stats != null) stats.add(PhoneStats.WAITING, asked);
                long from = System.nanoTime();
                T result;
                try {
                    result = query.run(this);
                    connection.commit();
                } catch (Throwable e) {
                    logger.log(Level.SEVERE, "A phone database query failed", e);
                    try {
                        connection.rollback();
                    } catch (SQLException rollback) {
                        logger.log(Level.SEVERE, "Could not roll it back", rollback);
                    }
                    onFail.run();
                    return;
                }
                if (stats != null) stats.add(PhoneStats.QUERY, from);
                onDone.accept(result);
            });
        } catch (RejectedExecutionException ignored) {
            // The server is stopping
        }
    }

    /** Finishes the queries already asked for, then closes the file. */
    public void close() {
        executor.shutdown();
        try {
            if (!executor.awaitTermination(10, TimeUnit.SECONDS)) {
                logger.warning("The phone database is still busy, closing it anyway");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
        closeConnection();
    }

    private void closeConnection() {
        if (connection == null) return;
        try {
            connection.close();
        } catch (SQLException e) {
            logger.log(Level.WARNING, "Could not close the phone database", e);
        }
        connection = null;
    }

    // --- Players ---

    public void savePlayer(UUID id, String name) throws SQLException {
        update("INSERT INTO players VALUES (?, ?, ?) ON CONFLICT (id) DO UPDATE SET name = excluded.name, seen_at = excluded.seen_at",
            id, name, System.currentTimeMillis());
    }

    /** If a name has passed from one player to another, the one who was here last has it. */
    public Person findPlayer(String name) throws SQLException {
        return first(PERSON, "SELECT id, name FROM players WHERE name = ? ORDER BY seen_at DESC LIMIT 1", name);
    }

    public Person getPlayer(UUID id) throws SQLException {
        return first(PERSON, "SELECT id, name FROM players WHERE id = ?", id);
    }

    // --- Open keys for chats ---

    /** @return null if the player has not been here with a mod that can lock messages */
    public byte[] getKey(UUID player) throws SQLException {
        return player == null ? null : first(row -> row.getBytes(1), "SELECT key FROM chat_keys WHERE player = ?", player);
    }

    /** @return whether it is another key now */
    public boolean setKey(UUID player, byte[] key, boolean replace) throws SQLException {
        long now = System.currentTimeMillis();
        if (update("INSERT OR IGNORE INTO chat_keys VALUES (?, ?, ?)", player, key, now) > 0) return true;
        return replace && update("UPDATE chat_keys SET key = ?, changed_at = ? WHERE player = ? AND key <> ?", key, now, player, key) > 0;
    }

    // --- Contacts and blocks ---

    public List<Person> getContacts(UUID owner) throws SQLException {
        return list(PERSON, "SELECT p.id, p.name FROM contacts c JOIN players p ON p.id = c.contact WHERE c.owner = ? ORDER BY p.name", owner);
    }

    public boolean isContact(UUID owner, UUID other) throws SQLException {
        return exists("SELECT 1 FROM contacts WHERE owner = ? AND contact = ?", owner, other);
    }

    public Status addContact(UUID owner, UUID other) throws SQLException {
        if (owner.equals(other) || getPlayer(other) == null) return Status.NOT_FOUND;
        if (update("INSERT OR IGNORE INTO contacts VALUES (?, ?)", owner, other) == 0) return Status.ALREADY;
        // What this person has written already is not a request any more
        update("UPDATE members SET accepted = 1 WHERE player = ? AND chat = (SELECT id FROM chats WHERE direct_key = ?)", owner, directKey(owner, other));
        return Status.OK;
    }

    public void removeContact(UUID owner, UUID other) throws SQLException {
        update("DELETE FROM contacts WHERE owner = ? AND contact = ?", owner, other);
    }

    public boolean isBlocked(UUID owner, UUID other) throws SQLException {
        return exists("SELECT 1 FROM blocks WHERE owner = ? AND blocked = ?", owner, other);
    }

    public void setBlocked(UUID owner, UUID other, boolean blocked) throws SQLException {
        if (!blocked) update("DELETE FROM blocks WHERE owner = ? AND blocked = ?", owner, other);
        else if (!owner.equals(other) && getPlayer(other) != null) update("INSERT OR IGNORE INTO blocks VALUES (?, ?)", owner, other);
    }

    // --- Chats ---

    /** The chat of two players, created on first use. */
    public Chat openDirectChat(UUID player, UUID other) throws SQLException {
        if (player.equals(other) || getPlayer(other) == null) return null;
        String key = directKey(player, other);
        if (update("INSERT OR IGNORE INTO chats (direct_key) VALUES (?)", key) > 0) {
            long id = lastId();
            addMember(id, player, 0, true);
            addMember(id, other, 0, false);
        }
        return getChat(player, first(row -> row.getLong(1), "SELECT id FROM chats WHERE direct_key = ?", key));
    }

    private static String directKey(UUID player, UUID other) {
        return player.compareTo(other) < 0 ? player + ":" + other : other + ":" + player;
    }

    // --- Requests and pins ---

    public boolean isAccepted(UUID player, long chat) throws SQLException {
        return exists("SELECT 1 FROM members WHERE chat = ? AND player = ? AND accepted = 1", chat, player);
    }

    public void accept(UUID player, long chat) throws SQLException {
        update("UPDATE members SET accepted = 1 WHERE chat = ? AND player = ?", chat, player);
    }

    /** The request goes away. The sender is not told, and what they have written still counts for the limit. */
    public void decline(UUID player, long chatId) throws SQLException {
        Chat chat = getChat(player, chatId);
        if (chat == null || isAccepted(player, chatId)) return;
        if (chat.group()) removeFromGroup(player, chatId, player);
        else update("UPDATE members SET since_id = (SELECT COALESCE(MAX(id), 0) FROM messages WHERE chat = ?), read_id = (SELECT COALESCE(MAX(id), 0) FROM messages WHERE chat = ?)"
            + " WHERE chat = ? AND player = ?", chatId, chatId, chatId, player);
    }

    public int countRequests(UUID player) throws SQLException {
        return first(row -> row.getInt(1), "SELECT COUNT(*) FROM members me WHERE me.player = ? AND me.accepted = 0"
            + " AND EXISTS (SELECT 1 FROM messages m WHERE m.chat = me.chat AND m.id > me.since_id)", player);
    }

    /** Puts the chat on top of the list or lets it go. @return FULL if there are too many on top */
    public Status togglePin(UUID player, long chat, int max) throws SQLException {
        if (update("UPDATE members SET pinned_at = 0 WHERE chat = ? AND player = ? AND pinned_at > 0", chat, player) > 0) return Status.OK;
        if (first(row -> row.getInt(1), "SELECT COUNT(*) FROM members WHERE player = ? AND pinned_at > 0", player) >= max) return Status.FULL;
        return update("UPDATE members SET pinned_at = ? WHERE chat = ? AND player = ? AND accepted = 1", System.currentTimeMillis(), chat, player) > 0 ? Status.OK : Status.NOT_FOUND;
    }

    /** @return null if there is no such chat or the player is not in it */
    public Chat getChat(UUID player, long id) throws SQLException {
        return first(PhoneStore::chat, CHAT_SELECT + " WHERE me.player = ? AND c.id = ?", player, id);
    }

    private static final String CHAT_COLUMNS = "c.id AS chat_id, c.direct_key IS NULL AS is_group, COALESCE(c.title, p.name, '?') AS chat_title, c.owner AS chat_owner, o.player AS other";
    private static final String CHAT_JOINS = " FROM members me JOIN chats c ON c.id = me.chat"
        + " LEFT JOIN members o ON c.direct_key IS NOT NULL AND o.chat = c.id AND o.player <> me.player"
        + " LEFT JOIN players p ON p.id = o.player";
    private static final String CHAT_SELECT = "SELECT " + CHAT_COLUMNS + CHAT_JOINS;

    private static Chat chat(ResultSet row) throws SQLException {
        return new Chat(row.getLong("chat_id"), row.getBoolean("is_group"), row.getString("chat_title"),
            uuid(row.getString("chat_owner")), uuid(row.getString("other")));
    }

    /** Chats with messages, the latest first. @param byPin those held at the top go first */
    public List<Summary> getChats(UUID player, boolean onlyUnread, boolean byPin, int limit, int offset) throws SQLException {
        return chats(player, true, onlyUnread, byPin, limit, offset);
    }

    /** Chats of strangers that have not been accepted. */
    public List<Summary> getRequests(UUID player, int limit, int offset) throws SQLException {
        return chats(player, false, false, false, limit, offset);
    }

    private List<Summary> chats(UUID player, boolean accepted, boolean onlyUnread, boolean byPin, int limit, int offset) throws SQLException {
        String unread = "(SELECT COUNT(*) FROM messages m WHERE m.chat = c.id AND " + IS_UNREAD + ")";
        return list(row -> new Summary(chat(row), row.getString("sender_name"), row.getString("text"), row.getLong("sent_at"), row.getInt("unread"), row.getLong("pinned_at") > 0),
            "SELECT " + CHAT_COLUMNS + ", s.name AS sender_name, CASE WHEN l.voice IS NOT NULL THEN 'Голосовое сообщение' WHEN l.secret IS NOT NULL THEN 'Зашифровано' WHEN l.post IS NOT NULL AND l.text = '' THEN CASE WHEN EXISTS (SELECT 1 FROM posts s2 WHERE s2.id = l.post AND s2.clip IS NOT NULL) THEN 'TikTok' ELSE 'Запись из блога' END WHEN l.image IS NOT NULL AND l.text = '' THEN 'Фото' ELSE l.text END AS text, l.sent_at, me.pinned_at, " + unread + " AS unread" + CHAT_JOINS
                + " JOIN messages l ON l.id = (SELECT MAX(id) FROM messages WHERE chat = c.id AND id > me.since_id)"
                + " LEFT JOIN players s ON s.id = l.sender"
                + " WHERE me.player = ? AND me.accepted = " + (accepted ? 1 : 0) + (onlyUnread ? " AND " + unread + " > 0" : "")
                + " ORDER BY " + (byPin ? "me.pinned_at > 0 DESC, " : "") + "l.id DESC LIMIT ? OFFSET ?", player, limit, offset);
    }

    /** The last messages the player can see, from old to new. */
    public List<Message> getMessages(UUID player, long chat, int limit) throws SQLException {
        return list(row -> new Message(row.getLong("id"), uuid(row.getString("sender")), row.getString("name"), row.getString("text"), row.getLong("sent_at"), row.getLong("image"),
                row.getLong("post") == 0 ? null : new SharedPost(row.getLong("post"), uuid(row.getString("author")), row.getString("author_name"), row.getString("post_text"), row.getLong("clip") != 0), row.getBytes("secret"),
                row.getLong("voice") == 0 ? null : new PhonePage.Voice(row.getLong("voice"), row.getInt("voice_size"))),
            "SELECT m.id, m.sender, p.name, m.text, m.sent_at, m.image, m.post, m.secret, m.voice, v.size AS voice_size, s.author, a.name AS author_name, s.text AS post_text, s.clip"
                + " FROM messages m JOIN members me ON me.chat = m.chat AND me.player = ? LEFT JOIN voices v ON v.id = m.voice LEFT JOIN posts s ON s.id = m.post"
                + " AND NOT EXISTS (SELECT 1 FROM blocks b WHERE b.owner = me.player AND b.blocked = s.author OR b.owner = s.author AND b.blocked = me.player)"
                + " LEFT JOIN players a ON a.id = s.author LEFT JOIN players p ON p.id = m.sender WHERE m.chat = ? AND m.id > me.since_id ORDER BY m.id DESC LIMIT ?",
            player, chat, limit).reversed();
    }

    public void markRead(UUID player, long chat) throws SQLException {
        update("UPDATE members SET read_id = COALESCE((SELECT MAX(id) FROM messages WHERE chat = ?), read_id) WHERE chat = ? AND player = ?", chat, chat, player);
    }

    /**
     * Tells the others that the messages have been read. The time changes only if there was something of theirs to read.
     *
     * @return whether anything has changed for them
     */
    public boolean markSeen(UUID player, long chat) throws SQLException {
        return update("UPDATE members SET seen_id = read_id, seen_at = ? WHERE chat = ? AND player = ? AND EXISTS"
            + " (SELECT 1 FROM messages m WHERE m.chat = members.chat AND m.id > members.seen_id AND m.id <= members.read_id AND m.sender <> members.player)",
            System.currentTimeMillis(), chat, player) > 0;
    }

    /** How far one of the others has read. @param sinceId nothing up to it is seen by them at all. @param at when, 0 if it is not known */
    public record Seen(long sinceId, long messageId, long at) {
        public boolean has(long message) {
            return message > sinceId && message <= messageId;
        }
    }

    public List<Seen> getSeen(UUID player, long chat) throws SQLException {
        return list(row -> new Seen(row.getLong("since_id"), row.getLong("seen_id"), row.getLong("seen_at")),
            "SELECT since_id, seen_id, seen_at FROM members WHERE chat = ? AND player <> ?", chat, player);
    }

    public int countUnread(UUID player) throws SQLException {
        return first(row -> row.getInt(1), "SELECT COUNT(*) FROM (SELECT 1 FROM members me JOIN messages m ON m.chat = me.chat WHERE me.player = ? AND me.accepted = 1 AND "
            + IS_UNREAD + " LIMIT " + MAX_UNREAD + ")", player);
    }

    /**
     * @param image        a photo to send, 0 if there is none
     * @param post         a post to send, 0 if there is none
     * @param requestLimit how many messages may be written to someone who has not accepted the chat
     */
    public Sent send(UUID sender, long chatId, String text, long image, long post, int requestLimit) throws SQLException {
        return send(sender, chatId, text, null, null, image, post, requestLimit);
    }

    /** @param secret made by the mod of the sender. The server only looks whether the receiver will be able to open it */
    public Sent sendSecret(UUID sender, long chatId, byte[] secret, int requestLimit) throws SQLException {
        return send(sender, chatId, "", secret, null, 0, 0, requestLimit);
    }

    /**
     * @param file as the mod has made it: locked like a text if both of the two have keys, open otherwise
     * @param maxOwn and maxAll how many bytes of voices are kept, of this player and of everybody
     */
    public Sent sendVoice(UUID sender, long chatId, byte[] file, int requestLimit, long maxOwn, long maxAll) throws SQLException {
        Sent sent = send(sender, chatId, "", null, file, 0, 0, requestLimit);
        if (sent.status() == Status.OK) voices.trim(sender, maxOwn, maxAll);
        return sent;
    }

    /** Who may know that this player types in the chat: those who have accepted it, if nobody has blocked the other. */
    public List<UUID> getTypingReaders(UUID player, long chat) throws SQLException {
        return list(row -> uuid(row.getString(1)), "SELECT o.player FROM members me JOIN members o ON o.chat = me.chat AND o.player <> me.player"
            + " WHERE me.chat = ? AND me.player = ? AND me.accepted = 1 AND o.accepted = 1"
            + " AND NOT EXISTS (SELECT 1 FROM blocks b WHERE b.owner = me.player AND b.blocked = o.player OR b.owner = o.player AND b.blocked = me.player)", chat, player);
    }

    private Sent send(UUID sender, long chatId, String text, byte[] secret, byte[] voice, long image, long post, int requestLimit) throws SQLException {
        Chat chat = getChat(sender, chatId);
        if (chat == null) return Sent.failed(Status.NOT_FOUND);
        byte[] own = chat.group() ? null : getKey(sender), other = chat.group() ? null : getKey(chat.other());
        // The lock of a voice is the same as of a text
        byte[] locked = voice != null && PhoneSecrets.isLocked(voice) ? voice : secret;
        if (locked != null ? !PhoneSecrets.isFor(locked, own, other) : (voice != null || !text.isEmpty()) && own != null && other != null) return Sent.failed(Status.KEY);
        if (voice != null && locked == null && voice[0] != PhoneVoiceStore.OPEN) return Sent.failed(Status.NOT_FOUND);
        if (!chat.group()) {
            if (isBlocked(sender, chat.other())) return Sent.failed(Status.BLOCKED_BY_YOU);
            if (isBlocked(chat.other(), sender)) return Sent.failed(Status.BLOCKED);
        }
        int before = 0;
        boolean asks = false;
        if (!chat.group() && !isAccepted(chat.other(), chatId)) {
            if (isContact(chat.other(), sender)) accept(chat.other(), chatId);
            else {
                asks = true;
                before = first(row -> row.getInt(1), "SELECT COUNT(*) FROM messages WHERE chat = ? AND sender = ?", chatId, sender);
                if (image != 0 || voice != null) return Sent.failed(Status.TEXT_ONLY);
                if (before >= requestLimit) return Sent.failed(Status.WAIT);
            }
        }

        long now = System.currentTimeMillis();
        update("INSERT INTO messages (chat, sender, text, sent_at, image, post, secret, voice) VALUES (?, ?, ?, ?, ?, ?, ?, ?)", chatId, sender, text, now,
            image == 0 ? null : image, post == 0 ? null : post, secret, voice == null ? null : voices.add(sender, voice, now));
        // Whoever answers agrees to talk
        accept(sender, chatId);
        markRead(sender, chatId);

        Map<UUID, Integer> unread = new LinkedHashMap<>();
        for (Person member : getMembers(chatId)) {
            if (!member.id().equals(sender) && !isBlocked(member.id(), sender)) unread.put(member.id(), countUnread(member.id()));
        }
        Set<UUID> requests = asks ? Set.of(chat.other())
            : new HashSet<>(list(row -> uuid(row.getString(1)), "SELECT player FROM members WHERE chat = ? AND accepted = 0", chatId));
        return new Sent(Status.OK, chat, unread, requests, asks && before == 0);
    }

    // --- Calls ---

    public enum CallKind { OUTGOING, INCOMING, MISSED, UNANSWERED }

    /** @param peer null for a call in a group */
    public record CallRecord(UUID peer, String title, long chat, CallKind kind, int seconds, long at) {}

    public void addCall(UUID owner, UUID peer, String title, long chat, CallKind kind, int seconds) throws SQLException {
        long now = System.currentTimeMillis();
        // Somebody who calls again and again must not push the rest out of the history
        if (kind == CallKind.MISSED || kind == CallKind.UNANSWERED) {
            update("DELETE FROM calls WHERE owner = ? AND peer IS ? AND chat = ? AND kind = ? AND called_at > ?", owner, peer, chat, kind.name(), now - SAME_CALL);
        }
        update("INSERT INTO calls (owner, peer, title, chat, kind, seconds, called_at) VALUES (?, ?, ?, ?, ?, ?, ?)",
            owner, peer, title, chat, kind.name(), seconds, now);
        update("DELETE FROM calls WHERE owner = ? AND id <= (SELECT id FROM calls WHERE owner = ? ORDER BY id DESC LIMIT 1 OFFSET ?)", owner, owner, KEPT_CALLS);
    }

    /** The latest first. */
    public List<CallRecord> getCalls(UUID owner, int limit, int offset) throws SQLException {
        return list(row -> new CallRecord(uuid(row.getString("peer")), row.getString("title"), row.getLong("chat"), CallKind.valueOf(row.getString("kind")),
                row.getInt("seconds"), row.getLong("called_at")),
            "SELECT * FROM calls WHERE owner = ? ORDER BY id DESC LIMIT ? OFFSET ?", owner, limit, offset);
    }

    // --- Groups ---

    /** @return null if the player has too many groups already */
    public Chat createGroup(UUID owner, String title) throws SQLException {
        if (first(row -> row.getInt(1), "SELECT COUNT(*) FROM chats WHERE owner = ?", owner) >= MAX_OWN_GROUPS) return null;
        update("INSERT INTO chats (title, owner) VALUES (?, ?)", title, owner);
        long id = lastId();
        addMember(id, owner, 0, true);
        note(id, "Группа создана");
        return getChat(owner, id);
    }

    public List<Person> getMembers(long chat) throws SQLException {
        return list(PERSON, "SELECT p.id, p.name FROM members m JOIN players p ON p.id = m.player WHERE m.chat = ? ORDER BY p.name", chat);
    }

    public Status addToGroup(UUID actor, long chatId, UUID target, int maxMembers) throws SQLException {
        Chat chat = getChat(actor, chatId);
        Person person = getPlayer(target);
        if (chat == null || !chat.group() || person == null) return Status.NOT_FOUND;
        if (isBlocked(target, actor)) return Status.BLOCKED;
        List<Person> members = getMembers(chatId);
        if (members.contains(person)) return Status.ALREADY;
        if (members.size() >= maxMembers) return Status.FULL;

        boolean known = isContact(target, actor);
        if (!known) {
            if (exists("SELECT 1 FROM refusals WHERE player = ? AND inviter = ? AND refused_at > ?", target, actor, System.currentTimeMillis() - REFUSED)) return Status.BLOCKED;
            if (first(row -> row.getInt(1), "SELECT COUNT(*) FROM members WHERE inviter = ? AND accepted = 0", actor) >= MAX_INVITED) return Status.TOO_MANY;
        } else update("DELETE FROM refusals WHERE player = ? AND inviter = ?", target, actor);
        addMember(chatId, target, first(row -> row.getLong(1), "SELECT COALESCE(MAX(id), 0) FROM messages WHERE chat = ?", chatId), known);
        update("UPDATE members SET inviter = ? WHERE chat = ? AND player = ?", actor, chatId, target);
        note(chatId, "В группе: " + person.name());
        return Status.OK;
    }

    /** Leaving by oneself, or being removed by the owner. A group without members is deleted. */
    public Status removeFromGroup(UUID actor, long chatId, UUID target) throws SQLException {
        Chat chat = getChat(actor, chatId);
        Person person = getPlayer(target);
        if (chat == null || !chat.group() || person == null) return Status.NOT_FOUND;
        if (!actor.equals(target) && !actor.equals(chat.owner())) return Status.NOT_FOUND;
        if (actor.equals(target)) update("INSERT OR REPLACE INTO refusals SELECT player, inviter, ? FROM members WHERE chat = ? AND player = ? AND accepted = 0 AND inviter IS NOT NULL",
            System.currentTimeMillis(), chatId, target);
        if (update("DELETE FROM members WHERE chat = ? AND player = ?", chatId, target) == 0) return Status.NOT_FOUND;

        List<Person> left = getMembers(chatId);
        if (left.isEmpty()) {
            List<Long> images = list(row -> row.getLong(1), "SELECT DISTINCT image FROM messages WHERE chat = ? AND image IS NOT NULL", chatId);
            voices.deleteOf(chatId);
            update("DELETE FROM chats WHERE id = ?", chatId);
            for (long image : images) media.deleteUnused(image);
            return Status.OK;
        }
        note(chatId, "Больше не в группе: " + person.name());
        if (target.equals(chat.owner())) {
            // Whoever has been in the group longest. Somebody who has not accepted it yet is the last choice
            update("UPDATE chats SET owner = (SELECT player FROM members WHERE chat = ? ORDER BY accepted DESC, since_id LIMIT 1) WHERE id = ?", chatId, chatId);
        }
        return Status.OK;
    }

    /** @param accepted false if a stranger has done it: then the chat waits among the requests */
    private void addMember(long chat, UUID player, long sinceId, boolean accepted) throws SQLException {
        update("INSERT INTO members (chat, player, since_id, read_id, seen_id, accepted) VALUES (?, ?, ?, ?, ?, ?)", chat, player, sinceId, sinceId, sinceId, accepted ? 1 : 0);
    }

    private void note(long chat, String text) throws SQLException {
        update("INSERT INTO messages (chat, sender, text, sent_at) VALUES (?, NULL, ?, ?)", chat, text, System.currentTimeMillis());
    }

    /** Ids of the given people; handy to filter one list by another. */
    public static Set<UUID> ids(List<Person> people) {
        Set<UUID> result = new HashSet<>();
        people.forEach(person -> result.add(person.id()));
        return result;
    }

    // --- JDBC ---

    @FunctionalInterface
    interface RowReader<T> {
        T read(ResultSet row) throws SQLException;
    }

    private static final RowReader<Person> PERSON = row -> new Person(uuid(row.getString("id")), row.getString("name"));

    static UUID uuid(String value) {
        return value == null ? null : UUID.fromString(value);
    }

    private PreparedStatement prepare(String sql, Object... values) throws SQLException {
        PreparedStatement statement = connection.prepareStatement(sql);
        for (int i = 0; i < values.length; i++) {
            statement.setObject(i + 1, values[i] instanceof UUID id ? id.toString() : values[i]);
        }
        return statement;
    }

    int update(String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = prepare(sql, values)) {
            return statement.executeUpdate();
        }
    }

    long lastId() throws SQLException {
        return first(row -> row.getLong(1), "SELECT last_insert_rowid()");
    }

    <T> List<T> list(RowReader<T> reader, String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = prepare(sql, values); ResultSet rows = statement.executeQuery()) {
            List<T> result = new ArrayList<>();
            while (rows.next()) {
                result.add(reader.read(rows));
            }
            return result;
        }
    }

    <T> T first(RowReader<T> reader, String sql, Object... values) throws SQLException {
        List<T> result = list(reader, sql, values);
        return result.isEmpty() ? null : result.getFirst();
    }

    boolean exists(String sql, Object... values) throws SQLException {
        return first(row -> true, sql, values) != null;
    }
}
