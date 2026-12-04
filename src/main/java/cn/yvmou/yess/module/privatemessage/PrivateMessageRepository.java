package cn.yvmou.yess.module.privatemessage;

import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.database.SchemaMigration;
import cn.yvmou.yess.storage.StorageManager;
import org.jetbrains.annotations.NotNull;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * {@code private-message} 模块持久化仓储，管理 {@code {prefix}ignores} 屏蔽表（兼容 SQLite 与 MySQL）。
 */
public final class PrivateMessageRepository {

    public static final String TABLE_IGNORES = "ignores";

    private final StorageManager storage;

    public PrivateMessageRepository(@NotNull StorageManager storage) {
        this.storage = Objects.requireNonNull(storage, "storage must not be null");
    }

    /**
     * 通过 YLib {@link SchemaMigration} 幂等初始化 {@code {prefix}ignores} 表（兼容 SQLite 与 MySQL）。
     */
    public static void migrate(@NotNull SchemaMigration migration, @NotNull Database database) throws SQLException {
        List<String> sqlite = List.of(
                "CREATE TABLE IF NOT EXISTS `{prefix}ignores` ("
                        + "`player_uuid` VARCHAR(36) NOT NULL,"
                        + "`target_uuid` VARCHAR(36) NOT NULL,"
                        + "`created_at` BIGINT NOT NULL,"
                        + "PRIMARY KEY (`player_uuid`, `target_uuid`)"
                        + ")",
                "CREATE INDEX IF NOT EXISTS `idx_{prefix}ignores_target` ON `{prefix}ignores` (`target_uuid`)"
        );
        List<String> mysql = List.of(
                "CREATE TABLE IF NOT EXISTS `{prefix}ignores` ("
                        + "`player_uuid` VARCHAR(36) NOT NULL,"
                        + "`target_uuid` VARCHAR(36) NOT NULL,"
                        + "`created_at` BIGINT NOT NULL,"
                        + "PRIMARY KEY (`player_uuid`, `target_uuid`),"
                        + "INDEX `idx_{prefix}ignores_target` (`target_uuid`)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci"
        );
        migration.step(1, "Create ignores table", sqlite, mysql).migrate(database);
    }

    public boolean addIgnore(@NotNull UUID playerUuid, @NotNull UUID targetUuid, long nowMillis) throws SQLException {
        String table = storage.table(TABLE_IGNORES);
        String sql = storage.isMysql()
                ? "INSERT IGNORE INTO `" + table + "` (`player_uuid`, `target_uuid`, `created_at`) VALUES (?, ?, ?)"
                : "INSERT OR IGNORE INTO `" + table + "` (`player_uuid`, `target_uuid`, `created_at`) VALUES (?, ?, ?)";
        return storage.database().withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, targetUuid.toString());
                ps.setLong(3, nowMillis);
                return ps.executeUpdate() > 0;
            }
        });
    }

    @NotNull
    public CompletableFuture<Boolean> addIgnoreAsync(@NotNull UUID playerUuid, @NotNull UUID targetUuid) {
        long now = System.currentTimeMillis();
        return storage.supplyAsync(conn -> {
            String table = storage.table(TABLE_IGNORES);
            String sql = storage.isMysql()
                    ? "INSERT IGNORE INTO `" + table + "` (`player_uuid`, `target_uuid`, `created_at`) VALUES (?, ?, ?)"
                    : "INSERT OR IGNORE INTO `" + table + "` (`player_uuid`, `target_uuid`, `created_at`) VALUES (?, ?, ?)";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, targetUuid.toString());
                ps.setLong(3, now);
                return ps.executeUpdate() > 0;
            }
        });
    }

    public boolean removeIgnore(@NotNull UUID playerUuid, @NotNull UUID targetUuid) throws SQLException {
        String sql = "DELETE FROM `" + storage.table(TABLE_IGNORES) + "` WHERE `player_uuid`=? AND `target_uuid`=?";
        return storage.database().withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, targetUuid.toString());
                return ps.executeUpdate() > 0;
            }
        });
    }

    @NotNull
    public CompletableFuture<Boolean> removeIgnoreAsync(@NotNull UUID playerUuid, @NotNull UUID targetUuid) {
        return storage.supplyAsync(conn -> {
            String sql = "DELETE FROM `" + storage.table(TABLE_IGNORES) + "` WHERE `player_uuid`=? AND `target_uuid`=?";
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, targetUuid.toString());
                return ps.executeUpdate() > 0;
            }
        });
    }

    /**
     * 原子切换屏蔽状态：若已屏蔽则取消并返回 {@code false}；若未屏蔽则新增并返回 {@code true}。
     */
    public boolean toggleIgnore(@NotNull UUID playerUuid, @NotNull UUID targetUuid, long nowMillis) throws SQLException {
        String table = storage.table(TABLE_IGNORES);
        return storage.database().inTransaction(conn -> {
            try (PreparedStatement del = conn.prepareStatement(
                    "DELETE FROM `" + table + "` WHERE `player_uuid`=? AND `target_uuid`=?")) {
                del.setString(1, playerUuid.toString());
                del.setString(2, targetUuid.toString());
                if (del.executeUpdate() > 0) {
                    return false;
                }
            }
            try (PreparedStatement ins = conn.prepareStatement(
                    "INSERT INTO `" + table + "` (`player_uuid`, `target_uuid`, `created_at`) VALUES (?, ?, ?)")) {
                ins.setString(1, playerUuid.toString());
                ins.setString(2, targetUuid.toString());
                ins.setLong(3, nowMillis);
                ins.executeUpdate();
                return true;
            }
        });
    }

    @NotNull
    public CompletableFuture<Boolean> toggleIgnoreAsync(@NotNull UUID playerUuid, @NotNull UUID targetUuid) {
        long now = System.currentTimeMillis();
        String table = storage.table(TABLE_IGNORES);
        return storage.supplyInTransactionAsync(conn -> {
            try (PreparedStatement del = conn.prepareStatement(
                    "DELETE FROM `" + table + "` WHERE `player_uuid`=? AND `target_uuid`=?")) {
                del.setString(1, playerUuid.toString());
                del.setString(2, targetUuid.toString());
                if (del.executeUpdate() > 0) {
                    return false;
                }
            }
            try (PreparedStatement ins = conn.prepareStatement(
                    "INSERT INTO `" + table + "` (`player_uuid`, `target_uuid`, `created_at`) VALUES (?, ?, ?)")) {
                ins.setString(1, playerUuid.toString());
                ins.setString(2, targetUuid.toString());
                ins.setLong(3, now);
                ins.executeUpdate();
                return true;
            }
        });
    }

    public boolean isIgnoring(@NotNull UUID playerUuid, @NotNull UUID targetUuid) throws SQLException {
        String sql = "SELECT 1 FROM `" + storage.table(TABLE_IGNORES) + "` WHERE `player_uuid`=? AND `target_uuid`=? LIMIT 1";
        return storage.database().withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, targetUuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next();
                }
            }
        });
    }

    @NotNull
    public Set<UUID> listIgnored(@NotNull UUID playerUuid) throws SQLException {
        String sql = "SELECT `target_uuid` FROM `" + storage.table(TABLE_IGNORES)
                + "` WHERE `player_uuid`=? ORDER BY `created_at` ASC";
        return storage.database().withConnection(conn -> {
            Set<UUID> result = new LinkedHashSet<>();
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        result.add(UUID.fromString(rs.getString("target_uuid")));
                    }
                }
            }
            return result;
        });
    }

    @NotNull
    public CompletableFuture<Set<UUID>> listIgnoredAsync(@NotNull UUID playerUuid) {
        return storage.supplyAsync(conn -> {
            String sql = "SELECT `target_uuid` FROM `" + storage.table(TABLE_IGNORES)
                    + "` WHERE `player_uuid`=? ORDER BY `created_at` ASC";
            Set<UUID> result = new LinkedHashSet<>();
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        result.add(UUID.fromString(rs.getString("target_uuid")));
                    }
                }
            }
            return result;
        });
    }
}
