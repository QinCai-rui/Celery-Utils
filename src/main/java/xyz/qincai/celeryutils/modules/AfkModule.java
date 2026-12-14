package xyz.qincai.celeryutils.modules;

import io.papermc.paper.event.player.AsyncChatEvent;
import io.papermc.paper.event.player.PrePlayerAttackEntityEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Input;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.*;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.*;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.*;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import xyz.qincai.celeryutils.api.CeleryModule;

import java.time.Duration;
import java.util.*;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

public final class AfkModule implements CeleryModule, Listener {
    private final Plugin plugin;
    private final LongSupplier clock;
    private final Map<UUID, Session> sessions = new HashMap<>();
    private final List<Command> commands = new ArrayList<>();
    private BukkitTask task;
    private final long timeout, kickTimeout;
    private String permissionPrefix = "essentialsc.";

    private static final class Session {
        long active, since = -1, lastManual = -1;
        boolean collidable;
        Component previousName, markedName;
        Session(long now) { active = now; }
        boolean away() { return since >= 0; }
    }

    public AfkModule(Plugin plugin) {
        this(plugin, System::currentTimeMillis);
    }

    AfkModule(Plugin plugin, LongSupplier clock) {
        this.plugin = plugin;
        this.clock = clock;
        timeout = plugin.getConfig().getLong("modules.afk.timeout-seconds", 30) * 1000;
        kickTimeout = plugin.getConfig().getLong("modules.afk.kick-timeout-seconds", 600) * 1000;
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
                    sender.sendMessage("AFK: " + (names.isEmpty() ? "none" : names));
                } else if (sender instanceof Player player) toggle(player);
                else sender.sendMessage("Only players can toggle AFK.");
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
        // Only input ends AFK. The idle threshold only controls entry.
        if (s.away()) {
            if (kickTimeout > 0 && now - s.since >= kickTimeout && !p.hasPermission(permissionPrefix + "afk.bypass.kick"))
                p.kick(Component.text("You were kicked for being AFK too long!"));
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
        if (s.lastManual >= 0 && clock.getAsLong() - s.lastManual < 60000) {
            p.sendMessage("Wait one minute between manual AFK entries.");
            return;
        }
        s.lastManual = clock.getAsLong();
        enter(p, s, "manual");
    }

    private void enter(Player p, Session s, String reason) {
        s.since = clock.getAsLong();
        s.collidable = p.isCollidable();
        p.setCollidable(false);
        s.previousName = p.playerListName();
        s.markedName = Component.text("[AFK] ", NamedTextColor.GOLD).append(s.previousName);
        p.playerListName(s.markedName);
        p.showTitle(Title.title(Component.text("You are now AFK", NamedTextColor.GOLD),
                Component.text("Press a movement key or use /afk to return"),
                Title.Times.times(Duration.ofMillis(300), Duration.ofDays(1), Duration.ofMillis(300))));
        plugin.getLogger().info(p.getName() + " entered AFK (" + reason + ")");
    }

    private void activity(Player p, String reason) {
        Session s = session(p);
        s.active = clock.getAsLong();
        if (!s.away()) return;
        s.since = -1;
        p.setCollidable(s.collidable);
        if (s.markedName.equals(p.playerListName())) p.playerListName(s.previousName);
        p.clearTitle();
        plugin.getLogger().info(p.getName() + " left AFK (" + reason + ")");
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
        if (pressed(e.getInput())) activity(e.getPlayer(), "movement key");
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void move(PlayerMoveEvent e) {
        Player p = e.getPlayer();
        // Position, camera corrections and stale held keys cannot prove new input.
        if (away(p)) {
            if (e.hasChangedPosition()) e.setCancelled(true);
        } else if (e.hasChangedOrientation() || pressed(p.getCurrentInput())) {
            activity(p, "movement");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void damage(EntityDamageEvent e) {
        if (e.getEntity() instanceof Player p && away(p)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void target(EntityTargetLivingEntityEvent e) {
        if (e.getTarget() instanceof Player p && away(p)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void pickup(PlayerAttemptPickupItemEvent e) {
        if (away(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler public void interact(PlayerInteractEvent e) {
        if (e.getAction() != Action.PHYSICAL) activity(e.getPlayer(), "click");
    }
    @EventHandler public void use(PlayerInteractEntityEvent e) { activity(e.getPlayer(), "entity interaction"); }
    @EventHandler public void attack(PrePlayerAttackEntityEvent e) { activity(e.getPlayer(), "attack"); }
    @EventHandler public void swap(PlayerSwapHandItemsEvent e) { activity(e.getPlayer(), "swap hands"); }
    @EventHandler public void drop(PlayerDropItemEvent e) { activity(e.getPlayer(), "drop"); }
    @EventHandler public void slot(PlayerItemHeldEvent e) { activity(e.getPlayer(), "hotbar"); }
    @EventHandler public void inventory(InventoryClickEvent e) {
        if (e.getWhoClicked() instanceof Player p) activity(p, "inventory");
    }
    @EventHandler public void chat(AsyncChatEvent e) {
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTask(plugin, () -> {
            if (isEnabled() && p.isOnline()) activity(p, "chat");
        });
    }

    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void command(PlayerCommandPreprocessEvent e) {
        String name = e.getMessage().substring(1).split(" ", 2)[0].toLowerCase(Locale.ROOT);
        name = name.substring(name.lastIndexOf(':') + 1);
        if (name.equals("afk")) return; // The command itself performs the toggle.
        if (away(e.getPlayer()) && Set.of("spawn", "home", "tpa", "tpahere", "warp", "shop").contains(name)) {
            e.setCancelled(true);
            e.getPlayer().sendMessage("Leave AFK with /afk first.");
            return;
        }
        activity(e.getPlayer(), "command");
    }
}
