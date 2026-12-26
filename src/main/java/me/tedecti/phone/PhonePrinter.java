package me.tedecti.phone;

import me.tedecti.BreadlandPlugin;
import net.kyori.adventure.text.Component;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.MapMeta;
import org.bukkit.map.MapCanvas;
import org.bukkit.map.MapPalette;
import org.bukkit.map.MapRenderer;
import org.bukkit.map.MapView;

import java.awt.Color;
import java.util.List;

/** Prints photos on maps. Which map shows which photo is kept in the database, the map file itself stays empty. */
class PhonePrinter {
    record Job(long image, byte[] colors) {}

    static final int SIZE = 128;
    private static final int[][] BAYER = {{0, 8, 2, 10}, {12, 4, 14, 6}, {3, 11, 1, 9}, {15, 7, 13, 5}};

    private final BreadlandPlugin plugin;
    private final PhoneStore store;
    private boolean needsMap;

    PhonePrinter(BreadlandPlugin plugin, PhoneStore store) {
        this.plugin = plugin;
        this.store = store;
    }

    void setNeedsMap(boolean needsMap) {
        this.needsMap = needsMap;
    }

    /** Slow (every pixel is compared with all map colors), so not for the main thread. */
    @SuppressWarnings("removal")
    static byte[] toMapColors(int[] pixels) {
        byte[] result = new byte[pixels.length];
        for (int i = 0; i < pixels.length; i++) {
            // Map colors are few: a slight pattern hides the borders between them
            int shift = BAYER[i / SIZE & 3][i & 3] * 2 - 15;
            result[i] = MapPalette.matchColor(new Color(channel((pixels[i] >> 16 & 255) + shift), channel((pixels[i] >> 8 & 255) + shift), channel((pixels[i] & 255) + shift)));
        }
        return result;
    }

    private static int channel(int value) {
        return Math.clamp(value, 0, 255);
    }

    /** @return what to tell the player */
    String print(Player player, Job job) {
        if (needsMap && player.getGameMode() != GameMode.CREATIVE) {
            ItemStack paper = new ItemStack(Material.MAP);
            if (!player.getInventory().removeItem(paper).isEmpty()) return "Нужна пустая карта";
        }

        MapView map = plugin.getServer().createMap(player.getWorld());
        map.setTrackingPosition(false);
        map.setLocked(true);
        show(map, job.colors());
        int id = map.getId();
        store.run(db -> {
            db.media().addPrint(id, job.image());
            return true;
        }, done -> { });

        ItemStack item = new ItemStack(Material.FILLED_MAP);
        MapMeta meta = (MapMeta) item.getItemMeta();
        meta.setMapView(map);
        meta.itemName(Component.text("Фотография"));
        item.setItemMeta(meta);
        player.getInventory().addItem(item).values().forEach(left -> player.getWorld().dropItemNaturally(player.getLocation(), left));
        return "Фото напечатано";
    }

    /** After a restart the server knows nothing about the photo on a map until the map is used. */
    void restore(MapView map) {
        int id = map.getId();
        store.run(db -> {
            int[] pixels = db.media().getPrint(id, SIZE);
            return pixels == null ? null : toMapColors(pixels);
        }, colors -> {
            if (colors != null && plugin.isEnabled()) plugin.getServer().getScheduler().runTask(plugin, () -> show(map, colors));
        });
    }

    private static void show(MapView map, byte[] colors) {
        List.copyOf(map.getRenderers()).forEach(map::removeRenderer);
        map.addRenderer(new MapRenderer() {
            private boolean drawn;

            @Override
            @SuppressWarnings("removal")
            public void render(MapView view, MapCanvas canvas, Player player) {
                if (drawn) return;
                drawn = true;
                for (int i = 0; i < colors.length; i++) {
                    canvas.setPixel(i % SIZE, i / SIZE, colors[i]);
                }
            }

            /** Leaf asks every renderer for this; Paper has no such method, so there is no @Override. */
            public boolean isExplorerMap() {
                return false;
            }
        });
    }
}
