package me.tedecti.phone;

import me.tedecti.BreadlandPlugin;
import me.tedecti.phone.PhonePage.Block;
import me.tedecti.phone.PhonePage.DocumentPage;
import me.tedecti.phone.PhonePage.InputPage;
import me.tedecti.phone.PhonePage.SoonPage;
import me.tedecti.phone.PhonePage.Thumbnail;
import me.tedecti.phone.PhoneReportStore.Form;
import me.tedecti.phone.PhoneReportStore.Report;
import me.tedecti.phone.PhoneReportStore.Status;
import me.tedecti.phone.PhoneSocial.Notice;
import org.bukkit.Location;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * The app for complaints. A player fills in a form, which stays here until it is sent, and sees what has become of each
 * complaint. Whoever has the right can also look through all of them, answer and choose a status.
 *
 * <p>Screens: app/reports/&lt;page&gt;, report/new, report/category, report/photos/&lt;page&gt;, report/rules, report/kinds,
 * report/view/&lt;number&gt;, report/shot/&lt;number&gt;/&lt;which photo&gt;, report/queue/&lt;status&gt;/&lt;page&gt;,
 * reportedit/&lt;field&gt;, reportreply/&lt;number&gt;.</p>
 */
class PhoneReports {
    static final String APP = "app/reports";
    private static final String NEW = "report/new", ADMIN = "breadland.phone.reports";
    private static final int ON_PAGE = 12, PHOTOS_ON_PAGE = 6, MIN_TEXT = 15, MAX_REPLY = 300;

    /** What is typed into the form. */
    private enum Field {
        TARGET("Ник нарушителя", 32), TEXT("Что произошло", 1000), HAPPENED("Дата и время", 60), PLACE("Координаты", 80), LINKS("Ссылки на доказательства", 300);

        final String title;
        final int length;

        Field(String title, int length) {
            this.title = title;
            this.length = length;
        }

        static Field of(String name) {
            for (Field field : values()) if (field.name().equals(name)) return field;
            return null;
        }

        String in(Form form) {
            return switch (this) {
                case TARGET -> form.target();
                case TEXT -> form.text();
                case HAPPENED -> form.happened();
                case PLACE -> form.place();
                case LINKS -> form.links();
            };
        }

        Form put(Form form, String value) {
            return new Form(form.category(), this == TARGET ? value : form.target(), this == TEXT ? value : form.text(), this == HAPPENED ? value : form.happened(),
                this == PLACE ? value : form.place(), this == LINKS ? value : form.links(), form.images());
        }
    }

    private record Category(String name, String about) {}

    private final BreadlandPlugin plugin;
    private final PhoneManager phones;
    private final PhoneSocial social;
    /** Not sent yet. Kept when the player leaves, until the server stops. */
    private final Map<UUID, Form> drafts = new HashMap<>();
    /** The app is there, but only says that it will work later. Nothing is lost: what was sent before stays in the database. */
    private boolean enabled, comingSoon;
    private int perDay, maxPhotos;
    private List<String> rules = List.of();
    private List<Category> categories = List.of(), statuses = List.of();

    PhoneReports(BreadlandPlugin plugin, PhoneManager phones, PhoneSocial social) {
        this.plugin = plugin;
        this.phones = phones;
        this.social = social;
    }

    void load(FileConfiguration config) {
        enabled = config.getBoolean("reports.enabled");
        comingSoon = config.getBoolean("reports.coming-soon");
        perDay = Math.max(1, config.getInt("reports.per-day"));
        maxPhotos = Math.clamp(config.getInt("reports.max-photos"), 0, 8);
        rules = List.copyOf(config.getStringList("reports.rules"));
        categories = named(config, "reports.categories");
        statuses = named(config, "reports.statuses");
    }

    private static List<Category> named(FileConfiguration config, String path) {
        List<Category> result = new ArrayList<>();
        for (Map<?, ?> each : config.getMapList(path)) {
            if (each.get("name") != null) result.add(new Category(each.get("name").toString(), each.get("about") == null ? "" : each.get("about").toString()));
        }
        return List.copyOf(result);
    }

    private static boolean isAdmin(Player player) {
        return player.hasPermission(ADMIN);
    }

    // --- Screens ---

    static boolean handles(String screen) {
        return screen.equals(APP) || screen.startsWith(APP + "/") || screen.startsWith("report/") || screen.startsWith("reportedit/") || screen.startsWith("reportreply/");
    }

    void open(Player player, String screen, Notice notice, BooleanSupplier isWanted, Consumer<PhonePage> onReady) {
        if (!enabled) {
            onReady.accept(new DocumentPage("Жалобы", PhoneManager.HOME, null, List.of(Block.text("Приём жалоб выключен на этом сервере"))));
            return;
        }
        if (comingSoon) {
            onReady.accept(new SoonPage("reports", "Жалобы"));
            return;
        }
        UUID self = player.getUniqueId();
        // A player sees only their own complaints
        boolean admin = isAdmin(player);
        Form draft = drafts.getOrDefault(self, Form.EMPTY);
        String[] path = screen.split("/");
        record Loaded(PhonePage page, Map<Long, byte[]> images) {}
        social.load(player, isWanted, db -> {
            PhonePage page = page(db, self, admin, path, draft, notice);
            Map<Long, byte[]> images = new HashMap<>();
            if (page != null) for (long image : ModScreens.images(page)) images.put(image, db.media().getImage(image));
            return new Loaded(page, images);
        }, loaded -> {
            if (!player.isOnline() || !isWanted.getAsBoolean()) return;
            if (loaded.page() == null) {
                phones.show(player, screen.equals(APP) ? PhoneManager.HOME : APP);
                return;
            }
            loaded.images().forEach((id, file) -> {
                if (file != null && !phones.getMod().hasImage(player, id)) phones.getMod().sendImage(player, id, file);
            });
            onReady.accept(loaded.page());
        }, onReady);
    }

    private PhonePage page(PhoneStore db, UUID self, boolean admin, String[] path, Form draft, Notice notice) throws SQLException {
        String second = path.length > 1 ? path[1] : "";
        int number = PhoneSocial.number(path, 2);
        return switch (path[0]) {
            case "app" -> main(db, self, admin, number, notice);
            case "reportedit" -> edit(Field.of(second), draft, notice);
            case "reportreply" -> {
                Report report = !admin ? null : db.reports().get(PhoneSocial.number(path, 1), self, admin);
                yield report == null ? null : new InputPage("Ответ", notice.text(), "Ответ игроку", MAX_REPLY, report.reply(), "Сохранить",
                    "reportanswer/" + report.id(), "report/view/" + report.id());
            }
            default -> switch (second) {
                case "new" -> form(draft, notice);
                case "category" -> choose(draft);
                case "photos" -> photos(db, self, draft, number);
                case "rules" -> rules();
                case "kinds" -> new DocumentPage("Категории", APP, null, categories.stream().map(each -> Block.card(each.name(), each.about(), null, null, 0)).toList());
                case "view" -> view(db, self, admin, number, notice);
                case "shot" -> {
                    Report report = db.reports().get(number, self, admin);
                    int which = PhoneSocial.number(path, 3);
                    String here = "report/shot/" + number + "/";
                    yield report == null || which >= report.form().images().size() ? null : new PhonePage.PhotoPage("Доказательство " + (which + 1), "report/view/" + number,
                        report.form().images().get(which), "", List.of(), which > 0 ? here + (which - 1) : null, which + 1 < report.form().images().size() ? here + (which + 1) : null);
                }
                case "queue" -> !admin ? null : queue(db, Status.of(path.length > 2 ? path[2] : ""), PhoneSocial.number(path, 3));
                default -> null;
            };
        };
    }

    private PhonePage main(PhoneStore db, UUID self, boolean admin, int page, Notice notice) throws SQLException {
        List<Block> blocks = new ArrayList<>();
        if (!notice.text().isEmpty()) blocks.add(Block.notice(notice.text()));
        if (page == 0) {
            blocks.add(Block.button("Подать жалобу", NEW));
            if (admin) {
                int waiting = db.reports().count(Status.PENDING);
                blocks.add(Block.button("Рассмотреть" + (waiting > 0 ? " (" + waiting + ")" : ""), "report/queue/PENDING"));
            }
            blocks.add(Block.card("Правила раздела", "Прочитайте перед подачей", null, "report/rules", 0));
            blocks.add(Block.card("Категории обращений", "Что куда относится", null, "report/kinds", 0));
        }
        List<Report> own = db.reports().of(self, ON_PAGE + 1, PhoneSocial.offset(page, ON_PAGE));
        blocks.add(Block.heading("Мои жалобы"));
        if (own.isEmpty()) blocks.add(Block.text("Вы ещё не подавали жалоб"));
        for (Report report : own.subList(0, Math.min(ON_PAGE, own.size()))) {
            blocks.add(Block.card("№" + report.id() + " · " + report.form().category(), subtitle(report), report.status().title, "report/view/" + report.id(), report.status().color));
        }
        if (own.size() > ON_PAGE) blocks.add(Block.button("Раньше", APP + "/" + (page + 1)));
        return new DocumentPage("Жалобы", page > 0 ? APP : PhoneManager.HOME, null, blocks);
    }

    private String subtitle(Report report) {
        return phones.getTime().messageTime(report.at()) + (report.form().target().isEmpty() ? "" : " · на " + report.form().target());
    }

    private PhonePage form(Form draft, Notice notice) {
        List<Block> blocks = new ArrayList<>();
        if (!notice.text().isEmpty()) blocks.add(Block.notice(notice.text()));
        blocks.add(Block.field("Категория *", draft.category(), "Выберите", "report/category", null, null));
        blocks.add(field(Field.TARGET, "1. Ник нарушителя", draft, "Если известен", null, null));
        blocks.add(field(Field.TEXT, "2. Что произошло *", draft, "Опишите подробно", null, null));
        blocks.add(field(Field.HAPPENED, "3. Дата и время *", draft, "Примерно", "Сейчас", "reportnow"));
        blocks.add(field(Field.PLACE, "4. Координаты", draft, "Где это случилось", "Я здесь", "reporthere"));
        blocks.add(field(Field.LINKS, "5. Доказательства: ссылки", draft, "Скриншоты, видео", null, null));
        if (maxPhotos > 0) {
            blocks.add(Block.field("Доказательства: фото", draft.images().isEmpty() ? "" : "Выбрано: " + draft.images().size() + " из " + maxPhotos, "Из галереи телефона", "report/photos", null, null));
            if (!draft.images().isEmpty()) {
                List<Thumbnail> photos = new ArrayList<>();
                for (int i = 0; i < draft.images().size(); i++) photos.add(new Thumbnail(draft.images().get(i), "reportdrop/" + i));
                blocks.add(Block.photos("Нажмите на фото, чтобы убрать", photos));
            }
        }
        blocks.add(Block.button("Отправить", "reportsend"));
        if (!draft.equals(Form.EMPTY)) blocks.add(Block.danger("Очистить", "reportclear"));
        return new DocumentPage("Новая жалоба", APP, "Правила", "report/rules", blocks);
    }

    private static Block field(Field field, String label, Form draft, String hint, String extra, String extraAction) {
        return Block.field(label, field.in(draft), hint, "reportedit/" + field.name(), extra, extraAction);
    }

    private PhonePage edit(Field field, Form draft, Notice notice) {
        if (field == null) return null;
        String value = notice.input().isEmpty() ? field.in(draft) : notice.input();
        return new InputPage(field == Field.LINKS ? "Доказательства" : field.title, notice.text(), field.title, field.length, value, "Готово", "reportset/" + field.name(), NEW);
    }

    private PhonePage choose(Form draft) {
        List<Block> blocks = new ArrayList<>();
        for (int i = 0; i < categories.size(); i++) {
            Category each = categories.get(i);
            boolean chosen = each.name().equals(draft.category());
            blocks.add(Block.card(each.name(), each.about(), chosen ? "выбрано" : null, "reportcat/" + i, chosen ? 0xFF1E88F5 : 0));
        }
        return new DocumentPage("Категория", NEW, null, blocks);
    }

    private PhonePage photos(PhoneStore db, UUID self, Form draft, int page) throws SQLException {
        List<PhoneMediaStore.Photo> all = db.media().getPhotos(self, PHOTOS_ON_PAGE + 1, PhoneSocial.offset(page, PHOTOS_ON_PAGE));
        List<Thumbnail> found = all.subList(0, Math.min(PHOTOS_ON_PAGE, all.size())).stream().map(photo -> new Thumbnail(photo.image(), "reportadd/" + photo.id())).toList();
        String here = "report/photos/";
        return new PhonePage.GridPage("Выберите фото", NEW, null, found, found.isEmpty() ? "Фотографий пока нет" : "", page > 0 ? here + (page - 1) : null,
            all.size() > PHOTOS_ON_PAGE ? here + (page + 1) : null);
    }

    private PhonePage rules() {
        List<Block> blocks = new ArrayList<>();
        for (int i = 0; i < rules.size(); i++) blocks.add(Block.text(i + 1 + ". " + rules.get(i)));
        if (!statuses.isEmpty()) blocks.add(Block.heading("Статусы"));
        for (Category each : statuses) blocks.add(Block.card(each.name(), each.about(), null, null, 0));
        return new DocumentPage("Правила", APP, null, blocks);
    }

    private PhonePage view(PhoneStore db, UUID self, boolean admin, int id, Notice notice) throws SQLException {
        Report report = db.reports().get(id, self, admin);
        if (report == null) return null;
        Form form = report.form();
        boolean own = report.author().equals(self);
        List<Block> blocks = new ArrayList<>();
        if (!notice.text().isEmpty()) blocks.add(Block.notice(notice.text()));
        blocks.add(Block.card(form.category(), phones.getTime().longTime(report.at()), report.status().title, null, report.status().color));
        if (admin && !own) blocks.add(Block.field("Отправил", report.authorName() == null ? "?" : report.authorName(), "", "contact/" + report.author(), "Написать", "direct/" + report.author()));
        blocks.add(Block.value("Нарушитель", form.target().isEmpty() ? "Не указан" : form.target()));
        blocks.add(Block.value("Что произошло", form.text()));
        blocks.add(Block.value("Дата и время", form.happened()));
        if (!form.place().isEmpty()) blocks.add(Block.value("Координаты", form.place()));
        if (!form.links().isEmpty()) blocks.add(Block.value("Ссылки", form.links()));
        if (!form.images().isEmpty()) {
            List<Thumbnail> photos = new ArrayList<>();
            for (int i = 0; i < form.images().size(); i++) photos.add(new Thumbnail(form.images().get(i), "report/shot/" + id + "/" + i));
            blocks.add(Block.photos("Фото", photos));
        }
        if (admin) {
            blocks.add(Block.field("Ответ игроку", report.reply(), "Необязательно", "reportreply/" + id, null, null));
            blocks.add(Block.heading("Статус"));
            for (Status status : Status.values()) {
                blocks.add(Block.card(status.title, "", status == report.status() ? "сейчас" : null, status == report.status() ? null : "reportstatus/" + id + "/" + status.name(), status.color));
            }
        } else if (!report.reply().isEmpty()) {
            blocks.add(Block.value("Ответ администрации", report.reply()));
        }
        if (admin && report.handler() != null) blocks.add(Block.text("Последним менял: " + report.handler()));
        return new DocumentPage("Жалоба №" + id, admin && !own ? "report/queue/" + report.status().name() : APP, null, blocks);
    }

    private PhonePage queue(PhoneStore db, Status status, int page) throws SQLException {
        if (status == null) status = Status.PENDING;
        List<Block> blocks = new ArrayList<>();
        List<Report> found = db.reports().with(status, ON_PAGE + 1, PhoneSocial.offset(page, ON_PAGE));
        blocks.add(Block.heading(status.title + ": " + db.reports().count(status)));
        if (found.isEmpty()) blocks.add(Block.text(status == Status.PENDING ? "Новых жалоб нет" : "Пока пусто"));
        for (Report report : found.subList(0, Math.min(ON_PAGE, found.size()))) {
            blocks.add(Block.card("№" + report.id() + " · " + report.form().category(), "от " + report.authorName() + " · " + subtitle(report), null, "report/view/" + report.id(), 0));
        }
        if (page > 0) blocks.add(Block.button("Назад", "report/queue/" + status.name() + "/" + (page - 1)));
        if (found.size() > ON_PAGE) blocks.add(Block.button("Дальше", "report/queue/" + status.name() + "/" + (page + 1)));
        blocks.add(Block.heading("Другие"));
        for (Status other : Status.values()) {
            if (other != status) blocks.add(Block.card(other.title, "", String.valueOf(db.reports().count(other)), "report/queue/" + other.name(), other.color));
        }
        return new DocumentPage("Рассмотрение", APP, null, blocks);
    }

    // --- Buttons ---

    /** @return false if it is not something this class does */
    boolean click(Player player, String path, String input) {
        String[] parts = path.split("/");
        if (!parts[0].startsWith("report") || handles(path)) return false;
        if (!enabled || comingSoon) return true;
        UUID self = player.getUniqueId();
        Form draft = drafts.getOrDefault(self, Form.EMPTY);
        int id = PhoneSocial.number(parts, 1);
        switch (parts[0]) {
            case "reportset" -> {
                Field field = Field.of(parts.length > 1 ? parts[1] : "");
                if (field != null) change(player, field.put(draft, PhoneSocial.clean(input, field.length)));
            }
            case "reportcat" -> {
                if (id < categories.size()) change(player, new Form(categories.get(id).name(), draft.target(), draft.text(), draft.happened(), draft.place(), draft.links(), draft.images()));
            }
            case "reportnow" -> change(player, Field.HAPPENED.put(draft, phones.getTime().fullTime(System.currentTimeMillis())));
            case "reporthere" -> change(player, Field.PLACE.put(draft, place(player.getLocation())));
            case "reportdrop" -> {
                if (id >= draft.images().size()) return true;
                List<Long> images = new ArrayList<>(draft.images());
                images.remove(id);
                change(player, withImages(draft, images));
            }
            case "reportadd" -> social.act(player, db -> db.media().getPhoto(self, id), photo -> {
                Form now = drafts.getOrDefault(self, Form.EMPTY);
                if (photo == null || now.images().contains(photo.image())) phones.show(player, NEW);
                else if (now.images().size() >= maxPhotos) phones.show(player, NEW, Notice.of("Можно приложить не больше " + maxPhotos + " фото"));
                else {
                    List<Long> images = new ArrayList<>(now.images());
                    images.add(photo.image());
                    change(player, withImages(now, images));
                }
            });
            case "reportclear" -> {
                drafts.remove(self);
                phones.show(player, NEW);
            }
            case "reportsend" -> send(player, draft);
            case "reportstatus" -> decide(player, id, Status.of(parts.length > 2 ? parts[2] : ""), null);
            case "reportanswer" -> decide(player, id, null, PhoneSocial.clean(input, MAX_REPLY));
            default -> {
                return false;
            }
        }
        return true;
    }

    private void change(Player player, Form form) {
        drafts.put(player.getUniqueId(), form);
        phones.show(player, NEW);
    }

    private static Form withImages(Form form, List<Long> images) {
        return new Form(form.category(), form.target(), form.text(), form.happened(), form.place(), form.links(), List.copyOf(images));
    }

    private static String place(Location at) {
        String world = switch (at.getWorld().getEnvironment()) {
            case NORMAL -> "Верхний мир";
            case NETHER -> "Незер";
            case THE_END -> "Энд";
            default -> at.getWorld().getName();
        };
        return world + ": " + at.getBlockX() + " " + at.getBlockY() + " " + at.getBlockZ();
    }

    private void send(Player player, Form draft) {
        String problem = draft.category().isEmpty() ? "Выберите категорию" : draft.text().length() < MIN_TEXT ? "Опишите подробнее, что произошло"
            : draft.happened().isEmpty() ? "Укажите дату и время" : null;
        if (problem != null) {
            phones.show(player, NEW, Notice.of(problem));
            return;
        }
        if (social.isTooSoon(player)) return;
        UUID self = player.getUniqueId();
        String name = player.getName();
        long now = System.currentTimeMillis(), today = phones.getTime().startOfDay();
        // Taken away at once: a second tap must not send it again
        drafts.remove(self);
        social.query(db -> {
            if (db.reports().countSince(self, today) >= perDay) return 0L;
            // A photo may have been deleted from the gallery since it was chosen
            List<Long> images = new ArrayList<>();
            for (long image : draft.images()) if (db.exists("SELECT 1 FROM photos WHERE owner = ? AND image = ?", self, image)) images.add(image);
            return db.reports().add(self, withImages(draft, images), now);
        }, id -> {
            if (id == 0) {
                drafts.putIfAbsent(self, draft);
                if (phones.isOpen(player)) phones.show(player, NEW, Notice.of("Сегодня вы уже подали " + perDay + " жалоб, приходите завтра"));
                return;
            }
            if (phones.isOpen(player)) phones.show(player, APP, Notice.of("Жалоба №" + id + " отправлена"));
            for (Player admin : plugin.getServer().getOnlinePlayers()) {
                if (admin.equals(player) || !isAdmin(admin)) continue;
                if (phones.canNotify(admin)) phones.notifyMessage(admin, self, "Новая жалоба №" + id, draft.category() + " · от " + name, "report/view/" + id);
                refresh(admin);
            }
        });
    }

    /** @param status null to keep it. @param reply null to keep it */
    private void decide(Player player, int id, Status status, String reply) {
        if (!isAdmin(player) || status == null && reply == null) return;
        UUID self = player.getUniqueId();
        social.query(db -> {
            Report before = db.reports().get(id, self, true);
            if (before == null) return null;
            if (status != null) db.reports().setStatus(id, status, self);
            if (reply != null) db.reports().setReply(id, reply, self);
            return before;
        }, before -> {
            if (before == null) {
                if (phones.isOpen(player)) phones.show(player, APP);
                return;
            }
            if (phones.isOpen(player)) phones.show(player, "report/view/" + id, Notice.of(status != null ? "Статус изменён" : "Ответ сохранён"));
            Player author = plugin.getServer().getPlayer(before.author());
            if (author == null || author.equals(player) || status == before.status() || reply != null && (reply.isEmpty() || reply.equals(before.reply()))) return;
            if (phones.canNotify(author)) phones.notifyMessage(author, self, "Жалоба №" + id, status != null ? status.title : "Ответ: " + reply, "report/view/" + id);
            refresh(author);
        });
    }

    /** Whoever looks at a list or at a complaint sees the change at once. */
    private void refresh(Player player) {
        String screen = phones.getScreen(player);
        if (screen != null && (screen.equals(APP) || screen.startsWith("report/view/") || screen.startsWith("report/queue/"))) phones.show(player, screen);
    }
}
