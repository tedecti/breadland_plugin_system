package me.tedecti.phone;

import me.tedecti.phone.PhoneStore.Status;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Takes voice messages from the mods and gives them out in parts, along with the packets of the game: the mod says how much
 * it has, and little goes ahead of that. Main thread only.
 */
class PhoneVoices {
    private static final int PART = 30_000, WINDOW = 4 * PART;
    /** To all together in a tick: about 24 megabits a second. To one player, a part in two ticks. */
    private static final int PARTS_IN_TICK = 5, PERIOD = 2;
    private static final int MAX_UPLOADS = 16;
    private static final long TIMEOUT = 30_000, PAUSE = 1000;

    private static final class Upload {
        final int id, size;
        final int chat;
        final ByteArrayOutputStream file = new ByteArrayOutputStream();
        /** All of it is here, and it is being saved. */
        boolean whole;
        long lastAt = System.currentTimeMillis();

        Upload(int id, int size, int chat) {
            this.id = id;
            this.size = size;
            this.chat = chat;
        }
    }

    private static final class Stream {
        final long voice;
        /** Null while the file is being read. */
        byte[] file;
        int sent, received, sentAt;

        Stream(long voice) {
            this.voice = voice;
        }
    }

    private final PhoneManager phones;
    private final PhoneSocial social;
    private final Map<UUID, Upload> uploads = new HashMap<>();
    private final Map<UUID, Long> lastUpload = new HashMap<>();
    private final Map<UUID, Stream> streams = new LinkedHashMap<>();
    private int maxSeconds, ticks;
    private long maxOwn, maxAll;

    PhoneVoices(PhoneManager phones, PhoneSocial social) {
        this.phones = phones;
        this.social = social;
    }

    void load(FileConfiguration config) {
        maxSeconds = config.getBoolean("voice.enabled") ? Math.clamp(config.getInt("voice.max-seconds"), 5, 120) : 0;
        maxOwn = Math.max(1L, config.getLong("voice.max-per-player-mb")) << 20;
        maxAll = Math.max(1L, config.getLong("voice.max-storage-mb")) << 20;
    }

    /** @return how long a message may be, 0 if they are switched off. What has been sent can still be heard */
    int maxSeconds() {
        return maxSeconds;
    }

    void forget(UUID player) {
        streams.remove(player);
        lastUpload.remove(player);
        Upload upload = uploads.get(player);
        // What has come whole is still sent
        if (upload != null && !upload.whole) uploads.remove(player);
    }

    // --- From the players ---

    /** @param chat its number, as text */
    void beginUpload(Player player, int id, int size, String chat) {
        UUID self = player.getUniqueId();
        long now = System.currentTimeMillis();
        int chatId = chat == null ? 0 : PhoneSocial.number(new String[]{chat}, 0);
        String problem = maxSeconds == 0 ? "Голосовые сообщения выключены" : chatId <= 0 || size < 2 ? "Запись не читается"
            : size > PhoneVoiceStore.maxBytes(maxSeconds) ? "Не длиннее " + maxSeconds + " секунд"
            : uploads.containsKey(self) || now - lastUpload.getOrDefault(self, 0L) < PAUSE ? "Не так быстро"
            : uploads.size() >= MAX_UPLOADS ? "Сервер занят, попробуйте через минуту" : null;
        if (problem != null) {
            refuse(player, id, problem);
            return;
        }
        lastUpload.put(self, now);
        // Whether it may be sent is asked when it is all here, like for a text
        uploads.put(self, new Upload(id, size, chatId));
        phones.getMod().showUpload(player, id, 0);
    }

    void addToUpload(Player player, int id, int from, byte[] part) {
        UUID self = player.getUniqueId();
        Upload upload = uploads.get(self);
        if (upload == null || upload.id != id || upload.whole) return;
        if (part.length == 0 || from != upload.file.size() || from + part.length > upload.size) return;
        upload.file.writeBytes(part);
        upload.lastAt = System.currentTimeMillis();
        phones.getMod().showUpload(player, id, upload.file.size());
        if (upload.file.size() < upload.size) return;
        upload.whole = true;
        social.sendVoice(player, upload.chat, upload.file.toByteArray(), maxOwn, maxAll, status -> {
            uploads.remove(self);
            if (!player.isOnline()) return;
            String problem = switch (status) {
                case OK -> null;
                case BLOCKED_BY_YOU -> "Вы заблокировали этого игрока";
                case TEXT_ONLY, WAIT -> "Голосовые можно отправлять, когда игрок примет запрос";
                case KEY -> "Ключ сменился, нажмите «Шифр.»";
                default -> "Сообщение не доставлено";
            };
            if (problem != null) refuse(player, id, problem);
            else phones.getMod().showUpload(player, id, -1);
        });
    }

    void cancelUpload(Player player) {
        Upload upload = uploads.get(player.getUniqueId());
        if (upload == null || upload.whole) return;
        uploads.remove(player.getUniqueId());
        phones.getMod().showUpload(player, upload.id, -1);
    }

    private void refuse(Player player, int id, String problem) {
        phones.getMod().showUpload(player, id, -1);
        phones.getMod().notify(player, null, 3, "Не отправлено", problem, "unsentvoice");
    }

    void tickSecond() {
        long now = System.currentTimeMillis();
        // One that is being saved is on the thread of the database, and a query that has failed never answers
        uploads.values().removeIf(upload -> now - upload.lastAt > (upload.whole ? 4 : 1) * TIMEOUT);
    }

    // --- To the players ---

    /** @param received how much of the file the mod has. One that was not asked for before begins here; 0 stops */
    void want(Player player, long voice, int received) {
        UUID id = player.getUniqueId();
        Stream now = streams.get(id);
        if (voice == 0) {
            streams.remove(id);
            return;
        }
        if (now != null && now.voice == voice) {
            if (now.file != null && received > now.received && received <= now.sent) now.received = received;
            if (now.file != null && now.received == now.file.length) streams.remove(id);
            return;
        }
        Stream next = new Stream(voice);
        streams.put(id, next);
        social.query(db -> {
            byte[] file = db.voices().load(id, voice);
            return file == null ? new byte[0] : file;
        }, file -> {
            if (streams.get(id) != next) return;
            if (received < 0 || received >= file.length) {
                streams.remove(id);
                return;
            }
            next.received = next.sent = received;
            next.file = file;
        });
    }

    void tick() {
        ticks++;
        if (streams.isEmpty()) return;
        List<UUID> served = new ArrayList<>();
        for (Iterator<Map.Entry<UUID, Stream>> all = streams.entrySet().iterator(); all.hasNext() && served.size() < PARTS_IN_TICK; ) {
            Map.Entry<UUID, Stream> entry = all.next();
            Stream stream = entry.getValue();
            Player player = phones.getPlayer(entry.getKey());
            if (player == null) {
                all.remove();
                continue;
            }
            if (stream.file == null || ticks - stream.sentAt < PERIOD || stream.sent >= stream.file.length || stream.sent - stream.received >= WINDOW) continue;
            byte[] part = Arrays.copyOfRange(stream.file, stream.sent, Math.min(stream.file.length, stream.sent + PART));
            phones.getMod().sendVoice(player, stream.voice, stream.file.length, stream.sent, part);
            stream.sent += part.length;
            stream.sentAt = ticks;
            served.add(entry.getKey());
        }
        // Whoever has got something goes to the end of the line
        for (UUID id : served) streams.put(id, streams.remove(id));
    }
}
