package me.tedecti.phone;

import me.tedecti.BreadlandPlugin;
import me.tedecti.phone.PhonePage.Button;
import me.tedecti.phone.PhonePage.ListPage;
import me.tedecti.phone.PhonePage.Row;
import me.tedecti.phone.voice.CallVoice;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Calls. While at least two people are talking, everyone walks, fights and builds as usual with the phone in the hand.
 * The picture is taken by the game of the other person and only passed on by the server.
 *
 * <p>Screens: incoming, calling, incall. Everything here runs in the main thread.</p>
 */
class PhoneCalls implements PhoneModLink.Calls {
    static final String INCOMING = "incoming";
    static final String CALLING = "calling";
    static final String IN_CALL = "incall";
    /** The same player is not called again sooner. */
    private static final long CALL_PAUSE = 5000;

    /** The order is known to the mod. */
    enum Camera { FRONT, BACK, OFF }

    private static final class Member {
        final Player player;
        final boolean caller;
        boolean joined;
        long joinedAt;
        Camera camera;
        /** What the camera comes back to after it was off. */
        Camera lastCamera = Camera.FRONT;
        boolean muted;
        /** From which slot the phone was moved to the other hand; -1 if it was not. */
        int movedFrom = -1;
        /** For the history: whether there was a talk, and with whom, if the other one has left first. */
        boolean talked;
        UUID peer;
        String peerName;

        Member(Player player, boolean caller, Camera camera) {
            this.camera = camera;
            this.player = player;
            this.caller = caller;
        }
    }

    private static final class Call {
        private static int lastId;

        final int id = ++lastId;
        final String title;
        /** 0 for a call of two. */
        final long chat;
        /** Started as a video call: the cameras are on from the beginning. */
        final boolean withVideo;
        final Map<UUID, Member> members = new LinkedHashMap<>();
        int seconds;
        /** Replaced as a whole when someone comes or goes. */
        List<Member> talking = List.of();

        Call(String title, long chat, boolean withVideo) {
            this.withVideo = withVideo;
            this.title = title;
            this.chat = chat;
        }

        Member newMember(Player player, boolean caller) {
            return new Member(player, caller, withVideo ? Camera.FRONT : Camera.OFF);
        }

        boolean isLive() {
            return talking.size() >= 2;
        }

        boolean isRinging() {
            return members.values().stream().anyMatch(member -> !member.joined);
        }
    }

    private final BreadlandPlugin plugin;
    private final PhoneManager phones;
    private final PhoneStore store;
    private final CallVoice voice;
    private final Map<UUID, Call> calls = new HashMap<>();
    private int maxMembers;
    private int ringSeconds;
    private boolean video;
    private int tick;

    PhoneCalls(BreadlandPlugin plugin, PhoneManager phones, PhoneStore store, CallVoice voice) {
        this.plugin = plugin;
        this.phones = phones;
        this.store = store;
        this.voice = voice;
    }

    void load(FileConfiguration config) {
        maxMembers = Math.clamp(config.getInt("calls.max-members"), 2, 5);
        ringSeconds = Math.max(5, config.getInt("calls.ring-seconds"));
        video = config.getBoolean("calls.video");
    }

    void shutdown() {
        for (UUID id : Set.copyOf(calls.keySet())) {
            Player player = plugin.getServer().getPlayer(id);
            if (player != null) leave(player);
        }
    }

    /** Whether the server allows cameras in calls. */
    boolean hasVideo() {
        return video;
    }

    // --- State ---

    boolean isInCall(Player player) {
        return calls.containsKey(player.getUniqueId());
    }

    private Member member(Player player) {
        Call call = calls.get(player.getUniqueId());
        return call == null ? null : call.members.get(player.getUniqueId());
    }

    boolean isTalking(Player player) {
        Member member = member(player);
        return member != null && member.joined && calls.get(player.getUniqueId()).isLive();
    }

    /** @return how a talk looks from the side, null if there is none */
    String activity(Player player) {
        return !isTalking(player) ? null : hasCamera(player) && member(player).camera != Camera.OFF ? PhoneActivity.VIDEO : PhoneActivity.CALL;
    }

    /** @return the screen an opened phone starts with, null if the usual one */
    String startScreen(Player player) {
        Member member = member(player);
        if (member == null) return null;
        return !member.joined ? INCOMING : calls.get(player.getUniqueId()).isLive() ? IN_CALL : CALLING;
    }

    static boolean handles(String screen) {
        return screen.equals(INCOMING) || screen.equals(CALLING) || screen.equals(IN_CALL);
    }

    // --- Players with the client mod ---

    private PhoneModLink mod() {
        return phones.getMod();
    }

    /** Whether this viewer gets the picture of the source. So far only between two. */
    private boolean streams(Call call, Member source, Member viewer) {
        return video && source != viewer && source.camera != Camera.OFF && call.talking.size() == 2 && call.chat == 0
            && mod().isReady(source.player) && mod().isReady(viewer.player);
    }

    private boolean streamsToSomeone(Call call, Member source) {
        return !source.player.isDead() && call.talking.stream()
            .anyMatch(viewer -> streams(call, source, viewer) && phones.getItem().isHolding(viewer.player));
    }

    /** @return who gets this frame, null if it is not from a talk that goes on */
    @Override
    public List<Player> viewers(Player sender, int callId) {
        Call call = calls.get(sender.getUniqueId());
        Member source = member(sender);
        if (!video || call == null || call.id != callId || !call.isLive() || !call.talking.contains(source)) return null;
        return call.talking.stream().filter(viewer -> streams(call, source, viewer) && phones.getItem().isHolding(viewer.player)).map(viewer -> viewer.player).toList();
    }

    /** What the mods of everyone in the call must know. Nothing is sent if nothing has changed. */
    private void tellMods(Call call) {
        for (Member member : call.talking) {
            if (!mod().isReady(member.player)) continue;
            List<ModProtocol.Peer> peers = new ArrayList<>();
            for (Member other : call.talking) {
                if (other != member) peers.add(new ModProtocol.Peer(other.player.getUniqueId(), other.player.getName(), streams(call, other, member), other.muted, other.camera.ordinal()));
            }
            String title = call.chat != 0 ? call.title : callerName(call, member.player);
            mod().showCall(member.player, call.id, streamsToSomeone(call, member), video && call.chat == 0, member.muted, member.camera.ordinal(), title, peers,
                (int) ((System.currentTimeMillis() - member.joinedAt) / 1000));
        }
    }

    // --- Starting ---

    void callPlayer(Player caller, UUID target, String name, boolean blocked, boolean withVideo) {
        if (isInCall(caller)) {
            phones.show(caller, startScreen(caller));
            return;
        }
        String back = "contact/" + target;
        if (!phones.getCooldowns().pass(caller.getUniqueId(), "call/" + target, CALL_PAUSE)) {
            phones.show(caller, back, PhoneSocial.Notice.of("Подождите немного"));
            return;
        }
        Player other = plugin.getServer().getPlayer(target);
        boolean reachable = !blocked && canRing(caller, other);
        if (!reachable || isInCall(other)) {
            log(caller.getUniqueId(), target, name, 0, PhoneStore.CallKind.UNANSWERED, 0);
            if (!blocked) log(target, caller.getUniqueId(), caller.getName(), 0, PhoneStore.CallKind.MISSED, 0);
            phones.show(caller, back, PhoneSocial.Notice.of(reachable ? "Абонент занят" : "Абонент недоступен"));
            return;
        }
        start(caller, List.of(other), name, 0, withVideo && video);
    }

    /** @param targets members of the group who have not blocked the caller and are not blocked by them */
    void callGroup(Player caller, long chat, String title, Collection<UUID> targets) {
        if (isInCall(caller)) {
            phones.show(caller, startScreen(caller));
            return;
        }
        for (Call call : calls.values()) {
            if (call.chat != chat) continue;
            // The group is talking already
            if (call.members.size() >= maxMembers) {
                phones.show(caller, "group/" + chat, PhoneSocial.Notice.of("В звонке нет мест"));
                return;
            }
            call.members.put(caller.getUniqueId(), call.newMember(caller, false));
            calls.put(caller.getUniqueId(), call);
            accept(caller);
            return;
        }

        if (!phones.getCooldowns().pass(caller.getUniqueId(), "callgroup/" + chat, CALL_PAUSE)) {
            phones.show(caller, "group/" + chat, PhoneSocial.Notice.of("Подождите немного"));
            return;
        }
        List<Player> found = new ArrayList<>();
        for (UUID target : targets) {
            Player other = plugin.getServer().getPlayer(target);
            if (canRing(caller, other) && !isInCall(other) && found.size() < maxMembers - 1) found.add(other);
            else if (!target.equals(caller.getUniqueId())) log(target, null, title, chat, PhoneStore.CallKind.MISSED, 0);
        }
        if (found.isEmpty()) phones.show(caller, "group/" + chat, PhoneSocial.Notice.of("Никто не доступен"));
        else start(caller, found, title, chat, false);
    }

    /** To the caller someone in GodVanish is simply not online. */
    private boolean canRing(Player caller, Player other) {
        return other != null && !other.equals(caller) && caller.canSee(other) && !other.isDead() && phones.canNotify(other);
    }

    private void start(Player caller, List<Player> others, String title, long chat, boolean withVideo) {
        Call call = new Call(title, chat, withVideo);
        Member self = call.newMember(caller, true);
        self.joined = true;
        self.joinedAt = System.currentTimeMillis();
        call.members.put(caller.getUniqueId(), self);
        calls.put(caller.getUniqueId(), call);
        for (Player other : others) {
            call.members.put(other.getUniqueId(), call.newMember(other, false));
            calls.put(other.getUniqueId(), call);
        }
        update(call);
        phones.show(caller, CALLING);
        for (Player other : others) ring(call, other);
    }

    private void ring(Call call, Player player) {
        String from = callerName(call, player);
        phones.ring(player, call.seconds);
        // Rings every second, so the card stays until the answer
        if (!INCOMING.equals(phones.getScreen(player))) {
            mod().notify(player, call.chat != 0 ? null : other(call, player), 2, from, (call.withVideo ? "Видеозвонок" : "Звонит вам") + " · откройте телефон", INCOMING);
        }
        // Whoever is using the phone is not interrupted
        if (!phones.isOpen(player)) phones.light(player, INCOMING);
    }

    private static UUID other(Call call, Player player) {
        return call.members.keySet().stream().filter(id -> !id.equals(player.getUniqueId())).findFirst().orElse(null);
    }

    private static String callerName(Call call, Player player) {
        if (call.chat != 0) return call.title;
        return call.members.values().stream().filter(member -> !member.player.equals(player)).map(member -> member.player.getName()).findFirst().orElse(call.title);
    }

    // --- Buttons ---

    /** @return false if it is not something this class does */
    boolean click(Player player, String action) {
        Member member = member(player);
        switch (action) {
            case "accept" -> accept(player);
            case "decline", "hangup" -> {
                // A call can be declined over another app, which stays open then
                String open = phones.getScreen(player);
                leave(player);
                if (open != null && handles(open)) phones.show(player, PhoneManager.HOME);
            }
            case "callcamera" -> {
                if (member == null || !hasCamera(player)) return true;
                if (member.camera == Camera.OFF) member.camera = member.lastCamera;
                else {
                    member.lastCamera = member.camera;
                    member.camera = Camera.OFF;
                }
                phones.getItem().refresh(player);
            }
            case "callflip" -> {
                if (member != null) switchCamera(player);
            }
            case "callchat" -> {
                Call call = calls.get(player.getUniqueId());
                if (call == null) return true;
                UUID other = other(call, player);
                if (call.chat != 0) phones.show(player, "chat/" + call.chat);
                else if (other != null) phones.click(player, "direct/" + other, null);
            }
            case "callmute" -> {
                if (member == null) return true;
                member.muted = !member.muted;
                update(calls.get(player.getUniqueId()));
                phones.show(player, IN_CALL);
            }
            default -> {
                return false;
            }
        }
        return true;
    }

    /** The F key while talking. */
    void switchCamera(Player player) {
        Member member = member(player);
        if (member == null || !hasCamera(player)) return;
        // Turning the phone over must not switch on a camera that was off
        if (member.camera != Camera.OFF) member.camera = member.camera == Camera.FRONT ? Camera.BACK : Camera.FRONT;
    }

    private boolean hasCamera(Player player) {
        Call call = calls.get(player.getUniqueId());
        return video && call != null && call.chat == 0;
    }

    private void accept(Player player) {
        Member member = member(player);
        if (member == null || member.joined) return;
        Call call = calls.get(player.getUniqueId());
        member.joined = true;
        member.joinedAt = System.currentTimeMillis();
        boolean wasLive = call.isLive();
        update(call);
        if (!call.isLive()) {
            phones.show(player, CALLING);
            return;
        }
        // For the first two the talk starts now, later ones join it
        if (wasLive) enter(member);
        else {
            for (Member each : call.talking) {
                each.joinedAt = member.joinedAt;
                enter(each);
            }
        }
    }

    /** From the screen of the call to a phone at hand with the live picture. */
    private void enter(Member member) {
        Player player = member.player;
        phones.putAway(player);
        PlayerInventory inventory = player.getInventory();
        // In the other hand the screen is always in sight and the main hand is free
        if (phones.getItem().isPhone(inventory.getItemInMainHand()) && inventory.getItemInOffHand().isEmpty()) {
            member.movedFrom = inventory.getHeldItemSlot();
            ItemStack phone = inventory.getItemInMainHand();
            inventory.setItemInMainHand(null);
            inventory.setItemInOffHand(phone);
        }
        phones.getItem().refresh(player);
        player.playSound(Sound.sound(Key.key("minecraft", "block.note_block.pling"), Sound.Source.PLAYER, 0.6f, 1.8f), Sound.Emitter.self());
        player.sendActionBar(Component.text((member.camera == Camera.OFF ? "" : "F — перевернуть камеру  ·  ") + "Shift+F — меню звонка", NamedTextColor.WHITE));
    }

    // --- Ending ---

    /** Hanging up, declining, leaving the server or losing the phone. */
    void leave(Player player) {
        Call call = calls.get(player.getUniqueId());
        if (call == null) return;
        remove(call, call.members.get(player.getUniqueId()));
        if (call.isLive()) {
            update(call);
        } else if (call.members.size() < 2 || !call.isRinging() || call.members.values().stream().noneMatch(member -> member.joined)) {
            end(call, player.equals(starter(call)) ? "" : "Звонок завершён");
        } else {
            // Someone is still being called: whoever is left waits, without a picture
            update(call);
        }
    }

    /** The player is not in the group any more: its talk is not for them. */
    void leaveGroup(UUID id, long chat) {
        Call call = calls.get(id);
        Player player = plugin.getServer().getPlayer(id);
        if (call == null || player == null || chat == 0 || call.chat != chat) return;
        String open = phones.getScreen(player);
        leave(player);
        if (open != null && handles(open)) phones.show(player, PhoneManager.HOME);
    }

    private static Player starter(Call call) {
        return call.members.values().stream().filter(member -> member.caller).map(member -> member.player).findFirst().orElse(null);
    }

    private void end(Call call, String notice) {
        for (Member member : List.copyOf(call.members.values())) {
            String open = phones.getScreen(member.player);
            boolean onCallScreen = open != null && handles(open);
            remove(call, member);
            if (onCallScreen) phones.show(member.player, PhoneManager.HOME);
            if (!notice.isEmpty()) member.player.sendActionBar(Component.text(notice, NamedTextColor.GRAY));
        }
        update(call);
    }

    /** Takes one member out and puts the phone back as it was. */
    private void remove(Call call, Member member) {
        UUID id = member.player.getUniqueId();
        boolean talked = member.joined && call.isLive();
        call.members.remove(id);
        calls.remove(id);
        call.talking = call.talking.stream().filter(each -> each != member).toList();
        mod().endCall(member.player);
        // An unanswered call may be shining on the screen
        if (!phones.isOpen(member.player)) phones.putAway(member.player);

        Member peer = call.chat != 0 ? null : call.members.values().stream().findFirst().orElse(null);
        UUID peerId = peer == null ? member.peer : peer.player.getUniqueId();
        String title = call.chat != 0 ? call.title : peer != null ? peer.player.getName() : member.peerName;
        if (peer != null) {
            peer.peer = id;
            peer.peerName = member.player.getName();
        }
        int seconds = talked || member.talked ? (int) ((System.currentTimeMillis() - member.joinedAt) / 1000) : 0;
        if (talked) for (Member each : call.members.values()) each.talked |= each.joined;
        PhoneStore.CallKind kind = talked || member.talked ? member.caller ? PhoneStore.CallKind.OUTGOING : PhoneStore.CallKind.INCOMING
            : member.caller ? PhoneStore.CallKind.UNANSWERED : PhoneStore.CallKind.MISSED;
        log(id, peerId, title == null ? call.title : title, call.chat, kind, seconds);

        PlayerInventory inventory = member.player.getInventory();
        ItemStack held = inventory.getItemInOffHand();
        if (member.movedFrom >= 0 && phones.getItem().isPhone(held)) {
            ItemStack there = inventory.getItem(member.movedFrom);
            if (there == null || there.isEmpty()) {
                inventory.setItemInOffHand(null);
                inventory.setItem(member.movedFrom, held);
            }
        }
        member.player.sendActionBar(Component.empty());
    }

    private void log(UUID owner, UUID peer, String title, long chat, PhoneStore.CallKind kind, int seconds) {
        store.run(db -> {
            db.addCall(owner, peer, title, chat, kind, seconds);
            return true;
        }, done -> { });
    }

    // --- Every tick ---

    void tick() {
        tick++;
        mod().tick();
        if (calls.isEmpty()) return;
        Set<Call> all = new HashSet<>(calls.values());
        for (Call call : all) {
            if (tick % 20 == 0) tickSecond(call);
            if (call.isLive()) tellMods(call);
            else call.members.values().forEach(member -> mod().endCall(member.player));
        }
    }

    private void tickSecond(Call call) {
        call.seconds++;
        for (Member member : List.copyOf(call.members.values())) {
            if (!member.player.isOnline() || !phones.getItem().isCarrying(member.player)) {
                leave(member.player);
                continue;
            }
            if (!call.members.containsKey(member.player.getUniqueId())) continue;
            if (!member.joined) {
                if (call.seconds < ringSeconds) ring(call, member.player);
                else {
                    remove(call, member);
                    if (INCOMING.equals(phones.getScreen(member.player))) phones.show(member.player, PhoneManager.HOME);
                }
            }
        }
        if (!call.members.isEmpty() && !call.isLive() && !call.isRinging()) end(call, "Нет ответа");
        else update(call);
    }

    static String clock(long seconds) {
        return String.format("%d:%02d", seconds / 60, seconds % 60);
    }

    // --- Voices ---

    /** After any change of who is in the call: who talks to whom. */
    private void update(Call call) {
        List<Member> talking = call.members.values().stream().filter(member -> member.joined).toList();
        if (!talking.equals(call.talking)) call.talking = talking;
        if (voice == null) return;
        Map<UUID, Set<UUID>> listeners = new HashMap<>();
        for (Call each : new HashSet<>(calls.values())) {
            if (!each.isLive()) continue;
            for (Member speaker : each.talking) {
                if (speaker.muted) continue;
                Set<UUID> others = new HashSet<>();
                for (Member other : each.talking) if (other != speaker) others.add(other.player.getUniqueId());
                listeners.put(speaker.player.getUniqueId(), others);
            }
        }
        voice.setListeners(listeners);
    }

    // --- Screens ---

    /** @return null if there is no such call any more */
    PhonePage page(Player player, String name) {
        Call call = calls.get(player.getUniqueId());
        Member self = member(player);
        if (call == null || !name.equals(startScreen(player))) return null;
        List<Row> rows = new ArrayList<>();
        for (Member member : call.members.values()) {
            if (member != self && (call.chat == 0 || !name.equals(INCOMING) || member.joined)) rows.add(row(call, member));
        }
        return switch (name) {
            case INCOMING -> new ListPage(call.chat != 0 ? call.title : "Звонок", PhoneManager.HOME, null, rows, call.withVideo ? "Входящий видеозвонок" : "Входящий звонок",
                List.of(new Button("Ответить", "accept", false), new Button("Отклонить", "decline", true)), null, null);
            case CALLING -> new ListPage(call.chat != 0 ? call.title : "Звонок", PhoneManager.HOME, null, rows, call.withVideo ? "Видеозвонок..." : "Вызов...",
                List.of(new Button("Отменить", "hangup", true)), null, null);
            default -> {
                String note = voice == null ? "На сервере нет голосового чата" : voice.isConnected(player.getUniqueId()) ? "" : "Нужен мод Simple Voice Chat";
                yield new ListPage(call.chat != 0 ? call.title : "Звонок", PhoneManager.HOME, null, rows, note, List.of(), null, null);
            }
        };
    }

    private Row row(Call call, Member member) {
        String state = !member.joined ? "вызов..." : !call.isLive() ? "ждёт ответа"
            : member.muted ? "микрофон выключен" : voice != null && !voice.isConnected(member.player.getUniqueId()) ? "без голоса" : "в разговоре";
        return new Row(member.player.getUniqueId(), member.player.getName(), state, "", 0, member.joined, null);
    }
}
