package me.tedecti.phone;

import me.tedecti.BreadlandPlugin;
import me.tedecti.roles.Role;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * Gives out the videos of the video app. They go along with the packets of the game, so the mod asks for a file and says
 * how much it has, and no more than a window goes ahead of that: the game must not wait behind a video. All the viewers
 * together have a limit too. Main thread only.
 */
class PhoneClips {
    /** The screen for uploading. */
    static final String NEW = "newclip";
    private static final String BYPASS = "breadland.phone.clips";
    private static final int MAX_TEXT = 200, MAX_UPLOADS = 4;
    private static final long UPLOAD_TIMEOUT = 30_000, UPLOAD_PAUSE = 2000;

    /** A video on its way from a player. */
    private static final class Upload {
        final int id, size;
        final String text;
        final ByteArrayOutputStream file = new ByteArrayOutputStream();
        /** The limits have been looked at in the database. */
        boolean accepted;
        /** All of it is here, and it is being checked and saved. */
        boolean whole;
        long lastAt = System.currentTimeMillis();

        Upload(int id, int size, String text) {
            this.id = id;
            this.size = size;
            this.text = text;
        }
    }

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

    private final BreadlandPlugin plugin;
    private final PhoneManager phones;
    private final PhoneSocial social;
    private final Map<UUID, Stream> streams = new LinkedHashMap<>();
    private final Map<Long, byte[]> cache = new LinkedHashMap<>(16, 0.75f, true);
    private long cached;
    private boolean enabled;
    private int maxSeconds, maxHeight, maxBytes, bytesPerTick;
    private long maxStorage;
    private String minRole, noAccess;
    private int uploadsPerDay, maxPerPlayer;
    private final Map<UUID, Upload> uploads = new HashMap<>();
    private final Map<UUID, Long> lastUpload = new HashMap<>();
    private double budget;

    PhoneClips(BreadlandPlugin plugin, PhoneManager phones, PhoneSocial social) {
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
        minRole = config.getString("clips.min-role", "");
        noAccess = config.getString("clips.no-access", "");
        uploadsPerDay = Math.max(0, config.getInt("clips.uploads-per-day"));
        maxPerPlayer = Math.max(1, config.getInt("clips.max-per-player"));
        if (enabled && plugin.getRoleManager().byId(minRole) == null) {
            plugin.getLogger().warning("phone.yml: there is no role " + minRole + " in roles.yml, nobody can upload videos by a role");
        }
    }

    boolean isEnabled() {
        return enabled;
    }

    void forget(UUID player) {
        streams.remove(player);
        lastUpload.remove(player);
        // What has come whole is still saved
        Upload upload = uploads.get(player);
        if (upload != null && !upload.whole) uploads.remove(player);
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

    // --- Uploading ---

    /** @return why the player cannot upload, null if they can. Everyone can watch */
    private String refusal(Player player) {
        if (!enabled) return "Приложение выключено";
        Role needed = plugin.getRoleManager().byId(minRole);
        return player.hasPermission(BYPASS) || needed != null && plugin.getRoleManager().has(player, needed) ? null : noAccess;
    }

    void open(Player player, PhoneSocial.Notice notice, BooleanSupplier isWanted, Consumer<PhonePage> onReady) {
        String refusal = refusal(player);
        if (refusal != null) {
            onReady.accept(new PhonePage.ClipUploadPage(refusal, PhoneMedia.CLIPS, "", 0, 0, 0, 0, 0));
            return;
        }
        UUID id = player.getUniqueId();
        long today = phones.getTime().startOfDay();
        social.load(player, isWanted, db -> db.clips().count(id, today), count -> {
            if (!player.isOnline() || !isWanted.getAsBoolean()) return;
            boolean full = count.all() >= maxPerPlayer;
            String note = !notice.text().isEmpty() ? notice.text() : full ? "У вас уже " + maxPerPlayer + " видео. Удалите старое, чтобы добавить новое" : "";
            onReady.accept(new PhonePage.ClipUploadPage(null, PhoneMedia.CLIPS, note, full ? 0 : Math.max(0, uploadsPerDay - count.today()), maxBytes, maxSeconds, maxHeight, MAX_TEXT));
        }, onReady);
    }

    void beginUpload(Player player, int id, int size, String text) {
        UUID self = player.getUniqueId();
        long now = System.currentTimeMillis();
        String refusal = refusal(player);
        String problem = refusal != null ? refusal : uploads.containsKey(self) ? "Предыдущее видео ещё сохраняется"
            : size < 1 || size > maxBytes ? "Файл больше " + (maxBytes >> 20) + " МБ"
            : now - lastUpload.getOrDefault(self, 0L) < UPLOAD_PAUSE ? "Не так быстро"
            : uploads.size() >= MAX_UPLOADS ? "Сервер занят, попробуйте через минуту" : null;
        if (problem != null) {
            refuse(player, id, problem);
            return;
        }
        lastUpload.put(self, now);
        Upload upload = new Upload(id, size, PhoneSocial.clean(text, MAX_TEXT));
        uploads.put(self, upload);
        long today = phones.getTime().startOfDay();
        social.query(db -> limit(db, self, size, today), limit -> {
            if (uploads.get(self) != upload || !player.isOnline()) return;
            if (limit != null) {
                uploads.remove(self);
                refuse(player, id, limit);
                return;
            }
            upload.accepted = true;
            phones.getMod().showUpload(player, id, 0);
        }, () -> failed(self, upload));
    }

    /** @return which limit does not let one more video in, null if none */
    private String limit(PhoneStore db, UUID author, long size, long today) throws SQLException {
        PhoneClipStore.Count count = db.clips().count(author, today);
        return count.today() >= uploadsPerDay ? "На сегодня всё, приходите завтра" : count.all() >= maxPerPlayer ? "У вас уже " + maxPerPlayer + " видео"
            : db.clips().used() + size > maxStorage ? "На сервере кончилось место для видео" : null;
    }

    /** @param from its place in the file: they come strictly one after another */
    void addToUpload(Player player, int id, int from, byte[] part) {
        UUID self = player.getUniqueId();
        Upload upload = uploads.get(self);
        if (upload == null || upload.id != id || !upload.accepted || upload.whole) return;
        if (part.length == 0 || from != upload.file.size() || from + part.length > upload.size) return;
        upload.file.writeBytes(part);
        upload.lastAt = System.currentTimeMillis();
        phones.getMod().showUpload(player, id, upload.file.size());
        if (upload.file.size() < upload.size) return;
        upload.whole = true;
        // The role may have run out while the file was on its way
        String refusal = refusal(player);
        if (refusal != null) {
            uploads.remove(self);
            refuse(player, id, refusal);
            return;
        }
        save(self, upload);
    }

    /** @param problem null if the video is saved */
    private record Saved(long post, String problem) {}

    private void save(UUID author, Upload upload) {
        long now = System.currentTimeMillis(), today = phones.getTime().startOfDay();
        social.query(db -> {
            byte[] file = upload.file.toByteArray();
            String limit = limit(db, author, file.length, today);
            if (limit != null) return new Saved(0, limit);
            try {
                long post = db.media().addClipPost(author, upload.text, db.clips().add(file, ClipFile.check(file, maxSeconds, maxHeight)));
                db.clips().countUpload(author, now);
                social.media().putFirstClip(author, post);
                return new Saved(post, null);
            } catch (ClipFile.BadClip e) {
                return new Saved(0, e.getMessage());
            }
        }, saved -> {
            uploads.remove(author);
            Player player = plugin.getServer().getPlayer(author);
            if (player == null) return;
            if (saved.problem() != null) {
                refuse(player, upload.id, saved.problem());
                return;
            }
            phones.getMod().showUpload(player, upload.id, -1);
            if (NEW.equals(phones.getScreen(player))) phones.show(player, "post/" + saved.post());
        }, () -> failed(author, upload));
    }

    /** The database does not work. */
    private void failed(UUID author, Upload upload) {
        if (!uploads.remove(author, upload)) return;
        Player player = plugin.getServer().getPlayer(author);
        if (player != null) refuse(player, upload.id, "Не получилось сохранить, попробуйте позже");
    }

    void cancelUpload(Player player) {
        Upload upload = uploads.get(player.getUniqueId());
        if (upload == null || upload.whole) return;
        uploads.remove(player.getUniqueId());
        phones.getMod().showUpload(player, upload.id, -1);
    }

    private void refuse(Player player, int id, String problem) {
        phones.getMod().showUpload(player, id, -1);
        if (NEW.equals(phones.getScreen(player))) phones.show(player, NEW, PhoneSocial.Notice.of(problem));
    }

    void tickSecond() {
        long now = System.currentTimeMillis();
        uploads.values().removeIf(upload -> now - upload.lastAt > (upload.whole ? 4 : 1) * UPLOAD_TIMEOUT);
    }

    /** The role has been bought or has run out. */
    void onRoleChange(Player player) {
        if (refusal(player) != null) cancelUpload(player);
        if (NEW.equals(phones.getScreen(player))) phones.show(player, NEW);
    }

    // --- Adding by an administrator ---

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
        }, onDone, () -> onDone.accept("База телефона не работает, подробности в логе сервера"));
    }
}
