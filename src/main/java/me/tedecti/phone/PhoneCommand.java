package me.tedecti.phone;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.List;
import java.util.Locale;

/** /phone give [player] | video file [text] | stats | reload */
public class PhoneCommand implements TabExecutor {
    private static final List<String> SUBCOMMANDS = List.of("give", "video", "stats", "reload");

    private final PhoneManager phones;

    public PhoneCommand(PhoneManager phones) {
        this.phones = phones;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        switch (args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT)) {
            case "give" -> {
                Player target = args.length > 1 ? Bukkit.getPlayerExact(args[1]) : sender instanceof Player player ? player : null;
                if (target == null) {
                    phones.sendMessage(sender, args.length > 1 ? "player-not-found" : "usage");
                    return true;
                }
                phones.give(target);
                phones.sendMessage(sender, "given", "%player%", target.getName());
            }
            case "video" -> {
                if (args.length < 2 || !(sender instanceof Player player)) phones.sendMessage(sender, "usage");
                else phones.addClip(player, args[1], String.join(" ", List.of(args).subList(2, args.length)));
            }
            case "stats" -> phones.getStats().report().forEach(sender::sendMessage);
            case "reload" -> {
                phones.reload();
                phones.sendMessage(sender, "reloaded");
            }
            default -> phones.sendMessage(sender, "usage");
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            return SUBCOMMANDS.stream().filter(sub -> sub.startsWith(args[0].toLowerCase(Locale.ROOT))).toList();
        }
        // null — подсказка с никами игроков
        return args.length == 2 && args[0].equalsIgnoreCase("give") ? null : List.of();
    }
}
