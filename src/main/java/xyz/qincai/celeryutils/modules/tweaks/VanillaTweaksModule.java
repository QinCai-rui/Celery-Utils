package xyz.qincai.celeryutils.modules.tweaks;

import org.bukkit.*;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.scoreboard.DisplaySlot;
import xyz.qincai.celeryutils.CeleryUtils;
import xyz.qincai.celeryutils.api.CeleryModule;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.*;
import java.util.logging.Level;

public final class VanillaTweaksModule implements CeleryModule, Listener {
    private final CeleryUtils plugin;
    private final boolean gameplay;
    private final TotemEnhancements totems;
    private final Path folder;
    private Settings settings;
    private final List<BukkitTask> tasks = new ArrayList<>();
    private PlayerHistory history;
    private Gameplay mechanics;
    private Displays displays;
    private World overworld;
    private boolean paused;
    private boolean dirty;

    public VanillaTweaksModule(CeleryUtils plugin, boolean gameplay, boolean totems) {
        this.plugin = plugin;
        this.gameplay = gameplay;
        this.totems = totems ? new TotemEnhancements(plugin) : null;
        folder = plugin.getDataFolder().toPath().resolve("modules/vanilla-tweaks");
    }

    public String getName() { return "vanilla-tweaks"; }
    public boolean isEnabled() { return gameplay || totems != null; }

    public boolean initialize() {
        if (totems != null) totems.initialize();
        if (!gameplay) return true;
        try {
            if (Bukkit.getAdvancement(new NamespacedKey("vanilla_refresh", "player/tick")) != null) {
                throw new IOException("Remove Vanilla Refresh before enabling gameplay to avoid duplicate rewards");
            }
            var config = new YamlConfiguration();
            config.load(folder.resolve("config.yml").toFile());
            settings = new Settings(config);
            overworld = Bukkit.getWorlds().getFirst();
            loadHistory();
            mechanics = new Gameplay(settings);
            displays = new Displays(settings, overworld, history, () -> dirty = true);
            for (Listener listener : List.of(this, mechanics, displays)) {
                Bukkit.getPluginManager().registerEvents(listener, plugin);
            }
            for (Player player : Bukkit.getOnlinePlayers()) register(player);
            // On reload some entities are already in the world. Subsequent changes use Paper events.
            for (World world : Bukkit.getWorlds()) mechanics.seed(world);
            tasks.add(Bukkit.getScheduler().runTaskTimer(plugin, mechanics::tick, 1, 1));
            tasks.add(Bukkit.getScheduler().runTaskTimer(plugin, displays::tick, settings.interval, settings.interval));
            long saveInterval = Math.max(1, config.getLong("history-save-ticks", 200));
            tasks.add(Bukkit.getScheduler().runTaskTimer(plugin, this::save, saveInterval, saveInterval));
            setPaused(Bukkit.getOnlinePlayers().isEmpty());
            return true;
        } catch (Exception ex) {
            plugin.getLogger().log(Level.SEVERE, "Vanilla Tweaks could not start", ex);
            disable();
            return false;
        }
    }

    private void loadHistory() throws IOException {
        Path file = folder.resolve("players.json");
        if (Files.exists(file)) {
            history = PlayerHistory.load(file);
            return;
        }
        Path world = overworld.getWorldFolder().toPath().toAbsolutePath();
        while (world != null && !Files.exists(world.resolve("level.dat"))) world = world.getParent();
        if (world == null) throw new IOException("Could not locate the primary world");
        Path snapshot = folder.resolve("pre-cutover.json");
        PlayerHistory backup = Files.exists(snapshot) ? PlayerHistory.load(snapshot) : new PlayerHistory();
        var board = Bukkit.getScoreboardManager().getMainScoreboard();
        history = PlayerHistory.migrate(world, board, backup);
        history.save(file);
        var below = board.getObjective(DisplaySlot.BELOW_NAME);
        if (below != null && below.getName().equals("refresh_player_health")) board.clearSlot(DisplaySlot.BELOW_NAME);
        plugin.getLogger().info("Vanilla Tweaks imported " + history.players.size() + " profiles, last member #"
                + history.lastMember + ", " + history.players.values().stream().mapToInt(p -> p.discoveries.size()).sum()
                + " discoveries");
    }

    private void save() {
        if (!dirty) return;
        try {
            history.save(folder.resolve("players.json"));
            dirty = false;
        } catch (IOException ex) {
            plugin.getLogger().log(Level.SEVERE, "Could not save Vanilla Tweaks history; will retry", ex);
        }
    }

    public void disable() {
        tasks.forEach(BukkitTask::cancel);
        HandlerList.unregisterAll(this);
        if (mechanics != null) {
            HandlerList.unregisterAll(mechanics);
            mechanics.close();
        }
        if (displays != null) HandlerList.unregisterAll(displays);
        if (totems != null) totems.disable();
        if (paused) setPaused(false);
        save();
    }

    private void setPaused(boolean empty) {
        if (!settings.contains("pause-empty-world")) return;
        // Vanilla Refresh may have saved advance_time=false during an empty shutdown.
        for (String name : settings.config.getStringList("interactions.pause-worlds")) {
            World world = name.equals("primary") ? overworld : Bukkit.getWorld(name);
            if (world != null && !Objects.equals(world.getGameRuleValue(GameRule.DO_DAYLIGHT_CYCLE), !empty)) {
                world.setGameRule(GameRule.DO_DAYLIGHT_CYCLE, !empty);
            }
        }
        paused = empty;
    }

    private PlayerHistory.Profile register(Player p) {
        var profile = history.join(p.getUniqueId(), p.getName(), p.getStatistic(Statistic.PLAY_ONE_MINUTE),
                p.getStatistic(Statistic.DEATHS), p.getStatistic(Statistic.TIME_SINCE_DEATH));
        dirty = true;
        return profile;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void join(PlayerJoinEvent event) {
        Player p = event.getPlayer();
        var old = history.players.get(p.getUniqueId());
        boolean first = (old == null || old.member == 0) && !p.hasPlayedBefore();
        var profile = register(p);
        save();
        setPaused(false);
        displays.join(p);
        if (first && settings.contains("first-join")) {
            var welcome = settings.message("welcome", "player", p.getName(), "member", profile.member);
            for (Player listener : Bukkit.getOnlinePlayers()) if (listener.canSee(p)) listener.sendMessage(welcome);
        }
        if (settings.contains("join-leave-sounds")) {
            for (Player listener : Bukkit.getOnlinePlayers()) {
                if (listener != p && listener.canSee(p)) settings.play(listener, first ? "first-join" : "join");
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void quit(PlayerQuitEvent event) {
        Player p = event.getPlayer();
        displays.quit(p);
        mechanics.quit(p);
        if (Bukkit.getOnlinePlayers().stream().noneMatch(other -> other != p)) setPaused(true);
        if (settings.contains("join-leave-sounds")) {
            for (Player listener : Bukkit.getOnlinePlayers()) {
                if (listener != p && listener.canSee(p)) settings.play(listener, "leave");
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void death(PlayerDeathEvent event) {
        Player p = event.getEntity();
        var profile = history.players.get(p.getUniqueId());
        if (profile == null) return;
        long seconds = profile.died(p.getStatistic(Statistic.PLAY_ONE_MINUTE)) / 20;
        var loc = p.getLocation();
        profile.lastDeath = new int[]{loc.getBlockX(), loc.getBlockY(), loc.getBlockZ()};
        dirty = true;
        save();
        if (event.deathMessage() == null) return;
        if (settings.contains("death-stats")) {
            String time = "%d:%02d:%02d".formatted(seconds / 3600, seconds / 60 % 60, seconds % 60);
            Bukkit.broadcast(settings.message("death", "player", p.getName(), "time", time, "deaths", profile.deaths,
                    "unit", settings.config.getString(profile.deaths == 1 ? "messages.singular" : "messages.plural")));
        }
        if (settings.contains("death-sounds")) {
            String sound = deathSound(event);
            if (settings.contains("sounds.global-death")) {
                for (Player listener : Bukkit.getOnlinePlayers()) settings.play(listener, sound);
            } else settings.play(p, sound);
        }
    }

    private String deathSound(PlayerDeathEvent event) {
        var attacker = event.getDamageSource().getCausingEntity();
        if (attacker != null && attacker != event.getEntity()) {
            String key = "death." + attacker.getType().name().toLowerCase(Locale.ROOT);
            if (settings.config.contains("sounds." + key)) return key;
        }
        EntityDamageEvent damage = event.getEntity().getLastDamageCause();
        if (damage == null) return "death.default";
        if (event.getDamageSource().getDirectEntity() instanceof org.bukkit.entity.Trident) return "death.trident";
        String key = damage.getCause() == EntityDamageEvent.DamageCause.WITHER
                ? "death.withering" : "death." + damage.getCause().name().toLowerCase(Locale.ROOT);
        return settings.config.contains("sounds." + key) ? key : "death.default";
    }
}
