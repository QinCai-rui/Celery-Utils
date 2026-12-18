package xyz.qincai.celeryutils;

import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.EventPriority;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import xyz.qincai.celeryutils.api.CeleryModule;
import xyz.qincai.celeryutils.modules.AfkModule;
import xyz.qincai.celeryutils.modules.FarmAnimalsModule;
import xyz.qincai.celeryutils.modules.AreasModule;
import xyz.qincai.celeryutils.modules.CollisionControl;
import xyz.qincai.celeryutils.modules.ChunkLoaderModule;
import xyz.qincai.celeryutils.modules.DiscordLinkModule;
import xyz.qincai.celeryutils.modules.DiscordSrvWhitelist;
import xyz.qincai.celeryutils.modules.DiscordWhitelistChannelModule;
import xyz.qincai.celeryutils.modules.EconomyPermissionsModule;
import xyz.qincai.celeryutils.modules.DeathPenaltyModule;
import xyz.qincai.celeryutils.modules.NetherRoofModule;
import xyz.qincai.celeryutils.modules.LoadoutModule;
import xyz.qincai.celeryutils.modules.tweaks.VanillaTweaksModule;
import xyz.qincai.celeryutils.modules.EssentialsModule;
import xyz.qincai.celeryutils.modules.SpawnProtectionModule;
import xyz.qincai.celeryutils.updatechecker.UpdateChecker;
import xyz.qincai.celeryutils.database.DatabaseManager;
import xyz.qincai.celeryutils.logging.NamespaceLogCleaner;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.io.File;
import java.util.logging.Level;

/**
 * Main plugin class for CeleryUtils.
 */
public class CeleryUtils extends JavaPlugin implements Listener {

    private static CeleryUtils instance;
    private final Map<String, CeleryModule> modules = new HashMap<>();
    private final CollisionControl collisions = new CollisionControl();
    private final Set<UUID> noPushPlayers = ConcurrentHashMap.newKeySet();
    private CeleryPlaceholderExpansion placeholderExpansion;
    private UpdateChecker updateChecker;
    private DatabaseManager databaseManager;
    private volatile DiscordSrvWhitelist discordSrvWhitelist;
    private NamespaceLogCleaner namespaceLogCleaner;

    @Override
    public void onEnable() {
        instance = this;
        namespaceLogCleaner = new NamespaceLogCleaner();
        namespaceLogCleaner.install();

        getLogger().info("========================================");
        getLogger().info("CeleryUtils v" + getDescription().getVersion());
        getLogger().info("========================================");

        prepareConfigs();

        databaseManager = new DatabaseManager(this);
        databaseManager.initialize(ModuleConfigs.read(this, "database"));

        loadDiscordSrvWhitelist();

        updateChecker = new UpdateChecker(this);
        updateChecker.start();
        getServer().getPluginManager().registerEvents(this, this);

        initializeModules();
        if (getServer().getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            placeholderExpansion = new CeleryPlaceholderExpansion(noPushPlayers, getDescription().getVersion());
            if (!placeholderExpansion.register()) getLogger().warning("Could not register PlaceholderAPI expansion");
        }

        getLogger().info("CeleryUtils enabled successfully!");
    }

    private void prepareConfigs() {
        new ModuleConfigs(getDataFolder().toPath()).prepare();
        reloadConfig();
        getLogger().setLevel(getConfig().getBoolean("global.debug") ? Level.FINE : null);
        for (String file : List.of("motds.yml", "tips.yml", "packs.yml")) {
            String path = "modules/essentials/" + file;
            if (!new File(getDataFolder(), path).exists()) saveResource(path, false);
        }
    }

    @Override
    public void onDisable() {
        if (placeholderExpansion != null) placeholderExpansion.unregister();
        if (namespaceLogCleaner != null) {
            namespaceLogCleaner.uninstall();
            namespaceLogCleaner = null;
        }
        if (updateChecker != null) {
            updateChecker.stop();
        }
        for (CeleryModule module : modules.values()) {
            try {
                module.disable();
                getLogger().info("Disabled module: " + module.getName());
            } catch (Exception e) {
                getLogger().log(Level.SEVERE, "Error disabling module: " + module.getName(), e);
            }
        }

        if (databaseManager != null) databaseManager.close();
        getLogger().info("CeleryUtils disabled!");
    }

    public DatabaseManager getDatabaseManager() {
        return databaseManager;
    }

    private void loadChunkLoaderGuard() {
        reloadModule("chunk-loader-guard", getConfig().getBoolean("modules.chunk-loader-guard.enabled"),
                () -> new ChunkLoaderModule(this));
    }

    private void loadNetherRoof() {
        reloadModule("nether-roof", getConfig().getBoolean("modules.nether-roof.enabled"),
                () -> new NetherRoofModule(this));
    }

    private void initializeModules() {
        reloadModule("afk", getConfig().getBoolean("modules.afk.enabled"), () -> new AfkModule(this, collisions));
        loadAreas();
        loadFarmAnimals();
        loadChunkLoaderGuard();
        loadNetherRoof();
        if (isModuleEnabled("modules.discord-link.enabled", "modules.discord-sync.enabled")) {
            CeleryModule linkModule = new DiscordLinkModule(this);
            if (linkModule.initialize()) {
                modules.put(linkModule.getName(), linkModule);
                getLogger().info("✓ Loaded module: " + linkModule.getName());
            } else {
                getLogger().warning("✗ Failed to load module: " + linkModule.getName());
            }
        }

        if (getConfig().getBoolean("modules.discord-whitelist-channel.enabled", false)) {
            CeleryModule whitelistModule = new DiscordWhitelistChannelModule(this);
            if (whitelistModule.initialize()) {
                modules.put(whitelistModule.getName(), whitelistModule);
                getLogger().info("✓ Loaded module: " + whitelistModule.getName());
            } else {
                getLogger().warning("✗ Failed to load module: " + whitelistModule.getName());
            }
        }

        if (getConfig().getBoolean("modules.economy-permissions.enabled", false)) {
            CeleryModule economyModule = new EconomyPermissionsModule(this);
            if (economyModule.initialize()) {
                modules.put(economyModule.getName(), economyModule);
                getLogger().info("✓ Loaded module: " + economyModule.getName());
            } else {
                getLogger().warning("✗ Failed to load module: " + economyModule.getName());
            }
        }

        if (getConfig().getBoolean("modules.death-penalty.enabled", false)) {
            CeleryModule deathPenaltyModule = new DeathPenaltyModule(this);
            if (deathPenaltyModule.initialize()) {
                modules.put(deathPenaltyModule.getName(), deathPenaltyModule);
                getLogger().info("✓ Loaded module: " + deathPenaltyModule.getName());
            } else {
                getLogger().warning("✗ Failed to load module: " + deathPenaltyModule.getName());
            }
        }

        reloadModule("loadout", true, () -> new LoadoutModule(this));

        loadVanillaTweaks();
        loadSpawnProtection();

        if (getConfig().getBoolean("modules.essentials.enabled", false)) {
            CeleryModule utilityToolsModule = new EssentialsModule(this);
            if (utilityToolsModule.initialize()) {
                modules.put(utilityToolsModule.getName(), utilityToolsModule);
                getLogger().info("✓ Loaded module: " + utilityToolsModule.getName());
            } else {
                getLogger().warning("✗ Failed to load module: " + utilityToolsModule.getName());
            }
        }
    }

    private void loadFarmAnimals() {
        reloadModule("farm-animals", getConfig().getBoolean("modules.farm-animals.enabled"),
                () -> new FarmAnimalsModule(this));
    }

    private void loadSpawnProtection() {
        reloadModule("spawn-protection", getConfig().getBoolean("modules.spawn-protection.enabled"),
                () -> new SpawnProtectionModule(this));
    }

    private void loadAreas() {
        reloadModule("areas", getConfig().getBoolean("modules.areas.enabled"),
                () -> new AreasModule(this, collisions, noPushPlayers));
    }

    private void loadVanillaTweaks() {
        boolean enabled = getConfig().getBoolean("modules.vanilla-tweaks.enabled");
        boolean totems = getConfig().getBoolean("modules.vanilla-tweaks.totems");
        reloadModule("vanilla-tweaks", enabled || totems, () -> new VanillaTweaksModule(this, enabled, totems));
    }

    public CeleryModule getModule(String name) {
        return modules.get(name);
    }

    public Map<String, CeleryModule> getModules() {
        return new HashMap<>(modules);
    }

    private void loadDiscordSrvWhitelist() {
        if (!getConfig().getBoolean("modules.discordsrv-whitelist.enabled")) {
            discordSrvWhitelist = null;
            return;
        }
        var hook = new DiscordSrvWhitelist(ModuleConfigs.read(this, "discordsrv-whitelist"));
        hook.load(databaseManager, getLogger());
        discordSrvWhitelist = hook;
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPreLogin(AsyncPlayerPreLoginEvent event) {
        // DiscordSRV issues its code even though this connection is denied.
        var hook = discordSrvWhitelist;
        if (hook != null && event.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) {
            hook.remember(event.getUniqueId(), event.getName());
        }
    }

    @EventHandler
    public void onPlayerJoin(PlayerJoinEvent event) {
        if (discordSrvWhitelist != null) {
            discordSrvWhitelist.onJoin(event.getPlayer());
        }
        if (updateChecker != null) {
            updateChecker.notifyIfUpdateAvailable(event.getPlayer());
        }
    }

    public static CeleryUtils getInstance() {
        return instance;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (!command.getName().equalsIgnoreCase("celeryutils")) {
            return false;
        }

        if (args.length == 0) {
            sendHelp(sender, 1);
            return true;
        }

        String subcommand = args[0].toLowerCase();
        switch (subcommand) {
            case "discordsrv" -> {
                if (discordSrvWhitelist != null) {
                    discordSrvWhitelist.handle(sender, args, databaseManager, getLogger());
                } else {
                    sender.sendMessage("DiscordSRV whitelist hooks are disabled.");
                }
                return true;
            }
            case "farmanimals" -> {
                if (!sender.hasPermission("celeryutils.admin")) {
                    sender.sendMessage("§cYou do not have permission to use this command.");
                } else if (getModule("farm-animals") instanceof FarmAnimalsModule farm) {
                    sender.sendMessage(farm.stats());
                } else {
                    sender.sendMessage("§eFarm animal optimization is disabled.");
                }
                return true;
            }
            case "status" -> {
                sender.sendMessage("§b§lCeleryUtils §7- §fStatus");
                sender.sendMessage("§fVersion: §a" + getDescription().getVersion());
                sender.sendMessage("§fLoaded Modules: §a" + modules.size());
                for (CeleryModule module : modules.values()) {
                    sender.sendMessage("  §7- §f" + module.getName() + " §7[" + (module.isEnabled() ? "§aENABLED" : "§cDISABLED") + "§7]");
                }
                return true;
            }
            case "link" -> {
                if (!(sender instanceof Player player)) {
                    sender.sendMessage("§cOnly players can start Discord linking in game.");
                    return true;
                }

                DiscordLinkModule linkModule = getDiscordLinkModule();
                if (linkModule == null || !linkModule.isEnabled()) {
                    player.sendMessage("§cDiscord Link module is not available.");
                    return true;
                }

                linkModule.startLinkSession(player);
                return true;
            }
            case "help" -> {
                if (args.length == 1) {
                    sendHelp(sender, 1);
                    return true;
                }

                String helpArg = args[1].toLowerCase();
                try {
                    sendHelp(sender, Integer.parseInt(helpArg));
                } catch (NumberFormatException ignored) {
                    sendHelpTopic(sender, helpArg);
                }
                return true;
            }
            case "ecoperm" -> {
                if (args.length < 2) {
                    sender.sendMessage("§cUsage: §f/cu ecoperm <buy|list> [rule]");
                    return true;
                }

                CeleryModule mod = getModule("Economy Permissions");
                if (mod == null || !mod.isEnabled()) {
                    sender.sendMessage("§cEconomy Permissions module is not available.");
                    return true;
                }

                EconomyPermissionsModule econ = (EconomyPermissionsModule) mod;
                String subAction = args[1].toLowerCase();
                if (subAction.equals("list")) {
                    if (!(sender instanceof Player player)) {
                        sender.sendMessage("§cOnly players can list permissions.");
                        return true;
                    }

                    econ.listPermissions(player);
                    return true;
                }

                if (subAction.equals("buy")) {
                    if (!(sender instanceof Player player)) {
                        sender.sendMessage("§cOnly players can purchase permissions.");
                        return true;
                    }
                    if (args.length < 3) {
                        sender.sendMessage("§cUsage: §f/cu ecoperm buy <rule>");
                        return true;
                    }

                    econ.purchasePermission(player, args[2]);
                    return true;
                }

                sender.sendMessage("§cUnknown action: " + subAction + ". Use buy or list.");
                return true;
            }
            case "update" -> {
                if (!sender.hasPermission("celeryutils.admin")) {
                    sender.sendMessage("§cYou do not have permission to use this command.");
                    return true;
                }

                sender.sendMessage("§b§lCeleryUtils §7- §fUpdate Checker");
                sender.sendMessage("§7Current status: §f" + updateChecker.statusSummary());
                sender.sendMessage("§7Pinging for new updates...");

                updateChecker.runCheckAsync(result -> {
                    switch (result) {
                        case UP_TO_DATE ->
                                sender.sendMessage(
                                        "§aCeleryUtils is already up to date."
                                );

                        case UPDATE_AVAILABLE ->
                                sender.sendMessage(
                                        "§eUpdate found, but auto-download is disabled."
                                );

                        case UPDATE_DOWNLOADED ->
                                sender.sendMessage(
                                        "§aUpdate downloaded successfully! Restart the server to apply it."
                                );

                        case DOWNLOAD_FAILED ->
                                sender.sendMessage(
                                        "§cUpdate found, but download failed. Check console."
                                );

                        case ERROR ->
                                sender.sendMessage(
                                        "§cUpdate check failed. Check console."
                                );
                    }
                });

                return true;
            }
            case "reload" -> {
                if (!sender.hasPermission("celeryutils.admin")) {
                    sender.sendMessage("§cYou do not have permission to use this command.");
                    return true;
                }
                sender.sendMessage("§b§lCeleryUtils §7- §fReloading configs and modules...");
                reloadConfigsAndModules(sender);
                return true;
            }
            default -> {
                sender.sendMessage("§cUnknown subcommand. Use /celeryutils help");
                return true;
            }
        }
    }

    private DiscordLinkModule getDiscordLinkModule() {
        CeleryModule module = getModule("Discord Link");
        if (module instanceof DiscordLinkModule linkModule) {
            return linkModule;
        }
        return null;
    }

    private void reloadConfigsAndModules(CommandSender sender) {
        try {
            prepareConfigs();
            updateChecker.reload();
            loadDiscordSrvWhitelist();

            // Determine desired enabled state from config
            boolean wantDiscord = isModuleEnabled("modules.discord-link.enabled", "modules.discord-sync.enabled");
            boolean wantWhitelist = getConfig().getBoolean("modules.discord-whitelist-channel.enabled", false);
            boolean wantEcon = getConfig().getBoolean("modules.economy-permissions.enabled", false);
            boolean wantDeath = getConfig().getBoolean("modules.death-penalty.enabled", false);
            boolean wantUtilityTools = getConfig().getBoolean("modules.essentials.enabled", false);

            reloadModule("Discord Link", wantDiscord, () -> new DiscordLinkModule(this));
            reloadModule("Discord Whitelist Channel", wantWhitelist, () -> new DiscordWhitelistChannelModule(this));
            reloadModule("Economy Permissions", wantEcon, () -> new EconomyPermissionsModule(this));
            reloadModule("Death Penalty", wantDeath, () -> new DeathPenaltyModule(this));
            boolean wantAfk = getConfig().getBoolean("modules.afk.enabled");
            if (wantAfk && getModule("afk") instanceof AfkModule afk) {
                afk.reloadSettings(getServer().getOnlinePlayers());
            } else {
                reloadModule("afk", wantAfk, () -> new AfkModule(this, collisions));
            }
            loadChunkLoaderGuard();
            loadNetherRoof();
            loadFarmAnimals();
            reloadModule("loadout", true, () -> new LoadoutModule(this));
            loadVanillaTweaks();
            reloadModule("essentials", wantUtilityTools, () -> new EssentialsModule(this));
            loadSpawnProtection();
            loadAreas();

            CeleryModule utilModule = modules.get("essentials");
            if (utilModule instanceof EssentialsModule ucm) {
                for (String warning : ucm.getMotdInitWarnings()) {
                    sender.sendMessage("§e" + warning);
                }
            }

            sender.sendMessage("§aReload complete.");
        } catch (Exception e) {
            sender.sendMessage("§cFailed to reload configs/modules: " + e.getMessage());
            getLogger().log(Level.WARNING, "Failed to reload configs/modules", e);
        }
    }

    private void reloadModule(String name, boolean shouldEnable, Supplier<CeleryModule> factory) {
        CeleryModule module = getModule(name);
        if (!shouldEnable) {
            if (module != null) {
                try {
                    module.disable();
                } catch (Exception ignored) {
                }
                modules.remove(name);
                getLogger().info("Disabled module: " + name);
            }
            return;
        }

        if (module != null) {
            try {
                module.disable();
            } catch (Exception ignored) {
            }
            modules.remove(name);
        }

        CeleryModule newModule = factory.get();
        if (newModule.initialize()) {
            modules.put(newModule.getName(), newModule);
            getLogger().info("✓ Loaded module: " + newModule.getName());
        } else {
            getLogger().warning("✗ Failed to load module: " + newModule.getName());
        }
    }

    private boolean isModuleEnabled(String primaryKey, String legacyKey) {
        if (getConfig().contains(primaryKey)) {
            return getConfig().getBoolean(primaryKey, true);
        }
        return getConfig().getBoolean(legacyKey, true);
    }

    private void sendHelp(CommandSender sender, int page) {
        sender.sendMessage("§b§lCeleryUtils §7- §fGlobal Commands");
        sender.sendMessage("§f/cu help §7[topic] - §7Show specific help info");
        sender.sendMessage("§f/cu status §7- §7Check module health and version");
        sender.sendMessage("§f/cu link §7- §7Link Minecraft with Discord");
        sender.sendMessage("§f/cu ecoperm §7- §7Economy Permissions menu");
        if (sender.hasPermission("celeryutils.admin")) {
            sender.sendMessage("§f/cu farmanimals §7- §7Show farm animal optimization stats");
            sender.sendMessage("§f/cu update §7- §7Check for plugin updates");
            sender.sendMessage("§f/cu reload §7- §7Reload configs and (re)load modules if changed");
        }
        sender.sendMessage("§7Modules: §aDiscord Link, Discord Whitelist Channel, Economy Permissions, Death Penalty, Loadout, Vanilla Tweaks, Utility Tools, Nether Roof");
        sender.sendMessage("§7For more details use §b/cu help modules §7or §b/cu help [link|ecoperm|whitelist|utility|admin]§7.");
    }

    private void sendHelpTopic(CommandSender sender, String topic) {
        switch (topic.toLowerCase()) {
            case "link", "discord" -> {
                sender.sendMessage("§b§lCeleryUtils §7- §fDiscord Link Help");
                sender.sendMessage("§f/cu link §7- §7Generates a one-time 6-digit sync code");
                sender.sendMessage("§7Step 1: Get code with §f/cu link");
                sender.sendMessage("§7Step 2: Send code to Discord bot's DM");
                sender.sendMessage("§7Your Discord nickname will sync with your Minecraft name.");
            }
            case "whitelist", "discord whitelist", "discord-whitelist", "discordwhitelist" -> {
                sender.sendMessage("§b§lCeleryUtils §7- §fDiscord Whitelist Help");
                sender.sendMessage("§7This module automatically whitelists players who send their");
                sender.sendMessage("§7usernames in the configured Discord channel.");
            }
            case "ecoperm", "economy", "perm", "permissions" -> {
                sender.sendMessage("§b§lCeleryUtils §7- §fEconomy Permissions Help");
                sender.sendMessage("§f/cu ecoperm list §7- §7View available permission rules");
                sender.sendMessage("§f/cu ecoperm buy <rule> §7- §7Purchase a permission group");
                if (sender.hasPermission("celeryutils.admin")) {
                    // Config handles pricing and duration
                    sender.sendMessage("§cPrices and durations can be configured in config.yml.");
                }
            }
            case "modules", "module" -> {
                sender.sendMessage("§b§lCeleryUtils §7- §fModules");
                sender.sendMessage("§fDiscord Link §7- §7Link Minecraft players to Discord and sync nicknames.");
                sender.sendMessage("§fDiscord Whitelist Channel §7- §7Auto-whitelist players from names posted in a Discord channel.");
                sender.sendMessage("§fEconomy Permissions §7- §7Sell permission rules via economy and configurable buyable permissions.");
                sender.sendMessage("§fDeath Penalty §7- §7Apply XP and/or money penalties when players die with keepInventory enabled.");
                sender.sendMessage("§fNether Roof §7- §7Block access to the Nether roof and return players to safety.");
                sender.sendMessage("§fLoadout §7- §7Switch between survival and creative building with /build.");
                sender.sendMessage("§fVanilla Tweaks §7- §7Gameplay, discoveries, member history and optional totem enhancements.");
                sender.sendMessage("§fUtility Tools §7- §7Includes /killall with cleanup controls and other utilities.");
            }
            case "utility", "killall", "tips" -> {
                sender.sendMessage("§b§lCeleryUtils §7- §fUtility Tools Help");
                sender.sendMessage("§f/killall <target> [world] §7- §7Remove entities by selector or exact type");
                sender.sendMessage("§f/tips [page] §7- §7Browse configurable server tips with a paged interface");
            }
            case "status", "version" -> {
                sender.sendMessage("§b§lCeleryUtils §7- §fStatus Help");
                sender.sendMessage("§f/cu status §7- §7Shows version, loaded modules, and status.");
            }
            case "admin" -> {
                if (sender.hasPermission("celeryutils.admin")) {
                    sender.sendMessage("§b§lCeleryUtils §7- §fAdmin Help");
                    sender.sendMessage("§f/cu status §7- §7View module loading states");
                    sender.sendMessage("§f/cu update §7- §7Force check for updates");
                    sender.sendMessage("§f/cu reload §7- §7Reload configs and (re)load modules if changed");
                } else {
                    sender.sendMessage("§cYou don't have permission for admin help.");
                }
            }
            default -> sendHelp(sender, 1);
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!command.getName().equalsIgnoreCase("celeryutils")) {
            return Collections.emptyList();
        }

        if (args.length == 1) {
            List<String> subcommands = new ArrayList<>();
            subcommands.add("help");
            subcommands.add("status");
            subcommands.add("link");
            subcommands.add("ecoperm");
            if (sender.hasPermission("celeryutils.admin")) {
                subcommands.add("farmanimals");
                subcommands.add("reload");
                subcommands.add("update");
            }
            return partialMatch(args[0], subcommands);
        }

        if (args.length == 2) {
            String firstArg = args[0].toLowerCase();
            if (firstArg.equals("help")) {
                return partialMatch(args[1], List.of("modules", "link", "whitelist", "ecoperm", "utility", "status", "admin"));
            }
            if (firstArg.equals("ecoperm")) {
                return partialMatch(args[1], List.of("buy", "list"));
            }
        }

        return Collections.emptyList();
    }

    private List<String> partialMatch(String token, List<String> options) {
        if (token == null || token.isEmpty()) {
            return new ArrayList<>(options);
        }
        String lowerToken = token.toLowerCase();
        List<String> matches = new ArrayList<>();
        for (String option : options) {
            if (option.toLowerCase().startsWith(lowerToken)) {
                matches.add(option);
            }
        }
        return matches;
    }
}
