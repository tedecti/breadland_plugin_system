package me.tedecti.phone;

import me.tedecti.phone.PhonePage.Button;
import me.tedecti.phone.PhonePage.CameraPage;
import me.tedecti.phone.PhonePage.Block;
import me.tedecti.phone.PhonePage.ChatPage;
import me.tedecti.phone.PhonePage.ChessPage;
import me.tedecti.phone.PhonePage.ClipUploadPage;
import me.tedecti.phone.PhonePage.DocumentPage;
import me.tedecti.phone.PhonePage.GridPage;
import me.tedecti.phone.PhonePage.HomePage;
import me.tedecti.phone.PhonePage.InputPage;
import me.tedecti.phone.PhonePage.Line;
import me.tedecti.phone.PhonePage.ListPage;
import me.tedecti.phone.PhonePage.LocalPage;
import me.tedecti.phone.PhonePage.LockPage;
import me.tedecti.phone.PhonePage.MusicPage;
import me.tedecti.phone.PhonePage.NotePage;
import me.tedecti.phone.PhonePage.PhotoPage;
import me.tedecti.phone.PhonePage.PostPage;
import me.tedecti.phone.PhonePage.Row;
import me.tedecti.phone.PhonePage.SettingsPage;
import me.tedecti.phone.PhonePage.Song;
import me.tedecti.phone.PhonePage.SoonPage;
import me.tedecti.phone.PhonePage.Tab;
import me.tedecti.phone.PhonePage.Thumbnail;
import me.tedecti.phone.PhonePage.UnoCard;
import me.tedecti.phone.PhonePage.UnoPage;
import me.tedecti.phone.PhonePage.UnoPlayer;
import me.tedecti.phone.PhonePage.UploadPage;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Screens as bytes for the client mod. The other half is {@code me.tedecti.phone.net.ScreenReader} in the mod. */
final class ModScreens {
    /** @param raise the player has taken the phone to use it; otherwise the screen only lights up in the hand */
    record View(String path, boolean raise, String phoneCase, String wallpaper, boolean quiet, int unread) {}

    private ModScreens() {}

    /** @return the numbers of all the photos on the screen */
    static Set<Long> images(PhonePage page) {
        Set<Long> result = new LinkedHashSet<>();
        switch (page) {
            case ChatPage chat -> chat.lines().forEach(line -> result.add(line.image()));
            case GridPage grid -> grid.photos().forEach(photo -> result.add(photo.image()));
            case PhotoPage photo -> result.add(photo.image());
            case DocumentPage document -> document.blocks().forEach(block -> block.photos().forEach(photo -> result.add(photo.image())));
            case PostPage post -> {
                result.add(post.post().post().image());
                // Sent ahead, so that the next post is there as soon as it is swiped to
                if (post.next() != null) result.add(post.next().post().image());
                if (post.previous() != null) result.add(post.previous().post().image());
            }
            default -> { }
        }
        result.remove(0L);
        return result;
    }

    private static void key(DataOutputStream out, byte[] key) throws IOException {
        out.writeBoolean(key != null);
        if (key != null) out.write(key);
    }

    static byte[] write(View view, PhonePage page) {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (DataOutputStream out = new DataOutputStream(bytes)) {
            out.writeByte(ModProtocol.SCREEN);
            text(out, view.path());
            out.writeByte((view.raise() ? 1 : 0) | (view.quiet() ? 2 : 0));
            text(out, view.phoneCase());
            text(out, view.wallpaper());
            out.writeShort(Math.min(view.unread(), 999));
            switch (page) {
                case HomePage home -> {
                    out.writeByte(0);
                    out.writeBoolean(home.browser());
                }
                case SettingsPage settings -> {
                    out.writeByte(1);
                    text(out, settings.ringtone());
                    text(out, settings.sound());
                }
                case SoonPage soon -> {
                    out.writeByte(2);
                    text(out, soon.app());
                    text(out, soon.title());
                }
                case LockPage lock -> {
                    out.writeByte(3);
                    rows(out, lock.notifications());
                }
                case ListPage list -> {
                    out.writeByte(4);
                    text(out, list.title());
                    text(out, list.back());
                    text(out, list.plus());
                    rows(out, list.rows());
                    text(out, list.note());
                    buttons(out, list.buttons());
                    text(out, list.previous());
                    text(out, list.next());
                    tabs(out, list.tabs());
                }
                case ChatPage chat -> {
                    out.writeByte(5);
                    text(out, chat.title());
                    text(out, chat.back());
                    text(out, chat.details());
                    text(out, chat.send());
                    text(out, chat.hint());
                    out.writeShort(chat.maxLength());
                    text(out, chat.attach());
                    out.writeBoolean(chat.names());
                    out.writeShort(chat.lines().size());
                    for (Line line : chat.lines()) {
                        uuid(out, line.sender());
                        text(out, line.name());
                        text(out, line.text());
                        text(out, line.time());
                        out.writeLong(line.image());
                        text(out, line.action());
                        text(out, line.status());
                        out.writeBoolean(line.share() != null);
                        if (line.share() != null) {
                            uuid(out, line.share().author());
                            text(out, line.share().name());
                            text(out, line.share().text());
                            out.writeBoolean(line.share().video());
                            text(out, line.share().action());
                        }
                        out.writeLong(line.id());
                        out.writeByte(line.reactions().size());
                        for (PhonePage.Reaction reaction : line.reactions()) {
                            out.writeByte(reaction.kind());
                            out.writeShort(Math.min(reaction.count(), 9999));
                            out.writeBoolean(reaction.mine());
                        }
                        out.writeShort(line.secret() == null ? 0xFFFF : line.secret().length);
                        if (line.secret() != null) out.write(line.secret());
                        out.writeLong(line.voice() == null ? 0 : line.voice().id());
                        if (line.voice() != null) out.writeInt(line.voice().size());
                    }
                    text(out, chat.older());
                    out.writeBoolean(chat.header() != null);
                    if (chat.header() != null) {
                        uuid(out, chat.header().head());
                        online(out, chat.header().online());
                        text(out, chat.header().call());
                        text(out, chat.header().video());
                        key(out, chat.header().own());
                        key(out, chat.header().key());
                    }
                    text(out, chat.react());
                    text(out, chat.question());
                    buttons(out, chat.buttons());
                    out.writeShort(chat.voiceSeconds());
                }
                case GridPage grid -> {
                    out.writeByte(6);
                    text(out, grid.title());
                    text(out, grid.back());
                    text(out, grid.plus());
                    out.writeShort(grid.photos().size());
                    for (Thumbnail photo : grid.photos()) {
                        out.writeLong(photo.image());
                        text(out, photo.action());
                    }
                    text(out, grid.note());
                    text(out, grid.previous());
                    text(out, grid.next());
                }
                case PhotoPage photo -> {
                    out.writeByte(7);
                    text(out, photo.title());
                    text(out, photo.back());
                    out.writeLong(photo.image());
                    text(out, photo.note());
                    buttons(out, photo.buttons());
                    text(out, photo.previous());
                    text(out, photo.next());
                }
                case PostPage post -> {
                    out.writeByte(8);
                    entry(out, post.post());
                    out.writeBoolean(post.previous() != null);
                    if (post.previous() != null) entry(out, post.previous());
                    out.writeBoolean(post.next() != null);
                    if (post.next() != null) entry(out, post.next());
                    text(out, post.up());
                    text(out, post.down());
                    text(out, post.back());
                    text(out, post.plus());
                    text(out, post.contact());
                    tabs(out, post.tabs());
                }
                case InputPage input -> {
                    out.writeByte(9);
                    text(out, input.title());
                    text(out, input.back());
                    text(out, input.text());
                    text(out, input.label());
                    out.writeShort(input.maxLength());
                    text(out, input.initial());
                    text(out, input.submitLabel());
                    text(out, input.submit());
                }
                case CameraPage camera -> out.writeByte(10);
                case MusicPage music -> {
                    out.writeByte(11);
                    text(out, music.refusal());
                    text(out, music.plus());
                    text(out, music.note());
                    out.writeShort(music.songs().size());
                    for (Song song : music.songs()) {
                        out.writeLong(song.id());
                        text(out, song.title());
                        out.writeInt(song.seconds());
                        text(out, song.play());
                        text(out, song.delete());
                    }
                    out.writeByte(music.volume());
                }
                case DocumentPage document -> {
                    out.writeByte(14);
                    text(out, document.title());
                    text(out, document.back());
                    text(out, document.corner());
                    text(out, document.cornerAction());
                    out.writeShort(document.blocks().size());
                    for (Block block : document.blocks()) {
                        out.writeByte(block.kind());
                        text(out, block.label());
                        text(out, block.text());
                        text(out, block.hint());
                        text(out, block.action());
                        text(out, block.extra());
                        text(out, block.extraAction());
                        out.writeInt(block.color());
                        out.writeByte(block.photos().size());
                        for (Thumbnail photo : block.photos()) {
                            out.writeLong(photo.image());
                            text(out, photo.action());
                        }
                    }
                }
                case LocalPage local -> {
                    out.writeByte(15);
                    text(out, local.app());
                }
                case NotePage note -> {
                    out.writeByte(16);
                    text(out, note.back());
                    text(out, note.text());
                    out.writeShort(note.maxLength());
                    text(out, note.save());
                    text(out, note.delete());
                }
                case ChessPage chess -> {
                    out.writeByte(17);
                    text(out, chess.title());
                    text(out, chess.back());
                    text(out, chess.board());
                    text(out, chess.moves());
                    text(out, chess.last());
                    out.writeByte(chess.check());
                    out.writeBoolean(chess.black());
                    uuid(out, chess.opponent());
                    text(out, chess.name());
                    text(out, chess.note());
                    text(out, chess.move());
                    buttons(out, chess.buttons());
                }
                case UnoPage uno -> {
                    out.writeByte(18);
                    text(out, uno.back());
                    text(out, uno.note());
                    out.writeByte(uno.top());
                    out.writeByte(uno.color());
                    out.writeBoolean(uno.reverse());
                    out.writeBoolean(uno.myTurn());
                    out.writeByte(uno.others().size());
                    for (UnoPlayer player : uno.others()) {
                        uuid(out, player.id());
                        text(out, player.name());
                        out.writeByte(player.cards());
                        out.writeBoolean(player.turn());
                    }
                    out.writeByte(uno.hand().size());
                    for (UnoCard card : uno.hand()) {
                        out.writeByte(card.code());
                        out.writeBoolean(card.playable());
                    }
                    text(out, uno.draw());
                    text(out, uno.pass());
                    text(out, uno.call());
                    buttons(out, uno.buttons());
                }
                case ClipUploadPage upload -> {
                    out.writeByte(13);
                    text(out, upload.refusal());
                    text(out, upload.back());
                    text(out, upload.note());
                    out.writeShort(upload.left());
                    out.writeInt(upload.maxBytes());
                    out.writeShort(upload.maxSeconds());
                    out.writeShort(upload.maxHeight());
                    out.writeShort(upload.maxLength());
                }
                case UploadPage upload -> {
                    out.writeByte(12);
                    text(out, upload.title());
                    text(out, upload.back());
                    text(out, upload.note());
                    out.writeShort(upload.left());
                    out.writeInt(upload.maxBytes());
                    out.writeShort(upload.maxSeconds());
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }

    private static void rows(DataOutputStream out, List<Row> rows) throws IOException {
        out.writeShort(rows.size());
        for (Row row : rows) {
            uuid(out, row.head());
            text(out, row.title());
            text(out, row.subtitle());
            text(out, row.side());
            out.writeShort(Math.min(row.unread(), 999));
            online(out, row.online());
            text(out, row.action());
            text(out, row.pin());
            out.writeBoolean(row.pinned());
        }
    }

    private static void tabs(DataOutputStream out, List<Tab> tabs) throws IOException {
        out.writeByte(tabs.size());
        for (Tab tab : tabs) {
            text(out, tab.label());
            text(out, tab.action());
            out.writeBoolean(tab.chosen());
        }
    }

    private static void entry(DataOutputStream out, PhonePage.Entry entry) throws IOException {
        PhoneMediaStore.Post post = entry.post();
        out.writeLong(post.id());
        uuid(out, post.author());
        text(out, post.authorName());
        text(out, entry.time());
        text(out, post.text());
        out.writeLong(post.image());
        out.writeInt(post.likes());
        out.writeBoolean(post.liked());
        out.writeInt(post.comments());
        out.writeBoolean(entry.canDelete());
        text(out, entry.label());
        PhoneMediaStore.Clip clip = post.clip();
        out.writeLong(clip == null ? 0 : clip.id());
        out.writeInt(clip == null ? 0 : clip.size());
        out.writeInt(clip == null ? 0 : clip.millis());
    }

    private static void buttons(DataOutputStream out, List<Button> buttons) throws IOException {
        out.writeByte(buttons.size());
        for (Button button : buttons) {
            text(out, button.label());
            text(out, button.action());
            out.writeBoolean(button.destructive());
        }
    }

    private static void online(DataOutputStream out, Boolean online) throws IOException {
        out.writeByte(online == null ? 0 : online ? 1 : 2);
    }

    /** All zeros mean nobody. */
    private static void uuid(DataOutputStream out, UUID id) throws IOException {
        out.writeLong(id == null ? 0 : id.getMostSignificantBits());
        out.writeLong(id == null ? 0 : id.getLeastSignificantBits());
    }

    /** Two bytes of length, 0xFFFF for null, and UTF-8. */
    private static void text(DataOutputStream out, String value) throws IOException {
        if (value == null) {
            out.writeShort(0xFFFF);
            return;
        }
        byte[] text = value.getBytes(StandardCharsets.UTF_8);
        out.writeShort(text.length);
        out.write(text);
    }
}
