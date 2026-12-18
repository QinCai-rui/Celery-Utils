package xyz.qincai.celeryutils.modules;

import com.destroystokyo.paper.entity.ai.Goal;
import com.destroystokyo.paper.entity.ai.MobGoals;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Animals;
import org.bukkit.entity.Entity;
import org.bukkit.entity.EntityType;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.world.EntitiesUnloadEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import xyz.qincai.celeryutils.ModuleConfigs;
import xyz.qincai.celeryutils.api.CeleryModule;

import java.lang.reflect.Method;
import java.util.*;
import java.util.logging.Level;

/** Removes only known cosmetic goals, recording their original priorities for restoration. */
public final class FarmAnimalsModule implements CeleryModule, Listener {
    private static final Set<String> WANDER = Set.of("random_stroll", "water_avoiding_random_stroll");
    private static final Set<String> QUIET = Set.of("random_look_around");
    private static final Set<String> MINIMAL = Set.of("look_at_player");
    private final Plugin plugin;
    private final double radius;
    private final int interval, reduced, quiet, minimal, collisionFrom;
    private final boolean reducePushing;
    private final Set<String> species;
    private final Map<UUID, Managed> managed = new HashMap<>();
    private final Map<UUID, Long> interactionUntil = new HashMap<>();
    private final MobGoals goals;
    private BukkitTask task;
    private boolean enabled;
    private long tick;
    private List<Snapshot> batch = List.of();
    private Map<Cell, List<Snapshot>> cells = Map.of();
    private int cursor;
    private long scanned;
    private CollisionBridge collision;

    public FarmAnimalsModule(Plugin plugin) {
        this.plugin = plugin;
        var c = ModuleConfigs.read(plugin, getName());
        radius = c.getDouble("radius", 4);
        interval = c.getInt("interval-ticks", 100);
        reduced = c.getInt("reduced-from", 13);
        quiet = c.getInt("quiet-from", 25);
        minimal = c.getInt("minimal-from", 49);
        collisionFrom = c.getInt("collision-from", 25);
        reducePushing = c.getBoolean("reduce-pushing", false);
        species = Set.copyOf(c.getStringList("species"));
        goals = Bukkit.getMobGoals();
    }

    @Override public String getName() { return "farm-animals"; }
    @Override public boolean isEnabled() { return enabled; }

    @Override public boolean initialize() {
        if (!Double.isFinite(radius) || radius <= 0 || radius > 32 || interval < 20
                || reduced < 2 || quiet <= reduced || minimal <= quiet || collisionFrom < 2) {
            plugin.getLogger().warning("Invalid farm-animals settings; module disabled.");
            return false;
        }
        // The public Paper API does not expose goal priorities. Refuse to modify goals if
        // the installed server cannot supply them, rather than restoring at guessed priorities.
        try { PriorityLookup.verify(); }
        catch (ReflectiveOperationException e) {
            plugin.getLogger().log(Level.WARNING, "Farm animal optimization unsupported on this server; module disabled.", e);
            return false;
        }
        if (reducePushing) {
            try { collision = CollisionBridge.connect(); }
            catch (ReflectiveOperationException | RuntimeException e) {
                plugin.getLogger().log(Level.WARNING, "Collision agent unavailable; farm animal pushing remains unchanged.", e);
            }
        }
        Bukkit.getPluginManager().registerEvents(this, plugin);
        enabled = true;
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::runTick, 1, 1);
        return true;
    }

    @Override public void disable() {
        enabled = false;
        if (task != null) task.cancel();
        HandlerList.unregisterAll(this);
        for (Managed state : new ArrayList<>(managed.values())) restore(state.animal());
        if (collision != null) collision.clear();
        interactionUntil.clear();
        batch = List.of();
        cells = Map.of();
    }

    private void runTick() {
        tick++;
        if ((tick - 1) % interval == 0) snapshot();
        int end = Math.min(batch.size(), (int) Math.ceil((double) batch.size() * ((tick - 1) % interval + 1) / interval));
        while (cursor < end) {
            Snapshot point = batch.get(cursor++);
            Animals animal = point.animal();
            if (!animal.isValid()) { managed.remove(animal.getUniqueId()); unmark(animal); continue; }
            if (exempt(animal) || interactionUntil.getOrDefault(animal.getUniqueId(), 0L) > tick) {
                restore(animal);
                unmark(animal);
                continue;
            }
            int count = countNearby(point, cells, radius, collision == null ? minimal : Math.max(minimal, collisionFrom));
            int tier = tier(count, reduced, quiet, minimal);
            apply(animal, tier);
            if (!enabled) return;
            if (collision != null) {
                try { collision.mark(animal, count >= collisionFrom); }
                catch (ReflectiveOperationException | RuntimeException e) { stopCollision(e); }
            }
            scanned++;
        }
    }

    private void snapshot() {
        interactionUntil.entrySet().removeIf(e -> e.getValue() <= tick);
        managed.entrySet().removeIf(e -> !e.getValue().animal().isValid());
        List<Snapshot> points = new ArrayList<>();
        Map<Cell, List<Snapshot>> index = new HashMap<>();
        for (var world : Bukkit.getWorlds()) {
            for (Animals animal : world.getEntitiesByClass(Animals.class)) {
                if (!species.contains(animal.getType().name())) continue;
                Location at = animal.getLocation();
                Snapshot point = new Snapshot(animal, world.getUID(), animal.getType(), at.getX(), at.getY(), at.getZ());
                points.add(point);
                index.computeIfAbsent(cell(point, radius), k -> new ArrayList<>()).add(point);
            }
        }
        batch = points;
        cells = index;
        cursor = 0;
    }

    static int tier(int count, int reduced, int quiet, int minimal) {
        return count >= minimal ? 3 : count >= quiet ? 2 : count >= reduced ? 1 : 0;
    }

    static int countNearby(Snapshot p, Map<Cell, List<Snapshot>> cells, double radius, int limit) {
        Cell c = cell(p, radius);
        int count = 0;
        double square = radius * radius;
        for (int x = -1; x <= 1; x++) for (int y = -1; y <= 1; y++) for (int z = -1; z <= 1; z++) {
            for (Snapshot other : cells.getOrDefault(new Cell(c.world(), c.type(), c.x()+x, c.y()+y, c.z()+z), List.of())) {
                double dx = p.x()-other.x(), dy = p.y()-other.y(), dz = p.z()-other.z();
                if (dx*dx + dy*dy + dz*dz <= square && ++count >= limit) return count;
            }
        }
        return count;
    }

    static Cell cell(Snapshot p, double radius) {
        return new Cell(p.world(), p.type(), (int)Math.floor(p.x()/radius), (int)Math.floor(p.y()/radius), (int)Math.floor(p.z()/radius));
    }

    private boolean exempt(Animals animal) {
        return animal.customName() != null || animal.isLeashed() || animal.isInsideVehicle()
                || !animal.getPassengers().isEmpty() || animal.isLoveMode();
    }

    private void apply(Animals animal, int tier) {
        // Stable half of a medium-density herd keeps wandering; no rapid on/off cycling.
        boolean suppressWander = tier >= 2 || tier == 1 && (animal.getUniqueId().hashCode() & 1) == 0;
        Set<String> wanted = new HashSet<>();
        if (suppressWander) wanted.addAll(WANDER);
        if (tier >= 2) wanted.addAll(QUIET);
        if (tier >= 3) wanted.addAll(MINIMAL);
        Managed state = managed.get(animal.getUniqueId());
        if (state != null) {
            Iterator<SavedGoal> it = state.saved().iterator();
            while (it.hasNext()) {
                SavedGoal saved = it.next();
                if (!wanted.contains(saved.name())) { goals.addGoal(animal, saved.priority(), saved.goal()); it.remove(); }
            }
        }
        try {
            for (Goal<Animals> goal : new ArrayList<>(goals.getAllGoals(animal))) {
                if (!PriorityLookup.isVanilla(goal)) continue;
                String name = goal.getKey().getNamespacedKey().getKey();
                if (!goal.getKey().getNamespacedKey().getNamespace().equals("minecraft") || !wanted.contains(name)) continue;
                int priority = PriorityLookup.find(animal, goal);
                if (state == null) { state = new Managed(animal, new ArrayList<>()); managed.put(animal.getUniqueId(), state); }
                goals.removeGoal(animal, goal);
                state.saved().add(new SavedGoal(name, priority, goal));
            }
            if (state != null && state.saved().isEmpty()) managed.remove(animal.getUniqueId());
        } catch (ReflectiveOperationException | RuntimeException e) {
            plugin.getLogger().log(Level.SEVERE, "Cannot safely manage animal goals; disabling farm animal optimization.", e);
            disable();
        }
    }

    private void restore(Animals animal) {
        Managed state = managed.remove(animal.getUniqueId());
        if (state != null) for (SavedGoal saved : state.saved()) goals.addGoal(animal, saved.priority(), saved.goal());
    }

    private void protect(Entity entity) {
        if (entity instanceof Animals animal && species.contains(animal.getType().name())) {
            restore(animal);
            unmark(animal);
            interactionUntil.put(animal.getUniqueId(), tick + interval);
        }
    }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onInteract(PlayerInteractEntityEvent event) { protect(event.getRightClicked()); }
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDamage(EntityDamageEvent event) { protect(event.getEntity()); }
    @EventHandler public void onUnload(EntitiesUnloadEvent event) {
        for (Entity entity : event.getEntities()) if (entity instanceof Animals animal) {
            restore(animal);
            unmark(animal);
            interactionUntil.remove(animal.getUniqueId());
        }
    }

    public String stats() {
        long removed = managed.values().stream().mapToLong(s -> s.saved().size()).sum();
        return "§bFarm animals: §f" + managed.size() + " managed, " + removed + " goals paused; "
                + scanned + " evaluations since enable; " + batch.size() + " in current snapshot; pushing "
                + (collision != null ? collision.status() : "unchanged.");
    }

    private void unmark(Animals animal) {
        if (collision == null) return;
        try { collision.mark(animal, false); }
        catch (ReflectiveOperationException | RuntimeException e) { stopCollision(e); }
    }

    private void stopCollision(Exception e) {
        plugin.getLogger().log(Level.SEVERE, "Collision agent failed; restoring normal pushing.", e);
        if (collision != null) collision.clear();
        collision = null;
    }

    private record CollisionBridge(Method getHandle, Method mark, Method clearMethod, Method isActive, Method skipped) {
        static CollisionBridge connect() throws ReflectiveOperationException {
            Class<?> bridge = Class.forName("xyz.qincai.celerycollision.CollisionBridge", true, ClassLoader.getSystemClassLoader());
            if (!Boolean.TRUE.equals(bridge.getMethod("isActive").invoke(null))) {
                throw new IllegalStateException("Agent did not patch the supported server class");
            }
            Method getHandle = Class.forName("org.bukkit.craftbukkit.entity.CraftMob").getMethod("getHandle");
            Method mark = bridge.getMethod("mark", Object.class, boolean.class);
            Method clear = bridge.getMethod("clear");
            clear.invoke(null);
            return new CollisionBridge(getHandle, mark, clear, bridge.getMethod("isActive"), bridge.getMethod("skipped"));
        }
        void mark(Animals animal, boolean value) throws ReflectiveOperationException {
            mark.invoke(null, getHandle.invoke(animal), value);
        }
        void clear() {
            try { clearMethod.invoke(null); }
            catch (ReflectiveOperationException e) { throw new IllegalStateException(e); }
        }
        String status() {
            try {
                return Boolean.TRUE.equals(isActive.invoke(null))
                        ? "reduced for eligible dense pairs; " + skipped.invoke(null) + " pushes skipped."
                        : "unchanged (collision agent inactive).";
            } catch (ReflectiveOperationException e) { return "unknown (collision agent error)."; }
        }
    }

    record Snapshot(Animals animal, UUID world, EntityType type, double x, double y, double z) {}
    record Cell(UUID world, EntityType type, int x, int y, int z) {}
    private record SavedGoal(String name, int priority, Goal<Animals> goal) {}
    private record Managed(Animals animal, List<SavedGoal> saved) {}

    /** Server-internal priority lookup is validated before any goal is changed. */
    static final class PriorityLookup {
        static Method getHandle, selector, available, wrappedGoal, priority, paperHandle;
        static void verify() throws ReflectiveOperationException {
            Class<?> craft = Class.forName("org.bukkit.craftbukkit.entity.CraftMob");
            Class<?> mob = Class.forName("net.minecraft.world.entity.Mob");
            Class<?> selectorClass = Class.forName("net.minecraft.world.entity.ai.goal.GoalSelector");
            Class<?> wrapped = Class.forName("net.minecraft.world.entity.ai.goal.WrappedGoal");
            Class<?> paperGoal = Class.forName("com.destroystokyo.paper.entity.ai.PaperGoal");
            getHandle = craft.getMethod("getHandle");
            selector = mob.getMethod("getGoalSelector");
            available = selectorClass.getMethod("getAvailableGoals");
            wrappedGoal = wrapped.getMethod("getGoal");
            priority = wrapped.getMethod("getPriority");
            paperHandle = paperGoal.getMethod("getHandle");
        }
        static boolean isVanilla(Goal<?> goal) { return paperHandle.getDeclaringClass().isInstance(goal); }
        static int find(Animals animal, Goal<Animals> goal) throws ReflectiveOperationException {
            Object target = paperHandle.invoke(goal);
            Object selectorObject = selector.invoke(getHandle.invoke(animal));
            for (Object entry : (Set<?>) available.invoke(selectorObject)) {
                if (wrappedGoal.invoke(entry) == target) return (int) priority.invoke(entry);
            }
            throw new IllegalStateException("Vanilla goal not found in selector");
        }
    }
}
