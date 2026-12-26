package me.tedecti.phone;

import me.tedecti.phone.voice.MusicSpeaker;

import java.io.IOException;
import java.util.Arrays;

/** A track in the memory: packets of the voice chat one after another, each with two bytes of length before it. */
final class MusicTrack {
    private final byte[] data;
    /** Where the packets begin. */
    private final int[] starts;

    private MusicTrack(byte[] data, int[] starts) {
        this.data = data;
        this.starts = starts;
    }

    static MusicTrack read(byte[] data) throws IOException {
        int[] starts = new int[1024];
        int count = 0, at = 0;
        while (at < data.length) {
            if (count == starts.length) starts = Arrays.copyOf(starts, count * 2);
            starts[count++] = at;
            if (at + 2 > data.length) throw new IOException("The track is cut");
            at += 2 + length(data, at);
        }
        if (count == 0 || at != data.length) throw new IOException("The track is cut");
        return new MusicTrack(data, Arrays.copyOf(starts, count));
    }

    private static int length(byte[] data, int at) {
        return (data[at] & 0xFF) << 8 | data[at + 1] & 0xFF;
    }

    int packets() {
        return starts.length;
    }

    byte[] packet(int index) {
        int from = starts[index] + 2;
        return Arrays.copyOfRange(data, from, from + length(data, starts[index]));
    }

    int seconds() {
        return packets() * MusicSpeaker.FRAME_MILLIS / 1000;
    }
}
