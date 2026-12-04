package cn.yvmou.yess.module.moderation;

import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.database.SchemaMigration;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.sql.Types;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * {@code {prefix}punishments} 持久化仓库（SQLite 与 MySQL 双引擎兼容）。
 */
public final class PunishmentRepository {

    public static final String TABLE_BASE = "punishments";
    public static final String REVOKED_BY_EXPIRED = "EXPIRED";
    public static final String REVOKED_BY_REPLACED = "REPLACED";

    private final Database database;

    public PunishmentRepository(@NotNull Database database) {
        this.database = Objects.requireNonNull(database, "database must not be null");
    }

    /**
     * 通过 YLib {@link SchemaMigration} 幂等建表与建索引（兼容 SQLite 与 MySQL）。
     */
    public void initSchema(@NotNull SchemaMigration migration) throws SQLException {
        List<String> sqliteStmts = List.of(
                "CREATE TABLE IF NOT EXISTS `{prefix}punishments` ("
                        + "`id` INTEGER PRIMARY KEY AUTOINCREMENT,"
                        + "`type` VARCHAR(16) NOT NULL,"
                        + "`target_uuid` VARCHAR(36) NOT NULL,"
                        + "`target_name` VARCHAR(32) NOT NULL,"
                        + "`actor_uuid` VARCHAR(36),"
                        + "`actor_name` VARCHAR(32) NOT NULL,"
                        + "`reason` TEXT NOT NULL,"
                        + "`created_at` BIGINT NOT NULL,"
                        + "`expires_at` BIGINT NOT NULL,"
                        + "`active` BOOLEAN NOT NULL DEFAULT 1,"
                        + "`revoked_by` VARCHAR(64),"
                        + "`revoked_at` BIGINT"
                        + ")",
                "CREATE INDEX IF NOT EXISTS `idx_{prefix}punishments_target_type_active` "
                        + "ON `{prefix}punishments` (`target_uuid`, `type`, `active`)",
                "CREATE INDEX IF NOT EXISTS `idx_{prefix}punishments_target_created` "
                        + "ON `{prefix}punishments` (`target_uuid`, `created_at`)"
        );

        List<String> mysqlStmts = List.of(
                "CREATE TABLE IF NOT EXISTS `{prefix}punishments` ("
                        + "`id` BIGINT AUTO_INCREMENT PRIMARY KEY,"
                        + "`type` VARCHAR(16) NOT NULL,"
                        + "`target_uuid` VARCHAR(36) NOT NULL,"
                        + "`target_name` VARCHAR(32) NOT NULL,"
                        + "`actor_uuid` VARCHAR(36) NULL,"
                        + "`actor_name` VARCHAR(32) NOT NULL,"
                        + "`reason` TEXT NOT NULL,"
                        + "`created_at` BIGINT NOT NULL,"
                        + "`expires_at` BIGINT NOT NULL,"
                        + "`active` BOOLEAN NOT NULL DEFAULT 1,"
                        + "`revoked_by` VARCHAR(64) NULL,"
                        + "`revoked_at` BIGINT NULL,"
                        + "INDEX `idx_{prefix}punishments_target_type_active` (`target_uuid`, `type`, `active`),"
                        + "INDEX `idx_{prefix}punishments_target_created` (`target_uuid`, `created_at`)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci"
        );

        migration.step(1, "Create punishments table and indexes", sqliteStmts, mysqlStmts)
                .migrate(database);
    }

    @NotNull
    public String tableName() {
        return database.table(TABLE_BASE);
    }

    /**
     * 插入一条新处罚记录（适用于 WARN / KICK 审计或直接插入）。
     */
    @NotNull
    public PunishmentRecord insert(
            @NotNull PunishmentType type,
            @NotNull UUID targetUuid,
            @NotNull String targetName,
            @Nullable UUID actorUuid,
            @NotNull String actorName,
            @NotNull String reason,
            long createdAt,
            long expiresAt,
            boolean active
    ) throws SQLException {
        return database.withConnection(conn ->
                insertInternal(conn, type, targetUuid, targetName, actorUuid, actorName, reason, createdAt, expiresAt, active));
    }

    /**
     * 在事务中先失效同类型旧有效处罚再插入新处罚（适用于 BAN / MUTE，确保同一玩家同类型仅保留一条生效记录）。
     */
    @NotNull
    public PunishmentRecord issueExclusive(
            @NotNull PunishmentType type,
            @NotNull UUID targetUuid,
            @NotNull String targetName,
            @Nullable UUID actorUuid,
            @NotNull String actorName,
            @NotNull String reason,
            long createdAt,
            long expiresAt
    ) throws SQLException {
        String deactivateSql = "UPDATE `" + tableName() + "` "
                + "SET `active`=?, `revoked_by`=?, `revoked_at`=? "
                + "WHERE `target_uuid`=? AND `type`=? AND `active`=?";
        return database.inTransaction(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(deactivateSql)) {
                ps.setBoolean(1, false);
                ps.setString(2, REVOKED_BY_REPLACED);
                ps.setLong(3, createdAt);
                ps.setString(4, targetUuid.toString());
                ps.setString(5, type.name());
                ps.setBoolean(6, true);
                ps.executeUpdate();
            }
            return insertInternal(conn, type, targetUuid, targetName, actorUuid, actorName, reason, createdAt, expiresAt, true);
        });
    }

    /**
     * 查询玩家当前生效中的指定类型处罚；若已过到期时间，则自动标记为失效并返回空。
     */
    @NotNull
    public Optional<PunishmentRecord> findActive(
            @NotNull UUID targetUuid,
            @NotNull PunishmentType type,
            long nowMillis
    ) throws SQLException {
        String sql = "SELECT `id`,`type`,`target_uuid`,`target_name`,`actor_uuid`,`actor_name`,"
                + "`reason`,`created_at`,`expires_at`,`active`,`revoked_by`,`revoked_at` "
                + "FROM `" + tableName() + "` "
                + "WHERE `target_uuid`=? AND `type`=? AND `active`=? "
                + "ORDER BY `id` DESC LIMIT 1";

        return database.withConnection(conn -> {
            PunishmentRecord found = null;
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, targetUuid.toString());
                ps.setString(2, type.name());
                ps.setBoolean(3, true);
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        found = mapRow(rs);
                    }
                }
            }
            if (found == null) {
                return Optional.empty();
            }
            if (found.isExpired(nowMillis)) {
                markExpiredInternal(conn, found.id(), nowMillis);
                return Optional.empty();
            }
            return Optional.of(found);
        });
    }

    /**
     * 撤销玩家指定类型的所有当前生效处罚，返回实际被撤销的记录条数。
     */
    public int revokeActive(
            @NotNull UUID targetUuid,
            @NotNull PunishmentType type,
            @NotNull String revokedBy,
            long revokedAt
    ) throws SQLException {
        String sql = "UPDATE `" + tableName() + "` "
                + "SET `active`=?, `revoked_by`=?, `revoked_at`=? "
                + "WHERE `target_uuid`=? AND `type`=? AND `active`=?";
        return database.withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setBoolean(1, false);
                ps.setString(2, revokedBy);
                ps.setLong(3, revokedAt);
                ps.setString(4, targetUuid.toString());
                ps.setString(5, type.name());
                ps.setBoolean(6, true);
                return ps.executeUpdate();
            }
        });
    }

    /**
     * 将单条已过期记录标记为失效。
     */
    public void markExpired(long id, long nowMillis) throws SQLException {
        database.execute(conn -> markExpiredInternal(conn, id, nowMillis));
    }

    /**
     * 按时间倒序查询玩家的全部处罚历史（含封禁/禁言/警告/踢出）。
     */
    @NotNull
    public List<PunishmentRecord> findHistory(@NotNull UUID targetUuid, int limit) throws SQLException {
        int safeLimit = Math.max(1, Math.min(200, limit));
        String sql = "SELECT `id`,`type`,`target_uuid`,`target_name`,`actor_uuid`,`actor_name`,"
                + "`reason`,`created_at`,`expires_at`,`active`,`revoked_by`,`revoked_at` "
                + "FROM `" + tableName() + "` "
                + "WHERE `target_uuid`=? "
                + "ORDER BY `created_at` DESC, `id` DESC LIMIT ?";

        return database.withConnection(conn -> {
            List<PunishmentRecord> out = new ArrayList<>();
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, targetUuid.toString());
                ps.setInt(2, safeLimit);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(mapRow(rs));
                    }
                }
            }
            return out;
        });
    }

    private PunishmentRecord insertInternal(
            Connection conn,
            PunishmentType type,
            UUID targetUuid,
            String targetName,
            @Nullable UUID actorUuid,
            String actorName,
            String reason,
            long createdAt,
            long expiresAt,
            boolean active
    ) throws SQLException {
        String sql = "INSERT INTO `" + tableName() + "` "
                + "(`type`,`target_uuid`,`target_name`,`actor_uuid`,`actor_name`,`reason`,`created_at`,`expires_at`,`active`,`revoked_by`,`revoked_at`) "
                + "VALUES (?,?,?,?,?,?,?,?,?,?,?)";
        long generatedId = -1L;
        try (PreparedStatement ps = conn.prepareStatement(sql, Statement.RETURN_GENERATED_KEYS)) {
            ps.setString(1, type.name());
            ps.setString(2, targetUuid.toString());
            ps.setString(3, targetName);
            if (actorUuid == null) {
                ps.setNull(4, Types.VARCHAR);
            } else {
                ps.setString(4, actorUuid.toString());
            }
            ps.setString(5, actorName);
            ps.setString(6, reason);
            ps.setLong(7, createdAt);
            ps.setLong(8, expiresAt);
            ps.setBoolean(9, active);
            ps.setNull(10, Types.VARCHAR);
            ps.setNull(11, Types.BIGINT);
            ps.executeUpdate();

            try (ResultSet keys = ps.getGeneratedKeys()) {
                if (keys.next()) {
                    generatedId = keys.getLong(1);
                }
            }
        }
        return new PunishmentRecord(
                generatedId, type, targetUuid, targetName, actorUuid, actorName,
                reason, createdAt, expiresAt, active, null, null
        );
    }

    private void markExpiredInternal(Connection conn, long id, long nowMillis) throws SQLException {
        String sql = "UPDATE `" + tableName() + "` SET `active`=?, `revoked_by`=?, `revoked_at`=? WHERE `id`=? AND `active`=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setBoolean(1, false);
            ps.setString(2, REVOKED_BY_EXPIRED);
            ps.setLong(3, nowMillis);
            ps.setLong(4, id);
            ps.setBoolean(5, true);
            ps.executeUpdate();
        }
    }

    private static PunishmentRecord mapRow(ResultSet rs) throws SQLException {
        String actorUuidRaw = rs.getString("actor_uuid");
        UUID actorUuid = (actorUuidRaw == null || actorUuidRaw.isBlank()) ? null : UUID.fromString(actorUuidRaw);
        long revokedAtVal = rs.getLong("revoked_at");
        Long revokedAt = rs.wasNull() ? null : revokedAtVal;
        return new PunishmentRecord(
                rs.getLong("id"),
                PunishmentType.valueOf(rs.getString("type")),
                UUID.fromString(rs.getString("target_uuid")),
                rs.getString("target_name"),
                actorUuid,
                rs.getString("actor_name"),
                rs.getString("reason"),
                rs.getLong("created_at"),
                rs.getLong("expires_at"),
                rs.getBoolean("active"),
                rs.getString("revoked_by"),
                revokedAt
        );
    }
}
