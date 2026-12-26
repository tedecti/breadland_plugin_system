package me.tedecti.phone;

import me.tedecti.BreadlandPlugin;
import me.tedecti.roles.RoleChangeEvent;
import org.bukkit.block.Block;
import org.bukkit.block.Crafter;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.CrafterCraftEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.PrepareItemCraftEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.server.MapInitializeEvent;
import org.bukkit.inventory.ItemStack;

public class PhoneListener implements Listener {
    private final BreadlandPlugin plugin;
    private final PhoneManager phones;

    public PhoneListener(BreadlandPlugin plugin, PhoneManager phones) {
        this.plugin = plugin;
        this.phones = phones;
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onInteract(PlayerInteractEvent event) {
        if (!event.getAction().isRightClick() || !phones.getItem().isPhone(event.getItem())) return;

        Player player = event.getPlayer();
        Block block = event.getClickedBlock();
        // Сундуки, двери и т.п. открываются как обычно
        if (block != null && block.getType().isInteractable() && !player.isSneaking()) return;

        event.setUseItemInHand(Event.Result.DENY);
        event.setUseInteractedBlock(Event.Result.DENY);
        phones.open(player);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onSwapHands(PlayerSwapHandItemsEvent event) {
        Player player = event.getPlayer();
        if (phones.getCalls().isTalking(player) && phones.getItem().isHolding(player)) {
            // В разговоре F переворачивает камеру, а с Shift открывает меню звонка
            event.setCancelled(true);
            if (player.isSneaking()) phones.open(player);
            else phones.getCalls().switchCamera(player);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onSlotChange(PlayerItemHeldEvent event) {
        phones.onSlotChange(event.getPlayer());
    }

    @EventHandler
    public void onMapInitialize(MapInitializeEvent event) {
        phones.getPrinter().restore(event.getMap());
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        phones.onJoin(event.getPlayer());
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        phones.onQuit(event.getPlayer());
    }

    @EventHandler
    public void onRoleChange(RoleChangeEvent event) {
        phones.getMusic().onRoleChange(event.getPlayer());
        phones.getClips().onRoleChange(event.getPlayer());
    }

    @EventHandler
    public void onDeath(PlayerDeathEvent event) {
        phones.putAway(event.getEntity());
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        phones.putAway(event.getPlayer());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInventoryOpen(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player player) phones.putAway(player);
    }

    @EventHandler
    public void onPrepareCraft(PrepareItemCraftEvent event) {
        // Телефон сделан из часов и не должен уходить в рецепты
        if (containsPhone(event.getInventory().getMatrix())) event.getInventory().setResult(null);
    }

    @EventHandler(ignoreCancelled = true)
    public void onCrafterCraft(CrafterCraftEvent event) {
        if (event.getBlock().getState() instanceof Crafter crafter && containsPhone(crafter.getInventory().getContents())) {
            event.setCancelled(true);
        }
    }

    private boolean containsPhone(ItemStack[] items) {
        for (ItemStack item : items) {
            if (phones.getItem().isPhone(item)) return true;
        }
        return false;
    }
}
