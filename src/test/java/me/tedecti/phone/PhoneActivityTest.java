package me.tedecti.phone;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PhoneActivityTest {
    @Test
    void onlyTheAppIsSeen() {
        assertEquals("messages", PhoneActivity.of("chat/17"));
        assertEquals("messages", PhoneActivity.of("app/messages/2"));
        assertEquals("home", PhoneActivity.of("home"));
        assertEquals("chess", PhoneActivity.of("chess/5"));
        assertEquals("uno", PhoneActivity.of("unoinvite/3"));
        assertEquals("notes", PhoneActivity.of("note/8"));
        assertEquals("call", PhoneActivity.of("incoming"));
        assertEquals("clips", PhoneActivity.of("clips/4"));
        assertEquals("blog", PhoneActivity.of("feed/0/3"));
        assertEquals("camera", PhoneActivity.of("app/camera"));
    }

    @Test
    void chatsAreNeverShown() {
        for (String screen : new String[]{"app/messages", "app/messages/2", "chat/17", "newchat", "compose/x", "newgroup", "group/3", "groupadd/3", "member/3/x", "leaving/3", "requests", "attach/3", "shot/3",
            "share/5", "sharepost/5", "lock", "app/reports", "report/5", "reportedit/x", "reportreply/1", "something new"}) assertFalse(PhoneActivity.isShown(screen), screen);
        for (String screen : new String[]{"home", "app/browser", "app/camera", "clips/4", "feed/0/3", "comments/5", "note/8", "chess/5", "incall", "app/contacts", "photo/2"}) assertTrue(PhoneActivity.isShown(screen), screen);
    }

    @Test
    void complaintsAreNotGivenAway() {
        for (String screen : new String[]{"app/reports", "app/reports/2", "report/5", "reportedit/x", "reportreply/1"}) assertEquals("other", PhoneActivity.of(screen), screen);
        assertEquals("other", PhoneActivity.of("app/unknown"));
        assertEquals("other", PhoneActivity.of("app"));
    }
}
