package me.tedecti.phone;

import me.tedecti.phone.PhoneMediaStore.Photo;
import me.tedecti.phone.PhoneMediaStore.Post;
import me.tedecti.phone.PhonePage.Button;
import me.tedecti.phone.PhonePage.ChatPage;
import me.tedecti.phone.PhonePage.Entry;
import me.tedecti.phone.PhonePage.GridPage;
import me.tedecti.phone.PhonePage.InputPage;
import me.tedecti.phone.PhonePage.ListPage;
import me.tedecti.phone.PhonePage.PhotoPage;
import me.tedecti.phone.PhonePage.PostPage;
import me.tedecti.phone.PhonePage.Row;
import me.tedecti.phone.PhonePage.Thumbnail;
import me.tedecti.phone.PhoneSocial.Notice;
import me.tedecti.phone.PhoneSocial.Viewer;
import me.tedecti.phone.PhoneStore.Message;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * The gallery and the blog: what their screens contain and what the buttons on them do. Works through PhoneSocial.
 *
 * <p>Screens: app/photos, photo/&lt;photo&gt;, deleting/&lt;photo&gt;, share/&lt;photo&gt; (choosing a chat), attach/&lt;chat&gt;
 * (choosing a photo), shot/&lt;chat&gt;/&lt;message&gt; (a photo from a chat), app/blog, post/&lt;post&gt;, dropping/&lt;post&gt;,
 * comments/&lt;post&gt;, newcomment/&lt;post&gt;, newpost/&lt;photo or 0&gt;, feed/&lt;place in the feed&gt;, app/clips,
 * clips/&lt;place in the feed of videos&gt;.</p>
 *
 * <p>app/blog makes the feed anew (see PhoneFeed) and shows its first post; post/&lt;post&gt; shows the post in its place in
 * the feed if it is there.</p>
 */
class PhoneMedia {
    static final String PHOTOS = "app/photos";
    static final String BLOG = "app/blog";
    /** The video app: its posts have a clip, everything else is the same as in the blog. */
    static final String CLIPS = "app/clips";
    static final Set<String> SCREENS = Set.of("photo", "deleting", "share", "attach", "shot", "post", "dropping", "comments", "newcomment", "newpost", "feed", "clips");
    /** Few, because the photos go along with the packets of the game. */
    private static final int PHOTOS_ON_PAGE = 6;

    private final PhoneManager phones;
    private final PhoneSocial social;
    private final PhonePrinter printer;
    private final PhoneFeed feed = new PhoneFeed(false), clips = new PhoneFeed(true);
    private int maxPhotos;
    private int maxPostLength;
    private int maxCommentLength;

    PhoneMedia(PhoneManager phones, PhoneSocial social, PhonePrinter printer) {
        this.phones = phones;
        this.social = social;
        this.printer = printer;
    }

    void load(FileConfiguration config) {
        maxPhotos = Math.max(1, config.getInt("camera.max-photos"));
        maxPostLength = Math.clamp(config.getInt("blog.max-post-length"), 1, 1000);
        maxCommentLength = Math.clamp(config.getInt("blog.max-comment-length"), 1, 500);
    }

    /** Where to go from a screen whose photo or post is not there any more; null if it is not a screen of this class. */
    static String fallback(String screen) {
        return switch (screen.split("/")[0]) {
            case "photo", "deleting", "share" -> PHOTOS;
            case "post", "dropping", "comments", "newcomment", "newpost", "feed" -> BLOG;
            case "clips" -> CLIPS;
            default -> null;
        };
    }

    void forget(UUID player) {
        feed.forget(player);
        clips.forget(player);
    }

    // --- Screens ---

    PhonePage page(PhoneStore db, Viewer viewer, String[] path, Notice notice) throws SQLException {
        int id = PhoneSocial.number(path, 1);
        return switch (path[0]) {
            case "app" -> path[1].equals("photos") ? gallery(db, viewer, PhoneSocial.number(path, 2), notice) : startFeed(db, viewer, path[1].equals("clips"));
            case "photo" -> photo(db, viewer, id, notice);
            case "deleting" -> db.media().getPhoto(viewer.id(), id) == null ? null : confirm("Удалить фото?", "Удалить", "erase/" + id, "photo/" + id);
            case "share" -> share(db, viewer, id);
            case "attach" -> attach(db, viewer, id, PhoneSocial.number(path, 2));
            case "shot" -> shot(db, viewer, id, PhoneSocial.number(path, 2), notice);
            case "post" -> post(db, viewer, id);
            case "feed", "clips" -> feedPage(db, viewer, path[0].equals("clips"), id);
            case "dropping" -> confirm("Удалить запись?", "Удалить", "drop/" + id, "post/" + id);
            case "comments" -> comments(db, viewer, id, PhoneSocial.number(path, 2));
            case "newcomment" -> new InputPage("Комментарий", notice.text(), "Текст", maxCommentLength, notice.input(), "Отправить", "comment/" + id, "comments/" + id);
            case "newpost" -> new InputPage(id == 0 ? "Новая запись" : "Фото в блог", notice.text(), id == 0 ? "Текст" : "Подпись", maxPostLength,
                notice.input(), "Опубликовать", "publish/" + id, id == 0 ? BLOG : "photo/" + id);
            default -> null;
        };
    }

    private static PhonePage confirm(String question, String yes, String action, String back) {
        return new ListPage("Подтверждение", back, null, List.of(), question, List.of(new Button(yes, action, true), new Button("Отмена", back, false)), null, null);
    }

    private PhonePage gallery(PhoneStore db, Viewer viewer, int page, Notice notice) throws SQLException {
        return grid(db, viewer, "Фото", PhoneManager.HOME, "app/camera", "photo/", "", PHOTOS, page, notice.text());
    }

    private PhonePage attach(PhoneStore db, Viewer viewer, int chat, int page) throws SQLException {
        return db.getChat(viewer.id(), chat) == null ? null : grid(db, viewer, "Отправить", "chat/" + chat, null, "sendphoto/", "/" + chat, "attach/" + chat, page, "");
    }

    private static PhonePage grid(PhoneStore db, Viewer viewer, String title, String back, String plus, String action, String actionEnd, String self, int page, String note)
        throws SQLException {
        int size = PHOTOS_ON_PAGE;
        List<Photo> photos = db.media().getPhotos(viewer.id(), size + 1, page * size);
        List<Thumbnail> thumbnails = new ArrayList<>();
        for (Photo photo : photos.subList(0, Math.min(size, photos.size()))) {
            thumbnails.add(new Thumbnail(photo.image(), action + photo.id() + actionEnd));
        }
        return new GridPage(title, back, plus, thumbnails, note.isEmpty() && thumbnails.isEmpty() ? "Фотографий пока нет" : note,
            page > 0 ? self + "/" + (page - 1) : null, photos.size() > size ? self + "/" + (page + 1) : null);
    }

    private PhonePage photo(PhoneStore db, Viewer viewer, int id, Notice notice) throws SQLException {
        Photo photo = db.media().getPhoto(viewer.id(), id);
        if (photo == null) return null;
        Long newer = db.media().getNeighbour(viewer.id(), id, true), older = db.media().getNeighbour(viewer.id(), id, false);
        List<Button> buttons = List.of(new Button("В чат", "share/" + id, false), new Button("В блог", "newpost/" + id, false),
            new Button("Печать", "print/" + id, false), new Button("Удалить", "deleting/" + id, true));
        return new PhotoPage(phones.getTime().longTime(photo.at()), PHOTOS, photo.image(), notice.text(), buttons,
            newer == null ? null : "photo/" + newer, older == null ? null : "photo/" + older);
    }

    private PhonePage share(PhoneStore db, Viewer viewer, int photo) throws SQLException {
        if (db.media().getPhoto(viewer.id(), photo) == null) return null;
        // Recent chats are enough: a photo can also be sent to anyone from the chat itself
        List<Row> rows = new ArrayList<>();
        for (Row row : social.chatRows(db.getChats(viewer.id(), false, PhoneSocial.ROWS_ON_PAGE, 0), viewer)) {
            rows.add(new Row(row.head(), row.title(), row.subtitle(), row.side(), 0, null, "sendphoto/" + photo + "/" + row.action().substring("chat/".length())));
        }
        return new ListPage("Кому", "photo/" + photo, null, rows, rows.isEmpty() ? "Сначала начните чат" : "", List.of(), null, null);
    }

    private PhonePage shot(PhoneStore db, Viewer viewer, int chat, int message, Notice notice) throws SQLException {
        long image = db.media().getMessageImage(viewer.id(), chat, message);
        return image == 0 ? null : new PhotoPage("Фото", "chat/" + chat, image, notice.text(),
            List.of(new Button("В галерею", "save/" + chat + "/" + message, false)), null, null);
    }

    private PhoneFeed feedOf(boolean videos) {
        return videos ? clips : feed;
    }

    private PhonePage startFeed(PhoneStore db, Viewer viewer, boolean videos) throws SQLException {
        if (videos && !phones.getClips().isEnabled()) return new ListPage(PhoneApp.CLIPS.getTitle(), PhoneManager.HOME, null, List.of(), "Приложение выключено", List.of(), null, null);
        feedOf(videos).restart(db, viewer.id(), contacts(db, viewer));
        return feedPage(db, viewer, videos, 0);
    }

    private static Set<UUID> contacts(PhoneStore db, Viewer viewer) throws SQLException {
        return PhoneStore.ids(db.getContacts(viewer.id()));
    }

    /** A post at its place in the feed, with the posts around it. */
    private PhonePage feedPage(PhoneStore db, Viewer viewer, boolean videos, int index) throws SQLException {
        PhoneFeed feed = feedOf(videos);
        String place = videos ? "clips/" : "feed/";
        Set<UUID> contacts = contacts(db, viewer);
        index = Math.max(0, index);
        Post post = null;
        // Posts may have been deleted, or their authors blocked, since the feed was made
        while (post == null) {
            Long id = feed.at(db, viewer.id(), contacts, index);
            if (id == null) {
                if (index <= 0 && videos) return new ListPage(PhoneApp.CLIPS.getTitle(), PhoneManager.HOME, PhoneClips.NEW, List.of(), "Видео пока нет", List.of(), null, null);
                if (index <= 0) return new ListPage("Блог", PhoneManager.HOME, "newpost/0", List.of(), "Записей пока нет", List.of(), null, null);
                index = Math.min(index, feed.size(viewer.id())) - 1;
                continue;
            }
            post = db.media().getPost(viewer.id(), id);
            if (post == null) feed.remove(viewer.id(), id);
        }
        db.media().markSeen(viewer.id(), post.id());
        Entry previous = index > 0 ? neighbour(db, viewer, feed, contacts, index - 1) : null;
        Entry next = neighbour(db, viewer, feed, contacts, index + 1);
        return new PostPage(entry(viewer, post), previous, next, index > 0 ? place + (index - 1) : videos ? "refreshclips" : "refresh",
            next == null ? null : place + (index + 1));
    }

    private Entry neighbour(PhoneStore db, Viewer viewer, PhoneFeed feed, Set<UUID> contacts, int index) throws SQLException {
        while (true) {
            Long id = feed.at(db, viewer.id(), contacts, index);
            if (id == null) return null;
            Post post = db.media().getPost(viewer.id(), id);
            if (post != null) return entry(viewer, post);
            feed.remove(viewer.id(), id);
        }
    }

    private Entry entry(Viewer viewer, Post post) {
        return new Entry(post, phones.getTime().shortTime(post.at()), viewer.moderator() || post.author().equals(viewer.id()),
            feedOf(post.clip() != null).label(viewer.id(), post.id()));
    }

    /** A post from a link, or the one the player has come back to from its comments. */
    private PhonePage post(PhoneStore db, Viewer viewer, int id) throws SQLException {
        Post post = db.media().getPost(viewer.id(), id);
        if (post == null) return null;
        boolean videos = post.clip() != null;
        int index = feedOf(videos).indexOf(viewer.id(), id);
        return index >= 0 ? feedPage(db, viewer, videos, index) : new PostPage(entry(viewer, post), null, null, null, videos ? CLIPS : BLOG);
    }

    private PhonePage comments(PhoneStore db, Viewer viewer, int id, int pages) throws SQLException {
        if (db.media().getPost(viewer.id(), id) == null) return null;
        int size = PhoneSocial.messagesOn(pages);
        List<Message> comments = db.media().getComments(viewer.id(), id, size + 1);
        boolean hasMore = comments.size() > size;
        return new ChatPage("Комментарии", "post/" + id, null, "comment/" + id, "Комментарий", maxCommentLength, null, true,
            social.lines(hasMore ? comments.subList(1, comments.size()) : comments, "contact/", null, java.util.Map.of()),
            PhoneSocial.older("comments/" + id, pages, hasMore), null);
    }

    // --- Buttons ---

    /** @return false if it is not something this class does */
    boolean click(Player player, String[] path, String input) {
        UUID self = player.getUniqueId();
        int id = PhoneSocial.number(path, 1), second = PhoneSocial.number(path, 2);
        switch (path[0]) {
            case "sendphoto" -> social.sendPhoto(player, id, second);
            case "erase" -> social.act(player, db -> {
                db.media().deletePhoto(self, id);
                return true;
            }, done -> phones.show(player, PHOTOS));
            case "save" -> social.act(player, db -> db.media().saveMessageImage(self, id, second, maxPhotos), status ->
                phones.show(player, "shot/" + id + "/" + second, Notice.of(switch (status) {
                    case OK -> "Сохранено в галерею";
                    case ALREADY -> "Уже есть в галерее";
                    case FULL -> "В галерее нет места";
                    default -> "";
                })));
            case "print" -> social.act(player, db -> {
                Photo photo = db.media().getPhoto(self, id);
                return photo == null ? null : new PhonePrinter.Job(photo.image(), PhonePrinter.toMapColors(db.media().getPixels(photo.image(), PhonePrinter.SIZE)));
            }, job -> phones.show(player, "photo/" + id, Notice.of(job == null ? "" : printer.print(player, job))));
            case "publish" -> publish(player, id, input);
            case "drop" -> {
                boolean moderator = PhoneSocial.isModerator(player);
                social.act(player, db -> {
                    Post post = db.media().getPost(self, id);
                    boolean videos = post != null && post.clip() != null;
                    int index = feedOf(videos).indexOf(self, id);
                    if (!db.media().deletePost(self, moderator, id)) return BLOG;
                    feedOf(videos).remove(self, id);
                    return index < 0 ? videos ? CLIPS : BLOG : (videos ? "clips/" : "feed/") + index;
                }, screen -> phones.show(player, screen));
            }
            case "like" -> {
                // The same screen again, with the heart changed
                String screen = phones.getScreen(player);
                social.act(player, db -> {
                    db.media().toggleLike(self, id);
                    return true;
                }, done -> phones.show(player, screen != null && (screen.startsWith("feed/") || screen.startsWith("clips/") || screen.equals(BLOG) || screen.equals(CLIPS))
                    ? screen.replace(BLOG, "feed/0").replace(CLIPS, "clips/0") : "post/" + id));
            }
            case "refresh" -> phones.show(player, BLOG);
            case "refreshclips" -> phones.show(player, CLIPS);
            case "comment" -> comment(player, id, input);
            default -> {
                return false;
            }
        }
        return true;
    }

    private void publish(Player player, int photo, String input) {
        String text = PhoneSocial.clean(input, maxPostLength);
        String screen = "newpost/" + photo;
        if (text.isEmpty() && photo == 0) {
            phones.show(player, screen, Notice.of("Введите текст"));
            return;
        }
        if (!social.passCooldown(player)) {
            phones.show(player, screen, new Notice("Не так быстро", text));
            return;
        }
        UUID self = player.getUniqueId();
        social.act(player, db -> {
            if (photo != 0 && db.media().getPhoto(self, photo) == null) return 0L;
            long post = db.media().addPost(self, text, photo);
            feed.putFirst(self, post);
            return post;
        }, post -> phones.show(player, post == 0 ? PHOTOS : "post/" + post));
    }

    private void comment(Player player, int post, String input) {
        String text = PhoneSocial.clean(input, maxCommentLength);
        String screen = "newcomment/" + post;
        if (text.isEmpty()) {
            phones.show(player, screen, Notice.of("Введите текст"));
            return;
        }
        if (!social.passCooldown(player)) {
            phones.show(player, screen, new Notice("Не так быстро", text));
            return;
        }
        UUID self = player.getUniqueId();
        String name = player.getName();
        social.act(player, db -> db.media().addComment(self, post, text), found -> {
            phones.show(player, found == null ? BLOG : "comments/" + post);
            Player author = found == null || found.author().equals(self) ? null : player.getServer().getPlayer(found.author());
            if (author != null && phones.canNotify(author)) phones.notifyMessage(author, self, name + (found.clip() != null ? " (видео)" : " (блог)"), text);
        });
    }

    /** The author sees a new video at once. */
    void putFirstClip(UUID author, long post) {
        clips.putFirst(author, post);
    }

    /** A photo taken by the mod. Its size has been checked already. */
    void savePhoto(Player player, byte[] jpeg) {
        UUID self = player.getUniqueId();
        social.query(db -> PhoneMediaStore.isPicture(jpeg) ? db.media().addPhoto(self, jpeg, maxPhotos) : -1L, id -> {
            if (!player.isOnline() || id < 0) return;
            if (!phones.isOpen(player)) return;
            if (id == 0) phones.show(player, PHOTOS + "/0", Notice.of("В галерее нет места"));
            else phones.show(player, "photo/" + id);
        });
    }
}
