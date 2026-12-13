package xyz.qincai.celeryutils.modules;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.PortalType;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPortalEnterEvent;
import org.bukkit.plugin.Plugin;
import xyz.qincai.celeryutils.api.CeleryModule;

public final class ChunkLoaderModule implements CeleryModule, Listener {
    private final Plugin plugin;
    private boolean enabled;

    public ChunkLoaderModule(Plugin plugin) {
        this.plugin = plugin;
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
        if (event.getEntity() instanceof Player || event.getPortalType() == PortalType.CUSTOM) return;

        // Check the entrance before the server looks up the exit. An existing portal
        // ticket alone must not allow the return trip to refresh the opposite ticket.
        Location source = event.getLocation();
        int x = source.getBlockX() >> 4;
        int z = source.getBlockZ() >> 4;
        for (Player player : source.getWorld().getPlayers()) {
            Location at = player.getLocation();
            int range = player.getSimulationDistance();
            if (Math.abs((at.getBlockX() >> 4) - x) <= range
                    && Math.abs((at.getBlockZ() >> 4) - z) <= range) return;
        }
        event.setCancelled(true);
    }
}
