package xyz.qincai.celeryutils.modules;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import org.bukkit.entity.Player;
import org.bukkit.configuration.ConfigurationSection;
import xyz.qincai.celeryutils.database.DatabaseManager;

import java.sql.SQLException;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Handles DiscordSRV's linked and unlinked console commands on the server thread. */
public final class DiscordSrvWhitelist {
    private final Cache<UUID, String> attempts;
    private final Set<UUID> pendingNames = new HashSet<>();

    public DiscordSrvWhitelist(ConfigurationSection config) {
        attempts = CacheBuilder.newBuilder()
                .maximumSize(Math.max(0, config.getLong("name-cache-size", 1024)))
                .expireAfterWrite(Math.max(0, config.getLong("name-cache-minutes", 15)), TimeUnit.MINUTES).build();
    }

    // A restart can happen between linking and joining. Only refresh grants we own.
    public void load(DatabaseManager db, Logger logger) {
        try (var conn = db.getConnection(); var stmt = conn.createStatement()) {
            stmt.executeUpdate("CREATE TABLE IF NOT EXISTS discordsrv_whitelist " +
                    "(uuid VARCHAR(36) PRIMARY KEY, discord_id VARCHAR(20) NOT NULL)");
            try (var rows = stmt.executeQuery("SELECT uuid FROM discordsrv_whitelist")) {
                pendingNames.clear();
                while (rows.next()) pendingNames.add(UUID.fromString(rows.getString(1)));
            }
        } catch (SQLException e) {
            logger.log(Level.SEVERE, "Could not load DiscordSRV whitelist entries", e);
        }
    }

    public void remember(UUID id, String name) {
        attempts.put(id, name);
    }

    OfflinePlayer linkTarget(UUID id) {
        String name = attempts.asMap().remove(id);
        if (name != null) {
            // The same spelling can refer to different online and offline UUIDs.
            OfflinePlayer named = Bukkit.getOfflinePlayerIfCached(name);
            if (named != null && id.equals(named.getUniqueId())) return named;
        }
        return Bukkit.getOfflinePlayer(id);
    }

    public void onJoin(Player player) {
        attempts.invalidate(player.getUniqueId());
        // Purpur can store an empty name when whitelisting an offline UUID. Writing
        // the live profile replaces that entry without ever removing access.
        if (pendingNames.remove(player.getUniqueId()) && player.isWhitelisted()) {
            player.setWhitelisted(true);
        }
    }

    public void handle(CommandSender sender, String[] args, DatabaseManager db, Logger logger) {
        if (!(sender instanceof ConsoleCommandSender)) {
            sender.sendMessage("Only the server console can run DiscordSRV whitelist hooks.");
            return;
        }
        if (args.length != 4 || !(args[1].equals("link") || args[1].equals("unlink"))
                || !args[2].matches("(?i)[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")
                || !args[3].matches("[1-9][0-9]{0,19}")) {
            sender.sendMessage("Usage: celeryutils discordsrv <link|unlink> <Minecraft UUID> <Discord ID>");
            return;
        }
        UUID id = UUID.fromString(args[2]);
        try {
            boolean link = args[1].equals("link");
            update(db, link ? linkTarget(id) : Bukkit.getOfflinePlayer(id), args[3], link);
        } catch (SQLException | RuntimeException e) {
            logger.log(Level.SEVERE, "DiscordSRV whitelist " + args[1] + " failed for " + id, e);
        }
    }

    void update(DatabaseManager db, OfflinePlayer player, String discordId, boolean link) throws SQLException {
        String uuid = player.getUniqueId().toString();
        // A manual entry or an old whitelist request must never become ours on link.
        try (var conn = db.getConnection()) {
            String owner = null;
            try (var stmt = conn.prepareStatement("SELECT discord_id FROM discordsrv_whitelist WHERE uuid=?")) {
                stmt.setString(1, uuid);
                try (var rows = stmt.executeQuery()) {
                    if (rows.next()) owner = rows.getString(1);
                }
            }
            boolean listed = player.isWhitelisted();
            if (link && listed && owner == null) return;
            if (!link && !discordId.equals(owner)) return;
            if (link && listed && discordId.equals(owner)) return;

            conn.setAutoCommit(false);
            try {
                try (var stmt = conn.prepareStatement("DELETE FROM discordsrv_whitelist WHERE uuid=?")) {
                    stmt.setString(1, uuid);
                    stmt.executeUpdate();
                }
                if (link) {
                    try (var stmt = conn.prepareStatement("INSERT INTO discordsrv_whitelist VALUES (?,?)")) {
                        stmt.setString(1, uuid);
                        stmt.setString(2, discordId);
                        stmt.executeUpdate();
                    }
                }
                if (listed != link) {
                    player.setWhitelisted(link);
                    if (player.isWhitelisted() != link) throw new IllegalStateException("Whitelist update rejected");
                }
                conn.commit();
                if (link) pendingNames.add(player.getUniqueId());
                else pendingNames.remove(player.getUniqueId());
            } catch (SQLException | RuntimeException failure) {
                try {
                    conn.rollback();
                } catch (SQLException rollback) {
                    failure.addSuppressed(rollback);
                }
                try {
                    if (player.isWhitelisted() != listed) player.setWhitelisted(listed);
                } catch (RuntimeException restore) {
                    failure.addSuppressed(restore);
                }
                throw failure;
            }
        }
    }
}
