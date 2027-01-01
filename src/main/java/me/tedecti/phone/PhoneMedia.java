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
import me.tedecti.phone.PhonePage.Tab;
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
 * comments/&lt;post&gt;, newcomment/&lt;post&gt;, newpost/&lt;photo or 0&gt;/&lt;part&gt; (without a part asks for it),
 * feed/&lt;part&gt;/&lt;place in the feed&gt;, app/clips, clips/&lt;place in the feed of videos&gt;, sharepost/&lt;post&gt;.</p>
 *
 * <p>The blog has three parts with a feed each: posts, trade and work, see the numbers in PhoneFeed. app/blog/&lt;part&gt; makes
 * the feed anew and shows its first post; post/&lt;post&gt; shows the post in its place in the feed if it is there, and
 * post/&lt;post&gt;/&lt;chat&gt; shows it alone, with the way back to the chat.</p>
 */
class PhoneMedia {
    static final String PHOTOS = "app/photos";
    static final String BLOG = "app/blog";
    /** The video app: its posts have a clip, everything else is the same as in the blog. */
    static final String CLIPS = "app/clips";
    static final Set<String> SCREENS = Set.of("photo", "deleting", "share", "attach", "shot", "post", "dropping", "comments", "newcomment", "newpost", "feed", "clips", "sharepost");
    private static final List<String> PARTS = List.of("Посты", "Торговля", "Работа");
    /** Few, because the photos go along with the packets of the game. */
    private static final int PHOTOS_ON_PAGE = 6;

    private final PhoneManager phones;
    private final PhoneSocial social;
    private final PhoneFeed clips = new PhoneFeed(PhoneFeed.CLIPS);
    private final List<PhoneFeed> parts = List.of(new PhoneFeed(PhoneFeed.POSTS), new PhoneFeed(PhoneFeed.TRADE), new PhoneFeed(PhoneFeed.WORK));
    private int maxPhotos;
    private int maxPostLength;
    private int maxCommentLength;
    private int postsPerDay;

    PhoneMedia(PhoneManager phones, PhoneSocial social) {
        this.phones = phones;
        this.social = social;
    }

    void load(FileConfiguration config) {
        maxPhotos = Math.max(1, config.getInt("camera.max-photos"));
        maxPostLength = Math.clamp(config.getInt("blog.max-post-length"), 1, 1000);
        maxCommentLength = Math.clamp(config.getInt("blog.max-comment-length"), 1, 500);
        postsPerDay = Math.max(1, config.getInt("blog.posts-per-day"));
    }

    /** Where to go from a screen whose photo or post is not there any more; null if it is not a screen of this class. */
    static String fallback(String screen) {
        return switch (screen.split("/")[0]) {
            case "photo", "deleting", "share" -> PHOTOS;
            case "post", "dropping", "comments", "newcomment", "newpost", "feed", "sharepost" -> BLOG;
            case "clips" -> CLIPS;
            default -> null;
        };
    }

    void forget(UUID player) {
        // The feeds belong to the thread of the database
        social.query(db -> {
            parts.forEach(feed -> feed.forget(player));
            clips.forget(player);
            return true;
        }, done -> { });
    }

    // --- Screens ---

    PhonePage page(PhoneStore db, Viewer viewer, String[] path, Notice notice) throws SQLException {
        int id = PhoneSocial.number(path, 1);
        return switch (path[0]) {
            case "app" -> path[1].equals("photos") ? gallery(db, viewer, PhoneSocial.number(path, 2), notice) : startFeed(db, viewer, path[1].equals("clips") ? PhoneFeed.CLIPS : part(path, 2));
            case "photo" -> photo(db, viewer, id, notice);
            case "deleting" -> db.media().getPhoto(viewer.id(), id) == null ? null : confirm("Удалить фото?", "Удалить", "erase/" + id, "photo/" + id);
            case "share" -> share(db, viewer, id);
            case "attach" -> attach(db, viewer, id, PhoneSocial.number(path, 2));
            case "shot" -> shot(db, viewer, id, PhoneSocial.number(path, 2), notice);
            case "post" -> post(db, viewer, id, PhoneSocial.number(path, 2));
            case "sharepost" -> sharePost(db, viewer, id, notice);
            case "clips" -> feedPage(db, viewer, PhoneFeed.CLIPS, id);
            case "feed" -> feedPage(db, viewer, part(path, 1), PhoneSocial.number(path, 2));
            case "dropping" -> confirm("Удалить запись?", "Удалить", "drop/" + id, "post/" + id);
            case "comments" -> comments(db, viewer, id, PhoneSocial.number(path, 2));
            case "newcomment" -> new InputPage("Комментарий", notice.text(), "Текст", maxCommentLength, notice.input(), "Отправить", "comment/" + id, "comments/" + id);
            case "newpost" -> path.length < 3 ? choosePart(id) : newPost(id, part(path, 2), notice);
            default -> null;
        };
    }

    /** @return a part of the blog, the first one if there is no such part */
    private static int part(String[] path, int index) {
        int part = PhoneSocial.number(path, index);
        return part < PARTS.size() ? part : PhoneFeed.POSTS;
    }

    private static List<Tab> tabs(int chosen) {
        List<Tab> tabs = new ArrayList<>();
        for (int i = 0; i < PARTS.size(); i++) tabs.add(new Tab(PARTS.get(i), BLOG + "/" + i, i == chosen));
        return tabs;
    }

    private static PhonePage choosePart(int photo) {
        List<Button> buttons = new ArrayList<>();
        for (int i = 0; i < PARTS.size(); i++) buttons.add(new Button(PARTS.get(i), "newpost/" + photo + "/" + i, false));
        return new ListPage("В блог", photo == 0 ? BLOG : "photo/" + photo, null, List.of(), "В какой раздел выложить?", buttons, null, null);
    }

    private PhonePage newPost(int photo, int part, Notice notice) {
        String title = switch (part) {
            case PhoneFeed.TRADE -> "Торговля";
            case PhoneFeed.WORK -> "Работа";
            default -> photo == 0 ? "Новая запись" : "Фото в блог";
        };
        String label = switch (part) {
            case PhoneFeed.TRADE -> "Товар, цена, где найти";
            case PhoneFeed.WORK -> "Что делать и оплата";
            default -> photo == 0 ? "Текст" : "Подпись";
        };
        return new InputPage(title, notice.text(), label, maxPostLength, notice.input(), "Опубликовать", "publish/" + photo + "/" + part,
            photo == 0 ? BLOG + "/" + part : "newpost/" + photo);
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
        List<Photo> photos = db.media().getPhotos(viewer.id(), size + 1, PhoneSocial.offset(page, size));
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
            new Button("Удалить", "deleting/" + id, true));
        return new PhotoPage(phones.getTime().longTime(photo.at()), PHOTOS, photo.image(), notice.text(), buttons,
            newer == null ? null : "photo/" + newer, older == null ? null : "photo/" + older);
    }

    private PhonePage share(PhoneStore db, Viewer viewer, int photo) throws SQLException {
        if (db.media().getPhoto(viewer.id(), photo) == null) return null;
        // Recent chats are enough: a photo can also be sent to anyone from the chat itself
        List<Row> rows = new ArrayList<>();
        for (Row row : social.chatRows(db.getChats(viewer.id(), false, true, PhoneSocial.ROWS_ON_PAGE, 0), viewer)) {
            rows.add(new Row(row.head(), row.title(), row.subtitle(), row.side(), 0, null, "sendphoto/" + photo + "/" + row.action().substring("chat/".length())));
        }
        return new ListPage("Кому", "photo/" + photo, null, rows, rows.isEmpty() ? "Сначала начните чат" : "", List.of(), null, null);
    }

    private PhonePage shot(PhoneStore db, Viewer viewer, int chat, int message, Notice notice) throws SQLException {
        long image = db.media().getMessageImage(viewer.id(), chat, message);
        return image == 0 ? null : new PhotoPage("Фото", "chat/" + chat, image, notice.text(),
            List.of(new Button("В галерею", "save/" + chat + "/" + message, false)), null, null);
    }

    /** Recent chats, then contacts without a chat. */
    private PhonePage sharePost(PhoneStore db, Viewer viewer, int id, Notice notice) throws SQLException {
        Post post = db.media().getPost(viewer.id(), id);
        if (post == null) return null;
        List<Row> rows = new ArrayList<>();
        Set<UUID> known = new java.util.HashSet<>();
        for (Row row : social.chatRows(db.getChats(viewer.id(), false, true, PhoneSocial.ROWS_ON_PAGE, 0), viewer)) {
            if (row.head() != null) known.add(row.head());
            rows.add(new Row(row.head(), row.title(), row.subtitle(), row.side(), 0, null, "sendpost/" + id + "/" + row.action().substring("chat/".length())));
        }
        for (PhoneStore.Person person : db.getContacts(viewer.id())) {
            if (!known.contains(person.id())) rows.add(new Row(person.id(), person.name(), "контакт", "", 0, null, "sendpostto/" + id + "/" + person.id()));
        }
        String note = !notice.text().isEmpty() ? notice.text() : rows.isEmpty() ? "Сначала добавьте контакты" : "";
        return new ListPage("Кому", "post/" + id, null, rows, note, List.of(), null, null);
    }

    private PhoneFeed feedOf(int kind) {
        return kind == PhoneFeed.CLIPS ? clips : parts.get(kind);
    }

    /** Which feed a post belongs to. */
    private static int kindOf(Post post) {
        return post.clip() != null ? PhoneFeed.CLIPS : Math.clamp(post.category(), 0, PARTS.size() - 1);
    }

    /** The beginning of its path, before the number of the place. */
    private static String place(int kind) {
        return kind == PhoneFeed.CLIPS ? "clips/" : "feed/" + kind + "/";
    }

    /** Where the feed is made anew. */
    private static String start(int kind) {
        return kind == PhoneFeed.CLIPS ? CLIPS : BLOG + "/" + kind;
    }

    private PostPage postPage(Viewer viewer, Post post, Entry previous, Entry next, String up, String down, String back) {
        int kind = kindOf(post);
        boolean videos = kind == PhoneFeed.CLIPS;
        String contact = kind <= PhoneFeed.POSTS || post.author().equals(viewer.id()) ? null : "direct/" + post.author();
        return new PostPage(entry(viewer, post), previous, next, up, down, back, videos ? PhoneClips.NEW : "newpost/0/" + kind, contact, videos ? List.of() : tabs(kind));
    }

    private PhonePage startFeed(PhoneStore db, Viewer viewer, int kind) throws SQLException {
        if (kind == PhoneFeed.CLIPS && !phones.getClips().isEnabled()) return new ListPage(PhoneApp.CLIPS.getTitle(), PhoneManager.HOME, null, List.of(), "Приложение выключено", List.of(), null, null);
        feedOf(kind).restart(db, viewer.id(), contacts(db, viewer));
        return feedPage(db, viewer, kind, 0);
    }

    private static Set<UUID> contacts(PhoneStore db, Viewer viewer) throws SQLException {
        return PhoneStore.ids(db.getContacts(viewer.id()));
    }

    /** A post at its place in the feed, with the posts around it. */
    private PhonePage feedPage(PhoneStore db, Viewer viewer, int kind, int index) throws SQLException {
        PhoneFeed feed = feedOf(kind);
        String place = place(kind);
        Set<UUID> contacts = contacts(db, viewer);
        index = Math.max(0, index);
        Post post = null;
        // Posts may have been deleted, or their authors blocked, since the feed was made
        while (post == null) {
            Long id = feed.at(db, viewer.id(), contacts, index);
            if (id == null) {
                if (index <= 0 && kind == PhoneFeed.CLIPS) return new ListPage(PhoneApp.CLIPS.getTitle(), PhoneManager.HOME, PhoneClips.NEW, List.of(), "Видео пока нет", List.of(), null, null);
                if (index <= 0) return new ListPage("Блог", PhoneManager.HOME, "newpost/0/" + kind, List.of(),
                    kind == PhoneFeed.TRADE ? "Объявлений о торговле пока нет" : kind == PhoneFeed.WORK ? "Предложений работы пока нет" : "Записей пока нет", List.of(), null, null, tabs(kind));
                index = Math.min(index, feed.size(viewer.id())) - 1;
                continue;
            }
            post = db.media().getPost(viewer.id(), id);
            if (post == null) feed.remove(viewer.id(), id);
        }
        db.media().markSeen(viewer.id(), post.id());
        Entry previous = index > 0 ? neighbour(db, viewer, feed, contacts, index - 1) : null;
        Entry next = neighbour(db, viewer, feed, contacts, index + 1);
        return postPage(viewer, post, previous, next, index > 0 ? place + (index - 1) : start(kind), next == null ? null : place + (index + 1), PhoneManager.HOME);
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
            feedOf(kindOf(post)).label(viewer.id(), post.id()));
    }

    /** A post from a link, or the one the player has come back to from its comments. */
    private PhonePage post(PhoneStore db, Viewer viewer, int id, int chat) throws SQLException {
        Post post = db.media().getPost(viewer.id(), id);
        if (post == null) return null;
        int kind = kindOf(post), index = chat != 0 ? -1 : feedOf(kind).indexOf(viewer.id(), id);
        return index >= 0 ? feedPage(db, viewer, kind, index) : postPage(viewer, post, null, null, null, start(kind), chat != 0 ? "chat/" + chat : PhoneManager.HOME);
    }

    private PhonePage comments(PhoneStore db, Viewer viewer, int id, int pages) throws SQLException {
        if (db.media().getPost(viewer.id(), id) == null) return null;
        int size = PhoneSocial.messagesOn(pages);
        List<PhoneMediaStore.Comment> comments = db.media().getComments(viewer.id(), id, size + 1);
        boolean hasMore = comments.size() > size;
        List<PhonePage.Line> lines = new ArrayList<>();
        for (PhoneMediaStore.Comment each : hasMore ? comments.subList(1, comments.size()) : comments) {
            lines.add(new PhonePage.Line(each.author(), each.authorName(), each.text(), phones.getTime().shortTime(each.at()), 0, "contact/" + each.author(), null, null, each.id(),
                each.likes() == 0 ? List.of() : List.of(new PhonePage.Reaction(0, each.likes(), each.liked())), null));
        }
        return new ChatPage("Комментарии", "post/" + id, null, "comment/" + id, "Комментарий", maxCommentLength, null, true,
            lines, PhoneSocial.older("comments/" + id, pages, hasMore), null, "likecomment/" + id + "/", null, List.of(), 0);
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
            case "sendpost" -> social.sendPost(player, id, second, null);
            case "sendpostto" -> PhoneSocial.withPerson(path, 2, other -> social.sendPost(player, id, 0, other));
            case "publish" -> publish(player, id, part(path, 2), input);
            case "drop" -> {
                boolean moderator = PhoneSocial.isModerator(player);
                social.act(player, db -> {
                    Post post = db.media().getPost(self, id);
                    int kind = post == null ? PhoneFeed.POSTS : kindOf(post), index = feedOf(kind).indexOf(self, id);
                    if (!db.media().deletePost(self, moderator, id)) return BLOG;
                    feedOf(kind).remove(self, id);
                    return index < 0 ? start(kind) : place(kind) + index;
                }, screen -> phones.show(player, screen));
            }
            case "like" -> {
                // The same screen again, with the heart changed: the feed must not be made anew for it
                String screen = phones.getScreen(player);
                String[] here = screen == null ? new String[]{""} : screen.split("/");
                boolean blog = PhoneSocial.isPage(String.valueOf(screen), BLOG), clip = CLIPS.equals(screen);
                String again = blog ? place(part(here, 2)) + 0 : clip ? "clips/0" : Set.of("feed", "clips", "post").contains(here[0]) ? screen : "post/" + id;
                social.act(player, db -> {
                    db.media().toggleLike(self, id);
                    return true;
                }, done -> phones.show(player, again));
            }
            case "comment" -> comment(player, id, input);
            case "likecomment" -> {
                String screen = phones.getScreen(player);
                social.act(player, db -> db.media().toggleCommentLike(self, id, second),
                    done -> phones.show(player, screen != null && PhoneSocial.isPage(screen, "comments/" + id) ? screen : "comments/" + id));
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    private void publish(Player player, int photo, int part, String input) {
        String text = PhoneSocial.clean(input, maxPostLength);
        String screen = "newpost/" + photo + "/" + part;
        if (text.isEmpty() && photo == 0) {
            phones.show(player, screen, Notice.of("Введите текст"));
            return;
        }
        if (!social.passCooldown(player)) {
            phones.show(player, screen, new Notice("Не так быстро", text));
            return;
        }
        UUID self = player.getUniqueId();
        long today = phones.getTime().startOfDay();
        social.act(player, db -> {
            if (photo != 0 && db.media().getPhoto(self, photo) == null) return 0L;
            if (db.media().countPosts(self, today) >= postsPerDay) return -1L;
            long post = db.media().addPost(self, text, photo, part);
            feedOf(part).putFirst(self, post);
            return post;
        }, post -> {
            if (post < 0) phones.show(player, screen, new Notice("Сегодня больше нельзя, приходите завтра", text));
            else phones.show(player, post == 0 ? PHOTOS : "post/" + post);
        });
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
            if (author != null && phones.canNotify(author)) phones.notifyMessage(author, self, name + (found.clip() != null ? " (видео)" : " (блог)"), text, "comments/" + post);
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
