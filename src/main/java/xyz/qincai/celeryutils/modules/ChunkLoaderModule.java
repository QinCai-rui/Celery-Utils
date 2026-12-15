package xyz.qincai.celeryutils.modules;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.PortalType;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPortalEnterEvent;
import org.bukkit.plugin.Plugin;
import xyz.qincai.celeryutils.api.CeleryModule;
import xyz.qincai.celeryutils.ModuleConfigs;
import java.util.Set;

public final class ChunkLoaderModule implements CeleryModule, Listener {
    private final Plugin plugin;
    private boolean enabled;
    private final int rangeChunks;
    private final boolean allowEndExit;
    private final Set<String> worlds, portals, exempt;

    public ChunkLoaderModule(Plugin plugin) {
        this.plugin = plugin;
        var config = ModuleConfigs.read(plugin, getName());
        rangeChunks = config.getInt("range-chunks", -1);
        allowEndExit = config.getBoolean("allow-end-exit", true);
        worlds = Set.copyOf(config.getStringList("worlds"));
        portals = config.isList("portal-types") ? Set.copyOf(config.getStringList("portal-types"))
                : Set.of(PortalType.NETHER.name(), PortalType.ENDER.name(), PortalType.END_GATEWAY.name());
        exempt = Set.copyOf(config.getStringList("exempt-entities"));
    }

    @Override public String getName() { return "chunk-loader-guard"; }
    @Override public boolean isEnabled() { return enabled; }

    @Override
    public boolean initialize() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        enabled = true;
        return true;
    }

    @Override
    public void disable() {
        HandlerList.unregisterAll(this);
        enabled = false;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPortalEnter(EntityPortalEnterEvent event) {
        if (event.getEntity() instanceof Player || !portals.contains(event.getPortalType().name())) return;
        if (!exempt.isEmpty() && exempt.contains(event.getEntity().getType().name())) return;

        // Check the entrance before the server looks up the exit. An existing portal
        // ticket alone must not allow the return trip to refresh the opposite ticket.
        Location source = event.getLocation();
        if (allowEndExit && event.getPortalType() == PortalType.ENDER
                && source.getWorld().getEnvironment() == World.Environment.THE_END) return;
        if (!worlds.isEmpty() && !worlds.contains(source.getWorld().getName())) return;
        int x = source.getBlockX() >> 4;
        int z = source.getBlockZ() >> 4;
        for (Player player : source.getWorld().getPlayers()) {
            Location at = player.getLocation();
            int range = rangeChunks < 0 ? player.getSimulationDistance() : rangeChunks;
            if (Math.abs((at.getBlockX() >> 4) - x) <= range
                    && Math.abs((at.getBlockZ() >> 4) - z) <= range) return;
        }
        event.setCancelled(true);
    }
}
