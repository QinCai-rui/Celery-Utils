package xyz.qincai.celeryutils.modules;

import org.bukkit.block.BlockState;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.inventory.DoubleChestInventory;
import org.bukkit.inventory.Inventory;

import java.util.Set;
import java.util.function.Predicate;

/** Menu titles and a null holder alone cannot distinguish a menu from storage. */
final class LoadoutMenus implements Listener {
    private final Predicate<Player> active;
    private final Set<String> trustedHolders;

    LoadoutMenus(Predicate<Player> active, Set<String> trustedHolders) {
        this.active = active;
        this.trustedHolders = trustedHolders;
    }

    @EventHandler(ignoreCancelled = true)
    public void open(InventoryOpenEvent event) {
        if (event.getPlayer() instanceof Player p && active.test(p) && isMenu(event.getInventory())
                && (!isChest(event.getInventory()) || !allows(event, trustedHolders))) event.setCancelled(true);
    }

    // Let plugins handle their buttons, then prevent vanilla inventory transfers.
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void click(InventoryClickEvent event) {
        if (event.getWhoClicked() instanceof Player p && active.test(p) && isMenu(event.getInventory()))
            event.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void drag(InventoryDragEvent event) {
        if (event.getWhoClicked() instanceof Player p && active.test(p) && isMenu(event.getInventory()))
            event.setCancelled(true);
    }

    static boolean allows(InventoryOpenEvent event, Set<String> trustedHolders) {
        var inventory = event.getInventory();
        if (inventory.getLocation() != null
                || inventory instanceof DoubleChestInventory) return false;
        var holder = inventory.getHolder();
        if (holder != null) {
            return !(holder instanceof BlockState || holder instanceof Entity)
                    && trustedHolders.contains(holder.getClass().getName());
        }
        // EssentialsC 4.3.7 opens its 27-slot RTP GUI synchronously with a null holder.
        return inventory.getSize() == 27 && StackWalker.getInstance().walk(frames -> frames.anyMatch(frame ->
                frame.getClassName().equals("net.godlycow.org.essc.modules.rtp.RTPGuiManager")
                        && frame.getMethodName().equals("openGUI")));
    }

    boolean isChest(Inventory inventory) {
        return inventory.getType() == InventoryType.CHEST;
    }

    boolean isMenu(Inventory inventory) {
        var type = inventory.getType();
        return type != InventoryType.CRAFTING && type != InventoryType.CREATIVE;
    }
}
