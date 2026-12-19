package xyz.qincai.celeryutils.modules.spawn;

import io.papermc.paper.event.entity.EntityMoveEvent;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.PortalType;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.block.data.Directional;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Enemy;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.FallingBlock;
import org.bukkit.entity.Mob;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.event.*;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.AreaEffectCloudApplyEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.entity.EntityPortalEnterEvent;
import org.bukkit.event.entity.EntityPortalEvent;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.entity.PotionSplashEvent;
import org.bukkit.event.entity.LingeringPotionSplashEvent;
import org.bukkit.event.player.*;
import org.bukkit.event.world.PortalCreateEvent;
import org.bukkit.event.world.SpawnChangeEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectTypeCategory;
import org.bukkit.util.BoundingBox;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.Set;
import java.util.logging.Logger;
import java.util.function.Predicate;

import static org.bukkit.event.EventPriority.HIGHEST;
import static org.bukkit.event.EventPriority.MONITOR;

/** Protect the original world, storing only exceptions in the chunks that own them. */
public final class SpawnProtection implements Listener {
    private static final NamespacedKey INTERNAL_FALL = new NamespacedKey("celeryutils", "spawn_fall");
    private static final NamespacedKey CLOUD_ORIGIN_X = new NamespacedKey("celeryutils", "spawn_cloud_origin_x");
    private static final NamespacedKey CLOUD_ORIGIN_Z = new NamespacedKey("celeryutils", "spawn_cloud_origin_z");
    private Block fertilized;
    private long fertilizedTick;
    private final World world;
    private final Logger log;
    private final int radius;
    private final boolean fixedCenter;
    private int centerX, centerZ;
    private final String bypass, message;
    private final Predicate<Player> builderSession;
    private final Set<String> exceptions, breakable, usable;
    private final boolean hostileSpawns, portalSpawns, pvp, pvpBypass, spawnEggs, eggBypass;
    private final Set<String> hostileReasons;
    private final Set<String> preventMobEntry, preventMobExit;
    private final boolean blockPlayerTargets, blockMobTargets, blockMobPortalTravel;
    private final Map<Entity, Integer> portalAttempts = new WeakHashMap<>();
    private final boolean blockCrossPlayerMobDamage, blockInternalPlayerMobDamage;
    private final boolean terrain, placement, pistons, fluids, dispensers, falling, entities,
            growth, fire, explosions, portals, interactions;

    public SpawnProtection(World world, ConfigurationSection config, Logger log) {
        this(world, config, config, log);
    }

    public SpawnProtection(World world, ConfigurationSection config, ConfigurationSection area, Logger log) {
        this(world, config, area, log, player -> false);
    }

    public SpawnProtection(World world, ConfigurationSection config, ConfigurationSection area, Logger log, Predicate<Player> builderSession) {
        this.world = world;
        this.log = log;
        this.builderSession = builderSession;
        radius = area.getInt("radius", 16);
        fixedCenter = area.isSet("center.x") && area.isSet("center.z");
        if (fixedCenter) {
            centerX = area.getInt("center.x");
            centerZ = area.getInt("center.z");
        } else center();
        bypass = config.getString("bypass-permission", "celeryutils.spawn.bypass");
        message = config.getString("message", "");
        exceptions = Set.copyOf(area.getStringList("existing-blocks"));
        breakable = config.isList("always-breakable") ? Set.copyOf(config.getStringList("always-breakable"))
                : Set.of("DRAGON_EGG");
        usable = Set.copyOf(config.getStringList("usable-blocks"));
        hostileSpawns = config.getBoolean("block-hostile-spawns", true);
        hostileReasons = Set.copyOf(config.getStringList("hostile-spawn-reasons"));
        preventMobEntry = Set.copyOf(area.getStringList("prevent-mob-entry"));
        preventMobExit = Set.copyOf(area.getStringList("prevent-mob-exit"));
        blockMobPortalTravel = area.getBoolean("block-mob-portal-travel", true);
        blockPlayerTargets = area.getBoolean("block-cross-boundary-player-targets", false);
        blockMobTargets = area.getBoolean("block-cross-boundary-mob-targets", false);
        blockCrossPlayerMobDamage = area.getBoolean("block-cross-boundary-player-mob-damage", true);
        blockInternalPlayerMobDamage = area.getBoolean("block-internal-player-mob-damage", true);
        portalSpawns = config.getBoolean("block-portal-spawns", true);
        pvp = config.getBoolean("block-pvp", true);
        pvpBypass = config.getBoolean("bypass-pvp", true);
        spawnEggs = config.getBoolean("block-spawn-eggs", true);
        eggBypass = config.getBoolean("bypass-spawn-eggs", true);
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

    public boolean protects(World candidate) {
        return world == candidate;
    }

    public boolean checksTargets() {
        return blockPlayerTargets || blockMobTargets;
    }

    private boolean blockedTarget(Mob mob, LivingEntity target) {
        if (target == null || !(target instanceof Player && blockPlayerTargets
                || target instanceof Mob && blockMobTargets)) return false;
        Location from = mob.getLocation(), to = target.getLocation();
        return from != null && to != null && from.getWorld() == world && to.getWorld() == world
                && inside(from) != inside(to);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void target(EntityTargetLivingEntityEvent event) {
        if (event.getEntity() instanceof Mob mob && blockedTarget(mob, event.getTarget())) event.setCancelled(true);
    }

    /** Check loaded entities near the area, including targets acquired before a reload. */
    public void clearCrossBoundaryTargets() {
        if (!checksTargets()) return;
        double extent = (double) radius + 129;
        var bounds = new BoundingBox(centerX - extent, world.getMinHeight(), centerZ - extent,
                centerX + extent, world.getMaxHeight(), centerZ + extent);
        for (Entity entity : world.getNearbyEntities(bounds)) {
            if (entity instanceof Mob mob && blockedTarget(mob, mob.getTarget())) mob.setTarget(null);
        }
    }

    private void center() {
        Location spawn = world.getSpawnLocation();
        centerX = spawn.getBlockX();
        centerZ = spawn.getBlockZ();
    }

    @EventHandler
    public void moved(SpawnChangeEvent event) {
        if (event.getWorld() == world && !fixedCenter) center();
    }

    private boolean inside(Block b) {
        return b.getWorld() == world && inside(b.getX(), b.getZ());
    }

    private boolean inside(Location location) {
        return location != null && location.getWorld() == world && inside(location.getBlockX(), location.getBlockZ());
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void mobMove(EntityMoveEvent event) {
        if (!(event.getEntity() instanceof Mob mob) || !event.hasChangedBlock()) return;
        boolean from = inside(event.getFrom()), to = inside(event.getTo());
        String type = mob.getType().name();
        if ((!from && to && preventMobEntry.contains(type))
                || (from && !to && preventMobExit.contains(type))) event.setCancelled(true);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void mobPortalEnter(EntityPortalEnterEvent event) {
        if (!blockMobPortalTravel || !(event.getEntity() instanceof Mob)) return;
        if (inside(event.getLocation())) event.setCancelled(true);
        // Gateways can teleport directly without an EntityPortalEvent.
        else if (event.getPortalType() == PortalType.END_GATEWAY)
            portalAttempts.put(event.getEntity(), Bukkit.getCurrentTick());
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void mobPortal(EntityPortalEvent event) {
        if (blockMobPortalTravel && event.getEntity() instanceof Mob)
            portalAttempts.put(event.getEntity(), Bukkit.getCurrentTick());
    }

    @EventHandler(priority = HIGHEST)
    public void mobPortalTeleport(EntityTeleportEvent event) {
        if (!blockMobPortalTravel || !(event.getEntity() instanceof Mob)
                || event instanceof EntityPortalEvent) return;
        Integer tick = portalAttempts.remove(event.getEntity());
        if (!event.isCancelled() && tick != null && tick == Bukkit.getCurrentTick() && inside(event.getTo()))
            event.setCancelled(true);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void spawn(CreatureSpawnEvent event) {
        if (!(event.getEntity() instanceof Enemy) || event.getEntity().getWorld() != world) return;
        // Only intercept generation. Existing mobs can travel, transform and attack normally.
        boolean block = switch (event.getSpawnReason()) {
            case NETHER_PORTAL -> portalSpawns;
            case DISPENSE_EGG -> spawnEggs;
            default -> hostileSpawns && hostileReasons.contains(event.getSpawnReason().name());
        };
        if (block && inside(event.getLocation())) event.setCancelled(true);
    }

    private boolean protectedFight(Player attacker, Player target, Entity direct) {
        if (attacker.equals(target)) return false;
        if (!inside(target.getLocation()) && !inside(attacker.getLocation())
                && !(direct instanceof Projectile projectile && inside(projectile.getOrigin()))) return false;
        // Either participant can fight back. Bypass must not grant one-way immunity.
        return !pvpBypass || !(authorized(attacker) || authorized(target));
    }

    private Location attackOrigin(Player attacker, Entity direct) {
        if (direct instanceof Projectile projectile) {
            Location origin = projectile.getOrigin();
            if (origin != null) return origin;
        } else if (direct instanceof AreaEffectCloud cloud) {
            var data = cloud.getPersistentDataContainer();
            Integer x = data.get(CLOUD_ORIGIN_X, PersistentDataType.INTEGER);
            Integer z = data.get(CLOUD_ORIGIN_Z, PersistentDataType.INTEGER);
            if (x != null && z != null) return new Location(cloud.getWorld(), x, 0, z);
            return cloud.getLocation();
        }
        return attacker.getLocation();
    }

    private boolean protectedMob(Player attacker, Mob mob, Entity direct) {
        if (authorized(attacker)) return false;
        Location from = attackOrigin(attacker, direct), to = mob.getLocation();
        if (from == null || to == null || from.getWorld() != world || to.getWorld() != world) return false;
        boolean fromInside = inside(from), toInside = inside(to);
        return fromInside != toInside ? blockCrossPlayerMobDamage : fromInside && blockInternalPlayerMobDamage;
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void damage(EntityDamageEvent event) {
        var source = event.getDamageSource();
        if (event.getEntity() instanceof Mob target && source.getCausingEntity() instanceof Player attacker
                && protectedMob(attacker, target, source.getDirectEntity())) {
            event.setCancelled(true);
            return;
        }
        if (source.getCausingEntity() instanceof Mob mob && event.getEntity() instanceof LivingEntity target
                && (source.getDirectEntity() == mob || source.getDirectEntity() instanceof Projectile)
                && target.equals(mob.getTarget()) && blockedTarget(mob, target)) {
            event.setCancelled(true);
            mob.setTarget(null);
            return;
        }
        if (!pvp || !(event.getEntity() instanceof Player target) || target.getWorld() != world) return;
        if (source.getCausingEntity() instanceof Player attacker
                && protectedFight(attacker, target, source.getDirectEntity())) event.setCancelled(true);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void ignitePlayer(EntityCombustByEntityEvent event) {
        Entity source = event.getCombuster();
        Object owner = source instanceof Projectile projectile ? projectile.getShooter() : source;
        if (!(owner instanceof Player attacker)) return;
        if (event.getEntity() instanceof Mob mob && protectedMob(attacker, mob, source)
                || pvp && event.getEntity() instanceof Player target && target.getWorld() == world
                && protectedFight(attacker, target, source)) event.setCancelled(true);
    }

    private static boolean harmful(Collection<PotionEffect> effects) {
        return effects.stream().anyMatch(effect -> effect.getType().getCategory() == PotionEffectTypeCategory.HARMFUL);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void splash(PotionSplashEvent event) {
        var potion = event.getPotion();
        if (potion.getWorld() != world || !(potion.getShooter() instanceof Player attacker)
                || !harmful(potion.getEffects())) return;
        for (var entity : event.getAffectedEntities()) {
            if (entity instanceof Mob mob && protectedMob(attacker, mob, potion)
                    || pvp && entity instanceof Player target && protectedFight(attacker, target, potion)) event.setIntensity(entity, 0);
        }
    }

    @EventHandler(priority = MONITOR, ignoreCancelled = true)
    public void rememberCloudOrigin(LingeringPotionSplashEvent event) {
        var potion = event.getEntity();
        Location origin = potion.getOrigin();
        if (!(potion.getShooter() instanceof Player) || origin == null || origin.getWorld() != world) return;
        var data = event.getAreaEffectCloud().getPersistentDataContainer();
        data.set(CLOUD_ORIGIN_X, PersistentDataType.INTEGER, origin.getBlockX());
        data.set(CLOUD_ORIGIN_Z, PersistentDataType.INTEGER, origin.getBlockZ());
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void cloud(AreaEffectCloudApplyEvent event) {
        var cloud = event.getEntity();
        if (cloud.getWorld() != world || !(cloud.getSource() instanceof Player attacker)) return;
        var base = cloud.getBasePotionType();
        if (!harmful(cloud.getCustomEffects()) && (base == null || !harmful(base.getPotionEffects()))) return;
        event.getAffectedEntities().removeIf(entity -> entity instanceof Mob mob && protectedMob(attacker, mob, cloud)
                || pvp && entity instanceof Player target && protectedFight(attacker, target, cloud));
    }

    private boolean inside(int x, int z) {
        return Math.abs((long) x - centerX) <= radius && Math.abs((long) z - centerZ) <= radius;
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
        return player != null && bypass != null && !bypass.isBlank()
                && (player.hasPermission(bypass + ".full")
                || player.hasPermission(bypass) && builderSession.test(player));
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

    private boolean protectedTerrain(Block b) {
        return terrain && inside(b) && !breakable.contains(b.getType().name()) && !playerPlaced(b);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void mine(BlockBreakEvent event) {
        if (protectedTerrain(event.getBlock())) deny(event, event.getPlayer());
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
            Player player = event.getPlayer();
            if (authorized(player)) return;
            deny(event, player);
            if (event instanceof BlockMultiPlaceEvent multi) {
                for (BlockState state : multi.getReplacedBlockStates()) correct(player, state);
            } else correct(player, event.getBlockReplacedState());
            Block against = event.getBlockAgainst();
            boolean replaced = against != null && (against.equals(event.getBlockPlaced())
                    || event instanceof BlockMultiPlaceEvent multi && multi.getReplacedBlockStates().stream()
                    .anyMatch(state -> against.equals(state.getBlock())));
            if (against != null && !replaced) correct(player, against);
        }
    }

    private void correct(Player player, Block block) {
        player.sendBlockChange(block.getLocation(), block.getBlockData());
    }

    private void correct(Player player, BlockState state) {
        if (state != null) player.sendBlockChange(state.getLocation(), state.getBlockData());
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
        if (event.getClickedBlock() == null) return;
        Block b = event.getClickedBlock();
        if (event.getAction() == Action.LEFT_CLICK_BLOCK) {
            if (!authorized(event.getPlayer()) && protectedTerrain(b)) {
                deny(event, event.getPlayer());
                correct(event.getPlayer(), b);
            }
            return;
        }
        if (event.getAction() == Action.RIGHT_CLICK_BLOCK && event.hasItem()
                && event.getMaterial().name().endsWith("_SPAWN_EGG")
                && (inside(b) || destination(b, event.getBlockFace()))) {
            if (spawnEggs && !(eggBypass && authorized(event.getPlayer()))) event.setCancelled(true);
            if (spawnEggs || !inside(b) || b.getType().isAir() || !b.getType().isInteractable()) return;
        }
        if (event.getAction() == Action.RIGHT_CLICK_BLOCK && event.hasItem() && placement
                && !authorized(event.getPlayer()) && event.getMaterial().isBlock()
                && !event.getMaterial().isEdible() && event.useItemInHand() != Event.Result.DENY
                && (event.getPlayer().isSneaking() || !b.getType().isInteractable()
                    && !(inside(b) && interactions && publicBlock(b)))) {
            Block target = b.isReplaceable() ? b : b.getRelative(event.getBlockFace());
            if (inside(target)) {
                deny(event, event.getPlayer());
                correct(event.getPlayer(), b);
                if (!target.equals(b)) correct(event.getPlayer(), target);
                return;
            }
        }
        if (!interactions || !inside(b)) return;
        if (authorized(event.getPlayer())) return;
        boolean trample = event.getAction() == Action.PHYSICAL
                && (b.getType() == Material.FARMLAND || b.getType() == Material.TURTLE_EGG);
        boolean publicBlock = publicBlock(b);
        if (event.getAction() == Action.RIGHT_CLICK_BLOCK && event.hasItem() && event.getMaterial().isEdible()
                && (!publicBlock || event.getPlayer().isSneaking())) {
            // Let the client continue to eating without using the block or planting the food.
            event.setUseInteractedBlock(Event.Result.DENY);
            if (event.useItemInHand() != Event.Result.DENY) event.setUseItemInHand(Event.Result.ALLOW);
            return;
        }
        if (trample || (event.getAction() == Action.RIGHT_CLICK_BLOCK && !publicBlock && !playerPlaced(b))) {
            deny(event, event.getPlayer());
        } else if (event.getAction() == Action.RIGHT_CLICK_BLOCK && publicBlock) {
            // Open the facility but do not let an item alter it (axes, dyes, spawn eggs, etc.).
            event.setUseItemInHand(Event.Result.DENY);
        }
    }

    private boolean publicBlock(Block block) {
        String type = block.getType().name();
        return usable.contains(type) || type.endsWith("_FENCE_GATE")
                || type.endsWith("_DOOR") && !type.equals("IRON_DOOR");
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
        boolean starts = inside(from);
        if (from.getType() == Material.DRAGON_EGG ? falling && (starts || enters) : fluids && starts != enters)
            event.setCancelled(true);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void absorb(SpongeAbsorbEvent event) {
        if (!fluids || event.getBlock().getWorld() != world) return;
        boolean source = inside(event.getBlock());
        for (BlockState state : event.getBlocks()) {
            if (source != inside(state.getX(), state.getZ())) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void dispense(BlockDispenseEvent event) {
        Block b = event.getBlock();
        if (!dispensers || b.getWorld() != world || Math.abs(b.getX() - centerX) > radius + 1
                || Math.abs(b.getZ() - centerZ) > radius + 1) return;
        if (b.getBlockData() instanceof Directional d && inside(b) != destination(b, d.getFacing()))
            event.setCancelled(true);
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
        boolean source = inside(base);
        if (event instanceof BlockPistonExtendEvent && source != destination(base, move)) {
            event.setCancelled(true);
            return;
        }
        for (Block b : blocks) {
            if (inside(b) != source || destination(b, move) != source) {
                event.setCancelled(true);
                return;
            }
        }
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void change(EntityChangeBlockEvent event) {
        Block b = event.getBlock();
        if (b.getWorld() != world) return;
        if (!(event.getEntity() instanceof FallingBlock entity)) {
            if (entities && inside(b) && !(event.getEntity() instanceof Player player && authorized(player)))
                event.setCancelled(true);
            return;
        }
        if (!falling) return;
        // Tag the actual takeoff, not the entity's spawn point after a portal transfer.
        Material type = entity.getBlockData().getMaterial();
        if (event.getTo() != type) {
            if (inside(b)) {
                if (type == Material.DRAGON_EGG) event.setCancelled(true);
                else entity.getPersistentDataContainer().set(INTERNAL_FALL, PersistentDataType.STRING, world.getUID().toString());
            } else entity.getPersistentDataContainer().remove(INTERNAL_FALL);
            return;
        }
        if (inside(b) == world.getUID().toString().equals(entity.getPersistentDataContainer().get(INTERNAL_FALL, PersistentDataType.STRING))) return;
        // Cancelling landing discards the entity, so recover its item first.
        if (entity.getDropItem() || type == Material.DRAGON_EGG) {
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

    // Protect internal landings. Only an incoming fallback landing should be removable.
    @EventHandler(priority = MONITOR, ignoreCancelled = true)
    public void landed(EntityChangeBlockEvent event) {
        Block b = event.getBlock();
        if (inside(b) && event.getEntity() instanceof FallingBlock entity
                && event.getTo() == entity.getBlockData().getMaterial()) {
            if (world.getUID().toString().equals(entity.getPersistentDataContainer().get(INTERNAL_FALL, PersistentDataType.STRING))) clear(b);
            else b.getChunk().getPersistentDataContainer().set(key(b), PersistentDataType.STRING, event.getTo().name());
        }
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void form(BlockFormEvent event) {
        if (!inside(event.getBlock())) return;
        if (event instanceof EntityBlockFormEvent form && form.getEntity() instanceof Player player
                && authorized(player)) return;
        boolean liquid = event.getBlock().isLiquid() || event instanceof EntityBlockFormEvent;
        if (liquid ? fluids : growth) event.setCancelled(true);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void spread(BlockSpreadEvent event) {
        if (inside(event.getBlock()) && (event.getSource().getType() == Material.FIRE ? fire : growth)) event.setCancelled(true);
    }

    // Crops fire an anonymous grow event before the player-bearing fertilize event.
    @EventHandler(priority = MONITOR, ignoreCancelled = true)
    public void boneMeal(PlayerInteractEvent event) {
        if (!growth || event.getAction() != Action.RIGHT_CLICK_BLOCK || event.getMaterial() != Material.BONE_MEAL
                || event.useItemInHand() == Event.Result.DENY || event.getClickedBlock() == null
                || !inside(event.getClickedBlock()) || !authorized(event.getPlayer())) return;
        fertilized = event.getClickedBlock();
        fertilizedTick = world.getGameTime();
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void grow(BlockGrowEvent event) {
        if (!growth || !inside(event.getBlock())) return;
        if (event.getBlock().equals(fertilized) && fertilizedTick == world.getGameTime()) {
            fertilized = null;
            return;
        }
        event.setCancelled(true);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void tree(StructureGrowEvent event) {
        if (growth && touches(event.getBlocks()) && !authorized(event.getPlayer())) event.setCancelled(true);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void fertilize(BlockFertilizeEvent event) {
        if (growth && touches(event.getBlocks()) && !authorized(event.getPlayer())) event.setCancelled(true);
    }

    @EventHandler(priority = HIGHEST, ignoreCancelled = true)
    public void ignite(BlockIgniteEvent event) {
        if (fire && inside(event.getBlock()) && !authorized(event.getPlayer())) event.setCancelled(true);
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
        if (!portals || event.getWorld() != world || !touches(event.getBlocks())) return;
        // The End arrival platform is rebuilt when players enter; blocking it can strand them.
        if (event.getReason() == PortalCreateEvent.CreateReason.END_PLATFORM) return;
        if (event.getReason() == PortalCreateEvent.CreateReason.FIRE
                && event.getEntity() instanceof Player player && authorized(player)) return;
        event.setCancelled(true);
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
