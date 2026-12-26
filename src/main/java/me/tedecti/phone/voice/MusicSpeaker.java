package me.tedecti.phone.voice;

import org.bukkit.entity.Player;

import java.util.Set;
import java.util.UUID;

/** Plays sound from a player to everyone around. Its own type, so that the plugin works without Simple Voice Chat installed. */
public interface MusicSpeaker {
    /** Of one packet, in milliseconds and in samples: 48000 a second, one channel. */
    int FRAME_MILLIS = 20, FRAME_SAMPLES = 960, SAMPLE_RATE = 48_000;

    /** Packs {@link #FRAME_SAMPLES} samples at a time. Remembers what was before, so each track needs its own. */
    interface Encoder extends AutoCloseable {
        byte[] encode(short[] samples);

        @Override
        void close();
    }

    /** Sound that comes from one player. Packets can be sent from any thread. */
    interface Source {
        void send(byte[] packet);

        /** Nothing more for now. */
        void flush();

        /**
         * Main thread.
         *
         * @param hiddenFrom who must not hear it, because they must not know that the player is there
         */
        void follow(Player player, Set<UUID> hiddenFrom);
    }

    /** @return false until the voice chat has started */
    boolean isReady();

    /** @return null if the voice chat cannot do it. Any thread */
    Encoder createEncoder();

    /** @return null if the voice chat cannot do it */
    Source createSource(Player player, float distance);

    /** @return false if the player has no voice chat mod or has turned it off */
    boolean isConnected(UUID player);
}
