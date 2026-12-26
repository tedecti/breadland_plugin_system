package me.tedecti.roles;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.stream.Collectors;

/** /role [player] | list | reload */
public class RoleCommand implements TabExecutor {
    private static final String ADMIN = "breadland.role.admin";

    private final RoleManager roles;

    public RoleCommand(RoleManager roles) {
        this.roles = roles;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0 && sender instanceof Player player) {
            Role role = roles.getRole(player);
            if (role == null) roles.sendMessage(sender, "own-none");
            else roles.sendMessage(sender, "own", "%role%", role.title());
        } else if (args.length == 0 || !sender.hasPermission(ADMIN)) {
            roles.sendMessage(sender, "usage");
        } else if (args[0].equalsIgnoreCase("reload")) {
            roles.reload();
            roles.sendMessage(sender, "reloaded");
        } else if (args[0].equalsIgnoreCase("list")) {
            roles.sendMessage(sender, "list", "%roles%", roles.getRoles().stream().map(Role::title).collect(Collectors.joining(" < ")));
        } else {
            Player target = Bukkit.getPlayerExact(args[0]);
            Role role = target == null ? null : roles.getRole(target);
            if (target == null) roles.sendMessage(sender, "player-not-found");
            else if (role == null) roles.sendMessage(sender, "other-none", "%player%", target.getName());
            else roles.sendMessage(sender, "other", "%player%", target.getName(), "%role%", role.title());
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        // null — подсказка с никами игроков
        return args.length == 1 && sender.hasPermission(ADMIN) ? null : List.of();
    }
}
