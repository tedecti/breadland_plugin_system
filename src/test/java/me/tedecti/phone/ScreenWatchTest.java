package me.tedecti.phone;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ScreenWatchTest {
    private static final UUID OWNER = new UUID(0, 1), ANN = new UUID(0, 2), BOB = new UUID(0, 3), EVE = new UUID(0, 4);
    private final List<String> log = new ArrayList<>();
    private final ScreenWatch watch = new ScreenWatch(new ScreenWatch.Out() {
        @Override
        public void watch(UUID owner, boolean on) {
            log.add((on ? "on " : "off ") + owner.getLeastSignificantBits());
        }

        @Override
        public void show(UUID viewer, byte[] picture) {
            log.add(viewer.getLeastSignificantBits() + " sees " + picture[0]);
        }
    });

    @BeforeEach
    void load() {
        watch.load(2, 1500);
    }

    private List<String> said() {
        List<String> all = List.copyOf(log);
        log.clear();
        return all;
    }

    @Test
    void asksOnlyWhileSomebodyLooks() {
        watch.look(ANN, OWNER, 0);
        watch.look(BOB, OWNER, 0);
        assertEquals(List.of("on 1"), said());
        watch.picture(OWNER, 1, new byte[]{7}, 0);
        assertEquals(List.of("2 sees 7", "3 sees 7"), said());
        watch.look(ANN, null, 10);
        assertEquals(List.of(), said());
        watch.look(BOB, null, 10);
        assertEquals(List.of("off 1"), said());
        assertFalse(watch.isNew(OWNER, 2));
    }

    @Test
    void whoeverComesLaterGetsTheLastPicture() {
        watch.look(ANN, OWNER, 0);
        watch.picture(OWNER, 1, new byte[]{7}, 0);
        said();
        watch.look(BOB, OWNER, 5);
        assertEquals(List.of("3 sees 7"), said());
        // One too many
        watch.look(EVE, OWNER, 5);
        watch.picture(OWNER, 2, new byte[]{8}, 6);
        assertEquals(List.of("2 sees 8", "3 sees 8"), said());
    }

    @Test
    void theLastPictureIsNotLostOnASlowRoad() {
        watch.look(ANN, OWNER, 0);
        for (int i = 1; i <= 6; i++) watch.picture(OWNER, i, new byte[]{(byte) i}, i);
        assertEquals(List.of("on 1", "2 sees 1", "2 sees 2", "2 sees 3", "2 sees 4"), said());
        watch.answered(ANN, OWNER, 1, 50);
        assertEquals(List.of("2 sees 6"), said());
        watch.answered(ANN, OWNER, 6, 60);
        assertEquals(List.of(), said());
    }

    @Test
    void isForgottenWithoutReminders() {
        watch.look(ANN, OWNER, 0);
        watch.look(ANN, OWNER, 2000);
        watch.tick(4000);
        assertTrue(watch.isWatched(OWNER));
        watch.tick(5001);
        assertEquals(List.of("on 1", "off 1"), said());
    }

    @Test
    void leaving() {
        watch.look(ANN, OWNER, 0);
        watch.look(OWNER, ANN, 0);
        watch.look(ANN, BOB, 1);
        assertEquals(List.of("on 1", "on 2", "off 1", "on 3"), said());
        watch.onQuit(ANN);
        assertEquals(List.of("off 3"), said());
        watch.tick(100_000);
        watch.look(OWNER, ANN, 100_001);
        assertEquals(List.of("on 2"), said());
        watch.clear();
        assertEquals(List.of("off 2"), said());
    }
}
