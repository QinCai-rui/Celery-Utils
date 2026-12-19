package xyz.qincai.celeryutils.modules;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.CreatureSpawner;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.entity.CreatureSpawnEvent.SpawnReason;
import org.bukkit.event.entity.EntityBreedEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityDropItemEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityTransformEvent;
import org.bukkit.event.entity.SpawnerSpawnEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerBucketEmptyEvent;
import org.bukkit.event.player.PlayerBucketEntityEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataHolder;
import org.bukkit.persistence.PersistentDataType;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class BuilderMobsTest {
    private final Player builder = mock(Player.class);
    private final BuilderMobs listener = new BuilderMobs(player -> player == builder);
    private final World world = mock(World.class);
    private final Location at = new Location(world, -59, 59, -42);

    private <T extends PersistentDataHolder> T stored(Class<T> type) {
        T holder = mock(type);
        var data = mock(PersistentDataContainer.class);
        when(holder.getPersistentDataContainer()).thenReturn(data);
        doAnswer(call -> {
            NamespacedKey key = call.getArgument(0);
            when(data.has(key, PersistentDataType.BYTE)).thenReturn(true);
            return null;
        }).when(data).set(any(), eq(PersistentDataType.BYTE), eq((byte) 1));
        return holder;
    }

    private void egg(Player player) {
        var use = mock(PlayerInteractEvent.class);
        var block = mock(Block.class);
        when(block.getLocation()).thenReturn(at);
        when(use.getPlayer()).thenReturn(player);
        when(use.getClickedBlock()).thenReturn(block);
        when(use.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
        when(use.getMaterial()).thenReturn(Material.EVOKER_SPAWN_EGG);
        listener.use(use);
    }

    private Mob spawn(SpawnReason reason, Location location) {
        var event = mock(CreatureSpawnEvent.class);
        var mob = stored(Mob.class);
        when(event.getEntity()).thenReturn(mob);
        when(event.getLocation()).thenReturn(location);
        when(event.getSpawnReason()).thenReturn(reason);
        listener.spawn(event);
        return mob;
    }

    private void checkRewards(Mob mob, boolean suppressed) {
        // A fresh listener has no record of the player, session or location.
        var afterReload = new BuilderMobs(player -> false);
        var death = mock(EntityDeathEvent.class);
        var drops = new ArrayList<>(List.of(mock(ItemStack.class)));
        when(death.getEntity()).thenReturn(mob);
        when(death.getDrops()).thenReturn(drops);
        afterReload.death(death);
        assertEquals(suppressed, drops.isEmpty());
        verify(death, times(suppressed ? 1 : 0)).setDroppedExp(0);
        var drop = mock(EntityDropItemEvent.class);
        when(drop.getEntity()).thenReturn(mob);
        afterReload.drop(drop);
        verify(drop, times(suppressed ? 1 : 0)).setCancelled(true);
        var pickup = mock(EntityPickupItemEvent.class);
        when(pickup.getEntity()).thenReturn(mob);
        afterReload.pickup(pickup);
        verify(pickup, times(suppressed ? 1 : 0)).setCancelled(true);
    }

    @Test void releasedBucketMobCannotLoseItsMarkerThroughRecapture() {
        when(world.getUID()).thenReturn(UUID.randomUUID());
        var block = mock(Block.class);
        when(block.getLocation()).thenReturn(at);
        var use = mock(PlayerBucketEmptyEvent.class);
        when(use.getPlayer()).thenReturn(builder);
        when(use.getBlock()).thenReturn(block);
        try (var server = mockStatic(Bukkit.class)) {
            listener.bucket(use);
            var mob = spawn(SpawnReason.BUCKET, at);
            checkRewards(mob, true);
            var capture = mock(PlayerBucketEntityEvent.class);
            when(capture.getEntity()).thenReturn(mob);
            listener.capture(capture);
            verify(capture).setCancelled(true);
            checkRewards(spawn(SpawnReason.BUCKET, at), false);
        }
    }

    @Test void builderEggSuppressesRewardsAfterReloadWithoutAPlayerKiller() {
        when(world.getUID()).thenReturn(UUID.randomUUID());
        try (var server = mockStatic(Bukkit.class)) {
            egg(builder);
            checkRewards(spawn(SpawnReason.NATURAL, at), false);
            checkRewards(spawn(SpawnReason.SPAWNER_EGG, at.clone().add(0, 1, 0)), true);
            checkRewards(spawn(SpawnReason.SPAWNER_EGG, at), false);
        }
    }

    @Test void failedUseDoesNotClaimAnotherWorldLocationTickOrPlayer() {
        when(world.getUID()).thenReturn(UUID.randomUUID());
        var other = mock(World.class);
        when(other.getUID()).thenReturn(UUID.randomUUID());
        try (var server = mockStatic(Bukkit.class)) {
            egg(builder);
            checkRewards(spawn(SpawnReason.SPAWNER_EGG, new Location(other, -59, 59, -42)), false);
            checkRewards(spawn(SpawnReason.SPAWNER_EGG, at.clone().add(10, 0, 0)), false);
            server.when(Bukkit::getCurrentTick).thenReturn(1);
            checkRewards(spawn(SpawnReason.SPAWNER_EGG, at), false);
            egg(builder);
            egg(mock(Player.class));
            checkRewards(spawn(SpawnReason.SPAWNER_EGG, at), false);
        }
    }

    @Test void builderSpawnerAndDescendantsRetainMarker() {
        var tile = stored(CreatureSpawner.class);
        var block = mock(Block.class);
        when(block.getType()).thenReturn(Material.SPAWNER);
        when(block.getState()).thenReturn(tile);
        var place = mock(BlockPlaceEvent.class);
        when(place.getPlayer()).thenReturn(builder);
        when(place.getBlockPlaced()).thenReturn(block);
        listener.place(place);
        verify(tile).update();
        var spawn = mock(SpawnerSpawnEvent.class);
        var parent = stored(Mob.class);
        when(spawn.getSpawner()).thenReturn(tile);
        when(spawn.getEntity()).thenReturn(parent);
        listener.spawner(spawn);
        checkRewards(parent, true);
        var transform = mock(EntityTransformEvent.class);
        var converted = stored(Mob.class);
        when(transform.getEntity()).thenReturn(parent);
        when(transform.getTransformedEntities()).thenReturn(List.of(converted));
        listener.transform(transform);
        checkRewards(converted, true);
        var breed = mock(EntityBreedEvent.class);
        var child = stored(Mob.class);
        when(breed.getFather()).thenReturn(converted);
        when(breed.getEntity()).thenReturn(child);
        listener.breed(breed);
        verify(breed).setExperience(0);
        checkRewards(child, true);
    }
}
