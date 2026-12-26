package me.tedecti.phone;

import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Gives out the videos of the video app. They go along with the packets of the game, so the mod asks for a file and says
 * how much it has, and no more than a window goes ahead of that: the game must not wait behind a video. All the viewers
 * together have a limit too. Main thread only.
 */
class PhoneClips {
    private static final int PART = 30_000, WINDOW = 9 * PART;
    /** To one player in a tick: about nine megabits a second. */
    private static final int PLAYER_TICK = 2 * PART;
    private static final long CACHE = 48L << 20;

    /** One player gets one file at a time. */
    private static final class Stream {
        final long clip;
        /** Null while the file is being read. */
        byte[] file;
        int sent, received;

        Stream(long clip) {
            this.clip = clip;
        }
    }

    private final Plugin plugin;
    private final PhoneManager phones;
    private final PhoneSocial social;
    private final Map<UUID, Stream> streams = new LinkedHashMap<>();
    private final Map<Long, byte[]> cache = new LinkedHashMap<>(16, 0.75f, true);
    private long cached;
    private boolean enabled;
    private int maxSeconds, maxHeight, maxBytes, bytesPerTick;
    private long maxStorage;
    private double budget;

    PhoneClips(Plugin plugin, PhoneManager phones, PhoneSocial social) {
        this.plugin = plugin;
        this.phones = phones;
        this.social = social;
    }

    void load(FileConfiguration config) {
        enabled = config.getBoolean("clips.enabled");
        maxSeconds = Math.clamp(config.getInt("clips.max-seconds"), 3, 60);
        maxHeight = Math.clamp(config.getInt("clips.max-height"), 320, 1280);
        maxBytes = Math.clamp(config.getInt("clips.max-file-mb"), 1, 20) << 20;
        maxStorage = Math.max(1L, config.getLong("clips.max-storage-mb")) << 20;
        bytesPerTick = Math.clamp(config.getInt("clips.max-mbps"), 1, 1000) * 125_000 / 20;
        if (!enabled) streams.clear();
    }

    boolean isEnabled() {
        return enabled;
    }

    void forget(UUID player) {
        streams.remove(player);
    }

    /** @param received how much of the file the mod has. A clip that nobody asked for before begins here; 0 stops */
    void want(Player player, long clip, int received) {
        UUID id = player.getUniqueId();
        Stream now = streams.get(id);
        if (clip == 0 || !enabled) {
            streams.remove(id);
            return;
        }
        if (now != null && now.clip == clip) {
            if (now.file != null && received > now.received && received <= now.sent) now.received = received;
            if (now.file != null && now.received == now.file.length) streams.remove(id);
            return;
        }
        Stream next = new Stream(clip);
        streams.put(id, next);
        byte[] ready = cache.get(clip);
        // Whether the player may see it is asked every time: the author may have blocked them
        social.query(db -> !db.media().canSeeClip(id, clip) ? new byte[0] : ready != null ? ready : db.clips().load(clip), file -> {
            if (streams.get(id) != next) return;
            if (file == null || file.length == 0 || received < 0 || received >= file.length) {
                streams.remove(id);
                return;
            }
            remember(clip, file);
            next.received = next.sent = received;
            next.file = file;
        });
    }

    private void remember(long clip, byte[] file) {
        if (cache.put(clip, file) == null) cached += file.length;
        Iterator<byte[]> oldest = cache.values().iterator();
        while (cached > CACHE && cache.size() > 1) {
            cached -= oldest.next().length;
            oldest.remove();
        }
    }

    void tick() {
        if (streams.isEmpty()) return;
        // What is left over is kept for one more tick only
        budget = Math.min(budget + bytesPerTick, 2.0 * Math.max(bytesPerTick, PART));
        List<UUID> served = new ArrayList<>();
        for (Iterator<Map.Entry<UUID, Stream>> all = streams.entrySet().iterator(); all.hasNext() && budget >= PART; ) {
            Map.Entry<UUID, Stream> entry = all.next();
            Stream stream = entry.getValue();
            Player player = plugin.getServer().getPlayer(entry.getKey());
            if (player == null) {
                all.remove();
                continue;
            }
            if (stream.file == null) continue;
            for (int given = 0; given < PLAYER_TICK && budget >= PART && stream.sent < stream.file.length && stream.sent - stream.received < WINDOW; given += PART) {
                byte[] part = Arrays.copyOfRange(stream.file, stream.sent, Math.min(stream.file.length, stream.sent + PART));
                phones.getMod().sendClip(player, stream.clip, stream.file.length, stream.sent, part);
                stream.sent += part.length;
                budget -= part.length;
                if (given == 0) served.add(entry.getKey());
            }
        }
        // Whoever has got something goes to the end of the line
        if (budget < PART) for (UUID id : served) {
            Stream stream = streams.remove(id);
            if (stream != null) streams.put(id, stream);
        }
    }

    // --- Adding ---

    /**
     * Takes name.mp4 and name.ogg (may be missing) from the folder for imports.
     *
     * @param onDone gets what to tell, on the main thread
     */
    void addFromFolder(Player author, String name, String text, Consumer<String> onDone) {
        if (!enabled) {
            onDone.accept("Приложение выключено в phone.yml");
            return;
        }
        if (!name.matches("[\\p{L}\\p{N}_-]{1,64}")) {
            onDone.accept("В имени файла можно только буквы, цифры, _ и -");
            return;
        }
        UUID id = author.getUniqueId();
        social.query(db -> {
            Path mp4 = db.clips().imports().resolve(name + ".mp4"), ogg = db.clips().imports().resolve(name + ".ogg");
            try {
                if (!Files.isRegularFile(mp4)) return "Нет файла " + mp4;
                long size = Files.size(mp4) + (Files.isRegularFile(ogg) ? Files.size(ogg) : 0);
                if (size > maxBytes) return "Файл больше " + (maxBytes >> 20) + " МБ";
                if (db.clips().used() + size > maxStorage) return "На сервере кончилось место для видео";
                byte[] file = ClipFile.pack(Files.isRegularFile(ogg) ? Files.readAllBytes(ogg) : new byte[0], Files.readAllBytes(mp4));
                ClipFile.Info info = ClipFile.check(file, maxSeconds, maxHeight);
                db.media().addClipPost(id, text, db.clips().add(file, info));
                return "Видео добавлено: " + info.width() + "x" + info.height() + ", " + info.millis() / 1000 + " сек, " + size / 1024 + " КБ";
            } catch (IOException e) {
                return "Файл не читается";
            } catch (ClipFile.BadClip e) {
                return e.getMessage();
            }
        }, onDone);
    }
}
