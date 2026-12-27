package me.tedecti.phone;

import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.sound.SoundStop;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.Map;

/**
 * Ringtones and sounds of messages. They are played with the sounds of the game or of the mod, so nobody has to download anything.
 *
 * <p>A melody is written in ticks: "0:14 4:18" is the 14th note at once and the 18th after four ticks. Notes are those of a
 * note block, from 0 to 24.</p>
 */
final class PhoneSounds {
    /** From the id to the title, the first one is the usual one. */
    static final Map<String, String> RINGTONES = PhoneSettings.ordered("classic", "Классика", "marimba", "Маримба", "retro", "Ретро", "arcade", "Аркада",
        "harp", "Арфа", "bells", "Колокола", "horn", "Горн", "silent", "Без звука");
    static final Map<String, String> SOUNDS = PhoneSettings.ordered("bell", "Колокольчик", "ding", "Динь", "drop", "Капля", "coin", "Монетка", "chirp", "Щебет",
        "knock", "Стук", "villager", "Житель", "litvin", "Литвин", "silent", "Без звука");
    static final String SILENT = "silent";

    /** @param melody for each second of ringing, over and over */
    private record Tone(String sound, float volume, List<String> melody) {}

    private static final Map<String, Tone> TONES = Map.ofEntries(
        // Ringtones
        Map.entry("classic", new Tone("block.note_block.chime", 0.8f, List.of("0:9", "0:13"))),
        Map.entry("marimba", new Tone("block.note_block.xylophone", 0.9f, List.of("0:10 3:14 6:17 9:22 14:17", "0:12 3:15 6:19 9:24 14:19"))),
        Map.entry("retro", new Tone("block.note_block.bit", 0.4f, List.of("0:18 2:22 4:18 6:22 8:18 10:22", ""))),
        Map.entry("arcade", new Tone("block.note_block.bit", 0.4f, List.of("0:6 3:10 6:13 9:18 12:13 15:18", "0:8 3:12 6:15 9:20 12:15 15:20"))),
        Map.entry("harp", new Tone("block.note_block.harp", 0.9f, List.of("0:6 5:13 10:18 15:22", "0:4 5:11 10:16 15:20", "0:2 5:9 10:14 15:18", "0:4 5:11 10:13 15:16"))),
        Map.entry("bells", new Tone("block.note_block.bell", 0.6f, List.of("0:18 5:14 10:16 15:9", "0:9 5:16 10:18 15:14"))),
        Map.entry("horn", new Tone("block.note_block.didgeridoo", 0.9f, List.of("0:12 4:12 8:19", "0:17 6:12"))),
        // Messages
        Map.entry("bell", new Tone("block.note_block.bell", 0.6f, List.of("0:20"))),
        Map.entry("ding", new Tone("block.note_block.chime", 0.8f, List.of("0:14 3:21"))),
        Map.entry("drop", new Tone("block.note_block.flute", 0.7f, List.of("0:22 2:12"))),
        Map.entry("coin", new Tone("block.note_block.bit", 0.35f, List.of("0:17 2:22"))),
        Map.entry("chirp", new Tone("block.note_block.flute", 0.6f, List.of("0:20 2:24 4:20 6:24"))),
        Map.entry("knock", new Tone("block.note_block.basedrum", 0.9f, List.of("0:12 3:12 6:12"))),
        Map.entry("villager", new Tone("entity.villager.yes", 0.7f, List.of("0:12"))),
        // From the mod. One that is older knows no such sound and stays silent
        Map.entry("litvin", new Tone("breadland_phone:notification.litvin", 0.8f, List.of("0:12")))
    );

    private final Plugin plugin;

    PhoneSounds(Plugin plugin) {
        this.plugin = plugin;
    }

    /** @param second since the ringing began, for sounds of messages 0 */
    void play(Player player, String id, int second) {
        Tone tone = TONES.get(id);
        if (tone == null) return;
        String melody = tone.melody.get(Math.floorMod(second, tone.melody.size()));
        if (melody.isEmpty()) return;
        Key key = Key.key(tone.sound);
        // It is long: several messages in a row must not sound all at once
        if (!key.namespace().equals(Key.MINECRAFT_NAMESPACE)) player.stopSound(SoundStop.named(key));
        for (String each : melody.split(" ")) {
            int colon = each.indexOf(':'), delay = Integer.parseInt(each.substring(0, colon));
            Sound note = Sound.sound(key, Sound.Source.PLAYER, tone.volume, pitch(Integer.parseInt(each.substring(colon + 1))));
            if (delay == 0) player.playSound(note, Sound.Emitter.self());
            else plugin.getServer().getScheduler().runTaskLater(plugin, () -> {
                if (player.isOnline()) player.playSound(note, Sound.Emitter.self());
            }, delay);
        }
    }

    private static float pitch(int note) {
        return (float) Math.pow(2, (note - 12) / 12.0);
    }
}
