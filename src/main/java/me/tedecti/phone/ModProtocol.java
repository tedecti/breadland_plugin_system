package me.tedecti.phone;

import java.nio.BufferUnderflowException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What the plugin and the client mod (breadland_phone_mod) tell each other. The other half is in the mod, in
 * {@code me.tedecti.phone.net.Protocol}, the description is in its PROTOCOL.md. Numbers are big-endian, a text is a
 * byte with its length and UTF-8.
 */
final class ModProtocol {
    static final int VERSION = 14;
    static final String CONTROL = "breadland:phone";
    static final String VIDEO = "breadland:video";
    static final int MAX_JPEG = 30_000;
    /** The screen of a phone as others see it. */
    static final int SCREEN_WIDTH = 240, SCREEN_HEIGHT = 432;

    static final byte SCREEN = 0x04;
    private static final byte HELLO = 0x01, CALL = 0x02, CALL_END = 0x03, SCREEN_OFF = 0x05, IMAGE = 0x06, MUSIC = 0x07, UPLOAD = 0x08, NOTIFY = 0x09, CLIP = 0x0A, WATCH = 0x0B, VOICE = 0x0C, TYPING = 0x0D, CHESTS = 0x0E, CHEST_ANSWER = 0x0F, FRAME = 0x10, ACK = 0x11, SCREEN_PICTURE = 0x12, SCREEN_ACK = 0x13;
    private static final byte OPEN = 0x20, CLICK = 0x21, CLOSE = 0x22, PHOTO = 0x23, UPLOAD_BEGIN = 0x24, UPLOAD_PART = 0x25, UPLOAD_CANCEL = 0x26, CLIP_WANT = 0x27, CHAT_KEY = 0x28, LOOK = 0x29, VOICE_WANT = 0x2A, TYPES = 0x2B, CHEST_LINK = 0x2C, CHESTS_WANT = 0x2D;

    /** From the mod. */
    sealed interface Message {}

    record Hello(int version, String mod) implements Message {}

    record Frame(int call, int number, long capturedAt, byte[] jpeg) implements Message {}

    record Ack(int call, UUID sender, int number) implements Message {}

    /** @param owner whose phone the player looks at, null for nobody */
    record Look(UUID owner) implements Message {}

    /** What is on the screen of the player. @param jpeg empty when others may not see it */
    record ScreenPicture(int number, byte[] jpeg) implements Message {}

    record ScreenAck(UUID owner, int number) implements Message {}

    record Open() implements Message {}

    record Close() implements Message {}

    /** @param input what was typed, null if there was no text field */
    record Click(String path, String input) implements Message {}

    record Photo(byte[] jpeg) implements Message {}

    /** What a file is for. */
    static final int MUSIC_FILE = 0, CLIP_FILE = 1, VOICE_FILE = 2;

    /** @param id made up by the mod, the same in all messages about this file. @param name of the track, the text under the video, or the number of the chat for a voice message */
    record UploadBegin(int kind, int id, int size, String name) implements Message {}

    record UploadPart(int id, int from, byte[] part) implements Message {}

    record UploadCancel() implements Message {}

    /** @param clip 0 to stop. @param received how much of the file the mod has: both the answer to a part and the place to begin from */
    record ClipWant(long clip, int received) implements Message {}

    /** The same for a voice message. */
    record VoiceWant(long voice, int received) implements Message {}

    /** What somebody does in a chat now: nothing any more, types, or records a voice message. */
    static final int TYPES_NOTHING = 0, TYPES_TEXT = 1, TYPES_VOICE = 2;

    /** Repeated every few seconds while it goes on. */
    record Types(int what, long chat) implements Message {}

    /** The open key of the player for chats, see PhoneSecrets. @param replace in place of the one there is; otherwise only if there is none */
    record ChatKey(boolean replace, byte[] key) implements Message {}

    /** @param world the key of the world, the same as the id of the dimension in the mod */
    record ChestPlace(String world, int x, int y, int z) {}

    /** The player wants to see what is in this chest from now on, or does not any more. */
    record ChestLink(boolean link, ChestPlace place) implements Message {}

    record ChestsWant(List<ChestPlace> places) implements Message {}

    /** The mod asks for no more of them at once. */
    static final int MOST_CHESTS = 32;
    static final int CHEST_FAR = 0, CHEST_SEEN = 1, CHEST_NOT_LINKED = 2;
    static final int LINK_DONE = 0, LINK_NOT_CHEST = 1, LINK_TOO_FAR = 2, LINK_LOCKED = 3;

    /** @param state one of CHEST_. @param items how many of each, by the key of the item */
    record Chest(ChestPlace place, int state, Map<String, Integer> items) {}

    /** @param camera the order of {@link PhoneCalls.Camera}, the same in the mod */
    record Peer(UUID id, String name, boolean streams, boolean muted, int camera) {}

    /** Everything about a call except for its time. Sent again only when it changes. @param video whether cameras are allowed */
    record Call(int id, boolean send, boolean video, int width, int height, int fps, int kbps, boolean muted, int camera, String title, List<Peer> peers) {}

    private ModProtocol() {}

    // --- To the mod ---

    static byte[] hello(boolean accepted, String plugin) {
        byte[] text = text(plugin);
        return ByteBuffer.allocate(5 + text.length).put(HELLO).putShort((short) VERSION).put((byte) (accepted ? 1 : 0)).put((byte) text.length).put(text).array();
    }

    static byte[] call(Call call, int seconds) {
        ByteBuffer out = ByteBuffer.allocate(300 + call.peers.size() * 300);
        out.put(CALL).putInt(call.id).put((byte) ((call.send ? 1 : 0) | (call.muted ? 2 : 0) | (call.video ? 4 : 0))).put((byte) call.camera)
            .putShort((short) call.width).putShort((short) call.height).put((byte) call.fps).putShort((short) call.kbps).putInt(seconds);
        put(out, call.title);
        out.put((byte) call.peers.size());
        for (Peer peer : call.peers) {
            out.putLong(peer.id.getMostSignificantBits()).putLong(peer.id.getLeastSignificantBits());
            put(out, peer.name);
            out.put((byte) ((peer.streams ? 1 : 0) | (peer.muted ? 2 : 0))).put((byte) peer.camera);
        }
        byte[] result = new byte[out.position()];
        out.flip().get(result);
        return result;
    }

    static byte[] callEnd() {
        return new byte[]{CALL_END};
    }

    static byte[] screenOff() {
        return new byte[]{SCREEN_OFF};
    }

    /** @param file JPEG or PNG as it is kept in the database */
    static byte[] image(long id, byte[] file) {
        return ByteBuffer.allocate(9 + file.length).put(IMAGE).putLong(id).put(file).array();
    }

    /** What B.Music plays from this player. @param track 0 for nothing */
    static byte[] music(long track, boolean playing, int millis, int seconds, String title) {
        byte[] text = text(title);
        return ByteBuffer.allocate(19 + text.length).put(MUSIC).putLong(track).put((byte) (playing ? 1 : 0)).putInt(millis).putInt(seconds)
            .put((byte) text.length).put(text).array();
    }

    /** @param received how much of the file is here, -1 if it is not needed any more */
    static byte[] upload(int id, int received) {
        return ByteBuffer.allocate(9).put(UPLOAD).putInt(id).putInt(received).array();
    }

    /**
     * A card at the top of the window, a new one takes the place of the old one.
     *
     * @param head    whose face to show, null for a group
     * @param seconds how long to show it, 0 to take it away
     * @param screen  what a tap on it opens, null for nothing. It is at the end and may be missing, so mods that do not know it are fine
     */
    static byte[] notify(UUID head, int seconds, String title, String text, String screen) {
        byte[] first = text(title), second = text(text), path = screen == null ? new byte[0] : screen.getBytes(StandardCharsets.UTF_8);
        ByteBuffer out = ByteBuffer.allocate(20 + first.length + second.length + (screen == null ? 0 : 2 + path.length)).put(NOTIFY)
            .putLong(head == null ? 0 : head.getMostSignificantBits()).putLong(head == null ? 0 : head.getLeastSignificantBits())
            .put((byte) seconds).put((byte) first.length).put(first).put((byte) second.length).put(second);
        if (screen != null) out.putShort((short) path.length).put(path);
        return out.array();
    }

    /** A part of a video. @param size of the whole file */
    static byte[] clip(long id, int size, int from, byte[] part) {
        return ByteBuffer.allocate(17 + part.length).put(CLIP).putLong(id).putInt(size).putInt(from).put(part).array();
    }

    /** A part of a voice message. @param size of the whole file */
    static byte[] voice(long id, int size, int from, byte[] part) {
        return ByteBuffer.allocate(17 + part.length).put(VOICE).putLong(id).putInt(size).putInt(from).put(part).array();
    }

    /** Somebody types in a chat. The mod forgets it by itself if it is not repeated. */
    static byte[] typing(long chat, UUID who, String name, int what) {
        byte[] text = text(name);
        return ByteBuffer.allocate(27 + text.length).put(TYPING).putLong(chat).putLong(who.getMostSignificantBits()).putLong(who.getLeastSignificantBits())
            .put((byte) what).put((byte) text.length).put(text).array();
    }

    static byte[] chests(List<Chest> chests) {
        int size = 2;
        for (Chest chest : chests) {
            size += 16 + text(chest.place.world).length;
            for (String item : chest.items.keySet()) size += 5 + text(item).length;
        }
        ByteBuffer out = ByteBuffer.allocate(size).put(CHESTS).put((byte) chests.size());
        for (Chest chest : chests) {
            put(out, chest.place);
            out.put((byte) chest.state).putShort((short) chest.items.size());
            chest.items.forEach((item, count) -> {
                put(out, item);
                out.putInt(count);
            });
        }
        return out.array();
    }

    /** @param result one of LINK_ */
    static byte[] chestAnswer(int result, ChestPlace place) {
        ByteBuffer out = ByteBuffer.allocate(15 + text(place.world).length).put(CHEST_ANSWER).put((byte) result);
        put(out, place);
        return out.array();
    }

    private static void put(ByteBuffer out, ChestPlace place) {
        put(out, place.world);
        out.putInt(place.x).putInt(place.y).putInt(place.z);
    }

    static byte[] frame(Frame frame, UUID sender) {
        return ByteBuffer.allocate(33 + frame.jpeg.length).put(FRAME).putInt(frame.call).putLong(sender.getMostSignificantBits())
            .putLong(sender.getLeastSignificantBits()).putInt(frame.number).putLong(frame.capturedAt).put(frame.jpeg).array();
    }

    /** @param kbps how much the viewers can take now */
    static byte[] ack(int call, int number, int kbps) {
        return ByteBuffer.allocate(11).put(ACK).putInt(call).putInt(number).putShort((short) kbps).array();
    }

    /** Somebody looks at the phone of this player, or nobody does any more. */
    static byte[] watch(boolean on, int fps, int kbps) {
        return ByteBuffer.allocate(5).put(WATCH).put((byte) (on ? 1 : 0)).put((byte) fps).putShort((short) kbps).array();
    }

    /** How long {@link #screenPicture} is without the picture itself. */
    static final int SCREEN_HEADER = 21;

    static byte[] screenPicture(UUID owner, ScreenPicture picture) {
        return ByteBuffer.allocate(SCREEN_HEADER + picture.jpeg.length).put(SCREEN_PICTURE).putLong(owner.getMostSignificantBits()).putLong(owner.getLeastSignificantBits())
            .putInt(picture.number).put(picture.jpeg).array();
    }

    /** @param kbps how much the viewers can take now, 0 if the picture was not taken */
    static byte[] screenAck(int number, int kbps) {
        return ByteBuffer.allocate(7).put(SCREEN_ACK).putInt(number).putShort((short) kbps).array();
    }

    // --- From the mod: can be anything ---

    /** @return null if it is broken or unknown */
    static Message read(byte[] data) {
        ByteBuffer in = ByteBuffer.wrap(data);
        try {
            return switch (in.get()) {
                case HELLO -> {
                    int version = in.getShort() & 0xFFFF;
                    byte[] text = new byte[in.get() & 0xFF];
                    in.get(text);
                    yield new Hello(version, new String(text, StandardCharsets.UTF_8));
                }
                case FRAME -> {
                    int call = in.getInt(), number = in.getInt();
                    long capturedAt = in.getLong();
                    if (in.remaining() > MAX_JPEG) yield null;
                    byte[] jpeg = new byte[in.remaining()];
                    in.get(jpeg);
                    yield new Frame(call, number, capturedAt, jpeg);
                }
                case ACK -> new Ack(in.getInt(), new UUID(in.getLong(), in.getLong()), in.getInt());
                case LOOK -> {
                    UUID owner = new UUID(in.getLong(), in.getLong());
                    yield new Look(owner.getMostSignificantBits() == 0 && owner.getLeastSignificantBits() == 0 ? null : owner);
                }
                case SCREEN_PICTURE -> {
                    int number = in.getInt();
                    if (in.remaining() > MAX_JPEG) yield null;
                    byte[] jpeg = new byte[in.remaining()];
                    in.get(jpeg);
                    yield new ScreenPicture(number, jpeg);
                }
                case SCREEN_ACK -> new ScreenAck(new UUID(in.getLong(), in.getLong()), in.getInt());
                case OPEN -> new Open();
                case CLOSE -> new Close();
                case CLICK -> new Click(longText(in), longText(in));
                case PHOTO -> {
                    if (in.remaining() > MAX_JPEG) yield null;
                    byte[] jpeg = new byte[in.remaining()];
                    in.get(jpeg);
                    yield new Photo(jpeg);
                }
                case UPLOAD_BEGIN -> new UploadBegin(in.get(), in.getInt(), in.getInt(), longText(in));
                case UPLOAD_PART -> {
                    int id = in.getInt(), from = in.getInt();
                    byte[] part = new byte[in.remaining()];
                    in.get(part);
                    yield new UploadPart(id, from, part);
                }
                case UPLOAD_CANCEL -> new UploadCancel();
                case CLIP_WANT -> new ClipWant(in.getLong(), in.getInt());
                case VOICE_WANT -> new VoiceWant(in.getLong(), in.getInt());
                case TYPES -> {
                    int what = in.get();
                    yield what < TYPES_NOTHING || what > TYPES_VOICE ? null : new Types(what, in.getLong());
                }
                case CHEST_LINK -> new ChestLink(in.get() != 0, place(in));
                case CHESTS_WANT -> {
                    int count = in.get() & 0xFF;
                    if (count > MOST_CHESTS) yield null;
                    List<ChestPlace> places = new java.util.ArrayList<>();
                    for (int i = 0; i < count; i++) places.add(place(in));
                    yield new ChestsWant(List.copyOf(places));
                }
                case CHAT_KEY -> {
                    boolean replace = in.get() != 0;
                    if (in.remaining() != PhoneSecrets.KEY) yield null;
                    byte[] key = new byte[PhoneSecrets.KEY];
                    in.get(key);
                    yield new ChatKey(replace, key);
                }
                default -> null;
            };
        } catch (BufferUnderflowException e) {
            return null;
        }
    }

    private static ChestPlace place(ByteBuffer in) {
        byte[] world = new byte[in.get() & 0xFF];
        in.get(world);
        return new ChestPlace(new String(world, StandardCharsets.UTF_8), in.getInt(), in.getInt(), in.getInt());
    }

    private static String longText(ByteBuffer in) {
        int length = in.getShort() & 0xFFFF;
        if (length == 0xFFFF) return null;
        if (length > in.remaining()) throw new BufferUnderflowException();
        byte[] text = new byte[length];
        in.get(text);
        return new String(text, StandardCharsets.UTF_8);
    }

    /**
     * Whether it is a JPEG of exactly this size. Only the headers are looked through: it is cheap enough for the main
     * thread, and a picture of a huge size does not get to other players.
     */
    static boolean isJpeg(byte[] data, int width, int height) {
        if (data.length < 4 || (data[0] & 0xFF) != 0xFF || (data[1] & 0xFF) != 0xD8) return false;
        boolean sized = false;
        int at = 2;
        while (at + 4 <= data.length) {
            if ((data[at] & 0xFF) != 0xFF) return false;
            int marker = data[at + 1] & 0xFF;
            int length = (data[at + 2] & 0xFF) << 8 | data[at + 3] & 0xFF;
            if (length < 2) return false;
            // The pixels begin: everything needed must have been there already
            if (marker == 0xDA) return sized;
            // Ordinary (baseline) pictures only, one size
            if (marker >= 0xC0 && marker <= 0xCF && marker != 0xC4 && marker != 0xC8 && marker != 0xCC) {
                if (marker != 0xC0 || sized || at + 9 > data.length) return false;
                if (((data[at + 5] & 0xFF) << 8 | data[at + 6] & 0xFF) != height || ((data[at + 7] & 0xFF) << 8 | data[at + 8] & 0xFF) != width) return false;
                sized = true;
            }
            at += 2 + length;
        }
        return false;
    }

    private static void put(ByteBuffer out, String value) {
        byte[] text = text(value);
        out.put((byte) text.length).put(text);
    }

    private static byte[] text(String value) {
        byte[] text = value.getBytes(StandardCharsets.UTF_8);
        if (text.length <= 200) return text;
        // Not in the middle of a letter
        int end = 200;
        while ((text[end] & 0xC0) == 0x80) end--;
        return java.util.Arrays.copyOf(text, end);
    }
}
