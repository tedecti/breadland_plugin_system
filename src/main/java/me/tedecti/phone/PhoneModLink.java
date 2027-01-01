package me.tedecti.phone;

import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.messaging.PluginMessageListener;
import org.bukkit.util.Vector;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Players with the client mod: who they are, the screens of their phones and their video. The server does not need the
 * mod to let anybody in, but only those who have it can use the phone.
 *
 * <p>Video is passed on as it comes, without unpacking. Everything from a client is checked: the size, the rate, the
 * call. Main thread only.</p>
 */
class PhoneModLink implements PluginMessageListener {
    /** Upright, like the picture on the screen of the camera. */
    static final int PHOTO_WIDTH = 288, PHOTO_HEIGHT = 384;
    private static final int MAX_TAPS = 30;
    /** From how far one can look at a phone, in blocks, and how much aside of it, as a cosine. The mod is stricter: the road takes time. */
    private static final double LOOK_DISTANCE = 8, LOOK_ASIDE = 0.6;

    /** What the calls decide. */
    interface Calls {
        /** @return who gets the video of this player now; null if nobody should be getting it */
        Iterable<Player> viewers(Player sender, int call);
    }

    /** What the player does with the phone in the hand. */
    interface Taps {
        void open(Player player);

        void close(Player player);

        void click(Player player, String path, String input);

        void chatKey(Player player, byte[] key, boolean replace);

        void photo(Player player, byte[] jpeg);

        void upload(Player player, ModProtocol.UploadBegin upload);

        void uploadPart(Player player, ModProtocol.UploadPart part);

        void uploadCancel(Player player);

        void clipWant(Player player, long clip, int received);

        void voiceWant(Player player, long voice, int received);

        void types(Player player, int what, long chat);

        void chestLink(Player player, boolean link, ModProtocol.ChestPlace place);

        void chestsWant(Player player, java.util.List<ModProtocol.ChestPlace> places);

        /** @return whether others may see what is on the phone of this player now */
        boolean isShown(Player player);
    }

    private static final class Client {
        boolean accepted;
        boolean answered;
        ModProtocol.Call call;
        // As a sender
        int lastNumber;
        final Limits video = new Limits(), screen = new Limits();
        final ModViewer viewer = new ModViewer();
        // Photos the mod has already; it keeps them until it leaves
        final Set<Long> images = new HashSet<>();
        /** The last video and the last voice message asked for. */
        long clip, voice;
        double taps = MAX_TAPS;
        long tappedAt;
    }

    /** One and a half times more than was allowed, with a second in reserve: ticks and networks are uneven. */
    private static final class Limits {
        double pictures, bytes;
        long refilledAt;

        boolean take(int size, int fps, int kbps) {
            long now = System.nanoTime();
            double maxPictures = fps * 1.5, maxBytes = kbps * 1000 / 8.0 * 1.5;
            double seconds = refilledAt == 0 ? 1 : (now - refilledAt) / 1e9;
            refilledAt = now;
            pictures = Math.min(maxPictures, pictures + maxPictures * seconds);
            bytes = Math.min(maxBytes, bytes + maxBytes * seconds);
            if (pictures < 1 || bytes < size) return false;
            pictures--;
            bytes -= size;
            return true;
        }
    }

    private final Plugin plugin;
    private final Calls calls;
    private final Taps taps;
    private final PhoneStats stats;
    private final Map<UUID, Client> clients = new HashMap<>();
    /** Those who have said hello and are not answered yet. */
    private final Set<UUID> waiting = new HashSet<>();
    private boolean enabled;
    private int width, height, fps, kbps;
    private boolean screens;
    private int screenFps, screenKbps, ticks;
    private final ScreenWatch watch = new ScreenWatch(new ScreenWatch.Out() {
        @Override
        public void watch(UUID owner, boolean on) {
            Player player = plugin().getServer().getPlayer(owner);
            if (player != null) send(player, ModProtocol.VIDEO, ModProtocol.watch(on, screenFps, screenKbps));
        }

        @Override
        public void show(UUID viewer, byte[] picture) {
            Player player = plugin().getServer().getPlayer(viewer);
            if (player != null) send(player, ModProtocol.VIDEO, picture);
        }
    });

    PhoneModLink(Plugin plugin, Calls calls, Taps taps, PhoneStats stats) {
        this.stats = stats;
        this.taps = taps;
        this.plugin = plugin;
        this.calls = calls;
        for (String channel : new String[]{ModProtocol.CONTROL, ModProtocol.VIDEO}) {
            plugin.getServer().getMessenger().registerIncomingPluginChannel(plugin, channel, this);
            plugin.getServer().getMessenger().registerOutgoingPluginChannel(plugin, channel);
        }
    }

    void load(FileConfiguration config) {
        enabled = config.getBoolean("mod.enabled");
        // The encoder works in blocks of 16
        width = Math.clamp(config.getInt("mod.video-width"), 64, 512) / 16 * 16;
        height = Math.clamp(config.getInt("mod.video-height"), 64, 512) / 16 * 16;
        fps = Math.clamp(config.getInt("mod.max-fps"), 1, 30);
        kbps = Math.clamp(config.getInt("mod.max-kbps"), 200, 4000);
        screens = config.getBoolean("mod.screens");
        screenFps = Math.clamp(config.getInt("mod.screen-fps"), 1, 20);
        screenKbps = Math.clamp(config.getInt("mod.screen-kbps"), 200, 4000);
        // Whoever still looks asks again in a second, and by the new rules
        watch.clear();
        watch.load(Math.clamp(config.getInt("mod.screen-viewers"), 1, 50), screenKbps);
        if (!enabled) plugin.getServer().getOnlinePlayers().forEach(this::endCall);
    }

    void close() {
        plugin.getServer().getMessenger().unregisterIncomingPluginChannel(plugin);
        plugin.getServer().getMessenger().unregisterOutgoingPluginChannel(plugin);
        clients.clear();
        waiting.clear();
    }

    private Plugin plugin() {
        return plugin;
    }

    void onQuit(Player player) {
        watch.onQuit(player.getUniqueId());
        clients.remove(player.getUniqueId());
        waiting.remove(player.getUniqueId());
    }

    /** @return whether this player's phone can send and show real video */
    boolean isReady(Player player) {
        Client client = clients.get(player.getUniqueId());
        return enabled && client != null && client.accepted && client.answered;
    }

    // --- Screens ---

    boolean hasImage(Player player, long id) {
        Client client = clients.get(player.getUniqueId());
        return client != null && client.images.contains(id);
    }

    void sendImage(Player player, long id, byte[] file) {
        Client client = clients.get(player.getUniqueId());
        if (client != null && client.images.add(id)) send(player, ModProtocol.CONTROL, ModProtocol.image(id, file));
    }

    void sendScreen(Player player, ModScreens.View view, PhonePage page) {
        if (isReady(player)) send(player, ModProtocol.CONTROL, ModScreens.write(view, page));
    }

    void screenOff(Player player) {
        if (isReady(player)) send(player, ModProtocol.CONTROL, ModProtocol.screenOff());
    }

    /** A card over the game. @param seconds 0 to take it away. @param screen what it leads to, null if it is not worth keeping */
    void notify(Player player, java.util.UUID head, int seconds, String title, String text, String screen) {
        if (isReady(player)) send(player, ModProtocol.CONTROL, ModProtocol.notify(head, seconds, title, text, screen));
    }

    void sendClip(Player player, long id, int size, int from, byte[] part) {
        if (isReady(player)) send(player, ModProtocol.CONTROL, ModProtocol.clip(id, size, from, part));
    }

    void sendVoice(Player player, long id, int size, int from, byte[] part) {
        if (isReady(player)) send(player, ModProtocol.CONTROL, ModProtocol.voice(id, size, from, part));
    }

    void showTyping(Player player, long chat, UUID who, String name, int what) {
        if (isReady(player)) send(player, ModProtocol.CONTROL, ModProtocol.typing(chat, who, name, what));
    }

    void sendChests(Player player, byte[] chests) {
        if (isReady(player)) send(player, ModProtocol.CONTROL, chests);
    }

    // --- Music ---

    void showMusic(Player player, long track, boolean playing, int millis, int seconds, String title) {
        if (isReady(player)) send(player, ModProtocol.CONTROL, ModProtocol.music(track, playing, millis, seconds, title));
    }

    void showUpload(Player player, int id, int received) {
        if (isReady(player)) send(player, ModProtocol.CONTROL, ModProtocol.upload(id, received));
    }

    /** People do not tap more than ten times a second for long. */
    private static boolean isTooFast(Client client) {
        long now = System.nanoTime();
        client.taps = Math.min(MAX_TAPS, client.taps + (now - client.tappedAt) / 1e8);
        client.tappedAt = now;
        if (client.taps < 1) return true;
        client.taps--;
        return false;
    }

    // --- Calls ---

    /** Tells the mod about the call, if anything has changed since the last time. */
    void showCall(Player player, int id, boolean send, boolean video, boolean muted, int camera, String title, java.util.List<ModProtocol.Peer> peers, int seconds) {
        Client client = clients.get(player.getUniqueId());
        if (client == null) return;
        ModProtocol.Call call = new ModProtocol.Call(id, send, video, width, height, fps, kbps, muted, camera, title, peers);
        if (call.equals(client.call)) return;
        if (client.call == null || client.call.id() != id) {
            client.lastNumber = 0;
            client.viewer.start(kbps);
        }
        client.call = call;
        send(player, ModProtocol.CONTROL, ModProtocol.call(call, seconds));
    }

    void endCall(Player player) {
        Client client = clients.get(player.getUniqueId());
        if (client == null || client.call == null) return;
        client.call = null;
        send(player, ModProtocol.CONTROL, ModProtocol.callEnd());
    }

    /** The client names its channels after it joins, and only then it can be answered. */
    void tick() {
        if (++ticks % 20 == 0) watch.tick(System.currentTimeMillis());
        if (waiting.isEmpty()) return;
        for (Iterator<UUID> all = waiting.iterator(); all.hasNext(); ) {
            UUID id = all.next();
            Client client = clients.get(id);
            Player player = plugin.getServer().getPlayer(id);
            if (player == null || !player.getListeningPluginChannels().contains(ModProtocol.CONTROL)) continue;
            all.remove();
            client.answered = true;
            send(player, ModProtocol.CONTROL, ModProtocol.hello(client.accepted, plugin.getPluginMeta().getVersion()));
        }
    }

    // --- Messages ---

    @Override
    public void onPluginMessageReceived(String channel, Player player, byte[] data) {
        if (!plugin.getServer().isPrimaryThread()) {
            plugin.getServer().getScheduler().runTask(plugin, () -> receive(player, data));
            return;
        }
        long from = System.nanoTime();
        receive(player, data);
        stats.add(PhoneStats.MESSAGE, from);
    }

    private void receive(Player player, byte[] data) {
        if (!enabled || !player.isOnline()) return;
        Client client = clients.get(player.getUniqueId());
        ModProtocol.Message message = ModProtocol.read(data);
        if (client == null) {
            if (message instanceof ModProtocol.Hello hello) greet(player, hello);
        } else if (message instanceof ModProtocol.Frame frame) {
            onFrame(player, client, frame);
        } else if (message instanceof ModProtocol.Ack ack) {
            onAck(client, ack);
        } else if (message instanceof ModProtocol.ScreenPicture picture) {
            onPicture(player, client, picture);
        } else if (message instanceof ModProtocol.ScreenAck ack) {
            watch.answered(player.getUniqueId(), ack.owner(), ack.number(), System.currentTimeMillis());
        } else if (message instanceof ModProtocol.UploadPart part) {
            // Many in a row; only those that continue an allowed file are taken
            if (isReady(player)) taps.uploadPart(player, part);
        } else if (message instanceof ModProtocol.ClipWant want) {
            // Answers to parts are many, only a new video costs something
            if (!isReady(player) || want.clip() != client.clip && isTooFast(client)) return;
            client.clip = want.clip();
            taps.clipWant(player, want.clip(), want.received());
        } else if (message instanceof ModProtocol.VoiceWant want) {
            if (!isReady(player) || want.voice() != client.voice && isTooFast(client)) return;
            client.voice = want.voice();
            taps.voiceWant(player, want.voice(), want.received());
        } else if (isReady(player) && !isTooFast(client)) {
            switch (message) {
                case ModProtocol.Look look -> onLook(player, look.owner());
                case ModProtocol.Open open -> taps.open(player);
                case ModProtocol.Close close -> taps.close(player);
                case ModProtocol.Click click when click.path() != null && click.path().length() <= 200 -> taps.click(player, click.path(), click.input());
                case ModProtocol.Photo photo when ModProtocol.isJpeg(photo.jpeg(), PHOTO_WIDTH, PHOTO_HEIGHT) -> taps.photo(player, photo.jpeg());
                case ModProtocol.UploadBegin upload -> taps.upload(player, upload);
                case ModProtocol.UploadCancel cancel -> taps.uploadCancel(player);
                case ModProtocol.Types types -> taps.types(player, types.what(), types.chat());
                case ModProtocol.ChestLink link -> taps.chestLink(player, link.link(), link.place());
                case ModProtocol.ChestsWant want -> taps.chestsWant(player, want.places());
                case ModProtocol.ChatKey own -> taps.chatKey(player, own.key(), own.replace());
                case null, default -> { }
            }
        }
    }

    private void greet(Player player, ModProtocol.Hello hello) {
        Client client = new Client();
        client.accepted = hello.version() == ModProtocol.VERSION;
        clients.put(player.getUniqueId(), client);
        waiting.add(player.getUniqueId());
        plugin.getLogger().info(player.getName() + " has the phone mod, protocol " + hello.version()
            + (client.accepted ? "" : " (this plugin needs " + ModProtocol.VERSION + ", so the phone does not work)"));
    }

    private void onFrame(Player sender, Client client, ModProtocol.Frame frame) {
        ModProtocol.Call call = client.call;
        if (call == null || call.id() != frame.call() || !call.send()) return;
        if (frame.number() <= client.lastNumber || !client.video.take(frame.jpeg().length, fps, kbps)) return;
        if (!ModProtocol.isJpeg(frame.jpeg(), call.width(), call.height())) return;
        client.lastNumber = frame.number();

        Iterable<Player> viewers = calls.viewers(sender, frame.call());
        int kbps = call.kbps();
        byte[] message = null;
        for (Player viewer : viewers == null ? java.util.List.<Player>of() : viewers) {
            Client to = clients.get(viewer.getUniqueId());
            if (to == null || to.call == null) continue;
            boolean fits = to.viewer.send(frame.number(), System.currentTimeMillis());
            kbps = Math.min(kbps, to.viewer.kbps());
            if (!fits) continue;
            if (message == null) message = ModProtocol.frame(frame, sender.getUniqueId());
            send(viewer, ModProtocol.VIDEO, message);
        }
        send(sender, ModProtocol.VIDEO, ModProtocol.ack(frame.call(), frame.number(), kbps));
    }

    private void onAck(Client client, ModProtocol.Ack ack) {
        if (client.call != null && client.call.id() == ack.call()) client.viewer.answered(ack.number(), System.currentTimeMillis());
    }

    // --- The screens of others ---

    private void onLook(Player viewer, UUID id) {
        Player owner = id == null ? null : plugin.getServer().getPlayer(id);
        if (id == null) watch.look(viewer.getUniqueId(), null, System.currentTimeMillis());
        // Whoever may not look any more is forgotten a little later
        else if (owner != null && screens && isReady(owner) && canLook(viewer, owner) && taps.isShown(owner)) watch.look(viewer.getUniqueId(), id, System.currentTimeMillis());
    }

    private static boolean canLook(Player viewer, Player owner) {
        if (viewer == owner || viewer.getWorld() != owner.getWorld() || !viewer.canSee(owner)) return false;
        // The mod of the owner learns that somebody looks: someone in GodVanish must not be noticed this way
        if (!owner.canSee(viewer)) return false;
        Vector way = owner.getEyeLocation().toVector().subtract(viewer.getEyeLocation().toVector());
        double distance = way.length();
        // Side by side the phone is not where the face is
        return (distance < 2 || distance <= LOOK_DISTANCE && way.dot(viewer.getEyeLocation().getDirection()) / distance >= LOOK_ASIDE) && viewer.hasLineOfSight(owner);
    }

    private void onPicture(Player owner, Client client, ModProtocol.ScreenPicture picture) {
        UUID id = owner.getUniqueId();
        if (!watch.isNew(id, picture.number())) return;
        // Zero tells the mod that this one was not taken: it sends another a little later, even if nothing changes on the screen
        int kbps = 0;
        // An empty one takes the picture away: that is always allowed, but once
        boolean empty = picture.jpeg().length == 0;
        boolean fits = empty ? !watch.isEmpty(id) : client.screen.take(picture.jpeg().length, screenFps, screenKbps) && taps.isShown(owner)
            && ModProtocol.isJpeg(picture.jpeg(), ModProtocol.SCREEN_WIDTH, ModProtocol.SCREEN_HEIGHT);
        if (fits) {
            kbps = watch.picture(id, picture.number(), ModProtocol.screenPicture(id, picture), System.currentTimeMillis());
        }
        send(owner, ModProtocol.VIDEO, ModProtocol.screenAck(picture.number(), kbps));
    }

    private void send(Player player, String channel, byte[] message) {
        // While the server stops, the plugin is off already, and then this would throw
        if (plugin.isEnabled()) player.sendPluginMessage(plugin, channel, message);
    }
}
