package me.tedecti.roles;

import org.bukkit.entity.Player;
import org.bukkit.event.HandlerList;
import org.bukkit.event.player.PlayerEvent;

/** The role of an online player has changed: it was bought, has run out, or an admin has changed it. */
public class RoleChangeEvent extends PlayerEvent {
    private static final HandlerList HANDLERS = new HandlerList();

    private final Role before;
    private final Role now;

    RoleChangeEvent(Player player, Role before, Role now) {
        super(player);
        this.before = before;
        this.now = now;
    }

    /** @return null if there was no role */
    public Role getBefore() {
        return before;
    }

    /** @return null if there is no role any more */
    public Role getNow() {
        return now;
    }

    @Override
    public HandlerList getHandlers() {
        return HANDLERS;
    }

    public static HandlerList getHandlerList() {
        return HANDLERS;
    }
}
