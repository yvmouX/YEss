package cn.yvmou.yess.module.warp;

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
import java.util.concurrent.CompletableFuture;

/**
 * {@code {prefix}warps} 数据访问层（兼容 SQLite 与 MySQL）。
 */
public final class WarpRepository {

    public static final String TABLE_BASE = "warps";

    private final StorageManager storage;

    public WarpRepository(@NotNull StorageManager storage) {
        this.storage = Objects.requireNonNull(storage, "storage must not be null");
    }

    public static void migrate(@NotNull SchemaMigration migration, @NotNull Database database) throws SQLException {
        migration.step(1, "Create warps table",
                "CREATE TABLE IF NOT EXISTS `{prefix}warps` ("
                        + "`warp_name` VARCHAR(64) NOT NULL PRIMARY KEY,"
                        + "`server` VARCHAR(64) NOT NULL,"
                        + "`world` VARCHAR(128) NOT NULL,"
                        + "`x` DOUBLE NOT NULL,"
                        + "`y` DOUBLE NOT NULL,"
                        + "`z` DOUBLE NOT NULL,"
                        + "`yaw` FLOAT NOT NULL,"
                        + "`pitch` FLOAT NOT NULL,"
                        + "`description` VARCHAR(255) NOT NULL DEFAULT '',"
                        + "`permission_required` BOOLEAN NOT NULL DEFAULT 0,"
                        + "`created_by` VARCHAR(64) NOT NULL DEFAULT '',"
                        + "`updated_at` BIGINT NOT NULL"
                        + ")",
                "CREATE TABLE IF NOT EXISTS `{prefix}warps` ("
                        + "`warp_name` VARCHAR(64) NOT NULL,"
                        + "`server` VARCHAR(64) NOT NULL,"
                        + "`world` VARCHAR(128) NOT NULL,"
                        + "`x` DOUBLE NOT NULL,"
                        + "`y` DOUBLE NOT NULL,"
                        + "`z` DOUBLE NOT NULL,"
                        + "`yaw` FLOAT NOT NULL,"
                        + "`pitch` FLOAT NOT NULL,"
                        + "`description` VARCHAR(255) NOT NULL DEFAULT '',"
                        + "`permission_required` TINYINT(1) NOT NULL DEFAULT 0,"
                        + "`created_by` VARCHAR(64) NOT NULL DEFAULT '',"
                        + "`updated_at` BIGINT NOT NULL,"
                        + "PRIMARY KEY (`warp_name`)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci"
        ).migrate(database);
    }

    @NotNull
    public static String normalizeName(@NotNull String rawName) {
        return rawName.trim().toLowerCase(Locale.ROOT);
    }

    public void upsert(@NotNull WarpRecord record) throws SQLException {
        storage.database().execute(conn -> upsertWithConnection(conn, record));
    }

    @NotNull
    public CompletableFuture<Void> upsertAsync(@NotNull WarpRecord record) {
        return storage.runAsync(conn -> upsertWithConnection(conn, record));
    }

    private void upsertWithConnection(@NotNull Connection conn, @NotNull WarpRecord record) throws SQLException {
        String table = storage.table(TABLE_BASE);
        String name = normalizeName(record.warpName());
        String sql = storage.isMysql()
                ? "INSERT INTO `" + table + "` (`warp_name`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`description`,`permission_required`,`created_by`,`updated_at`) "
                  + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?) "
                  + "ON DUPLICATE KEY UPDATE `server`=VALUES(`server`),`world`=VALUES(`world`),"
                  + "`x`=VALUES(`x`),`y`=VALUES(`y`),`z`=VALUES(`z`),`yaw`=VALUES(`yaw`),`pitch`=VALUES(`pitch`),"
                  + "`description`=VALUES(`description`),`permission_required`=VALUES(`permission_required`),"
                  + "`created_by`=VALUES(`created_by`),`updated_at`=VALUES(`updated_at`)"
                : "INSERT INTO `" + table + "` (`warp_name`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`description`,`permission_required`,`created_by`,`updated_at`) "
                  + "VALUES (?,?,?,?,?,?,?,?,?,?,?,?) "
                  + "ON CONFLICT(`warp_name`) DO UPDATE SET `server`=excluded.`server`,`world`=excluded.`world`,"
                  + "`x`=excluded.`x`,`y`=excluded.`y`,`z`=excluded.`z`,`yaw`=excluded.`yaw`,`pitch`=excluded.`pitch`,"
                  + "`description`=excluded.`description`,`permission_required`=excluded.`permission_required`,"
                  + "`created_by`=excluded.`created_by`,`updated_at`=excluded.`updated_at`";

        ServerLocation loc = record.location();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, name);
            ps.setString(2, loc.server());
            ps.setString(3, loc.world());
            ps.setDouble(4, loc.x());
            ps.setDouble(5, loc.y());
            ps.setDouble(6, loc.z());
            ps.setFloat(7, loc.yaw());
            ps.setFloat(8, loc.pitch());
            ps.setString(9, record.description());
            ps.setBoolean(10, record.permissionRequired());
            ps.setString(11, record.createdBy());
            ps.setLong(12, record.updatedAt());
            ps.executeUpdate();
        }
    }

    @NotNull
    public Optional<WarpRecord> findByName(@NotNull String warpName) throws SQLException {
        return storage.database().withConnection(conn -> queryByName(conn, warpName));
    }

    @NotNull
    public CompletableFuture<Optional<WarpRecord>> findByNameAsync(@NotNull String warpName) {
        return storage.supplyAsync(conn -> queryByName(conn, warpName));
    }

    private Optional<WarpRecord> queryByName(@NotNull Connection conn, @NotNull String warpName) throws SQLException {
        String sql = "SELECT `warp_name`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`description`,`permission_required`,`created_by`,`updated_at` "
                + "FROM `" + storage.table(TABLE_BASE) + "` WHERE `warp_name`=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, normalizeName(warpName));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
            }
        }
    }

    @NotNull
    public Map<String, WarpRecord> findAll() throws SQLException {
        return storage.database().withConnection(this::queryAll);
    }

    @NotNull
    public CompletableFuture<Map<String, WarpRecord>> findAllAsync() {
        return storage.supplyAsync(this::queryAll);
    }

    private Map<String, WarpRecord> queryAll(@NotNull Connection conn) throws SQLException {
        String sql = "SELECT `warp_name`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`description`,`permission_required`,`created_by`,`updated_at` "
                + "FROM `" + storage.table(TABLE_BASE) + "` ORDER BY `warp_name` ASC";
        Map<String, WarpRecord> out = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                WarpRecord rec = mapRow(rs);
                out.put(rec.warpName(), rec);
            }
        }
        return out;
    }

    public boolean delete(@NotNull String warpName) throws SQLException {
        return storage.database().withConnection(conn -> executeDelete(conn, warpName));
    }

    @NotNull
    public CompletableFuture<Boolean> deleteAsync(@NotNull String warpName) {
        return storage.supplyAsync(conn -> executeDelete(conn, warpName));
    }

    private boolean executeDelete(@NotNull Connection conn, @NotNull String warpName) throws SQLException {
        String sql = "DELETE FROM `" + storage.table(TABLE_BASE) + "` WHERE `warp_name`=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, normalizeName(warpName));
            return ps.executeUpdate() > 0;
        }
    }

    @NotNull
    private static WarpRecord mapRow(@NotNull ResultSet rs) throws SQLException {
        return new WarpRecord(
                rs.getString("warp_name"),
                new ServerLocation(
                        rs.getString("server"),
                        rs.getString("world"),
                        rs.getDouble("x"),
                        rs.getDouble("y"),
                        rs.getDouble("z"),
                        rs.getFloat("yaw"),
                        rs.getFloat("pitch")
                ),
                rs.getString("description"),
                rs.getBoolean("permission_required"),
                rs.getString("created_by"),
                rs.getLong("updated_at")
        );
    }
}
