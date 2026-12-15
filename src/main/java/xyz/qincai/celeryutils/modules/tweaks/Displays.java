package xyz.qincai.celeryutils.modules.tweaks;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.*;
import org.bukkit.entity.*;
import org.bukkit.event.*;
import org.bukkit.event.entity.CreatureSpawnEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.util.RayTraceResult;

import java.util.*;
import java.time.Duration;

final class Displays implements Listener {
    private final Settings enabled;
    private final World overworld;
    private final PlayerHistory history;
    private final Runnable changed;
    private final Map<UUID, Integer> welcome = new HashMap<>();
    private final Map<UUID, Location> positions = new HashMap<>();
    private long day;
    private int cycle;

    Displays(Settings enabled, World overworld, PlayerHistory history, Runnable changed) {
        this.enabled = enabled;
        this.overworld = overworld;
        this.history = history;
        this.changed = changed;
        day = overworld.getFullTime() / 24000;
    }

    void join(Player p) { welcome.put(p.getUniqueId(), enabled.config.getInt("hud.join-delay")); }

    void quit(Player p) {
        welcome.remove(p.getUniqueId());
        positions.remove(p.getUniqueId());
    }

    void tick() {
        long today = overworld.getFullTime() / 24000;
        boolean morning = day != today;
        day = today;
        cycle++;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.isDead() || p.getGameMode() == GameMode.SPECTATOR) continue;
            UUID id = p.getUniqueId();
            if (!history.players.containsKey(id)) continue;
            if (morning && enabled.contains("day-counter")) welcome.put(id, 0);
            Integer delay = welcome.get(id);
            if (delay != null) {
                if (delay <= 0 && enabled.contains("day-counter")) p.sendActionBar(enabled.message("day", "day", displayDay()));
                if (delay - enabled.interval <= -enabled.config.getInt("hud.day-duration") || !enabled.contains("day-counter")) welcome.remove(id);
                else welcome.put(id, delay - enabled.interval);
                continue;
            }
            if (cycle % enabled.biomeInterval == 0 && enabled.contains("biome-discovery")) biome(p);
            if (p.getScoreboardTags().contains("1_splatus_actionbar_disabled_2")) continue;
            Component text = held(p, p.getInventory().getItemInMainHand());
            if (text == null && enabled.contains("hud.check-offhand")) text = held(p, p.getInventory().getItemInOffHand());
            if (text != null) p.sendActionBar(text);
            else target(p);
        }
    }

    private long displayDay() { return day + enabled.config.getInt("hud.first-day"); }

    private Component clock() {
        long time = (overworld.getTime() + 6000) % 24000;
        long hour = time / 1000;
        long minute = time % 1000 * 60 / 1000;
        String value = enabled.contains("hud.clock-24h") ? "%02d:%02d".formatted(hour, minute)
                : "%d:%02d %s".formatted((hour + 11) % 12 + 1, minute, hour < 12 ? "AM" : "PM");
        return enabled.message("clock", "day", displayDay(), "time", value);
    }

    private Component held(Player p, ItemStack item) {
        if (item.getType() == Material.CLOCK && enabled.contains("clock")) return clock();
        if (item.getType() == Material.COMPASS && enabled.contains("compass")) {
            Location loc = p.getLocation();
            return enabled.message("compass", "x", loc.getBlockX(), "y", loc.getBlockY(), "z", loc.getBlockZ(), "direction", p.getFacing());
        }
        if (item.getType() == Material.RECOVERY_COMPASS && enabled.contains("recovery-compass")) {
            Location loc = p.getLastDeathLocation();
            int[] xyz = history.players.get(p.getUniqueId()).lastDeath;
            if (loc != null) xyz = new int[]{loc.getBlockX(), loc.getBlockY(), loc.getBlockZ()};
            return xyz == null ? enabled.message("no-death") : enabled.message("recovery", "x", xyz[0], "y", xyz[1], "z", xyz[2]);
        }
        return null;
    }

    private void target(Player p) {
        boolean health = enabled.contains("mob-health");
        boolean clock = enabled.contains("clock");
        if (!health && !clock) return;
        Location eye = p.getEyeLocation();
        RayTraceResult result = p.getWorld().rayTrace(eye, eye.getDirection(), Math.max(enabled.mobRange, enabled.frameRange),
                FluidCollisionMode.NEVER, true, .1,
                e -> (health && e instanceof Mob mob && !mob.isInvisible() && p.canSee(e)
                        && eye.distanceSquared(mob.getLocation()) <= enabled.mobRange * enabled.mobRange)
                        || (clock && e instanceof ItemFrame frame && frame.getItem().getType() == Material.CLOCK
                        && eye.distanceSquared(frame.getLocation()) <= enabled.frameRange * enabled.frameRange));
        if (result == null) return;
        if (result.getHitEntity() instanceof Mob mob) {
            Component name = enabled.contains("hud.show-mob-name") ? mob.name() : Component.empty();
            String hp = String.valueOf((int) Math.ceil(mob.getHealth()));
            if (enabled.contains("hud.show-max-health")) hp += "/" + (int) Math.ceil(mob.getMaxHealth());
            p.sendActionBar(name.append(enabled.message("health", "health", hp)));
        } else if (result.getHitEntity() instanceof ItemFrame) {
            p.sendActionBar(clock());
        }
    }

    static String category(String biome) {
        return switch (biome) {
            case "eroded_badlands", "wooded_badlands" -> "badlands";
            case "old_growth_birch_forest" -> "birch_forest";
            case "sparse_jungle", "bamboo_jungle" -> "jungle";
            case "meadow" -> "meadows";
            case "sunflower_plains" -> "plains";
            case "savanna_plateau", "windswept_savanna" -> "savanna";
            case "grove", "snowy_slopes", "frozen_peaks" -> "snowy_mountains";
            case "windswept_gravelly_hills" -> "windswept_hills";
            case "nether_wastes", "crimson_forest", "warped_forest", "soul_sand_valley", "basalt_deltas" -> "nether/" + biome;
            default -> biome.endsWith("_ocean") ? "ocean" : biome;
        };
    }

    private void biome(Player p) {
        Location loc = p.getLocation();
        Location last = positions.put(p.getUniqueId(), loc);
        if (last != null && last.getWorld() == loc.getWorld() && last.getBlockX() == loc.getBlockX()
                && last.getBlockY() == loc.getBlockY() && last.getBlockZ() == loc.getBlockZ()) return;
        NamespacedKey key = loc.getBlock().getBiome().getKey();
        if (key.getKey().equals("the_void") || p.getWorld().getEnvironment() == World.Environment.THE_END) return;
        String group = key.getNamespace().equals("minecraft") ? category(key.getKey()) : key.getNamespace() + "/" + key.getKey();
        discover(p, "biome/" + group, Component.translatable("biome." + key.getNamespace() + "." + key.getKey(), NamedTextColor.YELLOW));
    }

    private void discover(Player p, String key, Component title) {
        var profile = history.players.get(p.getUniqueId());
        if (profile == null || !profile.discoveries.add(key)) return;
        changed.run();
        subtitle(p, title);
    }

    private void subtitle(Player p, Component text) {
        var stay = Duration.ofMillis(50L * Math.max(1, enabled.config.getInt("hud.subtitle-duration")));
        p.showTitle(Title.title(Component.empty(), text, Title.Times.times(Duration.ofSeconds(1), stay, Duration.ofSeconds(1))));
        enabled.play(p, "discovery");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void dimension(PlayerChangedWorldEvent event) {
        if (!enabled.contains("event-subtitles")) return;
        Player p = event.getPlayer();
        switch (p.getWorld().getEnvironment()) {
            case NETHER -> { if (enabled.contains("hud.show-nether")) discover(p, "location/the_nether", enabled.message("nether")); }
            case THE_END -> { if (enabled.contains("hud.show-end")) discover(p, "location/the_end", enabled.message("end")); }
            default -> { }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void gateway(PlayerTeleportEvent event) {
        if (enabled.contains("event-subtitles") && enabled.contains("hud.show-outer-end")
                && event.getCause() == PlayerTeleportEvent.TeleportCause.END_GATEWAY)
            discover(event.getPlayer(), "location/the_outer_end", enabled.message("outer-end"));
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void wither(CreatureSpawnEvent event) {
        if (enabled.contains("event-subtitles") && enabled.contains("hud.show-wither")
                && event.getSpawnReason() == CreatureSpawnEvent.SpawnReason.BUILD_WITHER) {
            double range = Math.clamp(enabled.config.getDouble("hud.wither-range"), 1, 128);
            for (Player p : event.getLocation().getWorld().getNearbyPlayers(event.getLocation(), range))
                subtitle(p, enabled.message("wither"));
        }
    }
}
