package xyz.qincai.celeryutils.modules;

import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.Location;
import org.bukkit.entity.Entity;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockMultiPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityPlaceEvent;
import org.bukkit.event.block.BlockFertilizeEvent;
import org.bukkit.event.world.StructureGrowEvent;
import org.bukkit.event.hanging.HangingPlaceEvent;
import org.bukkit.event.entity.ProjectileLaunchEvent;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.entity.Boat;
import org.bukkit.entity.AbstractHorse;
import org.bukkit.block.Campfire;
import org.bukkit.inventory.CampfireRecipe;
import org.bukkit.event.*;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.Action;
import org.bukkit.block.EnderChest;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.*;
import org.bukkit.inventory.ItemStack;
import xyz.qincai.celeryutils.CeleryUtils;
import xyz.qincai.celeryutils.ModuleConfigs;
import xyz.qincai.celeryutils.api.CeleryModule;
import xyz.qincai.celeryutils.command.CeleryCommand;
import xyz.qincai.celeryutils.command.CommandRegistrar;

import java.sql.*;
import java.util.*;
import java.util.logging.Level;

/** The player file keeps the session marker alongside the creative inventory. */
public final class LoadoutModule implements CeleryModule, Listener {
    private static final NamespacedKey SESSION = new NamespacedKey("celeryutils", "loadout_session");
    private final CeleryUtils plugin;
    private final Set<UUID> active = new HashSet<>();
    private final Set<UUID> bypassSessions = new HashSet<>();
    private final Set<UUID> changing = new HashSet<>();
    private final Set<UUID> failed = new HashSet<>();
    private CommandRegistrar registrar;
    private LoadoutMenus menus;
    private final BuilderMobs builderMobs = new BuilderMobs(this::active);
    private boolean restrictToAreas;
    private BukkitTask confinementTask;
    private boolean running;

    public LoadoutModule(CeleryUtils plugin) { this.plugin = plugin; }
    public String getName() { return "loadout"; }
    public boolean isEnabled() { return plugin.getConfig().getBoolean("modules.loadout.enabled", false); }

    public boolean initialize() {
        try (Connection c = plugin.getDatabaseManager().getConnection(); Statement s = c.createStatement()) {
            s.executeUpdate("CREATE TABLE IF NOT EXISTS loadout_recovery (minecraft_uuid VARCHAR(36) PRIMARY KEY, session_id VARCHAR(36) NOT NULL, inventory LONGTEXT NOT NULL, held_slot INTEGER NOT NULL, xp_level INTEGER NOT NULL, xp_progress FLOAT NOT NULL, xp_total INTEGER NOT NULL)");
        } catch (SQLException e) {
            plugin.getLogger().log(Level.SEVERE, "Loadout recovery database unavailable", e);
            // Keep the listener installed: players must not join without checking recovery.
        }
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
        plugin.getServer().getPluginManager().registerEvents(builderMobs, plugin);
        var config = ModuleConfigs.read(plugin, getName());
        restrictToAreas = config.getBoolean("restrict-to-areas", false);
        if (restrictToAreas) confinementTask = Bukkit.getScheduler().runTaskTimer(plugin, this::checkConfinement, 1L, 1L);
        menus = new LoadoutMenus(this::active, Set.copyOf(config.getStringList("safe-menu-holders")));
        plugin.getServer().getPluginManager().registerEvents(menus, plugin);
        if (isEnabled()) {
            registrar = new CommandRegistrar(plugin, plugin.getConfig());
            CeleryCommand cmd = new CeleryCommand() {
                public String getName() { return "build"; }
                public String getDescription() { return "Toggle builder mode"; }
                // Permission is checked on entry only, so players can always leave.
                public String getPermission() { return null; }
                public boolean onCommand(org.bukkit.command.CommandSender sender, org.bukkit.command.Command command, String label, String[] args) {
                    if (!(sender instanceof Player p)) { sender.sendMessage("Players only."); return true; }
                    if (args.length != 0) { p.sendMessage("§cUsage: /build"); return true; }
                    toggle(p);
                    return true;
                }
                public List<String> onTabComplete(org.bukkit.command.CommandSender s, org.bukkit.command.Command c, String a, String[] args) { return List.of(); }
            };
            registrar.register("build", "Toggle builder mode", cmd, true);
            registrar.register("loadout", "Toggle builder mode", cmd, true);
        }
        for (Player p : Bukkit.getOnlinePlayers()) recover(p);
        running = true;
        return true;
    }

    public void disable() {
        running = false;
        bypassSessions.clear();
        if (confinementTask != null) { confinementTask.cancel(); confinementTask = null; }
        for (Player p : Bukkit.getOnlinePlayers()) if (active.contains(p.getUniqueId())) restore(p);
        HandlerList.unregisterAll(this);
        HandlerList.unregisterAll(builderMobs);
        if (menus != null) HandlerList.unregisterAll(menus);
        if (registrar != null) registrar.unregisterAll();
    }

    private record Snapshot(String inventory, int held, int level, float progress, int total) { }
    private Snapshot read(UUID id, String session) throws SQLException {
        try (Connection c = plugin.getDatabaseManager().getConnection(); PreparedStatement s = c.prepareStatement("SELECT inventory, held_slot, xp_level, xp_progress, xp_total FROM loadout_recovery WHERE minecraft_uuid=? AND session_id=?")) {
            s.setString(1, id.toString()); s.setString(2, session);
            try (ResultSet r = s.executeQuery()) { return r.next() ? new Snapshot(r.getString(1), r.getInt(2), r.getInt(3), r.getFloat(4), r.getInt(5)) : null; }
        }
    }
    // Paper stores the full item data, including components and nested containers.
    static String encode(ItemStack[] items) {
        StringJoiner slots = new StringJoiner(",");
        for (ItemStack item : items) {
            slots.add(item == null || item.isEmpty() ? "" : Base64.getEncoder().encodeToString(item.serializeAsBytes()));
        }
        return slots.toString();
    }

    static ItemStack[] decode(String data) {
        return Arrays.stream(data.split(",", -1))
                .map(slot -> slot.isEmpty() ? null : ItemStack.deserializeBytes(Base64.getDecoder().decode(slot)))
                .toArray(ItemStack[]::new);
    }

    private void insert(Player p) throws SQLException {
        ItemStack[] contents = p.getInventory().getContents();
        String items = encode(contents);
        ItemStack[] decoded = decode(items);
        for (int i = 0; i < contents.length; i++) {
            ItemStack original = contents[i];
            if (!Objects.equals(original == null || original.isEmpty() ? null : original, decoded[i]))
                throw new IllegalStateException("Inventory round trip failed at slot " + i);
        }
        String session = UUID.randomUUID().toString();
        // SQLite and MySQL both replace the previous completed snapshot atomically.
        String sql = "REPLACE INTO loadout_recovery (minecraft_uuid, session_id, inventory, held_slot, xp_level, xp_progress, xp_total) VALUES (?, ?, ?, ?, ?, ?, ?)";
        try (Connection c = plugin.getDatabaseManager().getConnection(); PreparedStatement s = c.prepareStatement(sql)) {
            s.setString(1, p.getUniqueId().toString());
            s.setString(2, session);
            s.setString(3, items);
            s.setInt(4, p.getInventory().getHeldItemSlot());
            s.setInt(5, p.getLevel());
            s.setFloat(6, p.getExp());
            s.setInt(7, p.getTotalExperience());
            s.executeUpdate();
        }
        p.getPersistentDataContainer().set(SESSION, PersistentDataType.STRING, session);
    }

    private void failure(Player p, Exception e) {
        bypassSessions.remove(p.getUniqueId());
        plugin.getLogger().log(Level.SEVERE, "Loadout recovery failed for " + p.getName() + "; record retained", e);
        failed.add(p.getUniqueId());
        p.kickPlayer("Loadout recovery failed. Contact an administrator before rejoining.");
    }
    private void toggle(Player p) {
        if (active.contains(p.getUniqueId())) { restore(p); return; }
        if (!p.hasPermission("celeryutils.loadout")) { p.sendMessage("§cYou do not have permission to enter builder mode."); return; }
        if (restrictToAreas && !allowed(p.getLocation())) { p.sendMessage("§cBuilder mode is only available in a build area."); return; }
        if (p.isDead() || p.getGameMode() != GameMode.SURVIVAL) { p.sendMessage("§cYou must be alive and in survival mode."); return; }
        // Closing returns crafting contents; a cursor item is deliberately not moved or discarded.
        if (p.getItemOnCursor() != null && p.getItemOnCursor().getType() != Material.AIR) { p.sendMessage("§cPut the item on your cursor away first."); return; }
        p.closeInventory();
        if (p.getItemOnCursor() != null && p.getItemOnCursor().getType() != Material.AIR) { p.sendMessage("§cPut the item on your cursor away first."); return; }
        try {
            if (p.getPersistentDataContainer().has(SESSION)) { recover(p); return; }
            insert(p);
            active.add(p.getUniqueId());
            changing.add(p.getUniqueId());
            try { p.setGameMode(GameMode.CREATIVE); } finally { changing.remove(p.getUniqueId()); }
            if (p.getGameMode() != GameMode.CREATIVE) { restore(p); return; }
            p.getInventory().clear();
            p.getInventory().setArmorContents(null);
            p.getInventory().setItemInOffHand(null);
            p.setLevel(0); p.setExp(0); p.setTotalExperience(0);
            p.saveData();
            bypassSessions.add(p.getUniqueId());
            p.sendMessage("§aBuilder mode enabled. Use /build to return to survival.");
        } catch (Exception e) { failure(p, e); }
    }
    private void recover(Player p) {
        bypassSessions.remove(p.getUniqueId());
        failed.remove(p.getUniqueId());
        active.remove(p.getUniqueId());
        try {
            if (p.getPersistentDataContainer().has(SESSION)) { active.add(p.getUniqueId()); restore(p); }
        } catch (Exception e) { failure(p, e); }
    }
    private void restore(Player p) {
        bypassSessions.remove(p.getUniqueId());
        try {
            Snapshot snapshot = read(p.getUniqueId(), p.getPersistentDataContainer().get(SESSION, PersistentDataType.STRING));
            if (snapshot == null) throw new IllegalStateException("Missing recovery record");
            ItemStack[] items = decode(snapshot.inventory());
            if (items.length != p.getInventory().getContents().length) throw new IllegalStateException("Inventory size mismatch");
            p.setItemOnCursor(null);
            p.closeInventory();
            changing.add(p.getUniqueId());
            try { p.setGameMode(GameMode.SURVIVAL); } finally { changing.remove(p.getUniqueId()); }
            if (p.getGameMode() != GameMode.SURVIVAL) throw new IllegalStateException("Survival mode change was cancelled");
            p.getInventory().clear();
            p.getInventory().setContents(items);
            p.getInventory().setHeldItemSlot(snapshot.held());
            p.setLevel(snapshot.level()); p.setExp(snapshot.progress()); p.setTotalExperience(snapshot.total());
            // If the disk save fails silently, the previous file still carries its
            // marker and will recover from the retained row on the next login.
            p.getPersistentDataContainer().remove(SESSION);
            p.saveData();
            active.remove(p.getUniqueId());
            p.sendMessage("§aYour survival inventory was restored.");
        } catch (Exception e) { failure(p, e); }
    }
    private boolean active(Player p) { return active.contains(p.getUniqueId()); }
    public boolean hasActiveBuilderSession(Player p) {
        return running && isEnabled() && bypassSessions.contains(p.getUniqueId());
    }
    private boolean allowed(Location location) {
        return plugin.getModule("areas") instanceof AreasModule areas && areas.isEnabled() && areas.allowsBuild(location);
    }
    private boolean restricted(Player player, Location target) {
        return active(player) && restrictToAreas && (!allowed(player.getLocation()) || !allowed(target));
    }
    private void checkConfinement() {
        // restore() removes successful sessions from active.
        for (UUID id : List.copyOf(active)) {
            Player player = Bukkit.getPlayer(id);
            if (player != null && !allowed(player.getLocation())) restore(player);
        }
    }
    private boolean restrictedSession(Player player) { return restrictToAreas && active(player); }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void launch(ProjectileLaunchEvent e) {
        if (e.getEntity().getShooter() instanceof Player player && restrictedSession(player)) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void breakBlock(BlockBreakEvent e) {
        if (restricted(e.getPlayer(), e.getBlock().getLocation())) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void bucketFill(PlayerBucketFillEvent e) {
        if (restricted(e.getPlayer(), e.getBlock().getLocation()) || restricted(e.getPlayer(), e.getBlockClicked().getLocation())) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void bucketEmpty(PlayerBucketEmptyEvent e) {
        if (restricted(e.getPlayer(), e.getBlock().getLocation()) || restricted(e.getPlayer(), e.getBlockClicked().getLocation())) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void damageEntity(EntityDamageByEntityEvent e) {
        var damager = e.getDamager();
        var owner = damager instanceof org.bukkit.entity.Projectile projectile ? projectile.getShooter() : damager;
        if (owner instanceof Player player && restricted(player, e.getEntity().getLocation())) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void fertilize(BlockFertilizeEvent e) {
        if (e.getPlayer() != null && e.getBlocks().stream().anyMatch(state -> restricted(e.getPlayer(), state.getLocation()))) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void grow(StructureGrowEvent e) {
        if (e.getPlayer() != null && e.getBlocks().stream().anyMatch(state -> restricted(e.getPlayer(), state.getLocation()))) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void placeEntity(EntityPlaceEvent e) {
        if (e.getPlayer() != null && (restricted(e.getPlayer(), e.getEntity().getLocation())
                || restrictedSession(e.getPlayer()) && (e.getEntity() instanceof org.bukkit.entity.minecart.ExplosiveMinecart
                || e.getEntity() instanceof org.bukkit.entity.EnderCrystal))) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void placeHanging(HangingPlaceEvent e) {
        if (e.getPlayer() != null && restricted(e.getPlayer(), e.getEntity().getLocation())) e.setCancelled(true);
    }
    @EventHandler(priority = EventPriority.LOWEST) public void join(PlayerJoinEvent e) { recover(e.getPlayer()); }
    @EventHandler(priority = EventPriority.LOWEST) public void quit(PlayerQuitEvent e) {
        bypassSessions.remove(e.getPlayer().getUniqueId());
        if (active(e.getPlayer()) && !failed.contains(e.getPlayer().getUniqueId())) restore(e.getPlayer());
    }
    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true) public void mode(PlayerGameModeChangeEvent e) {
        if (active(e.getPlayer()) && !changing.contains(e.getPlayer().getUniqueId())) { e.setCancelled(true); e.getPlayer().sendMessage("§cUse /build to leave builder mode."); }
    }
    @EventHandler(priority = EventPriority.HIGHEST) public void death(PlayerDeathEvent e) {
        bypassSessions.remove(e.getEntity().getUniqueId());
        if (active(e.getEntity())) { e.getDrops().clear(); e.setDroppedExp(0); e.setKeepInventory(true); e.setKeepLevel(true); }
    }
    @EventHandler(priority = EventPriority.LOWEST) public void respawn(PlayerRespawnEvent e) {
        if (active(e.getPlayer())) Bukkit.getScheduler().runTask(plugin, () -> { if (e.getPlayer().isOnline() && active(e.getPlayer())) restore(e.getPlayer()); });
    }
    @EventHandler(ignoreCancelled = true) public void drop(PlayerDropItemEvent e) { if (active(e.getPlayer())) e.setCancelled(true); }
    @EventHandler(ignoreCancelled = true) public void pickup(EntityPickupItemEvent e) { if (e.getEntity() instanceof Player p && active(p)) e.setCancelled(true); }
    @EventHandler(ignoreCancelled = true) public void place(BlockPlaceEvent e) {
        if (restrictedSession(e.getPlayer()) && e.getBlockPlaced().getType() == Material.TNT) { e.setCancelled(true); return; }
        if (restricted(e.getPlayer(), e.getBlockPlaced().getLocation())
                || e instanceof BlockMultiPlaceEvent multi && multi.getReplacedBlockStates().stream().anyMatch(state -> restricted(e.getPlayer(), state.getLocation()))) { e.setCancelled(true); return; }
        if (active(e.getPlayer()) && (e.getBlockPlaced().getState() instanceof InventoryHolder || e.getBlockPlaced().getState() instanceof EnderChest)) e.setCancelled(true);
    }
    @EventHandler(ignoreCancelled = true) public void interact(PlayerInteractEvent e) {
        if (!active(e.getPlayer())) return;
        var clicked = e.getClickedBlock();
        var held = e.getItem();
        if (restrictedSession(e.getPlayer())) {
            Material type = held == null ? Material.AIR : held.getType();
            if (type == Material.TNT_MINECART || type == Material.END_CRYSTAL) { e.setCancelled(true); return; }
            if (e.getAction() == Action.RIGHT_CLICK_BLOCK && clicked != null) {
                Material blockType = clicked.getType();
                var environment = clicked.getWorld().getEnvironment();
                if (blockType == Material.TNT && (type == Material.FLINT_AND_STEEL || type == Material.FIRE_CHARGE)
                        || blockType.name().endsWith("_BED") && environment != org.bukkit.World.Environment.NORMAL
                        || blockType == Material.RESPAWN_ANCHOR && environment != org.bukkit.World.Environment.NETHER) {
                    e.setCancelled(true); return;
                }
            }
        }
        if (restrictToAreas && (!allowed(e.getPlayer().getLocation()) || clicked != null &&
                (!allowed(clicked.getLocation()) || e.getAction() == Action.RIGHT_CLICK_BLOCK
                        && !allowed(clicked.getRelative(e.getBlockFace()).getLocation())))) { e.setCancelled(true); return; }
        if (e.getAction() != Action.RIGHT_CLICK_BLOCK || clicked == null) return;
        var state = e.getClickedBlock().getState();
        var item = e.getItem();
        // Vanilla skips block use while sneaking with an item; denying block use
        // here also prevents Paper from reaching the item's placement code.
        boolean sneakPlace = e.getPlayer().isSneaking() && item != null && item.getType().isBlock();
        if (state instanceof InventoryHolder || state instanceof EnderChest) {
            if (!sneakPlace) e.setCancelled(true);
        } else if (state instanceof Campfire && item != null && !sneakPlace) {
            // Include datapack recipes, which can use ingredients other than food.
            var recipes = plugin.getServer().recipeIterator();
            while (recipes.hasNext()) {
                if (recipes.next() instanceof CampfireRecipe recipe && recipe.getInputChoice().test(item)) {
                    e.setCancelled(true);
                    break;
                }
            }
        }
    }
    private void protectEntityInteraction(PlayerInteractEntityEvent e) {
        if (!active(e.getPlayer())) return;
        if (restricted(e.getPlayer(), e.getRightClicked().getLocation())) { e.setCancelled(true); return; }
        var item = e.getPlayer().getInventory().getItem(e.getHand());
        var type = item == null ? Material.AIR : item.getType();
        if (type == Material.LEAD && e.getRightClicked() instanceof io.papermc.paper.entity.Leashable) return;
        if ((e.getRightClicked() instanceof Boat || e.getRightClicked() instanceof AbstractHorse) && (type == Material.AIR || type == Material.CAVE_AIR || type == Material.VOID_AIR)) return;
        e.setCancelled(true);
    }
    @EventHandler(ignoreCancelled = true) public void interactEntity(PlayerInteractEntityEvent e) { protectEntityInteraction(e); }
    // The precise-position event has its own handler list.
    @EventHandler(ignoreCancelled = true) public void interactAtEntity(PlayerInteractAtEntityEvent e) { protectEntityInteraction(e); }
}
