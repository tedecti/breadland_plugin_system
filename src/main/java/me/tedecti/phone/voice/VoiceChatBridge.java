package me.tedecti.phone.voice;

import de.maxhenkel.voicechat.api.BukkitVoicechatService;
import de.maxhenkel.voicechat.api.Position;
import de.maxhenkel.voicechat.api.ServerPlayer;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.audiochannel.StaticAudioChannel;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartedEvent;
import org.bukkit.Server;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Voice through Simple Voice Chat: what one caller says is also played to the others, wherever they are.
 * People standing nearby hear the caller as usual. Only created when the voicechat plugin is on the server.
 */
public class VoiceChatBridge implements VoicechatPlugin, CallVoice {
    private record Pair(UUID speaker, UUID listener) {}

    private volatile VoicechatServerApi api;
    private volatile Map<UUID, Set<UUID>> listeners = Map.of();
    private final Map<Pair, StaticAudioChannel> channels = new ConcurrentHashMap<>();

    /** @return null if the voicechat plugin is there but does not offer its service */
    public static CallVoice register(Server server) {
        BukkitVoicechatService service = server.getServicesManager().load(BukkitVoicechatService.class);
        if (service == null) return null;
        VoiceChatBridge bridge = new VoiceChatBridge();
        service.registerPlugin(bridge);
        return bridge;
    }

    @Override
    public String getPluginId() {
        return "breadland_phone";
    }

    @Override
    public void registerEvents(EventRegistration registration) {
        registration.registerEvent(VoicechatServerStartedEvent.class, event -> api = event.getVoicechat());
        registration.registerEvent(MicrophonePacketEvent.class, this::onMicrophone);
    }

    @Override
    public void setListeners(Map<UUID, Set<UUID>> listeners) {
        this.listeners = Map.copyOf(listeners);
        channels.keySet().removeIf(pair -> !listeners.getOrDefault(pair.speaker(), Set.of()).contains(pair.listener()));
    }

    @Override
    public boolean isConnected(UUID player) {
        VoicechatServerApi server = api;
        VoicechatConnection connection = server == null ? null : server.getConnectionOf(player);
        return connection != null && connection.isConnected() && !connection.isDisabled();
    }

    /** Comes from the voice chat's own thread about fifty times a second for everyone who is speaking. */
    private void onMicrophone(MicrophonePacketEvent event) {
        VoicechatConnection speaker = event.getSenderConnection();
        if (speaker == null) return;
        UUID id = speaker.getPlayer().getUuid();
        Set<UUID> targets = listeners.get(id);
        if (targets == null) return;

        VoicechatServerApi server = event.getVoicechat();
        for (UUID target : targets) {
            VoicechatConnection listener = server.getConnectionOf(target);
            // Those who stand close hear the real voice already
            if (listener == null || !listener.isConnected() || isNear(server, speaker.getPlayer(), listener.getPlayer())) continue;
            StaticAudioChannel channel = channels.computeIfAbsent(new Pair(id, target),
                pair -> server.createStaticAudioChannel(UUID.randomUUID(), listener.getPlayer().getServerLevel(), listener));
            if (channel != null) channel.send(event.getPacket());
        }
    }

    private static boolean isNear(VoicechatServerApi server, ServerPlayer a, ServerPlayer b) {
        if (!a.getServerLevel().getServerLevel().equals(b.getServerLevel().getServerLevel())) return false;
        Position from = a.getPosition(), to = b.getPosition();
        double x = from.getX() - to.getX(), y = from.getY() - to.getY(), z = from.getZ() - to.getZ();
        double distance = server.getVoiceChatDistance();
        return x * x + y * y + z * z < distance * distance;
    }
}
