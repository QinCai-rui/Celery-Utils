package xyz.qincai.celeryutils.modules;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import xyz.qincai.celeryutils.database.DatabaseManager;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class DiscordSrvWhitelistTest {
    @TempDir Path dir;
    private final UUID id = UUID.randomUUID();
    private final OfflinePlayer player = mock(OfflinePlayer.class);
    private final DiscordSrvWhitelist hook = new DiscordSrvWhitelist(new org.bukkit.configuration.MemoryConfiguration());
    private boolean listed;
    private final DatabaseManager db = new DatabaseManager(null) {
        @Override public Connection getConnection() throws SQLException {
            return DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("db"));
        }
    };

    @BeforeEach void setup() {
        hook.load(db, Logger.getAnonymousLogger());
        when(player.getUniqueId()).thenReturn(id);
        when(player.isWhitelisted()).thenAnswer(call -> listed);
        doAnswer(call -> {
            listed = call.getArgument(0);
            return null;
        }).when(player).setWhitelisted(anyBoolean());
    }

    @Test void blockedAttemptProvidesNamedProfileOnlyForMatchingUuid() {
        var named = mock(OfflinePlayer.class);
        when(named.getUniqueId()).thenReturn(id, UUID.randomUUID());
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getOfflinePlayerIfCached("Alex")).thenReturn(named);
            bukkit.when(() -> Bukkit.getOfflinePlayer(id)).thenReturn(player);
            hook.remember(id, "Alex");
            assertSame(named, hook.linkTarget(id));
            hook.remember(id, "Alex");
            assertSame(player, hook.linkTarget(id));
            hook.remember(id, "Uncached");
            assertSame(player, hook.linkTarget(id));
        }
    }

    private Player joiningPlayer() {
        var online = mock(Player.class);
        when(online.getUniqueId()).thenReturn(id);
        when(online.isWhitelisted()).thenAnswer(call -> listed);
        return online;
    }

    @Test void firstJoinRewritesOfflineGrantWithLiveProfileOnlyOnce() throws Exception {
        hook.update(db, player, "11", true);
        var online = joiningPlayer();
        hook.onJoin(online);
        hook.onJoin(online);
        verify(online, times(1)).setWhitelisted(true);
        verify(online, never()).setWhitelisted(false);
    }

    @Test void restartBetweenLinkAndJoinStillRepairsName() throws Exception {
        hook.update(db, player, "11", true);
        var restarted = new DiscordSrvWhitelist(new org.bukkit.configuration.MemoryConfiguration());
        restarted.load(db, Logger.getAnonymousLogger());
        var online = joiningPlayer();
        restarted.onJoin(online);
        verify(online).setWhitelisted(true);
    }

    @Test void joinNeverRestoresRevokedAccessOrTouchesManualGrants() throws Exception {
        var online = joiningPlayer();
        hook.update(db, player, "11", true);
        listed = false;
        hook.onJoin(online);
        hook.update(db, player, "11", true);
        hook.update(db, player, "11", false);
        listed = true;
        hook.onJoin(online);
        verify(online, never()).setWhitelisted(anyBoolean());
    }

    @Test void consoleUsesExactUuidEvenBeforeFirstJoin() {
        var console = mock(ConsoleCommandSender.class);
        var logger = Logger.getAnonymousLogger();
        String[] args = {"discordsrv", "link", id.toString(), "123456789012345678"};
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(() -> Bukkit.getOfflinePlayer(id)).thenReturn(player);
            hook.handle(mock(CommandSender.class), args, db, logger);
            hook.handle(console, new String[]{"discordsrv", "link", "Steve", "1"}, db, logger);
            hook.handle(console, new String[]{"discordsrv", "link", id.toString(), "%discordid%"}, db, logger);
            bukkit.verifyNoInteractions();
            hook.handle(console, args, db, logger);
            assertTrue(listed);
            hook.handle(console, args, db, logger);
            verify(player).setWhitelisted(true);
            args[1] = "unlink";
            hook.handle(console, args, db, logger);
            hook.handle(console, args, db, logger);
            assertFalse(listed);
            verify(player).setWhitelisted(false);
        }
    }

    @Test void leavesPreexistingEntriesAlone() throws Exception {
        listed = true;
        hook.update(db, player, "11", true);
        hook.update(db, player, "11", false);
        verify(player, never()).setWhitelisted(anyBoolean());
        assertTrue(listed);
    }

    @Test void staleUnlinkCannotRemoveNewOwnersEntry() throws Exception {
        hook.update(db, player, "11", true);
        hook.update(db, player, "22", true);
        hook.update(db, player, "11", false);
        assertTrue(listed);
        hook.update(db, player, "22", false);
        assertFalse(listed);
    }

    @Test void failedGrantDoesNotClaimLaterManualEntry() throws Exception {
        doNothing().when(player).setWhitelisted(true);
        assertThrows(IllegalStateException.class, () -> hook.update(db, player, "11", true));
        listed = true;
        hook.update(db, player, "11", false);
        assertTrue(listed);
    }
}
