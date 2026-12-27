package me.tedecti.phone;

import me.tedecti.phone.PhoneMediaStore.Post;
import me.tedecti.phone.PhoneMediaStore.Taste;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * The endless feed of a part of the blog or of the video app: an order of posts made for each reader, which grows while it is read.
 *
 * <p>When the blog is opened, the posts of the last weeks are ranked: fresh and much liked or discussed ones first,
 * those of contacts and of authors the reader likes and comments on go up. What the reader has seen comes after the rest.
 * Two posts of one author do not go in a row if it can be helped. When the reader is close to the end, posts written
 * since then are put next, then older ones are added a page at a time.</p>
 *
 * <p>Only used on the thread of the database: a feed is read and changed inside PhoneStore#run.</p>
 */
final class PhoneFeed {
    private static final long HOUR = 3_600_000L, DAY = 24 * HOUR;
    /** How far back the ranking looks; older posts come later in the order they were written. */
    private static final int RANKED_DAYS = 30;
    private static final int RANKED_POSTS = 400;
    private static final int PAGE = 30;
    /** More is loaded when this many posts are left ahead. */
    private static final int AHEAD = 3;
    private static final int MAX_LENGTH = 3000;
    /** Likes plus twice the comments from which a post is called popular. */
    private static final int POPULAR = 5;

    /** Which feed it is. The parts of the blog are the numbers in the database. */
    static final int CLIPS = -1, POSTS = 0, TRADE = 1, WORK = 2;

    static final String CONTACT = "Ваш контакт", POPULAR_LABEL = "Популярное", NEW = "Новое", YOURS = "Ваша запись";

    private static final class Feed {
        final List<Long> posts = new ArrayList<>();
        final Set<Long> known = new HashSet<>();
        final Map<Long, String> labels = new HashMap<>();
        /** The last post that existed when the feed was made or grew. */
        long newest;
        /** The oldest post taken; older ones are still to come. */
        long oldest = Long.MAX_VALUE;
        boolean olderDone;

        void add(int index, long post, String label) {
            if (!known.add(post) || posts.size() >= MAX_LENGTH) return;
            posts.add(Math.clamp(index, 0, posts.size()), post);
            if (label != null) labels.put(post, label);
        }
    }

    private final Map<UUID, Feed> feeds = new ConcurrentHashMap<>();
    private final int kind;

    PhoneFeed(int kind) {
        this.kind = kind;
    }

    /** Offers go from the newest one, like on a notice board: there is nothing to guess about the taste of the reader. */
    private boolean isBoard() {
        return kind == TRADE || kind == WORK;
    }

    void forget(UUID reader) {
        feeds.remove(reader);
    }

    /** Makes the feed anew, as when the blog is opened. */
    void restart(PhoneStore db, UUID reader, Set<UUID> contacts) throws SQLException {
        Feed feed = new Feed();
        feed.newest = db.media().getLastPostId();
        rank(db, reader, contacts, feed);
        feeds.put(reader, feed);
    }

    /** The post at a place in the feed, loading more if it is close to the end. @return null if there is no such place */
    Long at(PhoneStore db, UUID reader, Set<UUID> contacts, int index) throws SQLException {
        Feed feed = feeds.get(reader);
        if (feed == null) {
            restart(db, reader, contacts);
            feed = feeds.get(reader);
        }
        while (index + AHEAD >= feed.posts.size() && grow(db, reader, feed, index)) {
            // A page at a time, until there is enough ahead or nothing more
        }
        return index >= 0 && index < feed.posts.size() ? feed.posts.get(index) : null;
    }

    int size(UUID reader) {
        Feed feed = feeds.get(reader);
        return feed == null ? 0 : feed.posts.size();
    }

    /** @return -1 if the post is not in the reader's feed */
    int indexOf(UUID reader, long post) {
        Feed feed = feeds.get(reader);
        return feed == null ? -1 : feed.posts.indexOf(post);
    }

    /** Why the post is there, to be shown above it; null for nothing special. */
    String label(UUID reader, long post) {
        Feed feed = feeds.get(reader);
        return feed == null ? null : feed.labels.get(post);
    }

    /** A deleted post, or one the reader can no longer see. */
    void remove(UUID reader, long post) {
        Feed feed = feeds.get(reader);
        if (feed != null) feed.posts.remove(post);
    }

    /** A post the reader has just written goes first. */
    void putFirst(UUID reader, long post) {
        Feed feed = feeds.get(reader);
        if (feed == null) return;
        feed.posts.remove(post);
        feed.known.remove(post);
        feed.add(0, post, YOURS);
        feed.newest = Math.max(feed.newest, post);
    }

    // --- Ranking ---

    private record Scored(Post post, double score, boolean seen, String label) {}

    private void rank(PhoneStore db, UUID reader, Set<UUID> contacts, Feed feed) throws SQLException {
        long now = System.currentTimeMillis(), since = now - RANKED_DAYS * DAY;
        List<Post> posts = db.media().getPostsSince(reader, kind, since, RANKED_POSTS);
        if (isBoard()) {
            for (Post post : posts) {
                feed.add(feed.posts.size(), post.id(), reader.equals(post.author()) ? YOURS : contacts.contains(post.author()) ? CONTACT : null);
                feed.oldest = Math.min(feed.oldest, post.id());
            }
            return;
        }
        Taste taste = db.media().getTaste(reader, since);
        List<Scored> scored = new ArrayList<>();
        for (Post post : posts) {
            scored.add(score(post, reader, contacts, taste, now));
            feed.oldest = Math.min(feed.oldest, post.id());
        }
        scored.sort(Comparator.comparing(Scored::seen).thenComparing(Comparator.comparingDouble(Scored::score).reversed()));
        for (Scored each : spread(scored)) feed.add(feed.posts.size(), each.post().id(), each.label());
    }

    static Scored score(Post post, UUID reader, Set<UUID> contacts, Taste taste, long now) {
        double hours = Math.max(0, now - post.at()) / (double) HOUR;
        int engagement = post.likes() + 2 * post.comments();
        // Like news sites do it: what people react to rises, and everything sinks with time
        double score = (1 + engagement) / Math.pow(hours + 2, 1.4);
        boolean own = reader.equals(post.author()), seen = taste.seen().contains(post.id()) || post.liked();
        String label = null;
        if (own) {
            score *= 0.3;
        } else {
            int liking = taste.authors().getOrDefault(post.author(), 0);
            score *= 1 + Math.min(1.5, liking * 0.15);
            if (contacts.contains(post.author())) {
                score *= 1.8;
                label = CONTACT;
            }
        }
        if (label == null && !own) label = engagement >= POPULAR ? POPULAR_LABEL : !seen && hours < 12 ? NEW : null;
        // So that the same feed is not shown every time
        score *= 0.85 + ThreadLocalRandom.current().nextDouble() * 0.3;
        return new Scored(post, score, seen, label);
    }

    /** Keeps the order, but takes one of the next few posts instead when the author would come twice in a row. */
    static List<Scored> spread(List<Scored> ranked) {
        List<Scored> left = new ArrayList<>(ranked), result = new ArrayList<>();
        UUID last = null;
        while (!left.isEmpty()) {
            int pick = 0;
            for (int i = 0; i < Math.min(4, left.size()); i++) {
                if (!left.get(i).post().author().equals(last)) {
                    pick = i;
                    break;
                }
            }
            Scored next = left.remove(pick);
            result.add(next);
            last = next.post().author();
        }
        return result;
    }

    // --- Growing ---

    /** @return whether anything has been added */
    private boolean grow(PhoneStore db, UUID reader, Feed feed, int index) throws SQLException {
        if (feed.posts.size() >= MAX_LENGTH) return false;
        int before = feed.posts.size();
        // Written while the feed was read: right after the current post
        List<Post> newer = db.media().getPostsAfter(reader, kind, feed.newest, PAGE);
        int at = Math.clamp(index + 1, 0, feed.posts.size());
        for (Post post : newer.reversed()) {
            feed.add(at, post.id(), reader.equals(post.author()) ? YOURS : NEW);
            feed.newest = Math.max(feed.newest, post.id());
        }
        if (feed.posts.size() > before) return true;
        // Then older and older, the unseen first on each page
        while (!feed.olderDone && feed.posts.size() == before) {
            List<Post> older = db.media().getPostsBefore(reader, kind, feed.oldest, PAGE);
            if (older.size() < PAGE) feed.olderDone = true;
            List<Post> seen = new ArrayList<>();
            for (Post post : older) {
                feed.oldest = Math.min(feed.oldest, post.id());
                if (!isBoard() && (post.liked() || db.media().isSeen(reader, post.id()))) seen.add(post);
                else feed.add(feed.posts.size(), post.id(), null);
            }
            for (Post post : seen) feed.add(feed.posts.size(), post.id(), null);
        }
        return feed.posts.size() > before;
    }
}
