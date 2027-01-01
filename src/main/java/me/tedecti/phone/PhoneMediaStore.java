package me.tedecti.phone;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Graphics2D;
import java.awt.Image;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The part of the database with photos and the blog. Like PhoneStore, it must only be used inside PhoneStore#run.
 * A picture is kept once and deleted when nothing refers to it any more.
 */
public class PhoneMediaStore {
    public record Photo(long id, long image, long at) {}

    /** @param image 0 if the post is only text */
    /** The video of a post in the video app. @param size of the file in bytes */
    public record Clip(long id, int size, int millis) {}

    /** @param liked by the reader */
    public record Comment(long id, UUID author, String authorName, String text, long at, int likes, boolean liked) {}

    public record Post(long id, UUID author, String authorName, String text, long image, long at, int likes, boolean liked, int comments, Clip clip, int category) {}

    /** Photos taken before the client mod are 128 x 128 PNG files, the new ones are JPEG. */
    private static final int MAX_SIDE = 512;

    private final PhoneStore store;

    PhoneMediaStore(PhoneStore store) {
        this.store = store;
    }

    // --- Pictures ---

    /** @return the file of the picture, or null if there is no such picture */
    public byte[] getImage(long image) throws SQLException {
        return store.first(row -> row.getBytes(1), "SELECT data FROM images WHERE id = ?", image);
    }

    /** @return the colors of the picture brought to the given size, or null if there is no such picture */
    public int[] getPixels(long image, int size) throws SQLException {
        byte[] data = getImage(image);
        if (data == null) return null;
        try {
            BufferedImage picture = decode(data);
            // A map is square, and an upright photo is cut to its middle
            int side = Math.min(picture.getWidth(), picture.getHeight());
            picture = picture.getSubimage((picture.getWidth() - side) / 2, (picture.getHeight() - side) / 2, side, side);
            BufferedImage scaled = new BufferedImage(size, size, BufferedImage.TYPE_INT_RGB);
            Graphics2D graphics = scaled.createGraphics();
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            // In two steps, or thin lines get lost when the picture becomes much smaller
            Image source = picture.getWidth() > size ? picture.getScaledInstance(size, size, Image.SCALE_AREA_AVERAGING) : picture;
            graphics.drawImage(source, 0, 0, size, size, null);
            graphics.dispose();
            return scaled.getRGB(0, 0, size, size, null, 0, size);
        } catch (IOException e) {
            throw new SQLException("Picture " + image + " is damaged", e);
        }
    }

    /** The size is looked at before the picture is unpacked. */
    private static BufferedImage decode(byte[] data) throws IOException {
        try (ImageInputStream in = new MemoryCacheImageInputStream(new ByteArrayInputStream(data))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(in);
            if (!readers.hasNext()) throw new IOException("Not a picture");
            ImageReader reader = readers.next();
            try {
                reader.setInput(in, true, true);
                if (reader.getWidth(0) > MAX_SIDE || reader.getHeight(0) > MAX_SIDE) throw new IOException("Too big");
                return reader.read(0);
            } catch (RuntimeException e) {
                throw new IOException(e);
            } finally {
                reader.dispose();
            }
        }
    }

    /** A photo comes from a client, and other clients will get it: it is unpacked once to be sure that it can be. */
    static boolean isPicture(byte[] data) {
        try {
            return decode(data) != null;
        } catch (IOException e) {
            return false;
        }
    }

    private long addImage(byte[] file) throws SQLException {
        store.update("INSERT INTO images (data) VALUES (?)", file);
        return store.lastId();
    }

    void deleteUnused(long image) throws SQLException {
        store.update("DELETE FROM images WHERE id = ? AND NOT EXISTS (SELECT 1 FROM photos WHERE image = images.id)"
            + " AND NOT EXISTS (SELECT 1 FROM messages WHERE image = images.id) AND NOT EXISTS (SELECT 1 FROM posts WHERE image = images.id)"
            + " AND NOT EXISTS (SELECT 1 FROM prints WHERE image = images.id) AND NOT EXISTS (SELECT 1 FROM report_images WHERE image = images.id)", image);
    }

    // --- Gallery ---

    private static final PhoneStore.RowReader<Photo> PHOTO = row -> new Photo(row.getLong("id"), row.getLong("image"), row.getLong("taken_at"));

    public boolean isFull(UUID owner, int max) throws SQLException {
        return store.first(row -> row.getInt(1), "SELECT COUNT(*) FROM photos WHERE owner = ?", owner) >= max;
    }

    /** @return the id of the new photo, 0 if the gallery is full */
    public long addPhoto(UUID owner, byte[] file, int max) throws SQLException {
        return isFull(owner, max) ? 0 : addPhoto(owner, addImage(file));
    }

    private long addPhoto(UUID owner, long image) throws SQLException {
        store.update("INSERT INTO photos (owner, image, taken_at) VALUES (?, ?, ?)", owner, image, System.currentTimeMillis());
        return store.lastId();
    }

    /** The latest first. */
    public List<Photo> getPhotos(UUID owner, int limit, int offset) throws SQLException {
        return store.list(PHOTO, "SELECT id, image, taken_at FROM photos WHERE owner = ? ORDER BY id DESC LIMIT ? OFFSET ?", owner, limit, offset);
    }

    /** @return null if the player has no such photo */
    public Photo getPhoto(UUID owner, long id) throws SQLException {
        return store.first(PHOTO, "SELECT id, image, taken_at FROM photos WHERE owner = ? AND id = ?", owner, id);
    }

    /** @return the id of the next photo in the gallery, or null */
    public Long getNeighbour(UUID owner, long id, boolean newer) throws SQLException {
        return store.first(row -> row.getLong(1), newer ? "SELECT id FROM photos WHERE owner = ? AND id > ? ORDER BY id LIMIT 1"
            : "SELECT id FROM photos WHERE owner = ? AND id < ? ORDER BY id DESC LIMIT 1", owner, id);
    }

    public void deletePhoto(UUID owner, long id) throws SQLException {
        Photo photo = getPhoto(owner, id);
        if (photo == null) return;
        store.update("DELETE FROM photos WHERE id = ?", id);
        deleteUnused(photo.image());
    }

    /** @return the photo from a message the player can see, 0 if there is none */
    public long getMessageImage(UUID player, long chat, long message) throws SQLException {
        Long image = store.first(row -> row.getLong(1), "SELECT m.image FROM messages m JOIN members me ON me.chat = m.chat AND me.player = ?"
            + " WHERE m.chat = ? AND m.id = ? AND m.id > me.since_id AND m.image IS NOT NULL", player, chat, message);
        return image == null ? 0 : image;
    }

    public PhoneStore.Status saveMessageImage(UUID player, long chat, long message, int max) throws SQLException {
        long image = getMessageImage(player, chat, message);
        if (image == 0) return PhoneStore.Status.NOT_FOUND;
        if (store.exists("SELECT 1 FROM photos WHERE owner = ? AND image = ?", player, image)) return PhoneStore.Status.ALREADY;
        if (isFull(player, max)) return PhoneStore.Status.FULL;
        addPhoto(player, image);
        return PhoneStore.Status.OK;
    }

    // --- Printed maps ---

    /** @return null if the map is not a printed photo */
    public int[] getPrint(int map, int size) throws SQLException {
        Long image = store.first(row -> row.getLong(1), "SELECT image FROM prints WHERE map = ?", map);
        return image == null ? null : getPixels(image, size);
    }

    // --- Blog ---

    /** Posts by those the reader has blocked, or who have blocked the reader, are not shown. The first parameter is the reader. */
    private static final String POSTS = "SELECT p.id, p.author, a.name, p.text, p.image, p.posted_at,"
        + " (SELECT COUNT(*) FROM likes WHERE post = p.id) AS likes, EXISTS (SELECT 1 FROM likes WHERE post = p.id AND player = r.id) AS liked,"
        + " (SELECT COUNT(*) FROM comments WHERE post = p.id) AS comments, k.id AS clip, k.size, k.millis, p.category"
        + " FROM (SELECT ? AS id) r JOIN posts p LEFT JOIN players a ON a.id = p.author LEFT JOIN clips k ON k.id = p.clip"
        + " WHERE NOT EXISTS (SELECT 1 FROM blocks b WHERE b.owner = r.id AND b.blocked = p.author OR b.owner = p.author AND b.blocked = r.id)";

    private static final PhoneStore.RowReader<Post> POST = row -> new Post(row.getLong("id"), PhoneStore.uuid(row.getString("author")), row.getString("name"),
        row.getString("text"), row.getLong("image"), row.getLong("posted_at"), row.getInt("likes"), row.getBoolean("liked"), row.getInt("comments"),
        row.getLong("clip") == 0 ? null : new Clip(row.getLong("clip"), row.getInt("size"), row.getInt("millis")), row.getInt("category"));

    public Post getPost(UUID reader, long id) throws SQLException {
        return store.first(POST, POSTS + " AND p.id = ?", reader, id);
    }

    /** Each part of the blog and the video app have a feed of their own. @param feed see PhoneFeed */
    private static String kind(int feed) {
        return feed == PhoneFeed.CLIPS ? " AND p.clip IS NOT NULL" : " AND p.clip IS NULL AND p.category = " + feed;
    }

    public boolean canSeeClip(UUID reader, long clip) throws SQLException {
        return store.first(POST, POSTS + " AND p.clip = ?", reader, clip) != null;
    }

    public long addClipPost(UUID author, String text, long clip) throws SQLException {
        store.update("INSERT INTO posts (author, text, clip, posted_at) VALUES (?, ?, ?, ?)", author, text, clip, System.currentTimeMillis());
        return store.lastId();
    }

    /** Posts since the given moment, the latest first. */
    public List<Post> getPostsSince(UUID reader, int feed, long since, int limit) throws SQLException {
        return store.list(POST, POSTS + kind(feed) + " AND p.posted_at >= ? ORDER BY p.id DESC LIMIT ?", reader, since, limit);
    }

    /** The latest first. */
    public List<Post> getPostsBefore(UUID reader, int feed, long id, int limit) throws SQLException {
        return store.list(POST, POSTS + kind(feed) + " AND p.id < ? ORDER BY p.id DESC LIMIT ?", reader, id, limit);
    }

    /** The oldest first. */
    public List<Post> getPostsAfter(UUID reader, int feed, long id, int limit) throws SQLException {
        return store.list(POST, POSTS + kind(feed) + " AND p.id > ? ORDER BY p.id LIMIT ?", reader, id, limit);
    }

    public long getLastPostId() throws SQLException {
        Long id = store.first(row -> row.getLong(1), "SELECT MAX(id) FROM posts");
        return id == null ? 0 : id;
    }

    /** What the reader likes: how often they have liked or commented on each author (a comment counts twice), and what they have seen. */
    public record Taste(Map<UUID, Integer> authors, Set<Long> seen) {}

    public Taste getTaste(UUID reader, long seenSince) throws SQLException {
        Map<UUID, Integer> authors = new HashMap<>();
        for (Object[] row : store.list(row -> new Object[]{row.getString(1), row.getInt(2)},
            "SELECT p.author, COUNT(*) FROM likes l JOIN posts p ON p.id = l.post WHERE l.player = ? AND p.author <> l.player GROUP BY p.author", reader)) {
            authors.merge(PhoneStore.uuid((String) row[0]), (Integer) row[1], Integer::sum);
        }
        for (Object[] row : store.list(row -> new Object[]{row.getString(1), row.getInt(2)},
            "SELECT p.author, COUNT(DISTINCT c.post) FROM comments c JOIN posts p ON p.id = c.post WHERE c.author = ? AND p.author <> c.author GROUP BY p.author", reader)) {
            authors.merge(PhoneStore.uuid((String) row[0]), 2 * (Integer) row[1], Integer::sum);
        }
        authors.remove(null);
        Set<Long> seen = new HashSet<>(store.list(row -> row.getLong(1),
            "SELECT v.post FROM views v JOIN posts p ON p.id = v.post WHERE v.player = ? AND p.posted_at >= ?", reader, seenSince));
        return new Taste(authors, seen);
    }

    public boolean isSeen(UUID reader, long post) throws SQLException {
        return store.exists("SELECT 1 FROM views WHERE player = ? AND post = ?", reader, post);
    }

    public void markSeen(UUID reader, long post) throws SQLException {
        store.update("INSERT OR IGNORE INTO views VALUES (?, ?, ?)", reader, post, System.currentTimeMillis());
    }

    /** @param photo from the author's gallery, 0 for a post without one */
    public long addPost(UUID author, String text, long photo, int category) throws SQLException {
        Photo found = photo == 0 ? null : getPhoto(author, photo);
        store.update("INSERT INTO posts (author, text, image, posted_at, category) VALUES (?, ?, ?, ?, ?)", author, text, found == null ? null : found.image(), System.currentTimeMillis(), category);
        return store.lastId();
    }

    /** Posts of the blog written since then and not deleted. Videos have limits of their own. */
    public int countPosts(UUID author, long since) throws SQLException {
        return store.first(row -> row.getInt(1), "SELECT COUNT(*) FROM posts WHERE author = ? AND posted_at >= ? AND clip IS NULL", author, since);
    }

    public boolean deletePost(UUID actor, boolean moderator, long id) throws SQLException {
        Post post = store.first(POST, POSTS.substring(0, POSTS.indexOf(" WHERE NOT")) + " WHERE p.id = ?", actor, id);
        if (post == null || !moderator && !post.author().equals(actor)) return false;
        store.update("DELETE FROM posts WHERE id = ?", id);
        if (post.image() != 0) deleteUnused(post.image());
        if (post.clip() != null) store.clips().delete(post.clip().id());
        return true;
    }

    public void toggleLike(UUID player, long post) throws SQLException {
        if (getPost(player, post) == null) return;
        if (store.update("DELETE FROM likes WHERE post = ? AND player = ?", post, player) == 0) {
            store.update("INSERT INTO likes VALUES (?, ?)", post, player);
        }
    }

    /** @return the post, or null if the player cannot see it */
    public Post addComment(UUID author, long post, String text) throws SQLException {
        Post found = getPost(author, post);
        if (found != null) store.update("INSERT INTO comments (post, author, text, posted_at) VALUES (?, ?, ?, ?)", post, author, text, System.currentTimeMillis());
        return found;
    }

    /** The last comments, from old to new, in the form of chat messages. */
    public List<Comment> getComments(UUID reader, long post, int limit) throws SQLException {
        return store.list(row -> new Comment(row.getLong("id"), PhoneStore.uuid(row.getString("author")), row.getString("name"), row.getString("text"),
                row.getLong("posted_at"), row.getInt("likes"), row.getBoolean("liked")),
            "SELECT c.id, c.author, p.name, c.text, c.posted_at, (SELECT COUNT(*) FROM comment_likes WHERE comment = c.id) AS likes,"
                + " EXISTS (SELECT 1 FROM comment_likes WHERE comment = c.id AND player = r.id) AS liked"
                + " FROM (SELECT ? AS id) r JOIN comments c LEFT JOIN players p ON p.id = c.author WHERE c.post = ?"
                + " AND NOT EXISTS (SELECT 1 FROM blocks b WHERE b.owner = r.id AND b.blocked = c.author) ORDER BY c.id DESC LIMIT ?", reader, post, limit).reversed();
    }

    /** @return false if there is no such comment under a post that this player sees */
    public boolean toggleCommentLike(UUID player, long post, long comment) throws SQLException {
        if (getPost(player, post) == null || !store.exists("SELECT 1 FROM comments WHERE id = ? AND post = ?", comment, post)) return false;
        if (store.update("DELETE FROM comment_likes WHERE comment = ? AND player = ?", comment, player) == 0) store.update("INSERT INTO comment_likes VALUES (?, ?)", comment, player);
        return true;
    }
}
