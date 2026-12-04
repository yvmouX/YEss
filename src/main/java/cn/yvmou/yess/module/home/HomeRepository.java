package cn.yvmou.yess.module.home;

import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.database.SchemaMigration;
import cn.yvmou.yess.core.ServerLocation;
import cn.yvmou.yess.storage.StorageManager;
import org.jetbrains.annotations.NotNull;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * {@code {prefix}homes} 数据访问层（兼容 SQLite 与 MySQL）。
 */
public final class HomeRepository {

    public static final String TABLE_BASE = "homes";

    private final StorageManager storage;

    public HomeRepository(@NotNull StorageManager storage) {
        this.storage = Objects.requireNonNull(storage, "storage must not be null");
    }

    public static void migrate(@NotNull SchemaMigration migration, @NotNull Database database) throws SQLException {
        migration.step(1, "Create homes table",
                "CREATE TABLE IF NOT EXISTS `{prefix}homes` ("
                        + "`player_uuid` VARCHAR(36) NOT NULL,"
                        + "`home_name` VARCHAR(64) NOT NULL,"
                        + "`server` VARCHAR(64) NOT NULL,"
                        + "`world` VARCHAR(128) NOT NULL,"
                        + "`x` DOUBLE NOT NULL,"
                        + "`y` DOUBLE NOT NULL,"
                        + "`z` DOUBLE NOT NULL,"
                        + "`yaw` FLOAT NOT NULL,"
                        + "`pitch` FLOAT NOT NULL,"
                        + "`created_at` BIGINT NOT NULL,"
                        + "`updated_at` BIGINT NOT NULL,"
                        + "PRIMARY KEY (`player_uuid`, `home_name`)"
                        + ")",
                "CREATE TABLE IF NOT EXISTS `{prefix}homes` ("
                        + "`player_uuid` VARCHAR(36) NOT NULL,"
                        + "`home_name` VARCHAR(64) NOT NULL,"
                        + "`server` VARCHAR(64) NOT NULL,"
                        + "`world` VARCHAR(128) NOT NULL,"
                        + "`x` DOUBLE NOT NULL,"
                        + "`y` DOUBLE NOT NULL,"
                        + "`z` DOUBLE NOT NULL,"
                        + "`yaw` FLOAT NOT NULL,"
                        + "`pitch` FLOAT NOT NULL,"
                        + "`created_at` BIGINT NOT NULL,"
                        + "`updated_at` BIGINT NOT NULL,"
                        + "PRIMARY KEY (`player_uuid`, `home_name`)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci"
        ).migrate(database);
    }

    @NotNull
    public static String normalizeName(@NotNull String rawName) {
        return rawName.trim().toLowerCase(Locale.ROOT);
    }

    public void upsert(@NotNull HomeRecord record) throws SQLException {
        storage.database().execute(conn -> upsertWithConnection(conn, record));
    }

    @NotNull
    public CompletableFuture<Void> upsertAsync(@NotNull HomeRecord record) {
        return storage.runAsync(conn -> upsertWithConnection(conn, record));
    }

    private void upsertWithConnection(@NotNull Connection conn, @NotNull HomeRecord record) throws SQLException {
        String table = storage.table(TABLE_BASE);
        String name = normalizeName(record.homeName());
        String sql = storage.isMysql()
                ? "INSERT INTO `" + table + "` (`player_uuid`,`home_name`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`created_at`,`updated_at`) "
                  + "VALUES (?,?,?,?,?,?,?,?,?,?,?) "
                  + "ON DUPLICATE KEY UPDATE `server`=VALUES(`server`),`world`=VALUES(`world`),"
                  + "`x`=VALUES(`x`),`y`=VALUES(`y`),`z`=VALUES(`z`),`yaw`=VALUES(`yaw`),`pitch`=VALUES(`pitch`),"
                  + "`updated_at`=VALUES(`updated_at`)"
                : "INSERT INTO `" + table + "` (`player_uuid`,`home_name`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`created_at`,`updated_at`) "
                  + "VALUES (?,?,?,?,?,?,?,?,?,?,?) "
                  + "ON CONFLICT(`player_uuid`,`home_name`) DO UPDATE SET `server`=excluded.`server`,`world`=excluded.`world`,"
                  + "`x`=excluded.`x`,`y`=excluded.`y`,`z`=excluded.`z`,`yaw`=excluded.`yaw`,`pitch`=excluded.`pitch`,"
                  + "`updated_at`=excluded.`updated_at`";

        ServerLocation loc = record.location();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, record.playerUuid().toString());
            ps.setString(2, name);
            ps.setString(3, loc.server());
            ps.setString(4, loc.world());
            ps.setDouble(5, loc.x());
            ps.setDouble(6, loc.y());
            ps.setDouble(7, loc.z());
            ps.setFloat(8, loc.yaw());
            ps.setFloat(9, loc.pitch());
            ps.setLong(10, record.createdAt());
            ps.setLong(11, record.updatedAt());
            ps.executeUpdate();
        }
    }

    @NotNull
    public Map<String, HomeRecord> findByOwner(@NotNull UUID playerUuid) throws SQLException {
        return storage.database().withConnection(conn -> queryByOwner(conn, playerUuid));
    }

    @NotNull
    public CompletableFuture<Map<String, HomeRecord>> findByOwnerAsync(@NotNull UUID playerUuid) {
        return storage.supplyAsync(conn -> queryByOwner(conn, playerUuid));
    }

    private Map<String, HomeRecord> queryByOwner(@NotNull Connection conn, @NotNull UUID playerUuid) throws SQLException {
        String sql = "SELECT `player_uuid`,`home_name`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`created_at`,`updated_at` "
                + "FROM `" + storage.table(TABLE_BASE) + "` WHERE `player_uuid`=? ORDER BY `home_name` ASC";
        Map<String, HomeRecord> out = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    HomeRecord rec = mapRow(rs);
                    out.put(rec.homeName(), rec);
                }
            }
        }
        return out;
    }

    @NotNull
    public Optional<HomeRecord> findOne(@NotNull UUID playerUuid, @NotNull String homeName) throws SQLException {
        return storage.database().withConnection(conn -> queryOne(conn, playerUuid, homeName));
    }

    @NotNull
    public CompletableFuture<Optional<HomeRecord>> findOneAsync(@NotNull UUID playerUuid, @NotNull String homeName) {
        return storage.supplyAsync(conn -> queryOne(conn, playerUuid, homeName));
    }

    private Optional<HomeRecord> queryOne(@NotNull Connection conn, @NotNull UUID playerUuid, @NotNull String homeName) throws SQLException {
        String sql = "SELECT `player_uuid`,`home_name`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`created_at`,`updated_at` "
                + "FROM `" + storage.table(TABLE_BASE) + "` WHERE `player_uuid`=? AND `home_name`=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            ps.setString(2, normalizeName(homeName));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
            }
        }
    }

    public boolean delete(@NotNull UUID playerUuid, @NotNull String homeName) throws SQLException {
        return storage.database().withConnection(conn -> executeDelete(conn, playerUuid, homeName));
    }

    @NotNull
    public CompletableFuture<Boolean> deleteAsync(@NotNull UUID playerUuid, @NotNull String homeName) {
        return storage.supplyAsync(conn -> executeDelete(conn, playerUuid, homeName));
    }

    private boolean executeDelete(@NotNull Connection conn, @NotNull UUID playerUuid, @NotNull String homeName) throws SQLException {
        String sql = "DELETE FROM `" + storage.table(TABLE_BASE) + "` WHERE `player_uuid`=? AND `home_name`=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            ps.setString(2, normalizeName(homeName));
            return ps.executeUpdate() > 0;
        }
    }

    public int countByOwner(@NotNull UUID playerUuid) throws SQLException {
        String sql = "SELECT COUNT(*) FROM `" + storage.table(TABLE_BASE) + "` WHERE `player_uuid`=?";
        return storage.database().withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? rs.getInt(1) : 0;
                }
            }
        });
    }

    @NotNull
    private static HomeRecord mapRow(@NotNull ResultSet rs) throws SQLException {
        return new HomeRecord(
                UUID.fromString(rs.getString("player_uuid")),
                rs.getString("home_name"),
                new ServerLocation(
                        rs.getString("server"),
                        rs.getString("world"),
                        rs.getDouble("x"),
                        rs.getDouble("y"),
                        rs.getDouble("z"),
                        rs.getFloat("yaw"),
                        rs.getFloat("pitch")
                ),
                rs.getLong("created_at"),
                rs.getLong("updated_at")
        );
    }
}
