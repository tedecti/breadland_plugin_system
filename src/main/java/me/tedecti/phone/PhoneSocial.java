package me.tedecti.phone;

import me.tedecti.BreadlandPlugin;
import me.tedecti.phone.PhonePage.Button;
import me.tedecti.phone.PhonePage.ChatPage;
import me.tedecti.phone.PhonePage.InputPage;
import me.tedecti.phone.PhonePage.ListPage;
import me.tedecti.phone.PhonePage.LockPage;
import me.tedecti.phone.PhonePage.Row;
import me.tedecti.phone.PhoneStore.Chat;
import me.tedecti.phone.PhoneStore.Message;
import me.tedecti.phone.PhoneStore.Person;
import me.tedecti.phone.PhoneStore.Sent;
import me.tedecti.phone.PhoneStore.Status;
import me.tedecti.phone.PhoneStore.Summary;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongPredicate;

/**
 * Chats, groups and contacts: what their screens contain and what the buttons on them do.
 *
 * <p>Screens (a trailing number is the page, or the scroll in a chat): lock, app/messages, app/contacts, newchat,
 * chat/&lt;id&gt;, compose/&lt;id&gt;, newgroup, addcontact, online, contact/&lt;uuid&gt;, group/&lt;id&gt;, groupadd/&lt;id&gt;,
 * member/&lt;id&gt;/&lt;uuid&gt;, leaving/&lt;id&gt;, requests.</p>
 *
 * <p>A chat with someone who is not in the contacts of the player is a request: it waits apart from the others, without
 * sounds, and the sender may only write a few messages without pictures until it is accepted or answered.</p>
 */
public class PhoneSocial {
    private static final Set<String> SCREENS = Set.of("newcall", "newchat", "chat", "compose", "newgroup", "addcontact", "online",
        "contact", "group", "groupadd", "member", "leaving", "requests");
    private static final String CHATS = "app/messages";
    private static final String CONTACTS = "app/contacts";
    private static final String CALLS = "app/calls";
    private static final int MAX_GROUP_TITLE = 24;
    private static final int MAX_NAME = 16;
    /** The chat is sent anew to everyone who reads it, so not too often. In milliseconds. */
    private static final int REACTION_PAUSE = 200;
    static final int ROWS_ON_PAGE = 30;
    private static final int MESSAGES_ON_PAGE = 60;
    /** A message to a client has a limit of a megabyte. */
    private static final int MAX_PAGES = 4;
    private static final int LOCK_NOTIFICATIONS = 3, MAX_PINNED = 5;
    /** After such a pause the time is written above the next message. */
    private static final long SILENCE_MILLIS = 10 * 60_000;

    /** What to say above the content of a screen (an error, usually) and what to leave in its text field. */
    public record Notice(String text, String input) {
        public static final Notice NONE = new Notice("", "");

        static Notice of(String text) {
            return new Notice(text, "");
        }
    }

    /** Things of the main thread that database queries need. */
    record Viewer(UUID id, String name, Map<UUID, String> online, boolean moderator, boolean hidden) {}

    private record Callee(Person person, boolean blocked) {}

    private record Party(Chat chat, List<UUID> members) {}

    /** @param page null if there is nothing to show. @param images files of the photos the mod does not have yet */
    private record Loaded(PhonePage page, Map<Long, byte[]> images, int unread, List<UUID> toldSeen) {}

    private final BreadlandPlugin plugin;
    private final PhoneManager phones;
    private final PhoneStore store;
    private final PhoneMedia media;
    private final Map<UUID, Long> lastSent = new HashMap<>();
    private final Map<UUID, Long> lastReaction = new HashMap<>();
    /** Who has been told to type, and where: the end of it comes when the phone may be closed already. */
    private final Map<UUID, Long> typing = new HashMap<>();
    private int maxLength;
    private int maxMembers;
    private int requestLimit;
    private long cooldownMillis;

    PhoneSocial(BreadlandPlugin plugin, PhoneManager phones, PhoneStore store) {
        this.plugin = plugin;
        this.phones = phones;
        this.store = store;
        this.media = new PhoneMedia(phones, this);
    }

    public void load(FileConfiguration config) {
        maxLength = Math.clamp(config.getInt("chat.max-length"), 1, 1000);
        maxMembers = Math.max(2, config.getInt("chat.max-group-members"));
        requestLimit = Math.max(1, config.getInt("chat.request-messages"));
        cooldownMillis = config.getLong("chat.cooldown-millis");
        media.load(config);
    }

    // --- Players come and go ---

    public void onJoin(Player player) {
        UUID id = player.getUniqueId();
        String name = player.getName();
        query(db -> {
            db.savePlayer(id, name);
            return db.countUnread(id);
        }, unread -> {
            if (!player.isOnline()) return;
            phones.setUnread(player, unread);
            if (unread == 0) return;
            // Right after joining the message would drown among the others
            plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                int now = phones.getUnread(player);
                if (player.isOnline() && now > 0 && phones.canNotify(player)) {
                    phones.sendMessage(player, "missed", "%count%", String.valueOf(now));
                }
            }, 60L);
        });
    }

    public void onQuit(Player player) {
        lastSent.remove(player.getUniqueId());
        lastReaction.remove(player.getUniqueId());
        typing.remove(player.getUniqueId());
        media.forget(player.getUniqueId());
    }

    static boolean isModerator(Player player) {
        return player.hasPermission("breadland.phone.moderate");
    }

    PhoneMedia media() {
        return media;
    }

    // --- Screens ---

    public static boolean handles(String screen) {
        String name = screen.split("/")[0];
        return screen.equals(PhoneManager.LOCK) || SCREENS.contains(name) || PhoneMedia.SCREENS.contains(name)
            || isPage(screen, CHATS) || isPage(screen, CONTACTS) || isPage(screen, CALLS) || isPage(screen, PhoneMedia.PHOTOS) || isPage(screen, PhoneMedia.BLOG) || isPage(screen, PhoneMedia.CLIPS);
    }

    static boolean isPage(String screen, String base) {
        return screen.equals(base) || screen.startsWith(base + "/");
    }

    /** Reads the screen from the database and shows it a moment later, unless the player has gone somewhere else. */
    void open(Player player, String screen, Notice notice, BooleanSupplier isWanted, Consumer<PhonePage> onReady) {
        if (!store.isOpen()) {
            onReady.accept(screen.equals(PhoneManager.LOCK) ? new LockPage(List.of()) : offline());
            return;
        }

        Viewer viewer = viewer(player);
        LongPredicate isKnown = image -> phones.getMod().hasImage(player, image);
        query(db -> {
            String[] path = screen.split("/");
            PhonePage page = page(db, viewer, path, notice);
            // Whoever has this chat open now must see that their messages are read
            List<UUID> toldSeen = List.of();
            if (page instanceof ChatPage && path[0].equals("chat") && !viewer.hidden() && db.isAccepted(viewer.id(), number(path, 1)) && db.markSeen(viewer.id(), number(path, 1))) {
                toldSeen = db.getMembers(number(path, 1)).stream().map(Person::id).filter(id -> !id.equals(viewer.id())).toList();
            }
            Map<Long, byte[]> images = new HashMap<>();
            if (page != null) for (long image : ModScreens.images(page)) images.put(image, db.media().getImage(image));
            return new Loaded(page, images, db.countUnread(viewer.id()), toldSeen);
        }, loaded -> {
            for (UUID id : loaded.toldSeen()) {
                Player other = plugin.getServer().getPlayer(id);
                String shown = other == null ? null : phones.getVisible(other);
                if (shown != null && isPage(shown, "chat/" + number(screen.split("/"), 1))) phones.showAgain(other);
            }
            if (!player.isOnline()) return;
            phones.setUnread(player, loaded.unread());
            if (!isWanted.getAsBoolean()) return;
            // Nothing there any more, for example the player has been removed from the group
            if (loaded.page() == null) {
                // A lowered phone is not raised because of it
                if (!phones.isOpen(player)) return;
                String fallback = PhoneMedia.fallback(screen);
                phones.show(player, fallback != null ? fallback : isPage(screen, CHATS) ? PhoneManager.HOME : CHATS);
                return;
            }
            loaded.images().forEach((id, file) -> {
                if (file != null && !isKnown.test(id)) phones.getMod().sendImage(player, id, file);
            });
            onReady.accept(loaded.page());
        });
    }

    Viewer viewer(Player player) {
        Map<UUID, String> online = new HashMap<>();
        for (Player other : plugin.getServer().getOnlinePlayers()) {
            // Someone in GodVanish must not be given away by the phone
            if (!other.equals(player) && player.canSee(other)) online.put(other.getUniqueId(), other.getName());
        }
        return new Viewer(player.getUniqueId(), player.getName(), online, isModerator(player), plugin.getGodVanishManager().isVanished(player));
    }

    private PhonePage page(PhoneStore db, Viewer viewer, String[] path, Notice notice) throws SQLException {
        return switch (path[0]) {
            case PhoneManager.LOCK -> new LockPage(chatRows(db.getChats(viewer.id(), true, false, LOCK_NOTIFICATIONS, 0), viewer));
            case "app" -> switch (path[1]) {
                case "messages" -> chats(db, viewer, number(path, 2), notice);
                case "calls" -> calls(db, viewer, number(path, 2));
                case "contacts" -> contacts(db, viewer, number(path, 2), notice);
                default -> media.page(db, viewer, path, notice);
            };
            case "requests" -> requests(db, viewer, number(path, 1));
            case "newcall" -> people("Кому", CALLS, null, db.getContacts(viewer.id()), viewer, "call/", "", List.of(), "newcall", number(path, 1));
            case "newchat" -> newChat(db, viewer, number(path, 1));
            case "online" -> online(db, viewer, number(path, 1));
            case "contact" -> contact(db, viewer, id(path, 1), notice);
            case "chat" -> chat(db, viewer, number(path, 1), number(path, 2));
            case "compose" -> compose(db, viewer, number(path, 1), notice);
            case "group" -> group(db, viewer, number(path, 1), number(path, 2), notice);
            case "groupadd" -> groupAdd(db, viewer, number(path, 1), number(path, 2));
            case "member" -> member(db, viewer, number(path, 1), id(path, 2));
            case "leaving" -> leaving(db, viewer, number(path, 1));
            case "newgroup" -> new InputPage("Новая группа", notice.text(), "Название", MAX_GROUP_TITLE, notice.input(), "Создать", "makegroup", "newchat");
            case "addcontact" -> new InputPage("Новый контакт", notice.text(), "Ник игрока", MAX_NAME, notice.input(), "Добавить", "savecontact", CONTACTS);
            default -> media.page(db, viewer, path, notice);
        };
    }

    private PhonePage chats(PhoneStore db, Viewer viewer, int page, Notice notice) throws SQLException {
        int size = ROWS_ON_PAGE;
        List<Summary> found = db.getChats(viewer.id(), false, true, size + 1, offset(page, size));
        List<Row> rows = new ArrayList<>();
        int requests = page == 0 ? db.countRequests(viewer.id()) : 0;
        if (requests > 0) rows.add(new Row(null, "Запросы", "Пишут не из контактов", String.valueOf(requests), 0, null, "requests"));
        List<Summary> shown = found.subList(0, Math.min(size, found.size()));
        List<Row> chats = chatRows(shown, viewer);
        for (int i = 0; i < chats.size(); i++) {
            Row row = chats.get(i);
            rows.add(new Row(row.head(), row.title(), row.subtitle(), row.side(), row.unread(), row.online(), row.action(), "pin/" + shown.get(i).chat().id(), shown.get(i).pinned()));
        }
        String note = !notice.text().isEmpty() ? notice.text() : rows.isEmpty() ? "Нажмите +, чтобы написать" : "";
        return new ListPage("Чаты", PhoneManager.HOME, "newchat", rows, note, List.of(),
            previous(CHATS, page), found.size() > size ? CHATS + "/" + (page + 1) : null);
    }

    private PhonePage requests(PhoneStore db, Viewer viewer, int page) throws SQLException {
        int size = ROWS_ON_PAGE;
        List<Summary> found = db.getRequests(viewer.id(), size + 1, offset(page, size));
        List<Row> rows = chatRows(found.subList(0, Math.min(size, found.size())), viewer);
        return new ListPage("Запросы", CHATS, null, rows, rows.isEmpty() ? "Запросов нет" : "", List.of(),
            previous("requests", page), found.size() > size ? "requests/" + (page + 1) : null);
    }

    List<Row> chatRows(List<Summary> chats, Viewer viewer) {
        List<Row> rows = new ArrayList<>();
        for (Summary each : chats) {
            Chat chat = each.chat();
            String preview = each.lastText();
            if (viewer.name().equals(each.lastSender())) preview = "Вы: " + preview;
            else if (chat.group() && each.lastSender() != null) preview = each.lastSender() + ": " + preview;
            rows.add(new Row(chat.other(), chat.title(), preview, phones.getTime().shortTime(each.lastAt()), each.unread(), null, "chat/" + chat.id()));
        }
        return rows;
    }

    private PhonePage calls(PhoneStore db, Viewer viewer, int page) throws SQLException {
        int size = ROWS_ON_PAGE;
        List<PhoneStore.CallRecord> found = db.getCalls(viewer.id(), size + 1, offset(page, size));
        List<Row> rows = new ArrayList<>();
        for (PhoneStore.CallRecord each : found.subList(0, Math.min(size, found.size()))) {
            String kind = switch (each.kind()) {
                case OUTGOING -> "Исходящий, " + PhoneCalls.clock(each.seconds());
                case INCOMING -> "Входящий, " + PhoneCalls.clock(each.seconds());
                case MISSED -> "Пропущенный";
                case UNANSWERED -> "Без ответа";
            };
            rows.add(new Row(each.peer(), each.title(), kind, phones.getTime().shortTime(each.at()), 0, null,
                each.peer() == null ? "group/" + each.chat() : "contact/" + each.peer()));
        }
        return new ListPage("Звонки", PhoneManager.HOME, "newcall", rows, rows.isEmpty() ? "Нажмите +, чтобы позвонить" : "", List.of(),
            previous(CALLS, page), found.size() > size ? CALLS + "/" + (page + 1) : null);
    }

    private PhonePage contacts(PhoneStore db, Viewer viewer, int page, Notice notice) throws SQLException {
        List<Person> contacts = db.getContacts(viewer.id());
        String note = !notice.text().isEmpty() ? notice.text() : contacts.isEmpty() ? "Здесь пока никого нет" : "";
        List<Button> buttons = List.of(new Button("Кто в сети", "online", false));
        return people("Контакты", PhoneManager.HOME, "addcontact", contacts, viewer, "contact/", note, buttons, CONTACTS, page);
    }

    private PhonePage newChat(PhoneStore db, Viewer viewer, int page) throws SQLException {
        List<Person> contacts = db.getContacts(viewer.id());
        return people("Кому", CHATS, null, contacts, viewer, "direct/", contacts.isEmpty() ? "Сначала добавьте контакты" : "",
            List.of(new Button("Новая группа", "newgroup", false)), "newchat", page);
    }

    private PhonePage online(PhoneStore db, Viewer viewer, int page) throws SQLException {
        Set<UUID> known = PhoneStore.ids(db.getContacts(viewer.id()));
        List<Person> found = viewer.online().entrySet().stream()
            .filter(entry -> !known.contains(entry.getKey()))
            .map(entry -> new Person(entry.getKey(), entry.getValue()))
            .sorted((a, b) -> a.name().compareToIgnoreCase(b.name()))
            .toList();
        return people("В сети", CONTACTS, null, found, viewer, "contact/", found.isEmpty() ? "Все, кто в сети, уже в контактах" : "", List.of(), "online", page);
    }

    private PhonePage contact(PhoneStore db, Viewer viewer, UUID id, Notice notice) throws SQLException {
        Person person = id == null || id.equals(viewer.id()) ? null : db.getPlayer(id);
        if (person == null) return null;
        boolean blocked = db.isBlocked(viewer.id(), id);
        boolean saved = db.isContact(viewer.id(), id);
        List<Button> buttons = new ArrayList<>();
        if (!blocked) buttons.add(new Button("Написать", "direct/" + id, false));
        if (!blocked) buttons.add(new Button("Позвонить", "call/" + id, false));
        if (!saved) buttons.add(new Button("В контакты", "befriend/" + id, false));
        buttons.add(blocked ? new Button("Разблокировать", "unblock/" + id, false) : new Button("Заблокировать", "block/" + id, true));
        if (saved) buttons.add(new Button("Удалить контакт", "unfriend/" + id, true));
        String note = !notice.text().isEmpty() ? notice.text() : blocked ? "Игрок заблокирован" : "";
        return new ListPage("Контакт", CONTACTS, null, List.of(personRow(person, viewer, null)), note, buttons, null, null);
    }

    private PhonePage chat(PhoneStore db, Viewer viewer, int chatId, int pages) throws SQLException {
        Chat chat = db.getChat(viewer.id(), chatId);
        if (chat == null) return null;
        db.markRead(viewer.id(), chatId);
        int size = messagesOn(pages);
        String self = "chat/" + chatId;
        List<Message> messages = db.getMessages(viewer.id(), chatId, size + 1);
        boolean hasMore = messages.size() > size;
        List<Message> shown = hasMore ? messages.subList(1, messages.size()) : messages;
        boolean accepted = db.isAccepted(viewer.id(), chatId);
        boolean direct = accepted && !chat.group() && chat.other() != null && !db.isBlocked(viewer.id(), chat.other());
        PhonePage.Header header = new PhonePage.Header(chat.group() ? null : chat.other(), chat.group() ? null : viewer.online().containsKey(chat.other()),
            chat.group() ? accepted ? "callgroup/" + chatId : null : direct ? "voicecall/" + chat.other() : null,
            direct && phones.getCalls().hasVideo() ? "call/" + chat.other() : null, chat.group() ? null : db.getKey(viewer.id()), chat.group() ? null : db.getKey(chat.other()));
        String question = accepted ? null : chat.group() ? "Вас добавил в группу игрок не из контактов" : "Этого игрока нет в ваших контактах";
        List<Button> answers = accepted ? List.of() : List.of(new Button("Принять", "acceptrequest/" + chatId, false), new Button("Удалить", "declinerequest/" + chatId, true));
        String sentStatus = !chat.group() && chat.other() != null && !db.isAccepted(chat.other(), chatId) ? "Запрос отправлен" : "Отправлено";
        return new ChatPage(chat.title(), accepted ? CHATS : "requests", chat.group() ? "group/" + chatId : "contact/" + chat.other(), "send/" + chatId, "Сообщение", maxLength,
            "attach/" + chatId, chat.group(), lines(shown, "shot/" + chatId + "/", chatId, statuses(shown, viewer.id(), chat.group(), sentStatus, db.getSeen(viewer.id(), chatId)),
                shown.isEmpty() ? Map.of() : db.reactions().of(viewer.id(), chatId, shown.getFirst().id())),
            older(self, pages, hasMore), header, db.reactions().isAllowed(viewer.id(), chatId) ? "react/" + chatId + "/" : null, question, answers,
            accepted && (chat.group() || direct && db.isAccepted(chat.other(), chatId)) ? phones.getVoices().maxSeconds() : 0);
    }

    /** What to write under our messages: under the last one that was read, and under the last one if it was not. */
    private Map<Long, String> statuses(List<Message> messages, UUID self, boolean group, String sent, List<PhoneStore.Seen> seen) {
        Map<Long, String> result = new HashMap<>();
        List<Message> mine = messages.stream().filter(message -> self.equals(message.sender())).toList();
        if (mine.isEmpty()) return result;
        Message last = mine.getLast();
        long readers = seen.stream().filter(each -> each.has(last.id())).count();
        if (group) {
            result.put(last.id(), readers == 0 ? "Отправлено" : "Прочитали: " + readers);
            return result;
        }
        if (readers == 0) result.put(last.id(), sent);
        if (seen.isEmpty()) return result;
        PhoneStore.Seen other = seen.getFirst();
        mine.reversed().stream().filter(message -> other.has(message.id())).findFirst()
            .ifPresent(message -> result.put(message.id(), other.at() < message.at() ? "Прочитано" : "Прочитано " + phones.getTime().shortTime(other.at())));
        return result;
    }

    /** @param toSender where a tap on a text leads, null for nowhere. @param toPhoto the same for a photo. @param chat where to come back from a post in a message. @param statuses by the message */
    private List<PhonePage.Line> lines(List<Message> messages, String toPhoto, long chat, Map<Long, String> statuses, Map<Long, List<PhoneReactionStore.Reaction>> reactions) {
        List<PhonePage.Line> lines = new ArrayList<>();
        long previous = 0;
        for (Message message : messages) {
            String action = message.image() != 0 ? toPhoto + message.id() : null;
            List<PhonePage.Reaction> shown = reactions.getOrDefault(message.id(), List.of()).stream().map(each -> new PhonePage.Reaction(each.kind(), each.count(), each.mine())).toList();
            lines.add(new PhonePage.Line(message.sender(), message.senderName(), message.text(),
                message.at() - previous > SILENCE_MILLIS ? phones.getTime().messageTime(message.at()) : null, message.image(), action, statuses.get(message.id()),
                share(message.post(), chat), message.sender() == null ? 0 : message.id(), shown, message.secret(), message.voice()));
            previous = message.at();
        }
        return lines;
    }

    private static PhonePage.Share share(PhoneStore.SharedPost post, long chat) {
        if (post == null) return null;
        if (post.author() == null) return new PhonePage.Share(null, null, null, post.video(), null);
        String text = post.text().length() > 90 ? post.text().substring(0, post.text().offsetByCodePoints(0, Math.min(80, post.text().codePointCount(0, post.text().length())))) + "..." : post.text();
        return new PhonePage.Share(post.author(), post.authorName(), text, post.video(), "post/" + post.id() + "/" + chat);
    }

    static int messagesOn(int pages) {
        return MESSAGES_ON_PAGE * (Math.min(pages, MAX_PAGES) + 1);
    }

    static String older(String self, int pages, boolean hasMore) {
        return hasMore && pages < MAX_PAGES ? self + "/" + (pages + 1) : null;
    }

    private PhonePage compose(PhoneStore db, Viewer viewer, int chatId, Notice notice) throws SQLException {
        Chat chat = db.getChat(viewer.id(), chatId);
        return chat == null ? null
            : new InputPage(chat.title(), notice.text(), "Сообщение", maxLength, notice.input(), "Отправить", "send/" + chatId, "chat/" + chatId);
    }

    private PhonePage group(PhoneStore db, Viewer viewer, int chatId, int page, Notice notice) throws SQLException {
        Chat chat = groupOf(db, viewer, chatId);
        if (chat == null) return null;
        List<Button> buttons = List.of(new Button("Позвонить", "callgroup/" + chatId, false), new Button("Добавить", "groupadd/" + chatId, false), new Button("Выйти из группы", "leaving/" + chatId, true));
        return people(chat.title(), "chat/" + chatId, null, db.getMembers(chatId), viewer, "member/" + chatId + "/", notice.text(), buttons, "group/" + chatId, page);
    }

    private PhonePage groupAdd(PhoneStore db, Viewer viewer, int chatId, int page) throws SQLException {
        if (groupOf(db, viewer, chatId) == null) return null;
        Set<UUID> members = PhoneStore.ids(db.getMembers(chatId));
        List<Person> people = db.getContacts(viewer.id()).stream().filter(person -> !members.contains(person.id())).toList();
        return people("Добавить", "group/" + chatId, null, people, viewer, "add/" + chatId + "/", people.isEmpty() ? "Добавлять некого" : "",
            List.of(), "groupadd/" + chatId, page);
    }

    private PhonePage member(PhoneStore db, Viewer viewer, int chatId, UUID id) throws SQLException {
        Chat chat = groupOf(db, viewer, chatId);
        Person person = id == null ? null : db.getPlayer(id);
        if (chat == null || person == null) return null;
        List<Button> buttons = new ArrayList<>();
        if (!id.equals(viewer.id())) {
            buttons.add(new Button("Контакт", "contact/" + id, false));
            if (viewer.id().equals(chat.owner())) buttons.add(new Button("Исключить", "kick/" + chatId + "/" + id, true));
        }
        return new ListPage(chat.title(), "group/" + chatId, null, List.of(personRow(person, viewer, null)),
            id.equals(chat.owner()) ? "Создатель группы" : "", buttons, null, null);
    }

    private PhonePage leaving(PhoneStore db, Viewer viewer, int chatId) throws SQLException {
        Chat chat = groupOf(db, viewer, chatId);
        return chat == null ? null : new ListPage(chat.title(), "group/" + chatId, null, List.of(), "Выйти из группы?",
            List.of(new Button("Выйти", "leave/" + chatId, true), new Button("Остаться", "group/" + chatId, false)), null, null);
    }

    private static Chat groupOf(PhoneStore db, Viewer viewer, int chatId) throws SQLException {
        Chat chat = db.getChat(viewer.id(), chatId);
        return chat != null && chat.group() ? chat : null;
    }

    static ListPage people(String title, String back, String plus, List<Person> people, Viewer viewer, String action,
                                   String note, List<Button> buttons, String self, int page) {
        int size = ROWS_ON_PAGE;
        int from = Math.min(offset(page, size), people.size());
        int to = Math.min(from + size, people.size());
        List<Row> rows = people.subList(from, to).stream().map(person -> personRow(person, viewer, action + person.id())).toList();
        return new ListPage(title, back, plus, rows, note, buttons, previous(self, page), to < people.size() ? self + "/" + (page + 1) : null);
    }

    private static Row personRow(Person person, Viewer viewer, String action) {
        boolean online = person.id().equals(viewer.id()) || viewer.online().containsKey(person.id());
        return new Row(person.id(), person.name(), online ? "в сети" : "не в сети", "", 0, online, action);
    }

    private static String previous(String self, int page) {
        return page > 0 ? self + "/" + (page - 1) : null;
    }

    // --- Buttons ---

    /** @return false if it is not something this class does */
    public boolean click(Player player, String path, String input) {
        String[] parts = path.split("/");
        int chatId = number(parts, 1);
        UUID self = player.getUniqueId();
        if (!store.isOpen()) return false;
        if (media.click(player, parts, input)) return true;
        switch (parts[0]) {
            case "send" -> send(player, chatId, clean(input, maxLength));
            case "sendsecret" -> sendSecret(player, chatId, input);
            case "react" -> react(player, chatId, number(parts, 2), number(parts, 3));
            case "pin" -> act(player, db -> db.togglePin(self, chatId, MAX_PINNED), status ->
                phones.show(player, CHATS, Notice.of(status == Status.FULL ? "Закрепить можно не больше " + MAX_PINNED + " чатов" : "")));
            case "acceptrequest" -> act(player, db -> {
                db.accept(self, chatId);
                return true;
            }, done -> phones.show(player, "chat/" + chatId));
            case "declinerequest" -> act(player, db -> {
                db.decline(self, chatId);
                return true;
            }, done -> phones.show(player, "requests"));
            case "makegroup" -> {
                String title = clean(input, MAX_GROUP_TITLE);
                if (title.isEmpty()) phones.show(player, "newgroup", Notice.of("Введите название"));
                // A second tap on the same button is not another group
                else if (phones.getCooldowns().pass(self, "makegroup", 2000)) act(player, db -> java.util.Optional.ofNullable(db.createGroup(self, title)), chat -> {
                    if (chat.isPresent()) phones.show(player, "group/" + chat.get().id());
                    else phones.show(player, "newgroup", new Notice("У вас уже " + PhoneStore.MAX_OWN_GROUPS + " групп", title));
                });
            }
            case "savecontact" -> {
                String name = clean(input, MAX_NAME);
                act(player, db -> {
                    Person person = db.findPlayer(name);
                    return person == null ? Status.NOT_FOUND : db.addContact(self, person.id());
                }, status -> {
                    if (status == Status.OK) phones.show(player, CONTACTS, Notice.of("Добавлен контакт: " + name));
                    else phones.show(player, "addcontact", new Notice(status == Status.ALREADY ? "Этот контакт уже есть" : "Игрок не найден", name));
                });
            }
            case "direct" -> withPerson(parts, 1, other ->
                act(player, db -> db.openDirectChat(self, other), chat -> phones.show(player, chat == null ? CONTACTS : "chat/" + chat.id())));
            case "call", "voicecall" -> withPerson(parts, 1, other -> act(player, db -> new Callee(db.getPlayer(other), db.isBlocked(self, other) || db.isBlocked(other, self)), callee -> {
                if (callee.person() == null || other.equals(self)) phones.show(player, CONTACTS);
                else phones.getCalls().callPlayer(player, other, callee.person().name(), callee.blocked(), parts[0].equals("call"));
            }));
            case "callgroup" -> act(player, db -> {
                Chat chat = db.getChat(self, chatId);
                if (chat == null || !chat.group()) return null;
                List<UUID> members = new ArrayList<>();
                for (Person member : db.getMembers(chatId)) {
                    if (!member.id().equals(self) && !db.isBlocked(self, member.id()) && !db.isBlocked(member.id(), self) && db.isAccepted(member.id(), chatId)) members.add(member.id());
                }
                return new Party(chat, members);
            }, party -> {
                if (party == null) phones.show(player, CHATS);
                else phones.getCalls().callGroup(player, chatId, party.chat().title(), party.members());
            });
            case "befriend" -> withPerson(parts, 1, other -> act(player, db -> db.addContact(self, other), status -> phones.show(player, "contact/" + other)));
            case "unfriend" -> withPerson(parts, 1, other -> act(player, db -> {
                db.removeContact(self, other);
                return true;
            }, done -> phones.show(player, CONTACTS)));
            case "block", "unblock" -> withPerson(parts, 1, other -> act(player, db -> {
                db.setBlocked(self, other, parts[0].equals("block"));
                return true;
            }, done -> phones.show(player, "contact/" + other)));
            case "add" -> withPerson(parts, 2, other -> {
                if (phones.getCooldowns().pass(self, "add", 300)) act(player, db -> db.addToGroup(self, chatId, other, maxMembers), status ->
                phones.show(player, "group/" + chatId, Notice.of(switch (status) {
                    case OK, ALREADY -> "";
                    case FULL -> "В группе нет мест";
                    case TOO_MANY -> "Дождитесь ответа тех, кого вы уже позвали";
                    default -> "Этого игрока нельзя добавить";
                })));
            });
            case "kick" -> withPerson(parts, 2, other -> remove(player, chatId, other, "group/" + chatId));
            case "leave" -> remove(player, chatId, self, CHATS);
            default -> {
                return false;
            }
        }
        return true;
    }

    /** Out of the group, and out of its talk too, even if the phone has been put away meanwhile. */
    private void remove(Player player, int chatId, UUID who, String next) {
        UUID self = player.getUniqueId();
        query(db -> db.removeFromGroup(self, chatId, who), status -> {
            if (status == Status.OK) phones.getCalls().leaveGroup(who, chatId);
            if (phones.isOpen(player)) phones.show(player, next);
        }, () -> tellFailed(player));
    }

    /** Those who read this chat now see the reaction at once; nobody is disturbed because of it. */
    private void react(Player player, int chatId, int message, int kind) {
        long now = System.currentTimeMillis();
        if (now - lastReaction.getOrDefault(player.getUniqueId(), 0L) < REACTION_PAUSE) return;
        lastReaction.put(player.getUniqueId(), now);
        UUID self = player.getUniqueId();
        query(db -> db.reactions().toggle(self, chatId, message, kind) ? db.getMembers(chatId).stream().map(Person::id).toList() : List.<UUID>of(), members -> {
            for (UUID id : members) {
                Player reader = plugin.getServer().getPlayer(id);
                String screen = reader == null ? null : phones.getVisible(reader);
                if (screen != null && isPage(screen, "chat/" + chatId)) phones.showAgain(reader);
            }
        });
    }

    private void send(Player player, int chatId, String text) {
        String compose = "compose/" + chatId;
        if (text.isEmpty()) {
            phones.show(player, compose, Notice.of("Введите сообщение"));
            return;
        }
        if (!passCooldown(player)) {
            phones.show(player, compose, new Notice("Не так быстро", text));
            return;
        }

        UUID self = player.getUniqueId();
        String name = player.getName();
        query(db -> db.send(self, chatId, text, 0, 0, requestLimit), sent -> {
            // The message is delivered even if the sender has left or put the phone away meanwhile
            if (sent.status() == Status.OK) deliver(sent, self, name, text);
            if (!phones.isOpen(player)) return;
            switch (sent.status()) {
                case OK -> phones.show(player, "chat/" + chatId);
                case BLOCKED_BY_YOU -> phones.show(player, compose, new Notice("Вы заблокировали этого игрока", text));
                case BLOCKED -> phones.show(player, compose, new Notice("Сообщение не доставлено", text));
                case WAIT -> phones.show(player, compose, new Notice(WAIT, text));
                case KEY -> unsent(player, chatId, "Чат теперь зашифрован, отправьте ещё раз");
                default -> phones.show(player, CHATS);
            }
        });
    }

    /** @param input the locked text in Base64. What is in it only the mods of the two know */
    private void sendSecret(Player player, int chatId, String input) {
        byte[] secret = PhoneSecrets.read(input);
        if (secret == null) return;
        if (!passCooldown(player)) {
            unsent(player, chatId, "Не так быстро");
            return;
        }
        UUID self = player.getUniqueId();
        String name = player.getName();
        query(db -> db.sendSecret(self, chatId, secret, requestLimit), sent -> {
            if (sent.status() == Status.OK) deliver(sent, self, name, "Новое сообщение");
            if (!phones.isOpen(player)) return;
            switch (sent.status()) {
                case OK -> phones.show(player, "chat/" + chatId);
                case BLOCKED_BY_YOU -> unsent(player, chatId, "Вы заблокировали этого игрока");
                case BLOCKED -> unsent(player, chatId, "Сообщение не доставлено");
                case WAIT -> unsent(player, chatId, WAIT);
                case KEY -> unsent(player, chatId, "Ключ сменился, нажмите «Шифр.»");
                default -> phones.show(player, CHATS);
            }
        });
    }

    /** The server does not have the text to give it back, but the mod does: it returns it to the field. */
    private void unsent(Player player, int chatId, String why) {
        phones.show(player, "chat/" + chatId);
        phones.getMod().notify(player, null, 3, "Не отправлено", why, "unsent");
    }

    /** Those who have a chat with this player open will see the new key when they open it again or write. */
    void setKey(Player player, byte[] key, boolean replace) {
        UUID self = player.getUniqueId();
        query(db -> db.setKey(self, key, replace), changed -> {
            String screen = phones.getScreen(player);
            if (changed && player.isOnline() && screen != null && isPage(screen, "chat")) phones.show(player, screen);
        });
    }

    void sendPhoto(Player player, int photoId, int chatId) {
        if (isTooSoon(player)) return;
        UUID self = player.getUniqueId();
        String name = player.getName();
        query(db -> {
            PhoneMediaStore.Photo photo = db.media().getPhoto(self, photoId);
            return photo == null ? Sent.failed(Status.NOT_FOUND) : db.send(self, chatId, "", photo.image(), 0, requestLimit);
        }, sent -> {
            if (sent.status() == Status.OK) deliver(sent, self, name, "Фото");
            if (!phones.isOpen(player)) return;
            if (sent.status() == Status.OK) phones.show(player, "chat/" + chatId);
            else phones.show(player, "photo/" + photoId, Notice.of(sent.status() == Status.TEXT_ONLY ? "Фото можно отправить, когда игрок примет запрос" : "Фото не доставлено"));
        });
    }

    /** @param onDone gets the answer in the main thread, also if the player has left */
    void sendVoice(Player player, int chatId, byte[] file, long maxOwn, long maxAll, Consumer<Status> onDone) {
        UUID self = player.getUniqueId();
        String name = player.getName();
        query(db -> db.sendVoice(self, chatId, file, requestLimit, maxOwn, maxAll), sent -> {
            onDone.accept(sent.status());
            if (sent.status() != Status.OK) return;
            deliver(sent, self, name, "Голосовое сообщение");
            // The recording goes on its way for a second or two: the player may be reading something else by now
            String screen = player.isOnline() ? phones.getVisible(player) : null;
            if (screen != null && isPage(screen, "chat/" + chatId)) phones.showAgain(player);
        }, () -> onDone.accept(Status.NOT_FOUND));
    }

    /** Tells the others in the chat that somebody types there. Nobody learns it from a player in GodVanish. */
    void types(Player player, int what, long chat) {
        UUID self = player.getUniqueId();
        if (what == ModProtocol.TYPES_NOTHING) {
            Long before = typing.remove(self);
            if (before == null || before != chat) return;
        } else {
            String screen = phones.getScreen(player);
            if (screen == null || !isPage(screen, "chat/" + chat) || plugin.getGodVanishManager().isVanished(player)) return;
            typing.put(self, chat);
        }
        String name = player.getName();
        query(db -> db.getTypingReaders(self, chat), readers -> {
            for (UUID id : readers) {
                Player reader = plugin.getServer().getPlayer(id);
                if (reader != null && reader.canSee(player)) phones.getMod().showTyping(reader, chat, self, name, what);
            }
        });
    }

    private static final String WAIT = "Дождитесь, пока игрок примет запрос";

    /** Sends a post of the blog or a video. @param other a player without a chat yet, null to send to the chat */
    void sendPost(Player player, long postId, long chatId, UUID other) {
        if (isTooSoon(player)) return;
        UUID self = player.getUniqueId();
        String name = player.getName();
        record Answer(Sent sent, long chat, boolean video) {}
        query(db -> {
            PhoneMediaStore.Post post = db.media().getPost(self, postId);
            if (post == null) return new Answer(Sent.failed(Status.NOT_FOUND), 0, false);
            Chat chat = other == null ? db.getChat(self, chatId) : db.openDirectChat(self, other);
            boolean video = post.clip() != null;
            return chat == null ? new Answer(Sent.failed(Status.NOT_FOUND), 0, video) : new Answer(db.send(self, chat.id(), "", 0, postId, requestLimit), chat.id(), video);
        }, answer -> {
            Status status = answer.sent().status();
            if (status == Status.OK) deliver(answer.sent(), self, name, answer.video() ? "TikTok" : "Запись из блога");
            if (!phones.isOpen(player)) return;
            if (status == Status.OK) phones.show(player, "chat/" + answer.chat());
            else phones.show(player, "sharepost/" + postId, Notice.of(status == Status.WAIT ? WAIT : "Не доставлено"));
        });
    }

    /** The same as {@link #passCooldown}, but the player is told: a photo that is silently not sent looks like a broken button. */
    boolean isTooSoon(Player player) {
        if (passCooldown(player)) return false;
        phones.getMod().notify(player, null, 3, "Не отправлено", "Не так быстро, нажмите ещё раз", null);
        return true;
    }

    /** Messages, posts and comments share one limit. @return false if it is too soon */
    boolean passCooldown(Player player) {
        long now = System.currentTimeMillis();
        if (now - lastSent.getOrDefault(player.getUniqueId(), 0L) < cooldownMillis) return false;
        lastSent.put(player.getUniqueId(), now);
        return true;
    }

    /** Those who are not online will find the message when they join: it is unread in the database. */
    private void deliver(Sent sent, UUID sender, String senderName, String text) {
        String from = sent.chat().group() ? senderName + " (" + sent.chat().title() + ")" : senderName;
        sent.unread().forEach((id, unread) -> {
            Player player = plugin.getServer().getPlayer(id);
            if (player == null) return;
            phones.setUnread(player, unread);
            boolean request = sent.requests().contains(id);

            // The chat on a lowered phone is in sight too
            String screen = phones.getVisible(player);
            boolean reading = screen != null && isPage(screen, "chat/" + sent.chat().id());
            if (reading || PhoneManager.LOCK.equals(screen) || PhoneManager.HOME.equals(screen) || CHATS.equals(screen) || "requests".equals(screen)) phones.showAgain(player);
            // A stranger is heard once
            if (reading || !phones.canNotify(player)) return;
            if (!request) phones.notifyMessage(player, sender, from, text, "chat/" + sent.chat().id());
            else if (sent.first()) phones.notifyMessage(player, sender, from, "Хочет написать вам: Чаты → Запросы", "requests");
        });
    }

    // --- Helpers ---

    /** Runs a query, then goes on in the main thread. */
    <T> void query(PhoneStore.Query<T> query, Consumer<T> onDone) {
        query(query, onDone, () -> { });
    }

    /** @param onFail is called in the main thread instead, if the database does not work */
    <T> void query(PhoneStore.Query<T> query, Consumer<T> onDone, Runnable onFail) {
        store.run(query, result -> inMain(() -> onDone.accept(result)), () -> inMain(onFail));
    }

    private void inMain(Runnable action) {
        if (plugin.isEnabled()) plugin.getServer().getScheduler().runTask(plugin, action);
    }

    /** For a screen: if the database does not work, the player sees it instead of a phone that does not answer. */
    <T> void load(Player player, BooleanSupplier isWanted, PhoneStore.Query<T> query, Consumer<T> onDone, Consumer<PhonePage> onReady) {
        query(query, onDone, () -> {
            if (player.isOnline() && isWanted.getAsBoolean()) onReady.accept(offline());
        });
    }

    private static PhonePage offline() {
        return new ListPage("Нет сети", PhoneManager.HOME, null, List.of(), "Связь недоступна", List.of(), null, null);
    }

    void tellFailed(Player player) {
        if (player.isOnline()) phones.getMod().notify(player, null, 3, "Нет связи", "Не получилось, попробуйте ещё раз", null);
    }

    /** A query made by a button: its result only matters while the phone is still open. */
    <T> void act(Player player, PhoneStore.Query<T> query, Consumer<T> onDone) {
        query(query, result -> {
            if (phones.isOpen(player)) onDone.accept(result);
        }, () -> tellFailed(player));
    }

    static void withPerson(String[] path, int index, Consumer<UUID> action) {
        UUID id = id(path, index);
        if (id != null) action.accept(id);
    }

    /** Everything in a path comes from the client, so it may be missing or not a number. */
    static int number(String[] path, int index) {
        if (index >= path.length) return 0;
        try {
            return Math.max(0, Integer.parseInt(path[index]));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Where a page of a list begins. The number of the page may be as large as they like. */
    static int offset(int page, int size) {
        return (int) Math.min((long) page * size, Integer.MAX_VALUE / 2);
    }

    static UUID id(String[] path, int index) {
        if (index >= path.length) return null;
        try {
            return UUID.fromString(path[index]);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }

    /** One line without color codes, control characters and the private characters the phone itself is drawn with. */
    static String clean(String text, int maxLength) {
        return clean(text, maxLength, false).strip();
    }

    /** The same, but the lines stay, and so do the spaces at the end: it may be saved in the middle of typing. */
    static String cleanLines(String text, int maxLength) {
        return clean(text, maxLength, true);
    }

    private static String clean(String text, int maxLength, boolean lines) {
        if (text == null) return "";
        StringBuilder result = new StringBuilder();
        text.codePoints().forEach(code -> {
            int type = Character.getType(code);
            if (lines && code == '\n') result.append('\n');
            else if (Character.isWhitespace(code)) result.append(' ');
            else if (code != '§' && type != Character.CONTROL && type != Character.FORMAT && type != Character.PRIVATE_USE
                && type != Character.SURROGATE && type != Character.UNASSIGNED) result.appendCodePoint(code);
        });
        String line = lines ? result.toString() : result.toString().strip();
        if (line.length() <= maxLength) return line;
        int end = Character.isHighSurrogate(line.charAt(maxLength - 1)) ? maxLength - 1 : maxLength;
        return line.substring(0, end);
    }
}
