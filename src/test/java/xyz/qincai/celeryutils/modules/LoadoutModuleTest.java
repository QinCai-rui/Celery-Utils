package xyz.qincai.celeryutils.modules;

import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.block.Campfire;
import org.bukkit.entity.Boat;
import org.bukkit.entity.AbstractHorse;
import org.bukkit.entity.Entity;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.CampfireRecipe;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.RecipeChoice;
import java.util.List;
import java.util.Set;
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

    @SuppressWarnings("unchecked")
    private LoadoutModule activeModule(CeleryUtils plugin, Player player) throws Exception {
        var module = new LoadoutModule(plugin);
        var field = LoadoutModule.class.getDeclaredField("active");
        field.setAccessible(true);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        ((Set<UUID>) field.get(module)).add(player.getUniqueId());
        return module;
    }

    @Test void restrictedBuilderCannotBreakOutsideOrActWhileOutside() throws Exception {
        var plugin = mock(CeleryUtils.class);
        var player = mock(Player.class);
        var module = activeModule(plugin, player);
        var restriction = LoadoutModule.class.getDeclaredField("restrictToAreas");
        restriction.setAccessible(true);
        restriction.setBoolean(module, true);
        var area = mock(AreasModule.class);
        when(plugin.getModule("areas")).thenReturn(area);
        when(area.isEnabled()).thenReturn(true);
        var world = mock(org.bukkit.World.class);
        var inside = new org.bukkit.Location(world, 0, 64, 0);
        var outside = new org.bukkit.Location(world, 1, 64, 0);
        when(area.allowsBuild(inside)).thenReturn(true);
        when(player.getLocation()).thenReturn(inside);
        var event = mock(org.bukkit.event.block.BlockBreakEvent.class);
        var block = mock(Block.class);
        when(event.getPlayer()).thenReturn(player);
        when(event.getBlock()).thenReturn(block);
        when(block.getLocation()).thenReturn(outside);
        module.breakBlock(event);
        verify(event).setCancelled(true);
        clearInvocations(event);
        when(block.getLocation()).thenReturn(inside);
        module.breakBlock(event);
        verify(event, never()).setCancelled(true);
        when(player.getLocation()).thenReturn(outside);
        module.breakBlock(event);
        verify(event).setCancelled(true);
        clearInvocations(event);
        when(player.getLocation()).thenReturn(inside);
        when(plugin.getModule("areas")).thenReturn(null);
        module.breakBlock(event);
        verify(event).setCancelled(true);
    }

    @Test void sneakingPlacesAgainstStorageAndContainerPlacementRemainsBlocked() throws Exception {
        var player = mock(Player.class);
        var module = activeModule(mock(CeleryUtils.class), player);
        var storage = mock(BlockState.class, withSettings().extraInterfaces(InventoryHolder.class));
        var block = mock(Block.class);
        when(block.getState()).thenReturn(storage);
        when(player.isSneaking()).thenReturn(true);
        for (var hand : new EquipmentSlot[]{EquipmentSlot.HAND, EquipmentSlot.OFF_HAND}) {
            var event = mock(PlayerInteractEvent.class);
            var item = mock(ItemStack.class);
            var blockMaterial = mock(Material.class);
            when(blockMaterial.isBlock()).thenReturn(true);
            when(item.getType()).thenReturn(blockMaterial);
            when(event.getPlayer()).thenReturn(player);
            when(event.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
            when(event.getClickedBlock()).thenReturn(block);
            when(event.getHand()).thenReturn(hand);
            when(event.getItem()).thenReturn(item);
            module.interact(event);
            verify(event, never()).setCancelled(true);
            verify(event, never()).setUseInteractedBlock(any());
            when(blockMaterial.isBlock()).thenReturn(false);
            module.interact(event);
            verify(event).setCancelled(true);
        }
        var place = mock(BlockPlaceEvent.class);
        when(place.getPlayer()).thenReturn(player);
        when(place.getBlockPlaced()).thenReturn(block);
        module.place(place);
        verify(place).setCancelled(true);
        when(block.getState()).thenReturn(mock(EnderChest.class));
        module.place(place);
        verify(place, times(2)).setCancelled(true);
        assertInteraction(module, player, Action.RIGHT_CLICK_BLOCK, storage, true);
    }

    @Test void permitsMountingAndLeadsButBlocksEquipmentAndOtherEntityActions() throws Exception {
        var player = mock(Player.class);
        var inventory = mock(PlayerInventory.class);
        when(player.getInventory()).thenReturn(inventory);
        var module = activeModule(mock(CeleryUtils.class), player);
        for (var entity : new Entity[]{mock(Boat.class), mock(AbstractHorse.class), mock(Player.class)}) {
            for (var hand : new EquipmentSlot[]{EquipmentSlot.HAND, EquipmentSlot.OFF_HAND}) {
                for (var material : new Material[]{Material.AIR, Material.LEAD, Material.SADDLE, Material.DIAMOND_CHESTPLATE}) {
                    var item = mock(ItemStack.class);
                    when(item.getType()).thenReturn(material);
                    when(inventory.getItem(hand)).thenReturn(item);
                    boolean allowed = !(entity instanceof Player) && (material == Material.LEAD || material == Material.AIR);
                    var event = mock(PlayerInteractEntityEvent.class);
                    when(event.getPlayer()).thenReturn(player);
                    when(event.getRightClicked()).thenReturn(entity);
                    when(event.getHand()).thenReturn(hand);
                    module.interactEntity(event);
                    verify(event, times(allowed ? 0 : 1)).setCancelled(true);
                    var at = mock(PlayerInteractAtEntityEvent.class);
                    when(at.getPlayer()).thenReturn(player);
                    when(at.getRightClicked()).thenReturn(entity);
                    when(at.getHand()).thenReturn(hand);
                    module.interactAtEntity(at);
                    verify(at, times(allowed ? 0 : 1)).setCancelled(true);
                }
            }
        }
    }

    @Test void blocksCampfireRecipeIngredientsButAllowsBuilding() throws Exception {
        var plugin = mock(CeleryUtils.class);
        var server = mock(org.bukkit.Server.class);
        when(plugin.getServer()).thenReturn(server);
        var recipe = mock(CampfireRecipe.class);
        var choice = mock(RecipeChoice.class);
        when(recipe.getInputChoice()).thenReturn(choice);
        when(server.recipeIterator()).thenAnswer(i -> List.<Recipe>of(recipe).iterator());
        var player = mock(Player.class);
        var module = activeModule(plugin, player);
        var block = mock(Block.class);
        when(block.getState()).thenReturn(mock(Campfire.class));
        var event = mock(PlayerInteractEvent.class);
        var item = mock(ItemStack.class);
        when(event.getPlayer()).thenReturn(player);
        when(event.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
        when(event.getClickedBlock()).thenReturn(block);
        when(event.getItem()).thenReturn(item);
        when(item.getType()).thenReturn(Material.BEEF);
        when(choice.test(item)).thenReturn(true);
        module.interact(event);
        verify(event).setCancelled(true);
        reset(event);
        when(event.getPlayer()).thenReturn(player);
        when(event.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
        when(event.getClickedBlock()).thenReturn(block);
        when(event.getItem()).thenReturn(item);
        when(item.getType()).thenReturn(Material.STONE);
        when(choice.test(item)).thenReturn(false);
        module.interact(event);
        verify(event, never()).setCancelled(true);
    }

    @Test void toggleRestoresSurvivalEvenAfterPermissionIsRevoked() throws Exception {
        String url = "jdbc:sqlite:" + dir.resolve("test.db");
        try (var c = DriverManager.getConnection(url); var s = c.createStatement()) {
            s.executeUpdate("CREATE TABLE loadout_recovery (minecraft_uuid VARCHAR(36) PRIMARY KEY, session_id VARCHAR(36) NOT NULL, inventory LONGTEXT NOT NULL, held_slot INTEGER NOT NULL, xp_level INTEGER NOT NULL, xp_progress FLOAT NOT NULL, xp_total INTEGER NOT NULL)");
        }
        var plugin = mock(CeleryUtils.class);
        var config = new org.bukkit.configuration.file.YamlConfiguration();
        config.set("modules.loadout.enabled", true);
        when(plugin.getConfig()).thenReturn(config);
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
        var running = LoadoutModule.class.getDeclaredField("running");
        running.setAccessible(true);
        running.setBoolean(module, true);
        assertFalse(module.hasActiveBuilderSession(player));
        invoke(module, "toggle", player);
        verify(inventory, never()).clear();
        invoke(module, "toggle", player);
        assertEquals(GameMode.CREATIVE, mode.get());
        assertTrue(module.hasActiveBuilderSession(player));
        config.set("modules.loadout.enabled", false);
        assertFalse(module.hasActiveBuilderSession(player));
        config.set("modules.loadout.enabled", true);
        doAnswer(i -> { assertFalse(module.hasActiveBuilderSession(player)); return null; }).when(player).closeInventory();
        var storage = mock(BlockState.class, withSettings().extraInterfaces(InventoryHolder.class));
        var tile = mock(TileState.class);
        assertInteraction(module, player, Action.LEFT_CLICK_BLOCK, tile, false);
        assertInteraction(module, player, Action.LEFT_CLICK_BLOCK, storage, false);
        assertInteraction(module, player, Action.RIGHT_CLICK_BLOCK, tile, false);
        assertInteraction(module, player, Action.RIGHT_CLICK_BLOCK, storage, true);
        assertInteraction(module, player, Action.RIGHT_CLICK_BLOCK, mock(EnderChest.class), true);
        verify(player).setLevel(0);
        invoke(module, "toggle", player);
        assertFalse(module.hasActiveBuilderSession(player));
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
    @Test void areaEntryAndTickRestoreAndExitAnywhere() throws Exception {
        String url = "jdbc:sqlite:" + dir.resolve("area.db");
        try (var c = DriverManager.getConnection(url); var statement = c.createStatement()) {
            statement.executeUpdate("CREATE TABLE loadout_recovery (minecraft_uuid VARCHAR(36) PRIMARY KEY, session_id VARCHAR(36) NOT NULL, inventory LONGTEXT NOT NULL, held_slot INTEGER NOT NULL, xp_level INTEGER NOT NULL, xp_progress FLOAT NOT NULL, xp_total INTEGER NOT NULL)");
        }
        var plugin = mock(CeleryUtils.class); var db = mock(DatabaseManager.class);
        when(plugin.getDatabaseManager()).thenReturn(db);
        when(db.getConnection()).thenAnswer(i -> DriverManager.getConnection(url));
        var area = mock(AreasModule.class); when(plugin.getModule("areas")).thenReturn(area); when(area.isEnabled()).thenReturn(true);
        var world = mock(org.bukkit.World.class);
        var inside = new org.bukkit.Location(world, 0, 64, 0); var outside = new org.bukkit.Location(world, 20, 64, 0);
        when(area.allowsBuild(inside)).thenReturn(true);
        var player = mock(Player.class); marker(player); var inventory = mock(PlayerInventory.class);
        UUID id = UUID.randomUUID(); when(player.getUniqueId()).thenReturn(id); when(player.getInventory()).thenReturn(inventory);
        when(inventory.getContents()).thenReturn(new ItemStack[41]); when(player.hasPermission("celeryutils.loadout")).thenReturn(true);
        var location = new AtomicReference<>(outside); when(player.getLocation()).thenAnswer(i -> location.get());
        var mode = new AtomicReference<>(GameMode.SURVIVAL); when(player.getGameMode()).thenAnswer(i -> mode.get());
        doAnswer(i -> { mode.set(i.getArgument(0)); return null; }).when(player).setGameMode(any());
        var module = new LoadoutModule(plugin); var restriction = LoadoutModule.class.getDeclaredField("restrictToAreas");
        restriction.setAccessible(true); restriction.setBoolean(module, true);
        invoke(module, "toggle", player); assertEquals(GameMode.SURVIVAL, mode.get());
        location.set(inside); invoke(module, "toggle", player); assertEquals(GameMode.CREATIVE, mode.get());
        location.set(outside);
        try (var bukkit = mockStatic(org.bukkit.Bukkit.class)) {
            bukkit.when(() -> org.bukkit.Bukkit.getPlayer(id)).thenReturn(player);
            var tick = LoadoutModule.class.getDeclaredMethod("checkConfinement"); tick.setAccessible(true); tick.invoke(module);
            assertEquals(GameMode.SURVIVAL, mode.get());
            tick.invoke(module); bukkit.verify(() -> org.bukkit.Bukkit.getPlayer(id), times(1));
        }
        location.set(inside); invoke(module, "toggle", player); location.set(outside);
        when(player.hasPermission("celeryutils.loadout")).thenReturn(false);
        invoke(module, "toggle", player); assertEquals(GameMode.SURVIVAL, mode.get());
        verify(inventory, times(2)).setContents(any(ItemStack[].class));
    }

    @Test void restrictedExplosivesAndProjectilesDoNotAffectOtherPlayers() throws Exception {
        var plugin = mock(CeleryUtils.class); var player = mock(Player.class); var module = activeModule(plugin, player);
        var restriction = LoadoutModule.class.getDeclaredField("restrictToAreas"); restriction.setAccessible(true); restriction.setBoolean(module, true);
        var area = mock(AreasModule.class); when(plugin.getModule("areas")).thenReturn(area); when(area.isEnabled()).thenReturn(true);
        var world = mock(org.bukkit.World.class); var location = new org.bukkit.Location(world, 0, 64, 0);
        when(player.getLocation()).thenReturn(location); when(area.allowsBuild(location)).thenReturn(true);
        var projectile = mock(org.bukkit.entity.Projectile.class); when(projectile.getShooter()).thenReturn(player);
        var launch = mock(org.bukkit.event.entity.ProjectileLaunchEvent.class); when(launch.getEntity()).thenReturn(projectile);
        module.launch(launch); verify(launch).setCancelled(true);
        restriction.setBoolean(module, false); clearInvocations(launch); module.launch(launch); verify(launch, never()).setCancelled(true);
        restriction.setBoolean(module, true);
        var block = mock(Block.class); when(block.getLocation()).thenReturn(location); when(block.getWorld()).thenReturn(world);
        var place = mock(BlockPlaceEvent.class); when(place.getPlayer()).thenReturn(player); when(place.getBlockPlaced()).thenReturn(block);
        when(block.getType()).thenReturn(Material.TNT); module.place(place); verify(place).setCancelled(true);
        var event = mock(PlayerInteractEvent.class); var item = mock(ItemStack.class);
        when(event.getPlayer()).thenReturn(player); when(event.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
        when(event.getClickedBlock()).thenReturn(block); when(event.getItem()).thenReturn(item);
        for (Material material : new Material[]{Material.TNT_MINECART, Material.END_CRYSTAL}) {
            clearInvocations(event); when(item.getType()).thenReturn(material); module.interact(event); verify(event).setCancelled(true);
        }
        when(item.getType()).thenReturn(Material.AIR);
        when(block.getType()).thenReturn(Material.RED_BED); when(world.getEnvironment()).thenReturn(org.bukkit.World.Environment.NETHER);
        clearInvocations(event); module.interact(event); verify(event).setCancelled(true);
        when(block.getType()).thenReturn(Material.RESPAWN_ANCHOR); when(world.getEnvironment()).thenReturn(org.bukkit.World.Environment.NORMAL);
        clearInvocations(event); module.interact(event); verify(event).setCancelled(true);
        when(block.getType()).thenReturn(Material.TNT); when(item.getType()).thenReturn(Material.FLINT_AND_STEEL);
        clearInvocations(event); module.interact(event); verify(event).setCancelled(true);
        // Survival players bypass these checks.
        var other = mock(Player.class); when(other.getUniqueId()).thenReturn(UUID.randomUUID()); when(event.getPlayer()).thenReturn(other);
        clearInvocations(event); module.interact(event); verify(event, never()).setCancelled(true);
    }

    @Test void restrictedBuildersCanUseSignsAndSpawnEggsInside() throws Exception {
        var plugin = mock(CeleryUtils.class); var player = mock(Player.class); var module = activeModule(plugin, player);
        var restriction = LoadoutModule.class.getDeclaredField("restrictToAreas"); restriction.setAccessible(true); restriction.setBoolean(module, true);
        var area = mock(AreasModule.class); when(plugin.getModule("areas")).thenReturn(area); when(area.isEnabled()).thenReturn(true);
        var world = mock(org.bukkit.World.class); var location = new org.bukkit.Location(world, 0, 64, 0);
        when(player.getLocation()).thenReturn(location); when(area.allowsBuild(location)).thenReturn(true);
        var block = mock(Block.class); when(block.getLocation()).thenReturn(location); when(block.getWorld()).thenReturn(world);
        when(block.getRelative(any(org.bukkit.block.BlockFace.class))).thenReturn(block); when(block.getState()).thenReturn(mock(BlockState.class));
        when(block.getType()).thenReturn(Material.STONE);
        var event = mock(PlayerInteractEvent.class); var item = mock(ItemStack.class);
        when(event.getPlayer()).thenReturn(player); when(event.getAction()).thenReturn(Action.RIGHT_CLICK_BLOCK);
        when(event.getClickedBlock()).thenReturn(block); when(event.getBlockFace()).thenReturn(org.bukkit.block.BlockFace.UP); when(event.getItem()).thenReturn(item);
        for (Material material : new Material[]{Material.OAK_SIGN, Material.COW_SPAWN_EGG, Material.STONE}) {
            when(item.getType()).thenReturn(material); module.interact(event); verify(event, never()).setCancelled(true);
        }
    }

    @Test void disableCancelsConfinementTask() throws Exception {
        var module = new LoadoutModule(mock(CeleryUtils.class)); var task = mock(org.bukkit.scheduler.BukkitTask.class);
        var field = LoadoutModule.class.getDeclaredField("confinementTask"); field.setAccessible(true); field.set(module, task);
        try (var bukkit = mockStatic(org.bukkit.Bukkit.class); var handlers = mockStatic(org.bukkit.event.HandlerList.class)) {
            bukkit.when(org.bukkit.Bukkit::getOnlinePlayers).thenReturn(List.of());
            module.disable(); module.disable(); verify(task).cancel();
        }
    }

}
