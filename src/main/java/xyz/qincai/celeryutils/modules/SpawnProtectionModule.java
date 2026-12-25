package xyz.qincai.celeryutils.modules;

import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.event.HandlerList;
import org.bukkit.scheduler.BukkitTask;
import xyz.qincai.celeryutils.CeleryUtils;
import xyz.qincai.celeryutils.ModuleConfigs;
import xyz.qincai.celeryutils.api.CeleryModule;
import xyz.qincai.celeryutils.modules.spawn.SpawnProtection;

import java.util.ArrayList;
import java.util.List;

public final class SpawnProtectionModule implements CeleryModule {
    private final CeleryUtils plugin;
    private final List<SpawnProtection> areas = new ArrayList<>();
    private BukkitTask targetCheck;

    public SpawnProtectionModule(CeleryUtils plugin) {
        this.plugin = plugin;
    }

    @Override public String getName() {
        return "spawn-protection";
    }

    @Override public boolean initialize() {
        var rules = ModuleConfigs.read(plugin, getName());
        for (String dimension : ModuleConfigs.spawnAreaPaths(rules)) {
            var area = rules.getConfigurationSection(dimension);
            if (area == null || !area.getBoolean("enabled")) continue;
            String name = area.getString("world", switch (dimension) {
                case "overworld" -> "primary";
                case "nether", "end" -> dimension;
                default -> "";
            });
            World world = resolve(name);
            if (world == null) {
                plugin.getLogger().severe("Spawn protection inactive for " + dimension
                        + ": set world to a loaded world name or dimension key (got '" + name + "').");
                continue;
            }
            if (area.getInt("radius", 16) < 0
                    || area.isSet("center.x") != area.isSet("center.z")
                    || areas.stream().anyMatch(p -> p.protects(world))) {
                plugin.getLogger().severe("Spawn protection inactive for " + dimension
                        + ": check world, radius, center coordinates, and duplicate worlds.");
                continue;
            }
            if (Bukkit.getSpawnRadius() > 0 && world.getEnvironment() == World.Environment.NORMAL) {
                plugin.getLogger().warning("Vanilla protection can prevent block recovery. Set spawn-protection=0 in server.properties and restart.");
            }
            areas.add(new SpawnProtection(world, rules, area, plugin.getLogger(), player ->
                    plugin.getModule("loadout") instanceof LoadoutModule loadout
                            && loadout.hasActiveBuilderSession(player)));
        }
        areas.forEach(listener -> Bukkit.getPluginManager().registerEvents(listener, plugin));
        if (areas.stream().anyMatch(SpawnProtection::checksTargets)) {
            targetCheck = Bukkit.getScheduler().runTaskTimer(plugin,
                    () -> areas.forEach(SpawnProtection::clearCrossBoundaryTargets), 1L, 20L);
        }
        return true;
    }

    private static World resolve(String name) {
        if ("primary".equals(name)) return Bukkit.getWorlds().isEmpty() ? null : Bukkit.getWorlds().getFirst();
        if (name.isBlank()) return null;
        if (!"nether".equals(name) && !"end".equals(name)) {
            World named = Bukkit.getWorld(name);
            if (named != null || !name.contains(":")) return named;
            var key = NamespacedKey.fromString(name);
            return key == null ? null : Bukkit.getWorld(key);
        }
        var environment = "nether".equals(name) ? World.Environment.NETHER : World.Environment.THE_END;
        return Bukkit.getWorlds().stream().filter(w -> w.getEnvironment() == environment).findFirst().orElse(null);
    }

    @Override public void disable() {
        if (targetCheck != null) {
            targetCheck.cancel();
            targetCheck = null;
        }
        areas.forEach(HandlerList::unregisterAll);
        areas.clear();
    }

    @Override public boolean isEnabled() {
        return plugin.getConfig().getBoolean("modules.spawn-protection.enabled");
    }
}
