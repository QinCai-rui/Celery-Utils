package probe;

import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameRule;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Animals;
import org.bukkit.entity.Chicken;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Item;
import org.bukkit.plugin.java.JavaPlugin;

import java.lang.reflect.Method;
import java.util.*;

/** Disposable-server probe. No clients or existing worlds are used. */
public final class FarmAnimalProbe extends JavaPlugin {
    private final Map<Animals, Map<String, List<Integer>>> original = new LinkedHashMap<>();
    private final List<Animals> cows = new ArrayList<>();
    private World world;
    private Class<?> bridge;
    private Method handle;
    private boolean failed;
    private Animals babyPig;

    @Override public void onEnable() {
        Bukkit.getScheduler().runTaskLater(this, this::setup, 20);
    }

    private void setup() {
        try {
            if (Boolean.getBoolean("celery.probe.noagent")) {
                Object plugin = Bukkit.getPluginManager().getPlugin("CeleryUtils");
                Object farm = plugin.getClass().getMethod("getModule", String.class).invoke(plugin, "farm-animals");
                require(farm != null, "farm module disabled when agent absent");
                require(((String) farm.getClass().getMethod("stats").invoke(farm)).contains("pushing unchanged"), "missing agent did not leave pushing unchanged");
                System.out.println("FARM_PROBE_PASS: missing agent leaves pushing unchanged");
                Bukkit.shutdown();
                return;
            }
            world = Bukkit.getWorlds().getFirst();
            world.setGameRule(GameRule.MAX_ENTITY_CRAMMING, 0);
            bridge = Class.forName("xyz.qincai.celerycollision.CollisionBridge", true, ClassLoader.getSystemClassLoader());
            handle = Class.forName("org.bukkit.craftbukkit.entity.CraftMob").getMethod("getHandle");
            EntityType[] types = {EntityType.COW, EntityType.PIG, EntityType.SHEEP, EntityType.CHICKEN};
            for (int i = 0; i < types.length; i++) {
                int x = 2 + i * 12, z = 2, y = 120;
                world.setChunkForceLoaded(x >> 4, z >> 4, true);
                for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) {
                    world.getBlockAt(x + dx, y - 1, z + dz).setType(Material.STONE);
                    if (Math.abs(dx) == 2 || Math.abs(dz) == 2) {
                        for (int dy = 0; dy < 3; dy++) world.getBlockAt(x + dx, y + dy, z + dz).setType(Material.GLASS);
                    }
                }
                for (int n = 0; n < 4; n++) {
                    Animals animal = (Animals) world.spawnEntity(new Location(world, x + .2 + n * .12, y, z + .3), types[i]);
                    animal.setPersistent(true);
                    if (types[i] == EntityType.PIG && n == 0) { animal.setBaby(); babyPig = animal; }
                    if (types[i] == EntityType.CHICKEN && n == 0) ((Chicken) animal).setEggLayTime(60);
                    original.put(animal, goals(animal));
                    if (types[i] == EntityType.COW) cows.add(animal);
                }
            }
            Bukkit.getScheduler().runTaskLater(this, this::checkDense, 130);
        } catch (Throwable t) { fail(t); }
    }

    private Map<String, List<Integer>> goals(Animals animal) throws Exception {
        Map<String, List<Integer>> result = new HashMap<>();
        Object mob = handle.invoke(animal);
        Object selector = mob.getClass().getMethod("getGoalSelector").invoke(mob);
        var entries = (Set<?>) selector.getClass().getMethod("getAvailableGoals").invoke(selector);
        Method paperHandle = Class.forName("com.destroystokyo.paper.entity.ai.PaperGoal").getMethod("getHandle");
        for (var goal : Bukkit.getMobGoals().getAllGoals(animal)) {
            Object target = paperHandle.invoke(goal);
            for (Object entry : entries) {
                if (entry.getClass().getMethod("getGoal").invoke(entry) == target) {
                    int priority = (int) entry.getClass().getMethod("getPriority").invoke(entry);
                    result.computeIfAbsent(goal.getKey().getNamespacedKey().toString(), k -> new ArrayList<>()).add(priority);
                }
            }
        }
        result.values().forEach(Collections::sort);
        return result;
    }

    private void checkDense() {
        try {
            require((boolean) bridge.getMethod("isActive").invoke(null), "agent is inactive");
            require((long) bridge.getMethod("skipped").invoke(null) > 0, "no dense pair push was skipped");
            require(babyPig.getAge() > -24000, "baby did not grow");
            require(world.getEntitiesByClass(Item.class).stream().anyMatch(item -> item.getItemStack().getType() == Material.EGG), "chicken did not lay an egg");
            require(Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "cu farmanimals"), "stats command failed");
            Set<String> allowed = Set.of("minecraft:random_stroll", "minecraft:water_avoiding_random_stroll",
                    "minecraft:random_look_around", "minecraft:look_at_player");
            Set<EntityType> changed = EnumSet.noneOf(EntityType.class);
            for (var entry : original.entrySet()) {
                Set<String> removed = new HashSet<>(entry.getValue().keySet());
                removed.removeAll(goals(entry.getKey()).keySet());
                require(allowed.containsAll(removed), "removed non-idle goals: " + removed);
                if (!removed.isEmpty()) changed.add(entry.getKey().getType());
            }
            require(changed.containsAll(List.of(EntityType.COW, EntityType.PIG, EntityType.SHEEP, EntityType.CHICKEN)),
                    "not all species had idle goals paused: " + changed);
            Method skip = bridge.getMethod("skip", Object.class, Object.class);
            Object first = handle.invoke(cows.get(0)), second = handle.invoke(cows.get(1));
            require((boolean) skip.invoke(null, first, second), "marked cow pair not skipped");
            cows.get(0).customName(Component.text("protected"));
            require(!(boolean) skip.invoke(null, first, second), "named cow push suppressed");
            cows.get(0).customName(null);
            cows.get(0).setLoveModeTicks(600);
            require(!(boolean) skip.invoke(null, first, second), "breeding cow push suppressed");
            cows.get(1).setLoveModeTicks(600);
            Location together = new Location(world, 2.5, 120, 2.5);
            cows.get(0).teleport(together);
            cows.get(1).teleport(together);
            Bukkit.getScheduler().runTaskLater(this, this::checkBreeding, 140);
        } catch (Throwable t) { fail(t); }
    }

    private void checkBreeding() {
        try {
            require(world.getEntitiesByClass(Animals.class).stream().anyMatch(a -> a.getType() == EntityType.COW && !a.isAdult()), "cows did not breed");
            cows.get(0).customName(Component.text("protected"));
            Bukkit.getScheduler().runTaskLater(this, this::checkRestoreAndCramming, 65);
        } catch (Throwable t) { fail(t); }
    }

    private void checkRestoreAndCramming() {
        try {
            require(goals(cows.get(0)).equals(original.get(cows.get(0))), "named cow goals or priorities not restored");
            cows.get(0).customName(null);
            require((boolean) bridge.getMethod("skip", Object.class, Object.class).invoke(null, handle.invoke(cows.get(2)), handle.invoke(cows.get(3))), "cow pair not marked before cramming test");
            world.setGameRule(GameRule.MAX_ENTITY_CRAMMING, 2);
            // Keep four cows overlapping so the normal cramming check can damage them.
            Location overlap = new Location(world, 2.5, 120, 2.5);
            for (Animals cow : cows) { cow.setHealth(4.0); cow.teleport(overlap); }
            Bukkit.getScheduler().runTaskLater(this, this::finish, 80);
        } catch (Throwable t) { fail(t); }
    }

    private void finish() {
        try {
            require(cows.stream().anyMatch(Animals::isDead), "cramming did not kill a cow");
            require(world.getEntitiesByClass(Item.class).stream().anyMatch(item -> item.getItemStack().getType() == Material.BEEF || item.getItemStack().getType() == Material.LEATHER), "cramming did not produce cow drops");
            world.setGameRule(GameRule.MAX_ENTITY_CRAMMING, 0);
            Bukkit.getPluginManager().disablePlugin(Bukkit.getPluginManager().getPlugin("CeleryUtils"));
            for (var entry : original.entrySet()) {
                if (entry.getKey().isValid()) require(goals(entry.getKey()).equals(entry.getValue()), "goals or priorities not restored on disable");
            }
            require(!(boolean) bridge.getMethod("skip", Object.class, Object.class).invoke(null, handle.invoke(cows.get(0)), handle.invoke(cows.get(1))), "marks remained after disable");
            System.out.println("FARM_PROBE_PASS: four species, goals and priorities, egg, growth, breeding, push exemption, cramming, disable");
        } catch (Throwable t) { fail(t); return; }
        Bukkit.shutdown();
    }

    private void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
    private void fail(Throwable t) {
        if (failed) return;
        failed = true;
        System.err.println("FARM_PROBE_FAIL: " + t);
        t.printStackTrace();
        Bukkit.shutdown();
    }
}
