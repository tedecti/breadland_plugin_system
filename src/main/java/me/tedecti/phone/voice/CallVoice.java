package me.tedecti.phone.voice;

import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** Carries voices between the callers. Its own type, so that the plugin works without Simple Voice Chat installed. */
public interface CallVoice {
    /** @param listeners who hears each speaker through the phone; replaces what was set before */
    void setListeners(Map<UUID, Set<UUID>> listeners);

    /** @return false if the player has no voice chat mod or has turned it off */
    boolean isConnected(UUID player);
}
