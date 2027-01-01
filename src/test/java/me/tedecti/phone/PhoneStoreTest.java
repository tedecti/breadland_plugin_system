package me.tedecti.phone;

import me.tedecti.phone.PhoneStore.Chat;
import me.tedecti.phone.PhoneStore.Status;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.nio.ByteBuffer;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** On a real file. The queries are run in the thread of the test: nothing else uses the database here. */
class PhoneStoreTest {
    private static final UUID ANN = new UUID(1, 1), BOB = new UUID(1, 2), EVE = new UUID(1, 3);

    @TempDir
    File folder;
    private PhoneStore db;

    @BeforeEach
    void open() throws SQLException {
        db = new PhoneStore(new File(folder, "phone.db"), Logger.getLogger("test"));
        assertTrue(db.isOpen());
        db.savePlayer(ANN, "Ann");
        db.savePlayer(BOB, "Bob");
        db.savePlayer(EVE, "Eve");
    }

    @AfterEach
    void close() {
        db.close();
    }

    @Test
    void writesDoNotWaitForTheDisk() throws Exception {
        assertEquals("wal", db.first(row -> row.getString(1), "PRAGMA journal_mode"));
        assertEquals("1", db.first(row -> row.getString(1), "PRAGMA synchronous"));
        int writes = 300;
        CountDownLatch done = new CountDownLatch(writes);
        long from = System.nanoTime();
        for (int i = 0; i < writes; i++) {
            String name = "Ann" + i;
            db.run(store -> {
                store.savePlayer(ANN, name);
                return name;
            }, saved -> done.countDown());
        }
        assertTrue(done.await(30, TimeUnit.SECONDS));
        System.out.printf("A write takes %.3f ms%n", (System.nanoTime() - from) / 1e6 / writes);
        // What is written is there after the file is opened again
        db.close();
        db = new PhoneStore(new File(folder, "phone.db"), Logger.getLogger("test"));
        assertEquals("Ann299", db.getPlayer(ANN).name());
        assertEquals("ok", db.first(row -> row.getString(1), "PRAGMA integrity_check"));
    }

    @Test
    void nothingStaysOfAQueryThatBreaks() throws Exception {
        for (Throwable problem : new Throwable[]{new StackOverflowError(), new IllegalStateException(), new SQLException()}) {
            db.run(store -> {
                store.addContact(ANN, BOB);
                if (problem instanceof Error error) throw error;
                if (problem instanceof RuntimeException exception) throw exception;
                throw (SQLException) problem;
            }, result -> { });
            CountDownLatch done = new CountDownLatch(1);
            boolean[] found = {true};
            // It commits too, and must not save what was left by the one before
            db.run(store -> store.isContact(ANN, BOB), result -> {
                found[0] = result;
                done.countDown();
            });
            assertTrue(done.await(10, TimeUnit.SECONDS));
            assertFalse(found[0], problem.toString());
        }
    }

    private static byte[] key(int value) {
        byte[] key = new byte[PhoneSecrets.KEY];
        Arrays.fill(key, (byte) value);
        return key;
    }

    private static byte[] secret(byte[] from, byte[] to) {
        return ByteBuffer.allocate(110).put(PhoneSecrets.VERSION).put(from).put(to).array();
    }

    @Test
    void secretsAreKeptAsTheyAre() throws SQLException {
        db.addContact(ANN, BOB);
        db.addContact(BOB, ANN);
        long chat = db.openDirectChat(ANN, BOB).id();
        byte[] ann = key(1), bob = key(2), secret = secret(ann, bob);
        assertNull(db.getKey(ANN));
        assertTrue(db.setKey(ANN, ann, false));
        assertEquals(Status.KEY, db.sendSecret(ANN, chat, secret, 5).status());
        // Bob has no key yet: a text goes as it is
        assertEquals(Status.OK, db.send(ANN, chat, "open", 0, 0, 5).status());
        assertTrue(db.setKey(BOB, bob, false));
        assertEquals(Status.KEY, db.send(ANN, chat, "open", 0, 0, 5).status());
        assertEquals(Status.OK, db.sendSecret(ANN, chat, secret, 5).status());
        assertArrayEquals(secret, db.getMessages(BOB, chat, 1).getFirst().secret());
        assertEquals("", db.getMessages(BOB, chat, 1).getFirst().text());
        assertNull(db.getMessages(BOB, chat, 2).getFirst().secret());
        assertEquals("Зашифровано", db.getChats(BOB, false, true, 10, 0).getFirst().lastText());
        assertEquals(1 + 1, db.countUnread(BOB));

        // The first key stays until the player wants another one
        assertFalse(db.setKey(BOB, key(3), false));
        assertArrayEquals(bob, db.getKey(BOB));
        assertFalse(db.setKey(BOB, bob, true));
        assertTrue(db.setKey(BOB, key(3), true));
        assertEquals(Status.KEY, db.sendSecret(ANN, chat, secret, 5).status());
        assertEquals(Status.OK, db.sendSecret(ANN, chat, secret(ann, key(3)), 5).status());

        // Not in groups, and not by strangers
        assertEquals(Status.KEY, db.sendSecret(ANN, db.createGroup(ANN, "g").id(), secret, 5).status());
        assertEquals(Status.NOT_FOUND, db.sendSecret(EVE, chat, secret, 5).status());
    }

    @Test
    void secretsFromTheModCanBeAnything() {
        java.util.Base64.Encoder base = java.util.Base64.getEncoder();
        assertNull(PhoneSecrets.read(null));
        assertNull(PhoneSecrets.read("?"));
        assertNull(PhoneSecrets.read(base.encodeToString(new byte[110])));
        assertNull(PhoneSecrets.read(base.encodeToString(Arrays.copyOf(secret(key(1), key(2)), PhoneSecrets.AROUND))));
        // Of the last protocol: there is no number in it
        byte[] old = secret(key(1), key(2));
        old[0] = 1;
        assertNull(PhoneSecrets.read(base.encodeToString(old)));
        assertFalse(PhoneSecrets.isLocked(old));
        assertArrayEquals(secret(key(1), key(2)), PhoneSecrets.read(base.encodeToString(secret(key(1), key(2)))));
        byte[] most = Arrays.copyOf(secret(key(1), key(2)), PhoneSecrets.MOST);
        assertArrayEquals(most, PhoneSecrets.read(base.encodeToString(most)));
        assertNull(PhoneSecrets.read(base.encodeToString(Arrays.copyOf(most, most.length + 1))));
    }

    private static byte[] voice(int size) {
        byte[] file = new byte[size];
        file[0] = PhoneVoiceStore.OPEN;
        return file;
    }

    private PhonePage.Voice lastVoice(UUID player, long chat) throws SQLException {
        return db.getMessages(player, chat, 1).getFirst().voice();
    }

    @Test
    void voicesAreHeardOnlyInTheirChat() throws SQLException {
        db.addContact(BOB, ANN);
        long chat = db.openDirectChat(ANN, BOB).id();
        assertEquals(Status.OK, db.sendVoice(ANN, chat, voice(500), 5, 10_000, 10_000).status());
        PhonePage.Voice sent = lastVoice(BOB, chat);
        assertEquals(500, sent.size());
        assertArrayEquals(voice(500), db.voices().load(BOB, sent.id()));
        assertNull(db.voices().load(EVE, sent.id()));
        assertNull(db.voices().load(BOB, sent.id() + 1));
        assertEquals("Голосовое сообщение", db.getChats(BOB, false, true, 10, 0).getFirst().lastText());
        assertEquals(Status.NOT_FOUND, db.sendVoice(ANN, chat, new byte[500], 5, 10_000, 10_000).status());
        assertEquals(Status.NOT_FOUND, db.sendVoice(EVE, chat, voice(500), 5, 10_000, 10_000).status());

        // With keys of both it must be locked, and for them
        db.setKey(ANN, key(1), false);
        db.setKey(BOB, key(2), false);
        assertEquals(Status.KEY, db.sendVoice(ANN, chat, voice(500), 5, 10_000, 10_000).status());
        assertEquals(Status.KEY, db.sendVoice(ANN, chat, secret(key(1), key(3)), 5, 10_000, 10_000).status());
        assertEquals(Status.OK, db.sendVoice(ANN, chat, secret(key(1), key(2)), 5, 10_000, 10_000).status());
        assertArrayEquals(secret(key(1), key(2)), db.voices().load(BOB, lastVoice(BOB, chat).id()));
        // Not to a stranger
        assertEquals(Status.TEXT_ONLY, db.sendVoice(EVE, db.openDirectChat(EVE, ANN).id(), voice(500), 5, 10_000, 10_000).status());
    }

    @Test
    void oldVoicesMakeRoom() throws SQLException {
        long group = db.createGroup(ANN, "g").id();
        db.addContact(BOB, ANN);
        db.addToGroup(ANN, group, BOB, 5);
        db.sendVoice(ANN, group, voice(400), 5, 1000, 5000);
        PhonePage.Voice first = lastVoice(ANN, group);
        db.sendVoice(ANN, group, voice(400), 5, 1000, 5000);
        PhonePage.Voice second = lastVoice(ANN, group);
        db.sendVoice(ANN, group, voice(400), 5, 1000, 5000);
        assertNull(db.voices().load(ANN, first.id()));
        assertArrayEquals(voice(400), db.voices().load(ANN, second.id()));
        assertEquals(List.of(0, 400, 400), db.getMessages(ANN, group, 3).stream().map(message -> message.voice().size()).toList());
        // The room of everybody
        db.sendVoice(BOB, group, voice(400), 5, 1000, 900);
        assertNull(db.voices().load(ANN, second.id()));
        assertEquals(2, new File(folder, "voice").list().length);
        db.removeFromGroup(ANN, group, ANN);
        db.removeFromGroup(BOB, group, BOB);
        assertEquals(0, new File(folder, "voice").list().length);
    }

    @Test
    void typingIsSeenByFriends() throws SQLException {
        long chat = db.openDirectChat(ANN, BOB).id();
        db.send(ANN, chat, "hi", 0, 0, 5);
        // A request is not accepted yet
        assertEquals(List.of(), db.getTypingReaders(ANN, chat));
        db.accept(BOB, chat);
        assertEquals(List.of(BOB), db.getTypingReaders(ANN, chat));
        assertEquals(List.of(), db.getTypingReaders(EVE, chat));
        db.setBlocked(BOB, ANN, true);
        assertEquals(List.of(), db.getTypingReaders(ANN, chat));
        assertEquals(List.of(), db.getTypingReaders(BOB, chat));
    }

    /** The same bytes are read in the tests of the mod. */
    @Test
    void theChatOnTheWire() {
        UUID id = new UUID(1, 2);
        PhonePage.Line line = new PhonePage.Line(id, null, "", null, 0, null, null, null, 17, List.of(), new byte[]{1, 2, 3}, new PhonePage.Voice(5, 9));
        String hex = java.util.HexFormat.of().formatHex(ModScreens.write(new ModScreens.View("chat/1", true, "red", "ocean", false, 0), new PhonePage.ChatPage("Bob", "b", "d", "s", "h", 256,
            "a", false, List.of(line), null, new PhonePage.Header(id, true, "c", null, key(7), null), "z", null, List.of(), 60)));
        assertTrue(hex.endsWith("0000000000000011" + "00" + "0003010203" + "000000000000000500000009" + "ffff" + "01" + "00000000000000010000000000000002" + "01" + "000163" + "ffff" + "01" + "07".repeat(32) + "00"
            + "00017a" + "ffff" + "00" + "003c"), hex);
        byte[] message = ByteBuffer.allocate(34).put((byte) 0x28).put((byte) 1).put(key(7)).array();
        assertArrayEquals(key(7), ((ModProtocol.ChatKey) ModProtocol.read(message)).key());
        assertNull(ModProtocol.read(Arrays.copyOf(message, 33)));
        assertNull(ModProtocol.read(Arrays.copyOf(message, 35)));
    }

    @Test
    void strangersWaitAmongRequests() throws SQLException {
        Chat chat = db.openDirectChat(EVE, ANN);
        PhoneStore.Sent sent = db.send(EVE, chat.id(), "hi", 0, 0, 2);
        assertEquals(Set.of(ANN), sent.requests());
        assertTrue(sent.first());
        assertEquals(0, db.countUnread(ANN));
        assertEquals(1, db.countRequests(ANN));
        assertTrue(db.getChats(ANN, false, true, 10, 0).isEmpty());
        assertEquals(1, db.getRequests(ANN, 10, 0).size());
        assertEquals(1, db.getChats(EVE, false, true, 10, 0).size());

        assertEquals(Status.TEXT_ONLY, db.send(EVE, chat.id(), "", 5, 0, 2).status());
        assertFalse(db.send(EVE, chat.id(), "hello?", 0, 0, 2).first());
        assertEquals(Status.WAIT, db.send(EVE, chat.id(), "HELLO", 0, 0, 2).status());

        // Declined: it goes away, but the limit does not begin again
        db.decline(ANN, chat.id());
        assertEquals(0, db.countRequests(ANN));
        assertEquals(Status.WAIT, db.send(EVE, chat.id(), "HELLO", 0, 0, 2).status());

        db.accept(ANN, chat.id());
        assertEquals(Status.OK, db.send(EVE, chat.id(), "HELLO", 0, 0, 2).status());
        assertEquals(1, db.countUnread(ANN));
    }

    @Test
    void contactsAndAnswersNeedNoRequest() throws SQLException {
        db.addContact(ANN, BOB);
        Chat chat = db.openDirectChat(BOB, ANN);
        assertTrue(db.send(BOB, chat.id(), "hi", 0, 0, 1).requests().isEmpty());
        assertEquals(1, db.countUnread(ANN));

        Chat other = db.openDirectChat(EVE, ANN);
        db.send(EVE, other.id(), "hi", 0, 0, 1);
        assertEquals(1, db.countRequests(ANN));
        db.addContact(ANN, EVE);
        assertEquals(0, db.countRequests(ANN));
        // It does not become a request again
        db.removeContact(ANN, EVE);
        assertEquals(0, db.countRequests(ANN));

        Chat third = db.openDirectChat(EVE, BOB);
        db.send(EVE, third.id(), "hi", 0, 0, 1);
        db.send(BOB, third.id(), "hello", 0, 0, 1);
        assertEquals(0, db.countRequests(BOB));
        assertEquals(Status.OK, db.send(EVE, third.id(), "again", 0, 0, 1).status());
    }

    @Test
    void groupsOfStrangers() throws SQLException {
        Chat group = db.createGroup(EVE, "Club");
        db.addContact(BOB, EVE);
        assertEquals(Status.OK, db.addToGroup(EVE, group.id(), ANN, 10));
        assertEquals(Status.OK, db.addToGroup(EVE, group.id(), BOB, 10));
        assertEquals(1, db.countRequests(ANN));
        assertEquals(0, db.countRequests(BOB));
        db.decline(ANN, group.id());
        assertNull(db.getChat(ANN, group.id()));
    }

    @Test
    void pinnedGoFirst() throws SQLException {
        Chat first = db.openDirectChat(ANN, BOB), second = db.openDirectChat(ANN, EVE);
        db.send(ANN, first.id(), "1", 0, 0, 5);
        db.send(ANN, second.id(), "2", 0, 0, 5);
        assertEquals(second, db.getChats(ANN, false, true, 10, 0).getFirst().chat());
        assertEquals(Status.OK, db.togglePin(ANN, first.id(), 1));
        assertEquals(first, db.getChats(ANN, false, true, 10, 0).getFirst().chat());
        assertTrue(db.getChats(ANN, false, true, 10, 0).getFirst().pinned());
        assertEquals(Status.FULL, db.togglePin(ANN, second.id(), 1));
        assertEquals(Status.OK, db.togglePin(ANN, first.id(), 1));
        assertFalse(db.getChats(ANN, false, true, 10, 0).stream().anyMatch(PhoneStore.Summary::pinned));
    }

    @Test
    void partsOfTheBlogAndSharing() throws SQLException {
        long post = db.media().addPost(ANN, "hello", 0, PhoneFeed.POSTS), offer = db.media().addPost(ANN, "diamonds", 0, PhoneFeed.TRADE);
        PhoneFeed trade = new PhoneFeed(PhoneFeed.TRADE), posts = new PhoneFeed(PhoneFeed.POSTS), work = new PhoneFeed(PhoneFeed.WORK);
        assertEquals(offer, trade.at(db, BOB, Set.of(), 0));
        assertNull(trade.at(db, BOB, Set.of(), 1));
        assertEquals(post, posts.at(db, BOB, Set.of(), 0));
        assertNull(work.at(db, BOB, Set.of(), 0));

        Chat chat = db.openDirectChat(BOB, EVE);
        db.send(BOB, chat.id(), "", 0, offer, 5);
        List<PhoneStore.Message> messages = db.getMessages(EVE, chat.id(), 10);
        assertEquals(new PhoneStore.SharedPost(offer, ANN, "Ann", "diamonds", false), messages.getFirst().post());
        // Not for those the author has blocked, and not after it is deleted
        db.setBlocked(ANN, EVE, true);
        assertNull(db.getMessages(EVE, chat.id(), 10).getFirst().post().author());
        db.setBlocked(ANN, EVE, false);
        db.media().deletePost(ANN, false, offer);
        assertNull(db.getMessages(EVE, chat.id(), 10).getFirst().post().author());
    }

    @Test
    void administratorsSeeEveryComplaint() throws SQLException {
        var about = new PhoneReportStore.Form("Игрок", "Ann", "something happened", "now", "", "", List.of());
        long byBob = db.reports().add(BOB, about, 1), byAnn = db.reports().add(ANN, about, 2);
        assertEquals(2, db.reports().count(PhoneReportStore.Status.PENDING));
        assertEquals(List.of(byBob, byAnn), db.reports().with(PhoneReportStore.Status.PENDING, 10, 0).stream().map(PhoneReportStore.Report::id).toList());
        assertEquals(byBob, db.reports().get(byBob, ANN, true).id());
        // A player still sees only their own
        assertNull(db.reports().get(byBob, ANN, false));
        assertEquals(byAnn, db.reports().get(byAnn, ANN, false).id());
    }

    @Test
    void reactionsToMessages() throws SQLException {
        db.addContact(ANN, BOB);
        db.addContact(BOB, ANN);
        long chat = db.openDirectChat(ANN, BOB).id();
        db.send(ANN, chat, "hi", 0, 0, 5);
        long message = db.getMessages(ANN, chat, 1).getFirst().id();
        assertTrue(db.reactions().toggle(BOB, chat, message, 0));
        assertTrue(db.reactions().toggle(ANN, chat, message, 0));
        assertEquals(List.of(new PhoneReactionStore.Reaction(0, 2, true)), db.reactions().of(ANN, chat, message).get(message));
        // Another one replaces it, the same one takes it back
        db.reactions().toggle(BOB, chat, message, 3);
        assertEquals(List.of(new PhoneReactionStore.Reaction(0, 1, true), new PhoneReactionStore.Reaction(3, 1, false)), db.reactions().of(ANN, chat, message).get(message));
        db.reactions().toggle(ANN, chat, message, 0);
        assertEquals(List.of(new PhoneReactionStore.Reaction(3, 1, true)), db.reactions().of(BOB, chat, message).get(message));
        // Not strangers, not unknown kinds, not a message of another chat
        assertFalse(db.reactions().toggle(EVE, chat, message, 0));
        assertFalse(db.reactions().toggle(ANN, chat, message, PhoneReactionStore.KINDS));
        long other = db.openDirectChat(EVE, BOB).id();
        db.send(EVE, other, "psst", 0, 0, 5);
        assertFalse(db.reactions().toggle(EVE, other, message, 0));
        // Bob has not accepted this chat yet
        assertFalse(db.reactions().toggle(BOB, other, db.getMessages(EVE, other, 1).getFirst().id(), 0));
        db.setBlocked(BOB, ANN, true);
        assertFalse(db.reactions().toggle(ANN, chat, message, 0));
    }

    @Test
    void likesOfComments() throws SQLException {
        long post = db.media().addPost(ANN, "post", 0, 0), another = db.media().addPost(ANN, "another", 0, 0);
        db.media().addComment(BOB, post, "nice");
        long comment = db.media().getComments(ANN, post, 10).getFirst().id();
        assertTrue(db.media().toggleCommentLike(ANN, post, comment));
        assertTrue(db.media().toggleCommentLike(EVE, post, comment));
        assertEquals(2, db.media().getComments(ANN, post, 10).getFirst().likes());
        assertTrue(db.media().getComments(ANN, post, 10).getFirst().liked());
        assertFalse(db.media().getComments(BOB, post, 10).getFirst().liked());
        db.media().toggleCommentLike(ANN, post, comment);
        assertEquals(1, db.media().getComments(ANN, post, 10).getFirst().likes());
        assertFalse(db.media().toggleCommentLike(ANN, another, comment));
        // Everything goes with the post
        assertTrue(db.media().deletePost(ANN, false, post));
        assertEquals("0", db.first(row -> row.getString(1), "SELECT COUNT(*) FROM comment_likes"));
    }

    @Test
    void tracksAreRenamedByTheirOwners() throws Exception {
        // One packet of two bytes
        byte[] data = {0, 2, 7, 7};
        long id = db.music().add(ANN, "track01", MusicTrack.read(data), data, 0);
        db.music().rename(ANN, id, "Сансара");
        assertEquals("Сансара", db.music().getTrack(ANN, id).title());
        db.music().rename(BOB, id, "stolen");
        assertEquals("Сансара", db.music().getTracks(ANN).getFirst().title());
        assertEquals(1, db.music().load(id).packets());
    }

    @Test
    void notesAndGames() throws SQLException {
        long note = db.notes().add(ANN, 2);
        db.notes().save(ANN, note, "one\ntwo");
        db.notes().save(BOB, note, "stolen");
        assertEquals("one\ntwo", db.notes().get(ANN, note).text());
        assertNull(db.notes().get(BOB, note));
        long second = db.notes().add(ANN, 2);
        db.notes().save(ANN, second, "later");
        assertEquals(0, db.notes().add(ANN, 2));
        db.notes().togglePin(ANN, note);
        assertEquals(note, db.notes().of(ANN).getFirst().id());

        long game = db.chess().add(ANN, BOB, 0, ANN, PhoneChessStore.State.PLAYING);
        assertTrue(db.chess().get(game).isTurnOf(ANN));
        db.chess().update(game, "e2e4", PhoneChessStore.State.PLAYING, null);
        assertTrue(db.chess().get(game).isTurnOf(BOB));
        assertFalse(db.chess().get(game).isTurnOf(ANN));
        assertEquals("Ann", db.chess().get(game).otherName(BOB));
    }
}
