package me.tedecti.phone;

import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.util.LinkedHashMap;
import java.util.Map;

/** The look a player has chosen. Kept in the player's own data, so it survives losing the phone. */
public class PhoneSettings {
    public static final Map<String, String> WALLPAPERS = ordered("sunset", "Закат", "ocean", "Океан", "aurora", "Сияние", "nether", "Незер");
    public static final Map<String, String> CASES = ordered("black", "Чёрный", "purple", "Фиолетовый", "red", "Красный", "blue", "Синий", "gold", "Золотой");

    private final NamespacedKey wallpaperKey;
    private final NamespacedKey caseKey;
    private final NamespacedKey quietKey;
    private final NamespacedKey ringtoneKey;
    private final NamespacedKey soundKey;
    private final NamespacedKey musicVolumeKey;

    public PhoneSettings(Plugin plugin) {
        this.wallpaperKey = new NamespacedKey(plugin, "phone_wallpaper");
        this.caseKey = new NamespacedKey(plugin, "phone_case");
        this.quietKey = new NamespacedKey(plugin, "phone_quiet");
        this.ringtoneKey = new NamespacedKey(plugin, "phone_ringtone");
        this.soundKey = new NamespacedKey(plugin, "phone_sound");
        this.musicVolumeKey = new NamespacedKey(plugin, "phone_music_volume");
    }

    public String getWallpaper(Player player) {
        return get(player, wallpaperKey, WALLPAPERS);
    }

    public String getCase(Player player) {
        return get(player, caseKey, CASES);
    }

    public boolean setWallpaper(Player player, String id) {
        return set(player, wallpaperKey, WALLPAPERS, id);
    }

    public boolean setCase(Player player, String id) {
        return set(player, caseKey, CASES, id);
    }

    public String getRingtone(Player player) {
        return get(player, ringtoneKey, PhoneSounds.RINGTONES);
    }

    public boolean setRingtone(Player player, String id) {
        return set(player, ringtoneKey, PhoneSounds.RINGTONES, id);
    }

    /** What is heard with a message. */
    public String getSound(Player player) {
        return get(player, soundKey, PhoneSounds.SOUNDS);
    }

    public boolean setSound(Player player, String id) {
        return set(player, soundKey, PhoneSounds.SOUNDS, id);
    }

    /** How loud B.Music plays from this player for everyone, in percent. */
    public int getMusicVolume(Player player) {
        return Math.clamp(player.getPersistentDataContainer().getOrDefault(musicVolumeKey, PersistentDataType.INTEGER, 100), 0, 100);
    }

    public void setMusicVolume(Player player, int percent) {
        player.getPersistentDataContainer().set(musicVolumeKey, PersistentDataType.INTEGER, Math.clamp(percent, 0, 100));
    }

    /** "Do not disturb": messages come without a sound and a notification. */
    public boolean isQuiet(Player player) {
        return player.getPersistentDataContainer().has(quietKey, PersistentDataType.BYTE);
    }

    public void toggleQuiet(Player player) {
        if (isQuiet(player)) player.getPersistentDataContainer().remove(quietKey);
        else player.getPersistentDataContainer().set(quietKey, PersistentDataType.BYTE, (byte) 1);
    }

    private static String get(Player player, NamespacedKey key, Map<String, String> allowed) {
        String value = player.getPersistentDataContainer().get(key, PersistentDataType.STRING);
        return value != null && allowed.containsKey(value) ? value : allowed.keySet().iterator().next();
    }

    private static boolean set(Player player, NamespacedKey key, Map<String, String> allowed, String value) {
        if (!allowed.containsKey(value)) return false;
        player.getPersistentDataContainer().set(key, PersistentDataType.STRING, value);
        return true;
    }

    static Map<String, String> ordered(String... pairs) {
        Map<String, String> result = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            result.put(pairs[i], pairs[i + 1]);
        }
        return result;
    }
}
