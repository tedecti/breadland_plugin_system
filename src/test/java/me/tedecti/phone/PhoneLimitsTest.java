package me.tedecti.phone;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;
import java.sql.SQLException;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What a mod that has been changed must not be able to do to others. */
class PhoneLimitsTest {
    private static final UUID ANN = new UUID(1, 1), BOB = new UUID(1, 2), EVE = new UUID(1, 3);

    @TempDir
    File folder;
    private PhoneStore db;

    @BeforeEach
    void open() throws SQLException {
        Logger logger = Logger.getLogger("limits");
        logger.setLevel(Level.OFF);
        db = new PhoneStore(new File(folder, "phone.db"), logger);
        db.savePlayer(ANN, "Ann");
        db.savePlayer(BOB, "Bob");
        db.savePlayer(EVE, "Eve");
    }

    @AfterEach
    void close() {
        db.close();
    }

    @Test
    void invitationsHaveLimits() throws SQLException {
        for (int i = 0; i < PhoneStore.MAX_OWN_GROUPS; i++) {
            long group = db.createGroup(EVE, "g" + i).id();
            assertEquals(PhoneStore.Status.OK, db.addToGroup(EVE, group, BOB, 10));
        }
        assertNull(db.createGroup(EVE, "one more"));
        // As many strangers wait as may: no more of them
        long annsGroup = db.createGroup(ANN, "a").id();
        db.addContact(EVE, ANN);
        db.addToGroup(ANN, annsGroup, EVE, 10);
        assertEquals(PhoneStore.Status.TOO_MANY, db.addToGroup(EVE, annsGroup, BOB, 10));
        db.addContact(BOB, EVE);
        assertEquals(PhoneStore.Status.OK, db.addToGroup(EVE, annsGroup, BOB, 10));
    }

    @Test
    void anInvitationTurnedDownIsNotRepeated() throws SQLException {
        long group = db.createGroup(EVE, "g").id();
        db.addToGroup(EVE, group, BOB, 10);
        db.decline(BOB, group);
        assertEquals(PhoneStore.Status.BLOCKED, db.addToGroup(EVE, group, BOB, 10));
        db.addContact(BOB, EVE);
        assertEquals(PhoneStore.Status.OK, db.addToGroup(EVE, group, BOB, 10));
        // Whoever was in the group and left may be called back
        db.removeFromGroup(BOB, group, BOB);
        db.removeContact(BOB, EVE);
        assertEquals(PhoneStore.Status.OK, db.addToGroup(EVE, group, BOB, 10));
    }

    @Test
    void theGroupGoesToSomebodyWhoHasAcceptedIt() throws SQLException {
        long group = db.createGroup(ANN, "g").id();
        db.addToGroup(ANN, group, BOB, 10);
        db.addContact(EVE, ANN);
        db.addToGroup(ANN, group, EVE, 10);
        db.removeFromGroup(ANN, group, ANN);
        assertEquals(EVE, db.getChat(EVE, group).owner());
    }

    @Test
    void repeatedCallsAreOneLine() throws SQLException {
        db.addCall(BOB, ANN, "Ann", 0, PhoneStore.CallKind.INCOMING, 60);
        for (int i = 0; i < 300; i++) {
            db.addCall(BOB, EVE, "Eve", 0, PhoneStore.CallKind.MISSED, 0);
            db.addCall(BOB, null, "Group", 7, PhoneStore.CallKind.MISSED, 0);
        }
        assertEquals(3, db.getCalls(BOB, 100, 0).size());
        assertEquals(ANN, db.getCalls(BOB, 100, 0).getLast().peer());
    }

    @Test
    void unreadStopsAtItsLimit() throws SQLException {
        long group = db.createGroup(ANN, "g").id();
        db.addContact(BOB, ANN);
        db.addToGroup(ANN, group, BOB, 10);
        for (int i = 0; i < 5; i++) db.send(ANN, group, "hi", 0, 0, 3);
        assertEquals(5, db.countUnread(BOB));
        for (int i = 0; i < PhoneStore.MAX_UNREAD; i++) db.send(ANN, group, "hi", 0, 0, 3);
        assertEquals(PhoneStore.MAX_UNREAD, db.countUnread(BOB));
    }

    @Test
    void aFailedQueryAnswers() throws Exception {
        CompletableFuture<String> answer = new CompletableFuture<>();
        db.run(store -> {
            throw new SQLException("broken");
        }, done -> answer.complete("done"), () -> answer.complete("failed"));
        assertEquals("failed", answer.get(5, TimeUnit.SECONDS));
    }

    @Test
    void tagsOfMp3AreSkipped() throws Exception {
        byte[] bomb = new byte[5000];
        bomb[0] = 'I';
        bomb[1] = 'D';
        bomb[2] = '3';
        for (int i = 6; i < 10; i++) bomb[i] = 127;
        assertThrows(Mp3Converter.BadFile.class, () -> Mp3Converter.skipTags(bomb));
        byte[] tagged = new byte[100];
        tagged[0] = 'I';
        tagged[1] = 'D';
        tagged[2] = '3';
        tagged[9] = 20;
        assertEquals(30, Mp3Converter.skipTags(tagged));
        assertEquals(0, Mp3Converter.skipTags(new byte[2]));
    }

    @Test
    void cooldowns() {
        PhoneCooldowns cooldowns = new PhoneCooldowns();
        assertTrue(cooldowns.pass(ANN, "call", 5000, 1000));
        assertFalse(cooldowns.pass(ANN, "call", 5000, 5999));
        assertTrue(cooldowns.pass(ANN, "other", 5000, 5999));
        assertTrue(cooldowns.pass(BOB, "call", 5000, 5999));
        assertTrue(cooldowns.pass(ANN, "call", 5000, 6000));
    }

    @Test
    void pagesOfAnyNumberAreOnlyEmpty() throws SQLException {
        int offset = PhoneSocial.offset(Integer.MAX_VALUE, 30);
        assertTrue(offset > 0);
        assertTrue(db.getChats(ANN, false, true, 31, offset).isEmpty());
    }
}
