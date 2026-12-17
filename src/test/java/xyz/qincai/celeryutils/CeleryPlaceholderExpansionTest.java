package xyz.qincai.celeryutils;

import org.bukkit.OfflinePlayer;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class CeleryPlaceholderExpansionTest {
    @Test void readsCurrentMembershipAndHandlesMissingPlayers() {
        var members = ConcurrentHashMap.<UUID>newKeySet();
        var expansion = new CeleryPlaceholderExpansion(members, "test");
        var player = mock(OfflinePlayer.class);
        var id = UUID.randomUUID();
        when(player.getUniqueId()).thenReturn(id);
        assertEquals("false", expansion.onRequest(null, "no_push"));
        assertEquals("false", expansion.onRequest(player, "no_push"));
        members.add(id);
        assertEquals("true", expansion.onRequest(player, "no_push"));
        members.clear();
        assertEquals("false", expansion.onRequest(player, "no_push"));
        assertNull(expansion.onRequest(player, "unknown"));
        assertTrue(expansion.persist());
    }
}
