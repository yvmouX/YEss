package cn.yvmou.yess.module.teleport;

import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.database.SchemaMigration;
import cn.yvmou.yess.core.ServerLocation;
import cn.yvmou.yess.storage.StorageManager;
import org.jetbrains.annotations.NotNull;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * {@code {prefix}back_locations} 与 {@code {prefix}death_locations} 数据访问层（兼容 SQLite 与 MySQL）。
 */
public final class BackLocationRepository {

    public static final String TABLE_BASE = "back_locations";
    public static final String DEATH_TABLE_BASE = "death_locations";

    private final StorageManager storage;

    public BackLocationRepository(@NotNull StorageManager storage) {
        this.storage = Objects.requireNonNull(storage, "storage must not be null");
    }

    public static void migrate(@NotNull SchemaMigration migration, @NotNull Database database) throws SQLException {
        migration.step(1, "Create back_locations table",
                "CREATE TABLE IF NOT EXISTS `{prefix}back_locations` ("
                        + "`player_uuid` VARCHAR(36) NOT NULL PRIMARY KEY,"
                        + "`server` VARCHAR(64) NOT NULL,"
                        + "`world` VARCHAR(128) NOT NULL,"
                        + "`x` DOUBLE NOT NULL,"
                        + "`y` DOUBLE NOT NULL,"
                        + "`z` DOUBLE NOT NULL,"
                        + "`yaw` FLOAT NOT NULL,"
                        + "`pitch` FLOAT NOT NULL,"
                        + "`reason` VARCHAR(64) NOT NULL DEFAULT 'teleport',"
                        + "`updated_at` BIGINT NOT NULL"
                        + ")",
                "CREATE TABLE IF NOT EXISTS `{prefix}back_locations` ("
                        + "`player_uuid` VARCHAR(36) NOT NULL,"
                        + "`server` VARCHAR(64) NOT NULL,"
                        + "`world` VARCHAR(128) NOT NULL,"
                        + "`x` DOUBLE NOT NULL,"
                        + "`y` DOUBLE NOT NULL,"
                        + "`z` DOUBLE NOT NULL,"
                        + "`yaw` FLOAT NOT NULL,"
                        + "`pitch` FLOAT NOT NULL,"
                        + "`reason` VARCHAR(64) NOT NULL DEFAULT 'teleport',"
                        + "`updated_at` BIGINT NOT NULL,"
                        + "PRIMARY KEY (`player_uuid`)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci"
        ).step(2, "Create death_locations table",
                "CREATE TABLE IF NOT EXISTS `{prefix}death_locations` ("
                        + "`player_uuid` VARCHAR(36) NOT NULL PRIMARY KEY,"
                        + "`server` VARCHAR(64) NOT NULL,"
                        + "`world` VARCHAR(128) NOT NULL,"
                        + "`x` DOUBLE NOT NULL,"
                        + "`y` DOUBLE NOT NULL,"
                        + "`z` DOUBLE NOT NULL,"
                        + "`yaw` FLOAT NOT NULL,"
                        + "`pitch` FLOAT NOT NULL,"
                        + "`updated_at` BIGINT NOT NULL"
                        + ")",
                "CREATE TABLE IF NOT EXISTS `{prefix}death_locations` ("
                        + "`player_uuid` VARCHAR(36) NOT NULL,"
                        + "`server` VARCHAR(64) NOT NULL,"
                        + "`world` VARCHAR(128) NOT NULL,"
                        + "`x` DOUBLE NOT NULL,"
                        + "`y` DOUBLE NOT NULL,"
                        + "`z` DOUBLE NOT NULL,"
                        + "`yaw` FLOAT NOT NULL,"
                        + "`pitch` FLOAT NOT NULL,"
                        + "`updated_at` BIGINT NOT NULL,"
                        + "PRIMARY KEY (`player_uuid`)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci"
        ).migrate(database);
    }

    public void upsert(@NotNull BackLocationRecord record) throws SQLException {
        storage.database().execute(conn -> upsertWithConnection(conn, record));
    }

    @NotNull
    public CompletableFuture<Void> upsertAsync(@NotNull BackLocationRecord record) {
        return storage.runAsync(conn -> upsertWithConnection(conn, record));
    }

    private void upsertWithConnection(@NotNull Connection conn, @NotNull BackLocationRecord record) throws SQLException {
        String table = storage.table(TABLE_BASE);
        String sql = storage.isMysql()
                ? "INSERT INTO `" + table + "` (`player_uuid`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`reason`,`updated_at`) "
                  + "VALUES (?,?,?,?,?,?,?,?,?,?) "
                  + "ON DUPLICATE KEY UPDATE `server`=VALUES(`server`),`world`=VALUES(`world`),"
                  + "`x`=VALUES(`x`),`y`=VALUES(`y`),`z`=VALUES(`z`),`yaw`=VALUES(`yaw`),`pitch`=VALUES(`pitch`),"
                  + "`reason`=VALUES(`reason`),`updated_at`=VALUES(`updated_at`)"
                : "INSERT INTO `" + table + "` (`player_uuid`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`reason`,`updated_at`) "
                  + "VALUES (?,?,?,?,?,?,?,?,?,?) "
                  + "ON CONFLICT(`player_uuid`) DO UPDATE SET `server`=excluded.`server`,`world`=excluded.`world`,"
                  + "`x`=excluded.`x`,`y`=excluded.`y`,`z`=excluded.`z`,`yaw`=excluded.`yaw`,`pitch`=excluded.`pitch`,"
                  + "`reason`=excluded.`reason`,`updated_at`=excluded.`updated_at`";

        ServerLocation loc = record.location();
        String reason = record.reason().length() > 64 ? record.reason().substring(0, 64) : record.reason();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, record.playerUuid().toString());
            ps.setString(2, loc.server());
            ps.setString(3, loc.world());
            ps.setDouble(4, loc.x());
            ps.setDouble(5, loc.y());
            ps.setDouble(6, loc.z());
            ps.setFloat(7, loc.yaw());
            ps.setFloat(8, loc.pitch());
            ps.setString(9, reason);
            ps.setLong(10, record.updatedAt());
            ps.executeUpdate();
        }
    }

    @NotNull
    public Optional<BackLocationRecord> findByPlayer(@NotNull UUID playerUuid) throws SQLException {
        return storage.database().withConnection(conn -> queryByPlayer(conn, playerUuid));
    }

    @NotNull
    public CompletableFuture<Optional<BackLocationRecord>> findByPlayerAsync(@NotNull UUID playerUuid) {
        return storage.supplyAsync(conn -> queryByPlayer(conn, playerUuid));
    }

    private Optional<BackLocationRecord> queryByPlayer(@NotNull Connection conn, @NotNull UUID playerUuid) throws SQLException {
        String sql = "SELECT `player_uuid`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`reason`,`updated_at` "
                + "FROM `" + storage.table(TABLE_BASE) + "` WHERE `player_uuid`=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapRow(rs)) : Optional.empty();
            }
        }
    }

    public boolean delete(@NotNull UUID playerUuid) throws SQLException {
        return storage.database().withConnection(conn -> executeDelete(conn, playerUuid));
    }

    @NotNull
    public CompletableFuture<Boolean> deleteAsync(@NotNull UUID playerUuid) {
        return storage.supplyAsync(conn -> executeDelete(conn, playerUuid));
    }

    private boolean executeDelete(@NotNull Connection conn, @NotNull UUID playerUuid) throws SQLException {
        String sql = "DELETE FROM `" + storage.table(TABLE_BASE) + "` WHERE `player_uuid`=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            return ps.executeUpdate() > 0;
        }
    }

    // ==================== 独立死亡点表（不被普通传送覆盖） ====================

    public void upsertDeath(@NotNull BackLocationRecord record) throws SQLException {
        storage.database().execute(conn -> upsertDeathWithConnection(conn, record));
    }

    @NotNull
    public CompletableFuture<Void> upsertDeathAsync(@NotNull BackLocationRecord record) {
        return storage.runAsync(conn -> upsertDeathWithConnection(conn, record));
    }

    private void upsertDeathWithConnection(@NotNull Connection conn, @NotNull BackLocationRecord record) throws SQLException {
        String table = storage.table(DEATH_TABLE_BASE);
        String sql = storage.isMysql()
                ? "INSERT INTO `" + table + "` (`player_uuid`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`updated_at`) "
                  + "VALUES (?,?,?,?,?,?,?,?,?) "
                  + "ON DUPLICATE KEY UPDATE `server`=VALUES(`server`),`world`=VALUES(`world`),"
                  + "`x`=VALUES(`x`),`y`=VALUES(`y`),`z`=VALUES(`z`),`yaw`=VALUES(`yaw`),`pitch`=VALUES(`pitch`),"
                  + "`updated_at`=VALUES(`updated_at`)"
                : "INSERT INTO `" + table + "` (`player_uuid`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`updated_at`) "
                  + "VALUES (?,?,?,?,?,?,?,?,?) "
                  + "ON CONFLICT(`player_uuid`) DO UPDATE SET `server`=excluded.`server`,`world`=excluded.`world`,"
                  + "`x`=excluded.`x`,`y`=excluded.`y`,`z`=excluded.`z`,`yaw`=excluded.`yaw`,`pitch`=excluded.`pitch`,"
                  + "`updated_at`=excluded.`updated_at`";

        ServerLocation loc = record.location();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, record.playerUuid().toString());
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
    public Optional<BackLocationRecord> findDeathByPlayer(@NotNull UUID playerUuid) throws SQLException {
        return storage.database().withConnection(conn -> queryDeathByPlayer(conn, playerUuid));
    }

    @NotNull
    public CompletableFuture<Optional<BackLocationRecord>> findDeathByPlayerAsync(@NotNull UUID playerUuid) {
        return storage.supplyAsync(conn -> queryDeathByPlayer(conn, playerUuid));
    }

    private Optional<BackLocationRecord> queryDeathByPlayer(@NotNull Connection conn, @NotNull UUID playerUuid) throws SQLException {
        String sql = "SELECT `player_uuid`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`updated_at` "
                + "FROM `" + storage.table(DEATH_TABLE_BASE) + "` WHERE `player_uuid`=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapDeathRow(rs)) : Optional.empty();
            }
        }
    }

    public boolean deleteDeath(@NotNull UUID playerUuid) throws SQLException {
        return storage.database().withConnection(conn -> executeDeleteDeath(conn, playerUuid));
    }

    @NotNull
    public CompletableFuture<Boolean> deleteDeathAsync(@NotNull UUID playerUuid) {
        return storage.supplyAsync(conn -> executeDeleteDeath(conn, playerUuid));
    }

    private boolean executeDeleteDeath(@NotNull Connection conn, @NotNull UUID playerUuid) throws SQLException {
        String sql = "DELETE FROM `" + storage.table(DEATH_TABLE_BASE) + "` WHERE `player_uuid`=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            return ps.executeUpdate() > 0;
        }
    }

    @NotNull
    private static BackLocationRecord mapRow(@NotNull ResultSet rs) throws SQLException {
        return new BackLocationRecord(
                UUID.fromString(rs.getString("player_uuid")),
                new ServerLocation(
                        rs.getString("server"),
                        rs.getString("world"),
                        rs.getDouble("x"),
                        rs.getDouble("y"),
                        rs.getDouble("z"),
                        rs.getFloat("yaw"),
                        rs.getFloat("pitch")
                ),
                rs.getString("reason"),
                rs.getLong("updated_at")
        );
    }

    @NotNull
    private static BackLocationRecord mapDeathRow(@NotNull ResultSet rs) throws SQLException {
        return new BackLocationRecord(
                UUID.fromString(rs.getString("player_uuid")),
                new ServerLocation(
                        rs.getString("server"),
                        rs.getString("world"),
                        rs.getDouble("x"),
                        rs.getDouble("y"),
                        rs.getDouble("z"),
                        rs.getFloat("yaw"),
                        rs.getFloat("pitch")
                ),
                BackLocationRecord.REASON_DEATH,
                rs.getLong("updated_at")
        );
    }
}
