package me.tedecti.phone;

import java.nio.ByteBuffer;

/**
 * Whether the pictures of a video begin as x264 begins them in the baseline profile. JCodec in the mod reads some lists there
 * until a mark of their end, and if the data ends first, it goes on forever and takes more and more memory. The pixels
 * themselves are not looked at: there a mistake only ends the video.
 *
 * <p>The plugin and the mod have the same class, see {@link Mp4Check}. The words are those of the standard of H.264.</p>
 */
final class H264Check {
    private static final int SLICE = 1, KEY_SLICE = 5, NOTES = 6, SPS = 7, PPS = 8;
    private static final int MAX_LIST = 33, MAX_SLICES = 64;

    /** Of the only sequence and picture parameter sets. */
    private final int sequence, picture, frameNumberBits, orderBits, blocks;
    private final boolean hasDeblocking;

    /** @param settings "avcC" */
    H264Check(ByteBuffer settings) {
        if (settings.get(0) != 1 || (settings.get(4) & 3) != 3 || (settings.get(5) & 31) != 1) throw new IllegalArgumentException("avcC");
        int length = settings.getShort(6) & 0xFFFF, next = 8 + length;
        ByteBuffer sps = settings.slice(8, length);
        if (settings.get(next) != 1) throw new IllegalArgumentException("avcC");
        ByteBuffer pps = settings.slice(next + 3, settings.getShort(next + 1) & 0xFFFF);
        if (next + 3 + pps.limit() != settings.limit() || typeOf(sps) != SPS || typeOf(pps) != PPS) throw new IllegalArgumentException("avcC");

        Bits in = new Bits(sps);
        if (in.bits(8) != 66) throw new IllegalArgumentException("Profile");
        in.bits(16);
        sequence = in.number(31);
        frameNumberBits = in.number(12) + 4;
        int order = in.number(2);
        if (order == 1) throw new IllegalArgumentException("Order of pictures");
        orderBits = order == 0 ? in.number(12) + 4 : 0;
        in.number(16);
        in.bits(1);
        int width = in.number(255) + 1, height = in.number(255) + 1;
        blocks = width * height;
        // Whole frames only
        if (in.bits(1) != 1) throw new IllegalArgumentException("Fields");
        in.bits(1);
        if (in.flag()) for (int i = 0; i < 4; i++) in.number(1000);
        if (in.flag()) usability(in);

        in = new Bits(pps);
        picture = in.number(255);
        if (in.number(31) != sequence) throw new IllegalArgumentException("Settings");
        // Arithmetic coding, order of fields, groups of slices: baseline as x264 makes it has none of these
        if (in.bits(2) != 0 || in.number(7) != 0) throw new IllegalArgumentException("Not baseline");
        in.number(15);
        in.number(15);
        if (in.bits(3) != 0) throw new IllegalArgumentException("Weights");
        for (int i = 0; i < 3; i++) in.signed(26);
        hasDeblocking = in.flag();
        in.bits(1);
        if (in.flag()) throw new IllegalArgumentException("Redundant pictures");
    }

    private static void usability(Bits in) {
        if (in.flag() && in.bits(8) == 255) in.bits(32);
        if (in.flag()) in.bits(1);
        if (in.flag()) {
            in.bits(4);
            if (in.flag()) in.bits(24);
        }
        if (in.flag()) {
            in.number(5);
            in.number(5);
        }
        if (in.flag()) {
            in.bits(32);
            in.bits(32);
            in.bits(1);
        }
        // These have lists of their own, and only live broadcasts need them
        if (in.bits(2) != 0) throw new IllegalArgumentException("HRD");
    }

    /** @param sample one picture: its pieces, each with four bytes of the length before it */
    void check(ByteBuffer sample) {
        int slices = 0;
        for (int at = 0; at < sample.limit(); ) {
            int length = sample.getInt(at);
            if (length < 2 || length > sample.limit() - at - 4) throw new IllegalArgumentException("Length of a piece");
            ByteBuffer piece = sample.slice(at + 4, length);
            int type = typeOf(piece);
            if (type == SLICE || type == KEY_SLICE) {
                if (++slices > MAX_SLICES) throw new IllegalArgumentException("Too many slices");
                slice(piece, type == KEY_SLICE);
            } else if (type != NOTES) throw new IllegalArgumentException("Unknown piece");
            at += 4 + length;
        }
        if (slices == 0) throw new IllegalArgumentException("No picture");
    }

    /** Also makes sure that there is no beginning of another piece inside: JCodec would find it, and it would not be checked. */
    private static int typeOf(ByteBuffer piece) {
        for (int i = 0, zeros = 0; i < piece.limit(); i++) {
            int value = piece.get(i) & 0xFF;
            if (zeros >= 2 && value < 3) throw new IllegalArgumentException("A piece inside of another");
            zeros = value == 0 ? zeros + 1 : 0;
        }
        int first = piece.get(0) & 0xFF;
        if (first > 127) throw new IllegalArgumentException("Forbidden bit");
        return first & 31;
    }

    private void slice(ByteBuffer piece, boolean isKey) {
        Bits in = new Bits(piece);
        in.number(blocks - 1);
        int type = in.number(9) % 5;
        // 0 is made from the pictures before, 2 stands on its own
        if (type != 0 && type != 2 || isKey && type != 2) throw new IllegalArgumentException("Kind of a slice");
        if (in.number(255) != picture) throw new IllegalArgumentException("Settings");
        in.bits(frameNumberBits);
        if (isKey) in.number(65_535);
        in.bits(orderBits);
        if (type == 0) {
            if (in.flag()) in.number(15);
            if (in.flag()) {
                int left = MAX_LIST;
                while (in.number(3) != 3) {
                    if (--left == 0) throw new IllegalArgumentException("Order of references");
                    in.number(1 << 17);
                }
            }
        }
        if ((piece.get(0) & 0x60) != 0) {
            if (isKey) in.bits(2);
            else if (in.flag()) {
                int left = MAX_LIST;
                for (int what; (what = in.number(6)) != 0; ) {
                    if (--left == 0) throw new IllegalArgumentException("Marks of references");
                    if (what != 5) in.number(1 << 17);
                    if (what == 3) in.number(1 << 17);
                }
            }
        }
        in.signed(51);
        if (hasDeblocking && in.number(2) != 1) {
            in.signed(6);
            in.signed(6);
        }
    }

    /** Never goes over the end: then it throws. */
    private static final class Bits {
        private final ByteBuffer data;
        /** The first byte says what kind of a piece it is. */
        private int next = 1, zeros, current, left;

        Bits(ByteBuffer data) {
            this.data = data;
        }

        private int bit() {
            if (left == 0) {
                current = data.get(next++) & 0xFF;
                // Put there so that the data does not look like the beginning of a piece
                if (zeros >= 2 && current == 3) {
                    zeros = 0;
                    current = data.get(next++) & 0xFF;
                }
                zeros = current == 0 ? zeros + 1 : 0;
                left = 8;
            }
            return current >> --left & 1;
        }

        boolean flag() {
            return bit() == 1;
        }

        int bits(int count) {
            int result = 0;
            for (int i = 0; i < count; i++) result = result << 1 | bit();
            return result;
        }

        /** Exp-Golomb. */
        int number(int max) {
            int count = 0;
            while (bit() == 0) if (++count > 20) throw new IllegalArgumentException("Number");
            int result = (1 << count | bits(count)) - 1;
            if (result > max) throw new IllegalArgumentException("Number");
            return result;
        }

        void signed(int max) {
            number(2 * max);
        }
    }
}
