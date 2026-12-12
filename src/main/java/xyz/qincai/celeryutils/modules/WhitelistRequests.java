package xyz.qincai.celeryutils.modules;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import xyz.qincai.celeryutils.database.DatabaseManager;

/** A request uses one slot even when it grants both online and offline UUIDs. */
final class WhitelistRequests {
    private final DatabaseManager db;

    WhitelistRequests(DatabaseManager db) throws SQLException {
        this.db = db;
        try (var conn = db.getConnection(); var stmt = conn.createStatement()) {
            stmt.executeUpdate("CREATE TABLE IF NOT EXISTS whitelist_requests (uuid VARCHAR(36) PRIMARY KEY, request_id BIGINT NOT NULL, name VARCHAR(16) NOT NULL)");
        }
    }

    record Request(long id, long owner, String name, Set<UUID> ids) {}

    Request find(long id, long owner) throws SQLException {
        try (var conn = db.getConnection(); var stmt = conn.prepareStatement(
                "SELECT r.uuid, r.name FROM whitelist_requests r JOIN whitelist_owners o ON o.uuid=r.uuid WHERE r.request_id=? AND o.discord_id=?")) {
            stmt.setLong(1, id);
            stmt.setLong(2, owner);
            try (var rows = stmt.executeQuery()) {
                Set<UUID> ids = new HashSet<>();
                String name = null;
                while (rows.next()) {
                    ids.add(UUID.fromString(rows.getString(1)));
                    name = rows.getString(2);
                }
                return ids.isEmpty() ? null : new Request(id, owner, name, ids);
            }
        }
    }

    Long ownerOf(Set<UUID> ids) throws SQLException {
        Long owner = null;
        try (var conn = db.getConnection(); var stmt = conn.prepareStatement(
                "SELECT discord_id FROM whitelist_owners WHERE uuid=?")) {
            for (UUID id : ids) {
                stmt.setString(1, id.toString());
                try (var rows = stmt.executeQuery()) {
                    if (!rows.next()) return null;
                    long found = rows.getLong(1);
                    if (owner != null && owner != found) return null;
                    owner = found;
                }
            }
        }
        return owner;
    }

    Request byName(String name, long owner) throws SQLException {
        long id;
        try (var conn = db.getConnection(); var stmt = conn.prepareStatement(
                "SELECT request_id FROM whitelist_requests r JOIN whitelist_owners o ON o.uuid=r.uuid WHERE LOWER(r.name)=LOWER(?) AND o.discord_id=?")) {
            stmt.setString(1, name);
            stmt.setLong(2, owner);
            try (var rows = stmt.executeQuery()) {
                if (!rows.next()) return null;
                id = rows.getLong(1);
            }
        }
        return find(id, owner);
    }

    private static void update(Connection conn, String sql, Object... args) throws SQLException {
        try (var stmt = conn.prepareStatement(sql)) {
            for (int i = 0; i < args.length; i++) stmt.setObject(i + 1, args[i]);
            stmt.executeUpdate();
        }
    }

    void save(Request request, int count, boolean adding) throws SQLException {
        try (var conn = db.getConnection()) {
            conn.setAutoCommit(false);
            try {
                for (UUID uuid : request.ids()) {
                    String key = uuid.toString();
                    update(conn, "DELETE FROM whitelist_requests WHERE uuid=?", key);
                    update(conn, "DELETE FROM whitelist_owners WHERE uuid=?", key);
                    if (adding) {
                        update(conn, "INSERT INTO whitelist_owners (uuid, discord_id) VALUES (?,?)", key, request.owner());
                        update(conn, "INSERT INTO whitelist_requests (uuid, request_id, name) VALUES (?,?,?)", key, request.id(), request.name());
                    }
                }
                update(conn, "DELETE FROM discord_whitelist WHERE discord_id=?", request.owner());
                update(conn, "INSERT INTO discord_whitelist (discord_id, count) VALUES (?,?)", request.owner(), count);
                conn.commit();
            } catch (SQLException ex) {
                conn.rollback();
                throw ex;
            }
        }
    }
}
