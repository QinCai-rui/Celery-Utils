package xyz.qincai.celeryutils.modules.tweaks;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

class PlayerHistoryTest {
    @TempDir Path root;
    private final UUID id = UUID.fromString("12345678-aaaa-bbbb-cccc-ddddeeeeeeee");

    private Map<String, Integer> scores() {
        return new HashMap<>(Map.of("refresh_members", 6, "refresh_player_deaths", 17,
                "refresh_uuid1", 0x12345678, "refresh_uuid2", 0xaaaabbbb, "refresh_uuid3", 0xccccdddd,
                "refresh_uuid4", 0xeeeeeeee, "refresh_player_d_hours", 1, "refresh_player_d_minutes", 2,
                "refresh_player_d_seconds", 3, "refresh_player_d_tick", 4));
    }

    @Test
    void importsOfflinePlayerAndPreservesHistoryAcrossRenameDeathAndRestart() throws Exception {
        Files.createDirectories(root.resolve("players/advancements"));
        Files.createDirectories(root.resolve("players/stats"));
        Files.writeString(root.resolve("players/advancements/" + id + ".json"), """
                {"vanilla_refresh:biome/meadows":{"done":true},"vanilla_refresh:location/the_end":{"done":true},
                 "vanilla_refresh:biome/desert":{"done":false},"minecraft:adventure/root":{"done":true}}
                """);
        Files.writeString(root.resolve("players/stats/" + id + ".json"), """
                {"stats":{"minecraft:custom":{"minecraft:play_time":100000,"minecraft:deaths":23}}}
                """);
        Map<String, Integer> scores = scores();
        scores.put("refresh_player_dx", -53);
        var history = PlayerHistory.migrate(root, Set.of("first", "$allmembers"),
                (name, key) -> name.equals("$allmembers") ? Integer.valueOf(22) : scores.get(key), new PlayerHistory());
        Path file = root.resolve("players.json");
        history.save(file);
        var reloaded = PlayerHistory.load(file);
        var profile = reloaded.join(id, "renamed", 100200, 23, 9000);
        assertEquals(6, profile.member);
        assertEquals(17, profile.deaths);
        assertArrayEquals(new int[]{-53, 0, 0}, profile.lastDeath);
        assertEquals(Set.of("biome/meadows", "location/the_end"), profile.discoveries);
        assertEquals(3723 * 20 + 4 + 200, profile.died(100200));
        reloaded.save(file);
        var updated = PlayerHistory.load(file);
        assertEquals(18, updated.players.get(id).deaths);
        assertEquals(300, updated.players.get(id).elapsed(100500));
        assertEquals(23, updated.join(UUID.randomUUID(), "new", 0, 0, 0).member);
    }

    @Test
    void backupDoesNotReplaceNewerProgressOrAllowLostMembers() throws Exception {
        var seed = new PlayerHistory();
        seed.lastMember = 6;
        var p = seed.players.computeIfAbsent(id, ignored -> new PlayerHistory.Profile());
        p.member = 6;
        p.discoveries.add("biome/plains");
        Map<String, Integer> current = scores();
        var updated = PlayerHistory.migrate(root, Set.of("first"), (name, key) -> current.get(key), seed);
        assertEquals(17, updated.players.get(id).deaths);
        assertTrue(updated.players.get(id).discoveries.contains("biome/plains"));
        assertThrows(IOException.class, () -> PlayerHistory.migrate(root, Set.of(), (name, key) -> null, seed));
        current.remove("refresh_uuid2");
        assertThrows(IOException.class, () -> PlayerHistory.migrate(root, Set.of("first"), (name, key) -> current.get(key), seed));
    }

    @Test
    void biomeKeysMatchOldDiscoveryGroups() {
        assertEquals("meadows", Displays.category("meadow"));
        assertEquals("nether/nether_wastes", Displays.category("nether_wastes"));
        assertEquals("ocean", Displays.category("deep_frozen_ocean"));
        assertEquals("plains", Displays.category("sunflower_plains"));
    }
}
