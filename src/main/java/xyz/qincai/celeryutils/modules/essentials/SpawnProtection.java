package xyz.qincai.celeryutils.modules.essentials;

import net.kyori.adventure.text.Component;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.Directional;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.*;
import org.bukkit.event.world.PortalCreateEvent;
import org.bukkit.event.world.SpawnChangeEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.util.List;
import java.util.Set;
import java.util.logging.Logger;

import static org.bukkit.event.EventPriority.HIGHEST;
import static org.bukkit.event.EventPriority.MONITOR;

/** Protect the original world, storing only exceptions in the chunks that own them. */
public final class SpawnProtection implements Listener {
    private final World world;
    private final Logger log;
    private final int radius;
    private int centerX, centerZ;
    private final String bypass, message;
    private final Set<String> exceptions, breakable, usable;
    private final boolean terrain, placement, pistons, fluids, dispensers, falling, entities,
            growth, fire, explosions, portals, interactions;

    public SpawnProtection(World world, ConfigurationSection config, Logger log) {
        this.world = world;
        this.log = log;
        radius = config.getInt("radius", 16);
        center();
        bypass = config.getString("bypass-permission", "celeryutils.spawn.bypass");
        message = config.getString("message", "");
        exceptions = Set.copyOf(config.getStringList("existing-blocks"));
        breakable = config.isList("always-breakable") ? Set.copyOf(config.getStringList("always-breakable"))
                : Set.of("DRAGON_EGG");
        usable = Set.copyOf(config.getStringList("usable-blocks"));
        terrain = config.getBoolean("protect-terrain", true);
        placement = config.getBoolean("prevent-placement", true);
        pistons = config.getBoolean("block-pistons", true);
        fluids = config.getBoolean("block-fluids", true);
        dispensers = config.getBoolean("block-dispensers", true);
        falling = config.getBoolean("block-falling-blocks", true);
        entities = config.getBoolean("block-entity-changes", true);
        growth = config.getBoolean("block-growth", true);
        fire = config.getBoolean("block-fire", true);
        explosions = config.getBoolean("block-explosions", true);
        portals = config.getBoolean("block-portal-creation", true);
        interactions = config.getBoolean("block-interactions", true);
    }

    private void center() {
        Location spawn = world.getSpawnLocation();
        centerX = spawn.getBlockX();
        centerZ = spawn.getBlockZ();
    }

    @EventHandler
    public void moved(SpawnChangeEvent event) {
        if (event.getWorld() == world) center();
    }

    private boolean inside(Block b) {
        return b.getWorld() == world && inside(b.getX(), b.getZ());
    }

    private boolean inside(int x, int z) {
        return Math.abs(x - centerX) <= radius && Math.abs(z - centerZ) <= radius;
    }

    private boolean destination(Block b, BlockFace direction) {
        return b.getWorld() == world && inside(b.getX() + direction.getModX(), b.getZ() + direction.getModZ());
    }

    private boolean touches(List<BlockState> changes) {
        for (var state : changes) {
            if (state.getWorld() == world && inside(state.getX(), state.getZ())) return true;
        }
        return false;
    }

    private void deny(Cancellable event, Player player) {
        if (authorized(player)) return;
        event.setCancelled(true);
        if (!message.isEmpty()) player.sendActionBar(Component.text(message));
    }

    private boolean authorized(Player player) {
        return !bypass.isBlank() && player.hasPermission(bypass);
    }

    private static NamespacedKey key(Block b) {
        return new NamespacedKey("celeryutils", "removable/" + (b.getX() & 15) + "/" + b.getY() + "/" + (b.getZ() & 15));
    }

    private static NamespacedKey oldKey(Block b) {
        return new NamespacedKey("celeryutils", "placed/" + (b.getX() & 15) + "/" + b.getY() + "/" + (b.getZ() & 15));
    }

    private boolean playerPlaced(Block b) {
        String type = b.getType().name();
        if (!exceptions.isEmpty() && exceptions.contains(b.getX() + " " + b.getY() + " " + b.getZ() + " " + type)) return true;
        return type.equals(b.getChunk().getPersistentDataContainer().get(key(b), PersistentDataType.STRING));
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void mine(BlockBreakEvent event) {
        Block b = event.getBlock();
        if (terrain && inside(b) && !breakable.contains(b.getType().name()) && !playerPlaced(b)) {
            deny(event, event.getPlayer());
        }
    }

    @EventHandler(priority = MONITOR, ignoreCancelled = true)
    public void forget(BlockBreakEvent event) {
        Block b = event.getBlock();
        if (inside(b)) clear(b);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void place(BlockPlaceEvent event) {
        if (placement && (inside(event.getBlockPlaced())
                || event instanceof BlockMultiPlaceEvent multi && touches(multi.getReplacedBlockStates()))) {
            deny(event, event.getPlayer());
        }
    }

    @EventHandler(priority = MONITOR, ignoreCancelled = true)
    public void remember(BlockPlaceEvent event) {
        if (!event.canBuild()) return;
        if (event instanceof BlockMultiPlaceEvent multi) {
            for (BlockState state : multi.getReplacedBlockStates()) record(state.getBlock(), event.getPlayer());
        } else record(event.getBlockPlaced(), event.getPlayer());
    }

    private void clear(Block b) {
        var data = b.getChunk().getPersistentDataContainer();
        data.remove(key(b));
        data.remove(oldKey(b));
    }

    private void record(Block b, Player player) {
        if (!inside(b)) return;
        clear(b);
        if (!authorized(player)) mark(b);
    }

    private void mark(Block b) {
        if (inside(b)) b.getChunk().getPersistentDataContainer().set(key(b), PersistentDataType.STRING, b.getType().name());
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void interact(PlayerInteractEvent event) {
        if (!interactions || event.getClickedBlock() == null) return;
        Block b = event.getClickedBlock();
        if (!inside(b)) return;
        if (authorized(event.getPlayer())) return;
        boolean trample = event.getAction() == Action.PHYSICAL
                && (b.getType() == Material.FARMLAND || b.getType() == Material.TURTLE_EGG);
        String type = b.getType().name();
        boolean publicBlock = usable.contains(type) || type.endsWith("_FENCE_GATE")
                || type.endsWith("_DOOR") && !type.equals("IRON_DOOR");
        if (trample || (event.getAction() == Action.RIGHT_CLICK_BLOCK && !publicBlock && !playerPlaced(b))) {
            deny(event, event.getPlayer());
        } else if (event.getAction() == Action.RIGHT_CLICK_BLOCK && publicBlock) {
            // Open the facility but do not let an item alter it (axes, dyes, spawn eggs, etc.).
            event.setUseItemInHand(Event.Result.DENY);
        }
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void fill(PlayerBucketFillEvent event) {
        if (fluids && inside(event.getBlock())) deny(event, event.getPlayer());
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void empty(PlayerBucketEmptyEvent event) {
        if (fluids && inside(event.getBlock())) deny(event, event.getPlayer());
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void flow(BlockFromToEvent event) {
        // Paper also uses this event for egg teleportation. Keep an existing egg still for mining.
        Block from = event.getBlock();
        if (from.getWorld() != world) return;
        boolean enters = event.getFace() == BlockFace.SELF ? inside(event.getToBlock()) : destination(from, event.getFace());
        if (inside(from) || enters) {
            if (from.getType() == Material.DRAGON_EGG ? falling : fluids) event.setCancelled(true);
        }
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void fluidLevel(FluidLevelChangeEvent event) {
        if (fluids && inside(event.getBlock())) event.setCancelled(true);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void absorb(SpongeAbsorbEvent event) {
        if (fluids && touches(event.getBlocks())) event.setCancelled(true);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void dispense(BlockDispenseEvent event) {
        Block b = event.getBlock();
        if (!dispensers || b.getWorld() != world || Math.abs(b.getX() - centerX) > radius + 1
                || Math.abs(b.getZ() - centerZ) > radius + 1) return;
        if (inside(b) || b.getBlockData() instanceof Directional d && destination(b, d.getFacing())) event.setCancelled(true);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void extend(BlockPistonExtendEvent event) {
        if (pistons) piston(event, event.getBlocks());
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void retract(BlockPistonRetractEvent event) {
        if (pistons) piston(event, event.getBlocks());
    }

    private void piston(BlockPistonEvent event, List<Block> blocks) {
        Block base = event.getBlock();
        if (base.getWorld() != world) return;
        // Paper reports the movement direction (toward the base for a sticky pull).
        BlockFace move = event.getDirection();
        if (inside(base) || event instanceof BlockPistonExtendEvent && destination(base, move)) {
            event.setCancelled(true);
            return;
        }
        for (Block b : blocks) {
            if (inside(b) || destination(b, move)) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void change(EntityChangeBlockEvent event) {
        Block b = event.getBlock();
        if (!inside(b)) return;
        if (!(event.getEntity() instanceof FallingBlock entity)) {
            if (entities) event.setCancelled(true);
            return;
        }
        if (!falling) return;
        // The same event fires at takeoff (replacing the source with air/fluid).
        // Cancelling that leaves the original intact. Cancelling landing discards the entity.
        Material type = entity.getBlockData().getMaterial();
        if (event.getTo() == type && (entity.getDropItem() || type == Material.DRAGON_EGG)) {
            if (!type.isItem()) {
                log.warning("No item for " + type + " at " + b.getLocation() + "; allowing removable landing");
                return;
            }
            var item = world.dropItem(b.getLocation().add(0.5, 0.1, 0.5), ItemStack.of(type));
            if (!item.isValid()) {
                log.warning("Item drop rejected for " + type + " at " + b.getLocation() + "; allowing landing");
                return;
            }
        }
        event.setCancelled(true);
    }

    // A plugin may veto item creation. Keep a fallback landing removable, never both block and item.
    @EventHandler(priority = MONITOR, ignoreCancelled = true)
    public void landed(EntityChangeBlockEvent event) {
        Block b = event.getBlock();
        if (inside(b) && event.getEntity() instanceof FallingBlock entity
                && event.getTo() == entity.getBlockData().getMaterial()) {
            b.getChunk().getPersistentDataContainer().set(key(b), PersistentDataType.STRING, event.getTo().name());
        }
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void form(BlockFormEvent event) {
        if (!inside(event.getBlock())) return;
        boolean liquid = event.getBlock().isLiquid() || event instanceof EntityBlockFormEvent;
        if (liquid ? fluids : growth) event.setCancelled(true);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void spread(BlockSpreadEvent event) {
        if (inside(event.getBlock()) && (event.getSource().getType() == Material.FIRE ? fire : growth)) event.setCancelled(true);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void grow(BlockGrowEvent event) {
        if (growth && inside(event.getBlock())) event.setCancelled(true);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void tree(StructureGrowEvent event) {
        if (growth && touches(event.getBlocks())) event.setCancelled(true);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void fertilize(BlockFertilizeEvent event) {
        if (growth && touches(event.getBlocks())) event.setCancelled(true);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void ignite(BlockIgniteEvent event) {
        if (fire && inside(event.getBlock())) event.setCancelled(true);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void burn(BlockBurnEvent event) {
        if (fire && inside(event.getBlock())) event.setCancelled(true);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void fade(BlockFadeEvent event) {
        if (terrain && inside(event.getBlock()) && event.getBlock().getType() != Material.FIRE) event.setCancelled(true);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void decay(LeavesDecayEvent event) {
        if (terrain && inside(event.getBlock())) event.setCancelled(true);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void portal(PortalCreateEvent event) {
        if (portals && event.getWorld() == world && touches(event.getBlocks())) event.setCancelled(true);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void explode(EntityExplodeEvent event) {
        if (explosions && event.getLocation().getWorld() == world) event.blockList().removeIf(this::inside);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void explode(BlockExplodeEvent event) {
        if (explosions && event.getBlock().getWorld() == world) event.blockList().removeIf(this::inside);
    }
}
