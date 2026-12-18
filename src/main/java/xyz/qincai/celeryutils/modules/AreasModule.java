package xyz.qincai.celeryutils.modules;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.*;
import org.bukkit.plugin.Plugin;
import xyz.qincai.celeryutils.ModuleConfigs;
import xyz.qincai.celeryutils.api.CeleryModule;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

public final class AreasModule implements CeleryModule, Listener {
    record Area(String world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                boolean noPushing, boolean noFallDamage, boolean allowBuild) {
        boolean contains(Location location) {
            if (location == null || location.getWorld() == null) return false;
            World actual = location.getWorld();
            boolean sameWorld = switch (world) {
                case "primary" -> !Bukkit.getWorlds().isEmpty() && actual.equals(Bukkit.getWorlds().getFirst());
                case "nether" -> actual.getEnvironment() == World.Environment.NETHER;
                case "end" -> actual.getEnvironment() == World.Environment.THE_END;
                default -> world.equals(actual.getName());
            };
            if (!sameWorld) return false;
            int x = location.getBlockX(), y = location.getBlockY(), z = location.getBlockZ();
            return x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z <= maxZ;
        }
    }

    private final Plugin plugin;
    private final CollisionControl collisions;
    private final Set<UUID> noPushPlayers;
    private final List<Area> areas = new ArrayList<>();
    private boolean enabled;

    public AreasModule(Plugin plugin, CollisionControl collisions, Set<UUID> noPushPlayers) {
        this.plugin = plugin;
        this.collisions = collisions;
        this.noPushPlayers = noPushPlayers;
    }

    @Override public String getName() { return "areas"; }
    @Override public boolean isEnabled() { return enabled; }

    @Override public boolean initialize() {
        ConfigurationSection section = ModuleConfigs.read(plugin, "areas").getConfigurationSection("areas");
        if (section != null) for (String name : section.getKeys(false)) {
            ConfigurationSection a = section.getConfigurationSection(name);
            if (a == null || !a.isString("world") || a.getString("world", "").isBlank()
                    || !List.of("min.x", "min.y", "min.z", "max.x", "max.y", "max.z").stream().allMatch(a::isInt)
                    || a.getInt("min.x") > a.getInt("max.x") || a.getInt("min.y") > a.getInt("max.y")
                    || a.getInt("min.z") > a.getInt("max.z")) {
                plugin.getLogger().warning("Invalid area " + name + "; skipping");
                continue;
            }
            areas.add(new Area(a.getString("world"), a.getInt("min.x"), a.getInt("min.y"), a.getInt("min.z"),
                    a.getInt("max.x"), a.getInt("max.y"), a.getInt("max.z"),
                    a.getBoolean("disable-player-pushing"), a.getBoolean("disable-fall-damage"), a.getBoolean("allow-build", false)));
        }
        enabled = true;
        Bukkit.getPluginManager().registerEvents(this, plugin);
        Bukkit.getOnlinePlayers().forEach(p -> update(p, p.getLocation()));
        return true;
    }

    @Override public void disable() {
        enabled = false;
        HandlerList.unregisterAll(this);
        Bukkit.getOnlinePlayers().forEach(p -> collisions.release(p, this));
        noPushPlayers.clear();
        areas.clear();
    }

    public boolean allowsBuild(Location location) {
        return enabled && areas.stream().anyMatch(a -> a.allowBuild() && a.contains(location));
    }

    void update(Player player, Location location) {
        if (areas.stream().anyMatch(a -> a.noPushing() && a.contains(location))) {
            noPushPlayers.add(player.getUniqueId());
            collisions.acquire(player, this);
        } else {
            noPushPlayers.remove(player.getUniqueId());
            collisions.release(player, this);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void move(PlayerMoveEvent event) {
        if (event.hasChangedBlock()) update(event.getPlayer(), event.getTo());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void teleport(PlayerTeleportEvent event) { update(event.getPlayer(), event.getTo()); }

    @EventHandler public void join(PlayerJoinEvent event) { update(event.getPlayer(), event.getPlayer().getLocation()); }
    @EventHandler public void quit(PlayerQuitEvent event) {
        noPushPlayers.remove(event.getPlayer().getUniqueId());
        collisions.release(event.getPlayer(), this);
    }
    @EventHandler public void respawn(PlayerRespawnEvent event) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (enabled && event.getPlayer().isOnline()) update(event.getPlayer(), event.getPlayer().getLocation());
        });
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void damage(EntityDamageEvent event) {
        if (event.getCause() == EntityDamageEvent.DamageCause.FALL && event.getEntity() instanceof Player player
                && areas.stream().anyMatch(a -> a.noFallDamage() && a.contains(player.getLocation()))) event.setCancelled(true);
    }
}
