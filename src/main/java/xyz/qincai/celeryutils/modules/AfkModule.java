package xyz.qincai.celeryutils.modules;

import io.papermc.paper.event.player.AsyncChatEvent;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Input;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.entity.Mob;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryOpenEvent;
import org.bukkit.event.inventory.TradeSelectEvent;
import org.bukkit.event.player.*;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import xyz.qincai.celeryutils.api.CeleryModule;
import xyz.qincai.celeryutils.ModuleConfigs;

import java.time.Duration;
import java.util.*;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

public final class AfkModule implements CeleryModule, Listener {
    private final Plugin plugin;
    private final CollisionControl collisions;
    private final LongSupplier clock;
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final List<Command> commands = new ArrayList<>();
    private BukkitTask task;
    private ConfigurationSection config;
    private long timeout, kickTimeout, cooldown, scanInterval;
    private double scanRadius;
    private boolean freeze, preventCollisions, preventDamage, preventTarget, preventPickup;
    private boolean wakeOnTurn, wakeOnKeys;
    private Set<String> blockedCommands;
    private String permissionPrefix = "essentialsc.";

    private static final class Session {
        long active, since = -1, lastManual = -1, nextTargetScan;
        float yaw, pitch;
        boolean sampled;

        boolean sampleView(Player player) {
            float nextYaw = player.getYaw(), nextPitch = player.getPitch();
            boolean turned = sampled && (yaw != nextYaw || pitch != nextPitch);
            yaw = nextYaw;
            pitch = nextPitch;
            sampled = true;
            return turned;
        }

        Component previousName, markedName;
        Session(long now) { active = now; }
        boolean away() { return since >= 0; }
    }

    public AfkModule(Plugin plugin) {
        this(plugin, System::currentTimeMillis, new CollisionControl());
    }

    AfkModule(Plugin plugin, LongSupplier clock) {
        this(plugin, clock, new CollisionControl());
    }

    public AfkModule(Plugin plugin, CollisionControl collisions) {
        this(plugin, System::currentTimeMillis, collisions);
    }

    private AfkModule(Plugin plugin, LongSupplier clock, CollisionControl collisions) {
        this.plugin = plugin;
        this.clock = clock;
        this.collisions = collisions;
        loadSettings();
    }

    private void loadSettings() {
        config = ModuleConfigs.read(plugin, "afk");
        timeout = config.getLong("timeout-seconds", 30) * 1000;
        kickTimeout = config.getLong("kick-timeout-seconds", 600) * 1000;
        cooldown = config.getLong("manual-cooldown-seconds", 60) * 1000;
        scanInterval = Math.max(1, config.getLong("target-scan-seconds", 5)) * 1000;
        scanRadius = Math.max(0, config.getDouble("target-scan-radius", 64));
        freeze = config.getBoolean("freeze-player", true);
        preventCollisions = config.getBoolean("prevent-collisions", true);
        preventDamage = config.getBoolean("prevent-damage", true);
        preventTarget = config.getBoolean("prevent-mob-target", true);
        preventPickup = config.getBoolean("prevent-pickup", true);
        wakeOnKeys = config.getBoolean("wake-on.movement-keys", true);
        wakeOnTurn = config.getBoolean("wake-on.camera-turn", true);
        List<String> commands = config.isList("blocked-commands")
                ? config.getStringList("blocked-commands") : List.of("spawn", "home", "tpa", "tpahere", "warp", "shop");
        blockedCommands = commands.stream().map(s -> s.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
    }

    public void reloadSettings(Collection<? extends Player> online) {
        var protectedPlayers = online.stream().filter(this::away).toList();
        protectedPlayers.forEach(p -> restore(p, session(p)));
        loadSettings();
        protectedPlayers.forEach(p -> apply(p, session(p)));
    }

    private String message(String key, String fallback) {
        return config.getString("messages." + key, fallback);
    }

    @Override public String getName() { return "afk"; }
    @Override public boolean isEnabled() { return task != null; }

    @Override public boolean initialize() {
        if (Bukkit.getPluginManager().getPermission("essentialsc.afk") == null)
            permissionPrefix = "celeryutils.";
        Bukkit.getPluginManager().registerEvents(this, plugin);
        register("afk", "Toggle AFK protection");
        register("afklist", "List AFK players");
        Bukkit.getOnlinePlayers().forEach(this::session);
        task = Bukkit.getScheduler().runTaskTimer(plugin,
                () -> Bukkit.getOnlinePlayers().forEach(this::check), 20, 20);
        return true;
    }

    @Override public void disable() {
        HandlerList.unregisterAll(this);
        if (task != null) task.cancel();
        task = null;
        Bukkit.getOnlinePlayers().forEach(p -> activity(p, "module disabled"));
        sessions.clear();
        var map = Bukkit.getCommandMap();
        for (Command command : commands) {
            map.getKnownCommands().values().removeIf(value -> value == command);
            command.unregister(map);
        }
        commands.clear();
    }

    private void register(String name, String description) {
        Command command = new Command(name, description, "/" + name, List.of()) {
            @Override public boolean execute(CommandSender sender, String label, String[] args) {
                if (!testPermission(sender)) return true;
                if (name.equals("afklist")) {
                    String names = Bukkit.getOnlinePlayers().stream().filter(AfkModule.this::away)
                            .filter(p -> !(sender instanceof Player viewer) || viewer.canSee(p))
                            .map(p -> p.getName() + " (" + (clock.getAsLong() - session(p).since) / 1000 + "s)")
                            .sorted().collect(Collectors.joining(", "));
                    sender.sendMessage(message("list", "AFK: {players}").replace("{players}",
                            names.isEmpty() ? message("empty-list", "none") : names));
                } else if (sender instanceof Player player) toggle(player);
                else sender.sendMessage(message("players-only", "Only players can toggle AFK."));
                return true;
            }
        };
        // Preserve existing LuckPerms assignments during migration.
        command.setPermission(permissionPrefix + name);
        if (!Bukkit.getCommandMap().register("celeryutils", command))
            plugin.getLogger().warning("/" + name + " occupied, use /celeryutils:" + name);
        commands.add(command);
    }

    private Session session(Player p) {
        return sessions.computeIfAbsent(p.getUniqueId(), id -> new Session(clock.getAsLong()));
    }

    boolean away(Player p) {
        Session s = sessions.get(p.getUniqueId());
        return s != null && s.away();
    }

    void check(Player p) {
        if (p.isDead()) return;
        Session s = session(p);
        long now = clock.getAsLong();
        // Riders can steer continuously without another input change or player move.
        // Sample controls, never the mount's displacement or other passengers' movement.
        if (s.sampleView(p) && (!s.away() || wakeOnTurn)) {
            activity(p, "camera turn");
        }
        if (!s.away() && p.isInsideVehicle() && pressed(p.getCurrentInput())) {
            s.active = now;
        }

        // Only input ends AFK. The idle threshold only controls entry.
        if (s.away()) {
            if (preventTarget && now >= s.nextTargetScan) {
                clearTargets(p);
                s.nextTargetScan = now + scanInterval;
            }
            if (kickTimeout > 0 && now - s.since >= kickTimeout && !p.hasPermission(permissionPrefix + "afk.bypass.kick"))
                p.kick(Component.text(message("kick", "You were kicked for being AFK too long!")));
        } else if (timeout > 0 && now - s.active >= timeout && !p.hasPermission(permissionPrefix + "afk.bypass.auto")) {
            enter(p, s, "idle");
        }
    }

    void toggle(Player p) {
        Session s = session(p);
        if (s.away()) {
            activity(p, "/afk");
            return;
        }
        long remaining = cooldown - (clock.getAsLong() - s.lastManual);
        if (s.lastManual >= 0 && remaining > 0) {
            p.sendMessage(message("cooldown", "Wait {seconds}s before entering AFK again.")
                    .replace("{seconds}", Long.toString((remaining + 999) / 1000)));
            return;
        }
        s.lastManual = clock.getAsLong();
        enter(p, s, "manual");
    }

    private void enter(Player p, Session s, String reason) {
        s.sampleView(p); // Ignore changes made before manual entry.
        s.since = clock.getAsLong();
        apply(p, s);
        if (preventTarget) {
            clearTargets(p);
            s.nextTargetScan = s.since + scanInterval;
        }
        transition(p, true, reason);
    }

    private void clearTargets(Player player) {
        for (Mob mob : player.getWorld().getNearbyEntitiesByType(Mob.class, player.getLocation(), scanRadius)) {
            if (!player.equals(mob.getTarget())) continue;
            mob.setTarget(null);
            if (mob.getTarget() == null) mob.getPathfinder().stopPathfinding();
        }
    }

    private void apply(Player p, Session s) {
        if (preventCollisions) {
            collisions.acquire(p, this);
        }
        if (config.getBoolean("tab-prefix-enabled", true)) {
            s.previousName = p.playerListName();
            s.markedName = Component.text(message("tab-prefix", "[AFK] "), NamedTextColor.GOLD).append(s.previousName);
            p.playerListName(s.markedName);
        }
        if (config.getBoolean("title-enabled", true)) {
            Duration fade = Duration.ofMillis(Math.max(0, config.getLong("title-fade-millis", 300)));
            p.showTitle(Title.title(Component.text(message("title", "You are now AFK"), NamedTextColor.GOLD),
                    Component.text(message("subtitle", "Press a movement key or use /afk to return")),
                    Title.Times.times(fade, Duration.ofSeconds(Math.max(0, config.getLong("title-duration-seconds", 86400))), fade)));
        }
    }

    private void restore(Player p, Session s) {
        if (preventCollisions) collisions.release(p, this);
        if (s.markedName != null && s.markedName.equals(p.playerListName())) p.playerListName(s.previousName);
        s.markedName = null;
        if (config.getBoolean("title-enabled", true)) p.clearTitle();
    }

    private void transition(Player p, boolean entering, String reason) {
        if (config.getBoolean("log-transitions", true))
            plugin.getLogger().info(p.getName() + (entering ? " entered" : " left") + " AFK (" + reason + ")");
        if (config.getBoolean("broadcast-enabled", false)) {
            String text = entering ? message("enter", "{player} is now AFK.") : message("leave", "{player} is no longer AFK.");
            for (Player viewer : Bukkit.getOnlinePlayers()) {
                if (viewer.canSee(p)) viewer.sendMessage(text.replace("{player}", p.getName()));
            }
        }
    }

    private void activity(Player p, String reason) {
        Session s = session(p);
        s.active = clock.getAsLong();
        if (!s.away()) return;
        s.since = -1;
        restore(p, s);
        transition(p, false, reason);
    }

    @EventHandler public void join(PlayerJoinEvent e) { session(e.getPlayer()); }
    @EventHandler public void quit(PlayerQuitEvent e) {
        activity(e.getPlayer(), "disconnect");
        sessions.remove(e.getPlayer().getUniqueId());
    }
    @EventHandler public void death(PlayerDeathEvent e) { activity(e.getEntity(), "death"); }
    @EventHandler public void respawn(PlayerRespawnEvent e) { activity(e.getPlayer(), "respawn"); }

    private static boolean pressed(Input i) {
        return i.isForward() || i.isBackward() || i.isLeft() || i.isRight()
                || i.isJump() || i.isSneak() || i.isSprint();
    }

    @EventHandler public void input(PlayerInputEvent e) {
        if (pressed(e.getInput()) && (wakeOnKeys || !away(e.getPlayer()))) activity(e.getPlayer(), "movement key");
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void teleport(PlayerTeleportEvent e) {
        // A server teleport can rotate the camera without player input.
        var destination = e.getTo();
        Session s = sessions.get(e.getPlayer().getUniqueId());
        if (s != null && destination != null) {
            s.yaw = destination.getYaw();
            s.pitch = destination.getPitch();
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void move(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        // Passive displacement alone must never wake a protected player.
        if (away(p)) {
            if (wakeOnTurn && e.hasChangedOrientation()) activity(p, "camera turn");
            else if (freeze && e.hasChangedPosition()) e.setCancelled(true);
        } else if (e.hasChangedOrientation() || pressed(p.getCurrentInput())) {
            activity(p, "movement");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void damage(EntityDamageEvent e) {
        if (preventDamage && e.getEntity() instanceof Player p && away(p)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void target(EntityTargetLivingEntityEvent e) {
        if (preventTarget && e.getTarget() instanceof Player p && away(p)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void pickup(PlayerAttemptPickupItemEvent e) {
        if (preventPickup && away(e.getPlayer())) e.setCancelled(true);
    }

    // Never let players attack or manipulate the world while remaining protected.
    private void action(Player p, Cancellable event, String key, String reason) {
        if (away(p) && !config.getBoolean("wake-on." + key, true)) event.setCancelled(true);
        else activity(p, reason);
    }

    @EventHandler public void interact(PlayerInteractEvent e) {
        if (e.getAction() != Action.PHYSICAL) action(e.getPlayer(), e, "interaction", "click");
    }
    @EventHandler public void use(PlayerInteractEntityEvent e) { action(e.getPlayer(), e, "interaction", "entity interaction"); }
    @EventHandler public void attack(PrePlayerAttackEntityEvent e) { action(e.getPlayer(), e, "attack", "attack"); }
    @EventHandler public void swap(PlayerSwapHandItemsEvent e) { action(e.getPlayer(), e, "inventory", "swap hands"); }
    @EventHandler public void drop(PlayerDropItemEvent e) { action(e.getPlayer(), e, "inventory", "drop"); }
    @EventHandler public void slot(PlayerItemHeldEvent e) { action(e.getPlayer(), e, "inventory", "hotbar"); }
    @EventHandler public void inventory(InventoryClickEvent e) {
        if (e.getWhoClicked() instanceof Player p) action(p, e, "inventory", "inventory");
    }
    @EventHandler public void drag(InventoryDragEvent e) {
        if (e.getWhoClicked() instanceof Player p) action(p, e, "inventory", "inventory drag");
    }
    @EventHandler public void trade(TradeSelectEvent e) {
        if (e.getWhoClicked() instanceof Player p) action(p, e, "inventory", "trade selection");
    }
    @EventHandler public void open(InventoryOpenEvent e) {
        // Plugins can open menus for idle players. Wait for actual input to remove protection.
        if (e.getPlayer() instanceof Player p && !away(p)) activity(p, "inventory open");
    }
    @EventHandler public void close(InventoryCloseEvent e) {
        if (e.getReason() == InventoryCloseEvent.Reason.PLAYER && e.getPlayer() instanceof Player p)
            inventoryInput(p, "inventory close");
    }
    @EventHandler public void recipe(PlayerRecipeBookClickEvent e) {
        inventoryInput(e.getPlayer(), "recipe selection");
    }
    @EventHandler public void recipeSettings(PlayerRecipeBookSettingsChangeEvent e) {
        inventoryInput(e.getPlayer(), "recipe book");
    }

    private void inventoryInput(Player p, String reason) {
        if (!away(p) || config.getBoolean("wake-on.inventory", true)) activity(p, reason);
    }

    @EventHandler public void chat(AsyncChatEvent e) {
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (isEnabled() && p.isOnline() && (!away(p) || config.getBoolean("wake-on.chat", true))) activity(p, "chat");
        });
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void command(PlayerCommandPreprocessEvent e) {
        String name = e.getMessage().substring(1).split(" ", 2)[0].toLowerCase(Locale.ROOT);
        name = name.substring(name.lastIndexOf(':') + 1);
        if (name.equals("afk")) return; // The command itself performs the toggle.
        if (away(e.getPlayer()) && blockedCommands.contains(name)) {
            e.setCancelled(true);
            e.getPlayer().sendMessage(message("blocked", "Leave AFK with /afk first."));
            return;
        }
        if (!away(e.getPlayer()) || config.getBoolean("wake-on.commands", true)) activity(e.getPlayer(), "command");
    }
}
