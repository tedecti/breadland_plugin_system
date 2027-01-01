package me.tedecti.phone;

import me.tedecti.phone.PhoneNoteStore.Note;
import me.tedecti.phone.PhonePage.Block;
import me.tedecti.phone.PhonePage.Button;
import me.tedecti.phone.PhonePage.DocumentPage;
import me.tedecti.phone.PhonePage.ListPage;
import me.tedecti.phone.PhonePage.NotePage;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Notes: only for the player who writes them.
 *
 * <p>Screens: app/notes, note/&lt;id&gt;, notedeleting/&lt;id&gt;. Buttons: noteadd, notesave/&lt;id&gt; (sent by the mod while the
 * note is typed, without an answer), notepin/&lt;id&gt;, notedelete/&lt;id&gt;.</p>
 */
class PhoneNotes {
    private static final String APP = "app/notes";

    private final PhoneManager phones;
    private final PhoneSocial social;
    private int max, maxLength;

    PhoneNotes(PhoneManager phones, PhoneSocial social) {
        this.phones = phones;
        this.social = social;
    }

    void load(FileConfiguration config) {
        max = Math.clamp(config.getInt("notes.max-notes"), 1, 500);
        maxLength = Math.clamp(config.getInt("notes.max-length"), 1, 5000);
    }

    static boolean handles(String screen) {
        return screen.equals(APP) || screen.startsWith("note/") || screen.startsWith("notedeleting/");
    }

    void open(Player player, String screen, PhoneSocial.Notice notice, BooleanSupplier isWanted, Consumer<PhonePage> onReady) {
        UUID self = player.getUniqueId();
        String[] path = screen.split("/");
        social.load(player, isWanted, db -> page(db, self, path, notice), page -> {
            if (!player.isOnline() || !isWanted.getAsBoolean()) return;
            if (page == null) phones.show(player, APP);
            else onReady.accept(page);
        }, onReady);
    }

    private PhonePage page(PhoneStore db, UUID self, String[] path, PhoneSocial.Notice notice) throws SQLException {
        int id = PhoneSocial.number(path, 1);
        return switch (path[0]) {
            case "note" -> {
                Note note = db.notes().get(self, id);
                yield note == null ? null : new NotePage(APP, note.text(), maxLength, "notesave/" + id, "notedeleting/" + id);
            }
            case "notedeleting" -> db.notes().get(self, id) == null ? null : new ListPage("Подтверждение", "note/" + id, null, List.of(), "Удалить заметку?",
                List.of(new Button("Удалить", "notedelete/" + id, true), new Button("Отмена", "note/" + id, false)), null, null);
            default -> list(db, self, notice);
        };
    }

    private PhonePage list(PhoneStore db, UUID self, PhoneSocial.Notice notice) throws SQLException {
        db.notes().deleteEmpty(self);
        List<Note> notes = db.notes().of(self);
        List<Block> blocks = new ArrayList<>();
        if (!notice.text().isEmpty()) blocks.add(Block.notice(notice.text()));
        blocks.add(Block.button("Новая заметка", "noteadd"));
        if (notes.isEmpty()) blocks.add(Block.text("Здесь появятся ваши заметки. Их видите только вы."));
        boolean pinned = false;
        for (Note note : notes) {
            if (note.pinned() && !pinned) blocks.add(Block.heading("Закреплённые"));
            if (!note.pinned() && pinned) blocks.add(Block.heading("Остальные"));
            pinned = note.pinned();
            String[] lines = note.text().strip().split("\n", 2);
            String rest = lines.length < 2 ? "" : lines[1].strip().replaceAll("\\s+", " ");
            String about = phones.getTime().shortTime(note.at()) + (rest.isEmpty() ? "" : " · " + shorten(rest));
            blocks.add(new Block(Block.CARD, shorten(lines[0]), about, null, "note/" + note.id(), note.pinned() ? "Открепить" : "Закрепить", "notepin/" + note.id(),
                note.pinned() ? 0xFFE8A100 : 0, List.of()));
        }
        return new DocumentPage("Заметки", PhoneManager.HOME, null, blocks);
    }

    private static String shorten(String text) {
        return text.length() <= 60 ? text : text.substring(0, text.offsetByCodePoints(0, Math.min(58, text.codePointCount(0, text.length())))) + "...";
    }

    /** @return false if it is not something this class does */
    boolean click(Player player, String path, String input) {
        String[] parts = path.split("/");
        int id = PhoneSocial.number(parts, 1);
        UUID self = player.getUniqueId();
        switch (parts[0]) {
            case "noteadd" -> {
                // A second tap on the same button is not another note
                if (phones.getCooldowns().pass(self, "noteadd", 1000)) social.act(player, db -> db.notes().add(self, max), added -> {
                    if (added == 0) phones.show(player, APP, PhoneSocial.Notice.of("Заметок не может быть больше " + max));
                    else phones.show(player, "note/" + added);
                });
            }
            case "notesave" -> {
                if (input == null) return true;
                String text = PhoneSocial.cleanLines(input, maxLength);
                social.query(db -> {
                    db.notes().save(self, id, text);
                    return true;
                }, done -> { }, () -> social.tellFailed(player));
            }
            case "notepin" -> social.act(player, db -> {
                db.notes().togglePin(self, id);
                return true;
            }, done -> phones.show(player, APP));
            case "notedelete" -> social.act(player, db -> {
                db.notes().delete(self, id);
                return true;
            }, done -> phones.show(player, APP));
            default -> {
                return false;
            }
        }
        return true;
    }
}
