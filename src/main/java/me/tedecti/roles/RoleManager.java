package me.tedecti.roles;

import me.tedecti.BreadlandPlugin;
import org.bukkit.ChatColor;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitTask;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Which role each online player has. Roles are groups of a permissions plugin: LuckPerms gives everyone in the group
 * "elite" the permission "group.elite", so nothing of LuckPerms itself is needed here.
 */
public class RoleManager {
    private static final String CONFIG = "roles.yml";

    private final BreadlandPlugin plugin;
    /** From the lowest to the highest. */
    private List<Role> roles = List.of();
    /** Only players who have a role. */
    private final Map<UUID, Role> current = new HashMap<>();
    private final BukkitTask task;

    public RoleManager(BreadlandPlugin plugin) {
        this.plugin = plugin;
        load();
        this.task = plugin.getServer().getScheduler().runTaskTimer(plugin, this::update, 20L, 20L);
    }

    private void load() {
        FileConfiguration config = plugin.getConfigManager().getConfig(CONFIG);
        List<Role> loaded = new ArrayList<>();
        for (Map<?, ?> entry : config.getMapList("roles")) {
            Object id = entry.get("id"), title = entry.get("title");
            if (id == null || find(loaded, id.toString()) != null) {
                plugin.getLogger().warning("roles.yml: a role without an id, or the same id twice: " + entry);
                continue;
            }
            List<String> permissions = new ArrayList<>();
            permissions.add("breadland.role." + id);
            if (entry.get("groups") instanceof List<?> groups) {
                for (Object group : groups) permissions.add("group." + group.toString().toLowerCase(Locale.ROOT));
            }
            loaded.add(new Role(id.toString(), title == null ? id.toString() : title.toString(), loaded.size(), List.copyOf(permissions)));
        }
        roles = List.copyOf(loaded);
    }

    public void reload() {
        plugin.getConfigManager().reloadConfig(CONFIG);
        load();
        update();
    }

    public void shutdown() {
        task.cancel();
    }

    /** From the lowest to the highest. */
    public List<Role> getRoles() {
        return roles;
    }

    /** @return null if there is no such role in roles.yml */
    public Role byId(String id) {
        return find(roles, id);
    }

    private static Role find(List<Role> roles, String id) {
        for (Role role : roles) {
            if (role.id().equalsIgnoreCase(id)) return role;
        }
        return null;
    }

    /** @return the highest role of the player right now, null if there is none */
    public Role getRole(Player player) {
        for (Role role : roles.reversed()) {
            for (String permission : role.permissions()) {
                // Operators have every permission nobody has set: this must not make them the highest role
                if (player.isPermissionSet(permission) && player.hasPermission(permission)) return role;
            }
        }
        return null;
    }

    /** Whether the player has this role or a higher one. */
    public boolean has(Player player, Role role) {
        Role own = getRole(player);
        return own != null && own.isAtLeast(role);
    }

    /** Permissions change without any event that all plugins would share, so they are looked at every second. */
    private void update() {
        Map<UUID, Role> before = new HashMap<>(current);
        current.clear();
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            Role now = getRole(player);
            if (now != null) current.put(player.getUniqueId(), now);
        }
        for (Player player : List.copyOf(plugin.getServer().getOnlinePlayers())) {
            Role was = before.get(player.getUniqueId()), now = current.get(player.getUniqueId());
            if (id(was).equals(id(now))) continue;
            plugin.getServer().getPluginManager().callEvent(new RoleChangeEvent(player, was, now));
        }
    }

    private static String id(Role role) {
        return role == null ? "" : role.id();
    }

    public void sendMessage(CommandSender receiver, String path, String... replacements) {
        String message = plugin.getConfigManager().getConfig(CONFIG).getString("messages." + path, path);
        for (int i = 0; i + 1 < replacements.length; i += 2) {
            message = message.replace(replacements[i], replacements[i + 1]);
        }
        receiver.sendMessage(ChatColor.translateAlternateColorCodes('&', message));
    }
}
