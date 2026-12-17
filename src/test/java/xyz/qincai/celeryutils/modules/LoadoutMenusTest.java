package xyz.qincai.celeryutils.modules;

import net.godlycow.org.essc.modules.rtp.RTPGuiManager;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.block.Chest;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LoadoutMenusTest {
    private final InventoryOpenEvent event = mock(InventoryOpenEvent.class);
    private final Inventory inventory = mock(Inventory.class);

    LoadoutMenusTest() {
        when(event.getInventory()).thenReturn(inventory);
        when(inventory.getSize()).thenReturn(27);
    }

    @Test void holderlessChestRequiresKnownTeleportMenu() {
        assertFalse(LoadoutMenus.allows(event, Set.of()));
        assertTrue(RTPGuiManager.openGUI(() -> LoadoutMenus.allows(event, Set.of())));
        when(inventory.getSize()).thenReturn(54);
        assertFalse(RTPGuiManager.openGUI(() -> LoadoutMenus.allows(event, Set.of())));
    }

    @Test void onlyExplicitlyTrustedVirtualHoldersAreAllowed() {
        var menu = mock(InventoryHolder.class);
        var trusted = Set.of(menu.getClass().getName());
        when(inventory.getHolder()).thenReturn(menu);
        assertFalse(LoadoutMenus.allows(event, Set.of()));
        assertTrue(LoadoutMenus.allows(event, trusted));
        when(inventory.getLocation()).thenReturn(mock(Location.class));
        assertFalse(LoadoutMenus.allows(event, trusted));
        when(inventory.getLocation()).thenReturn(null);
        var chest = mock(Chest.class);
        when(inventory.getHolder()).thenReturn(chest);
        assertFalse(LoadoutMenus.allows(event, Set.of(chest.getClass().getName())));
    }

    @Test void preventsTransfersWhileLeavingPersonalInventoryAndSurvivalAlone() {
        var player = mock(Player.class);
        var click = mock(InventoryClickEvent.class);
        var drag = mock(InventoryDragEvent.class);
        when(event.getPlayer()).thenReturn(player);
        when(click.getWhoClicked()).thenReturn(player);
        when(drag.getWhoClicked()).thenReturn(player);
        when(click.getInventory()).thenReturn(inventory);
        when(drag.getInventory()).thenReturn(inventory);
        var holder = mock(InventoryHolder.class);
        when(inventory.getHolder()).thenReturn(holder);
        // Paper's InventoryType constants need a running registry.
        var menus = spy(new LoadoutMenus(p -> true, Set.of(holder.getClass().getName())));
        doReturn(true).when(menus).isMenu(inventory);
        doReturn(false).when(menus).isChest(inventory);
        menus.open(event);
        verify(event).setCancelled(true);
        doReturn(true).when(menus).isChest(inventory);
        menus.open(event);
        verify(event, times(1)).setCancelled(true);
        menus.click(click);
        menus.drag(drag);
        var survival = new LoadoutMenus(p -> false, Set.of());
        survival.click(click);
        survival.drag(drag);
        survival.open(event);
        doReturn(false).when(menus).isMenu(inventory);
        menus.click(click);
        menus.drag(drag);
        menus.open(event);
        verify(event, times(1)).setCancelled(true);
        verify(click, times(1)).setCancelled(true);
        verify(drag, times(1)).setCancelled(true);
    }
}
