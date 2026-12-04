package cn.yvmou.yess.module.spawn;

import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.database.SchemaMigration;
import cn.yvmou.yess.core.ServerLocation;
import cn.yvmou.yess.storage.StorageManager;
import org.jetbrains.annotations.NotNull;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;

/**
 * {@code {prefix}spawns} 数据访问层（兼容 SQLite 与 MySQL）。
 */
public final class SpawnRepository {

    public static final String TABLE_BASE = "spawns";

    private final StorageManager storage;

    public SpawnRepository(@NotNull StorageManager storage) {
        this.storage = Objects.requireNonNull(storage, "storage must not be null");
    }

    public static void migrate(@NotNull SchemaMigration migration, @NotNull Database database) throws SQLException {
        migration.step(1, "Create spawns table",
                "CREATE TABLE IF NOT EXISTS `{prefix}spawns` ("
                        + "`spawn_key` VARCHAR(64) NOT NULL PRIMARY KEY,"
                        + "`server` VARCHAR(64) NOT NULL,"
                        + "`world` VARCHAR(128) NOT NULL,"
                        + "`x` DOUBLE NOT NULL,"
                        + "`y` DOUBLE NOT NULL,"
                        + "`z` DOUBLE NOT NULL,"
                        + "`yaw` FLOAT NOT NULL,"
                        + "`pitch` FLOAT NOT NULL,"
                        + "`updated_at` BIGINT NOT NULL"
                        + ")",
                "CREATE TABLE IF NOT EXISTS `{prefix}spawns` ("
                        + "`spawn_key` VARCHAR(64) NOT NULL,"
                        + "`server` VARCHAR(64) NOT NULL,"
                        + "`world` VARCHAR(128) NOT NULL,"
                        + "`x` DOUBLE NOT NULL,"
                        + "`y` DOUBLE NOT NULL,"
                        + "`z` DOUBLE NOT NULL,"
                        + "`yaw` FLOAT NOT NULL,"
                        + "`pitch` FLOAT NOT NULL,"
                        + "`updated_at` BIGINT NOT NULL,"
                        + "PRIMARY KEY (`spawn_key`)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci"
        ).migrate(database);
    }

    @NotNull
    public static String normalizeKey(@NotNull String rawKey) {
        return rawKey.trim().toLowerCase(Locale.ROOT);
    }

    public void upsert(@NotNull SpawnRecord record) throws SQLException {
        storage.database().execute(conn -> upsertWithConnection(conn, record));
    }

    @NotNull
    public CompletableFuture<Void> upsertAsync(@NotNull SpawnRecord record) {
        return storage.runAsync(conn -> upsertWithConnection(conn, record));
    }

    private void upsertWithConnection(@NotNull java.sql.Connection conn, @NotNull SpawnRecord record) throws SQLException {
        String table = storage.table(TABLE_BASE);
        String key = normalizeKey(record.spawnKey());
        String sql = storage.isMysql()
                ? "INSERT INTO `" + table + "` (`spawn_key`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`updated_at`) "
                  + "VALUES (?,?,?,?,?,?,?,?,?) "
                  + "ON DUPLICATE KEY UPDATE `server`=VALUES(`server`),`world`=VALUES(`world`),"
                  + "`x`=VALUES(`x`),`y`=VALUES(`y`),`z`=VALUES(`z`),`yaw`=VALUES(`yaw`),`pitch`=VALUES(`pitch`),"
                  + "`updated_at`=VALUES(`updated_at`)"
                : "INSERT INTO `" + table + "` (`spawn_key`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`updated_at`) "
                  + "VALUES (?,?,?,?,?,?,?,?,?) "
                  + "ON CONFLICT(`spawn_key`) DO UPDATE SET `server`=excluded.`server`,`world`=excluded.`world`,"
                  + "`x`=excluded.`x`,`y`=excluded.`y`,`z`=excluded.`z`,`yaw`=excluded.`yaw`,`pitch`=excluded.`pitch`,"
                  + "`updated_at`=excluded.`updated_at`";

        ServerLocation loc = record.location();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, key);
            ps.setString(2, loc.server());
            ps.setString(3, loc.world());
            ps.setDouble(4, loc.x());
            ps.setDouble(5, loc.y());
            ps.setDouble(6, loc.z());
            ps.setFloat(7, loc.yaw());
            ps.setFloat(8, loc.pitch());
            ps.setLong(9, record.updatedAt());
            ps.executeUpdate();
        }
    }

    @NotNull
    public Optional<SpawnRecord> findByKey(@NotNull String spawnKey) throws SQLException {
        String sql = "SELECT `spawn_key`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`updated_at` "
                + "FROM `" + storage.table(TABLE_BASE) + "` WHERE `spawn_key`=?";
        String key = normalizeKey(spawnKey);
        return storage.database().withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, key);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
                }
            }
        });
    }

    @NotNull
    public CompletableFuture<Optional<SpawnRecord>> findByKeyAsync(@NotNull String spawnKey) {
        String sql = "SELECT `spawn_key`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`updated_at` "
                + "FROM `" + storage.table(TABLE_BASE) + "` WHERE `spawn_key`=?";
        String key = normalizeKey(spawnKey);
        return storage.supplyAsync(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, key);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
                }
            }
        });
    }

    @NotNull
    public Map<String, SpawnRecord> findAll() throws SQLException {
        String sql = "SELECT `spawn_key`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`updated_at` "
                + "FROM `" + storage.table(TABLE_BASE) + "`";
        return storage.database().withConnection(conn -> {
            Map<String, SpawnRecord> out = new LinkedHashMap<>();
            try (PreparedStatement ps = conn.prepareStatement(sql);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    SpawnRecord rec = mapRow(rs);
                    out.put(rec.spawnKey(), rec);
                }
            }
            return out;
        });
    }

    @NotNull
    public CompletableFuture<Map<String, SpawnRecord>> findAllAsync() {
        String sql = "SELECT `spawn_key`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`updated_at` "
                + "FROM `" + storage.table(TABLE_BASE) + "`";
        return storage.supplyAsync(conn -> {
            Map<String, SpawnRecord> out = new LinkedHashMap<>();
            try (PreparedStatement ps = conn.prepareStatement(sql);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    SpawnRecord rec = mapRow(rs);
                    out.put(rec.spawnKey(), rec);
                }
            }
            return out;
        });
    }

    public boolean delete(@NotNull String spawnKey) throws SQLException {
        String sql = "DELETE FROM `" + storage.table(TABLE_BASE) + "` WHERE `spawn_key`=?";
        String key = normalizeKey(spawnKey);
        return storage.database().withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, key);
                return ps.executeUpdate() > 0;
            }
        });
    }

    @NotNull
    public CompletableFuture<Boolean> deleteAsync(@NotNull String spawnKey) {
        String sql = "DELETE FROM `" + storage.table(TABLE_BASE) + "` WHERE `spawn_key`=?";
        String key = normalizeKey(spawnKey);
        return storage.supplyAsync(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, key);
                return ps.executeUpdate() > 0;
            }
        });
    }

    @NotNull
    private static SpawnRecord mapRow(@NotNull ResultSet rs) throws SQLException {
        return new SpawnRecord(
                rs.getString("spawn_key"),
                new ServerLocation(
                        rs.getString("server"),
                        rs.getString("world"),
                        rs.getDouble("x"),
                        rs.getDouble("y"),
                        rs.getDouble("z"),
                        rs.getFloat("yaw"),
                        rs.getFloat("pitch")
                ),
                rs.getLong("updated_at")
        );
    }
}
