package me.tedecti.phone.voice;

import de.maxhenkel.voicechat.api.BukkitVoicechatService;
import de.maxhenkel.voicechat.api.Position;
import de.maxhenkel.voicechat.api.ServerPlayer;
import de.maxhenkel.voicechat.api.VoicechatConnection;
import de.maxhenkel.voicechat.api.VoicechatPlugin;
import de.maxhenkel.voicechat.api.VoicechatServerApi;
import de.maxhenkel.voicechat.api.audiochannel.EntityAudioChannel;
import de.maxhenkel.voicechat.api.audiochannel.StaticAudioChannel;
import de.maxhenkel.voicechat.api.events.EventRegistration;
import de.maxhenkel.voicechat.api.events.MicrophonePacketEvent;
import de.maxhenkel.voicechat.api.events.VoicechatServerStartedEvent;
import de.maxhenkel.voicechat.api.opus.OpusDecoder;
import de.maxhenkel.voicechat.api.opus.OpusEncoder;
import de.maxhenkel.voicechat.api.opus.OpusEncoderMode;
import org.bukkit.Server;
import org.bukkit.entity.Player;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Voice through Simple Voice Chat: what one caller says is also played to the others, wherever they are.
 * People standing nearby hear the caller as usual. Music comes from the player it belongs to. Only created when the voicechat plugin is on the server.
 */
public class VoiceChatBridge implements VoicechatPlugin, CallVoice, MusicSpeaker {
    /** In the volume settings of the voice chat: everybody can make music quieter or turn it off for themselves. */
    private static final String MUSIC = "b_music";

    private record Pair(UUID speaker, UUID listener) {}

    private volatile VoicechatServerApi api;
    private volatile Map<UUID, Set<UUID>> listeners = Map.of();
    private final Map<Pair, StaticAudioChannel> channels = new ConcurrentHashMap<>();

    /** @return null if the voicechat plugin is there but does not offer its service */
    public static VoiceChatBridge register(Server server) {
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
        registration.registerEvent(VoicechatServerStartedEvent.class, event -> {
            VoicechatServerApi server = event.getVoicechat();
            server.registerVolumeCategory(server.volumeCategoryBuilder().setId(MUSIC).setName("Б.Музыка").setDescription("Музыка из телефонов игроков").build());
            api = server;
        });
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

    // --- Music ---

    private record Channel(VoicechatServerApi server, EntityAudioChannel channel) implements Source {
        @Override
        public void send(byte[] packet) {
            channel.send(packet);
        }

        @Override
        public void flush() {
            channel.flush();
        }

        @Override
        public void follow(Player player, Set<UUID> hiddenFrom) {
            channel.updateEntity(server.fromEntity(player));
            channel.setFilter(listener -> !hiddenFrom.contains(listener.getUuid()));
        }
    }

    private record Packer(OpusEncoder encoder) implements Encoder {
        @Override
        public byte[] encode(short[] samples) {
            return encoder.encode(samples);
        }

        @Override
        public void close() {
            encoder.close();
        }
    }

    private record Repacker(OpusDecoder decoder, OpusEncoder encoder) implements Quieter {
        @Override
        public byte[] apply(byte[] packet, float gain) {
            short[] samples = decoder.decode(packet);
            for (int i = 0; i < samples.length; i++) samples[i] = (short) Math.round(samples[i] * gain);
            return encoder.encode(samples);
        }

        @Override
        public void close() {
            decoder.close();
            encoder.close();
        }
    }

    @Override
    public boolean isReady() {
        return api != null;
    }

    @Override
    public Encoder createEncoder() {
        VoicechatServerApi server = api;
        OpusEncoder encoder = server == null ? null : server.createEncoder(OpusEncoderMode.AUDIO);
        return encoder == null ? null : new Packer(encoder);
    }

    @Override
    public Quieter createQuieter() {
        VoicechatServerApi server = api;
        if (server == null) return null;
        OpusEncoder encoder = server.createEncoder(OpusEncoderMode.AUDIO);
        if (encoder == null) return null;
        OpusDecoder decoder = server.createDecoder();
        if (decoder != null) return new Repacker(decoder, encoder);
        encoder.close();
        return null;
    }

    @Override
    public Source createSource(Player player, float distance) {
        VoicechatServerApi server = api;
        EntityAudioChannel channel = server == null ? null : server.createEntityAudioChannel(UUID.randomUUID(), server.fromEntity(player));
        if (channel == null) return null;
        channel.setCategory(MUSIC);
        channel.setDistance(distance);
        return new Channel(server, channel);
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
