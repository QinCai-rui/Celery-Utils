package xyz.qincai.celeryutils;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ModuleConfigsTest {
    @TempDir Path dir;

    private YamlConfiguration read(String file) throws Exception {
        var config = new YamlConfiguration();
        config.load(dir.resolve(file).toFile());
        return config;
    }

    @Test void preservesPreconfiguredBuilderRestrictionOnUpgrade() throws Exception {
        var loadout = dir.resolve("modules/loadout/config.yml");
        Files.createDirectories(loadout.getParent());
        Files.writeString(loadout, "config-version: 1\nrestrict-to-areas: true\n");
        var configs = new ModuleConfigs(dir);
        configs.prepare();
        configs.prepare();
        var settings = read("modules/loadout/config.yml");
        assertTrue(settings.getBoolean("restrict-to-areas"));
        assertTrue(settings.isList("safe-menu-holders"));
        assertEquals(3, settings.getInt("config-version"));
    }

    @Test void customOnlySpawnConfigSurvivesLegacySwitchMigrationAndReload() throws Exception {
        Files.writeString(dir.resolve("config.yml"), "modules:\n  essentials: {enabled: true}\n");
        var file = Files.createDirectories(dir.resolve("modules/spawn-protection")).resolve("config.yml");
        String yaml = """
                config-version: 2
                overworld: {enabled: false}
                custom-worlds:
                  portal: {enabled: true, world: 'kattersstructures:deep_blue'}
                """;
        Files.writeString(file, yaml);
        var configs = new ModuleConfigs(dir);
        configs.prepare();
        configs.prepare();
        assertTrue(read("config.yml").getBoolean("modules.spawn-protection.enabled"));
        assertEquals(yaml, Files.readString(file));
    }

    @Test void upgradesSpawnDamageOptionsWithoutLosingAreaSettings() throws Exception {
        Files.createDirectories(dir.resolve("modules/spawn-protection"));
        Files.writeString(dir.resolve("modules/spawn-protection/config.yml"),
                "config-version: 1\noverworld:\n  radius: 27\n  block-internal-player-mob-damage: false\n  block-mob-portal-travel: false\nnether:\n  enabled: true\n");
        new ModuleConfigs(dir).prepare();
        var rules = read("modules/spawn-protection/config.yml");
        assertEquals(2, rules.getInt("config-version"));
        assertEquals(27, rules.getInt("overworld.radius"));
        assertFalse(rules.getBoolean("overworld.block-internal-player-mob-damage", true));
        assertFalse(rules.getBoolean("overworld.block-mob-portal-travel", true));
        for (var area : List.of("overworld", "nether", "end")) {
            if (!area.equals("overworld")) assertTrue(rules.getBoolean(area + ".block-mob-portal-travel"));
            assertTrue(rules.getBoolean(area + ".block-cross-boundary-player-mob-damage"));
            if (!area.equals("overworld")) assertTrue(rules.getBoolean(area + ".block-internal-player-mob-damage"));
        }
    }

    @Test void migratesOnceAndKeepsTypedSettings() throws Exception {
        String original = """
                config-version: 15
                database:
                  type: MYSQL
                  password: '001: #secret'
                update-checker:
                  enabled: false
                  auto-download: false
                modules:
                  totemenhancements:
                    enabled: true
                  afk:
                    enabled: true
                    timeout-seconds: 81
                    blocked-commands: []
                    wake-on:
                      camera-turn: false
                """;
        Files.writeString(dir.resolve("config.yml"), original);
        var configs = new ModuleConfigs(dir);
        configs.prepare();
        var root = read("config.yml");
        for (var key : root.getKeys(true)) assertTrue(root.isConfigurationSection(key) || root.isBoolean(key), key);
        assertTrue(root.getBoolean("modules.afk.enabled"));
        assertTrue(root.getBoolean("modules.vanilla-tweaks.totems"));
        assertFalse(root.getBoolean("update-checker.enabled", true));
        assertFalse(read("modules/update-checker/config.yml").getBoolean("auto-download", true));
        assertEquals("001: #secret", read("modules/database/config.yml").getString("password"));
        var afk = read("modules/afk/config.yml");
        assertEquals(81, afk.getInt("timeout-seconds"));
        assertEquals(List.of(), afk.get("blocked-commands"));
        assertFalse(afk.getBoolean("wake-on.camera-turn", true));
        afk.set("timeout-seconds", 12);
        afk.save(dir.resolve("modules/afk/config.yml").toFile());
        configs.prepare();
        assertEquals(12, read("modules/afk/config.yml").getInt("timeout-seconds"));
        try (var backups = Files.list(dir.resolve("backups"))) {
            var files = backups.toList();
            assertEquals(1, files.size());
            assertEquals(original, Files.readString(files.getFirst()));
        }
    }

    @Test void splitsSpawnRulesFromEssentialsAndKeepsIndependentSwitches() throws Exception {
        Files.writeString(dir.resolve("config.yml"), "modules:\n  essentials:\n    enabled: true\n");
        Files.createDirectories(dir.resolve("modules/essentials"));
        String original = """
                config-version: 11
                gm:
                  enabled: false
                spawn-protection:
                  enabled: true
                  world: primary
                  radius: 32
                  existing-blocks: []
                  nether:
                    enabled: true
                    center: {x: -8, z: -4}
                    radius: 32
                    existing-blocks: ['-8 65 -4 STONE']
                  end:
                    enabled: false
                  bypass-permission: custom.spawn
                  usable-blocks: []
                """;
        Files.writeString(dir.resolve("modules/essentials/config.yml"), original);
        var configs = new ModuleConfigs(dir);
        configs.prepare();
        var root = read("config.yml");
        assertTrue(root.getBoolean("modules.spawn-protection.enabled"));
        var essentials = read("modules/essentials/config.yml");
        assertFalse(essentials.contains("spawn-protection"));
        assertFalse(essentials.getBoolean("gm.enabled", true));
        var file = "modules/spawn-protection/config.yml";
        var rules = read(file);
        assertTrue(rules.getBoolean("overworld.enabled"));
        assertEquals(32, rules.getInt("overworld.radius"));
        assertFalse(rules.contains("overworld.center"));
        assertTrue(rules.getBoolean("nether.enabled"));
        assertEquals(-8, rules.getInt("nether.center.x"));
        assertEquals(-4, rules.getInt("nether.center.z"));
        assertEquals(List.of("-8 65 -4 STONE"), rules.getStringList("nether.existing-blocks"));
        assertFalse(rules.getBoolean("end.enabled", true));
        assertEquals("custom.spawn", rules.getString("bypass-permission"));
        assertEquals(List.of(), rules.get("usable-blocks"));
        assertTrue(rules.getBoolean("block-pvp"));
        assertTrue(rules.getStringList("hostile-spawn-reasons").contains("NATURAL"));
        root.set("modules.spawn-protection.enabled", false);
        root.save(dir.resolve("config.yml").toFile());
        configs.prepare();
        assertFalse(read("config.yml").getBoolean("modules.spawn-protection.enabled"));
        assertEquals(rules.saveToString(), read(file).saveToString());
        try (var backups = Files.list(dir.resolve("backups"))) {
            var saved = backups.filter(p -> p.getFileName().toString().startsWith("essentials-")).toList();
            assertEquals(1, saved.size());
            assertEquals(original, Files.readString(saved.getFirst()));
        }
    }

    @Test void invalidModuleDoesNotDestroyOldRoot() throws Exception {
        String original = "database:\n  type: MYSQL\n";
        Files.writeString(dir.resolve("config.yml"), original);
        Files.createDirectories(dir.resolve("modules/database"));
        Files.writeString(dir.resolve("modules/database/config.yml"), "broken: [");
        assertThrows(IllegalStateException.class, () -> new ModuleConfigs(dir).prepare());
        assertEquals(original, Files.readString(dir.resolve("config.yml")));
    }

    @Test void upgradeKeepsOnlyConfiguredPermissionRulesAndExistingLinks() throws Exception {
        Files.createDirectories(dir.resolve("modules/economy-permissions"));
        Files.writeString(dir.resolve("modules/economy-permissions/config.yml"),
                "config-version: 2\nrules:\n  custom:\n    permission: my.custom.node\n");
        Files.createDirectories(dir.resolve("modules/discord-link"));
        Files.writeString(dir.resolve("modules/discord-link/config.yml"),
                "config-version: 2\nlinks:\n  '123456789012345678': player1\n");
        new ModuleConfigs(dir).prepare();
        var economy = read("modules/economy-permissions/config.yml");
        assertEquals(java.util.Set.of("custom"), economy.getConfigurationSection("rules").getKeys(false));
        assertEquals("my.custom.node", economy.getString("rules.custom.permission"));
        assertEquals("player1", read("modules/discord-link/config.yml").getString("links.123456789012345678"));
    }
    @Test void migratesLegacyPvpSwitchWithoutTouchingLegacyFiles() throws Exception {
        Files.writeString(dir.resolve("config.yml"), "modules:\n  pvp-module:\n    enabled: true\n");
        Files.createDirectories(dir.resolve("modules/pvp-module"));
        Files.writeString(dir.resolve("modules/pvp-module/loadouts.yml"), "legacy: retained\n");
        new ModuleConfigs(dir).prepare();
        assertTrue(read("config.yml").getBoolean("modules.loadout.enabled"));
        assertEquals("legacy: retained\n", Files.readString(dir.resolve("modules/pvp-module/loadouts.yml")));
        var root = read("config.yml");
        root.set("modules.loadout.enabled", false);
        root.save(dir.resolve("config.yml").toFile());
        new ModuleConfigs(dir).prepare();
        assertFalse(read("config.yml").getBoolean("modules.loadout.enabled"));
    }

}
