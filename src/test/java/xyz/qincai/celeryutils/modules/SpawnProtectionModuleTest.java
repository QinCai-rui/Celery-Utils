package xyz.qincai.celeryutils.modules;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.plugin.PluginManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockito.ArgumentCaptor;
import xyz.qincai.celeryutils.CeleryUtils;
import xyz.qincai.celeryutils.modules.spawn.SpawnProtection;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SpawnProtectionModuleTest {
    @TempDir Path dir;
    private final CeleryUtils plugin = mock(CeleryUtils.class);
    private final PluginManager manager = mock(PluginManager.class);

    private SpawnProtectionModule load(String yaml) throws Exception {
        var folder = Files.createDirectories(dir.resolve("modules/spawn-protection"));
        Files.writeString(folder.resolve("config.yml"), yaml);
        when(plugin.getDataFolder()).thenReturn(dir.toFile());
        when(plugin.getLogger()).thenReturn(mock(Logger.class));
        var module = new SpawnProtectionModule(plugin);
        assertTrue(module.initialize());
        return module;
    }

    private List<SpawnProtection> listeners(int count) {
        var capture = ArgumentCaptor.forClass(SpawnProtection.class);
        verify(manager, times(count)).registerEvents(capture.capture(), eq(plugin));
        return capture.getAllValues();
    }

    @Test void customDimensionProtectsOnlyItsPortalAndReloadReadsNewSettings() throws Exception {
        var blue = mock(World.class);
        var mining = mock(World.class);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getPluginManager).thenReturn(manager);
            bukkit.when(() -> Bukkit.getWorld(new NamespacedKey("kattersstructures", "deep_blue"))).thenReturn(blue);
            bukkit.when(() -> Bukkit.getWorld("MiningWorld")).thenReturn(mining);
            when(mining.getSpawnLocation()).thenReturn(new Location(mining, 0, 64, 0));
            String yaml = """
                    config-version: 2
                    custom-worlds:
                      portal:
                        enabled: true
                        world: 'kattersstructures:deep_blue'
                        center: {x: 100, z: -10}
                        radius: 3
                      mine: {enabled: true, world: MiningWorld}
                    """;
            var module = load(yaml);
            var areas = listeners(2);
            assertTrue(areas.getLast().protects(mining));
            assertTrue(blocksFire(areas.getFirst(), blue, 103));
            assertFalse(blocksFire(areas.getFirst(), blue, 104));
            assertFalse(blocksFire(areas.getFirst(), mining, 103));
            module.disable();
            clearInvocations(manager);
            load(yaml + "block-fire: false\n");
            assertFalse(blocksFire(listeners(2).getFirst(), blue, 103));
        }
    }

    private boolean blocksFire(SpawnProtection area, World world, int x) {
        var block = mock(Block.class);
        when(block.getWorld()).thenReturn(world);
        when(block.getX()).thenReturn(x);
        when(block.getZ()).thenReturn(-10);
        var event = new BlockBurnEvent(block, null);
        area.burn(event);
        return event.isCancelled();
    }

    @Test void legacyAliasesWinOverDuplicatesAndInvalidEntriesAreSkipped() throws Exception {
        var primary = mock(World.class);
        var nether = mock(World.class);
        var end = mock(World.class);
        var worlds = List.of(primary, nether, end);
        for (var world : worlds) when(world.getSpawnLocation()).thenReturn(new Location(world, 0, 64, 0));
        when(nether.getEnvironment()).thenReturn(World.Environment.NETHER);
        when(end.getEnvironment()).thenReturn(World.Environment.THE_END);
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getPluginManager).thenReturn(manager);
            bukkit.when(Bukkit::getWorlds).thenReturn(worlds);
            bukkit.when(() -> Bukkit.getWorld("world")).thenReturn(primary);
            load("""
                    overworld: {enabled: true}
                    nether: {enabled: true}
                    end: {enabled: true}
                    custom-worlds:
                      duplicate: {enabled: true, world: world}
                      missing: {enabled: true}
                      unloaded: {enabled: true, world: 'example:unloaded'}
                      disabled: {enabled: false, world: unused}
                    """);
            var areas = listeners(3);
            for (int i = 0; i < worlds.size(); i++) assertTrue(areas.get(i).protects(worlds.get(i)));
            verify(plugin.getLogger(), times(3)).severe(anyString());
        }
    }
}
