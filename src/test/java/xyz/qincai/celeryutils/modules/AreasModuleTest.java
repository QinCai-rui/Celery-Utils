package xyz.qincai.celeryutils.modules;

import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AreasModuleTest {
    @Test void membershipTracksMovementAndClearsOnDisable(@TempDir Path folder) throws Exception {
        var config = folder.resolve("modules/areas/config.yml");
        Files.createDirectories(config.getParent());
        Files.writeString(config, """
                areas:
                  test:
                    world: world
                    min: {x: -2, y: 60, z: -3}
                    max: {x: 2, y: 70, z: 3}
                    allow-build: true
                    disable-player-pushing: true
                    disable-fall-damage: true
                """);
        Plugin plugin = mock(Plugin.class);
        when(plugin.getDataFolder()).thenReturn(folder.toFile());
        World world = mock(World.class);
        when(world.getName()).thenReturn("world");
        Player player = mock(Player.class);
        UUID id = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        when(player.isCollidable()).thenReturn(true);
        when(player.getLocation()).thenReturn(new Location(world, 0, 65, 0));
        var members = ConcurrentHashMap.<UUID>newKeySet();
        var module = new AreasModule(plugin, new CollisionControl(), members);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getPluginManager).thenReturn(mock(PluginManager.class));
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of(player));
            assertTrue(module.initialize());
            assertTrue(members.contains(id));
            assertTrue(module.allowsBuild(new Location(world, 0, 65, 0)));
            assertFalse(module.allowsBuild(new Location(world, 3, 65, 0)));
            module.update(player, new Location(world, 3, 65, 0));
            assertFalse(members.contains(id));
            module.update(player, new Location(world, 0, 65, 0));
            assertTrue(members.contains(id));
            module.disable();
            assertTrue(members.isEmpty());
            assertFalse(module.allowsBuild(new Location(world, 0, 65, 0)));
            assertTrue(module.initialize());
            assertTrue(members.contains(id));
            module.disable();
        }
    }
    @Test void buildOnlyAreasFormUnionAndMissingFlagDoesNotAllowBuild(@TempDir Path folder) throws Exception {
        var config = folder.resolve("modules/areas/config.yml");
        Files.createDirectories(config.getParent());
        Files.writeString(config, """
                areas:
                  first:
                    world: nether
                    min: {x: 0, y: 0, z: 0}
                    max: {x: 1, y: 100, z: 1}
                    allow-build: true
                  second:
                    world: nether
                    min: {x: 2, y: 0, z: 0}
                    max: {x: 3, y: 100, z: 1}
                    allow-build: true
                  denied:
                    world: nether
                    min: {x: 4, y: 0, z: 0}
                    max: {x: 5, y: 100, z: 1}
                """);
        Plugin plugin = mock(Plugin.class);
        when(plugin.getDataFolder()).thenReturn(folder.toFile());
        World world = mock(World.class);
        when(world.getEnvironment()).thenReturn(World.Environment.NETHER);
        var module = new AreasModule(plugin, new CollisionControl(), ConcurrentHashMap.newKeySet());
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getPluginManager).thenReturn(mock(PluginManager.class));
            bukkit.when(Bukkit::getOnlinePlayers).thenReturn(List.of());
            module.initialize();
            assertTrue(module.allowsBuild(new Location(world, 0, 64, 0)));
            assertTrue(module.allowsBuild(new Location(world, 3, 64, 0)));
            assertFalse(module.allowsBuild(new Location(world, 4, 64, 0)));
            module.disable();
        }
    }

    @Test void cuboidUsesInclusiveBlocksAndWorld() {
        World world = mock(World.class);
        World other = mock(World.class);
        when(world.getName()).thenReturn("world");
        when(other.getName()).thenReturn("other");
        var area = new AreasModule.Area("world", -2, 60, -3, 2, 70, 3, true, false, false);
        assertTrue(area.contains(new Location(world, -2, 60, -3)));
        assertTrue(area.contains(new Location(world, 2.99, 70.99, 3.99)));
        assertFalse(area.contains(new Location(world, -2.01, 60, -3)));
        assertFalse(area.contains(new Location(world, 2, 71, 3)));
        assertFalse(area.contains(new Location(other, 0, 65, 0)));
        assertFalse(area.contains(null));
    }

    @Test void collisionClaimsRestoreOnlyAfterLastOwnerAndPreserveOriginal() {
        Player player = mock(Player.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.isCollidable()).thenReturn(true);
        var control = new CollisionControl();
        Object afk = new Object(), area = new Object();
        control.acquire(player, area);
        control.acquire(player, afk);
        control.acquire(player, area);
        control.release(player, area);
        verify(player, never()).setCollidable(true);
        control.release(player, afk);
        verify(player).setCollidable(true);

        reset(player);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.isCollidable()).thenReturn(false);
        control.acquire(player, afk);
        control.release(player, afk);
        verify(player, times(2)).setCollidable(false);
        verify(player, never()).setCollidable(true);
    }
}
