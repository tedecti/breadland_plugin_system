package me.tedecti.phone;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The same as in the mod. clip.mp4 is two seconds of the test picture of ffmpeg. */
class Mp4CheckTest {    static byte[] sample() throws IOException {
        try (InputStream in = Mp4CheckTest.class.getResourceAsStream("/clip.mp4")) {
            return in.readAllBytes();
        }
    }

    /** Where the size of a part is; its name comes after it. */
    static int find(byte[] file, String name, int from) {
        byte[] wanted = name.getBytes(StandardCharsets.ISO_8859_1);
        for (int i = from; i + 4 <= file.length; i++) if (Arrays.equals(file, i, i + 4, wanted, 0, 4)) return i - 4;
        throw new AssertionError("No " + name);
    }

    /** @param at from the beginning of the part */
    static byte[] with(String name, int at, int value) throws IOException {
        byte[] file = sample();
        ByteBuffer.wrap(file).putInt(find(file, name, find(file, "moov", 0)) + at, value);
        return file;
    }

    private static void refused(byte[] file) {
        assertThrows(RuntimeException.class, () -> Mp4Check.check(ByteBuffer.wrap(file)));
    }

    @Test
    void takesWhatFfmpegMakes() throws IOException {
        Mp4Check.check(ByteBuffer.wrap(sample()));
    }

    /** JCodec reads all of them, and at a size of 0 it stays in the same place forever. */
    @Test
    void everyPartMustFit() throws IOException {
        for (String name : List.of("mvhd", "trak", "tkhd", "edts", "elst", "mdia", "mdhd", "minf", "vmhd", "dinf", "dref", "url ", "stbl", "stsd", "avc1", "avcC", "pasp", "btrt",
            "stts", "stss", "stsc", "stsz", "stco", "udta", "meta", "ilst", "\u00A9too", "data")) {
            for (int size : new int[]{0, 1, 7, -1, Integer.MAX_VALUE}) refused(with(name, 0, size));
        }
        refused(Arrays.copyOf(sample(), sample().length - 1));
        refused(Arrays.copyOf(sample(), sample().length + 8));
    }

    @Test
    void partsMustBeKnownAndInTheirPlaces() throws IOException {
        refused(with("btrt", 4, 0x73696E66));
        refused(with("stss", 4, 0x73747473));
        refused(with("edts", 4, 0x6D646961));
    }

    @Test
    void tablesMustAgree() throws IOException {
        for (String name : List.of("stts", "stss", "stsc", "stco", "dref", "stsd", "elst")) for (int count : new int[]{-1, 0, 1 << 28}) {
            // Without key frames in the list, or without edits, there is just nothing to look at
            if (count != 0 || !name.equals("stss") && !name.equals("elst")) refused(with(name, 12, count));
        }
        refused(with("stsz", 16, 1 << 28));
        refused(with("stsz", 20, Integer.MAX_VALUE));
        refused(with("stts", 16, 1));
        refused(with("stsc", 20, 1 << 28));
        refused(with("stco", 16, 1 << 30));
        refused(with("mdhd", 20, 0));
    }

    /** With this one byte the list of references of a picture has no end, and JCodec read it forever. */
    static byte[] endless() throws IOException {
        byte[] file = sample();
        file[2380] = 125;
        return file;
    }

    @Test
    void listsInPicturesMustEnd() throws IOException {
        refused(endless());
        byte[] file = sample();
        int sizes = find(file, "stsz", find(file, "moov", 0)), second = ByteBuffer.wrap(file).getInt(find(file, "stco", sizes) + 16) + ByteBuffer.wrap(file).getInt(sizes + 20);
        ByteBuffer.wrap(file).putInt(second, ByteBuffer.wrap(file).getInt(second) + 1);
        refused(file);
        // Another piece hidden in this one
        file = sample();
        file[second + 40] = file[second + 41] = 0;
        file[second + 42] = 1;
        refused(file);
    }

    @Test
    void theClipIsRefusedWithWords() throws Exception {
        assertEquals(new ClipFile.Info(2000, 128, 224), ClipFile.check(ClipFile.pack(new byte[0], sample()), 30, 854));
        byte[] stuck = with("ilst", 0, 0);
        assertThrows(ClipFile.BadClip.class, () -> ClipFile.check(ClipFile.pack(new byte[0], stuck), 30, 854));
    }

    /** It used to overflow the stack in the thread of the database. */
    @Test
    void partsInsideOfPartsHaveALimit() {
        int depth = 50_000, size = 16 + 8 * depth;
        ByteBuffer file = ByteBuffer.allocate(size).putInt(size).put("moov".getBytes(StandardCharsets.ISO_8859_1)).putInt(size - 8).put("trak".getBytes(StandardCharsets.ISO_8859_1));
        for (int i = 0; i < depth; i++) file.putInt(8 * (depth - i)).put("mdia".getBytes(StandardCharsets.ISO_8859_1));
        assertThrows(ClipFile.BadClip.class, () -> ClipFile.check(ClipFile.pack(new byte[0], file.array()), 30, 854));
        refused(file.array());
    }
}
