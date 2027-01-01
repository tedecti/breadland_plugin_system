package me.tedecti.phone;

import me.tedecti.BreadlandPlugin;
import me.tedecti.phone.PhoneMusicStore.Track;
import me.tedecti.phone.PhonePage.Button;
import me.tedecti.phone.PhonePage.InputPage;
import me.tedecti.phone.PhonePage.ListPage;
import me.tedecti.phone.PhonePage.MusicPage;
import me.tedecti.phone.PhonePage.Song;
import me.tedecti.phone.PhonePage.UploadPage;
import me.tedecti.phone.PhoneSocial.Notice;
import me.tedecti.phone.voice.MusicSpeaker;
import me.tedecti.roles.Role;
import org.bukkit.GameMode;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * B.Music: tracks the players add themselves, played from them like from a loudspeaker. Only for those whose role is high
 * enough, see roles.yml.
 *
 * <p>Screens: app/music, music/add, music/deleting/&lt;track&gt;, music/renaming/&lt;track&gt;. Buttons: music/play/&lt;track&gt;,
 * music/pause, music/next, music/previous, music/seek/&lt;track&gt;/&lt;millis&gt;, music/volume/&lt;percent&gt;, music/erase/&lt;track&gt;, music/rename/&lt;track&gt; with
 * the new name.</p>
 *
 * <p>Everything is in the main thread, except for the packets of music and the conversion of new files.</p>
 */
class PhoneMusic {
    static final String APP = "app/music";
    private static final String ADD = "music/add";
    private static final String BYPASS = "breadland.phone.music";
    private static final int MAX_TITLE = 60;
    private static final String NOT_SAVED = "Не получилось сохранить, попробуйте позже";
    /** Files being received or waiting for conversion, from all players: they are kept in the memory. */
    private static final int MAX_UPLOADS = 8;
    private static final long UPLOAD_PAUSE = 5_000, UPLOAD_TIMEOUT = 30_000;

    /** What is played from one player. */
    private static final class Playing {
        volatile Track track;
        final MusicTrack sound;
        final MusicSpeaker.Source source;
        volatile int position;
        volatile boolean paused;
        /** From 0 to 1. */
        volatile float gain;
        /** Only for music that is not at its full loudness. */
        private MusicSpeaker.Quieter quieter;
        private boolean closed;

        Playing(Track track, MusicTrack sound, MusicSpeaker.Source source, float gain) {
            this.gain = gain;
            this.track = track;
            this.sound = sound;
            this.source = source;
        }

        /** The thread of music moves the position too: without the lock its step could undo this one. */
        synchronized void seek(int packet) {
            position = Math.clamp(packet, 0, sound.packets() - 1);
        }

        /** @return the next packet, null at the end */
        synchronized byte[] next() {
            return position < sound.packets() ? sound.packet(position++) : null;
        }

        /** In the thread of music. @return null if the music has just been stopped */
        synchronized byte[] atVolume(byte[] packet, MusicSpeaker speaker) {
            if (closed) return null;
            float now = gain;
            if (now >= 1) return packet;
            if (quieter == null) quieter = speaker.createQuieter();
            return quieter == null ? packet : quieter.apply(packet, now);
        }

        /** What unpacks the sound is outside of Java and does not go away by itself. */
        synchronized void close() {
            closed = true;
            if (quieter != null) quieter.close();
            quieter = null;
        }
    }

    private static final class Upload {
        final int id, size;
        final String title;
        final ByteArrayOutputStream file = new ByteArrayOutputStream();
        long lastAt = System.currentTimeMillis();
        boolean accepted, converting;

        Upload(int id, int size, String title) {
            this.id = id;
            this.size = size;
            this.title = title;
        }
    }

    private record Library(List<Track> tracks, int uploadedToday) {}

    private final BreadlandPlugin plugin;
    private final PhoneManager phones;
    private final PhoneSocial social;
    /** Null without Simple Voice Chat. */
    private final MusicSpeaker speaker;
    private final Map<UUID, Playing> playing = new ConcurrentHashMap<>();
    /** The last wish of each player, so that a track that loads slowly does not replace a newer one. */
    private final Map<UUID, Object> wishes = new HashMap<>();
    private final Map<UUID, Upload> uploads = new HashMap<>();
    private final Map<UUID, Long> lastUpload = new HashMap<>();
    private final ScheduledExecutorService player = Executors.newSingleThreadScheduledExecutor(runnable -> thread(runnable, "breadland-music", Thread.MAX_PRIORITY));
    private final ExecutorService converter = Executors.newSingleThreadExecutor(runnable -> thread(runnable, "breadland-music-converter", Thread.MIN_PRIORITY));

    /** Null while there is no music at all: then the thread sleeps. */
    private ScheduledFuture<?> sending;

    private boolean enabled;
    private String minRole, noAccess;
    private int uploadsPerDay, maxTracks, maxBytes, maxSeconds;
    private float distance;

    PhoneMusic(BreadlandPlugin plugin, PhoneManager phones, PhoneSocial social, MusicSpeaker speaker) {
        this.plugin = plugin;
        this.phones = phones;
        this.social = social;
        this.speaker = speaker;
    }

    private static Thread thread(Runnable runnable, String name, int priority) {
        Thread thread = new Thread(runnable, name);
        thread.setDaemon(true);
        thread.setPriority(priority);
        return thread;
    }

    void load(FileConfiguration config) {
        enabled = config.getBoolean("music.enabled");
        minRole = config.getString("music.min-role", "");
        noAccess = config.getString("music.no-access", "");
        uploadsPerDay = Math.max(0, config.getInt("music.uploads-per-day"));
        maxTracks = Math.clamp(config.getInt("music.max-tracks"), 1, 200);
        maxBytes = Math.clamp(config.getInt("music.max-file-mb"), 1, 30) << 20;
        maxSeconds = Math.clamp(config.getInt("music.max-seconds"), 10, 1800);
        distance = Math.clamp(config.getInt("music.distance"), 1, 128);
        if (enabled && plugin.getRoleManager().byId(minRole) == null) {
            plugin.getLogger().warning("phone.yml: there is no role " + minRole + " in roles.yml, nobody gets music by a role");
        }
    }

    void shutdown() {
        player.shutdownNow();
        converter.shutdownNow();
        playing.values().forEach(now -> {
            now.source.flush();
            now.close();
        });
        playing.clear();
        uploads.clear();
    }

    void onQuit(Player player) {
        UUID id = player.getUniqueId();
        stop(id);
        lastUpload.remove(id);
        // What has come whole is still converted and saved
        Upload upload = uploads.get(id);
        if (upload != null && !upload.converting) uploads.remove(id);
    }

    // --- Access ---

    private boolean hasAccess(Player player) {
        Role needed = plugin.getRoleManager().byId(minRole);
        return player.hasPermission(BYPASS) || needed != null && plugin.getRoleManager().has(player, needed);
    }

    /** @return why the player cannot use the app, null if they can */
    private String refusal(Player player) {
        if (!enabled) return "Б.Музыка выключена на этом сервере";
        if (!hasAccess(player)) return noAccess;
        if (speaker == null || !speaker.isReady()) return "Для музыки серверу нужен Simple Voice Chat";
        return null;
    }

    /** The role has been bought or has run out. */
    void onRoleChange(Player player) {
        if (refusal(player) != null) {
            stop(player);
            cancelUpload(player);
        }
        refresh(player);
    }

    private void refresh(Player player) {
        String screen = phones.getScreen(player);
        if (screen != null && handles(screen)) phones.show(player, APP);
    }

    // --- Screens ---

    static boolean handles(String screen) {
        return screen.equals(APP) || screen.equals(ADD) || screen.startsWith("music/deleting/") || screen.startsWith("music/renaming/");
    }

    void open(Player player, String screen, Notice notice, java.util.function.BooleanSupplier isWanted, Consumer<PhonePage> onReady) {
        String refusal = refusal(player);
        if (refusal != null) {
            onReady.accept(new MusicPage(refusal, null, "", List.of(), 100));
            return;
        }
        UUID id = player.getUniqueId();
        long today = phones.getTime().startOfDay();
        String warning = !notice.text().isEmpty() ? notice.text() : speaker.isConnected(id) ? "" : "Включите голосовой чат, чтобы слышать музыку";
        social.load(player, isWanted, db -> new Library(db.music().getTracks(id), db.music().countUploads(id, today)), library -> {
            if (player.isOnline() && isWanted.getAsBoolean()) onReady.accept(page(screen, library, notice, warning, phones.getSettings().getMusicVolume(player)));
        }, onReady);
    }

    private PhonePage page(String screen, Library library, Notice notice, String warning, int volume) {
        if (screen.equals(ADD)) {
            int left = Math.max(0, uploadsPerDay - library.uploadedToday);
            if (library.tracks.size() >= maxTracks) {
                return new UploadPage("Добавить", APP, "Больше " + maxTracks + " треков не помещается. Удалите лишние.", 0, maxBytes, maxSeconds);
            }
            return new UploadPage("Добавить", APP, notice.text(), left, maxBytes, maxSeconds);
        }
        if (screen.startsWith("music/deleting/")) {
            int id = PhoneSocial.number(screen.split("/"), 2);
            for (Track track : library.tracks) {
                if (track.id() != id) continue;
                return new ListPage("Подтверждение", APP, null, List.of(), "Удалить «" + track.title() + "»?",
                    List.of(new Button("Удалить", "music/erase/" + id, true), new Button("Отмена", APP, false)), null, null);
            }
        }
        if (screen.startsWith("music/renaming/")) {
            int id = PhoneSocial.number(screen.split("/"), 2);
            for (Track track : library.tracks) {
                if (track.id() == id) return new InputPage("Название", notice.text(), "Название трека", MAX_TITLE, track.title(), "Сохранить", "music/rename/" + id, APP);
            }
        }
        List<Song> songs = new ArrayList<>();
        for (Track track : library.tracks) {
            songs.add(new Song(track.id(), track.title(), track.seconds(), "music/play/" + track.id(), "music/deleting/" + track.id()));
        }
        return new MusicPage(null, ADD, warning, songs, volume);
    }

    // --- Buttons ---

    /** @return false if it is not something this class does */
    boolean click(Player player, String path, String input) {
        if (!path.startsWith("music/") || handles(path)) return false;
        if (refusal(player) != null) {
            phones.show(player, APP);
            return true;
        }
        String[] parts = path.split("/");
        if (parts.length < 2) return true;
        int id = PhoneSocial.number(parts, 2);
        switch (parts[1]) {
            case "play" -> play(player, id);
            case "pause" -> pause(player);
            case "next" -> skip(player, 1);
            case "previous" -> {
                Playing now = playing.get(player.getUniqueId());
                // As everywhere: first to the beginning of this one
                if (now != null && now.position * MusicSpeaker.FRAME_MILLIS > 3000) {
                    now.seek(0);
                    tell(player);
                } else {
                    skip(player, -1);
                }
            }
            case "seek" -> {
                Playing now = playing.get(player.getUniqueId());
                // Another track may have begun while the player was choosing the place
                if (now == null || now.track.id() != id) return true;
                now.seek(PhoneSocial.number(parts, 3) / MusicSpeaker.FRAME_MILLIS);
                tell(player);
            }
            case "volume" -> {
                // Without a number it is nothing, not silence
                if (parts.length < 3) return true;
                phones.getSettings().setMusicVolume(player, id);
                Playing now = playing.get(player.getUniqueId());
                if (now != null) now.gain = gain(player);
            }
            case "rename" -> rename(player, id, PhoneSocial.clean(input, MAX_TITLE));
            case "erase" -> {
                Playing now = playing.get(player.getUniqueId());
                if (now != null && now.track.id() == id) stop(player);
                social.act(player, db -> {
                    db.music().delete(player.getUniqueId(), id);
                    return true;
                }, done -> phones.show(player, APP));
            }
            default -> { }
        }
        return true;
    }

    /** The ear hears half of the loudness much later than at half of the wave: with a square the slider feels even. */
    static float gain(int percent) {
        return percent * percent / 10_000f;
    }

    private float gain(Player player) {
        return gain(phones.getSettings().getMusicVolume(player));
    }

    private void rename(Player player, long id, String title) {
        if (title.isEmpty()) {
            phones.show(player, "music/renaming/" + id, Notice.of("Введите название"));
            return;
        }
        UUID self = player.getUniqueId();
        social.act(player, db -> {
            db.music().rename(self, id, title);
            return true;
        }, done -> {
            phones.show(player, APP);
            Playing now = playing.get(self);
            if (now == null || now.track.id() != id) return;
            now.track = new Track(id, title, now.track.seconds());
            tell(player);
        });
    }

    private void play(Player player, long id) {
        UUID self = player.getUniqueId();
        Playing now = playing.get(self);
        if (now != null && now.track.id() == id) {
            pause(player);
            return;
        }
        load(player, db -> db.music().getTrack(self, id));
    }

    private void skip(Player player, int step) {
        UUID self = player.getUniqueId();
        Playing now = playing.get(self);
        if (now == null) return;
        load(player, db -> {
            List<Track> tracks = db.music().getTracks(self);
            int index = 0;
            while (index < tracks.size() && tracks.get(index).id() != now.track.id()) index++;
            return tracks.isEmpty() ? null : tracks.get(Math.floorMod(index == tracks.size() ? 0 : index + step, tracks.size()));
        });
    }

    private void load(Player player, PhoneStore.Query<Track> choice) {
        UUID self = player.getUniqueId();
        Object wish = new Object();
        wishes.put(self, wish);
        record Loaded(Track track, MusicTrack sound) {}
        social.query(db -> {
            Track track = choice.run(db);
            return new Loaded(track, track == null ? null : db.music().load(track.id()));
        }, loaded -> {
            if (wishes.get(self) != wish) return;
            wishes.remove(self);
            if (!player.isOnline() || refusal(player) != null) return;
            if (loaded.sound == null) {
                stop(player);
                String screen = phones.getScreen(player);
                if (APP.equals(screen)) phones.show(player, APP, Notice.of(loaded.track == null ? "Этого трека уже нет" : "Файл трека повреждён"));
                return;
            }
            start(player, loaded.track, loaded.sound);
        });
    }

    private void start(Player player, Track track, MusicTrack sound) {
        String obstacle = obstacle(player);
        if (obstacle != null) {
            if (APP.equals(phones.getScreen(player))) phones.show(player, APP, Notice.of(obstacle));
            return;
        }
        Playing before = playing.get(player.getUniqueId());
        MusicSpeaker.Source source = before != null ? before.source : speaker.createSource(player, distance);
        if (source == null) return;
        source.follow(player, hiddenFrom(player));
        playing.put(player.getUniqueId(), new Playing(track, sound, source, gain(player)));
        if (before != null) before.close();
        startSending();
        tell(player);
    }

    private void pause(Player player) {
        Playing now = playing.get(player.getUniqueId());
        if (now == null) return;
        String obstacle = now.paused ? obstacle(player) : null;
        if (obstacle != null) {
            if (APP.equals(phones.getScreen(player))) phones.show(player, APP, Notice.of(obstacle));
            return;
        }
        setPaused(player, now, !now.paused);
    }

    private void setPaused(Player player, Playing now, boolean paused) {
        now.paused = paused;
        if (paused) now.source.flush();
        tell(player);
    }

    /** @return why music cannot sound right now, null if it can */
    private String obstacle(Player player) {
        if (phones.getCalls().isInCall(player)) return "Сначала закончите звонок";
        if (player.isDead() || player.getGameMode() == GameMode.SPECTATOR) return "Сейчас нельзя";
        return null;
    }

    void stop(Player player) {
        if (stop(player.getUniqueId())) tell(player);
    }

    private boolean stop(UUID id) {
        wishes.remove(id);
        Playing now = playing.remove(id);
        if (now != null) {
            now.source.flush();
            now.close();
        }
        return now != null;
    }

    private void tell(Player player) {
        Playing now = playing.get(player.getUniqueId());
        if (now == null) phones.getMod().showMusic(player, 0, false, 0, 0, "");
        else phones.getMod().showMusic(player, now.track.id(), !now.paused, now.position * MusicSpeaker.FRAME_MILLIS, now.sound.seconds(), now.track.title());
    }

    /** Those who must not know that the player is there would find out by the music. */
    private Set<UUID> hiddenFrom(Player player) {
        Set<UUID> result = new HashSet<>();
        for (Player other : plugin.getServer().getOnlinePlayers()) {
            if (!other.equals(player) && !other.canSee(player)) result.add(other.getUniqueId());
        }
        return result;
    }

    void tickSecond() {
        for (Map.Entry<UUID, Playing> entry : playing.entrySet()) {
            Player player = plugin.getServer().getPlayer(entry.getKey());
            Playing now = entry.getValue();
            if (player == null) stop(entry.getKey());
            // The phone is the loudspeaker: without it there is no music
            else if (refusal(player) != null || !phones.getItem().isCarrying(player)) stop(player);
            else if (!now.paused && obstacle(player) != null) setPaused(player, now, true);
            else now.source.follow(player, hiddenFrom(player));
        }
        long now = System.currentTimeMillis();
        uploads.values().removeIf(upload -> !upload.converting && now - upload.lastAt > UPLOAD_TIMEOUT);
    }

    /** In its own thread, fifty times a second. */
    private synchronized void startSending() {
        if (sending == null) sending = player.scheduleAtFixedRate(this::sendPackets, 0, MusicSpeaker.FRAME_MILLIS, TimeUnit.MILLISECONDS);
    }

    /** Music that began at this very moment is in the map already, and it is not left without packets. */
    private synchronized void stopSending() {
        if (sending == null || !playing.isEmpty()) return;
        sending.cancel(false);
        sending = null;
    }

    private void sendPackets() {
        if (playing.isEmpty()) {
            stopSending();
            return;
        }
        playing.forEach((id, now) -> {
            if (now.paused) return;
            try {
                byte[] packet = now.next();
                if (packet != null) {
                    byte[] heard = now.atVolume(packet, speaker);
                    if (heard != null) now.source.send(heard);
                    return;
                }
                now.paused = true;
                now.source.flush();
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    Player player = plugin.getServer().getPlayer(id);
                    if (player != null && playing.get(id) == now) skip(player, 1);
                });
            } catch (RuntimeException e) {
                // One player must not leave the others without music
                playing.remove(id, now);
                now.close();
                if (plugin.isEnabled()) plugin.getLogger().log(Level.WARNING, "Music has stopped", e);
            }
        });
    }

    // --- New tracks ---

    void beginUpload(Player player, int id, int size, String name) {
        UUID self = player.getUniqueId();
        long now = System.currentTimeMillis();
        String title = PhoneSocial.clean(name, MAX_TITLE);
        String problem = refusal(player) != null ? "" : uploads.containsKey(self) ? "Предыдущий файл ещё обрабатывается"
            : size < 1 || size > maxBytes ? "Файл больше " + (maxBytes >> 20) + " МБ"
            : now - lastUpload.getOrDefault(self, 0L) < UPLOAD_PAUSE ? "Не так быстро"
            : uploads.size() >= MAX_UPLOADS ? "Сервер занят, попробуйте через минуту" : null;
        if (problem != null) {
            refuse(player, id, problem);
            return;
        }
        lastUpload.put(self, now);
        Upload upload = new Upload(id, size, title.isEmpty() ? "Без названия" : title);
        uploads.put(self, upload);
        long today = phones.getTime().startOfDay();
        social.query(db -> new Library(db.music().getTracks(self), db.music().countUploads(self, today)), library -> {
            if (uploads.get(self) != upload || !player.isOnline()) return;
            if (library.uploadedToday >= uploadsPerDay || library.tracks.size() >= maxTracks) {
                uploads.remove(self);
                refuse(player, id, "На сегодня всё, приходите завтра");
                return;
            }
            upload.accepted = true;
            phones.getMod().showUpload(player, id, 0);
        }, () -> {
            if (uploads.remove(self, upload) && player.isOnline()) refuse(player, id, NOT_SAVED);
        });
    }

    /** @param from its place in the file: they come strictly one after another */
    void addToUpload(Player player, int id, int from, byte[] part) {
        UUID self = player.getUniqueId();
        Upload upload = uploads.get(self);
        if (upload == null || upload.id != id || !upload.accepted || upload.converting) return;
        if (part.length == 0 || from != upload.file.size() || from + part.length > upload.size) return;
        upload.file.writeBytes(part);
        upload.lastAt = System.currentTimeMillis();
        phones.getMod().showUpload(player, id, upload.file.size());
        if (upload.file.size() < upload.size) return;

        upload.converting = true;
        try {
            converter.execute(() -> convert(self, upload));
        } catch (RejectedExecutionException ignored) {
            // The server is stopping
        }
    }

    void cancelUpload(Player player) {
        Upload upload = uploads.get(player.getUniqueId());
        if (upload == null || upload.converting) return;
        uploads.remove(player.getUniqueId());
        phones.getMod().showUpload(player, upload.id, -1);
    }

    private void convert(UUID owner, Upload upload) {
        String problem = null;
        byte[] data = null;
        MusicTrack track = null;
        try (MusicSpeaker.Encoder encoder = speaker.createEncoder()) {
            if (encoder == null) {
                problem = "Голосовой чат сервера не готов";
            } else {
                data = Mp3Converter.convert(upload.file.toByteArray(), maxSeconds, encoder);
                track = MusicTrack.read(data);
            }
        } catch (Mp3Converter.BadFile e) {
            problem = e.getMessage();
        } catch (Throwable e) {
            // An Error too: otherwise the player would wait for this file until the server restarts
            plugin.getLogger().log(Level.WARNING, "Could not convert a track", e);
            problem = "Не получилось обработать файл";
        }
        String text = problem;
        byte[] ready = data;
        MusicTrack sound = track;
        if (plugin.isEnabled()) plugin.getServer().getScheduler().runTask(plugin, () -> finish(owner, upload, text, ready, sound));
    }

    private void finish(UUID owner, Upload upload, String problem, byte[] data, MusicTrack sound) {
        uploads.remove(owner);
        if (problem != null) {
            Player player = plugin.getServer().getPlayer(owner);
            if (player != null) refuse(player, upload.id, problem);
            return;
        }
        long now = System.currentTimeMillis();
        social.query(db -> db.music().add(owner, upload.title, sound, data, now), id -> {
            Player player = plugin.getServer().getPlayer(owner);
            if (player == null) return;
            phones.getMod().showUpload(player, upload.id, -1);
            if (ADD.equals(phones.getScreen(player)) || APP.equals(phones.getScreen(player))) phones.show(player, APP, Notice.of("Трек добавлен"));
        }, () -> {
            Player player = plugin.getServer().getPlayer(owner);
            if (player != null) refuse(player, upload.id, NOT_SAVED);
        });
    }

    private void refuse(Player player, int id, String problem) {
        phones.getMod().showUpload(player, id, -1);
        if (ADD.equals(phones.getScreen(player))) phones.show(player, ADD, Notice.of(problem));
    }
}
