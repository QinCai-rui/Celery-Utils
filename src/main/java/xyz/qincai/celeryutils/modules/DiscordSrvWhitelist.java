package xyz.qincai.celeryutils.modules;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.command.ConsoleCommandSender;
import xyz.qincai.celeryutils.database.DatabaseManager;

import java.sql.SQLException;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Handles DiscordSRV's linked and unlinked console commands on the server thread. */
public final class DiscordSrvWhitelist {
    private DiscordSrvWhitelist() {}

    public static void handle(CommandSender sender, String[] args, DatabaseManager db, Logger logger) {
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
            update(db, Bukkit.getOfflinePlayer(id), args[3], args[1].equals("link"));
        } catch (SQLException | RuntimeException e) {
            logger.log(Level.SEVERE, "DiscordSRV whitelist " + args[1] + " failed for " + id, e);
        }
    }

    static void update(DatabaseManager db, OfflinePlayer player, String discordId, boolean link) throws SQLException {
        String uuid = player.getUniqueId().toString();
        // A manual entry or an old whitelist request must never become ours on link.
        try (var conn = db.getConnection()) {
            try (var stmt = conn.createStatement()) {
                stmt.executeUpdate("CREATE TABLE IF NOT EXISTS discordsrv_whitelist " +
                        "(uuid VARCHAR(36) PRIMARY KEY, discord_id VARCHAR(20) NOT NULL)");
            }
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
