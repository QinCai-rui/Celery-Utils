package xyz.qincai.celeryutils.modules.tweaks;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;

import java.util.*;

final class Settings {
    private record Cue(String id, float volume, float pitch) {}
    private final Map<String, Cue> sounds = new HashMap<>();
    private final Set<String> enabled = new HashSet<>();
    final Set<Material> wearable = EnumSet.noneOf(Material.class);
    final YamlConfiguration config;
    final int interval, biomeInterval, delay, accelerate, particles;
    final double rangeSquared, speed, fastSpeed, mobRange, frameRange;
    final Particle trail;
    final boolean refreshTrail;

    Settings(YamlConfiguration config) {
        this.config = config;
        for (String key : config.getKeys(true)) {
            if (config.isBoolean(key) && config.getBoolean(key)) enabled.add(key);
            if (!key.startsWith("sounds.") || !config.isString(key)) continue;
            String value = config.getString(key, "").trim();
            if (value.isEmpty()) continue;
            String[] parts = value.split("\\s+");
            if (parts.length != 3) throw new IllegalArgumentException("Expected sound volume pitch for " + key);
            sounds.put(key.substring(7), new Cue(parts[0], Float.parseFloat(parts[1]), Float.parseFloat(parts[2])));
        }
        for (String pattern : config.getStringList("interactions.extra-wearables")) {
            if (pattern.startsWith("*_")) {
                for (Material item : Material.values()) if (item.name().endsWith(pattern.substring(1))) wearable.add(item);
            } else wearable.add(Material.valueOf(pattern));
        }
        interval = Math.clamp(config.getInt("hud.interval", 5), 1, 100);
        biomeInterval = Math.max(1, config.getInt("hud.biome-interval", 20) / interval);
        delay = Math.max(0, config.getInt("xp.delay", 20));
        accelerate = delay + Math.max(0, config.getInt("xp.accelerate-after", 10));
        particles = Math.max(0, config.getInt("xp.particle-interval", 4));
        refreshTrail = !config.getString("xp.trail-style", "refresh").equalsIgnoreCase("custom");
        trail = Particle.valueOf(config.getString("xp.particle", "END_ROD"));
        if (!refreshTrail && particles > 0 && trail.getDataType() != Void.class)
            throw new IllegalArgumentException("Choose a particle without extra data");
        rangeSquared = Math.pow(Math.clamp(config.getDouble("xp.range", 64), 0, 256), 2);
        speed = Math.clamp(config.getDouble("xp.speed", .6), 0, 3);
        fastSpeed = Math.clamp(config.getDouble("xp.fast-speed", 1.2), 0, 3);
        mobRange = Math.clamp(config.getDouble("hud.mob-range", 7), 0, 32);
        frameRange = Math.clamp(config.getDouble("hud.frame-clock-range", 5), 0, 32);
    }

    boolean contains(String key) { return enabled.contains(key); }

    Component message(String name, Object... values) {
        String text = config.getString("messages." + name, "");
        for (int i = 0; i < values.length; i += 2) {
            text = text.replace("{" + values[i] + "}", String.valueOf(values[i + 1]));
        }
        return LegacyComponentSerializer.legacyAmpersand().deserialize(text);
    }

    void play(Player p, String sound) {
        Cue cue = sounds.get(sound);
        if (cue != null) p.playSound(p.getLocation(), cue.id, cue.volume, cue.pitch);
    }
}
