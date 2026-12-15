package xyz.qincai.celeryutils.modules;

import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.BoundingBox;
import org.bukkit.util.VoxelShape;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class NetherRoofModuleTest {
    private final NetherRoofModule module = new NetherRoofModule(mock(Plugin.class));
    private final World nether = mock(World.class);
    private final Player player = mock(Player.class);

    @BeforeEach
    void setup() {
        when(nether.getEnvironment()).thenReturn(World.Environment.NETHER);
        when(nether.getMaxHeight()).thenReturn(256);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
    }

    private Location at(double y) {
        return new Location(nether, 0.5, y, 0.5);
    }

    @Test
    void cancelsAt128ButAllowsExitAndOtherWorlds() {
        PlayerMoveEvent crossing = new PlayerMoveEvent(player, at(127.99), at(128));
        module.onMove(crossing);
        assertTrue(crossing.isCancelled());
        PlayerMoveEvent exit = new PlayerMoveEvent(player, at(129), at(127.99));
        module.onMove(exit);
        assertFalse(exit.isCancelled());
        World normal = mock(World.class);
        when(normal.getEnvironment()).thenReturn(World.Environment.NORMAL);
        PlayerMoveEvent high = new PlayerMoveEvent(player, new Location(normal, 0, 127, 0),
                new Location(normal, 0, 128, 0));
        module.onMove(high);
        assertFalse(high.isCancelled());
    }

    @Test
    void cancelsPearlsAndPortalsTargetingRoof() {
        var pearl = new PlayerTeleportEvent(player, at(125), at(128), PlayerTeleportEvent.TeleportCause.ENDER_PEARL);
        module.onTeleport(pearl);
        assertTrue(pearl.isCancelled());
        var portal = new PlayerPortalEvent(player, at(60), at(130));
        module.onPortal(portal);
        assertTrue(portal.isCancelled());
    }

    private Block platform() {
        Block floor = mock(Block.class);
        Block air = mock(Block.class);
        VoxelShape full = mock(VoxelShape.class);
        when(full.getBoundingBoxes()).thenReturn(List.of(new BoundingBox(0, 0, 0, 1, 1, 1)));
        when(floor.getCollisionShape()).thenReturn(full);
        when(floor.getType()).thenReturn(Material.NETHERRACK);
        when(air.isEmpty()).thenReturn(true);
        when(nether.isChunkLoaded(0, 0)).thenReturn(true);
        when(nether.getBlockAt(eq(0), anyInt(), eq(0))).thenReturn(air);
        when(nether.getBlockAt(0, 63, 0)).thenReturn(floor);
        return floor;
    }

    @Test
    void redirectsAnAirborneCrossingToTheLastPlatform() {
        platform();
        module.track(new PlayerMoveEvent(player, at(65), at(64)));
        var jump = new PlayerMoveEvent(player, at(127.9), at(128.1));
        module.onMove(jump);
        assertEquals(at(64), jump.getTo());
    }

    @Test
    void findsFloorUnderRoofWithoutHistory() {
        platform();
        var move = new PlayerMoveEvent(player, at(128), at(129));
        module.onMove(move);
        assertEquals(at(64), move.getTo());
    }

    @Test
    void returnsToLastSafeBlockAndRechecksHeadroom() {
        Block floor = platform();
        module.track(new PlayerMoveEvent(player, at(65), at(64)));
        Location roof = at(129).add(32, 0, 0);
        var move = new PlayerMoveEvent(player, roof, roof.clone().add(1, 0, 0));
        module.onMove(move);
        assertEquals(at(64), move.getTo());
        when(nether.getBlockAt(0, 65, 0)).thenReturn(floor);
        var blocked = new PlayerMoveEvent(player, roof, roof.clone().add(1, 0, 0));
        module.onMove(blocked);
        assertTrue(blocked.isCancelled());
        verify(nether, never()).getBlockAt(eq(32), anyInt(), anyInt());
    }
}
