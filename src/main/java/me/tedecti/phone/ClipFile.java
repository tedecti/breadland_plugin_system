package me.tedecti.phone;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.function.BiConsumer;

/**
 * A video of the video app in one file: "BCLP", four bytes with the length of the sound, the sound (Ogg Vorbis, may be
 * empty) and the picture (MP4 with one H.264 track and nothing else). The server never unpacks it, only looks through the
 * headers, see also {@link Mp4Check}: what it lets in goes to the games of other players.
 */
final class ClipFile {
    private static final int MAGIC = 0x42434C50, HEADER = 8;
    /** Of the H.264 profiles the mod draws only this one without mistakes. */
    private static final int BASELINE = 66;
    private static final int MAX_FPS = 31, MAX_REFERENCES = 4;
    /** Media, its information, its tables. */
    private static final int MAX_DEPTH = 3;

    /** @param text for the player */
    static final class BadClip extends Exception {
        BadClip(String text) {
            super(text);
        }
    }

    record Info(int millis, int width, int height) {}

    /** What is found in the MP4. */
    private static final class Track {
        int tracks, width, height, samples;
        long bytes;
        double seconds;
        boolean picture;
    }

    private ClipFile() {}

    static byte[] pack(byte[] ogg, byte[] mp4) {
        return ByteBuffer.allocate(HEADER + ogg.length + mp4.length).putInt(MAGIC).putInt(ogg.length).put(ogg).put(mp4).array();
    }

    static Info check(byte[] file, int maxSeconds, int maxHeight) throws BadClip {
        try {
            ByteBuffer in = ByteBuffer.wrap(file);
            if (in.getInt() != MAGIC) throw new BadClip("Это не видео");
            int sound = in.getInt();
            if (sound < 0 || sound > in.remaining()) throw new BadClip("Файл повреждён");
            if (sound > 0) checkSound(in.slice(HEADER, sound), maxSeconds);
            return checkPicture(in.slice(HEADER + sound, file.length - HEADER - sound), maxSeconds, maxHeight);
        } catch (BufferUnderflowException | IndexOutOfBoundsException | IllegalArgumentException e) {
            throw new BadClip("Файл повреждён");
        }
    }

    // --- The sound ---

    private static void checkSound(ByteBuffer ogg, int maxSeconds) throws BadClip {
        // The first page has one packet: 1, "vorbis", version, channels, rate
        if (ogg.getInt(0) != 0x4F676753) throw new BadClip("Звук должен быть в Ogg Vorbis");
        int packet = 27 + (ogg.get(26) & 0xFF);
        byte[] name = new byte[7];
        ogg.get(packet, name);
        if (!new String(name, StandardCharsets.ISO_8859_1).equals("\u0001vorbis")) throw new BadClip("Звук должен быть в Ogg Vorbis");
        int channels = ogg.get(packet + 11) & 0xFF, rate = Integer.reverseBytes(ogg.getInt(packet + 12));
        if (channels < 1 || channels > 2 || rate < 8000 || rate > 48_000) throw new BadClip("Звук: нужно 1–2 канала и до 48 кГц");
        long samples = 0;
        for (int at = 0; at < ogg.limit(); ) {
            if (ogg.getInt(at) != 0x4F676753) throw new BadClip("Звук повреждён");
            samples = Math.max(samples, Long.reverseBytes(ogg.getLong(at + 6)));
            int segments = ogg.get(at + 26) & 0xFF, size = 27 + segments;
            for (int i = 0; i < segments; i++) size += ogg.get(at + 27 + i) & 0xFF;
            at += size;
        }
        if (samples / (double) rate > maxSeconds + 1) throw new BadClip("Звук длиннее " + maxSeconds + " сек");
    }

    // --- The picture ---

    private static Info checkPicture(ByteBuffer mp4, int maxSeconds, int maxHeight) throws BadClip {
        Track track = new Track();
        try {
            boxes(mp4, (type, body) -> {
                if (type.equals("moov")) boxes(body, (inner, box) -> {
                    if (!inner.equals("trak")) return;
                    track.tracks++;
                    trak(box, track, 0);
                });
            });
        } catch (Refusal e) {
            throw new BadClip(e.getMessage());
        }
        if (track.tracks != 1 || !track.picture) throw new BadClip("Нужен MP4 с одной дорожкой H.264");
        // Any shape: what is not upright is shown with empty edges
        int maxWidth = (maxHeight * 9 / 16 + 15) / 16 * 16;
        if (track.height > maxHeight || track.width > maxWidth || track.width < 64 || track.height < 64) {
            throw new BadClip("Видео должно помещаться в " + maxWidth + "x" + maxHeight);
        }
        if (track.seconds <= 0 || track.seconds > maxSeconds + 0.5) throw new BadClip("Видео длиннее " + maxSeconds + " сек");
        if (track.samples < 1 || track.samples / track.seconds > MAX_FPS) throw new BadClip("Больше 30 кадров в секунду");
        if (track.bytes > mp4.limit()) throw new BadClip("Файл повреждён");
        try {
            Mp4Check.check(mp4);
        } catch (BufferUnderflowException | IndexOutOfBoundsException | IllegalArgumentException e) {
            throw new BadClip("Файл повреждён или собран необычно, пересохраните его через ffmpeg");
        }
        return new Info((int) Math.round(track.seconds * 1000), track.width, track.height);
    }

    /** Carries a refusal out of the nested boxes. */
    private static final class Refusal extends RuntimeException {
        Refusal(String text) {
            super(text, null, false, false);
        }
    }

    private static void boxes(ByteBuffer in, BiConsumer<String, ByteBuffer> each) {
        int at = 0;
        while (at + 8 <= in.limit()) {
            int size = in.getInt(at);
            byte[] type = new byte[4];
            in.get(at + 4, type);
            if (size < 8 || size > in.limit() - at) throw new IllegalArgumentException("box");
            each.accept(new String(type, StandardCharsets.ISO_8859_1), in.slice(at + 8, size - 8));
            at += size;
        }
    }

    /** @param depth a file may put a part into itself again and again */
    private static void trak(ByteBuffer in, Track track, int depth) {
        if (depth > MAX_DEPTH) throw new IllegalArgumentException("depth");
        boxes(in, (type, body) -> {
            switch (type) {
                case "mdia", "minf", "stbl" -> trak(body, track, depth + 1);
                case "mdhd" -> {
                    boolean wide = body.get(0) == 1;
                    long scale = body.getInt(wide ? 20 : 12) & 0xFFFFFFFFL;
                    long length = wide ? body.getLong(24) : body.getInt(16) & 0xFFFFFFFFL;
                    if (scale > 0) track.seconds = (double) length / scale;
                }
                case "stsz" -> {
                    int same = body.getInt(4);
                    track.samples = body.getInt(8);
                    if (same != 0) track.bytes = (long) same * track.samples;
                    else for (int i = 0; i < track.samples; i++) track.bytes += body.getInt(12 + 4 * i) & 0xFFFFFFFFL;
                }
                case "stsd" -> {
                    if (body.getInt(4) != 1) throw new Refusal("Нужен MP4 с одной дорожкой H.264");
                    boxes(body.slice(8, body.limit() - 8), (codec, entry) -> {
                        if (!codec.equals("avc1")) throw new Refusal("Нужен кодек H.264");
                        track.width = entry.getShort(24) & 0xFFFF;
                        track.height = entry.getShort(26) & 0xFFFF;
                        boxes(entry.slice(78, entry.limit() - 78), (inner, box) -> {
                            if (inner.equals("avcC")) avcC(box, track);
                        });
                    });
                }
                default -> { }
            }
        });
    }

    /** The settings of the decoder: they must say the same as the MP4, because the decoder believes them. */
    private static void avcC(ByteBuffer in, Track track) {
        if ((in.get(5) & 31) != 1) throw new IllegalArgumentException("sps");
        int length = in.getShort(6) & 0xFFFF;
        byte[] sps = new byte[length];
        in.get(8, sps);
        if ((sps[1] & 0xFF) != BASELINE) throw new Refusal("Нужен профиль H.264 baseline");
        Bits bits = new Bits(sps, 4);
        bits.number();
        bits.number();
        int order = bits.number();
        if (order == 0) bits.number();
        else if (order != 2) throw new Refusal("Нужен профиль H.264 baseline");
        int references = bits.number();
        bits.bit();
        int width = (bits.number() + 1) * 16, height = (bits.number() + 1) * 16;
        if (references > MAX_REFERENCES || bits.bit() != 1) throw new Refusal("Нужен профиль H.264 baseline");
        if (width != (track.width + 15) / 16 * 16 || height != (track.height + 15) / 16 * 16) throw new Refusal("Файл повреждён");
        track.picture = true;
    }

    private static final class Bits {
        private final byte[] data;
        private int at;

        Bits(byte[] data, int from) {
            this.data = data;
            this.at = from * 8;
        }

        int bit() {
            int result = data[at >> 3] >> 7 - (at & 7) & 1;
            at++;
            return result;
        }

        /** Exp-Golomb. */
        int number() {
            int zeros = 0;
            while (bit() == 0) if (++zeros > 20) throw new IllegalArgumentException("number");
            int result = 1;
            for (int i = 0; i < zeros; i++) result = result << 1 | bit();
            return result - 1;
        }
    }
}
