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
    private final Plugin plugin = mock(Plugin.class);

    @BeforeEach void setup() {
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

    private void configure(String yaml) throws Exception {
        var config = new YamlConfiguration();
        config.loadFromString("modules:\n  afk:\n" + yaml.indent(4));
        when(plugin.getConfig()).thenReturn(config);
        module.reloadSettings(java.util.List.of(player));
    }

    @Test void protectionSwitchesAreIndependent() throws Exception {
        configure("""
                freeze-player: false
                prevent-collisions: false
                prevent-mob-target: false
                prevent-pickup: false
                title-enabled: false
                tab-prefix-enabled: false
                """);
        manual();
        var from = new Location(world, 1, 64, 1);
        var push = new PlayerMoveEvent(player, from, from.clone().add(.2, 0, 0));
        module.move(push);
        assertFalse(push.isCancelled());
        assertTrue(module.away(player));
        var target = mock(EntityTargetLivingEntityEvent.class);
        when(target.getTarget()).thenReturn(player);
        module.target(target);
        verify(target, never()).setCancelled(true);
        var pickup = mock(PlayerAttemptPickupItemEvent.class);
        when(pickup.getPlayer()).thenReturn(player);
        module.pickup(pickup);
        verify(pickup, never()).setCancelled(true);
        var damage = mock(EntityDamageByEntityEvent.class);
        when(damage.getEntity()).thenReturn(player);
        module.damage(damage);
        verify(damage).setCancelled(true);
        manual();
        verify(player, never()).setCollidable(anyBoolean());
        verify(player, never()).playerListName(any(Component.class));
        verify(player, never()).clearTitle();
    }

    @Test void reloadPreservesKickDeadlineAndAppliesNewRules() throws Exception {
        manual();
        now += 9000;
        configure("""
                kick-timeout-seconds: 10
                prevent-damage: false
                messages:
                  kick: Timed out
                """);
        assertTrue(module.away(player));
        var damage = mock(EntityDamageByEntityEvent.class);
        when(damage.getEntity()).thenReturn(player);
        module.damage(damage);
        verify(damage, never()).setCancelled(true);
        now += 1000;
        module.check(player);
        verify(player).kick(Component.text("Timed out"));
    }

    @Test void disabledWakeActionsCannotAttackAndManualExitStillWorks() throws Exception {
        configure("""
                manual-cooldown-seconds: 0
                wake-on:
                  movement-keys: false
                  attack: false
                  commands: false
                blocked-commands: [warp]
                """);
        manual();
        var attack = mock(io.papermc.paper.event.player.PrePlayerAttackEntityEvent.class);
        when(attack.getPlayer()).thenReturn(player);
        module.attack(attack);
        verify(attack).setCancelled(true);
        Input keys = mock(Input.class);
        when(keys.isForward()).thenReturn(true);
        module.input(new PlayerInputEvent(player, keys));
        var warp = new PlayerCommandPreprocessEvent(player, "/EssentialsC:Warp town", java.util.Set.of());
        module.command(warp);
        assertTrue(warp.isCancelled());
        var home = new PlayerCommandPreprocessEvent(player, "/home", java.util.Set.of());
        module.command(home);
        assertFalse(home.isCancelled());
        assertTrue(module.away(player));
        manual();
        assertFalse(module.away(player));
        manual();
        assertTrue(module.away(player));
    }

    @Test void cameraTurningIsOptIn() throws Exception {
        manual();
        var from = new Location(world, 1, 64, 1);
        var to = from.clone();
        to.setYaw(45);
        module.move(new PlayerMoveEvent(player, from, to));
        assertTrue(module.away(player));
        configure("wake-on:\n  camera-turn: true");
        module.move(new PlayerMoveEvent(player, from, to));
        assertFalse(module.away(player));
    }
}
