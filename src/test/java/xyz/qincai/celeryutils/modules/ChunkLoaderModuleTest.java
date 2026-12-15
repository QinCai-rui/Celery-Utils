package xyz.qincai.celeryutils.modules;

import org.bukkit.Location;
import org.bukkit.PortalType;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Item;
import org.bukkit.entity.Minecart;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityPortalEnterEvent;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ChunkLoaderModuleTest {
    private final ChunkLoaderModule module = new ChunkLoaderModule(mock(Plugin.class));
    private final World world = mock(World.class);
    private final Player player = mock(Player.class);

    private boolean blocked(Entity entity, PortalType type) {
        var event = new EntityPortalEnterEvent(entity, new Location(world, -0.1, 64, 0), type);
        module.onPortalEnter(event);
        return event.isCancelled();
    }

    @Test
    void preventsReturnTripsFromAnEmptyWorld() {
        assertTrue(blocked(mock(Item.class), PortalType.NETHER));
        assertTrue(blocked(mock(Minecart.class), PortalType.ENDER));
        assertTrue(blocked(mock(Mob.class), PortalType.END_GATEWAY));
        assertFalse(blocked(player, PortalType.NETHER));
        assertFalse(blocked(player, PortalType.ENDER));
        assertFalse(blocked(player, PortalType.END_GATEWAY));
        assertFalse(blocked(mock(Item.class), PortalType.CUSTOM));
    }

    @Test
    void exitPortalStillDeliversItemsAndFallingBlocksToSpawn() {
        when(world.getEnvironment()).thenReturn(World.Environment.THE_END);
        assertFalse(blocked(mock(Item.class), PortalType.ENDER));
        assertFalse(blocked(mock(org.bukkit.entity.FallingBlock.class), PortalType.ENDER));
        assertTrue(blocked(mock(Item.class), PortalType.END_GATEWAY));
    }

    @Test
    void checksBothAxesAndEachPlayersSimulationDistanceWithoutLoadingChunks() {
        var item = mock(Item.class);
        when(world.getPlayers()).thenReturn(List.of(player));
        when(player.getSimulationDistance()).thenReturn(5);
        when(player.getLocation()).thenReturn(new Location(world, 80, 64, 0));
        assertTrue(blocked(item, PortalType.NETHER));
        when(player.getLocation()).thenReturn(new Location(world, 79, 64, -80));
        assertFalse(blocked(item, PortalType.NETHER));
        when(player.getLocation()).thenReturn(new Location(world, 0, 64, 96));
        assertTrue(blocked(item, PortalType.NETHER));

        var nearby = mock(Player.class);
        when(nearby.getLocation()).thenReturn(new Location(world, 0, 64, 96));
        when(nearby.getSimulationDistance()).thenReturn(6);
        when(world.getPlayers()).thenReturn(List.of(player, nearby));
        assertFalse(blocked(item, PortalType.NETHER));
        verify(world, never()).getChunkAt(anyInt(), anyInt());
    }
}
