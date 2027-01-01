package me.tedecti.phone;

import me.tedecti.BreadlandPlugin;
import me.tedecti.phone.PhoneChessStore.Game;
import me.tedecti.phone.PhoneChessStore.State;
import me.tedecti.phone.PhonePage.Block;
import me.tedecti.phone.PhonePage.Button;
import me.tedecti.phone.PhonePage.ChessPage;
import me.tedecti.phone.PhonePage.DocumentPage;
import me.tedecti.phone.PhonePage.LocalPage;
import me.tedecti.phone.PhoneSocial.Notice;
import org.bukkit.entity.Player;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * The app with games, and chess in it; Uno is in {@link PhoneUno}. Sudoku and Wordle live in the mod.
 *
 * <p>Screens: app/games, sudoku, wordle, chess, chessnew, chess/&lt;game&gt;, chessgiveup/&lt;game&gt;, and those of Uno. Buttons:
 * chessbot/&lt;level&gt;, chessinvite/&lt;uuid&gt;, chessaccept, chessdecline, chessmove/&lt;game&gt;/&lt;move&gt;, chessresign, chessdraw.</p>
 */
class PhoneGames {
    private static final String APP = "app/games", CHESS = "chess";
    private static final int MAX_ACTIVE = 10;
    /** The same player hears about an invitation again only after this. */
    static final long INVITE_PAUSE = 20_000;
    private static final Set<String> SCREENS = Set.of("sudoku", "wordle", CHESS, "chessnew", "chessgiveup");
    private static final int YOUR_TURN = 0xFF34A853, INVITED = 0xFF1E88F5;

    private final BreadlandPlugin plugin;
    private final PhoneManager phones;
    private final PhoneSocial social;
    private final PhoneUno uno;
    /** The bot thinks apart from the server, one game after another. */
    private final ExecutorService bot = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "breadland-phone-chess");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        return thread;
    });
    private final Set<Long> thinking = new HashSet<>();

    PhoneGames(BreadlandPlugin plugin, PhoneManager phones, PhoneSocial social) {
        this.plugin = plugin;
        this.phones = phones;
        this.social = social;
        this.uno = new PhoneUno(plugin, phones, social);
    }

    void shutdown() {
        bot.shutdownNow();
    }

    void onQuit(Player player) {
        uno.onQuit(player);
    }

    void tickSecond() {
        uno.tickSecond();
    }

    static boolean handles(String screen) {
        return screen.equals(APP) || SCREENS.contains(screen.split("/")[0]) || PhoneUno.handles(screen);
    }

    // --- Screens ---

    void open(Player player, String screen, Notice notice, BooleanSupplier isWanted, Consumer<PhonePage> onReady) {
        if (screen.equals("sudoku") || screen.equals("wordle")) {
            onReady.accept(new LocalPage(screen));
            return;
        }
        if (PhoneUno.handles(screen)) {
            uno.open(player, screen, notice, isWanted, onReady);
            return;
        }
        UUID self = player.getUniqueId();
        PhoneSocial.Viewer viewer = social.viewer(player);
        String[] path = screen.split("/");
        String unoMark = uno.mark(self);
        social.load(player, isWanted, db -> page(db, viewer, path, unoMark, notice), page -> {
            if (!player.isOnline() || !isWanted.getAsBoolean()) return;
            if (page == null) phones.show(player, path[0].equals("app") ? PhoneManager.HOME : CHESS);
            else onReady.accept(page);
        }, onReady);
        // The server may have stopped while the bot was thinking
        if (path[0].equals(CHESS) && path.length > 1) letBotMove(PhoneSocial.number(path, 1));
    }

    private PhonePage page(PhoneStore db, PhoneSocial.Viewer viewer, String[] path, String unoMark, Notice notice) throws SQLException {
        UUID self = viewer.id();
        int id = PhoneSocial.number(path, 1);
        return switch (path[0]) {
            case "app" -> {
                long waiting = db.chess().of(self).stream().filter(game -> game.isTurnOf(self) || game.state() == State.INVITED && !self.equals(game.inviter())).count();
                yield new DocumentPage("Игры", PhoneManager.HOME, null, List.of(
                    Block.app("game_chess", "Шахматы", "С игроком или с ботом", waiting > 0 ? String.valueOf(waiting) : null, CHESS, YOUR_TURN),
                    Block.app("game_uno", "Уно", "Стол на 2–4 игроков", unoMark, PhoneUno.APP, YOUR_TURN),
                    Block.app("game_sudoku", "Судоку", "Три уровня сложности", null, "sudoku", 0),
                    Block.app("game_wordle", "Wordle", "Слово дня из пяти букв", null, "wordle", 0)));
            }
            case "chessnew" -> {
                List<PhoneStore.Person> contacts = db.getContacts(self);
                yield PhoneSocial.people("Соперник", CHESS, null, contacts, viewer, "chessinvite/", contacts.isEmpty() ? "Сначала добавьте контакты" : "", List.of(), "chessnew", id);
            }
            case "chessgiveup" -> {
                Game game = db.chess().get(id);
                yield game == null || !game.has(self) ? null : new PhonePage.ListPage("Шахматы", CHESS + "/" + id, null, List.of(), "Сдаться?",
                    List.of(new Button("Сдаться", "chessresign/" + id, true), new Button("Играть дальше", CHESS + "/" + id, false)), null, null);
            }
            default -> path.length > 1 ? board(db, self, id, notice) : menu(db, self, notice);
        };
    }

    private PhonePage menu(PhoneStore db, UUID self, Notice notice) throws SQLException {
        List<Block> blocks = new ArrayList<>();
        if (!notice.text().isEmpty()) blocks.add(Block.notice(notice.text()));
        blocks.add(Block.button("Играть с контактом", "chessnew"));
        blocks.add(Block.heading("С ботом"));
        blocks.add(Block.card("Лёгкий", "Часто ошибается", null, "chessbot/1", 0));
        blocks.add(Block.card("Средний", "Думает на два хода", null, "chessbot/2", 0));
        blocks.add(Block.card("Сложный", "Ошибок почти не прощает", null, "chessbot/3", 0));
        List<Game> games = db.chess().of(self);
        if (!games.isEmpty()) blocks.add(Block.heading("Мои партии"));
        for (Game game : games.subList(0, Math.min(30, games.size()))) {
            boolean asked = game.state() == State.INVITED && !self.equals(game.inviter()), turn = game.isTurnOf(self);
            String mark = asked ? "вызов" : turn ? "ваш ход" : null;
            blocks.add(Block.card(game.otherName(self) == null ? "?" : game.otherName(self), status(game, self) + " · " + phones.getTime().shortTime(game.at()), mark,
                CHESS + "/" + game.id(), asked ? INVITED : turn ? YOUR_TURN : 0));
        }
        return new DocumentPage("Шахматы", APP, null, blocks);
    }

    private static String status(Game game, UUID self) {
        return switch (game.state()) {
            case INVITED -> self.equals(game.inviter()) ? "Ждём согласия" : "Зовёт сыграть";
            case PLAYING -> game.isTurnOf(self) ? "Ваш ход" : game.isBot() ? "Бот думает..." : "Ход соперника";
            case DRAW -> "Ничья";
            case WHITE, BLACK -> game.isBlack(self) == (game.state() == State.BLACK) ? "Вы победили" : "Вы проиграли";
        };
    }

    private PhonePage board(PhoneStore db, UUID self, int id, Notice notice) throws SQLException {
        Game game = db.chess().get(id);
        if (game == null || !game.has(self)) return null;
        Chess chess = Chess.after(game.moves());
        boolean mine = game.isTurnOf(self);
        List<Button> buttons = new ArrayList<>();
        String note = notice.text().isEmpty() ? status(game, self) : notice.text();
        switch (game.state()) {
            case INVITED -> {
                if (!self.equals(game.inviter())) buttons.add(new Button("Принять", "chessaccept/" + id, false));
                buttons.add(new Button(self.equals(game.inviter()) ? "Отменить" : "Отказаться", "chessdecline/" + id, true));
            }
            case PLAYING -> {
                boolean offered = game.offer() != null && !self.equals(game.offer());
                if (offered) note = "Соперник предлагает ничью";
                else if (self.equals(game.offer())) note += " · ничья предложена";
                else if (chess.isCheck()) note = "Шах! " + note;
                if (!game.isBot()) buttons.add(new Button(offered ? "Согласиться" : "Ничья", "chessdraw/" + id, false));
                buttons.add(new Button("Сдаться", "chessgiveup/" + id, true));
            }
            default -> buttons.add(new Button("Ещё раз", game.isBot() ? "chessbot/" + game.level() : "chessinvite/" + game.other(self), false));
        }
        String[] moves = game.moves().split(" ");
        return new ChessPage("Шахматы", CHESS, chess.board(), mine ? String.join(" ", chess.moves()) : "", moves[moves.length - 1], chess.checked(), game.isBlack(self),
            game.other(self), game.otherName(self), note, "chessmove/" + id + "/", buttons);
    }

    // --- Buttons ---

    /** @return false if it is not something this class does */
    boolean click(Player player, String path) {
        String[] parts = path.split("/");
        if (uno.click(player, parts)) return true;
        UUID self = player.getUniqueId();
        int id = PhoneSocial.number(parts, 1);
        switch (parts[0]) {
            case "chessbot" -> {
                int level = Math.clamp(id, 1, 3);
                boolean white = ThreadLocalRandom.current().nextBoolean();
                social.act(player, db -> db.chess().countActive(self) >= MAX_ACTIVE ? 0L
                    : db.chess().add(white ? self : null, white ? null : self, level, self, State.PLAYING), game -> begin(player, game));
            }
            case "chessinvite" -> PhoneSocial.withPerson(parts, 1, other -> invite(player, other));
            case "chessaccept" -> change(player, id, (db, game) -> {
                if (game.state() == State.INVITED && !self.equals(game.inviter())) db.chess().update(id, "", State.PLAYING, null);
            }, "Партия началась");
            case "chessdecline" -> social.act(player, db -> {
                Game game = db.chess().get(id);
                if (game == null || !game.has(self) || game.state() != State.INVITED) return null;
                db.chess().delete(id);
                return game;
            }, game -> {
                phones.show(player, CHESS);
                if (game != null) refresh(game, player);
            });
            case "chessmove" -> {
                String move = parts.length > 2 ? parts[2] : "";
                change(player, id, (db, game) -> play(db, game, self, move), "Ваш ход");
            }
            case "chessresign" -> change(player, id, (db, game) -> {
                if (game.state() == State.PLAYING) db.chess().update(id, game.moves(), game.isBlack(self) ? State.WHITE : State.BLACK, null);
            }, "Соперник сдался");
            case "chessdraw" -> change(player, id, (db, game) -> {
                if (game.state() != State.PLAYING || game.isBot()) return;
                // Offered already: nothing new for the other one
                if (self.equals(game.offer())) return;
                boolean agreed = game.offer() != null;
                db.chess().update(id, game.moves(), agreed ? State.DRAW : State.PLAYING, agreed ? null : self);
            }, "Соперник говорит о ничьей");
            default -> {
                return false;
            }
        }
        return true;
    }

    private void begin(Player player, long game) {
        if (game == 0) phones.show(player, CHESS, Notice.of("Сначала закончите другие партии"));
        else phones.show(player, CHESS + "/" + game);
    }

    private void invite(Player player, UUID other) {
        if (social.isTooSoon(player)) return;
        UUID self = player.getUniqueId();
        String name = player.getName();
        boolean white = ThreadLocalRandom.current().nextBoolean();
        record Answer(long game, boolean known, String problem) {}
        social.act(player, db -> {
            if (other.equals(self) || !db.isContact(self, other)) return new Answer(0, false, "Играть можно с контактами");
            if (db.isBlocked(self, other) || db.isBlocked(other, self)) return new Answer(0, false, "Этого игрока нельзя позвать");
            if (db.chess().countActive(self) >= MAX_ACTIVE) return new Answer(0, false, "Сначала закончите другие партии");
            for (Game game : db.chess().of(self)) {
                if (other.equals(game.other(self)) && (game.state() == State.INVITED || game.state() == State.PLAYING)) return new Answer(game.id(), false, null);
            }
            return new Answer(db.chess().add(white ? self : other, white ? other : self, 0, self, State.INVITED), db.isContact(other, self), null);
        }, answer -> {
            if (answer.problem() != null) {
                phones.show(player, CHESS, Notice.of(answer.problem()));
                return;
            }
            phones.show(player, CHESS + "/" + answer.game());
            Player friend = plugin.getServer().getPlayer(other);
            // Strangers do not disturb: their games are only seen in the list
            if (friend != null && answer.known() && phones.canNotify(friend) && phones.getCooldowns().pass(self, "invite/" + other, INVITE_PAUSE)) phones.notifyMessage(friend, self, name, "Зовёт сыграть в шахматы", CHESS + "/" + answer.game());
        });
    }

    private interface Change {
        void make(PhoneStore db, Game game) throws SQLException;
    }

    /** Does something with a game of this player, then shows it to both. @param news for the other one, if it has changed something */
    private void change(Player player, long id, Change change, String news) {
        UUID self = player.getUniqueId();
        String name = player.getName();
        record Changed(Game before, Game after) {}
        social.query(db -> {
            Game game = db.chess().get(id);
            if (game == null || !game.has(self)) return null;
            change.make(db, game);
            return new Changed(game, db.chess().get(id));
        }, changed -> {
            if (changed == null) {
                if (phones.isOpen(player)) phones.show(player, CHESS);
                return;
            }
            if (phones.isOpen(player)) phones.show(player, CHESS + "/" + id);
            Game game = changed.after();
            if (game.equals(changed.before())) return;
            refresh(game, player);
            UUID other = game.other(self);
            Player friend = other == null ? null : plugin.getServer().getPlayer(other);
            if (friend != null && !isWatching(friend, id) && phones.canNotify(friend)) {
                boolean over = game.state() == State.WHITE || game.state() == State.BLACK || game.state() == State.DRAW;
                phones.notifyMessage(friend, self, "Шахматы: " + name, over ? status(game, other) : news, CHESS + "/" + id);
            }
            letBotMove(id);
        }, () -> social.tellFailed(player));
    }

    private static void play(PhoneStore db, Game game, UUID who, String move) throws SQLException {
        // A null is the bot
        boolean mayMove = game.state() == State.PLAYING && (who == null ? game.isBot() && !game.isTurnOf(game.white() == null ? game.black() : game.white()) : game.isTurnOf(who));
        if (!mayMove) return;
        Chess chess = Chess.after(game.moves());
        if (!chess.play(move)) return;
        db.chess().update(game.id(), (game.moves() + " " + move).strip(), State.valueOf(chess.result().name()), null);
    }

    private boolean isWatching(Player player, long id) {
        return (CHESS + "/" + id).equals(phones.getScreen(player));
    }

    /** Whoever else looks at this game or at the list sees the change at once. */
    private void refresh(Game game, Player except) {
        for (UUID id : new UUID[]{game.white(), game.black()}) {
            Player player = id == null ? null : plugin.getServer().getPlayer(id);
            if (player == null || player.equals(except)) continue;
            String screen = phones.getScreen(player);
            if (isWatching(player, game.id()) || CHESS.equals(screen) || APP.equals(screen)) phones.show(player, screen);
        }
    }

    private void letBotMove(long id) {
        if (!thinking.add(id)) return;
        social.query(db -> {
            Game game = db.chess().get(id);
            boolean its = game != null && game.isBot() && game.state() == State.PLAYING && !game.isTurnOf(game.white() == null ? game.black() : game.white());
            return its ? java.util.Optional.of(game) : java.util.Optional.<Game>empty();
        }, found -> {
            if (found.isEmpty() || bot.isShutdown()) {
                thinking.remove(id);
                return;
            }
            Game game = found.get();
            bot.execute(() -> {
                long began = System.currentTimeMillis();
                String move;
                try {
                    move = Chess.after(game.moves()).think(game.level(), ThreadLocalRandom.current());
                    // An answer at the same moment looks like a mistake
                    Thread.sleep(Math.max(0, 600 - (System.currentTimeMillis() - began)));
                } catch (InterruptedException e) {
                    return;
                } catch (RuntimeException e) {
                    plugin.getLogger().warning("The chess bot is lost in game " + id + ": " + e);
                    move = null;
                }
                String answer = move;
                social.query(db -> {
                    Game now = db.chess().get(id);
                    if (now != null && answer != null && now.moves().equals(game.moves())) play(db, now, null, answer);
                    return java.util.Optional.ofNullable(db.chess().get(id));
                }, after -> {
                    thinking.remove(id);
                    after.ifPresent(now -> refresh(now, null));
                }, () -> thinking.remove(id));
            });
        }, () -> thinking.remove(id));
    }
}
