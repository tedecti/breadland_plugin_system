package me.tedecti.phone;

import me.tedecti.BreadlandPlugin;
import me.tedecti.phone.voice.VoiceChatBridge;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The phone module: who has a phone open, on which screen, and what a tap does. The phone itself is drawn by the client
 * mod in the hand of the player; without the mod there is no phone, only a hint about it.
 */
public class PhoneManager implements PhoneModLink.Taps {
    public static final String LOCK = "lock";
    public static final String HOME = "home";
    private static final String CONFIG = "phone.yml";
    private static final int NOTIFICATION_SECONDS = 5;

    /** An open phone. A new object for every screen shown. */
    private static final class Session {
        final String screen;

        Session(String screen) {
            this.screen = screen;
        }
    }

    private final BreadlandPlugin plugin;
    private final PhoneSettings settings;
    private final PhoneItem item;
    private final PhoneTime time = new PhoneTime();
    private final Map<UUID, Session> sessions = new HashMap<>();
    /** Whose phone was unlocked and has not left the hand since, and the last screen on it: it opens there. The mod counts the same way. */
    private final Map<UUID, String> unlocked = new HashMap<>();
    private final Map<UUID, Long> lastPhoto = new HashMap<>();
    private final PhoneStore store;
    private final PhoneSocial social;
    private final PhonePrinter printer;
    private final PhoneCalls calls;
    private final PhoneModLink mod;
    private final PhoneMusic music;
    private final PhoneClips clips;
    private final PhoneReports reports;
    private final Map<UUID, Integer> unread = new HashMap<>();
    private final BukkitTask secondTask;
    private final BukkitTask callTask;
    private long photoCooldownMillis;

    public PhoneManager(BreadlandPlugin plugin) {
        this.plugin = plugin;
        this.settings = new PhoneSettings(plugin);
        this.item = new PhoneItem(plugin, settings, player -> getUnread(player) > 0);
        this.store = new PhoneStore(new File(plugin.getDataFolder(), "phone.db"), plugin.getLogger());
        this.printer = new PhonePrinter(plugin, store);
        this.social = new PhoneSocial(plugin, this, store, printer);
        VoiceChatBridge voice = loadVoice();
        this.calls = new PhoneCalls(plugin, this, store, voice);
        this.music = new PhoneMusic(plugin, this, social, voice);
        this.clips = new PhoneClips(plugin, this, social);
        this.reports = new PhoneReports(plugin, this, social);
        this.mod = new PhoneModLink(plugin, calls, this);
        load();
        this.callTask = plugin.getServer().getScheduler().runTaskTimer(plugin, () -> {
            calls.tick();
            clips.tick();
        }, 1L, 1L);
        this.secondTask = plugin.getServer().getScheduler().runTaskTimer(plugin, this::tickSecond, 20L, 20L);
    }

    private VoiceChatBridge loadVoice() {
        if (!plugin.getServer().getPluginManager().isPluginEnabled("voicechat")) return null;
        try {
            VoiceChatBridge voice = VoiceChatBridge.register(plugin.getServer());
            if (voice != null) plugin.getLogger().info("Phone calls and music use Simple Voice Chat");
            return voice;
        } catch (LinkageError e) {
            plugin.getLogger().warning("This version of Simple Voice Chat does not fit, phone calls will have no voice and there will be no music: " + e.getMessage());
            return null;
        }
    }

    private void load() {
        FileConfiguration config = plugin.getConfigManager().getConfig(CONFIG);
        ZoneId zone = ZoneId.systemDefault();
        String zoneName = config.getString("time-zone", "");
        if (!zoneName.isBlank()) {
            try {
                zone = ZoneId.of(zoneName);
            } catch (DateTimeException e) {
                plugin.getLogger().warning("phone.yml: unknown time-zone " + zoneName + ", using " + zone);
            }
        }
        time.setZone(zone);
        social.load(config);
        mod.load(config);
        calls.load(config);
        music.load(config);
        clips.load(config);
        reports.load(config);
        printer.setNeedsMap(config.getBoolean("camera.print-needs-map"));
        photoCooldownMillis = Math.max(0, config.getLong("camera.cooldown-seconds")) * 1000;
    }

    public void reload() {
        plugin.getConfigManager().reloadConfig(CONFIG);
        load();
    }

    public void shutdown() {
        secondTask.cancel();
        callTask.cancel();
        calls.shutdown();
        music.shutdown();
        for (UUID id : Set.copyOf(sessions.keySet())) {
            Player player = plugin.getServer().getPlayer(id);
            if (player != null) putAway(player);
        }
        mod.close();
        store.close();
    }

    PhoneCalls getCalls() {
        return calls;
    }

    PhoneMusic getMusic() {
        return music;
    }

    PhoneClips getClips() {
        return clips;
    }

    PhonePrinter getPrinter() {
        return printer;
    }

    PhoneModLink getMod() {
        return mod;
    }

    PhoneTime getTime() {
        return time;
    }

    public PhoneItem getItem() {
        return item;
    }

    public void give(Player player) {
        player.getInventory().addItem(item.create(player)).values()
            .forEach(left -> player.getWorld().dropItemNaturally(player.getLocation(), left));
    }

    public void onJoin(Player player) {
        social.onJoin(player);
    }

    public void onQuit(Player player) {
        calls.leave(player);
        music.onQuit(player);
        clips.forget(player.getUniqueId());
        mod.onQuit(player);
        sessions.remove(player.getUniqueId());
        unlocked.remove(player.getUniqueId());
        unread.remove(player.getUniqueId());
        lastPhoto.remove(player.getUniqueId());
        social.onQuit(player);
    }

    // --- The phone in the hand ---

    /** Both the right click and the key of the mod lead here. */
    @Override
    public void open(Player player) {
        if (player.isDead() || !item.isHolding(player)) return;
        if (!mod.isReady(player)) {
            player.sendActionBar(Component.text("Чтобы пользоваться телефоном, нужен мод Breadland Phone", NamedTextColor.YELLOW));
            return;
        }
        item.refresh(player);
        String call = calls.startScreen(player);
        // The last line about a call or a message would be drawn over the raised phone
        player.sendActionBar(Component.empty());
        show(player, call != null ? call : unlocked.getOrDefault(player.getUniqueId(), LOCK));
    }

    /** Another slot is chosen: the phone locks, unless it is in the other hand and stays there. */
    void onSlotChange(Player player) {
        if (!item.isPhone(player.getInventory().getItemInOffHand())) unlocked.remove(player.getUniqueId());
    }

    /** The mod has put the phone down by itself. */
    @Override
    public void close(Player player) {
        sessions.remove(player.getUniqueId());
    }

    void putAway(Player player) {
        sessions.remove(player.getUniqueId());
        mod.screenOff(player);
    }

    public boolean isOpen(Player player) {
        return sessions.containsKey(player.getUniqueId());
    }

    /** @return null if the phone is not open */
    public String getScreen(Player player) {
        Session session = sessions.get(player.getUniqueId());
        return session == null ? null : session.screen;
    }

    public void show(Player player, String screen) {
        show(player, screen, PhoneSocial.Notice.NONE);
    }

    public void show(Player player, String screen, PhoneSocial.Notice notice) {
        if (!mod.isReady(player)) return;
        UUID id = player.getUniqueId();
        Session session = new Session(screen);
        sessions.put(id, session);
        // A call can be answered on a locked phone
        if (screen.equals(LOCK)) unlocked.remove(id);
        else if (!PhoneCalls.handles(screen)) unlocked.put(id, screen);
        if (PhoneCalls.handles(screen)) {
            PhonePage page = calls.page(player, screen);
            if (page == null) show(player, HOME);
            else send(player, screen, true, page);
        } else if (PhoneMusic.handles(screen)) {
            music.open(player, screen, notice, () -> sessions.get(id) == session, page -> send(player, screen, true, page));
        } else if (PhoneReports.handles(screen)) {
            reports.open(player, screen, notice, () -> sessions.get(id) == session, page -> send(player, screen, true, page));
        } else if (PhoneClips.NEW.equals(screen)) {
            clips.open(player, notice, () -> sessions.get(id) == session, page -> send(player, screen, true, page));
        } else if (PhoneSocial.handles(screen)) {
            // The player may have gone to another screen while this one was loading
            social.open(player, screen, notice, () -> sessions.get(id) == session, page -> send(player, screen, true, page));
        } else {
            send(player, screen, true, simplePage(screen));
        }
    }

    /** Lights up a phone that nobody has opened: the player sees it, but the mouse stays with the game. */
    void light(Player player, String screen) {
        PhonePage page = calls.page(player, screen);
        if (page != null) send(player, screen, false, page);
    }

    private static PhonePage simplePage(String screen) {
        PhoneApp app = screen.startsWith("app/") ? PhoneApp.byId(screen.substring("app/".length())) : null;
        if (app == null) return new PhonePage.HomePage();
        return switch (app) {
            case SETTINGS -> new PhonePage.SettingsPage();
            case CAMERA -> new PhonePage.CameraPage();
            default -> new PhonePage.SoonPage(app.getId(), app.getTitle());
        };
    }

    private void send(Player player, String screen, boolean raise, PhonePage page) {
        mod.sendScreen(player, new ModScreens.View(screen, raise, settings.getCase(player), settings.getWallpaper(player), settings.isQuiet(player), getUnread(player)), page);
    }

    // --- Unread messages ---

    public int getUnread(Player player) {
        return unread.getOrDefault(player.getUniqueId(), 0);
    }

    public void setUnread(Player player, int count) {
        unread.put(player.getUniqueId(), count);
        item.refresh(player);
    }

    /** Only those who can use the phone, have it with them and have not asked for silence are notified. */
    public boolean canNotify(Player player) {
        return mod.isReady(player) && item.isCarrying(player) && !settings.isQuiet(player);
    }

    /** @param head who has written, null for a group */
    public void notifyMessage(Player player, UUID head, String from, String text) {
        player.playSound(Sound.sound(Key.key("minecraft", "block.note_block.bell"), Sound.Source.PLAYER, 0.6f, 1.6f), Sound.Emitter.self());
        mod.notify(player, head, NOTIFICATION_SECONDS, from, text);
    }

    // --- Taps ---

    /**
     * Both come from the client, so they can be anything.
     *
     * @param path  what was clicked
     * @param input what was typed, if there was a text field
     */
    @Override
    public void click(Player player, String path, String input) {
        Session session = sessions.get(player.getUniqueId());
        if (session == null) return;
        if (!item.isHolding(player)) {
            putAway(player);
            return;
        }

        int slash = path.indexOf('/');
        String action = slash < 0 ? path : path.substring(0, slash);
        String argument = slash < 0 ? "" : path.substring(slash + 1);
        switch (action) {
            case LOCK, HOME -> show(player, action);
            case "app" -> {
                // The phone has only one camera
                if (argument.equals("camera") && calls.isInCall(player)) show(player, calls.startScreen(player));
                else if (PhoneApp.byId(argument.split("/")[0]) != null) show(player, path);
            }
            case "wallpaper" -> {
                if (settings.setWallpaper(player, argument)) lookChanged(player, session);
            }
            case "case" -> {
                if (settings.setCase(player, argument)) lookChanged(player, session);
            }
            case "quiet" -> {
                settings.toggleQuiet(player);
                show(player, session.screen);
            }
            default -> {
                if (!calls.click(player, path) && !music.click(player, path) && !reports.click(player, path, input) && !social.click(player, path, input)
                    && (PhoneSocial.handles(path) || PhoneMusic.handles(path) || PhoneClips.NEW.equals(path) || PhoneReports.handles(path))) show(player, path);
            }
        }
    }

    @Override
    public void photo(Player player, byte[] jpeg) {
        long now = System.currentTimeMillis();
        if (!"app/camera".equals(getScreen(player)) || !item.isHolding(player)) return;
        if (now - lastPhoto.getOrDefault(player.getUniqueId(), 0L) < photoCooldownMillis) return;
        lastPhoto.put(player.getUniqueId(), now);
        social.media().savePhoto(player, jpeg);
    }

    @Override
    public void upload(Player player, ModProtocol.UploadBegin upload) {
        if (upload.kind() == ModProtocol.CLIP_FILE) clips.beginUpload(player, upload.id(), upload.size(), upload.name());
        else if (upload.kind() == ModProtocol.MUSIC_FILE) music.beginUpload(player, upload.id(), upload.size(), upload.name());
    }

    @Override
    public void uploadPart(Player player, ModProtocol.UploadPart part) {
        // Whichever of them waits for a file with this number
        music.addToUpload(player, part.id(), part.from(), part.part());
        clips.addToUpload(player, part.id(), part.from(), part.part());
    }

    @Override
    public void uploadCancel(Player player) {
        music.cancelUpload(player);
        clips.cancelUpload(player);
    }

    @Override
    public void clipWant(Player player, long clip, int received) {
        clips.want(player, clip, received);
    }

    /** What an administrator has put in the folder for imports. */
    void addClip(Player author, String name, String text) {
        clips.addFromFolder(author, name, PhoneSocial.clean(text, 200), answer -> author.sendMessage(answer));
    }

    private void lookChanged(Player player, Session session) {
        item.refresh(player);
        show(player, session.screen);
    }

    /** Whoever has put the phone in a pocket or given it away does not use it any more. */
    private void tickSecond() {
        music.tickSecond();
        clips.tickSecond();
        unlocked.keySet().removeIf(id -> {
            Player player = plugin.getServer().getPlayer(id);
            return player == null || !item.isHolding(player);
        });
        for (UUID id : Set.copyOf(sessions.keySet())) {
            Player player = plugin.getServer().getPlayer(id);
            if (player == null) sessions.remove(id);
            else if (!item.isHolding(player)) putAway(player);
        }
    }

    public void sendMessage(CommandSender receiver, String path, String... replacements) {
        String message = plugin.getConfigManager().getConfig(CONFIG).getString("messages." + path, path);
        for (int i = 0; i + 1 < replacements.length; i += 2) {
            message = message.replace(replacements[i], replacements[i + 1]);
        }
        receiver.sendMessage(ChatColor.translateAlternateColorCodes('&', message));
    }
}
