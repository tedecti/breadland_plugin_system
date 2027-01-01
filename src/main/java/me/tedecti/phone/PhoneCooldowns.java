package me.tedecti.phone;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

/** What a player may not do again right away. A usual mod never comes close to this: it is for those who send taps by a program. */
final class PhoneCooldowns {
    /** One player rarely has more than a few. */
    private static final int MANY = 100;

    private final Map<UUID, Map<String, Long>> until = new HashMap<>();

    /** @return false if the player has done this less than so many milliseconds ago; then nothing changes */
    boolean pass(UUID player, String what, long millis) {
        return pass(player, what, millis, System.currentTimeMillis());
    }

    boolean pass(UUID player, String what, long millis, long now) {
        Map<String, Long> own = until.computeIfAbsent(player, id -> new HashMap<>());
        if (own.getOrDefault(what, 0L) > now) return false;
        if (own.size() >= MANY) own.values().removeIf(end -> end <= now);
        own.put(what, now + millis);
        return true;
    }

    /** Those who come back at once find everything as it was. */
    void tidy() {
        long now = System.currentTimeMillis();
        until.values().removeIf(own -> {
            own.values().removeIf(end -> end <= now);
            return own.isEmpty();
        });
    }
}
