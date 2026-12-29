package me.tedecti.phone;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Who looks at whose phone. The screen is asked from its owner only while somebody looks at it, and goes only to them.
 *
 * <p>The mod sends a picture only when something has changed, so the last one must reach everybody: whoever could not take it in
 * time gets it later. Whether one may look at all is decided before, see {@link PhoneModLink}. Main thread only.</p>
 */
final class ScreenWatch {
    /** The mod repeats every second whom it looks at. Whoever has not done it for so long has looked away or has no right to look. */
    static final long FORGET_MILLIS = 3000;

    interface Out {
        void watch(UUID owner, boolean on);

        /** @param picture from {@link ModProtocol#screenPicture} */
        void show(UUID viewer, byte[] picture);
    }

    private static final class Viewer {
        final ModViewer road = new ModViewer();
        long until;
        boolean missed;
    }

    private static final class Owner {
        final Map<UUID, Viewer> viewers = new LinkedHashMap<>();
        byte[] last;
        int number;
        boolean started;
    }

    private final Out out;
    private final Map<UUID, Owner> owners = new HashMap<>();
    private final Map<UUID, UUID> looking = new HashMap<>();
    private int maxViewers = 8, kbps = 1;

    ScreenWatch(Out out) {
        this.out = out;
    }

    void load(int maxViewers, int kbps) {
        this.maxViewers = maxViewers;
        this.kbps = kbps;
    }

    boolean isWatched(UUID owner) {
        return owners.containsKey(owner);
    }

    /** @param owner null for nobody */
    void look(UUID viewer, UUID owner, long now) {
        UUID before = looking.get(viewer);
        if (before != null && !before.equals(owner)) leave(viewer);
        if (owner == null) return;
        Owner to = owners.get(owner);
        Viewer known = to == null ? null : to.viewers.get(viewer);
        if (known != null) {
            known.until = now + FORGET_MILLIS;
            return;
        }
        if (to != null && to.viewers.size() >= maxViewers) return;
        Viewer next = new Viewer();
        next.road.start(kbps);
        next.until = now + FORGET_MILLIS;
        looking.put(viewer, owner);
        if (to == null) {
            owners.put(owner, to = new Owner());
            to.viewers.put(viewer, next);
            out.watch(owner, true);
            return;
        }
        to.viewers.put(viewer, next);
        if (to.last == null) return;
        next.road.send(to.number, now);
        out.show(viewer, to.last);
    }

    /** @return whether this picture is newer than the last one */
    boolean isNew(UUID owner, int number) {
        Owner from = owners.get(owner);
        return from != null && (!from.started || number > from.number);
    }

    /** @return whether the viewers have been told already that there is nothing to see */
    boolean isEmpty(UUID owner) {
        Owner from = owners.get(owner);
        return from != null && from.last != null && from.last.length == ModProtocol.SCREEN_HEADER;
    }

    /** @return how much the slowest of the viewers can take */
    int picture(UUID owner, int number, byte[] picture, long now) {
        Owner from = owners.get(owner);
        if (from == null) return kbps;
        from.started = true;
        from.number = number;
        from.last = picture;
        int slowest = kbps;
        for (Map.Entry<UUID, Viewer> each : from.viewers.entrySet()) {
            Viewer viewer = each.getValue();
            viewer.missed = !viewer.road.send(number, now);
            slowest = Math.min(slowest, viewer.road.kbps());
            if (!viewer.missed) out.show(each.getKey(), picture);
        }
        return slowest;
    }

    void answered(UUID viewer, UUID owner, int number, long now) {
        Owner from = owners.get(owner);
        Viewer to = from == null ? null : from.viewers.get(viewer);
        if (to == null) return;
        to.road.answered(number, now);
        if (!to.missed || !to.road.send(from.number, now)) return;
        to.missed = false;
        out.show(viewer, from.last);
    }

    /** Once a second. */
    void tick(long now) {
        if (looking.isEmpty()) return;
        for (UUID viewer : List.copyOf(looking.keySet())) {
            if (owners.get(looking.get(viewer)).viewers.get(viewer).until < now) leave(viewer);
        }
    }

    void onQuit(UUID player) {
        leave(player);
        Owner gone = owners.remove(player);
        if (gone != null) gone.viewers.keySet().forEach(looking::remove);
    }

    void clear() {
        List<UUID> all = List.copyOf(owners.keySet());
        owners.clear();
        looking.clear();
        all.forEach(owner -> out.watch(owner, false));
    }

    private void leave(UUID viewer) {
        UUID owner = looking.remove(viewer);
        if (owner == null) return;
        Owner from = owners.get(owner);
        from.viewers.remove(viewer);
        if (!from.viewers.isEmpty()) return;
        owners.remove(owner);
        out.watch(owner, false);
    }
}
