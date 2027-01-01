package me.tedecti.phone;

import me.tedecti.BreadlandPlugin;
import me.tedecti.phone.PhonePage.Block;
import me.tedecti.phone.PhonePage.Button;
import me.tedecti.phone.PhonePage.DocumentPage;
import me.tedecti.phone.PhonePage.UnoCard;
import me.tedecti.phone.PhonePage.UnoPage;
import me.tedecti.phone.PhonePage.UnoPlayer;
import me.tedecti.phone.PhoneSocial.Notice;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Uno for two to four players, some of them may be bots. A table lives until the server stops or everybody leaves; a player
 * is at one table at a time.
 *
 * <p>Screens: uno (the menu, the table before the game or the game itself), unoinvite. Buttons: unobots/&lt;count&gt;, unocreate,
 * unoask/&lt;uuid&gt;, unojoin/&lt;table&gt;, unoaddbot, unodropbot, unostart, unoleave, unoplay/&lt;card&gt;/&lt;color&gt;, unodraw, unopass, unocall.</p>
 */
class PhoneUno {
    static final String APP = "uno";
    private static final int SEATS = 4, BOT_SECONDS = 2, PATIENCE_SECONDS = 45;
    private static final String[] BOTS = {"Крипер", "Житель", "Эндермен", "Свинка"}, COLORS = {"красный", "жёлтый", "зелёный", "синий"};

    /** @param id null for a bot */
    private record Seat(UUID id, String name) {}

    private static final class Table {
        final int id;
        final List<Seat> seats = new ArrayList<>();
        /** Who has been asked to come. */
        final Set<UUID> invited = new HashSet<>();
        /** Null before the beginning. */
        Uno game;
        /** Since the last move. */
        int seconds;

        Table(int id) {
            this.id = id;
        }

        int seatOf(UUID player) {
            for (int i = 0; i < seats.size(); i++) if (player.equals(seats.get(i).id())) return i;
            return -1;
        }

        boolean isPlaying() {
            return game != null && game.winner() < 0;
        }
    }

    private final BreadlandPlugin plugin;
    private final PhoneManager phones;
    private final PhoneSocial social;
    private final Map<Integer, Table> tables = new HashMap<>();
    private int lastTable;

    PhoneUno(BreadlandPlugin plugin, PhoneManager phones, PhoneSocial social) {
        this.plugin = plugin;
        this.phones = phones;
        this.social = social;
    }

    static boolean handles(String screen) {
        return screen.equals(APP) || screen.equals("unoinvite") || screen.startsWith("unoinvite/");
    }

    private Table tableOf(UUID player) {
        return tables.values().stream().filter(table -> table.seatOf(player) >= 0).findFirst().orElse(null);
    }

    /** What to write next to the game in the list. */
    String mark(UUID player) {
        Table table = tableOf(player);
        if (table != null) return !table.isPlaying() ? "за столом" : table.game.turn() == table.seatOf(player) ? "ваш ход" : "идёт игра";
        return tables.values().stream().anyMatch(each -> each.game == null && each.invited.contains(player)) ? "зовут" : null;
    }

    // --- Screens ---

    void open(Player player, String screen, Notice notice, BooleanSupplier isWanted, Consumer<PhonePage> onReady) {
        UUID self = player.getUniqueId();
        Table table = tableOf(self);
        if (screen.startsWith("unoinvite") && table != null && table.game == null) {
            PhoneSocial.Viewer viewer = social.viewer(player);
            social.load(player, isWanted, db -> db.getContacts(self), contacts -> {
                if (!player.isOnline() || !isWanted.getAsBoolean()) return;
                List<PhoneStore.Person> free = contacts.stream().filter(person -> viewer.online().containsKey(person.id()) && table.seatOf(person.id()) < 0).toList();
                onReady.accept(PhoneSocial.people("Позвать", APP, null, free, viewer, "unoask/", free.isEmpty() ? "Никого из контактов нет в сети" : "", List.of(), "unoinvite",
                    PhoneSocial.number(screen.split("/"), 1)));
            }, onReady);
            return;
        }
        onReady.accept(table == null ? menu(self, notice) : table.game == null ? lobby(table, notice) : table(table, self));
    }

    private PhonePage menu(UUID self, Notice notice) {
        List<Block> blocks = new ArrayList<>();
        if (!notice.text().isEmpty()) blocks.add(Block.notice(notice.text()));
        for (Table table : tables.values()) {
            if (table.game == null && table.invited.contains(self)) {
                blocks.add(Block.card("Стол игрока " + table.seats.getFirst().name(), "За столом: " + table.seats.size() + " из " + SEATS, "сесть", "unojoin/" + table.id, 0xFF1E88F5));
            }
        }
        blocks.add(Block.button("Собрать стол", "unocreate"));
        blocks.add(Block.heading("Сразу с ботами"));
        blocks.add(Block.card("Один бот", "", null, "unobots/1", 0));
        blocks.add(Block.card("Два бота", "", null, "unobots/2", 0));
        blocks.add(Block.card("Три бота", "", null, "unobots/3", 0));
        blocks.add(Block.heading("Правила"));
        blocks.add(Block.text("Кладите карту того же цвета или с тем же знаком. Нечем ходить — возьмите карту из колоды. Когда остаются две карты, нажмите «УНО!» и только потом ходите, иначе возьмёте ещё две."));
        return new DocumentPage("Уно", "app/games", null, blocks);
    }

    private static PhonePage lobby(Table table, Notice notice) {
        List<Block> blocks = new ArrayList<>();
        if (!notice.text().isEmpty()) blocks.add(Block.notice(notice.text()));
        blocks.add(Block.heading("За столом: " + table.seats.size() + " из " + SEATS));
        boolean bots = false;
        for (Seat seat : table.seats) {
            blocks.add(Block.card(seat.name(), seat.id() == null ? "Бот" : "Игрок", null, null, 0));
            bots |= seat.id() == null;
        }
        if (table.seats.size() < SEATS) {
            blocks.add(Block.button("Позвать игрока", "unoinvite"));
            blocks.add(Block.button("Добавить бота", "unoaddbot"));
        }
        if (bots) blocks.add(Block.card("Убрать бота", "", null, "unodropbot", 0));
        if (table.seats.size() > 1) blocks.add(Block.button("Начать", "unostart"));
        blocks.add(Block.danger("Уйти", "unoleave"));
        return new DocumentPage("Стол для Уно", "app/games", null, blocks);
    }

    private static PhonePage table(Table table, UUID self) {
        Uno game = table.game;
        int seat = table.seatOf(self), count = table.seats.size();
        boolean over = game.winner() >= 0, mine = !over && game.turn() == seat;
        List<UnoPlayer> others = new ArrayList<>();
        for (int i = 1; i < count; i++) {
            int other = (seat + i) % count;
            others.add(new UnoPlayer(table.seats.get(other).id(), table.seats.get(other).name(), game.hand(other).size(), !over && game.turn() == other));
        }
        List<UnoCard> hand = game.hand(seat).stream().sorted().map(card -> new UnoCard(card, game.canPlay(seat, card))).toList();
        String note = over ? game.winner() == seat ? "Вы победили!" : "Победа: " + table.seats.get(game.winner()).name() : describe(table, seat, mine);
        boolean canCall = mine && game.hand(seat).size() == 2 && !game.hasCalled() && hand.stream().anyMatch(UnoCard::playable);
        return new UnoPage("app/games", note, game.top(), game.color(), game.isReversed(), mine, others, hand, mine && !game.hasDrawn() ? "unodraw" : null,
            mine && game.hasDrawn() ? "unopass" : null, canCall ? "unocall" : null,
            over ? List.of(new Button("Ещё раз", "unostart", false), new Button("Уйти", "unoleave", true)) : List.of(new Button("Выйти", "unoleave", true)));
    }

    private static String describe(Table table, int seat, boolean mine) {
        Uno game = table.game;
        if (mine && game.hasCalled()) return "УНО! Теперь ходите";
        Uno.Event last = game.last();
        String turn = mine ? "Ваш ход" : "Ходит " + table.seats.get(game.turn()).name();
        if (last == null) return turn;
        String who = last.player() == seat ? "Вы" : table.seats.get(last.player()).name();
        if (last.forgot()) return who + ": забыли «УНО!», +2. " + turn;
        if (last.target() == seat) return last.taken() > 0 ? "Вам +" + last.taken() + " и пропуск хода. " + turn : "Вы пропускаете ход. " + turn;
        if (last.card() >= 0 && Uno.color(last.card()) == Uno.ANY) return who + ": цвет " + COLORS[game.color()] + ". " + turn;
        return last.card() < 0 && last.player() != seat ? who + ": карта из колоды. " + turn : turn;
    }

    // --- Buttons ---

    /** @return false if it is not something this class does */
    boolean click(Player player, String[] path) {
        if (!path[0].startsWith("uno") || handles(String.join("/", path))) return false;
        UUID self = player.getUniqueId();
        Table table = tableOf(self);
        int number = PhoneSocial.number(path, 1);
        if (table == null) {
            switch (path[0]) {
                case "unocreate" -> create(player);
                case "unobots" -> {
                    Table mine = create(player);
                    for (int i = 0; i < Math.clamp(number, 1, SEATS - 1); i++) addBot(mine);
                    start(mine);
                }
                case "unojoin" -> {
                    Table wanted = tables.get(number);
                    if (wanted == null || wanted.game != null || wanted.seats.size() >= SEATS || !wanted.invited.contains(self)) {
                        phones.show(player, APP, Notice.of("За этим столом уже нет места"));
                        return true;
                    }
                    wanted.seats.add(new Seat(self, player.getName()));
                    refresh(wanted);
                }
                default -> { }
            }
            phones.show(player, APP);
            return true;
        }
        int seat = table.seatOf(self);
        boolean acted = false;
        switch (path[0]) {
            case "unoask" -> {
                PhoneSocial.withPerson(path, 1, other -> ask(player, table, other));
                return true;
            }
            case "unoaddbot" -> {
                if (table.game == null && table.seats.size() < SEATS) addBot(table);
            }
            case "unodropbot" -> {
                if (table.game == null) table.seats.stream().filter(each -> each.id() == null).reduce((first, last) -> last).ifPresent(table.seats::remove);
            }
            case "unostart" -> {
                if (!table.isPlaying() && table.seats.size() > 1) start(table);
            }
            case "unoleave" -> {
                leave(table, self);
                phones.show(player, APP);
                return true;
            }
            case "unoplay" -> acted = table.game != null && table.game.play(seat, number, path.length > 2 ? PhoneSocial.number(path, 2) : -1);
            case "unodraw" -> acted = table.game != null && table.game.draw(seat);
            case "unopass" -> acted = table.game != null && table.game.pass(seat);
            case "unocall" -> {
                if (table.game != null) table.game.call(seat);
            }
            default -> { }
        }
        if (acted) afterMove(table);
        else refresh(table);
        phones.show(player, APP);
        return true;
    }

    private Table create(Player player) {
        Table table = new Table(++lastTable);
        table.seats.add(new Seat(player.getUniqueId(), player.getName()));
        tables.put(table.id, table);
        return table;
    }

    private static void addBot(Table table) {
        for (String name : BOTS) {
            if (table.seats.stream().anyMatch(seat -> seat.id() == null && seat.name().equals(name))) continue;
            table.seats.add(new Seat(null, name));
            return;
        }
    }

    private void start(Table table) {
        table.game = new Uno(table.seats.size(), new Random());
        table.seconds = 0;
        refresh(table);
        tellTurn(table);
    }

    private void ask(Player player, Table table, UUID other) {
        UUID self = player.getUniqueId();
        record Answer(boolean allowed, boolean known) {}
        social.act(player, db -> new Answer(db.isContact(self, other) && !db.isBlocked(self, other) && !db.isBlocked(other, self), db.isContact(other, self)), answer -> {
            if (!answer.allowed() || table.game != null || table.seatOf(self) < 0) {
                phones.show(player, APP, Notice.of("Этого игрока нельзя позвать"));
                return;
            }
            boolean first = table.invited.add(other);
            phones.show(player, APP, Notice.of("Приглашение отправлено"));
            Player friend = plugin.getServer().getPlayer(other);
            // Strangers do not disturb: the table is only seen in the app
            if (first && friend != null && answer.known() && phones.canNotify(friend) && phones.getCooldowns().pass(self, "invite/" + other, PhoneGames.INVITE_PAUSE)) phones.notifyMessage(friend, self, player.getName(), "Зовёт за стол: Игры → Уно", APP);
        });
    }

    /** In the middle of a game a bot takes the cards of whoever leaves. */
    private void leave(Table table, UUID player) {
        int seat = table.seatOf(player);
        if (seat < 0) return;
        if (table.game != null) table.seats.set(seat, new Seat(null, table.seats.get(seat).name() + " (бот)"));
        else table.seats.remove(seat);
        if (table.seats.stream().allMatch(each -> each.id() == null)) tables.remove(table.id);
        else refresh(table);
    }

    void onQuit(Player player) {
        Table table = tableOf(player.getUniqueId());
        if (table != null) leave(table, player.getUniqueId());
        tables.values().forEach(each -> each.invited.remove(player.getUniqueId()));
    }

    private void afterMove(Table table) {
        table.seconds = 0;
        refresh(table);
        tellTurn(table);
    }

    /** Whoever has put the phone away does not see that everyone waits for them. */
    private void tellTurn(Table table) {
        if (!table.isPlaying()) return;
        UUID id = table.seats.get(table.game.turn()).id();
        Player player = id == null ? null : plugin.getServer().getPlayer(id);
        if (player != null && !APP.equals(phones.getScreen(player)) && phones.canNotify(player)) phones.notifyMessage(player, null, "Уно", "Ваш ход", APP);
    }

    private void refresh(Table table) {
        for (Seat seat : table.seats) {
            Player player = seat.id() == null ? null : plugin.getServer().getPlayer(seat.id());
            if (player != null && APP.equals(phones.getScreen(player))) phones.show(player, APP);
        }
    }

    void tickSecond() {
        for (Table table : List.copyOf(tables.values())) {
            if (!table.isPlaying()) continue;
            table.seconds++;
            int turn = table.game.turn();
            boolean bot = table.seats.get(turn).id() == null;
            // A sleepy player does not stop the game: a bot moves once instead
            if (table.seconds < (bot ? BOT_SECONDS : PATIENCE_SECONDS)) continue;
            table.game.move(turn);
            // The same for the card it has just taken
            if (!bot && table.isPlaying() && table.game.turn() == turn) table.game.move(turn);
            afterMove(table);
        }
    }
}
