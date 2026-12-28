package me.tedecti.phone;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Whether an MP4 is built exactly as ffmpeg builds a video of one track. JCodec in the mod believes everything a file says
 * about itself: a part of no size makes it read the same place forever, and a table can promise more than there is. So every
 * part that it would read must be known, must be in its place and must fit, and the tables must agree with each other.
 * Then {@link H264Check} looks at each picture.
 *
 * <p>The plugin and the mod have the same class: the plugin does not let a bad file in, and the mod does not trust the plugin.</p>
 */
final class Mp4Check {
    /** A minute of thirty frames a second. */
    private static final int MAX_SAMPLES = 60 * 31, MAX_EDITS = 8;

    /** What may be inside of each part. Those that are not here themselves have no parts. This is also the limit of the depth. */
    private static final Map<String, Set<String>> INSIDE = Map.ofEntries(
        Map.entry("", Set.of("ftyp", "free", "mdat", "moov")),
        Map.entry("moov", Set.of("mvhd", "trak", "udta")),
        Map.entry("trak", Set.of("tkhd", "edts", "mdia")),
        Map.entry("edts", Set.of("elst")),
        Map.entry("mdia", Set.of("mdhd", "hdlr", "minf")),
        Map.entry("minf", Set.of("vmhd", "dinf", "stbl")),
        Map.entry("dinf", Set.of("dref")),
        Map.entry("dref", Set.of("url ")),
        Map.entry("stbl", Set.of("stsd", "stts", "stss", "stsc", "stsz", "stco")),
        Map.entry("stsd", Set.of("avc1")),
        Map.entry("avc1", Set.of("avcC", "colr", "pasp", "btrt")),
        Map.entry("udta", Set.of("meta")),
        // "hdlr" of "meta" is apart from that of "mdia", and the name of the program is all that ffmpeg writes here
        Map.entry("meta", Set.of("hdlr", "ilst")),
        Map.entry("ilst", Set.of("\u00A9too")),
        Map.entry("\u00A9too", Set.of("data")));
    /** Bytes of its own that a part has before the parts inside. */
    private static final Map<String, Integer> BEFORE = Map.of("dref", 8, "stsd", 8, "avc1", 78, "meta", 4);
    private static final Set<String> NEEDED = Set.of("moov/mvhd", "moov/trak/mdia/mdhd", "moov/trak/mdia/minf/stbl/stsd/avc1/avcC",
        "moov/trak/mdia/minf/stbl/stts", "moov/trak/mdia/minf/stbl/stsc", "moov/trak/mdia/minf/stbl/stsz", "moov/trak/mdia/minf/stbl/stco");
    private static final String TABLES = "moov/trak/mdia/minf/stbl/";

    private final ByteBuffer file;
    /** By their paths. Each may be there only once, or the mod could look at another one than the plugin. */
    private final Map<String, ByteBuffer> parts = new HashMap<>();

    private Mp4Check(ByteBuffer file) {
        this.file = file;
    }

    /** @throws IllegalArgumentException if it is anything else; a buffer that ends too early may also throw its own exceptions */
    static void check(ByteBuffer mp4) {
        Mp4Check check = new Mp4Check(mp4);
        check.look("", "", mp4);
        for (String path : NEEDED) if (!check.parts.containsKey(path)) throw new IllegalArgumentException("No " + path);
        check.times();
        check.tables();
    }

    private void look(String path, String name, ByteBuffer in) {
        int at = BEFORE.getOrDefault(name, 0);
        if (at > in.limit()) throw new IllegalArgumentException("Short " + path);
        Set<String> known = INSIDE.get(name), met = new HashSet<>();
        while (at < in.limit()) {
            if (in.limit() - at < 8) throw new IllegalArgumentException("Something at the end of " + path);
            int size = in.getInt(at);
            byte[] type = new byte[4];
            in.get(at + 4, type);
            String inner = new String(type, StandardCharsets.ISO_8859_1);
            if (!known.contains(inner)) throw new IllegalArgumentException("Unknown part in " + path);
            // 0 is "to the end of the file" and 1 is "the size is further on": ffmpeg has no need of them here
            if (size < 8 || size > in.limit() - at) throw new IllegalArgumentException("Size of " + inner);
            if (!met.add(inner) && !inner.equals("free")) throw new IllegalArgumentException("Two of " + inner);
            String here = path.isEmpty() ? inner : path + "/" + inner;
            ByteBuffer body = in.slice(at + 8, size - 8);
            parts.put(here, body);
            if (INSIDE.containsKey(inner)) look(here, inner, body);
            at += size;
        }
    }

    // --- The tables ---

    private void times() {
        ByteBuffer movie = parts.get("moov/mvhd"), media = parts.get("moov/trak/mdia/mdhd");
        if (movie.getInt(movie.get(0) == 1 ? 20 : 12) <= 0 || media.getInt(media.get(0) == 1 ? 20 : 12) <= 0) throw new IllegalArgumentException("Time scale");
        ByteBuffer edits = parts.get("moov/trak/edts/elst");
        if (edits != null) rows(edits, 4, edits.get(0) == 1 ? 20 : 12, MAX_EDITS);
        // One entry each, as many as they say
        if (parts.get(TABLES + "stsd").getInt(4) != 1) throw new IllegalArgumentException("Kinds of samples");
        ByteBuffer sources = parts.get("moov/trak/mdia/minf/dinf/dref");
        if (sources != null && sources.getInt(4) != (parts.containsKey("moov/trak/mdia/minf/dinf/dref/url ") ? 1 : 0)) throw new IllegalArgumentException("Sources");
    }

    /** @return how many rows the table has: exactly as many as there is place for */
    private static int rows(ByteBuffer table, int countAt, int size, int max) {
        int rows = table.getInt(countAt);
        if (rows < 0 || rows > max || table.limit() != countAt + 4 + rows * size) throw new IllegalArgumentException("Rows of a table");
        return rows;
    }

    private void tables() {
        ByteBuffer sizes = parts.get(TABLES + "stsz"), times = parts.get(TABLES + "stts"), groups = parts.get(TABLES + "stsc"),
            places = parts.get(TABLES + "stco"), keys = parts.get(TABLES + "stss");
        int same = sizes.getInt(4), samples = same == 0 ? rows(sizes, 8, 4, MAX_SAMPLES) : sizes.getInt(8);
        if (samples < 1 || samples > MAX_SAMPLES || same < 0 || same != 0 && sizes.limit() != 12) throw new IllegalArgumentException("Samples");

        long timed = 0;
        for (int i = 0, rows = rows(times, 4, 8, samples); i < rows; i++) {
            int count = times.getInt(8 + 8 * i);
            if (count < 1 || times.getInt(12 + 8 * i) < 0) throw new IllegalArgumentException("Times");
            timed += count;
        }
        if (timed != samples) throw new IllegalArgumentException("Times");

        if (keys != null) for (int i = 0, last = 0, rows = rows(keys, 4, 4, samples); i < rows; i++) {
            int key = keys.getInt(8 + 4 * i);
            if (key <= last || key > samples) throw new IllegalArgumentException("Key frames");
            last = key;
        }

        // Every sample must be in the file. A row of groups is about all chunks up to the next row
        int chunks = rows(places, 4, 4, samples), rows = rows(groups, 4, 12, chunks), sample = 0, row = -1;
        H264Check pictures = new H264Check(parts.get(TABLES + "stsd/avc1/avcC"));
        if (rows < 1 || groups.getInt(8) != 1) throw new IllegalArgumentException("Chunks");
        for (int i = 0; i < rows; i++) {
            int first = groups.getInt(8 + 12 * i), count = groups.getInt(12 + 12 * i);
            if (first > chunks || i > 0 && first <= groups.getInt(8 + 12 * (i - 1)) || count < 1 || count > samples || groups.getInt(16 + 12 * i) != 1) throw new IllegalArgumentException("Chunks");
        }
        for (int chunk = 1; chunk <= chunks; chunk++) {
            if (row + 1 < rows && groups.getInt(8 + 12 * (row + 1)) == chunk) row++;
            long at = places.getInt(4 + 4 * chunk) & 0xFFFFFFFFL;
            for (int left = groups.getInt(12 + 12 * row); left > 0; left--, sample++) {
                if (sample == samples) throw new IllegalArgumentException("Chunks");
                int size = same != 0 ? same : sizes.getInt(12 + 4 * sample);
                if (size < 1 || size > file.limit() || at > file.limit() - size) throw new IllegalArgumentException("A sample is not in the file");
                pictures.check(file.slice((int) at, size));
                at += size;
            }
        }
        if (sample != samples) throw new IllegalArgumentException("Chunks");
    }
}
