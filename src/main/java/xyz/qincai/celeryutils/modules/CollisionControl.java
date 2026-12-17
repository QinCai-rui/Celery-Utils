package xyz.qincai.celeryutils.modules;

import org.bukkit.entity.Player;
import java.util.*;

/** Keeps collision disabled until every CeleryUtils protection has released it. */
public final class CollisionControl {
    private record State(boolean original, Set<Object> owners) {}
    private final Map<UUID, State> states = new HashMap<>();

    public void acquire(Player player, Object owner) {
        State state = states.computeIfAbsent(player.getUniqueId(),
                id -> new State(player.isCollidable(), new HashSet<>()));
        if (state.owners().add(owner)) player.setCollidable(false);
    }

    public void release(Player player, Object owner) {
        State state = states.get(player.getUniqueId());
        if (state == null || !state.owners().remove(owner)) return;
        if (state.owners().isEmpty()) {
            player.setCollidable(state.original());
            states.remove(player.getUniqueId());
        }
    }
}
