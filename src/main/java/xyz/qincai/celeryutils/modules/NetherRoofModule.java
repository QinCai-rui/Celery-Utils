package xyz.qincai.celeryutils.modules;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.vehicle.VehicleMoveEvent;
import org.bukkit.plugin.Plugin;
import xyz.qincai.celeryutils.api.CeleryModule;
import xyz.qincai.celeryutils.ModuleConfigs;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

public final class NetherRoofModule implements CeleryModule, Listener {
    private final int roofY;
    private final String bypass;
    private final Set<String> worlds, unsafeFloors;
    private final Plugin plugin;
    private final Map<UUID, Location> lastSafe = new HashMap<>();
    private boolean enabled;

    public NetherRoofModule(Plugin plugin) {
        this.plugin = plugin;
        var config = ModuleConfigs.read(plugin, getName());
        roofY = config.getInt("roof-y", 128);
        bypass = config.getString("bypass-permission", "");
        worlds = Set.copyOf(config.getStringList("worlds"));
        unsafeFloors = config.isList("unsafe-floors") ? Set.copyOf(config.getStringList("unsafe-floors"))
                : Set.of("MAGMA_BLOCK", "CACTUS", "CAMPFIRE", "SOUL_CAMPFIRE");
    }

    @Override public String getName() { return "nether-roof"; }
    @Override public boolean isEnabled() { return enabled; }

    @Override
    public boolean initialize() {
        Bukkit.getPluginManager().registerEvents(this, plugin);
        enabled = true;
        Bukkit.getOnlinePlayers().forEach(this::checkPosition);
        return true;
    }

    @Override
    public void disable() {
        enabled = false;
        HandlerList.unregisterAll(this);
        lastSafe.clear();
    }

    private boolean roof(Location at) {
        return at.getY() >= roofY && at.getWorld().getEnvironment() == World.Environment.NETHER
                && (worlds.isEmpty() || worlds.contains(at.getWorld().getName()));
    }

    private boolean safe(Location at) {
        World world = at.getWorld();
        int x = at.getBlockX(), y = at.getBlockY(), z = at.getBlockZ();
        if (y <= world.getMinHeight() || y >= roofY || !world.isChunkLoaded(x >> 4, z >> 4)) {
            return false;
        }
        if (!world.getBlockAt(x, y, z).isEmpty() || !world.getBlockAt(x, y + 1, z).isEmpty()) {
            return false;
        }
        Block floor = world.getBlockAt(x, y - 1, z);
        if (floor.isEmpty()) return false;
        Material type = floor.getType();
        return !unsafeFloors.contains(type.name())
                && floor.getCollisionShape().getBoundingBoxes().stream().anyMatch(box ->
                    box.getMinX() <= 0.2 && box.getMaxX() >= 0.8
                    && box.getMinZ() <= 0.2 && box.getMaxZ() >= 0.8 && box.getMaxY() == 1);
    }

    private void remember(Player player, Location at) {
        if (at.getWorld().getEnvironment() == World.Environment.NETHER && safe(at)) {
            lastSafe.put(player.getUniqueId(), at.toBlockLocation().add(0.5, 0, 0.5));
        }
    }

    private Location previous(Player player, Location at) {
        Location saved = lastSafe.get(player.getUniqueId());
        if (saved != null && saved.getWorld() == at.getWorld() && safe(saved)) {
            return saved.clone();
        }
        return null;
    }

    private Location destination(Player player, Location at) {
        Location previous = previous(player, at);
        if (previous != null) return previous;
        if (!at.getWorld().isChunkLoaded(at.getBlockX() >> 4, at.getBlockZ() >> 4)) return null;
        // A player may have logged out on the roof before the module was enabled.
        Location below = at.toBlockLocation().add(0.5, 0, 0.5);
        for (int y = Math.min(roofY, at.getWorld().getMaxHeight() - 1) - 1; y > at.getWorld().getMinHeight(); y--) {
            below.setY(y);
            if (safe(below)) return below;
        }
        return null;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent event) {
        Location to = event.getTo();
        if (to == null || !roof(to)) return;
        if (!bypass.isBlank() && event.getPlayer().hasPermission(bypass)) return;
        Location from = event.getFrom();
        if (roof(from)) {
            Location target = destination(event.getPlayer(), from);
            if (target != null) {
                event.setTo(target);
                return;
            }
        } else if (!(event instanceof PlayerTeleportEvent) && !safe(from)) {
            // Cancelling a jump can leave the player suspended inside bedrock.
            Location target = previous(event.getPlayer(), from);
            if (target != null) {
                event.setTo(target);
                return;
            }
        }
        event.setCancelled(true);
    }

    // Bukkit dispatches teleports and portals through separate handler lists.
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        onMove(event);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPortal(PlayerPortalEvent event) {
        onMove(event);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void track(PlayerMoveEvent event) {
        if (event.getTo() != null && event.hasChangedBlock()) remember(event.getPlayer(), event.getTo());
    }

    private void checkPosition(Player player) {
        if (!bypass.isBlank() && player.hasPermission(bypass)) return;
        Location at = player.getLocation();
        if (!roof(at)) {
            remember(player, at);
            return;
        }
        Location target = destination(player, at);
        if (target != null) {
            player.leaveVehicle();
            if (player.teleport(target)) player.setFallDistance(0);
        }
    }

    private void checkNextTick(Player player) {
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (enabled && player.isOnline()) checkPosition(player);
        });
    }

    @EventHandler
    public void onJoin(PlayerJoinEvent event) {
        checkNextTick(event.getPlayer());
    }

    @EventHandler
    public void onRespawn(PlayerRespawnEvent event) {
        lastSafe.remove(event.getPlayer().getUniqueId());
        checkNextTick(event.getPlayer());
    }

    @EventHandler
    public void onWorldChange(PlayerChangedWorldEvent event) {
        checkNextTick(event.getPlayer());
    }

    @EventHandler
    public void onVehicleMove(VehicleMoveEvent event) {
        if (!roof(event.getTo())) return;
        for (var passenger : event.getVehicle().getPassengers()) {
            if (passenger instanceof Player player) checkNextTick(player);
        }
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        lastSafe.remove(event.getPlayer().getUniqueId());
    }
}
