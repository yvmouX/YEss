package cn.yvmou.yess.module.flight;

import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.database.SchemaMigration;
import cn.yvmou.yess.storage.StorageManager;
import org.jetbrains.annotations.NotNull;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * {@code flight} 模块数据访问层（严格兼容 SQLite 与 MySQL 双引擎）。
 * <p>
 * 托管数据表：{@code {prefix}flight_energy}。
 * </p>
 */
public final class FlightRepository {

    public static final String TABLE_FLIGHT_ENERGY = "flight_energy";

    private final StorageManager storage;

    public FlightRepository(@NotNull StorageManager storage) {
        this.storage = Objects.requireNonNull(storage, "storage must not be null");
    }

    public static void migrate(@NotNull SchemaMigration migration, @NotNull Database database) throws SQLException {
        migration
                .step(1, "Create flight_energy table",
                        "CREATE TABLE IF NOT EXISTS `{prefix}flight_energy` ("
                                + "`player_uuid` VARCHAR(36) NOT NULL PRIMARY KEY,"
                                + "`daily_energy` DOUBLE NOT NULL,"
                                + "`extra_energy` DOUBLE NOT NULL,"
                                + "`last_reset_day` VARCHAR(16) NOT NULL,"
                                + "`fly_enabled` BOOLEAN NOT NULL DEFAULT 0,"
                                + "`bar_mode` VARCHAR(16) NOT NULL,"
                                + "`total_flown_seconds` BIGINT NOT NULL DEFAULT 0,"
                                + "`updated_at` BIGINT NOT NULL"
                                + ")",
                        "CREATE TABLE IF NOT EXISTS `{prefix}flight_energy` ("
                                + "`player_uuid` VARCHAR(36) NOT NULL,"
                                + "`daily_energy` DOUBLE NOT NULL,"
                                + "`extra_energy` DOUBLE NOT NULL,"
                                + "`last_reset_day` VARCHAR(16) NOT NULL,"
                                + "`fly_enabled` BOOLEAN NOT NULL DEFAULT 0,"
                                + "`bar_mode` VARCHAR(16) NOT NULL,"
                                + "`total_flown_seconds` BIGINT NOT NULL DEFAULT 0,"
                                + "`updated_at` BIGINT NOT NULL,"
                                + "PRIMARY KEY (`player_uuid`)"
                                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci"
                )
                .migrate(database);
    }

    @NotNull
    public Optional<FlightRecord> find(@NotNull UUID playerUuid) throws SQLException {
        return storage.database().withConnection(conn -> queryByUuid(conn, playerUuid));
    }

    @NotNull
    public CompletableFuture<Optional<FlightRecord>> findAsync(@NotNull UUID playerUuid) {
        return storage.supplyAsync(conn -> queryByUuid(conn, playerUuid));
    }

    public void upsert(@NotNull FlightRecord record) throws SQLException {
        storage.database().execute(conn -> upsertWithConn(conn, record));
    }

    @NotNull
    public CompletableFuture<Void> upsertAsync(@NotNull FlightRecord record) {
        return storage.runAsync(conn -> upsertWithConn(conn, record));
    }

    public void upsertBatch(@NotNull Collection<FlightRecord> records) throws SQLException {
        if (records.isEmpty()) {
            return;
        }
        List<FlightRecord> snapshot = List.copyOf(records);
        storage.database().inTransaction(conn -> {
            for (FlightRecord rec : snapshot) {
                upsertWithConn(conn, rec);
            }
            return null;
        });
    }

    @NotNull
    public CompletableFuture<Void> upsertBatchAsync(@NotNull Collection<FlightRecord> records) {
        if (records.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        List<FlightRecord> snapshot = List.copyOf(records);
        return storage.supplyInTransactionAsync(conn -> {
            for (FlightRecord rec : snapshot) {
                upsertWithConn(conn, rec);
            }
            return null;
        }).thenApply(ignored -> null);
    }

    public boolean delete(@NotNull UUID playerUuid) throws SQLException {
        String sql = "DELETE FROM `" + storage.table(TABLE_FLIGHT_ENERGY) + "` WHERE `player_uuid`=?";
        return storage.database().withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                return ps.executeUpdate() > 0;
            }
        });
    }

    private Optional<FlightRecord> queryByUuid(@NotNull Connection conn, @NotNull UUID playerUuid) throws SQLException {
        String sql = "SELECT `player_uuid`,`daily_energy`,`extra_energy`,`last_reset_day`,`fly_enabled`,`bar_mode`,`total_flown_seconds`,`updated_at` "
                + "FROM `" + storage.table(TABLE_FLIGHT_ENERGY) + "` WHERE `player_uuid`=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapRecord(rs)) : Optional.empty();
            }
        }
    }

    private void upsertWithConn(@NotNull Connection conn, @NotNull FlightRecord record) throws SQLException {
        String table = storage.table(TABLE_FLIGHT_ENERGY);
        String sql = storage.isMysql()
                ? "INSERT INTO `" + table + "` (`player_uuid`,`daily_energy`,`extra_energy`,`last_reset_day`,`fly_enabled`,`bar_mode`,`total_flown_seconds`,`updated_at`) "
                  + "VALUES (?,?,?,?,?,?,?,?) "
                  + "ON DUPLICATE KEY UPDATE "
                  + "`daily_energy`=VALUES(`daily_energy`),"
                  + "`extra_energy`=VALUES(`extra_energy`),"
                  + "`last_reset_day`=VALUES(`last_reset_day`),"
                  + "`fly_enabled`=VALUES(`fly_enabled`),"
                  + "`bar_mode`=VALUES(`bar_mode`),"
                  + "`total_flown_seconds`=VALUES(`total_flown_seconds`),"
                  + "`updated_at`=VALUES(`updated_at`)"
                : "INSERT INTO `" + table + "` (`player_uuid`,`daily_energy`,`extra_energy`,`last_reset_day`,`fly_enabled`,`bar_mode`,`total_flown_seconds`,`updated_at`) "
                  + "VALUES (?,?,?,?,?,?,?,?) "
                  + "ON CONFLICT(`player_uuid`) DO UPDATE SET "
                  + "`daily_energy`=excluded.`daily_energy`,"
                  + "`extra_energy`=excluded.`extra_energy`,"
                  + "`last_reset_day`=excluded.`last_reset_day`,"
                  + "`fly_enabled`=excluded.`fly_enabled`,"
                  + "`bar_mode`=excluded.`bar_mode`,"
                  + "`total_flown_seconds`=excluded.`total_flown_seconds`,"
                  + "`updated_at`=excluded.`updated_at`";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, record.playerUuid().toString());
            ps.setDouble(2, record.dailyEnergy());
            ps.setDouble(3, record.extraEnergy());
            ps.setString(4, record.lastResetDay());
            ps.setBoolean(5, record.flyEnabled());
            ps.setString(6, record.barMode().name());
            ps.setLong(7, record.totalFlownSeconds());
            ps.setLong(8, record.updatedAt());
            ps.executeUpdate();
        }
    }

    @NotNull
    private static FlightRecord mapRecord(@NotNull ResultSet rs) throws SQLException {
        return new FlightRecord(
                UUID.fromString(rs.getString("player_uuid")),
                rs.getDouble("daily_energy"),
                rs.getDouble("extra_energy"),
                rs.getString("last_reset_day"),
                rs.getBoolean("fly_enabled"),
                FlightConfig.DisplayMode.parse(rs.getString("bar_mode"), FlightConfig.DisplayMode.BOSS_BAR),
                rs.getLong("total_flown_seconds"),
                rs.getLong("updated_at")
        );
    }
}
