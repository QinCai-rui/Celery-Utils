package xyz.qincai.celeryutils.modules;

import org.bukkit.Bukkit;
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
        for (String dimension : List.of("overworld", "nether", "end")) {
            var area = rules.getConfigurationSection(dimension);
            if (area == null || !area.getBoolean("enabled")) continue;
            World world = resolve(area.getString("world", dimension.equals("overworld") ? "primary" : dimension));
            if (world == null || area.getInt("radius", 16) < 0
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
        if (!"nether".equals(name) && !"end".equals(name)) return Bukkit.getWorld(name);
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
