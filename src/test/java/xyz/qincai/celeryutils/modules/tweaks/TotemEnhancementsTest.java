package xyz.qincai.celeryutils.modules.tweaks;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.Test;
import xyz.qincai.celeryutils.CeleryUtils;

import java.util.UUID;

import static org.mockito.Mockito.*;

class TotemEnhancementsTest {
    @Test void onlyInterceptsTheLethalVoidHit() throws Exception {
        var plugin = mock(CeleryUtils.class);
        var listener = new TotemEnhancements(plugin);
        var config = TotemEnhancements.class.getDeclaredField("config");
        config.setAccessible(true);
        config.set(listener, new YamlConfiguration());

        var player = mock(Player.class);
        var inventory = mock(PlayerInventory.class);
        var totem = mock(ItemStack.class);
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getLocation()).thenReturn(new Location(null, 0, -80, 0));
        when(player.getInventory()).thenReturn(inventory);
        when(inventory.getItemInMainHand()).thenReturn(totem);
        when(totem.getType()).thenReturn(Material.TOTEM_OF_UNDYING);
        var hit = mock(EntityDamageEvent.class);
        when(hit.getCause()).thenReturn(EntityDamageEvent.DamageCause.VOID);
        when(hit.getEntity()).thenReturn(player);
        when(hit.getFinalDamage()).thenReturn(4.0);

        try (var bukkit = mockStatic(Bukkit.class)) {
            var scheduler = mock(BukkitScheduler.class);
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            when(scheduler.runTask(eq(plugin), any(Runnable.class))).thenReturn(mock(BukkitTask.class));

            when(player.getHealth()).thenReturn(8.0);
            listener.onVoidDamage(hit);
            verify(hit, never()).setCancelled(true);
            verifyNoInteractions(scheduler);

            when(player.getHealth()).thenReturn(4.0);
            listener.onVoidDamage(hit);
            verify(hit).setCancelled(true);
            verify(scheduler).runTask(eq(plugin), any(Runnable.class));
        }
    }
}
