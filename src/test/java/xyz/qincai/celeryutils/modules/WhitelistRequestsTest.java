package xyz.qincai.celeryutils.modules;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.scheduler.BukkitScheduler;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import xyz.qincai.celeryutils.database.DatabaseManager;
import xyz.qincai.celeryutils.modules.WhitelistRequests.Request;

import java.nio.file.Path;
import java.sql.DriverManager;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class WhitelistRequestsTest {
    @Test
    void rejectsSentencesAndHintsOnlyOnRepeat() {
        assertTrue(DiscordWhitelistChannelModule.validName("My_IGN3"));
        for (String text : new String[]{"please add Steve", "Steve Alex", "!undo", "x", "Steve!", "12345678901234567"})
            assertFalse(DiscordWhitelistChannelModule.validName(text));
        var module = new DiscordWhitelistChannelModule(null);
        assertFalse(module.limitMessage(1, "Steve").contains("!remove"));
        assertTrue(module.limitMessage(1, "Alex").contains("!remove"));
        assertFalse(module.limitMessage(2, "Alex").contains("!remove"));
    }

    @Test
    void undoSurvivesRestartAndReleasesOneSlotForBothIds(@TempDir Path dir) throws Exception {
        var db = new DatabaseManager(null) {
            @Override public java.sql.Connection getConnection() throws java.sql.SQLException {
                return DriverManager.getConnection("jdbc:sqlite:" + dir.resolve("db"));
            }
        };
        try (var conn = db.getConnection(); var stmt = conn.createStatement()) {
            stmt.executeUpdate("CREATE TABLE whitelist_owners (uuid TEXT PRIMARY KEY, discord_id BIGINT)");
            stmt.executeUpdate("CREATE TABLE discord_whitelist (discord_id BIGINT PRIMARY KEY, count INT)");
        }
        UUID online = UUID.randomUUID(), offline = UUID.randomUUID();
        var request = new Request(123, 10, "Steve", Set.of(online, offline));
        new WhitelistRequests(db).save(request, 2, true);
        var store = new WhitelistRequests(db);
        assertNull(store.find(123, 11));
        assertEquals(request, store.find(123, 10));
        assertEquals(request, store.byName("steve", 10));
        assertEquals(10L, store.ownerOf(request.ids()));

        var module = new DiscordWhitelistChannelModule(null);
        module.requests = store;
        module.userWhitelistCount.put(10L, 2);
        var scheduler = mock(BukkitScheduler.class);
        when(scheduler.callSyncMethod(isNull(), any())).thenAnswer(i ->
                CompletableFuture.completedFuture(i.<Callable<?>>getArgument(1).call()));
        try (var bukkit = mockStatic(Bukkit.class)) {
            bukkit.when(Bukkit::getScheduler).thenReturn(scheduler);
            var first = mock(OfflinePlayer.class);
            var second = mock(OfflinePlayer.class);
            bukkit.when(() -> Bukkit.getOfflinePlayer(online)).thenReturn(first);
            bukkit.when(() -> Bukkit.getOfflinePlayer(offline)).thenReturn(second);
            when(first.isWhitelisted()).thenReturn(true);
            when(second.isWhitelisted()).thenReturn(true);
            assertTrue(module.removeRequest(request).contains("`Steve`"));
            verify(first).setWhitelisted(false);
            verify(second).setWhitelisted(false);
        }
        assertNull(store.find(123, 10));
        assertNull(store.ownerOf(request.ids()));
        try (var conn = db.getConnection(); var stmt = conn.createStatement();
             var rows = stmt.executeQuery("SELECT count FROM discord_whitelist WHERE discord_id=10")) {
            assertTrue(rows.next());
            assertEquals(1, rows.getInt(1));
        }
        store.save(new Request(124, 10, "Steve", request.ids()), 2, true);
        assertNull(store.find(123, 10));
        assertNotNull(store.find(124, 10));
    }
}
