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
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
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
    @org.junit.jupiter.api.io.TempDir java.io.File directory;
    private final Plugin plugin = mock(Plugin.class);

    @BeforeEach void setup() {
        when(plugin.getDataFolder()).thenReturn(directory);
        when(plugin.getLogger()).thenReturn(Logger.getAnonymousLogger());
        when(player.getUniqueId()).thenReturn(UUID.randomUUID());
        when(player.getWorld()).thenReturn(world);
        when(player.getLocation()).thenReturn(new Location(world, 10, 64, 10));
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
        config.loadFromString(yaml);
        config.save(new java.io.File(directory, "modules/afk/config.yml"));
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

    @Test void cameraTurningCanBeDisabled() throws Exception {
        configure("wake-on:\n  camera-turn: false");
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

    @Test void continuousRidingDoesNotNeedRepeatedKeyEvents() {
        var keys = mock(Input.class);
        when(player.isInsideVehicle()).thenReturn(true);
        when(player.getCurrentInput()).thenReturn(keys);
        when(keys.isForward()).thenReturn(true);
        module.input(new PlayerInputEvent(player, keys));
        for (int i = 0; i < 90; i++) {
            now += 1000;
            module.check(player);
            assertFalse(module.away(player));
        }
        when(keys.isForward()).thenReturn(false);
        now += 30000;
        module.check(player);
        assertTrue(module.away(player));
    }

    @Test void mountedManualAfkIgnoresStaleKeysButRespondsToCamera() {
        var keys = mock(Input.class);
        when(player.isInsideVehicle()).thenReturn(true);
        when(player.getCurrentInput()).thenReturn(keys);
        when(keys.isForward()).thenReturn(true);
        when(player.getYaw()).thenReturn(40f);
        manual();
        now += 1000;
        module.check(player);
        assertTrue(module.away(player));
        when(player.getPitch()).thenReturn(1f);
        module.check(player);
        assertFalse(module.away(player));
    }

    @Test void cameraActivityWithoutMoveEventResetsIdleTimer() {
        now += 29999;
        when(player.getYaw()).thenReturn(0.5f);
        module.check(player);
        now += 29000;
        module.check(player);
        assertFalse(module.away(player));
        now += 1000;
        module.check(player);
        assertTrue(module.away(player));
    }

    @Test void inventoryDragResetsIdleTimerAndWakesAwayPlayers() {
        var drag = mock(InventoryDragEvent.class);
        when(drag.getWhoClicked()).thenReturn(player);
        now += 29000;
        module.drag(drag);
        now += 29000;
        module.check(player);
        assertFalse(module.away(player));
        manual();
        module.drag(drag);
        assertFalse(module.away(player));
    }

    @Test void onlyPlayerInitiatedInventoryCloseWakesPlayer() {
        manual();
        var open = mock(InventoryOpenEvent.class);
        when(open.getPlayer()).thenReturn(player);
        module.open(open);
        var close = mock(InventoryCloseEvent.class);
        when(close.getPlayer()).thenReturn(player);
        when(close.getReason()).thenReturn(InventoryCloseEvent.Reason.PLUGIN);
        module.close(close);
        assertTrue(module.away(player));
        when(close.getReason()).thenReturn(InventoryCloseEvent.Reason.PLAYER);
        module.close(close);
        assertFalse(module.away(player));
    }

    @Test void forcedTeleportRotationDoesNotWakePlayer() {
        manual();
        var from = new Location(world, 1, 64, 1);
        var to = new Location(world, 42, 80, 10, 90, 10);
        module.teleport(new PlayerTeleportEvent(player, from, to));
        when(player.getYaw()).thenReturn(90f);
        when(player.getPitch()).thenReturn(10f);
        module.check(player);
        assertTrue(module.away(player));
    }
}
