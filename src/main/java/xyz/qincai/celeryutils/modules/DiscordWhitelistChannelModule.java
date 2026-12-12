package xyz.qincai.celeryutils.modules;

import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.entities.Message;
import net.dv8tion.jda.api.entities.emoji.Emoji;
import net.dv8tion.jda.api.events.message.MessageReceivedEvent;
import net.dv8tion.jda.api.events.session.ReadyEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.requests.GatewayIntent;
import net.dv8tion.jda.api.utils.MemberCachePolicy;
import org.bukkit.Bukkit;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerLoginEvent;
import org.bukkit.scheduler.BukkitRunnable;
import org.jetbrains.annotations.NotNull;
import xyz.qincai.celeryutils.CeleryUtils;
import xyz.qincai.celeryutils.api.CeleryModule;

import java.io.File;
import java.io.BufferedReader;
import java.nio.file.Files;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.GsonBuilder;
import java.util.concurrent.ExecutionException;
import java.util.logging.Level;
import net.dv8tion.jda.api.events.interaction.component.ButtonInteractionEvent;
import net.dv8tion.jda.api.interactions.components.buttons.Button;
import xyz.qincai.celeryutils.modules.WhitelistRequests.Request;
import java.util.regex.Pattern;

/**
 * Discord Whitelist Channel Module.
 * Listens for messages in a Discord channel and whitelists players on the Minecraft server.
 * Also listens for player joins to update whitelist.json with proper names and clean up duplicates.
 */
public class DiscordWhitelistChannelModule extends ListenerAdapter implements CeleryModule, Listener {

    private static final String CONFIG_PATH = "modules/discord-whitelist-channel/config.yml";
    private static final Pattern USERNAME_PATTERN = Pattern.compile("\\b([a-zA-Z0-9_]{3,16})\\b");

    private final CeleryUtils plugin;
    private static final String UNDO = "whitelist-undo:";
    private final Set<Long> limitWarnings = ConcurrentHashMap.newKeySet();
    WhitelistRequests requests;
    private JDA jda;
    private boolean enabled = false;
    private File configFile;
    private FileConfiguration moduleConfig;
    
    private long channelId;
    private int maxPlayersPerUser;
    private boolean requiresRole;
    private String requiredRoleId;
    private boolean adminEnabled;
    private Set<String> adminRoleIds = new HashSet<>();
    private String uuidType;
    
    final Map<Long, Integer> userWhitelistCount = new ConcurrentHashMap<>();
    private final Object whitelistFileLock = new Object();
    
    // Track recently processed players to avoid duplicate processing
    private final Set<UUID> recentlyProcessedPlayers = ConcurrentHashMap.newKeySet();

    public DiscordWhitelistChannelModule(CeleryUtils plugin) {
        this.plugin = plugin;
    }

    @Override
    public String getName() {
        return "Discord Whitelist Channel";
    }

    @Override
    public boolean initialize() {
        try {
            configFile = new File(plugin.getDataFolder(), CONFIG_PATH);
            if (!configFile.exists()) {
                plugin.getLogger().warning("Config file not found: " + CONFIG_PATH);
                return false;
            }

            moduleConfig = YamlConfiguration.loadConfiguration(configFile);
            loadSettings(moduleConfig);

            plugin.getDatabaseManager().executeUpdate("CREATE TABLE IF NOT EXISTS discord_whitelist (discord_id BIGINT PRIMARY KEY, count INT)");
            plugin.getDatabaseManager().executeUpdate("CREATE TABLE IF NOT EXISTS whitelist_entry_names (uuid VARCHAR(36) PRIMARY KEY, name VARCHAR(16) NOT NULL)");
            plugin.getDatabaseManager().executeUpdate("CREATE TABLE IF NOT EXISTS whitelist_owners (uuid VARCHAR(36) PRIMARY KEY, discord_id BIGINT NOT NULL)");
            requests = new WhitelistRequests(plugin.getDatabaseManager());
            loadWhitelistCounts();

            String token = moduleConfig.getString("bot-token", "").trim();
            if (token.isEmpty()) {
                plugin.getLogger().warning("Discord bot token not configured in " + CONFIG_PATH);
                return false;
            }

            if (channelId == 0L) {
                plugin.getLogger().warning("Discord channel ID not configured in " + CONFIG_PATH);
                return false;
            }

            // Register Bukkit listener for player login events
            Bukkit.getPluginManager().registerEvents(this, plugin);

            jda = JDABuilder.createDefault(token)
                    .enableIntents(
                            GatewayIntent.GUILD_MESSAGES,
                            GatewayIntent.GUILD_MEMBERS,
                            GatewayIntent.MESSAGE_CONTENT
                    )
                    .setMemberCachePolicy(MemberCachePolicy.ALL)
                    .addEventListeners(this)
                    .build();

            jda.awaitReady();
            enabled = true;
            plugin.getLogger().info("Connected Discord Whitelist Channel module successfully!");
            return true;
        } catch (Exception e) {
            plugin.getLogger().log(Level.SEVERE, "Failed to initialize Discord Whitelist Channel module", e);
            return false;
        }
    }

    @Override
    public void disable() {
        enabled = false;
        
        // Unregister Bukkit listeners
        try {
            org.bukkit.event.HandlerList.unregisterAll((Listener) this);
        } catch (Exception e) {
            // Ignore
        }
        
        if (jda != null) {
            try {
                jda.shutdownNow();
                jda.awaitStatus(JDA.Status.SHUTDOWN);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                // Ignore
            }
        }
        limitWarnings.clear();
        userWhitelistCount.clear();
        recentlyProcessedPlayers.clear();
    }

    @Override
    public boolean isEnabled() {
        return enabled && jda != null && jda.getStatus() == JDA.Status.CONNECTED;
    }

    @Override
    public void onReady(@NotNull ReadyEvent event) {
        plugin.getLogger().info("Discord Whitelist Channel bot is ready!");
    }

    /**
     * Listen for player login events to update whitelist.json with player names
     * and clean up duplicate UUID entries.
     */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerLogin(PlayerLoginEvent event) {
        if (!isEnabled()) {
            return;
        }

        // Don't process players who weren't allowed to join - this would
        // incorrectly add them via updateWhitelistEntryName below.
        if (event.getResult() != PlayerLoginEvent.Result.ALLOWED) {
            return;
        }

        UUID playerUUID = event.getPlayer().getUniqueId();
        String playerName = event.getPlayer().getName();
        
        // Skip if already cleaned in database - avoids unnecessary
        // whitelist.json parsing and whitelist reload on every join
        if (isWhitelistEntryCleaned(playerUUID, playerName)) {
            return;
        }
        
        // Skip if we've recently processed this player to avoid duplicate work
        if (!recentlyProcessedPlayers.add(playerUUID)) {
            return;
        }
        
        // Process asynchronously to avoid blocking the login thread
        new BukkitRunnable() {
            @Override
            public void run() {
                try {
                    cleanWhitelistForPlayer(playerUUID, playerName);
                    markWhitelistEntryCleaned(playerUUID, playerName);
                } catch (Exception e) {
                    plugin.getLogger().log(Level.WARNING, "Failed to update whitelist entry for " + playerName, e);
                } finally {
                    Bukkit.getScheduler().runTaskLater(plugin, () -> recentlyProcessedPlayers.remove(playerUUID), 1200L); // 1 minute
                }
            }
        }.runTaskAsynchronously(plugin);
    }

    private void cleanWhitelistForPlayer(UUID playerUUID, String playerName) {
        boolean isOfflinePlayer = playerUUID.equals(UUID.nameUUIDFromBytes(("OfflinePlayer:" + playerName).getBytes(StandardCharsets.UTF_8)));
        String premiumUsername = fetchOnlineUsername(playerUUID);
        UUID offlineUUID = (premiumUsername != null && !premiumUsername.isBlank())
                ? UUID.nameUUIDFromBytes(("OfflinePlayer:" + premiumUsername).getBytes(StandardCharsets.UTF_8))
                : null;
        UUID onlineUUID = isOfflinePlayer ? fetchOnlineUUID(playerName) : null;

        synchronized (whitelistFileLock) {
            try {
                File whitelistFile = new File(Bukkit.getWorldContainer(), "whitelist.json");
                if (!whitelistFile.exists()) return;

                JsonElement parsed;
                try (BufferedReader reader = Files.newBufferedReader(whitelistFile.toPath(), StandardCharsets.UTF_8)) {
                    parsed = JsonParser.parseReader(reader);
                }
                if (!parsed.isJsonArray()) return;

                JsonArray entries = parsed.getAsJsonArray();
                JsonArray cleanedEntries = new JsonArray();
                Map<UUID, JsonObject> uuidToEntry = new LinkedHashMap<>();
                Map<String, UUID> nameToUuid = new HashMap<>();
                Set<UUID> uuidsToRemove = new HashSet<>();
                boolean updated = false;

                for (JsonElement element : entries) {
                    if (!element.isJsonObject()) {
                        cleanedEntries.add(element);
                        continue;
                    }

                    JsonObject obj = element.getAsJsonObject();
                    if (!obj.has("uuid")) {
                        cleanedEntries.add(element);
                        continue;
                    }

                    UUID entryUuid;
                    try {
                        entryUuid = UUID.fromString(obj.get("uuid").getAsString());
                    } catch (IllegalArgumentException ignored) {
                        cleanedEntries.add(element);
                        continue;
                    }

                    // Remove cracked/offline counterpart for premium player
                    if (offlineUUID != null && entryUuid.equals(offlineUUID)) {
                        plugin.getLogger().info("Removed offline whitelist entry for " + premiumUsername + " (" + offlineUUID + ")");
                        uuidsToRemove.add(offlineUUID);
                        continue;
                    }

                    // Remove premium counterpart for cracked/offline player
                    if (onlineUUID != null && entryUuid.equals(onlineUUID)) {
                        plugin.getLogger().info("Removed premium whitelist counterpart for cracked player " + playerName + " (" + onlineUUID + ")");
                        uuidsToRemove.add(onlineUUID);
                        continue;
                    }

                    // Update name for matching entry
                    if (entryUuid.equals(playerUUID)) {
                        String currentName = obj.has("name") && !obj.get("name").isJsonNull() ? obj.get("name").getAsString() : "";
                        String targetName = (premiumUsername != null && !premiumUsername.isBlank()) ? premiumUsername : playerName;
                        if (!targetName.equals(currentName)) {
                            obj.addProperty("name", targetName);
                            updated = true;
                            plugin.getLogger().info("Updated whitelist entry name to " + targetName + " for (" + playerUUID + ")");
                        }
                    }

                    // Detect duplicate usernames
                    String entryName = obj.has("name") && !obj.get("name").isJsonNull()
                            ? obj.get("name").getAsString().trim()
                            : "";
                    if (!entryName.isEmpty()) {
                        String lowerName = entryName.toLowerCase();
                        if (nameToUuid.containsKey(lowerName)) {
                            UUID existingUuid = nameToUuid.get(lowerName);
                            if (!existingUuid.equals(entryUuid)) {
                                if (entryUuid.equals(playerUUID)) {
                                    uuidsToRemove.add(existingUuid);
                                    nameToUuid.put(lowerName, entryUuid);
                                } else {
                                    uuidsToRemove.add(entryUuid);
                                }
                            }
                        } else {
                            nameToUuid.put(lowerName, entryUuid);
                        }
                    }

                    uuidToEntry.put(entryUuid, obj);
                }

                // Login cleanup can finish after an undo. Never grant access from login.
                if (!uuidToEntry.containsKey(playerUUID)) return;

                // Remove dupes
                for (UUID uuid : uuidsToRemove) {
                    JsonObject removed = uuidToEntry.remove(uuid);
                    String removedName = removed != null && removed.has("name") ? removed.get("name").getAsString() : "unknown";
                    plugin.getLogger().info("Removed whitelist entry for " + removedName + " (" + uuid + ")");
                    updated = true;
                }

                // Build output only from non-excluded entries
                if (updated || !uuidsToRemove.isEmpty()) {
                    cleanedEntries = new JsonArray();
                    for (JsonObject entry : uuidToEntry.values()) {
                        cleanedEntries.add(entry);
                    }
                    Files.writeString(
                            whitelistFile.toPath(),
                            new GsonBuilder().setPrettyPrinting().create().toJson(cleanedEntries),
                            StandardCharsets.UTF_8
                    );
                    Bukkit.getScheduler().callSyncMethod(plugin, () -> {
                        try {
                            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "whitelist reload");
                        } catch (Exception e) {
                            plugin.getLogger().log(Level.WARNING, "Failed to reload whitelist", e);
                        }
                        return null;
                    });
                }
            } catch (Exception e) {
                plugin.getLogger().log(Level.WARNING, "Failed to clean whitelist for " + playerName, e);
            }
        }
    }

    @Override
    public synchronized void onMessageReceived(@NotNull MessageReceivedEvent event) {
        if (!isEnabled() || event.getAuthor().isBot() || event.isWebhookMessage()) {
            return;
        }

        if (event.getChannel().getIdLong() != channelId) {
            return;
        }

        // Check role requirement
        if (requiresRole && event.getMember() != null) {
            if (!event.getMember().getRoles().stream().anyMatch(r -> r.getId().equals(requiredRoleId))) {
                String feedback = "❌ You don't have permission to use this command. Required role: " + requiredRoleId;
                event.getMessage().reply(feedback).queue();
                return;
            }
        }

        Message message = event.getMessage();
        String content = message.getContentRaw().trim();

        // Check for unwhitelist command
        String lowerContent = content.toLowerCase();
        if (lowerContent.equals("!unwhitelist") || lowerContent.equals("!remove")) {
            message.reply("Usage: `!unwhitelist <username>` or `!remove <username>`").queue();
            return;
        }
        if (lowerContent.startsWith("!unwhitelist ") || lowerContent.startsWith("!remove ")) {
            String username = content.substring(content.indexOf(' ') + 1).trim();
            if (USERNAME_PATTERN.matcher(username).matches()) {
                handleUnwhitelist(event, username);
            } else {
                message.reply("❌ Invalid Minecraft username: `" + username + "`").queue();
            }
            return;
        }

        if (!validName(content)) {
            message.reply("Send just one Minecraft username (3–16 letters, digits or underscores).").queue();
            return;
        }
        long owner = event.getAuthor().getIdLong();
        int count = userWhitelistCount.getOrDefault(owner, 0);
        if (!isAdmin(event.getMember()) && count >= maxPlayersPerUser) {
            message.reply(limitMessage(owner, content)).queue();
            return;
        }

        Set<UUID> ids = resolveUuids(content);
        String result = executeWhitelistCommand(content, ids);
        if (!result.startsWith("Added ")) {
            message.reply("⚠️ `" + content + "` — " + result).queue();
            return;
        }
        Request request = new Request(message.getIdLong(), owner, content, ids);
        try {
            persist(request, count + 1, true);
        } catch (java.sql.SQLException e) {
            plugin.getLogger().log(Level.SEVERE, "Could not record whitelist request", e);
            executeUnwhitelistCommand(ids);
            message.reply("Could not save your request. Please contact a moderator.").queue();
            return;
        }
        message.reply("✅ `" + content + "` added to the whitelist.")
                .setActionRow(Button.secondary(UNDO + request.id(), "Undo")).queue();
        message.addReaction(Emoji.fromUnicode("✅")).queue();
    }

    static boolean validName(String input) {
        return USERNAME_PATTERN.matcher(input).matches();
    }

    String limitMessage(long owner, String name) {
        String hint = limitWarnings.add(owner) ? "" :
                " Mistyped your IGN? Click Undo on the original reply or send `!remove WrongName`, then try again.";
        return "❌ `" + name + "` — You’ve reached your whitelist limit (" + maxPlayersPerUser + ")." + hint;
    }

    private void persist(Request request, int count, boolean adding) throws java.sql.SQLException {
        requests.save(request, count, adding);
        userWhitelistCount.put(request.owner(), count);
        limitWarnings.remove(request.owner());
    }

    @Override
    public void onButtonInteraction(@NotNull ButtonInteractionEvent event) {
        if (!isEnabled() || event.getChannel().getIdLong() != channelId || !event.getComponentId().startsWith(UNDO)) return;
        event.deferReply(true).queue(hook -> {
            synchronized (this) {
                if (!isEnabled()) return;
                try {
                    long id = Long.parseLong(event.getComponentId().substring(UNDO.length()));
                    Request request = requests.find(id, event.getUser().getIdLong());
                    if (request == null) {
                        hook.editOriginal("Only the original requester can undo an active entry.").queue();
                        return;
                    }
                    String result = removeRequest(request);
                    hook.editOriginal(result).queue();
                    if (result.startsWith("✅")) {
                        event.getMessage().editMessage(result).setComponents(List.of()).queue();
                    }
                } catch (Exception e) {
                    plugin.getLogger().log(Level.WARNING, "Whitelist undo failed", e);
                    hook.editOriginal("Could not undo this request. Please contact a moderator.").queue();
                }
            }
        });
    }

    String removeRequest(Request request) throws java.sql.SQLException {
        String result = executeUnwhitelistCommand(request.ids());
        if (result.startsWith("Error")) return "❌ Could not update the whitelist. Please contact a moderator.";
        if (request.id() == 0 && result.equals("not whitelisted")) return "⚠️ `" + request.name() + "` is not whitelisted.";
        int count = userWhitelistCount.getOrDefault(request.owner(), 0);
        persist(request, Math.max(0, count - 1), false);
        return "✅ `" + request.name() + "` removed from the whitelist.";
    }

    private void handleUnwhitelist(MessageReceivedEvent event, String username) {
        Message message = event.getMessage();
        long owner = event.getAuthor().getIdLong();
        try {
            Request request = requests.byName(username, owner);
            if (request == null) {
                // Entries created before buttons were introduced only have UUID ownership.
                Set<UUID> ids = resolveUuids(username);
                if (ids.isEmpty()) {
                    message.reply("Could not resolve `" + username + "`.").queue();
                    return;
                }
                Long recorded = requests.ownerOf(ids);
                if (!isAdmin(event.getMember()) && (recorded == null || recorded != owner)) {
                    message.reply("❌ You did not whitelist `" + username + "`.").queue();
                    return;
                }
                if (recorded == null) {
                    message.reply("`" + username + "` — " + executeUnwhitelistCommand(ids)).queue();
                    return;
                }
                request = requests.byName(username, recorded);
                if (request == null) request = new Request(0, recorded, username, ids);
            }
            message.reply(removeRequest(request)).queue();
        } catch (java.sql.SQLException e) {
            plugin.getLogger().log(Level.WARNING, "Failed to remove whitelist request", e);
            message.reply("Could not update this request. Please contact a moderator.").queue();
        }
    }

    private boolean isAdmin(net.dv8tion.jda.api.entities.Member member) {
        if (!adminEnabled || member == null) return false;
        return member.getRoles().stream().anyMatch(r -> adminRoleIds.contains(r.getId()));
    }

    private String executeUnwhitelistCommand(Set<UUID> uuids) {
        try {
            boolean removed = removeWhitelistEntries(uuids);
            if (!removed) {
                return "not whitelisted";
            }
            return "Removed from whitelist";
        } catch (Exception e) {
            plugin.getLogger().log(Level.WARNING, "Failed to unwhitelist player", e);
            return "Error: " + e.getMessage();
        }
    }

    private boolean removeWhitelistEntries(Set<UUID> uuids) throws Exception {
        return Bukkit.getScheduler().callSyncMethod(plugin, () -> {
            synchronized (whitelistFileLock) {
                boolean removed = false;
                for (UUID id : uuids) {
                    var player = Bukkit.getOfflinePlayer(id);
                    if (player.isWhitelisted()) {
                        player.setWhitelisted(false);
                        removed = true;
                    }
                }
                return removed;
            }
        }).get();
    }

    private Set<UUID> resolveUuids(String username) {
        Set<UUID> uuids = new HashSet<>();
        if ("AUTO".equals(uuidType)) {
            uuids.add(Bukkit.getOfflinePlayer(username).getUniqueId());
        } else {
            if ("OFFLINE".equals(uuidType) || "BOTH".equals(uuidType)) {
                uuids.add(UUID.nameUUIDFromBytes(("OfflinePlayer:" + username).getBytes(StandardCharsets.UTF_8)));
            }
            if ("ONLINE".equals(uuidType) || "BOTH".equals(uuidType)) {
                UUID onlineUUID = fetchOnlineUUID(username);
                if (onlineUUID != null) {
                    uuids.add(onlineUUID);
                }
            }
        }
        return uuids;
    }

    private String executeWhitelistCommand(String username, Set<UUID> uuids) {
        try {
            if (uuids.isEmpty()) {
                return "Could not resolve this username";
            }

            List<org.bukkit.OfflinePlayer> targets = new ArrayList<>();
            for (UUID uuid : uuids) {
                targets.add(Bukkit.getOfflinePlayer(uuid));
            }

            try {
                boolean added = Bukkit.getScheduler().callSyncMethod(plugin, () -> {
                    synchronized (whitelistFileLock) {
                        // Never claim an existing UUID after login cleanup removed its counterpart.
                        if (targets.stream().anyMatch(org.bukkit.OfflinePlayer::isWhitelisted)) return false;
                        for (var player : targets) player.setWhitelisted(true);
                        ensureWhitelistEntryNames(extractTargetNames(targets, username));
                        return true;
                    }
                }).get();
                if (!added) return "Already whitelisted";
                // Clear any existing cleanup entries so first join triggers a fresh cleanup
                for (org.bukkit.OfflinePlayer p : targets) {
                    UUID targetUuid = p.getUniqueId();
                    if (targetUuid != null) {
                        removeWhitelistEntryCleaned(targetUuid);
                    }
                }
                return "Added " + username + " to whitelist";
            } catch (ExecutionException e) {
                plugin.getLogger().log(Level.WARNING, "Failed to execute whitelist API call", e);
                return "Error executing command";
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "Command was interrupted";
            }
        } catch (Exception e) {
            plugin.getLogger().log(Level.WARNING, "Failed to whitelist player: " + username, e);
            return "Error: " + e.getMessage();
        }
    }

    private UUID fetchOnlineUUID(String username) {
        try {
            URL url = new URL("https://api.mojang.com/users/profiles/minecraft/" + username);
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);
            
            if (connection.getResponseCode() == 200) {
                InputStreamReader reader = new InputStreamReader(connection.getInputStream());
                JsonObject jsonObject = JsonParser.parseReader(reader).getAsJsonObject();
                String id = jsonObject.get("id").getAsString();
                String uuidStr = id.replaceFirst("(\\w{8})(\\w{4})(\\w{4})(\\w{4})(\\w{12})", "$1-$2-$3-$4-$5");
                return UUID.fromString(uuidStr);
            }
        } catch (Exception e) {
            plugin.getLogger().log(Level.WARNING, "Error fetching Mojang UUID for " + username, e);
        }
        return null;
    }

    private String fetchOnlineUsername(UUID uuid) {
        try {
            // because this api needs UUID without dashes
            String uuidStr = uuid.toString().replace("-", "");
            URL url = new URL("https://sessionserver.mojang.com/session/minecraft/profile/" + uuidStr);
            HttpURLConnection connection = (HttpURLConnection) url.openConnection();
            connection.setRequestMethod("GET");
            connection.setConnectTimeout(5000);
            connection.setReadTimeout(5000);

            if (connection.getResponseCode() == 200) {
                InputStreamReader reader = new InputStreamReader(connection.getInputStream());
                JsonObject jsonObject = JsonParser.parseReader(reader).getAsJsonObject();
                String name = jsonObject.get("name").getAsString();
                return name != null ? name.trim() : null;
            }
        } catch (Exception e) {
            plugin.getLogger().log(Level.WARNING, "Error fetching Mojang username for UUID " + uuid, e);
        }
        return null;
    }

    private Map<UUID, String> extractTargetNames(List<org.bukkit.OfflinePlayer> targets, String fallbackName) {
        Map<UUID, String> uuidToName = new ConcurrentHashMap<>();
        for (org.bukkit.OfflinePlayer player : targets) {
            if (player.getUniqueId() != null) {
                String resolvedName = player.getName();
                uuidToName.put(player.getUniqueId(), (resolvedName == null || resolvedName.isBlank()) ? fallbackName : resolvedName);
            }
        }
        return uuidToName;
    }

    private void ensureWhitelistEntryNames(Map<UUID, String> uuidToName) {
        if (uuidToName.isEmpty()) {
            return;
        }

        try {
            File whitelistFile = new File(Bukkit.getWorldContainer(), "whitelist.json");
            if (!whitelistFile.exists()) {
                return;
            }

            synchronized (whitelistFileLock) {
                JsonElement parsed;
                try (BufferedReader reader = Files.newBufferedReader(whitelistFile.toPath(), StandardCharsets.UTF_8)) {
                    parsed = JsonParser.parseReader(reader);
                }
                if (!parsed.isJsonArray()) return;

                JsonArray entries = parsed.getAsJsonArray();
                boolean updated = false;

                for (JsonElement element : entries) {
                    if (!element.isJsonObject()) {
                        continue;
                    }

                    JsonObject obj = element.getAsJsonObject();
                    if (!obj.has("uuid")) {
                        continue;
                    }

                    UUID entryUuid;
                    try {
                        entryUuid = UUID.fromString(obj.get("uuid").getAsString());
                    } catch (IllegalArgumentException ignored) {
                        continue;
                    }
                    String resolvedName = uuidToName.get(entryUuid);
                    if (resolvedName == null || resolvedName.isBlank()) {
                        continue;
                    }

                    JsonElement nameElement = obj.get("name");
                    String currentName = nameElement != null && !nameElement.isJsonNull() ? nameElement.getAsString() : "";
                    if (currentName.isBlank()) {
                        obj.addProperty("name", resolvedName);
                        updated = true;
                    }
                }

                if (updated) {
                    Files.writeString(
                            whitelistFile.toPath(),
                            new GsonBuilder().setPrettyPrinting().create().toJson(entries),
                            StandardCharsets.UTF_8
                    );
                }
            }
        } catch (Exception e) {
            plugin.getLogger().log(Level.WARNING, "Failed to update whitelist.json names", e);
        }
    }

    private boolean isWhitelistEntryCleaned(UUID uuid, String name) {
        try (java.sql.Connection conn = plugin.getDatabaseManager().getConnection();
             java.sql.PreparedStatement stmt = conn.prepareStatement("SELECT name FROM whitelist_entry_names WHERE uuid = ?")) {
            stmt.setString(1, uuid.toString());
            try (java.sql.ResultSet rs = stmt.executeQuery()) {
                if (rs.next()) {
                    return name.equals(rs.getString("name"));
                }
            }
        } catch (java.sql.SQLException e) {
            plugin.getLogger().log(Level.WARNING, "Failed to check whitelist cleanup status for " + uuid, e);
        }
        return false;
    }

    private void markWhitelistEntryCleaned(UUID uuid, String name) {
        if (plugin.getDatabaseManager().getType() == xyz.qincai.celeryutils.database.DatabaseType.SQLITE) {
            plugin.getDatabaseManager().executeUpdate("INSERT OR REPLACE INTO whitelist_entry_names (uuid, name) VALUES (?, ?)", uuid.toString(), name);
        } else {
            plugin.getDatabaseManager().executeUpdate("INSERT INTO whitelist_entry_names (uuid, name) VALUES (?, ?) ON DUPLICATE KEY UPDATE name=?", uuid.toString(), name, name);
        }
    }

    private void removeWhitelistEntryCleaned(UUID uuid) {
        plugin.getDatabaseManager().executeUpdate("DELETE FROM whitelist_entry_names WHERE uuid = ?", uuid.toString());
    }

    private void loadSettings(FileConfiguration config) {
        this.channelId = config.getLong("channel-id", 0L);
        this.maxPlayersPerUser = config.getInt("max-players-per-user", 1);
        this.requiresRole = config.getBoolean("role-requirement.enabled", false);
        this.requiredRoleId = config.getString("role-requirement.role-id", "");
        this.adminEnabled = config.getBoolean("admin.enabled", false);
        this.adminRoleIds = new HashSet<>(config.getStringList("admin.role-ids"));
        this.uuidType = config.getString("uuid-type", "AUTO").toUpperCase();
    }

    private void loadWhitelistCounts() {
        try (java.sql.Connection conn = plugin.getDatabaseManager().getConnection();
             java.sql.Statement stmt = conn.createStatement();
             java.sql.ResultSet rs = stmt.executeQuery("SELECT discord_id, count FROM discord_whitelist")) {
             while (rs.next()) {
                 userWhitelistCount.put(rs.getLong("discord_id"), rs.getInt("count"));
             }
             plugin.getLogger().info("Loaded " + userWhitelistCount.size() + " whitelist counts from database.");
        } catch (java.sql.SQLException e) {
            plugin.getLogger().log(Level.SEVERE, "Failed to load whitelist counts from db", e);
        }
    }
}