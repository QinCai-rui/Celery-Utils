package xyz.qincai.celeryutils.modules;

import org.bukkit.GameMode;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.NamespacedKey;
import org.bukkit.block.Block;
import org.bukkit.block.BlockState;
import org.bukkit.block.EnderChest;
import org.bukkit.block.TileState;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.inventory.InventoryHolder;
import java.util.concurrent.atomic.AtomicReference;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import xyz.qincai.celeryutils.CeleryUtils;
import xyz.qincai.celeryutils.database.DatabaseManager;

import java.lang.reflect.Method;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LoadoutModuleTest {
    @TempDir Path dir;

    private void marker(Player player) {
        var data = mock(PersistentDataContainer.class);
        var value = new AtomicReference<String>();
        when(player.getPersistentDataContainer()).thenReturn(data);
        var key = new NamespacedKey("celeryutils", "loadout_session");
        doAnswer(i -> { value.set(i.getArgument(2)); return null; }).when(data).set(eq(key), eq(PersistentDataType.STRING), anyString());
        when(data.get(key, PersistentDataType.STRING)).thenAnswer(i -> value.get());
        when(data.has(key)).thenAnswer(i -> value.get() != null);
        doAnswer(i -> { value.set(null); return null; }).when(data).remove(key);
    }

    @Test void keepsHotbarEquipmentAndEmptySlotPositions() {
        ItemStack item = mock(ItemStack.class);
        byte[] bytes = {1, 2, 3, 4};
        when(item.serializeAsBytes()).thenReturn(bytes);
        ItemStack[] items = new ItemStack[41];
        items[0] = items[20] = items[36] = items[40] = item;
        try (var paper = mockStatic(ItemStack.class)) {
            paper.when(() -> ItemStack.deserializeBytes(bytes)).thenReturn(item);
            assertArrayEquals(items, LoadoutModule.decode(LoadoutModule.encode(items)));
        }
    }

    private void invoke(LoadoutModule module, String method, Player player) throws Exception {
        Method m = LoadoutModule.class.getDeclaredMethod(method, Player.class);
        m.setAccessible(true);
        m.invoke(module, player);
    }

    private void assertInteraction(LoadoutModule module, Player player, Action action, BlockState state, boolean cancelled) {
        var event = mock(PlayerInteractEvent.class);
        var block = mock(Block.class);
        when(event.getPlayer()).thenReturn(player);
        when(event.getAction()).thenReturn(action);
        when(event.getClickedBlock()).thenReturn(block);
        when(block.getState()).thenReturn(state);
        module.interact(event);
        verify(event, times(cancelled ? 1 : 0)).setCancelled(true);
    }

    @Test void toggleRestoresSurvivalEvenAfterPermissionIsRevoked() throws Exception {
        String url = "jdbc:sqlite:" + dir.resolve("test.db");
        try (var c = DriverManager.getConnection(url); var s = c.createStatement()) {
            s.executeUpdate("CREATE TABLE loadout_recovery (minecraft_uuid VARCHAR(36) PRIMARY KEY, session_id VARCHAR(36) NOT NULL, inventory LONGTEXT NOT NULL, held_slot INTEGER NOT NULL, xp_level INTEGER NOT NULL, xp_progress FLOAT NOT NULL, xp_total INTEGER NOT NULL)");
        }
        var plugin = mock(CeleryUtils.class);
        var db = mock(DatabaseManager.class);
        when(plugin.getDatabaseManager()).thenReturn(db);
        when(db.getConnection()).thenAnswer(i -> DriverManager.getConnection(url));
        var player = mock(Player.class);
        marker(player);
        var inventory = mock(PlayerInventory.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getInventory()).thenReturn(inventory);
        when(inventory.getContents()).thenReturn(new ItemStack[41]);
        when(player.hasPermission("celeryutils.loadout")).thenReturn(false, true, false);
        when(player.getLevel()).thenReturn(23);
        var mode = new AtomicReference<>(GameMode.SURVIVAL);
        when(player.getGameMode()).thenAnswer(i -> mode.get());
        doAnswer(i -> { mode.set(i.getArgument(0)); return null; }).when(player).setGameMode(any());
        var module = new LoadoutModule(plugin);
        invoke(module, "toggle", player);
        verify(inventory, never()).clear();
        invoke(module, "toggle", player);
        assertEquals(GameMode.CREATIVE, mode.get());
        var storage = mock(BlockState.class, withSettings().extraInterfaces(InventoryHolder.class));
        var tile = mock(TileState.class);
        assertInteraction(module, player, Action.LEFT_CLICK_BLOCK, tile, false);
        assertInteraction(module, player, Action.LEFT_CLICK_BLOCK, storage, false);
        assertInteraction(module, player, Action.RIGHT_CLICK_BLOCK, tile, false);
        assertInteraction(module, player, Action.RIGHT_CLICK_BLOCK, storage, true);
        assertInteraction(module, player, Action.RIGHT_CLICK_BLOCK, mock(EnderChest.class), true);
        verify(player).setLevel(0);
        invoke(module, "toggle", player);
        assertEquals(GameMode.SURVIVAL, mode.get());
        assertInteraction(module, player, Action.RIGHT_CLICK_BLOCK, storage, false);
        verify(player).setLevel(23);
        verify(inventory, times(2)).clear();
        verify(player, times(2)).saveData();
        verify(player, times(2)).hasPermission("celeryutils.loadout");
    }

    @Test void restoresSlotsAndExperienceAndRetainsLastSnapshot() throws Exception {
        String url = "jdbc:sqlite:" + dir.resolve("test.db");
        try (var c = DriverManager.getConnection(url); var s = c.createStatement()) {
            s.executeUpdate("CREATE TABLE loadout_recovery (minecraft_uuid VARCHAR(36) PRIMARY KEY, session_id VARCHAR(36) NOT NULL, inventory LONGTEXT NOT NULL, held_slot INTEGER NOT NULL, xp_level INTEGER NOT NULL, xp_progress FLOAT NOT NULL, xp_total INTEGER NOT NULL)");
        }
        var plugin = mock(CeleryUtils.class);
        var db = mock(DatabaseManager.class);
        when(plugin.getDatabaseManager()).thenReturn(db);
        when(db.getConnection()).thenAnswer(i -> DriverManager.getConnection(url));
        var player = mock(Player.class);
        marker(player);
        var inventory = mock(PlayerInventory.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getInventory()).thenReturn(inventory);
        when(inventory.getContents()).thenReturn(new ItemStack[41]);
        when(inventory.getHeldItemSlot()).thenReturn(7);
        when(player.getLevel()).thenReturn(12);
        when(player.getExp()).thenReturn(.5f);
        when(player.getTotalExperience()).thenReturn(234);
        when(player.getGameMode()).thenReturn(GameMode.SURVIVAL);
        var module = new LoadoutModule(plugin);
        invoke(module, "insert", player);
        doAnswer(i -> {
            try (var c = DriverManager.getConnection(url); var s = c.createStatement(); var rs = s.executeQuery("SELECT COUNT(*) FROM loadout_recovery")) {
                assertEquals(1, rs.getInt(1), "record must exist when player data is saved");
            }
            return null;
        }).when(player).saveData();
        invoke(new LoadoutModule(plugin), "recover", player);
        // A later normal login must not restore the archived snapshot again.
        invoke(new LoadoutModule(plugin), "recover", player);
        verify(inventory).setHeldItemSlot(7);
        verify(inventory).setContents(argThat(items -> items.length == 41));
        verify(player).setLevel(12);
        verify(player).setExp(.5f);
        verify(player).setTotalExperience(234);
        try (var c = DriverManager.getConnection(url); var s = c.createStatement(); var rs = s.executeQuery("SELECT COUNT(*) FROM loadout_recovery")) { assertEquals(1, rs.getInt(1)); }
    }
    @Test void cancelledSurvivalChangeKeepsRecoveryRecord() throws Exception {
        String url = "jdbc:sqlite:" + dir.resolve("test.db");
        try (var c = DriverManager.getConnection(url); var s = c.createStatement()) {
            s.executeUpdate("CREATE TABLE loadout_recovery (minecraft_uuid VARCHAR(36) PRIMARY KEY, session_id VARCHAR(36) NOT NULL, inventory LONGTEXT NOT NULL, held_slot INTEGER NOT NULL, xp_level INTEGER NOT NULL, xp_progress FLOAT NOT NULL, xp_total INTEGER NOT NULL)");
        }
        var plugin = mock(CeleryUtils.class); var db = mock(DatabaseManager.class);
        when(plugin.getDatabaseManager()).thenReturn(db); when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(db.getConnection()).thenAnswer(i -> DriverManager.getConnection(url));
        var p = mock(Player.class); marker(p); var inventory = mock(PlayerInventory.class);
        when(p.getUniqueId()).thenReturn(UUID.randomUUID()); when(p.getInventory()).thenReturn(inventory);
        when(inventory.getContents()).thenReturn(new ItemStack[41]); when(p.getGameMode()).thenReturn(GameMode.CREATIVE);
        var module = new LoadoutModule(plugin);
        invoke(module, "insert", p); invoke(module, "restore", p);
        verify(p, never()).saveData(); verify(p).kickPlayer(anyString());
        try (var c = DriverManager.getConnection(url); var s = c.createStatement(); var rs = s.executeQuery("SELECT COUNT(*) FROM loadout_recovery")) { assertEquals(1, rs.getInt(1)); }
    }
}
