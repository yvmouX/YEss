package cn.yvmou.yess.module.kit;

import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.database.SchemaMigration;
import cn.yvmou.yess.storage.StorageManager;
import org.jetbrains.annotations.NotNull;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * 跨服礼包数据库仓储（支持 SQLite 与 MySQL 双引擎，事务原子校验冷却与领取次数）。
 */
public final class KitRepository {

    public static final String TABLE_KITS = "kits";
    public static final String TABLE_CLAIMS = "kit_claims";

    public record ClaimRecord(int claimCount, long lastClaimedAt) {
    }

    public enum ClaimStatus {
        SUCCESS,
        ON_COOLDOWN,
        MAX_CLAIMS_REACHED
    }

    public record ClaimAttemptResult(
            @NotNull ClaimStatus status,
            int claimCount,
            int maxClaims,
            long remainingCooldownSeconds,
            long previousLastClaimedAt
    ) {
        public static ClaimAttemptResult success(int newCount, int maxClaims, long previousLastClaimedAt) {
            return new ClaimAttemptResult(ClaimStatus.SUCCESS, newCount, maxClaims, 0L, previousLastClaimedAt);
        }

        public static ClaimAttemptResult onCooldown(int currentCount, int maxClaims, long remainingSeconds) {
            return new ClaimAttemptResult(ClaimStatus.ON_COOLDOWN, currentCount, maxClaims, remainingSeconds, 0L);
        }

        public static ClaimAttemptResult maxClaimsReached(int currentCount, int maxClaims) {
            return new ClaimAttemptResult(ClaimStatus.MAX_CLAIMS_REACHED, currentCount, maxClaims, 0L, 0L);
        }
    }

    private final StorageManager storage;

    public KitRepository(@NotNull StorageManager storage) {
        this.storage = Objects.requireNonNull(storage, "storage must not be null");
    }

    /**
     * 使用 YLib {@link SchemaMigration} 执行兼容 SQLite 与 MySQL 的建表迁移。
     */
    public static void migrate(@NotNull SchemaMigration migration, @NotNull Database database) throws SQLException {
        migration.step(
                1,
                "Create kits and kit_claims tables",
                List.of(
                        "CREATE TABLE IF NOT EXISTS `{prefix}kits` ("
                                + "`kit_name` TEXT NOT NULL PRIMARY KEY,"
                                + "`display_name` TEXT NOT NULL,"
                                + "`permission` TEXT,"
                                + "`cooldown_seconds` INTEGER NOT NULL DEFAULT 0,"
                                + "`max_claims` INTEGER NOT NULL DEFAULT 0,"
                                + "`first_join` INTEGER NOT NULL DEFAULT 0,"
                                + "`items_blob` TEXT NOT NULL,"
                                + "`updated_at` INTEGER NOT NULL"
                                + ")",
                        "CREATE TABLE IF NOT EXISTS `{prefix}kit_claims` ("
                                + "`player_uuid` TEXT NOT NULL,"
                                + "`kit_name` TEXT NOT NULL,"
                                + "`claim_count` INTEGER NOT NULL DEFAULT 0,"
                                + "`last_claimed_at` INTEGER NOT NULL DEFAULT 0,"
                                + "PRIMARY KEY (`player_uuid`, `kit_name`)"
                                + ")",
                        "CREATE INDEX IF NOT EXISTS `idx_{prefix}kit_claims_kit` ON `{prefix}kit_claims` (`kit_name`)"
                ),
                List.of(
                        "CREATE TABLE IF NOT EXISTS `{prefix}kits` ("
                                + "`kit_name` VARCHAR(64) NOT NULL,"
                                + "`display_name` VARCHAR(128) NOT NULL,"
                                + "`permission` VARCHAR(128) NULL,"
                                + "`cooldown_seconds` BIGINT NOT NULL DEFAULT 0,"
                                + "`max_claims` INT NOT NULL DEFAULT 0,"
                                + "`first_join` TINYINT(1) NOT NULL DEFAULT 0,"
                                + "`items_blob` MEDIUMTEXT NOT NULL,"
                                + "`updated_at` BIGINT NOT NULL,"
                                + "PRIMARY KEY (`kit_name`)"
                                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci",
                        "CREATE TABLE IF NOT EXISTS `{prefix}kit_claims` ("
                                + "`player_uuid` VARCHAR(36) NOT NULL,"
                                + "`kit_name` VARCHAR(64) NOT NULL,"
                                + "`claim_count` INT NOT NULL DEFAULT 0,"
                                + "`last_claimed_at` BIGINT NOT NULL DEFAULT 0,"
                                + "PRIMARY KEY (`player_uuid`, `kit_name`),"
                                + "INDEX `idx_yess_kit_claims_kit` (`kit_name`)"
                                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci"
                )
        ).step(
                2,
                "Add auto_equip column to kits table",
                "ALTER TABLE `{prefix}kits` ADD COLUMN `auto_equip` INTEGER NOT NULL DEFAULT 0",
                "ALTER TABLE `{prefix}kits` ADD COLUMN `auto_equip` TINYINT(1) NOT NULL DEFAULT 0"
        ).migrate(database);
    }

    // ==================== 礼包定义 CRUD ====================

    @NotNull
    public Map<String, KitDefinition> findAllKits() throws SQLException {
        String sql = "SELECT `kit_name`,`display_name`,`permission`,`cooldown_seconds`,`max_claims`,`first_join`,`auto_equip`,`items_blob`,`updated_at` "
                + "FROM `" + storage.table(TABLE_KITS) + "` ORDER BY `kit_name` ASC";
        return storage.database().withConnection(conn -> {
            Map<String, KitDefinition> map = new LinkedHashMap<>();
            try (PreparedStatement ps = conn.prepareStatement(sql);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    KitDefinition def = mapKit(rs);
                    map.put(def.name(), def);
                }
            }
            return map;
        });
    }

    @NotNull
    public CompletableFuture<Map<String, KitDefinition>> findAllKitsAsync() {
        return storage.supplyAsync(conn -> {
            String sql = "SELECT `kit_name`,`display_name`,`permission`,`cooldown_seconds`,`max_claims`,`first_join`,`auto_equip`,`items_blob`,`updated_at` "
                    + "FROM `" + storage.table(TABLE_KITS) + "` ORDER BY `kit_name` ASC";
            Map<String, KitDefinition> map = new LinkedHashMap<>();
            try (PreparedStatement ps = conn.prepareStatement(sql);
                 ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    KitDefinition def = mapKit(rs);
                    map.put(def.name(), def);
                }
            }
            return map;
        });
    }

    @NotNull
    public Optional<KitDefinition> findKit(@NotNull String rawName) throws SQLException {
        String name = KitDefinition.normalizeName(rawName);
        String sql = "SELECT `kit_name`,`display_name`,`permission`,`cooldown_seconds`,`max_claims`,`first_join`,`auto_equip`,`items_blob`,`updated_at` "
                + "FROM `" + storage.table(TABLE_KITS) + "` WHERE `kit_name`=?";
        return storage.database().withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, name);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapKit(rs)) : Optional.empty();
                }
            }
        });
    }

    public void saveKit(@NotNull KitDefinition kit) throws SQLException {
        storage.database().execute(conn -> saveKit(conn, kit));
    }

    @NotNull
    public CompletableFuture<Void> saveKitAsync(@NotNull KitDefinition kit) {
        return storage.runAsync(conn -> saveKit(conn, kit));
    }

    private void saveKit(@NotNull Connection conn, @NotNull KitDefinition kit) throws SQLException {
        String table = storage.table(TABLE_KITS);
        String sql = storage.isMysql()
                ? "INSERT INTO `" + table + "` (`kit_name`,`display_name`,`permission`,`cooldown_seconds`,`max_claims`,`first_join`,`auto_equip`,`items_blob`,`updated_at`) "
                  + "VALUES (?,?,?,?,?,?,?,?,?) "
                  + "ON DUPLICATE KEY UPDATE `display_name`=VALUES(`display_name`),`permission`=VALUES(`permission`),"
                  + "`cooldown_seconds`=VALUES(`cooldown_seconds`),`max_claims`=VALUES(`max_claims`),"
                  + "`first_join`=VALUES(`first_join`),`auto_equip`=VALUES(`auto_equip`),`items_blob`=VALUES(`items_blob`),`updated_at`=VALUES(`updated_at`)"
                : "INSERT INTO `" + table + "` (`kit_name`,`display_name`,`permission`,`cooldown_seconds`,`max_claims`,`first_join`,`auto_equip`,`items_blob`,`updated_at`) "
                  + "VALUES (?,?,?,?,?,?,?,?,?) "
                  + "ON CONFLICT(`kit_name`) DO UPDATE SET `display_name`=excluded.`display_name`,`permission`=excluded.`permission`,"
                  + "`cooldown_seconds`=excluded.`cooldown_seconds`,`max_claims`=excluded.`max_claims`,"
                  + "`first_join`=excluded.`first_join`,`auto_equip`=excluded.`auto_equip`,`items_blob`=excluded.`items_blob`,`updated_at`=excluded.`updated_at`";

        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, kit.name());
            ps.setString(2, kit.displayName());
            ps.setString(3, kit.permission());
            ps.setLong(4, kit.cooldownSeconds());
            ps.setInt(5, kit.maxClaims());
            ps.setInt(6, kit.firstJoin() ? 1 : 0);
            ps.setInt(7, kit.autoEquip() ? 1 : 0);
            ps.setString(8, kit.itemsBlob());
            ps.setLong(9, kit.updatedAt());
            ps.executeUpdate();
        }
    }

    public boolean deleteKit(@NotNull String rawName) throws SQLException {
        String name = KitDefinition.normalizeName(rawName);
        return storage.database().inTransaction(conn -> deleteKit(conn, name));
    }

    @NotNull
    public CompletableFuture<Boolean> deleteKitAsync(@NotNull String rawName) {
        String name = KitDefinition.normalizeName(rawName);
        return storage.supplyInTransactionAsync(conn -> deleteKit(conn, name));
    }

    private boolean deleteKit(@NotNull Connection conn, @NotNull String normalizedName) throws SQLException {
        int removed;
        try (PreparedStatement ps = conn.prepareStatement(
                "DELETE FROM `" + storage.table(TABLE_KITS) + "` WHERE `kit_name`=?")) {
            ps.setString(1, normalizedName);
            removed = ps.executeUpdate();
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "DELETE FROM `" + storage.table(TABLE_CLAIMS) + "` WHERE `kit_name`=?")) {
            ps.setString(1, normalizedName);
            ps.executeUpdate();
        }
        return removed > 0;
    }

    // ==================== 领取记录与原子防重领 ====================

    @NotNull
    public Map<String, ClaimRecord> getPlayerClaims(@NotNull UUID playerUuid) throws SQLException {
        return storage.database().withConnection(conn -> getPlayerClaims(conn, playerUuid));
    }

    @NotNull
    public CompletableFuture<Map<String, ClaimRecord>> getPlayerClaimsAsync(@NotNull UUID playerUuid) {
        return storage.supplyAsync(conn -> getPlayerClaims(conn, playerUuid));
    }

    private Map<String, ClaimRecord> getPlayerClaims(@NotNull Connection conn, @NotNull UUID playerUuid) throws SQLException {
        String sql = "SELECT `kit_name`,`claim_count`,`last_claimed_at` FROM `" + storage.table(TABLE_CLAIMS) + "` WHERE `player_uuid`=?";
        Map<String, ClaimRecord> out = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    out.put(rs.getString("kit_name"), new ClaimRecord(rs.getInt("claim_count"), rs.getLong("last_claimed_at")));
                }
            }
        }
        return out;
    }

    /**
     * 在数据库事务中原子校验限次、冷却并写入领取记录（跨服严格防重领）。
     */
    @NotNull
    public ClaimAttemptResult tryClaimAtomic(@NotNull UUID playerUuid, @NotNull KitDefinition kit, long nowMillis) throws SQLException {
        return storage.database().inTransaction(conn -> tryClaimInTx(conn, playerUuid, kit, nowMillis));
    }

    @NotNull
    public CompletableFuture<ClaimAttemptResult> tryClaimAtomicAsync(@NotNull UUID playerUuid, @NotNull KitDefinition kit, long nowMillis) {
        return storage.supplyInTransactionAsync(conn -> tryClaimInTx(conn, playerUuid, kit, nowMillis));
    }

    private ClaimAttemptResult tryClaimInTx(
            @NotNull Connection conn,
            @NotNull UUID playerUuid,
            @NotNull KitDefinition kit,
            long nowMillis
    ) throws SQLException {
        String claimsTable = storage.table(TABLE_CLAIMS);
        String selectSql = "SELECT `claim_count`,`last_claimed_at` FROM `" + claimsTable
                + "` WHERE `player_uuid`=? AND `kit_name`=?"
                + (storage.isMysql() ? " FOR UPDATE" : "");

        int count = 0;
        long lastClaimed = 0L;
        boolean exists = false;
        try (PreparedStatement ps = conn.prepareStatement(selectSql)) {
            ps.setString(1, playerUuid.toString());
            ps.setString(2, kit.name());
            try (ResultSet rs = ps.executeQuery()) {
                if (rs.next()) {
                    exists = true;
                    count = rs.getInt("claim_count");
                    lastClaimed = rs.getLong("last_claimed_at");
                }
            }
        }

        if (kit.maxClaims() > 0 && count >= kit.maxClaims()) {
            return ClaimAttemptResult.maxClaimsReached(count, kit.maxClaims());
        }
        if (kit.cooldownSeconds() > 0L && lastClaimed > 0L) {
            long unlockAt = lastClaimed + kit.cooldownSeconds() * 1000L;
            if (nowMillis < unlockAt) {
                long remainingSec = (unlockAt - nowMillis + 999L) / 1000L;
                return ClaimAttemptResult.onCooldown(count, kit.maxClaims(), remainingSec);
            }
        }

        int newCount = count + 1;
        if (exists) {
            try (PreparedStatement ps = conn.prepareStatement(
                    "UPDATE `" + claimsTable + "` SET `claim_count`=?, `last_claimed_at`=? WHERE `player_uuid`=? AND `kit_name`=?")) {
                ps.setInt(1, newCount);
                ps.setLong(2, nowMillis);
                ps.setString(3, playerUuid.toString());
                ps.setString(4, kit.name());
                ps.executeUpdate();
            }
        } else {
            try (PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO `" + claimsTable + "` (`player_uuid`,`kit_name`,`claim_count`,`last_claimed_at`) VALUES (?,?,?,?)")) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, kit.name());
                ps.setInt(3, newCount);
                ps.setLong(4, nowMillis);
                ps.executeUpdate();
            }
        }
        return ClaimAttemptResult.success(newCount, kit.maxClaims(), lastClaimed);
    }

    /**
     * 原子领取首次入服礼包：借助复合主键 {@code (player_uuid, kit_name)} 去重，
     * 绝不因玩家多次切服或并发登录重复发放。
     *
     * @return 若本次为全网首次成功登记则返回 {@code true}，已领过则返回 {@code false}
     */
    public boolean tryClaimFirstJoinAtomic(@NotNull UUID playerUuid, @NotNull String rawKitName, long nowMillis) throws SQLException {
        String kitName = KitDefinition.normalizeName(rawKitName);
        return storage.database().inTransaction(conn -> tryClaimFirstJoinInTx(conn, playerUuid, kitName, nowMillis));
    }

    @NotNull
    public CompletableFuture<Boolean> tryClaimFirstJoinAtomicAsync(@NotNull UUID playerUuid, @NotNull String rawKitName, long nowMillis) {
        String kitName = KitDefinition.normalizeName(rawKitName);
        return storage.supplyInTransactionAsync(conn -> tryClaimFirstJoinInTx(conn, playerUuid, kitName, nowMillis));
    }

    private boolean tryClaimFirstJoinInTx(
            @NotNull Connection conn,
            @NotNull UUID playerUuid,
            @NotNull String normalizedKitName,
            long nowMillis
    ) throws SQLException {
        String claimsTable = storage.table(TABLE_CLAIMS);
        String sql = storage.isMysql()
                ? "INSERT IGNORE INTO `" + claimsTable + "` (`player_uuid`,`kit_name`,`claim_count`,`last_claimed_at`) VALUES (?,?,1,?)"
                : "INSERT OR IGNORE INTO `" + claimsTable + "` (`player_uuid`,`kit_name`,`claim_count`,`last_claimed_at`) VALUES (?,?,1,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            ps.setString(2, normalizedKitName);
            ps.setLong(3, nowMillis);
            return ps.executeUpdate() > 0;
        }
    }

    /**
     * 若发放物品前玩家意外掉线，安全回滚该次领取计数与时间戳。
     */
    @NotNull
    public CompletableFuture<Void> rollbackClaimAsync(@NotNull UUID playerUuid, @NotNull String rawKitName, long previousLastClaimedAt) {
        String kitName = KitDefinition.normalizeName(rawKitName);
        return storage.supplyInTransactionAsync(conn -> {
            String claimsTable = storage.table(TABLE_CLAIMS);
            int currentCount = 0;
            try (PreparedStatement ps = conn.prepareStatement(
                    "SELECT `claim_count` FROM `" + claimsTable + "` WHERE `player_uuid`=? AND `kit_name`=?")) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, kitName);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        currentCount = rs.getInt("claim_count");
                    }
                }
            }
            if (currentCount <= 1) {
                try (PreparedStatement del = conn.prepareStatement(
                        "DELETE FROM `" + claimsTable + "` WHERE `player_uuid`=? AND `kit_name`=?")) {
                    del.setString(1, playerUuid.toString());
                    del.setString(2, kitName);
                    del.executeUpdate();
                }
            } else {
                try (PreparedStatement upd = conn.prepareStatement(
                        "UPDATE `" + claimsTable + "` SET `claim_count`=?, `last_claimed_at`=? WHERE `player_uuid`=? AND `kit_name`=?")) {
                    upd.setInt(1, currentCount - 1);
                    upd.setLong(2, previousLastClaimedAt);
                    upd.setString(3, playerUuid.toString());
                    upd.setString(4, kitName);
                    upd.executeUpdate();
                }
            }
            return null;
        });
    }

    private static KitDefinition mapKit(@NotNull ResultSet rs) throws SQLException {
        return new KitDefinition(
                rs.getString("kit_name"),
                rs.getString("display_name"),
                rs.getString("permission"),
                rs.getLong("cooldown_seconds"),
                rs.getInt("max_claims"),
                rs.getInt("first_join") != 0,
                rs.getInt("auto_equip") != 0,
                rs.getString("items_blob"),
                rs.getLong("updated_at")
        );
    }
}
