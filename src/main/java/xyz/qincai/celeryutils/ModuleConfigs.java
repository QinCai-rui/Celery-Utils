package xyz.qincai.celeryutils;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.InvalidConfigurationException;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.Plugin;

import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Prepare module files first so an interrupted migration can safely retry from the old root. */
public final class ModuleConfigs {
    private static final Map<String, List<String>> LEGACY = Map.of(
            "discord-link", List.of("discord-sync"),
            "totemenhancements", List.of("inventory-totems", "inventory-totem"));
    private final Path folder;

    ModuleConfigs(Path folder) {
        this.folder = folder;
    }

    public static YamlConfiguration read(Plugin plugin, String name) {
        return load(new java.io.File(plugin.getDataFolder(), "modules/" + name + "/config.yml").toPath());
    }

    public static List<String> spawnAreaPaths(ConfigurationSection rules) {
        var paths = new ArrayList<>(List.of("overworld", "nether", "end"));
        var custom = rules.getConfigurationSection("custom-worlds");
        if (custom != null) {
            for (String id : custom.getKeys(false)) paths.add("custom-worlds." + id);
        }
        return paths;
    }

    void prepare() {
        Path file = folder.resolve("config.yml");
        var old = load(file);
        var switches = defaults("config.yml");
        var essentials = load(folder.resolve("modules/essentials/config.yml"));
        var spawn = essentials.getConfigurationSection("spawn-protection");
        if (spawn == null) spawn = old.getConfigurationSection("modules.essentials.spawn-protection");
        if (spawn == null && old.getBoolean("modules.essentials.enabled")) spawn = new YamlConfiguration();
        // Write the new file before removing the old section. A retry keeps the saved areas.
        if (spawn != null && !Files.exists(folder.resolve("modules/spawn-protection/config.yml"))) {
            var migrated = new YamlConfiguration();
            migrated.set("overworld.enabled", spawn.getBoolean("enabled"));
            for (String key : spawn.getKeys(true)) {
                if (spawn.isConfigurationSection(key)) continue;
                String prefix = switch (key) {
                    case "enabled", "world", "radius", "center.x", "center.z", "existing-blocks" -> "overworld.";
                    default -> "";
                };
                migrated.set(prefix + key, spawn.get(key));
            }
            prepareModule("spawn-protection", migrated);
        }
        for (String name : switches.getConfigurationSection("modules").getKeys(false)) {
            prepareModule(name, old.getConfigurationSection("modules." + name));
        }
        prepareModule("totemenhancements", null);
        prepareModule("database", old.getConfigurationSection("database"));
        prepareModule("update-checker", old.getConfigurationSection("update-checker"));

        for (String key : switches.getKeys(true)) {
            if (switches.isBoolean(key) && old.isBoolean(key)) switches.set(key, old.getBoolean(key));
        }
        inherit(old, switches, "modules.discord-sync.enabled", "modules.discord-link.enabled");
        inherit(old, switches, "modules.pvp-module.enabled", "modules.loadout.enabled");
        inherit(old, switches, "modules.totemenhancements.enabled", "modules.vanilla-tweaks.totems");
        if (!old.contains("modules.spawn-protection.enabled") && old.getBoolean("modules.essentials.enabled")) {
            var areas = load(folder.resolve("modules/spawn-protection/config.yml"));
            switches.set("modules.spawn-protection.enabled", spawnAreaPaths(areas).stream()
                    .anyMatch(path -> areas.getBoolean(path + ".enabled")));
        }
        if (!old.getKeys(true).equals(switches.getKeys(true))) save(file, switches, "main");
    }

    private static void inherit(ConfigurationSection old, ConfigurationSection target, String from, String to) {
        if (!old.contains(to) && old.isBoolean(from)) target.set(to, old.getBoolean(from));
    }

    private void prepareModule(String name, ConfigurationSection legacy) {
        String path = "modules/" + name + "/config.yml";
        Path file = folder.resolve(path);
        Path source = file;
        for (String alias : LEGACY.getOrDefault(name, List.of())) {
            if (!Files.exists(source)) source = folder.resolve("modules/" + alias + "/config.yml");
        }
        var current = load(source);
        var template = defaults(path);
        int version = template.getInt("config-version");
        boolean upgrade = !Files.exists(file) || current.getInt("config-version") < version;
        if (legacy != null) {
            for (String key : legacy.getKeys(true)) {
                if (!legacy.isConfigurationSection(key) && !key.equals("enabled") && !key.equals("totems")
                        && !current.contains(key)) {
                    current.set(key, legacy.get(key));
                    upgrade = true;
                }
            }
        }
        if (name.equals("essentials") && current.contains("spawn-protection")) {
            current.set("spawn-protection", null);
            upgrade = true;
        }
        if (!upgrade) return;
        // Never insert example permissions into an administrator's list of rules.
        if (name.equals("economy-permissions") && current.isConfigurationSection("rules")) {
            template.createSection("rules");
        }
        // Preserve custom keys, nested maps and empty lists using Bukkit's YAML serializer.
        for (String key : current.getKeys(true)) {
            if (!current.isConfigurationSection(key)) template.set(key, current.get(key));
        }
        template.set("config-version", version);
        save(file, template, name);
    }

    private static YamlConfiguration load(Path file) {
        var yaml = new YamlConfiguration();
        try {
            if (Files.exists(file)) yaml.load(file.toFile());
            return yaml;
        } catch (IOException | InvalidConfigurationException e) {
            throw new IllegalStateException("Cannot read " + file, e);
        }
    }

    private static YamlConfiguration defaults(String path) {
        var yaml = new YamlConfiguration();
        try (var stream = ModuleConfigs.class.getResourceAsStream("/" + path)) {
            if (stream == null) throw new IOException("Missing resource");
            yaml.load(new InputStreamReader(stream, StandardCharsets.UTF_8));
            return yaml;
        } catch (IOException | InvalidConfigurationException e) {
            throw new IllegalStateException("Cannot read bundled " + path, e);
        }
    }

    private void save(Path file, YamlConfiguration yaml, String name) {
        try {
            Files.createDirectories(file.getParent());
            if (Files.exists(file)) {
                Path backups = Files.createDirectories(folder.resolve("backups"));
                Files.copy(file, Files.createTempFile(backups, name + "-", ".yml"), StandardCopyOption.REPLACE_EXISTING);
            }
            Path temp = Files.createTempFile(file.getParent(), "config-", ".tmp");
            try {
                yaml.save(temp.toFile());
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally {
                Files.deleteIfExists(temp);
            }
        } catch (IOException e) {
            throw new IllegalStateException("Cannot migrate " + file, e);
        }
    }
}
