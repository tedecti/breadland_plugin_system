package me.tedecti.roles;

import java.util.List;

/**
 * A role a player can have, from roles.yml.
 *
 * @param level       the place in the hierarchy: the higher, the more it gives
 * @param permissions any of these gives the role
 */
public record Role(String id, String title, int level, List<String> permissions) {
    /** Whether this role gives everything the other one does. */
    public boolean isAtLeast(Role other) {
        return level >= other.level;
    }
}
