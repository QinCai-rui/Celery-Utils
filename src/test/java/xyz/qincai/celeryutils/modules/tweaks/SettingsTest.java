package xyz.qincai.celeryutils.modules.tweaks;

import org.bukkit.configuration.file.YamlConfiguration;
import org.junit.jupiter.api.Test;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class SettingsTest {
    @Test
    void shippedConfigLoadsAndCustomValuesOverrideDefaults() throws Exception {
        var yaml = new YamlConfiguration();
        try (var stream = getClass().getResourceAsStream("/modules/vanilla-tweaks/config.yml")) {
            assertNotNull(stream);
            yaml.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
        }
        var defaults = new Settings(yaml);
        assertTrue(defaults.contains("homing-xp"));
        assertTrue(defaults.contains("crop-xp"));
        assertEquals(64 * 64, defaults.rangeSquared);
        yaml.set("xp.range", 20);
        yaml.set("homing-xp", false);
        yaml.set("hud.interval", 0);
        var modified = new Settings(yaml);
        assertEquals(400, modified.rangeSquared);
        assertFalse(modified.contains("homing-xp"));
        assertEquals(1, modified.interval);
    }
}
