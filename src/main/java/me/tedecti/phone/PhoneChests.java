package me.tedecti.phone;

import io.papermc.paper.datacomponent.DataComponentTypes;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.Container;
import org.bukkit.block.DoubleChest;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.loot.Lootable;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.RayTraceResult;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Chests with the materials for the schematics app. A chest can be read from afar only by those who have stood in front of it: who
 * they are is kept in the chest itself, so a broken chest forgets them, and another one in its place tells them nothing.
 * Main thread only. Chunks are never loaded for this.
 */
final class PhoneChests {
    /** In blocks from the eyes. The mod is stricter: the road takes time. */
    private static final double REACH = 7;
    /** Whoever linked the chest first is forgotten when there are more. */
    private static final int MOST_READERS = 64;
    private static final long PAUSE = 900;
    private static final int LARGEST = 1_000_000;

    private final NamespacedKey key;
    private final Map<UUID, byte[]> sent = new HashMap<>();
    private final Map<UUID, Long> readAt = new HashMap<>();

    PhoneChests(Plugin plugin) {
        key = new NamespacedKey(plugin, "phone_chest_readers");
    }

    void onQuit(UUID player) {
        sent.remove(player);
        readAt.remove(player);
    }

    /** @return the answer for the mod */
    byte[] link(Player player, ModProtocol.ChestPlace place) {
        World world = player.getWorld();
        if (!world.getKey().toString().equals(place.world())) return ModProtocol.chestAnswer(ModProtocol.LINK_TOO_FAR, place);
        Location middle = new Location(world, place.x() + 0.5, place.y() + 0.5, place.z() + 0.5);
        if (player.getEyeLocation().distanceSquared(middle) > REACH * REACH) return ModProtocol.chestAnswer(ModProtocol.LINK_TOO_FAR, place);
        Block block = world.getBlockAt(place.x(), place.y(), place.z());
        if (!(block.getState() instanceof Container container)) return ModProtocol.chestAnswer(ModProtocol.LINK_NOT_CHEST, place);
        if (!sees(player, block, middle)) return ModProtocol.chestAnswer(ModProtocol.LINK_TOO_FAR, place);
        // Nobody has opened a chest with a loot table yet: what is in it is a surprise
        if (container.isLocked() || container instanceof Lootable loot && loot.hasLootTable()) return ModProtocol.chestAnswer(ModProtocol.LINK_LOCKED, place);

        Block main = main(container);
        if (!main.equals(block)) {
            if (!(main.getState() instanceof Container left) || left.isLocked()) return ModProtocol.chestAnswer(ModProtocol.LINK_LOCKED, place);
            container = left;
        }
        List<Long> readers = readers(container);
        UUID id = player.getUniqueId();
        if (!contains(readers, id)) {
            readers.add(id.getMostSignificantBits());
            readers.add(id.getLeastSignificantBits());
            while (readers.size() > MOST_READERS * 2) readers.subList(0, 2).clear();
            keep(container, readers);
        }
        return ModProtocol.chestAnswer(ModProtocol.LINK_DONE, new ModProtocol.ChestPlace(place.world(), main.getX(), main.getY(), main.getZ()));
    }

    void unlink(Player player, ModProtocol.ChestPlace place) {
        if (!(find(place) instanceof Container container)) return;
        List<Long> readers = readers(container);
        UUID id = player.getUniqueId();
        for (int i = 0; i + 1 < readers.size(); i += 2) {
            if (readers.get(i) != id.getMostSignificantBits() || readers.get(i + 1) != id.getLeastSignificantBits()) continue;
            readers.subList(i, i + 2).clear();
            keep(container, readers);
            return;
        }
    }

    /** @return null if it is too soon, or if nothing has changed since the last time */
    byte[] read(Player player, List<ModProtocol.ChestPlace> places) {
        UUID id = player.getUniqueId();
        long now = System.currentTimeMillis();
        if (now - readAt.getOrDefault(id, 0L) < PAUSE) return null;
        readAt.put(id, now);
        List<ModProtocol.Chest> chests = new ArrayList<>();
        // Two chests may have become one after they were linked
        Set<Block> counted = new HashSet<>();
        for (ModProtocol.ChestPlace place : places) chests.add(read(id, place, counted));
        byte[] answer = ModProtocol.chests(chests);
        // Only chests full of boxes with everything in the game would be that large
        if (answer.length > LARGEST) return null;
        return Arrays.equals(sent.put(id, answer), answer) ? null : answer;
    }

    private ModProtocol.Chest read(UUID player, ModProtocol.ChestPlace place, Set<Block> counted) {
        World world = world(place);
        if (world == null || !world.isChunkLoaded(place.x() >> 4, place.z() >> 4)) return new ModProtocol.Chest(place, ModProtocol.CHEST_FAR, Map.of());
        if (!(world.getBlockAt(place.x(), place.y(), place.z()).getState(false) instanceof Container container) || container.isLocked() || !contains(readers(container), player)) {
            return new ModProtocol.Chest(place, ModProtocol.CHEST_NOT_LINKED, Map.of());
        }
        Map<String, Integer> items = new TreeMap<>();
        if (counted.add(main(container))) count(Arrays.asList(container.getInventory().getStorageContents()), 1, items, 0);
        return new ModProtocol.Chest(place, ModProtocol.CHEST_SEEN, items);
    }

    /** What lies in shulker boxes and bundles counts too. */
    private static void count(List<ItemStack> stacks, int times, Map<String, Integer> items, int depth) {
        for (ItemStack stack : stacks) {
            if (stack == null || stack.isEmpty()) continue;
            items.merge(stack.getType().getKey().toString(), stack.getAmount() * times, Integer::sum);
            if (depth >= 3) continue;
            var container = stack.getData(DataComponentTypes.CONTAINER);
            if (container != null) count(container.contents(), stack.getAmount() * times, items, depth + 1);
            var bundle = stack.getData(DataComponentTypes.BUNDLE_CONTENTS);
            if (bundle != null) count(bundle.contents(), stack.getAmount() * times, items, depth + 1);
        }
    }

    /** Through a wall a chest is not seen. The look itself may already be elsewhere: the road takes time. */
    private static boolean sees(Player player, Block chest, Location middle) {
        Location eyes = player.getEyeLocation();
        Vector way = middle.toVector().subtract(eyes.toVector());
        return way.lengthSquared() < 0.01 || hits(eyes, way, chest) || hits(eyes, eyes.getDirection(), chest);
    }

    private static boolean hits(Location eyes, Vector way, Block chest) {
        RayTraceResult hit = eyes.getWorld().rayTraceBlocks(eyes, way, REACH);
        return hit != null && chest.equals(hit.getHitBlock());
    }

    /** @return the block that speaks for a double chest, or the chest itself */
    private static Block main(Container container) {
        Inventory inventory = container.getInventory();
        return inventory.getHolder(false) instanceof DoubleChest both && both.getLeftSide(false) instanceof Container left ? left.getBlock() : container.getBlock();
    }

    private static World world(ModProtocol.ChestPlace place) {
        NamespacedKey world = NamespacedKey.fromString(place.world());
        return world == null ? null : org.bukkit.Bukkit.getWorld(world);
    }

    private static Object find(ModProtocol.ChestPlace place) {
        World world = world(place);
        return world == null || !world.isChunkLoaded(place.x() >> 4, place.z() >> 4) ? null : world.getBlockAt(place.x(), place.y(), place.z()).getState();
    }

    private List<Long> readers(Container container) {
        List<Long> readers = new ArrayList<>();
        for (long half : container.getPersistentDataContainer().getOrDefault(key, PersistentDataType.LONG_ARRAY, new long[0])) readers.add(half);
        return readers;
    }

    private void keep(Container container, List<Long> readers) {
        if (readers.isEmpty()) container.getPersistentDataContainer().remove(key);
        else container.getPersistentDataContainer().set(key, PersistentDataType.LONG_ARRAY, readers.stream().mapToLong(Long::longValue).toArray());
        container.update();
    }

    private static boolean contains(List<Long> readers, UUID id) {
        for (int i = 0; i + 1 < readers.size(); i += 2) if (readers.get(i) == id.getMostSignificantBits() && readers.get(i + 1) == id.getLeastSignificantBits()) return true;
        return false;
    }
}
