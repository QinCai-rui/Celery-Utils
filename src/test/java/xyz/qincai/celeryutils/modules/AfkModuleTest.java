package xyz.qincai.celeryutils.modules;

import net.kyori.adventure.text.Component;
import org.bukkit.Input;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.player.*;
import org.bukkit.plugin.Plugin;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AfkModuleTest {
    private final Player player = mock(Player.class);
    private final World world = mock(World.class);
    private long now = 100000;
    private AfkModule module;

    @BeforeEach void setup() {
        Plugin plugin = mock(Plugin.class);
        when(plugin.getConfig()).thenReturn(new YamlConfiguration());
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.playerListName()).thenReturn(Component.text("Player"));
        when(player.isCollidable()).thenReturn(true);
        module = new AfkModule(plugin, () -> now);
        module.check(player);
    }

    private void manual() {
        module.command(new PlayerCommandPreprocessEvent(player, "/afk", java.util.Set.of()));
        module.toggle(player);
    }

    @Test void manualSurvivesFirstTimerCheckAndZombiePushes() {
        manual();
        verify(player).setCollidable(false);
        Location from = new Location(world, 10, 64, 10);
        for (int i = 0; i < 8; i++) {
            now += 5000;
            module.check(player);
            assertTrue(module.away(player));
            var push = new PlayerMoveEvent(player, from, from.clone().add(.1, .05, 0));
            module.move(push);
            assertTrue(push.isCancelled());
            var hit = mock(EntityDamageByEntityEvent.class);
            when(hit.getEntity()).thenReturn(player);
            module.damage(hit);
            verify(hit).setCancelled(true);
        }
        var target = mock(EntityTargetLivingEntityEvent.class);
        when(target.getTarget()).thenReturn(player);
        module.target(target);
        verify(target).setCancelled(true);
        manual();
        assertFalse(module.away(player));
        verify(player).setCollidable(true);
        var hit = mock(EntityDamageByEntityEvent.class);
        when(hit.getEntity()).thenReturn(player);
        module.damage(hit);
        verify(hit, never()).setCancelled(true);
    }

    @Test void automaticAfkIgnoresPassiveEventsUntilNewInput() {
        now += 29999;
        module.check(player);
        assertFalse(module.away(player));
        now++;
        module.check(player);
        assertTrue(module.away(player));
        var plate = mock(PlayerInteractEvent.class);
        when(plate.getPlayer()).thenReturn(player);
        when(plate.getAction()).thenReturn(Action.PHYSICAL);
        module.interact(plate);
        var pickup = mock(PlayerAttemptPickupItemEvent.class);
        when(pickup.getPlayer()).thenReturn(player);
        module.pickup(pickup);
        verify(pickup).setCancelled(true);
        var keys = mock(Input.class);
        module.input(new PlayerInputEvent(player, keys));
        assertTrue(module.away(player));
        when(keys.isForward()).thenReturn(true);
        module.input(new PlayerInputEvent(player, keys));
        assertFalse(module.away(player));
        module.check(player);
        assertFalse(module.away(player));
    }

    @Test void pushesDoNotResetKickTimer() {
        manual();
        now += 599999;
        module.check(player);
        verify(player, never()).kick(any(Component.class));
        Location from = new Location(world, 1, 64, 1);
        module.move(new PlayerMoveEvent(player, from, from.clone().add(0, 0, .2)));
        now++;
        module.check(player);
        verify(player).kick(any(Component.class));
    }

    @Test void respectsBypassesAndRestoresCollisionState() {
        when(player.hasPermission("essentialsc.afk.bypass.auto")).thenReturn(true);
        when(player.hasPermission("essentialsc.afk.bypass.kick")).thenReturn(true);
        when(player.isCollidable()).thenReturn(false);
        now += 30000;
        module.check(player);
        assertFalse(module.away(player));
        manual();
        now += 600000;
        module.check(player);
        verify(player, never()).kick(any(Component.class));
        manual();
        verify(player, never()).setCollidable(true);
    }
}
