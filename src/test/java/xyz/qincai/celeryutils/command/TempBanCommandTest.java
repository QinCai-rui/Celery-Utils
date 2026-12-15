package xyz.qincai.celeryutils.command;

import org.bukkit.BanList;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.scheduler.BukkitScheduler;
import org.bukkit.scheduler.BukkitTask;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import xyz.qincai.celeryutils.CeleryUtils;

import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class TempBanCommandTest {
    private final CeleryUtils plugin = mock(CeleryUtils.class);
    private final CommandSender sender = mock(CommandSender.class);
    private final YamlConfiguration config = new YamlConfiguration();
    private final Map<UUID, BukkitTask> tasks = new HashMap<>();
    private final TempBanCommand command = new TempBanCommand(plugin, config, tasks);
    private final BukkitScheduler scheduler = mock(BukkitScheduler.class);

    @Test
    void bansCachedOfflinePlayerAndSchedulesUnban() {
        var target = mock(OfflinePlayer.class);
        var id = UUID.randomUUID();
        var oldTask = mock(BukkitTask.class);
        var newTask = mock(BukkitTask.class);
        tasks.put(id, oldTask);
        when(target.getUniqueId()).thenReturn(id);
        when(target.getName()).thenReturn("Steve");
        when(scheduler.runTaskLater(eq(plugin), any(Runnable.class), eq(180_000L))).thenReturn(newTask);

        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getOfflinePlayerIfCached("Steve")).thenReturn(target);
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            long before = System.currentTimeMillis();
            assertTrue(command.onCommand(sender, null, "tempban", new String[]{"Steve", "2h30m", "Griefing", "spawn"}));
            long after = System.currentTimeMillis();

            var expires = ArgumentCaptor.forClass(Date.class);
            verify(target).banPlayer(eq("Griefing spawn"), expires.capture(), eq("Console"));
            assertTrue(expires.getValue().getTime() >= before + 9_000_000L);
            assertTrue(expires.getValue().getTime() <= after + 9_000_000L);
            verify(oldTask).cancel();
            assertSame(newTask, tasks.get(id));

            var runnable = ArgumentCaptor.forClass(Runnable.class);
            verify(scheduler).runTaskLater(eq(plugin), runnable.capture(), eq(180_000L));
            BanList<?> bans = mock(BanList.class);
            bukkit.when(() -> Bukkit.getBanList(BanList.Type.NAME)).thenReturn(bans);
            runnable.getValue().run();
            verify(bans).pardon("Steve");
            assertFalse(tasks.containsKey(id));
        }
    }

    @Test
    void stillBansAnOnlinePlayerWithoutUsingTheCache() {
        var target = mock(Player.class);
        var task = mock(BukkitTask.class);
        when(target.getUniqueId()).thenReturn(UUID.randomUUID());
        when(target.getName()).thenReturn("Alex");
        when(scheduler.runTaskLater(eq(plugin), any(Runnable.class), eq(1200L))).thenReturn(task);

        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getPlayerExact("Alex")).thenReturn(target);
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            assertTrue(command.onCommand(sender, null, "tempban", new String[]{"Alex", "1"}));
            verify(target).banPlayer(eq("Temporary ban"), any(Date.class), eq("Console"));
            bukkit.verify(() -> Bukkit.getOfflinePlayerIfCached(anyString()), never());
        }
    }

    @Test
    void rejectsUnknownNamesWithoutCreatingABan() {
        try (var bukkit = mockStatic(Bukkit.class)) {
            assertTrue(command.onCommand(sender, null, "tempban", new String[]{"Unknown", "1h"}));
            verify(sender).sendMessage(contains("Unknown"));
            bukkit.verify(() -> Bukkit.getOfflinePlayerIfCached("Unknown"));
            bukkit.verify(Bukkit::getScheduler, never());
            assertTrue(tasks.isEmpty());
        }
    }
}
