package xyz.qincai.celeryutils.modules.spawn;

import io.papermc.paper.event.entity.EntityMoveEvent;
import org.bukkit.*;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.BlockState;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.damage.DamageSource;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Snowman;
import org.bukkit.entity.PigZombie;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.Villager;
import org.bukkit.event.block.*;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPortalEnterEvent;
import org.bukkit.event.entity.EntityPortalEvent;
import org.bukkit.event.entity.EntityTeleportEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.world.SpawnChangeEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.event.world.PortalCreateEvent;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.lang.ref.Reference;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SpawnProtectionTest {
    private final World world = mock(World.class);
    private final Player player = mock(Player.class);
    private final YamlConfiguration config = new YamlConfiguration();
    private SpawnProtection protection;

    @BeforeEach void setup() {
        when(world.getSpawnLocation()).thenReturn(new Location(world, -80, 65, -64));
        config.set("existing-blocks", List.of("-69 34 -48 GRAVEL"));
        config.set("hostile-spawn-reasons", List.of("NATURAL", "SPAWNER"));
        protection = new SpawnProtection(world, config, Logger.getAnonymousLogger());
    }

    @Test void configuredBypassAndFullPermissionControlActualMiningAcrossSessions() {
        config.set("bypass-permission", "custom.bypass");
        var session = new AtomicBoolean();
        protection = new SpawnProtection(world, config, config, Logger.getAnonymousLogger(), p -> session.get());
        var stone = block(-80, 65, -64, Material.STONE);
        var chunk = mock(Chunk.class);
        when(stone.getChunk()).thenReturn(chunk);
        when(chunk.getPersistentDataContainer()).thenReturn(mock(PersistentDataContainer.class));
        for (boolean base : List.of(false, true)) for (boolean full : List.of(false, true))
            for (boolean admin : List.of(false, true)) for (boolean builder : List.of(false, true))
                for (boolean active : List.of(false, true)) {
                    when(player.hasPermission("custom.bypass")).thenReturn(base);
                    when(player.hasPermission("custom.bypass.full")).thenReturn(full);
                    when(player.hasPermission("celeryutils.admin")).thenReturn(admin);
                    when(player.hasPermission("celeryutils.loadout")).thenReturn(builder);
                    session.set(active);
                    var event = new BlockBreakEvent(stone, player);
                    protection.mine(event);
                    assertEquals(!(full || base && active), event.isCancelled());
                }
        config.set("bypass-permission", " ");
        protection = new SpawnProtection(world, config, config, Logger.getAnonymousLogger(), p -> true);
        when(player.hasPermission(" ")).thenReturn(true);
        when(player.hasPermission(" .full")).thenReturn(true);
        var event = new BlockBreakEvent(stone, player);
        protection.mine(event);
        assertTrue(event.isCancelled());
    }

    @Test void mobPortalsProtectEntrancesAndResolvedArrivals() {
        var mob = mock(Mob.class);
        var otherWorld = mock(World.class);
        var edge = new Location(world, -64, 80, -64);
        var outside = new Location(world, -63, 80, -64);
        var remote = new Location(otherWorld, -64, 80, -64);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getCurrentTick).thenReturn(10);
            for (var type : PortalType.values()) {
                var entry = new EntityPortalEnterEvent(mob, edge, type);
                protection.mobPortalEnter(entry);
                assertTrue(entry.isCancelled());
                var outsideEntry = new EntityPortalEnterEvent(mob, outside, type);
                protection.mobPortalEnter(outsideEntry);
                assertFalse(outsideEntry.isCancelled());
            }
            var initial = new EntityPortalEvent(mob, remote, outside);
            protection.mobPortal(initial);
            assertFalse(initial.isCancelled());
            var arrival = new EntityTeleportEvent(mob, remote, edge);
            protection.mobPortalTeleport(arrival);
            assertTrue(arrival.isCancelled());
            var unrelated = new EntityTeleportEvent(mob, remote, edge);
            protection.mobPortalTeleport(unrelated);
            assertFalse(unrelated.isCancelled());
            protection.mobPortal(new EntityPortalEvent(mob, remote, edge));
            var outsideArrival = new EntityTeleportEvent(mob, remote, outside);
            protection.mobPortalTeleport(outsideArrival);
            assertFalse(outsideArrival.isCancelled());
            protection.mobPortal(new EntityPortalEvent(mob, outside, edge));
            var differentWorld = new EntityTeleportEvent(mob, outside, remote);
            protection.mobPortalTeleport(differentWorld);
            assertFalse(differentWorld.isCancelled());
            protection.mobPortalEnter(new EntityPortalEnterEvent(mob, remote, PortalType.END_GATEWAY));
            var gateway = new EntityTeleportEvent(mob, remote, edge);
            protection.mobPortalTeleport(gateway);
            assertTrue(gateway.isCancelled());
            protection.mobPortal(new EntityPortalEvent(mob, remote, edge));
            bukkit.when(Bukkit::getCurrentTick).thenReturn(11);
            var later = new EntityTeleportEvent(mob, remote, edge);
            protection.mobPortalTeleport(later);
            assertFalse(later.isCancelled());
        }
    }

    @Test void mobPortalRuleCanBeDisabledAndDoesNotAffectOtherEntities() {
        var mob = mock(Mob.class);
        var item = mock(org.bukkit.entity.Item.class);
        var edge = new Location(world, -64, 80, -64);
        var outside = new Location(world, -63, 80, -64);
        for (var entity : List.of(item, player)) {
            var entry = new EntityPortalEnterEvent(entity, edge, PortalType.NETHER);
            protection.mobPortalEnter(entry);
            assertFalse(entry.isCancelled());
            protection.mobPortal(new EntityPortalEvent(entity, outside, edge));
            var arrival = new EntityTeleportEvent(entity, outside, edge);
            protection.mobPortalTeleport(arrival);
            assertFalse(arrival.isCancelled());
        }
        config.set("block-mob-portal-travel", false);
        protection = new SpawnProtection(world, config, Logger.getAnonymousLogger());
        var entry = new EntityPortalEnterEvent(mob, edge, PortalType.NETHER);
        protection.mobPortalEnter(entry);
        assertFalse(entry.isCancelled());
        protection.mobPortal(new EntityPortalEvent(mob, outside, edge));
        var arrival = new EntityTeleportEvent(mob, outside, edge);
        protection.mobPortalTeleport(arrival);
        assertFalse(arrival.isCancelled());
    }

    @Test void hostileGenerationIsSeparateFromPortalTravelAndPassiveSpawns() {
        var mob = mock(PigZombie.class);
        var villager = mock(Villager.class);
        var edge = new Location(world, -64, 100, -48);
        when(mob.getWorld()).thenReturn(world);
        when(mob.getLocation()).thenReturn(edge);
        when(villager.getWorld()).thenReturn(world);
        when(villager.getLocation()).thenReturn(edge);
        for (var reason : List.of(SpawnReason.NATURAL, SpawnReason.NETHER_PORTAL, SpawnReason.SPAWNER)) {
            var spawn = new CreatureSpawnEvent(mob, reason);
            protection.spawn(spawn);
            assertTrue(spawn.isCancelled());
        }
        var passive = new CreatureSpawnEvent(villager, SpawnReason.NATURAL);
        protection.spawn(passive);
        assertFalse(passive.isCancelled());
        var converted = new CreatureSpawnEvent(mob, SpawnReason.PIGLIN_ZOMBIFIED);
        protection.spawn(converted);
        assertFalse(converted.isCancelled());
        config.set("block-hostile-spawns", false);
        protection = new SpawnProtection(world, config, Logger.getAnonymousLogger());
        var natural = new CreatureSpawnEvent(mob, SpawnReason.NATURAL);
        var portal = new CreatureSpawnEvent(mob, SpawnReason.NETHER_PORTAL);
        protection.spawn(natural);
        protection.spawn(portal);
        assertFalse(natural.isCancelled());
        assertTrue(portal.isCancelled());
        when(mob.getLocation()).thenReturn(new Location(world, -63, 100, -48));
        var outside = new CreatureSpawnEvent(mob, SpawnReason.NETHER_PORTAL);
        protection.spawn(outside);
        assertFalse(outside.isCancelled());
    }

    @Test void mobMovementListsIndependentlyControlEachDirectionAndType() {
        var piglin = mock(PigZombie.class);
        when(piglin.getType()).thenReturn(org.bukkit.entity.EntityType.ZOMBIFIED_PIGLIN);
        var villager = mock(Villager.class);
        when(villager.getType()).thenReturn(org.bukkit.entity.EntityType.VILLAGER);
        var inside = new Location(world, -64, 80, -64);
        var outside = new Location(world, -63, 80, -64);
        var defaults = new EntityMoveEvent(piglin, outside, inside);
        protection.mobMove(defaults);
        assertFalse(defaults.isCancelled());
        config.set("prevent-mob-entry", List.of("ZOMBIFIED_PIGLIN"));
        config.set("prevent-mob-exit", List.of("VILLAGER"));
        protection = new SpawnProtection(world, config, Logger.getAnonymousLogger());
        var entry = new EntityMoveEvent(piglin, outside, inside);
        var exit = new EntityMoveEvent(piglin, inside, outside);
        var otherEntry = new EntityMoveEvent(villager, outside, inside);
        var otherExit = new EntityMoveEvent(villager, inside, outside);
        var within = new EntityMoveEvent(piglin, inside, new Location(world, -65, 80, -64));
        for (var event : List.of(entry, exit, otherEntry, otherExit, within)) protection.mobMove(event);
        assertTrue(entry.isCancelled());
        assertFalse(exit.isCancelled());
        assertFalse(otherEntry.isCancelled());
        assertTrue(otherExit.isCancelled());
        assertFalse(within.isCancelled());
    }

    @Test void targetRulesAreIndependentBidirectionalAndWorldSpecific() {
        var mob = mock(Snowman.class);
        var otherMob = mock(PigZombie.class);
        var otherWorld = mock(World.class);
        var inside = new Location(world, -64, 64, -64);
        var outside = new Location(world, -63, 64, -64);
        when(mob.getLocation()).thenReturn(inside);
        when(player.getLocation()).thenReturn(outside);
        when(otherMob.getLocation()).thenReturn(outside);
        var playerEvent = new EntityTargetLivingEntityEvent(mob, player, org.bukkit.event.entity.EntityTargetEvent.TargetReason.CLOSEST_PLAYER);
        protection.target(playerEvent);
        assertFalse(playerEvent.isCancelled());
        config.set("block-cross-boundary-player-targets", true);
        protection = new SpawnProtection(world, config, Logger.getAnonymousLogger());
        protection.target(playerEvent);
        assertTrue(playerEvent.isCancelled());
        when(mob.getLocation()).thenReturn(outside);
        when(player.getLocation()).thenReturn(inside);
        var reversePlayer = new EntityTargetLivingEntityEvent(mob, player, org.bukkit.event.entity.EntityTargetEvent.TargetReason.CLOSEST_PLAYER);
        protection.target(reversePlayer);
        assertTrue(reversePlayer.isCancelled());
        when(mob.getLocation()).thenReturn(inside);
        when(player.getLocation()).thenReturn(outside);
        var mobEvent = new EntityTargetLivingEntityEvent(mob, otherMob, org.bukkit.event.entity.EntityTargetEvent.TargetReason.CLOSEST_ENTITY);
        protection.target(mobEvent);
        assertFalse(mobEvent.isCancelled());
        config.set("block-cross-boundary-player-targets", false);
        config.set("block-cross-boundary-mob-targets", true);
        protection = new SpawnProtection(world, config, Logger.getAnonymousLogger());
        var reverse = new EntityTargetLivingEntityEvent(otherMob, mob, org.bukkit.event.entity.EntityTargetEvent.TargetReason.CLOSEST_ENTITY);
        protection.target(mobEvent);
        protection.target(reverse);
        assertTrue(mobEvent.isCancelled());
        assertTrue(reverse.isCancelled());
        var allowedPlayer = new EntityTargetLivingEntityEvent(mob, player, org.bukkit.event.entity.EntityTargetEvent.TargetReason.CLOSEST_PLAYER);
        protection.target(allowedPlayer);
        assertFalse(allowedPlayer.isCancelled());
        when(otherMob.getLocation()).thenReturn(new Location(world, -65, 64, -64));
        var sameSide = new EntityTargetLivingEntityEvent(mob, otherMob, org.bukkit.event.entity.EntityTargetEvent.TargetReason.CLOSEST_ENTITY);
        protection.target(sameSide);
        assertFalse(sameSide.isCancelled());
        when(mob.getLocation()).thenReturn(outside);
        when(otherMob.getLocation()).thenReturn(new Location(world, -62, 64, -64));
        protection.target(sameSide);
        assertFalse(sameSide.isCancelled());
        when(otherMob.getLocation()).thenReturn(new Location(otherWorld, -64, 64, -64));
        protection.target(sameSide);
        assertFalse(sameSide.isCancelled());
    }

    @Test void periodicCheckClearsStaleTargetsAndPreservesSameSide() {
        config.set("block-cross-boundary-player-targets", true);
        config.set("block-cross-boundary-mob-targets", true);
        protection = new SpawnProtection(world, config, Logger.getAnonymousLogger());
        var insideMob = mock(Snowman.class);
        var outsideMob = mock(Mob.class);
        var sameSideMob = mock(Mob.class);
        var inside = new Location(world, -64, 64, -64);
        var outside = new Location(world, -63, 64, -64);
        when(insideMob.getLocation()).thenReturn(inside);
        when(outsideMob.getLocation()).thenReturn(outside);
        when(sameSideMob.getLocation()).thenReturn(inside);
        when(player.getLocation()).thenReturn(inside);
        when(insideMob.getTarget()).thenReturn(outsideMob);
        when(outsideMob.getTarget()).thenReturn(player);
        when(sameSideMob.getTarget()).thenReturn(player);
        when(world.getNearbyEntities(any(org.bukkit.util.BoundingBox.class)))
                .thenReturn(List.of(insideMob, outsideMob, sameSideMob));
        when(world.getMinHeight()).thenReturn(-64);
        when(world.getMaxHeight()).thenReturn(320);
        protection.clearCrossBoundaryTargets();
        verify(insideMob).setTarget(null);
        verify(outsideMob).setTarget(null);
        verify(sameSideMob, never()).setTarget(null);
        config.set("block-cross-boundary-player-targets", false);
        config.set("block-cross-boundary-mob-targets", false);
        protection = new SpawnProtection(world, config, Logger.getAnonymousLogger());
        clearInvocations(world);
        protection.clearCrossBoundaryTargets();
        verify(world, never()).getNearbyEntities(any(org.bukkit.util.BoundingBox.class));
    }

    @Test void staleTargetDamageIsBlockedButUnrelatedDamageIsNot() {
        config.set("block-cross-boundary-player-targets", true);
        protection = new SpawnProtection(world, config, Logger.getAnonymousLogger());
        var mob = mock(Snowman.class);
        when(mob.getLocation()).thenReturn(new Location(world, -64, 64, -64));
        when(player.getLocation()).thenReturn(new Location(world, -63, 64, -64));
        when(player.getWorld()).thenReturn(world);
        when(mob.getTarget()).thenReturn(player);
        hit(mob, mob, true);
        verify(mob).setTarget(null);
        when(mob.getTarget()).thenReturn(null);
        hit(mob, mob, false);
    }

    @Test void spawnEggChecksApplyAcrossTheEdgeAndRespectConfiguredBypass() {
        var outside = block(-63, 65, -64, Material.STONE);
        var click = mock(PlayerInteractEvent.class);
        when(click.getPlayer()).thenReturn(player);
        when(click.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
        when(click.getClickedBlock()).thenReturn(outside);
        when(click.getBlockFace()).thenReturn(BlockFace.WEST);
        when(click.hasItem()).thenReturn(true);
        when(click.getMaterial()).thenReturn(Material.ZOMBIFIED_PIGLIN_SPAWN_EGG);
        protection.interact(click);
        verify(click).setCancelled(true);
        clearInvocations(click);
        when(player.hasPermission("celeryutils.spawn.bypass.full")).thenReturn(true);
        protection.interact(click);
        verify(click, never()).setCancelled(true);
        config.set("bypass-spawn-eggs", false);
        protection = new SpawnProtection(world, config, Logger.getAnonymousLogger());
        protection.interact(click);
        verify(click).setCancelled(true);
    }

    private void hit(Entity attacker, Entity direct, boolean blocked) {
        var event = mock(EntityDamageEvent.class);
        var source = mock(DamageSource.class);
        when(event.getEntity()).thenReturn(player);
        when(event.getDamageSource()).thenReturn(source);
        when(source.getCausingEntity()).thenReturn(attacker);
        when(source.getDirectEntity()).thenReturn(direct);
        protection.damage(event);
        verify(event, times(blocked ? 1 : 0)).setCancelled(true);
    }

    private void mobHit(Player attacker, Mob mob, Entity direct, boolean blocked) {
        var event = mock(EntityDamageEvent.class);
        var source = mock(DamageSource.class);
        when(event.getEntity()).thenReturn(mob);
        when(event.getDamageSource()).thenReturn(source);
        when(source.getCausingEntity()).thenReturn(attacker);
        when(source.getDirectEntity()).thenReturn(direct);
        protection.damage(event);
        verify(event, times(blocked ? 1 : 0)).setCancelled(true);
    }

    @Test void playerMobDamageRulesAreIndependentAndUseInclusiveWorldBounds() {
        var mob = mock(Mob.class);
        var otherWorld = mock(World.class);
        var inside = new Location(world, -64, 64, -64);
        var outside = new Location(world, -63, 64, -64);
        var remote = new Location(otherWorld, -64, 64, -64);
        config.set("block-pvp", false);
        for (boolean cross : List.of(false, true)) for (boolean internal : List.of(false, true)) {
            config.set("block-cross-boundary-player-mob-damage", cross);
            config.set("block-internal-player-mob-damage", internal);
            protection = new SpawnProtection(world, config, Logger.getAnonymousLogger());
            when(player.getLocation()).thenReturn(inside); when(mob.getLocation()).thenReturn(outside);
            mobHit(player, mob, player, cross);
            when(player.getLocation()).thenReturn(outside); when(mob.getLocation()).thenReturn(inside);
            mobHit(player, mob, player, cross);
            when(player.getLocation()).thenReturn(inside);
            mobHit(player, mob, player, internal);
            when(player.getLocation()).thenReturn(outside); when(mob.getLocation()).thenReturn(outside);
            mobHit(player, mob, player, false);
            when(mob.getLocation()).thenReturn(remote);
            mobHit(player, mob, player, false);
        }
        // Bukkit Location only holds a weak reference to its world.
        Reference.reachabilityFence(otherWorld);
    }

    @Test void authorizedPlayerBypassesMobDamageInBothDirectionsAndInside() {
        var mob = mock(Mob.class);
        var arrow = mock(Projectile.class);
        var inside = new Location(world, -64, 64, -64);
        var outside = new Location(world, -63, 64, -64);
        config.set("bypass-permission", "custom.bypass");
        config.set("block-pvp", false);
        config.set("bypass-pvp", false);
        protection = new SpawnProtection(world, config, Logger.getAnonymousLogger());
        when(player.hasPermission("custom.bypass.full")).thenReturn(true);
        for (var from : List.of(inside, outside)) for (var to : List.of(inside, outside)) {
            when(player.getLocation()).thenReturn(from);
            when(mob.getLocation()).thenReturn(to);
            when(arrow.getOrigin()).thenReturn(from);
            mobHit(player, mob, player, false);
            mobHit(player, mob, arrow, false);
        }
    }

    @Test void projectilesUseLaunchPositionEvenAfterPlayerMoves() {
        var mob = mock(Mob.class);
        var arrow = mock(Projectile.class);
        var inside = new Location(world, -64, 64, -64);
        var outside = new Location(world, -63, 64, -64);
        when(player.getLocation()).thenReturn(outside);
        when(mob.getLocation()).thenReturn(outside);
        when(arrow.getOrigin()).thenReturn(inside);
        mobHit(player, mob, arrow, true);
        when(player.getLocation()).thenReturn(inside);
        when(mob.getLocation()).thenReturn(inside);
        when(arrow.getOrigin()).thenReturn(outside);
        mobHit(player, mob, arrow, true);
        when(arrow.getOrigin()).thenReturn(inside);
        mobHit(player, mob, arrow, true);
        config.set("block-internal-player-mob-damage", false);
        protection = new SpawnProtection(world, config, Logger.getAnonymousLogger());
        mobHit(player, mob, arrow, false);
    }

    @Test void playerIgnitionFollowsMobRulesWithoutAffectingOtherIgnition() {
        var mob = mock(Mob.class);
        var arrow = mock(Projectile.class);
        when(player.getLocation()).thenReturn(new Location(world, -63, 64, -64));
        when(mob.getLocation()).thenReturn(new Location(world, -63, 64, -64));
        when(arrow.getShooter()).thenReturn(player);
        when(arrow.getOrigin()).thenReturn(new Location(world, -64, 64, -64));
        var event = mock(org.bukkit.event.entity.EntityCombustByEntityEvent.class);
        when(event.getCombuster()).thenReturn(arrow); when(event.getEntity()).thenReturn(mob);
        protection.ignitePlayer(event);
        verify(event).setCancelled(true);
        clearInvocations(event);
        when(arrow.getShooter()).thenReturn(null);
        protection.ignitePlayer(event);
        verify(event, never()).setCancelled(true);
    }

    @Test void harmlessPotionIsAllowedAndCloudDamageUsesStoredLaunchPosition() {
        var mob = mock(Mob.class);
        var outside = new Location(world, -63, 64, -64);
        var inside = new Location(world, -64, 64, -64);
        when(player.getLocation()).thenReturn(outside);
        when(mob.getLocation()).thenReturn(outside);
        var potion = mock(org.bukkit.entity.ThrownPotion.class);
        when(potion.getWorld()).thenReturn(world);
        when(potion.getShooter()).thenReturn(player);
        when(potion.getOrigin()).thenReturn(inside);
        when(potion.getEffects()).thenReturn(List.of());
        var splash = mock(org.bukkit.event.entity.PotionSplashEvent.class);
        when(splash.getPotion()).thenReturn(potion);
        when(splash.getAffectedEntities()).thenReturn(List.of(mob));
        protection.splash(splash);
        verify(splash, never()).setIntensity(any(), anyDouble());

        var cloud = mock(org.bukkit.entity.AreaEffectCloud.class);
        var data = mock(PersistentDataContainer.class);
        var values = new java.util.HashMap<NamespacedKey, Integer>();
        when(cloud.getPersistentDataContainer()).thenReturn(data);
        doAnswer(i -> values.put(i.getArgument(0), i.getArgument(2))).when(data)
                .set(any(), eq(PersistentDataType.INTEGER), anyInt());
        when(data.get(any(), eq(PersistentDataType.INTEGER))).thenAnswer(i -> values.get(i.getArgument(0)));
        var create = mock(org.bukkit.event.entity.LingeringPotionSplashEvent.class);
        when(create.getEntity()).thenReturn(potion);
        when(create.getAreaEffectCloud()).thenReturn(cloud);
        protection.rememberCloudOrigin(create);
        when(cloud.getWorld()).thenReturn(world);
        mobHit(player, mob, cloud, true);
    }

    @Test void spawnStopsPvpBothWaysButNotMobsOrSelfDamage() {
        var edge = new Location(world, -64, 60, -48);
        var outside = new Location(world, -63, 60, -48);
        var attacker = mock(Player.class);
        var mob = mock(PigZombie.class);
        var arrow = mock(Projectile.class);
        when(player.getWorld()).thenReturn(world);
        when(player.getLocation()).thenReturn(edge);
        when(attacker.getLocation()).thenReturn(outside);
        hit(attacker, attacker, true);
        hit(attacker, arrow, true);
        hit(mob, mob, false);
        hit(mob, arrow, false);
        hit(player, player, false);
        when(player.getLocation()).thenReturn(outside);
        hit(attacker, attacker, false);
        when(arrow.getOrigin()).thenReturn(edge);
        hit(attacker, arrow, true);
        when(attacker.getLocation()).thenReturn(edge);
        hit(attacker, attacker, true);
        when(attacker.hasPermission("celeryutils.spawn.bypass.full")).thenReturn(true);
        hit(attacker, attacker, false);
        when(attacker.hasPermission("celeryutils.spawn.bypass.full")).thenReturn(false);
        when(player.hasPermission("celeryutils.spawn.bypass.full")).thenReturn(true);
        hit(attacker, arrow, false);
        config.set("bypass-pvp", false);
        protection = new SpawnProtection(world, config, Logger.getAnonymousLogger());
        hit(attacker, attacker, true);
        config.set("block-pvp", false);
        protection = new SpawnProtection(world, config, Logger.getAnonymousLogger());
        hit(attacker, attacker, false);
    }

    private Block block(int x, int y, int z, Material material) {
        Block b = mock(Block.class);
        when(b.getWorld()).thenReturn(world);
        when(b.getX()).thenReturn(x);
        when(b.getY()).thenReturn(y);
        when(b.getZ()).thenReturn(z);
        when(b.getType()).thenReturn(material);
        return b;
    }

    private boolean protectedFromMining(Block b) {
        var event = new BlockBreakEvent(b, player);
        protection.mine(event);
        return event.isCancelled();
    }

    private void checkUse(Block b, boolean allowed) {
        var click = mock(PlayerInteractEvent.class);
        when(click.getPlayer()).thenReturn(player);
        when(click.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
        when(click.getClickedBlock()).thenReturn(b);
        protection.interact(click);
        if (allowed) verify(click, never()).setCancelled(anyBoolean());
        else verify(click).setCancelled(true);
    }

    @Test void bothHalvesOfExistingChestOpenWithoutGrantingPlacementOrBucketAccess() {
        config.set("existing-blocks", List.of("-86 65 -77 CHEST", "-85 65 -77 CHEST"));
        protection = new SpawnProtection(world, config, Logger.getAnonymousLogger());
        var chest = block(-86, 65, -77, Material.CHEST);
        checkUse(chest, true);
        checkUse(block(-85, 65, -77, Material.CHEST), true);
        var place = mock(BlockPlaceEvent.class);
        when(place.getPlayer()).thenReturn(player);
        when(place.getBlockPlaced()).thenReturn(chest);
        protection.place(place);
        verify(place).setCancelled(true);
        var empty = mock(PlayerBucketEmptyEvent.class);
        when(empty.getPlayer()).thenReturn(player);
        when(empty.getBlock()).thenReturn(chest);
        protection.empty(empty);
        verify(empty).setCancelled(true);

        var chunk = mock(Chunk.class);
        var data = mock(PersistentDataContainer.class);
        when(chunk.getPersistentDataContainer()).thenReturn(data);
        when(chest.getChunk()).thenReturn(chunk);
        when(chest.getZ()).thenReturn(-76);
        checkUse(chest, false);
        when(chest.getZ()).thenReturn(-77);
        when(chest.getType()).thenReturn(Material.BARREL);
        checkUse(chest, false);
    }

    private void checkMiningClick(Block block, boolean denied) {
        var click = mock(PlayerInteractEvent.class);
        when(click.getPlayer()).thenReturn(player);
        when(click.getAction()).thenReturn(Action.LEFT_CLICK_BLOCK);
        when(click.getClickedBlock()).thenReturn(block);
        protection.interact(click);
        verify(click, times(denied ? 1 : 0)).setCancelled(true);
        verify(player, times(denied ? 1 : 0)).sendBlockChange(block.getLocation(), block.getBlockData());
        clearInvocations(player);
        assertEquals(denied, protectedFromMining(block));
    }

    @Test void earlyMiningMatchesBreakProtectionAndCorrectsTheClient() {
        var stone = block(-80, 65, -64, Material.STONE);
        var chunk = mock(Chunk.class);
        var data = mock(PersistentDataContainer.class);
        when(stone.getChunk()).thenReturn(chunk);
        when(chunk.getPersistentDataContainer()).thenReturn(data);
        when(stone.getLocation()).thenReturn(new Location(world, -80, 65, -64));
        when(stone.getBlockData()).thenReturn(mock(org.bukkit.block.data.BlockData.class));
        checkMiningClick(stone, true);
        when(player.hasPermission("celeryutils.spawn.bypass.full")).thenReturn(true);
        checkMiningClick(stone, false);
        when(player.hasPermission("celeryutils.spawn.bypass.full")).thenReturn(false);
        when(data.get(any(), eq(PersistentDataType.STRING))).thenReturn("STONE");
        checkMiningClick(stone, false);
        when(data.get(any(), eq(PersistentDataType.STRING))).thenReturn(null);
        checkMiningClick(block(-69, 34, -48, Material.GRAVEL), false);
        checkMiningClick(block(-80, 65, -64, Material.DRAGON_EGG), false);
        checkMiningClick(block(-63, 65, -64, Material.STONE), false);
        config.set("protect-terrain", false);
        protection = new SpawnProtection(world, config, Logger.getAnonymousLogger());
        checkMiningClick(stone, false);
    }

    @Test void oldWorldExceptionIsSpecificToPositionAndMaterial() {
        var b = block(-69, 34, -48, Material.GRAVEL);
        assertFalse(protectedFromMining(b));
        when(b.getType()).thenReturn(Material.STONE);
        var chunk = mock(Chunk.class);
        when(b.getChunk()).thenReturn(chunk);
        var data = mock(PersistentDataContainer.class);
        when(chunk.getPersistentDataContainer()).thenReturn(data);
        assertTrue(protectedFromMining(b));
        when(player.hasPermission("celeryutils.spawn.bypass.full")).thenReturn(true);
        assertFalse(protectedFromMining(b));
    }

    @Test void nonBypassPlacementSurvivesReloadButStaffReplacementIsProtected() {
        var b = block(-96, -63, -80, Material.STONE);
        var chunk = mock(Chunk.class);
        var data = mock(PersistentDataContainer.class);
        when(b.getChunk()).thenReturn(chunk);
        when(chunk.getPersistentDataContainer()).thenReturn(data);
        var entries = new java.util.HashMap<NamespacedKey, String>();
        doAnswer(i -> entries.put(i.getArgument(0), i.getArgument(2)))
                .when(data).set(any(), eq(PersistentDataType.STRING), anyString());
        when(data.get(any(), eq(PersistentDataType.STRING))).thenAnswer(i -> entries.get(i.getArgument(0)));
        doAnswer(i -> entries.remove(i.getArgument(0))).when(data).remove(any());
        var place = mock(BlockPlaceEvent.class);
        when(place.getPlayer()).thenReturn(player);
        when(place.getBlockPlaced()).thenReturn(b);
        when(place.canBuild()).thenReturn(true);
        protection.place(place);
        verify(place).setCancelled(true);
        assertTrue(protectedFromMining(b));
        // A non-bypass placement is permitted when placement protection is disabled.
        protection.remember(place);
        protection = new SpawnProtection(world, config, Logger.getAnonymousLogger());
        assertFalse(protectedFromMining(b));
        checkUse(b, true);
        when(b.getY()).thenReturn(-62);
        assertTrue(protectedFromMining(b));
        checkUse(b, false);
        when(b.getY()).thenReturn(-63);
        when(player.hasPermission("celeryutils.spawn.bypass.full")).thenReturn(true);
        protection.remember(place);
        when(player.hasPermission("celeryutils.spawn.bypass.full")).thenReturn(false);
        assertTrue(protectedFromMining(b));
        checkUse(b, false);
        assertTrue(entries.isEmpty());
    }

    @Test void oldMarkersDoNotMakeStaffBlocksRemovable() {
        var b = block(-80, 65, -64, Material.STONE);
        var chunk = mock(Chunk.class);
        var data = mock(PersistentDataContainer.class);
        when(b.getChunk()).thenReturn(chunk);
        when(chunk.getPersistentDataContainer()).thenReturn(data);
        when(data.get(eq(new NamespacedKey("celeryutils", "placed/0/65/0")), eq(PersistentDataType.STRING)))
                .thenReturn("STONE");
        assertTrue(protectedFromMining(b));
    }

    @Test void eatingDoesNotOpenProtectedContainersOrWarnThePlayer() {
        var chest = block(-80, 65, -64, Material.CHEST);
        var food = mock(Material.class);
        when(food.name()).thenReturn("BREAD");
        when(food.isEdible()).thenReturn(true);
        var click = mock(PlayerInteractEvent.class);
        when(click.getPlayer()).thenReturn(player);
        when(click.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
        when(click.getClickedBlock()).thenReturn(chest);
        when(click.hasItem()).thenReturn(true);
        when(click.getMaterial()).thenReturn(food);
        protection.interact(click);
        verify(click).setUseInteractedBlock(org.bukkit.event.Event.Result.DENY);
        verify(click).setUseItemInHand(org.bukkit.event.Event.Result.ALLOW);
        verify(click, never()).setCancelled(true);
    }

    @Test void publicDoorsGatesAndFacilitiesDenyHeldItemUse() {
        config.set("usable-blocks", List.of("CRAFTING_TABLE"));
        protection = new SpawnProtection(world, config, Logger.getAnonymousLogger());
        for (Material type : List.of(Material.OAK_DOOR, Material.OAK_FENCE_GATE, Material.CRAFTING_TABLE)) {
            var target = block(-80, 65, -64, type);
            var click = mock(PlayerInteractEvent.class);
            when(click.getPlayer()).thenReturn(player);
            when(click.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
            when(click.getClickedBlock()).thenReturn(target);
            protection.interact(click);
            verify(click, never()).setCancelled(true);
            verify(click).setUseItemInHand(org.bukkit.event.Event.Result.DENY);
        }
    }

    @Test void staffMultiPlacementClearsBothRemovableMarkers() {
        var first = block(-80, 65, -64, Material.OAK_DOOR);
        var second = block(-80, 66, -64, Material.OAK_DOOR);
        var chunk = mock(Chunk.class);
        var data = mock(PersistentDataContainer.class);
        when(chunk.getPersistentDataContainer()).thenReturn(data);
        when(first.getChunk()).thenReturn(chunk);
        when(second.getChunk()).thenReturn(chunk);
        var a = mock(BlockState.class);
        var b = mock(BlockState.class);
        when(a.getBlock()).thenReturn(first);
        when(b.getBlock()).thenReturn(second);
        var place = mock(BlockMultiPlaceEvent.class);
        when(place.canBuild()).thenReturn(true);
        when(place.getPlayer()).thenReturn(player);
        when(place.getReplacedBlockStates()).thenReturn(List.of(a, b));
        when(player.hasPermission("celeryutils.spawn.bypass.full")).thenReturn(true);
        protection.remember(place);
        verify(data).remove(new NamespacedKey("celeryutils", "removable/0/65/0"));
        verify(data).remove(new NamespacedKey("celeryutils", "removable/0/66/0"));
        verify(data, never()).set(any(), eq(PersistentDataType.STRING), anyString());
    }

    @Test void protectsSecondPartOfMultiPlacement() {
        var multi = mock(BlockMultiPlaceEvent.class);
        var second = mock(BlockState.class);
        when(second.getWorld()).thenReturn(world);
        when(second.getX()).thenReturn(-64);
        when(second.getZ()).thenReturn(-48);
        var outside = block(-63, 70, -48, Material.RED_BED);
        when(multi.getBlockPlaced()).thenReturn(outside);
        when(multi.getReplacedBlockStates()).thenReturn(List.of(second));
        when(multi.getPlayer()).thenReturn(player);
        protection.place(multi);
        verify(multi).setCancelled(true);
    }

    @Test void placementAcrossBoundaryCorrectsBothBlocks() {
        var clicked = block(-63, 65, -64, Material.STONE);
        var target = block(-64, 65, -64, Material.AIR);
        when(clicked.getRelative(BlockFace.WEST)).thenReturn(target);
        var clickedData = mock(org.bukkit.block.data.BlockData.class);
        var targetData = mock(org.bukkit.block.data.BlockData.class);
        var clickedLocation = new Location(world, -63, 65, -64);
        var targetLocation = new Location(world, -64, 65, -64);
        when(clicked.getLocation()).thenReturn(clickedLocation);
        when(target.getLocation()).thenReturn(targetLocation);
        when(clicked.getBlockData()).thenReturn(clickedData);
        when(target.getBlockData()).thenReturn(targetData);
        var click = mock(PlayerInteractEvent.class);
        when(click.getPlayer()).thenReturn(player);
        when(click.getClickedBlock()).thenReturn(clicked);
        when(click.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
        when(click.getBlockFace()).thenReturn(BlockFace.WEST);
        when(click.hasItem()).thenReturn(true);
        var held = mock(Material.class);
        when(held.isBlock()).thenReturn(true);
        when(held.name()).thenReturn("STONE");
        when(click.getMaterial()).thenReturn(held);
        var solid = mock(Material.class);
        when(clicked.getType()).thenReturn(solid);
        protection.interact(click);
        verify(click).setCancelled(true);
        verify(player).sendBlockChange(clickedLocation, clickedData);
        verify(player).sendBlockChange(targetLocation, targetData);
    }

    @Test void replaceableTargetRespectsPlacementSettingAndBypass() {
        var target = block(-80, 65, -64, Material.TALL_GRASS);
        when(target.isReplaceable()).thenReturn(true);
        var click = mock(PlayerInteractEvent.class);
        when(click.getPlayer()).thenReturn(player);
        when(click.getClickedBlock()).thenReturn(target);
        when(click.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
        when(click.hasItem()).thenReturn(true);
        var held = mock(Material.class);
        when(held.isBlock()).thenReturn(true);
        when(held.name()).thenReturn("STONE");
        when(click.getMaterial()).thenReturn(held);
        var grass = mock(Material.class);
        when(grass.name()).thenReturn("TALL_GRASS");
        when(target.getType()).thenReturn(grass);
        protection.interact(click);
        verify(click).setCancelled(true);
        verify(target, never()).getRelative(any(BlockFace.class));
        clearInvocations(click);
        when(player.hasPermission("celeryutils.spawn.bypass.full")).thenReturn(true);
        protection.interact(click);
        verify(click, never()).setCancelled(true);
        when(player.hasPermission("celeryutils.spawn.bypass.full")).thenReturn(false);
        config.set("prevent-placement", false);
        config.set("block-interactions", false);
        protection = new SpawnProtection(world, config, Logger.getAnonymousLogger());
        protection.interact(click);
        verify(click, never()).setCancelled(true);
    }

    @Test void publicFacilitiesAndFoodRemainUsable() {
        config.set("usable-blocks", List.of("CRAFTING_TABLE", "ENDER_CHEST"));
        protection = new SpawnProtection(world, config, Logger.getAnonymousLogger());
        for (Material type : List.of(Material.CRAFTING_TABLE, Material.ENDER_CHEST)) {
            var click = mock(PlayerInteractEvent.class);
            when(click.getPlayer()).thenReturn(player);
            var facility = block(-80, 65, -64, type);
            var facilityType = mock(Material.class);
            when(facilityType.name()).thenReturn(type.name());
            when(facilityType.isInteractable()).thenReturn(true);
            when(facility.getType()).thenReturn(facilityType);
            when(click.getClickedBlock()).thenReturn(facility);
            when(click.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
            when(click.hasItem()).thenReturn(true);
            var held = mock(Material.class);
            when(held.isBlock()).thenReturn(true);
            when(held.name()).thenReturn("STONE");
            when(click.getMaterial()).thenReturn(held);
            protection.interact(click);
            verify(click, never()).setCancelled(true);
            verify(click).setUseItemInHand(org.bukkit.event.Event.Result.DENY);
        }
        var click = mock(PlayerInteractEvent.class);
        when(click.getPlayer()).thenReturn(player);
        var farmland = block(-80, 65, -64, Material.FARMLAND);
        when(click.getClickedBlock()).thenReturn(farmland);
        when(click.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
        when(click.hasItem()).thenReturn(true);
        var carrot = mock(Material.class);
        when(carrot.name()).thenReturn("CARROT");
        when(carrot.isBlock()).thenReturn(true);
        when(carrot.isEdible()).thenReturn(true);
        when(click.getMaterial()).thenReturn(carrot);
        protection.interact(click);
        verify(click).setUseItemInHand(org.bukkit.event.Event.Result.ALLOW);
    }

    @Test void fallbackCorrectsReplacedStatesInsteadOfTentativeBlocks() {
        var placed = block(-80, 65, -64, Material.RED_BED);
        var first = mock(BlockState.class);
        var second = mock(BlockState.class);
        var firstLocation = new Location(world, -80, 65, -64);
        var secondLocation = new Location(world, -79, 65, -64);
        var firstData = mock(org.bukkit.block.data.BlockData.class);
        var secondData = mock(org.bukkit.block.data.BlockData.class);
        when(first.getLocation()).thenReturn(firstLocation);
        when(second.getLocation()).thenReturn(secondLocation);
        when(first.getBlockData()).thenReturn(firstData);
        when(second.getBlockData()).thenReturn(secondData);
        var event = mock(BlockMultiPlaceEvent.class);
        when(event.getBlockPlaced()).thenReturn(placed);
        when(event.getPlayer()).thenReturn(player);
        when(event.getReplacedBlockStates()).thenReturn(List.of(first, second));
        protection.place(event);
        verify(event).setCancelled(true);
        verify(player).sendBlockChange(firstLocation, firstData);
        verify(player).sendBlockChange(secondLocation, secondData);
        verify(placed, never()).getBlockData();
    }

    @Test void onlyBuildersCanGrowTreesIgniteAndLightPortals() {
        var sapling = block(-80, 65, -64, Material.OAK_SAPLING);
        var state = mock(BlockState.class);
        when(state.getWorld()).thenReturn(world);
        when(state.getX()).thenReturn(-80);
        when(state.getZ()).thenReturn(-64);
        var changes = List.of(state);
        var pos = new Location(world, -80, 65, -64);
        for (boolean bypass : List.of(false, true)) {
            when(player.hasPermission("celeryutils.spawn.bypass.full")).thenReturn(bypass);
            var tree = new StructureGrowEvent(pos, TreeType.TREE, true, player, changes);
            var meal = new BlockFertilizeEvent(sapling, player, changes);
            var fire = new BlockIgniteEvent(sapling, BlockIgniteEvent.IgniteCause.FLINT_AND_STEEL, player);
            var portal = new PortalCreateEvent(changes, world, player, PortalCreateEvent.CreateReason.FIRE);
            protection.tree(tree);
            protection.fertilize(meal);
            protection.ignite(fire);
            protection.portal(portal);
            assertEquals(!bypass, tree.isCancelled());
            assertEquals(!bypass, meal.isCancelled());
            assertEquals(!bypass, fire.isCancelled());
            assertEquals(!bypass, portal.isCancelled());
        }
        var natural = new StructureGrowEvent(pos, TreeType.TREE, false, null, changes);
        protection.tree(natural);
        assertTrue(natural.isCancelled());
        var spread = new BlockIgniteEvent(sapling, BlockIgniteEvent.IgniteCause.SPREAD, (Player) null);
        protection.ignite(spread);
        assertTrue(spread.isCancelled());
    }

    @Test void waterAndLavaStayOnTheirSideOfTheBoundary() {
        for (Material liquid : List.of(Material.WATER, Material.LAVA)) {
            var edge = block(-64, 70, -64, liquid);
            var outside = block(-63, 70, -64, liquid);
            for (var from : List.of(edge, outside)) {
                for (var face : List.of(BlockFace.WEST, BlockFace.EAST, BlockFace.DOWN)) {
                    var flow = new BlockFromToEvent(from, face);
                    protection.flow(flow);
                    assertEquals(from == edge ? face == BlockFace.EAST : face == BlockFace.WEST, flow.isCancelled());
                }
            }
        }
    }

    @Test void stopsPistonHeadsSideLoadsAndStickyPulls() {
        var inner = block(-66, 100, -64, Material.PISTON);
        var internal = new BlockPistonExtendEvent(inner, List.of(block(-65, 100, -64, Material.STONE)), BlockFace.EAST);
        protection.extend(internal);
        assertFalse(internal.isCancelled());
        var outward = new BlockPistonExtendEvent(inner, List.of(block(-64, 100, -64, Material.STONE)), BlockFace.EAST);
        protection.extend(outward);
        assertTrue(outward.isCancelled());
        var base = block(-63, 100, -64, Material.PISTON);
        var head = new BlockPistonExtendEvent(base, List.of(), BlockFace.WEST);
        protection.extend(head);
        assertTrue(head.isCancelled());
        var sideLoad = new BlockPistonExtendEvent(block(-61, 100, -64, Material.PISTON),
                List.of(base), BlockFace.WEST);
        protection.extend(sideLoad);
        assertTrue(sideLoad.isCancelled());
        var pull = new BlockPistonRetractEvent(block(-62, 100, -64, Material.STICKY_PISTON),
                List.of(block(-64, 100, -64, Material.STONE)), BlockFace.EAST);
        protection.retract(pull);
        assertTrue(pull.isCancelled());
    }

    @Test void worldSpawnMovesAndEggCanBeMinedWithoutTeleporting() {
        var egg = block(-80, 70, -64, Material.DRAGON_EGG);
        assertFalse(protectedFromMining(egg));
        var outside = block(-63, 90, -64, Material.WATER);
        var teleport = new BlockFromToEvent(egg, outside);
        protection.flow(teleport);
        assertTrue(teleport.isCancelled());
        var water = new BlockFromToEvent(outside, BlockFace.WEST);
        protection.flow(water);
        assertTrue(water.isCancelled());
        when(world.getSpawnLocation()).thenReturn(new Location(world, 120, 64, 120));
        protection.moved(new SpawnChangeEvent(world, new Location(world, -80, 65, -64)));
        var after = new BlockFromToEvent(outside, BlockFace.WEST);
        protection.flow(after);
        assertFalse(after.isCancelled());
        verify(outside, never()).getRelative(any(BlockFace.class));
    }
    @Test void fixedAreaHasInclusiveBoundsAndDoesNotFollowSpawn() {
        var area = new YamlConfiguration();
        area.set("center.x", -8); area.set("center.z", -4); area.set("radius", 32);
        protection = new SpawnProtection(world, config, area, Logger.getAnonymousLogger());
        var chunk = mock(Chunk.class);
        when(chunk.getPersistentDataContainer()).thenReturn(mock(PersistentDataContainer.class));
        for (int[] point : List.of(new int[]{-40, -36}, new int[]{24, 28}, new int[]{25, 28}, new int[]{24, 29})) {
            var b = block(point[0], 64, point[1], Material.STONE);
            when(b.getChunk()).thenReturn(chunk);
            assertEquals(point[0] <= 24 && point[1] <= 28, protectedFromMining(b));
        }
        when(world.getSpawnLocation()).thenReturn(new Location(world, 500, 64, 500));
        protection.moved(new SpawnChangeEvent(world, new Location(world, 0, 64, 0)));
        var b = block(-8, 64, -4, Material.STONE); when(b.getChunk()).thenReturn(chunk);
        assertTrue(protectedFromMining(b));
    }

    @Test void exceptionsArePerWorldAndEndPlatformCanRegenerate() {
        var area = new YamlConfiguration();
        area.set("radius", 16);
        var other = new SpawnProtection(world, config, area, Logger.getAnonymousLogger());
        var b = block(-69, 34, -48, Material.GRAVEL);
        var chunk = mock(Chunk.class); when(b.getChunk()).thenReturn(chunk);
        when(chunk.getPersistentDataContainer()).thenReturn(mock(PersistentDataContainer.class));
        var mine = new BlockBreakEvent(b, player); other.mine(mine);
        assertTrue(mine.isCancelled());
        var state = mock(BlockState.class);
        when(state.getWorld()).thenReturn(world); when(state.getX()).thenReturn(-80); when(state.getZ()).thenReturn(-64);
        var platform = new PortalCreateEvent(List.of(state), world, null, PortalCreateEvent.CreateReason.END_PLATFORM);
        other.portal(platform); assertFalse(platform.isCancelled());
        var portal = new PortalCreateEvent(List.of(state), world, null, PortalCreateEvent.CreateReason.NETHER_PAIR);
        other.portal(portal); assertTrue(portal.isCancelled());
    }

    @Test void fallingBlockFromAnotherProtectedWorldIsTreatedAsIncoming() {
        var destinationId = java.util.UUID.randomUUID();
        when(world.getUID()).thenReturn(destinationId);
        var falling = mock(org.bukkit.entity.FallingBlock.class);
        var data = mock(PersistentDataContainer.class);
        var blockData = mock(org.bukkit.block.data.BlockData.class);
        when(falling.getPersistentDataContainer()).thenReturn(data);
        when(falling.getBlockData()).thenReturn(blockData);
        when(blockData.getMaterial()).thenReturn(Material.SAND);
        when(data.get(eq(new NamespacedKey("celeryutils", "spawn_fall")), eq(PersistentDataType.STRING)))
                .thenReturn(java.util.UUID.randomUUID().toString());
        var event = new org.bukkit.event.entity.EntityChangeBlockEvent(falling, block(-80, 65, -64, Material.AIR), blockData);
        protection.change(event);
        assertTrue(event.isCancelled());
    }

}
