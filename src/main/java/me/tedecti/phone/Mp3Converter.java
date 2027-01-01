package me.tedecti.phone;

import javazoom.jl.decoder.Bitstream;
import javazoom.jl.decoder.Decoder;
import javazoom.jl.decoder.Header;
import javazoom.jl.decoder.JavaLayerException;
import javazoom.jl.decoder.SampleBuffer;
import me.tedecti.phone.voice.MusicSpeaker;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

/**
 * Makes the packets of the voice chat out of an MP3, once for each track: after that playing it costs next to nothing.
 * The file comes from a client and can be anything, so it is unpacked by a library in pure Java.
 */
final class Mp3Converter {
    /** Tracks are much louder than people. */
    private static final double GAIN = 0.7;

    /** @param text for the player */
    static final class BadFile extends Exception {
        BadFile(String text) {
            super(text);
        }
    }

    private final MusicSpeaker.Encoder encoder;
    private final int maxPackets;
    private final ByteArrayOutputStream out = new ByteArrayOutputStream();
    private final short[] frame = new short[MusicSpeaker.FRAME_SAMPLES];
    private int filled, packets;
    /** The last four samples of the file and the place between the middle two that is taken next. */
    private double s0, s1, s2, s3, place;

    private Mp3Converter(MusicSpeaker.Encoder encoder, int maxSeconds) {
        this.encoder = encoder;
        this.maxPackets = maxSeconds * 1000 / MusicSpeaker.FRAME_MILLIS;
    }

    /** @return the track for {@link MusicTrack#read} */
    static byte[] convert(byte[] mp3, int maxSeconds, MusicSpeaker.Encoder encoder) throws BadFile {
        Mp3Converter converter = new Mp3Converter(encoder, maxSeconds);
        try {
            converter.run(mp3);
        } catch (JavaLayerException | RuntimeException e) {
            // Many files have something else at the end: what has been read is enough
            if (converter.packets == 0) throw new BadFile("Не получилось прочитать MP3");
        }
        if (converter.packets < 1000 / MusicSpeaker.FRAME_MILLIS) throw new BadFile("Не получилось прочитать MP3");
        return converter.out.toByteArray();
    }

    /**
     * Where the sound begins. The library would take as much memory as the tag at the beginning says it has, which may be
     * 256 MB in a file of 5 KB, so it never sees the tags.
     */
    static int skipTags(byte[] mp3) throws BadFile {
        int at = 0;
        while (mp3.length - at >= 3 && mp3[at] == 'I' && mp3[at + 1] == 'D' && mp3[at + 2] == '3') {
            if (mp3.length - at < 10) throw new BadFile("Не получилось прочитать MP3");
            int size = (mp3[at + 6] & 127) << 21 | (mp3[at + 7] & 127) << 14 | (mp3[at + 8] & 127) << 7 | mp3[at + 9] & 127;
            // This flag says that the header is repeated at the end
            size += (mp3[at + 5] & 16) != 0 ? 20 : 10;
            if (size >= mp3.length - at) throw new BadFile("Не получилось прочитать MP3");
            at += size;
        }
        return at;
    }

    private void run(byte[] mp3) throws JavaLayerException, BadFile {
        int from = skipTags(mp3);
        Bitstream in = new Bitstream(new ByteArrayInputStream(mp3, from, mp3.length - from));
        Decoder decoder = new Decoder();
        for (Header header = in.readFrame(); header != null; header = in.readFrame()) {
            SampleBuffer samples = (SampleBuffer) decoder.decodeFrame(header, in);
            int channels = samples.getChannelCount();
            double step = (double) header.frequency() / MusicSpeaker.SAMPLE_RATE;
            short[] data = samples.getBuffer();
            for (int i = 0; i + channels <= samples.getBufferLength(); i += channels) {
                add((channels == 2 ? (data[i] + data[i + 1]) / 2.0 : data[i]) * GAIN, step);
            }
            in.closeFrame();
        }
        while (filled > 0) put(0);
    }

    /** Another sample of the file: makes as many of ours as fit before it. */
    private void add(double sample, double step) throws BadFile {
        s0 = s1;
        s1 = s2;
        s2 = s3;
        s3 = sample;
        for (; place < 1; place += step) {
            // A smooth curve through four points
            double a = (3 * (s1 - s2) + s3 - s0) / 2, b = s0 - 2.5 * s1 + 2 * s2 - s3 / 2, c = (s2 - s0) / 2;
            put(((a * place + b) * place + c) * place + s1);
        }
        place--;
    }

    private void put(double sample) throws BadFile {
        frame[filled++] = (short) Math.clamp(Math.round(sample), Short.MIN_VALUE, Short.MAX_VALUE);
        if (filled < frame.length) return;
        filled = 0;
        if (packets++ >= maxPackets) throw new BadFile("Трек длиннее " + maxPackets * MusicSpeaker.FRAME_MILLIS / 60_000 + " мин");
        byte[] packet = encoder.encode(frame);
        out.write(packet.length >> 8);
        out.write(packet.length);
        out.writeBytes(packet);
    }
}
