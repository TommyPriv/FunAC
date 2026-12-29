package de.funsmp.funac;

import org.bukkit.entity.Player;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.*;
import java.time.Instant;
import java.util.*;

final class AuditStorage implements AutoCloseable {
    record Account(String name, long lastSeen) {}
    record CommandEntry(String command, long timestamp) {}

    private final Connection connection;
    private final byte[] salt;

    AuditStorage(Path folder) throws Exception {
        Files.createDirectories(folder);
        Path saltFile = folder.resolve("ip-salt.key");
        if (Files.exists(saltFile)) {
            salt = Files.readAllBytes(saltFile);
            if (salt.length < 32) throw new IllegalStateException("Ungültiger IP-Salt in ip-salt.key");
        } else {
            salt = new byte[32];
            new SecureRandom().nextBytes(salt);
            Files.write(saltFile, salt);
        }
        connection = DriverManager.getConnection("jdbc:sqlite:" + folder.resolve("audit.db"));
        try (Statement st = connection.createStatement()) {
            st.execute("PRAGMA journal_mode=WAL");
            st.execute("PRAGMA busy_timeout=5000");
            st.execute("CREATE TABLE IF NOT EXISTS accounts (uuid TEXT PRIMARY KEY, name TEXT NOT NULL COLLATE NOCASE, ip_hash TEXT, last_seen INTEGER NOT NULL)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_accounts_ip ON accounts(ip_hash)");
            st.execute("CREATE TABLE IF NOT EXISTS command_history (id INTEGER PRIMARY KEY AUTOINCREMENT, uuid TEXT NOT NULL, name TEXT NOT NULL COLLATE NOCASE, command TEXT NOT NULL, created_at INTEGER NOT NULL)");
            st.execute("CREATE INDEX IF NOT EXISTS idx_commands_name_time ON command_history(name, created_at DESC)");
        }
    }

    private String fingerprint(Player player) {
        InetSocketAddress socket = player.getAddress();
        if (socket == null || socket.getAddress() == null) return null;
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            digest.update(salt);
            byte[] result = digest.digest(socket.getAddress().getAddress());
            return HexFormat.of().formatHex(result);
        } catch (Exception ex) {
            throw new IllegalStateException("IP-Fingerprint konnte nicht erstellt werden", ex);
        }
    }

    synchronized void recordJoin(Player player) throws SQLException {
        String hash = fingerprint(player);
        try (PreparedStatement ps = connection.prepareStatement("""
                INSERT INTO accounts(uuid,name,ip_hash,last_seen) VALUES(?,?,?,?)
                ON CONFLICT(uuid) DO UPDATE SET name=excluded.name,
                ip_hash=COALESCE(excluded.ip_hash,accounts.ip_hash), last_seen=excluded.last_seen
                """)) {
            ps.setString(1, player.getUniqueId().toString());
            ps.setString(2, player.getName());
            ps.setString(3, hash);
            ps.setLong(4, System.currentTimeMillis());
            ps.executeUpdate();
        }
    }

    synchronized List<Account> linkedAccounts(String playerName) throws SQLException {
        String hash;
        try (PreparedStatement ps = connection.prepareStatement("SELECT ip_hash FROM accounts WHERE name=? COLLATE NOCASE ORDER BY last_seen DESC LIMIT 1")) {
            ps.setString(1, playerName);
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) return List.of();
                hash = rs.getString(1);
            }
        }
        if (hash == null || hash.isBlank()) return List.of();
        List<Account> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement("SELECT name,MAX(last_seen) AS seen FROM accounts WHERE ip_hash=? GROUP BY uuid,name ORDER BY seen DESC")) {
            ps.setString(1, hash);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) result.add(new Account(rs.getString("name"), rs.getLong("seen")));
            }
        }
        return result;
    }

    synchronized void recordCommand(Player player, String command) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("INSERT INTO command_history(uuid,name,command,created_at) VALUES(?,?,?,?)")) {
            ps.setString(1, player.getUniqueId().toString());
            ps.setString(2, player.getName());
            ps.setString(3, command);
            ps.setLong(4, System.currentTimeMillis());
            ps.executeUpdate();
        }
        try (PreparedStatement ps = connection.prepareStatement("""
                DELETE FROM command_history WHERE uuid=? AND id NOT IN
                (SELECT id FROM command_history WHERE uuid=? ORDER BY created_at DESC,id DESC LIMIT 5000)
                """)) {
            ps.setString(1, player.getUniqueId().toString());
            ps.setString(2, player.getUniqueId().toString());
            ps.executeUpdate();
        }
    }

    synchronized int commandCount(String name) throws SQLException {
        try (PreparedStatement ps = connection.prepareStatement("SELECT COUNT(*) FROM command_history WHERE name=? COLLATE NOCASE")) {
            ps.setString(1, name);
            try (ResultSet rs = ps.executeQuery()) { return rs.next() ? rs.getInt(1) : 0; }
        }
    }

    synchronized List<CommandEntry> commands(String name, int page) throws SQLException {
        List<CommandEntry> result = new ArrayList<>();
        try (PreparedStatement ps = connection.prepareStatement("SELECT command,created_at FROM command_history WHERE name=? COLLATE NOCASE ORDER BY created_at DESC,id DESC LIMIT 10 OFFSET ?")) {
            ps.setString(1, name);
            ps.setInt(2, (page - 1) * 10);
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) result.add(new CommandEntry(rs.getString("command"), rs.getLong("created_at")));
            }
        }
        return result;
    }

    @Override public synchronized void close() throws SQLException { connection.close(); }
}
