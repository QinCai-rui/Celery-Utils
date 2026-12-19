package xyz.qincai.celeryutils.modules;

import com.destroystokyo.paper.event.entity.ThrownEggHatchEvent;
import java.util.UUID;
import java.util.function.Predicate;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.TileState;
import org.bukkit.entity.Egg;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import org.bukkit.event.entity.EntityBreedEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityDropItemEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityTransformEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.event.entity.SpawnerSpawnEvent;
import org.bukkit.event.entity.TrialSpawnerSpawnEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketEntityEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.persistence.PersistentDataHolder;
import org.bukkit.persistence.PersistentDataType;

/** Keep the source on the mob itself, independent of session, chunk and world. */
final class BuilderMobs implements Listener {
    private static final NamespacedKey MARK = new NamespacedKey("celeryutils", "builder_mob");
    private final Predicate<Player> building;
    private Use pending;

    BuilderMobs(Predicate<Player> building) {
        this.building = building;
    }

    private static boolean marked(PersistentDataHolder holder) {
        return holder != null && holder.getPersistentDataContainer().has(MARK, PersistentDataType.BYTE);
    }

    private static void mark(PersistentDataHolder holder) {
        holder.getPersistentDataContainer().set(MARK, PersistentDataType.BYTE, (byte) 1);
    }

    private static void markMob(Entity entity) {
        if (!(entity instanceof Mob)) return;
        mark(entity);
        entity.getPassengers().forEach(BuilderMobs::markMob);
    }

    // Paper fires the spawn synchronously after use, but does not expose the user
    // on CreatureSpawnEvent. Match the latest action, never the nearest builder.
    private record Use(int tick, UUID world, int x, int y, int z, SpawnReason reason, int reach) {
        boolean matches(SpawnReason cause, Location at) {
            return reason == cause && world.equals(at.getWorld().getUID())
                    && Math.abs(x - at.getBlockX()) <= reach && Math.abs(z - at.getBlockZ()) <= reach
                    && Math.abs(y - at.getBlockY()) <= reach;
        }
    }

    private void remember(Location at, SpawnReason reason, int reach) {
        pending = new Use(Bukkit.getCurrentTick(), at.getWorld().getUID(),
                at.getBlockX(), at.getBlockY(), at.getBlockZ(), reason, reach);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void use(PlayerInteractEvent event) {
        if (event.getAction() != Action.RIGHT_CLICK_BLOCK && event.getAction() != Action.RIGHT_CLICK_AIR) return;
        pending = null;
        if (!building.test(event.getPlayer()) || event.useItemInHand() == Event.Result.DENY) return;
        var block = event.getClickedBlock();
        Material item = event.getMaterial();
        if (item.name().endsWith("_SPAWN_EGG")) {
            // Water use can arrive as a right click in air.
            if (block == null) block = event.getPlayer().getTargetBlockExact(6, org.bukkit.FluidCollisionMode.SOURCE_ONLY);
            if (block != null) remember(block.getLocation(), SpawnReason.SPAWNER_EGG, 1);
        } else if (block != null && (item == Material.CARVED_PUMPKIN || item == Material.JACK_O_LANTERN
                || item == Material.WITHER_SKELETON_SKULL)) {
            remember(block.getRelative(event.getBlockFace()).getLocation(),
                    item == Material.WITHER_SKELETON_SKULL ? SpawnReason.BUILD_WITHER : SpawnReason.BUILD_IRONGOLEM, 3);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void launch(ProjectileLaunchEvent event) {
        if (event.getEntity() instanceof Egg egg && egg.getShooter() instanceof Player player
                && building.test(player)) mark(egg);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void hatch(ThrownEggHatchEvent event) {
        pending = null;
        if (event.isHatching() && marked(event.getEgg())) remember(event.getEgg().getLocation(), SpawnReason.EGG, 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void bucket(PlayerBucketEmptyEvent event) {
        pending = null;
        if (building.test(event.getPlayer())) remember(event.getBlock().getLocation(), SpawnReason.BUCKET, 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void spawn(CreatureSpawnEvent event) {
        if (pending == null || pending.tick() != Bukkit.getCurrentTick()) {
            pending = null;
            return;
        }
        SpawnReason reason = event.getSpawnReason();
        // Copper golems were added after the minimum supported Paper API.
        if (reason == SpawnReason.BUILD_SNOWMAN || reason.name().equals("BUILD_COPPERGOLEM"))
            reason = SpawnReason.BUILD_IRONGOLEM;
        if (!pending.matches(reason, event.getLocation())) return;
        // A thrown egg can hatch multiple chicks in the same call.
        if (reason != SpawnReason.EGG) pending = null;
        markMob(event.getEntity());
    }

    private static boolean hatchable(Material type) {
        return type == Material.TURTLE_EGG || type == Material.SNIFFER_EGG || type == Material.FROGSPAWN;
    }

    // Eggs can hatch after a restart and have no tile entity of their own.
    private static NamespacedKey eggKey(Block block) {
        return new NamespacedKey("celeryutils", "builder_egg/" + (block.getX() & 15)
                + "/" + block.getY() + "/" + (block.getZ() & 15));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void place(BlockPlaceEvent event) {
        Block block = event.getBlockPlaced();
        Material type = block.getType();
        if (hatchable(type)) {
            var data = block.getChunk().getPersistentDataContainer();
            if (building.test(event.getPlayer())) data.set(eggKey(block), PersistentDataType.BYTE, (byte) 1);
            else if (!hatchable(event.getBlockReplacedState().getType())) data.remove(eggKey(block));
        } else if ((type == Material.SPAWNER || type == Material.TRIAL_SPAWNER) && building.test(event.getPlayer())) {
            var tile = (TileState) block.getState();
            mark(tile);
            tile.update();
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void breakEgg(BlockBreakEvent event) {
        Block block = event.getBlock();
        if (hatchable(block.getType())) block.getChunk().getPersistentDataContainer().remove(eggKey(block));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void hatchBlock(BlockFadeEvent event) {
        Block block = event.getBlock();
        if (!hatchable(block.getType()) || hatchable(event.getNewState().getType())) return;
        pending = null;
        var data = block.getChunk().getPersistentDataContainer();
        if (!data.has(eggKey(block), PersistentDataType.BYTE)) return;
        data.remove(eggKey(block));
        remember(block.getLocation(), SpawnReason.EGG, 1);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void spawner(SpawnerSpawnEvent event) {
        if (marked(event.getSpawner())) markMob(event.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void trial(TrialSpawnerSpawnEvent event) {
        if (marked(event.getTrialSpawner())) markMob(event.getEntity());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void transform(EntityTransformEvent event) {
        if (marked(event.getEntity())) event.getTransformedEntities().forEach(BuilderMobs::markMob);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void breed(EntityBreedEvent event) {
        if (marked(event.getMother()) || marked(event.getFather())) {
            markMob(event.getEntity());
            event.setExperience(0);
        }
    }

    // Vanilla buckets discard the entity's persistent data when released.
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void capture(PlayerBucketEntityEvent event) {
        if (marked(event.getEntity())) event.setCancelled(true);
    }

    // Don't let a mob that cannot drop gear swallow a survival player's items.
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void pickup(EntityPickupItemEvent event) {
        if (event.getEntity() instanceof Mob mob && marked(mob)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void drop(EntityDropItemEvent event) {
        if (event.getEntity() instanceof Mob mob && marked(mob)) event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void death(EntityDeathEvent event) {
        if (event.getEntity() instanceof Mob mob && marked(mob)) {
            event.getDrops().clear();
            event.setDroppedExp(0);
        }
    }
}
