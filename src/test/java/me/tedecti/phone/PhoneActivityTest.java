package me.tedecti.phone;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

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
    void complaintsAreNotGivenAway() {
        for (String screen : new String[]{"app/reports", "app/reports/2", "report/5", "reportedit/x", "reportreply/1"}) assertEquals("other", PhoneActivity.of(screen), screen);
        assertEquals("other", PhoneActivity.of("app/unknown"));
        assertEquals("other", PhoneActivity.of("app"));
    }
}
