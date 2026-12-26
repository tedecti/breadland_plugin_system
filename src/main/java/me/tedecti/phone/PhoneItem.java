package me.tedecti.phone;

import io.papermc.paper.datacomponent.DataComponentTypes;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.components.CustomModelDataComponent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;

import java.util.List;
import java.util.function.Predicate;

/** The phone as an item. It only gives access: chats, settings and the rest belong to the player who holds it. */
public class PhoneItem {
    /** The third text of the model data: by it the client mod knows a phone. For others it is just a clock. */
    private static final String MARK = "breadland:phone";

    private final NamespacedKey phoneKey;
    private final PhoneSettings settings;
    private final Predicate<Player> hasUnread;

    public PhoneItem(Plugin plugin, PhoneSettings settings, Predicate<Player> hasUnread) {
        this.phoneKey = new NamespacedKey(plugin, "phone");
        this.settings = settings;
        this.hasUnread = hasUnread;
    }

    public ItemStack create(Player owner) {
        ItemStack item = new ItemStack(Material.CLOCK);
        ItemMeta meta = item.getItemMeta();
        meta.itemName(Component.text("Телефон"));
        meta.lore(List.of(Component.text("ПКМ — открыть", NamedTextColor.GRAY).decoration(TextDecoration.ITALIC, false)));
        meta.setMaxStackSize(1);
        meta.getPersistentDataContainer().set(phoneKey, PersistentDataType.BYTE, (byte) 1);
        applyLook(meta, owner);
        item.setItemMeta(meta);
        return item;
    }

    public boolean isPhone(ItemStack item) {
        return item != null && item.getType() == Material.CLOCK && item.hasItemMeta()
            && item.getItemMeta().getPersistentDataContainer().has(phoneKey, PersistentDataType.BYTE);
    }

    public boolean isHolding(Player player) {
        PlayerInventory inventory = player.getInventory();
        return isPhone(inventory.getItemInMainHand()) || isPhone(inventory.getItemInOffHand());
    }

    public boolean isCarrying(Player player) {
        for (ItemStack item : player.getInventory().getContents()) {
            if (isPhone(item)) return true;
        }
        return false;
    }

    /** Makes the phones the player carries look the way the player has set them up, with or without the unread badge. */
    public void refresh(Player player) {
        PlayerInventory inventory = player.getInventory();
        ItemStack[] items = inventory.getContents();
        for (int slot = 0; slot < items.length; slot++) {
            if (isPhone(items[slot]) && updateLook(items[slot], player)) inventory.setItem(slot, items[slot]);
        }
    }

    private boolean updateLook(ItemStack item, Player player) {
        boolean changed = updateMeta(item, player);
        // Phones from the time when the server drew calls on a map
        if (!item.hasData(DataComponentTypes.MAP_ID)) return changed;
        item.unsetData(DataComponentTypes.MAP_ID);
        return true;
    }

    private boolean updateMeta(ItemStack item, Player player) {
        ItemMeta meta = item.getItemMeta();
        CustomModelDataComponent data = meta.getCustomModelDataComponent();
        if (!meta.hasItemModel() && data.getStrings().equals(look(player)) && data.getFlags().equals(badge(player))) return false;
        applyLook(meta, player);
        item.setItemMeta(meta);
        return true;
    }

    private void applyLook(ItemMeta meta, Player player) {
        // Phones from the time of the resource pack had a model that is now only in the mod
        meta.setItemModel(null);
        CustomModelDataComponent data = meta.getCustomModelDataComponent();
        data.setStrings(look(player));
        data.setFlags(badge(player));
        meta.setCustomModelDataComponent(data);
    }

    private List<Boolean> badge(Player player) {
        return List.of(hasUnread.test(player));
    }

    /** The order matters: the item model reads the case from index 0 and the wallpaper from index 1. */
    private List<String> look(Player player) {
        return List.of(settings.getCase(player), settings.getWallpaper(player), MARK);
    }
}
