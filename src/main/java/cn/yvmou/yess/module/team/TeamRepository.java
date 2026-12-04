package cn.yvmou.yess.module.team;

import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.database.SchemaMigration;
import cn.yvmou.yess.storage.StorageManager;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * {@code team} 模块持久化仓储，管理 {@code {prefix}teams} 与 {@code {prefix}team_members}（兼容 SQLite 与 MySQL）。
 * <p>
 * 全链路使用 UUID 主键（{@code team_id}、{@code leader_uuid}、{@code player_uuid}），
 * 所有涉及多表状态变更的操作均在数据库事务内原子完成。
 * </p>
 */
public final class TeamRepository {

    public static final String TABLE_TEAMS = "teams";
    public static final String TABLE_MEMBERS = "team_members";

    public enum OpStatus {
        OK,
        ALREADY_IN_TEAM,
        NAME_TAKEN,
        TEAM_NOT_FOUND,
        TEAM_FULL,
        NOT_LEADER,
        NOT_MEMBER,
        TARGET_NOT_MEMBER
    }

    public record OpResult(@NotNull OpStatus status, @Nullable TeamData team) {
        public boolean isOk() {
            return status == OpStatus.OK;
        }
    }

    private final StorageManager storage;

    public TeamRepository(@NotNull StorageManager storage) {
        this.storage = Objects.requireNonNull(storage, "storage must not be null");
    }

    /**
     * 通过 YLib {@link SchemaMigration} 幂等初始化 {@code {prefix}teams} 与 {@code {prefix}team_members} 表。
     */
    public static void migrate(@NotNull SchemaMigration migration, @NotNull Database database) throws SQLException {
        List<String> sqlite = List.of(
                "CREATE TABLE IF NOT EXISTS `{prefix}teams` ("
                        + "`team_id` VARCHAR(36) PRIMARY KEY,"
                        + "`name` VARCHAR(32) NOT NULL UNIQUE,"
                        + "`leader_uuid` VARCHAR(36) NOT NULL,"
                        + "`friendly_fire` BOOLEAN NOT NULL DEFAULT 0,"
                        + "`created_at` BIGINT NOT NULL"
                        + ")",
                "CREATE INDEX IF NOT EXISTS `idx_{prefix}teams_leader` ON `{prefix}teams` (`leader_uuid`)",
                "CREATE TABLE IF NOT EXISTS `{prefix}team_members` ("
                        + "`team_id` VARCHAR(36) NOT NULL,"
                        + "`player_uuid` VARCHAR(36) NOT NULL,"
                        + "`role` VARCHAR(16) NOT NULL,"
                        + "`joined_at` BIGINT NOT NULL,"
                        + "PRIMARY KEY (`team_id`, `player_uuid`)"
                        + ")",
                "CREATE UNIQUE INDEX IF NOT EXISTS `uk_{prefix}team_members_player` ON `{prefix}team_members` (`player_uuid`)"
        );

        List<String> mysql = List.of(
                "CREATE TABLE IF NOT EXISTS `{prefix}teams` ("
                        + "`team_id` VARCHAR(36) NOT NULL,"
                        + "`name` VARCHAR(32) NOT NULL,"
                        + "`leader_uuid` VARCHAR(36) NOT NULL,"
                        + "`friendly_fire` BOOLEAN NOT NULL DEFAULT FALSE,"
                        + "`created_at` BIGINT NOT NULL,"
                        + "PRIMARY KEY (`team_id`),"
                        + "UNIQUE KEY `uk_{prefix}teams_name` (`name`),"
                        + "INDEX `idx_{prefix}teams_leader` (`leader_uuid`)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci",
                "CREATE TABLE IF NOT EXISTS `{prefix}team_members` ("
                        + "`team_id` VARCHAR(36) NOT NULL,"
                        + "`player_uuid` VARCHAR(36) NOT NULL,"
                        + "`role` VARCHAR(16) NOT NULL,"
                        + "`joined_at` BIGINT NOT NULL,"
                        + "PRIMARY KEY (`team_id`, `player_uuid`),"
                        + "UNIQUE KEY `uk_{prefix}team_members_player` (`player_uuid`)"
                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci"
        );

        migration.step(1, "Create teams and team_members tables", sqlite, mysql).migrate(database);
    }

    // =========================================================================
    // 事务写操作（同步版供测试与事务内复用 + 异步版供运行期调用）
    // =========================================================================

    @NotNull
    public OpResult createTeam(@NotNull String name, @NotNull UUID leaderUuid, boolean defaultFriendlyFire, long nowMillis) throws SQLException {
        return storage.database().inTransaction(conn -> createTeamInTx(conn, name, leaderUuid, defaultFriendlyFire, nowMillis));
    }

    @NotNull
    public CompletableFuture<OpResult> createTeamAsync(@NotNull String name, @NotNull UUID leaderUuid, boolean defaultFriendlyFire) {
        long now = System.currentTimeMillis();
        return storage.supplyInTransactionAsync(conn -> createTeamInTx(conn, name, leaderUuid, defaultFriendlyFire, now));
    }

    private OpResult createTeamInTx(Connection conn, String name, UUID leaderUuid, boolean defaultFriendlyFire, long nowMillis) throws SQLException {
        String teamsTable = storage.table(TABLE_TEAMS);
        String membersTable = storage.table(TABLE_MEMBERS);

        if (findTeamIdByPlayerInTx(conn, membersTable, leaderUuid) != null) {
            return new OpResult(OpStatus.ALREADY_IN_TEAM, null);
        }
        try (PreparedStatement checkName = conn.prepareStatement(
                "SELECT 1 FROM `" + teamsTable + "` WHERE LOWER(`name`)=LOWER(?) LIMIT 1")) {
            checkName.setString(1, name);
            try (ResultSet rs = checkName.executeQuery()) {
                if (rs.next()) {
                    return new OpResult(OpStatus.NAME_TAKEN, null);
                }
            }
        }

        UUID teamId = UUID.randomUUID();
        try (PreparedStatement insTeam = conn.prepareStatement(
                "INSERT INTO `" + teamsTable + "` (`team_id`,`name`,`leader_uuid`,`friendly_fire`,`created_at`) VALUES (?,?,?,?,?)")) {
            insTeam.setString(1, teamId.toString());
            insTeam.setString(2, name);
            insTeam.setString(3, leaderUuid.toString());
            insTeam.setBoolean(4, defaultFriendlyFire);
            insTeam.setLong(5, nowMillis);
            insTeam.executeUpdate();
        }
        try (PreparedStatement insMember = conn.prepareStatement(
                "INSERT INTO `" + membersTable + "` (`team_id`,`player_uuid`,`role`,`joined_at`) VALUES (?,?,?,?)")) {
            insMember.setString(1, teamId.toString());
            insMember.setString(2, leaderUuid.toString());
            insMember.setString(3, TeamRole.LEADER.dbValue());
            insMember.setLong(4, nowMillis);
            insMember.executeUpdate();
        }

        Map<UUID, TeamMember> members = new LinkedHashMap<>();
        members.put(leaderUuid, new TeamMember(leaderUuid, TeamRole.LEADER, nowMillis));
        return new OpResult(OpStatus.OK, new TeamData(teamId, name, leaderUuid, defaultFriendlyFire, nowMillis, members));
    }

    @NotNull
    public OpResult addMember(@NotNull UUID teamId, @NotNull UUID playerUuid, int maxSize, long nowMillis) throws SQLException {
        return storage.database().inTransaction(conn -> addMemberInTx(conn, teamId, playerUuid, maxSize, nowMillis));
    }

    @NotNull
    public CompletableFuture<OpResult> addMemberAsync(@NotNull UUID teamId, @NotNull UUID playerUuid, int maxSize) {
        long now = System.currentTimeMillis();
        return storage.supplyInTransactionAsync(conn -> addMemberInTx(conn, teamId, playerUuid, maxSize, now));
    }

    private OpResult addMemberInTx(Connection conn, UUID teamId, UUID playerUuid, int maxSize, long nowMillis) throws SQLException {
        String membersTable = storage.table(TABLE_MEMBERS);
        if (findTeamIdByPlayerInTx(conn, membersTable, playerUuid) != null) {
            return new OpResult(OpStatus.ALREADY_IN_TEAM, null);
        }
        TeamData team = loadTeamInTx(conn, teamId);
        if (team == null) {
            return new OpResult(OpStatus.TEAM_NOT_FOUND, null);
        }
        if (team.size() >= maxSize) {
            return new OpResult(OpStatus.TEAM_FULL, team);
        }

        try (PreparedStatement ins = conn.prepareStatement(
                "INSERT INTO `" + membersTable + "` (`team_id`,`player_uuid`,`role`,`joined_at`) VALUES (?,?,?,?)")) {
            ins.setString(1, teamId.toString());
            ins.setString(2, playerUuid.toString());
            ins.setString(3, TeamRole.MEMBER.dbValue());
            ins.setLong(4, nowMillis);
            ins.executeUpdate();
        }
        return new OpResult(OpStatus.OK, loadTeamInTx(conn, teamId));
    }

    @NotNull
    public OpResult removeMember(@NotNull UUID teamId, @NotNull UUID playerUuid) throws SQLException {
        return storage.database().inTransaction(conn -> removeMemberInTx(conn, teamId, playerUuid));
    }

    @NotNull
    public CompletableFuture<OpResult> removeMemberAsync(@NotNull UUID teamId, @NotNull UUID playerUuid) {
        return storage.supplyInTransactionAsync(conn -> removeMemberInTx(conn, teamId, playerUuid));
    }

    private OpResult removeMemberInTx(Connection conn, UUID teamId, UUID playerUuid) throws SQLException {
        String membersTable = storage.table(TABLE_MEMBERS);
        TeamData team = loadTeamInTx(conn, teamId);
        if (team == null) {
            return new OpResult(OpStatus.TEAM_NOT_FOUND, null);
        }
        if (!team.hasMember(playerUuid)) {
            return new OpResult(OpStatus.TARGET_NOT_MEMBER, team);
        }
        try (PreparedStatement del = conn.prepareStatement(
                "DELETE FROM `" + membersTable + "` WHERE `team_id`=? AND `player_uuid`=?")) {
            del.setString(1, teamId.toString());
            del.setString(2, playerUuid.toString());
            del.executeUpdate();
        }
        return new OpResult(OpStatus.OK, loadTeamInTx(conn, teamId));
    }

    /**
     * 原子转让队长：同时更新 {@code teams.leader_uuid} 及新老队长在 {@code team_members} 中的 {@code role}。
     */
    @NotNull
    public OpResult promoteLeader(@NotNull UUID teamId, @NotNull UUID currentLeaderUuid, @NotNull UUID newLeaderUuid) throws SQLException {
        return storage.database().inTransaction(conn -> promoteLeaderInTx(conn, teamId, currentLeaderUuid, newLeaderUuid));
    }

    @NotNull
    public CompletableFuture<OpResult> promoteLeaderAsync(@NotNull UUID teamId, @NotNull UUID currentLeaderUuid, @NotNull UUID newLeaderUuid) {
        return storage.supplyInTransactionAsync(conn -> promoteLeaderInTx(conn, teamId, currentLeaderUuid, newLeaderUuid));
    }

    private OpResult promoteLeaderInTx(Connection conn, UUID teamId, UUID currentLeaderUuid, UUID newLeaderUuid) throws SQLException {
        String teamsTable = storage.table(TABLE_TEAMS);
        String membersTable = storage.table(TABLE_MEMBERS);

        TeamData team = loadTeamInTx(conn, teamId);
        if (team == null) {
            return new OpResult(OpStatus.TEAM_NOT_FOUND, null);
        }
        if (!team.isLeader(currentLeaderUuid)) {
            return new OpResult(OpStatus.NOT_LEADER, team);
        }
        if (!team.hasMember(newLeaderUuid)) {
            return new OpResult(OpStatus.TARGET_NOT_MEMBER, team);
        }

        try (PreparedStatement upTeam = conn.prepareStatement(
                "UPDATE `" + teamsTable + "` SET `leader_uuid`=? WHERE `team_id`=?")) {
            upTeam.setString(1, newLeaderUuid.toString());
            upTeam.setString(2, teamId.toString());
            upTeam.executeUpdate();
        }
        try (PreparedStatement demoteOld = conn.prepareStatement(
                "UPDATE `" + membersTable + "` SET `role`=? WHERE `team_id`=? AND `player_uuid`=?")) {
            demoteOld.setString(1, TeamRole.MEMBER.dbValue());
            demoteOld.setString(2, teamId.toString());
            demoteOld.setString(3, currentLeaderUuid.toString());
            demoteOld.executeUpdate();
        }
        try (PreparedStatement promoteNew = conn.prepareStatement(
                "UPDATE `" + membersTable + "` SET `role`=? WHERE `team_id`=? AND `player_uuid`=?")) {
            promoteNew.setString(1, TeamRole.LEADER.dbValue());
            promoteNew.setString(2, teamId.toString());
            promoteNew.setString(3, newLeaderUuid.toString());
            promoteNew.executeUpdate();
        }

        return new OpResult(OpStatus.OK, loadTeamInTx(conn, teamId));
    }

    @NotNull
    public OpResult setFriendlyFire(@NotNull UUID teamId, @NotNull UUID leaderUuid, boolean friendlyFire) throws SQLException {
        return storage.database().inTransaction(conn -> setFriendlyFireInTx(conn, teamId, leaderUuid, friendlyFire));
    }

    @NotNull
    public CompletableFuture<OpResult> setFriendlyFireAsync(@NotNull UUID teamId, @NotNull UUID leaderUuid, boolean friendlyFire) {
        return storage.supplyInTransactionAsync(conn -> setFriendlyFireInTx(conn, teamId, leaderUuid, friendlyFire));
    }

    private OpResult setFriendlyFireInTx(Connection conn, UUID teamId, UUID leaderUuid, boolean friendlyFire) throws SQLException {
        String teamsTable = storage.table(TABLE_TEAMS);
        TeamData team = loadTeamInTx(conn, teamId);
        if (team == null) {
            return new OpResult(OpStatus.TEAM_NOT_FOUND, null);
        }
        if (!team.isLeader(leaderUuid)) {
            return new OpResult(OpStatus.NOT_LEADER, team);
        }
        try (PreparedStatement ps = conn.prepareStatement(
                "UPDATE `" + teamsTable + "` SET `friendly_fire`=? WHERE `team_id`=?")) {
            ps.setBoolean(1, friendlyFire);
            ps.setString(2, teamId.toString());
            ps.executeUpdate();
        }
        return new OpResult(OpStatus.OK, loadTeamInTx(conn, teamId));
    }

    @NotNull
    public OpResult disbandTeam(@NotNull UUID teamId, @NotNull UUID leaderUuid) throws SQLException {
        return storage.database().inTransaction(conn -> disbandTeamInTx(conn, teamId, leaderUuid));
    }

    @NotNull
    public CompletableFuture<OpResult> disbandTeamAsync(@NotNull UUID teamId, @NotNull UUID leaderUuid) {
        return storage.supplyInTransactionAsync(conn -> disbandTeamInTx(conn, teamId, leaderUuid));
    }

    private OpResult disbandTeamInTx(Connection conn, UUID teamId, UUID leaderUuid) throws SQLException {
        String teamsTable = storage.table(TABLE_TEAMS);
        String membersTable = storage.table(TABLE_MEMBERS);
        TeamData team = loadTeamInTx(conn, teamId);
        if (team == null) {
            return new OpResult(OpStatus.TEAM_NOT_FOUND, null);
        }
        if (!team.isLeader(leaderUuid)) {
            return new OpResult(OpStatus.NOT_LEADER, team);
        }
        try (PreparedStatement delMembers = conn.prepareStatement(
                "DELETE FROM `" + membersTable + "` WHERE `team_id`=?")) {
            delMembers.setString(1, teamId.toString());
            delMembers.executeUpdate();
        }
        try (PreparedStatement delTeam = conn.prepareStatement(
                "DELETE FROM `" + teamsTable + "` WHERE `team_id`=?")) {
            delTeam.setString(1, teamId.toString());
            delTeam.executeUpdate();
        }
        return new OpResult(OpStatus.OK, team);
    }

    // =========================================================================
    // 查询操作
    // =========================================================================

    @NotNull
    public Optional<TeamData> loadTeam(@NotNull UUID teamId) throws SQLException {
        return storage.database().withConnection(conn -> Optional.ofNullable(loadTeamInTx(conn, teamId)));
    }

    @NotNull
    public Optional<TeamData> loadTeamByPlayer(@NotNull UUID playerUuid) throws SQLException {
        return storage.database().withConnection(conn -> {
            UUID teamId = findTeamIdByPlayerInTx(conn, storage.table(TABLE_MEMBERS), playerUuid);
            return teamId == null ? Optional.empty() : Optional.ofNullable(loadTeamInTx(conn, teamId));
        });
    }

    @NotNull
    public CompletableFuture<Optional<TeamData>> loadTeamByPlayerAsync(@NotNull UUID playerUuid) {
        return storage.supplyAsync(conn -> {
            UUID teamId = findTeamIdByPlayerInTx(conn, storage.table(TABLE_MEMBERS), playerUuid);
            return teamId == null ? Optional.empty() : Optional.ofNullable(loadTeamInTx(conn, teamId));
        });
    }

    @NotNull
    public List<TeamData> loadAllTeams() throws SQLException {
        return storage.database().withConnection(this::loadAllTeamsInTx);
    }

    @NotNull
    public CompletableFuture<List<TeamData>> loadAllTeamsAsync() {
        return storage.supplyAsync(this::loadAllTeamsInTx);
    }

    @Nullable
    private UUID findTeamIdByPlayerInTx(Connection conn, String membersTable, UUID playerUuid) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT `team_id` FROM `" + membersTable + "` WHERE `player_uuid`=? LIMIT 1")) {
            ps.setString(1, playerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? UUID.fromString(rs.getString("team_id")) : null;
            }
        }
    }

    @Nullable
    private TeamData loadTeamInTx(Connection conn, UUID teamId) throws SQLException {
        String teamsTable = storage.table(TABLE_TEAMS);
        String membersTable = storage.table(TABLE_MEMBERS);

        String name;
        UUID leaderUuid;
        boolean friendlyFire;
        long createdAt;

        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT `name`,`leader_uuid`,`friendly_fire`,`created_at` FROM `" + teamsTable + "` WHERE `team_id`=?")) {
            ps.setString(1, teamId.toString());
            try (ResultSet rs = ps.executeQuery()) {
                if (!rs.next()) {
                    return null;
                }
                name = rs.getString("name");
                leaderUuid = UUID.fromString(rs.getString("leader_uuid"));
                friendlyFire = rs.getBoolean("friendly_fire");
                createdAt = rs.getLong("created_at");
            }
        }

        Map<UUID, TeamMember> members = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT `player_uuid`,`role`,`joined_at` FROM `" + membersTable + "` WHERE `team_id`=? ORDER BY `joined_at` ASC")) {
            ps.setString(1, teamId.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    UUID pUuid = UUID.fromString(rs.getString("player_uuid"));
                    TeamRole role = TeamRole.parse(rs.getString("role"));
                    long joinedAt = rs.getLong("joined_at");
                    members.put(pUuid, new TeamMember(pUuid, role, joinedAt));
                }
            }
        }
        return new TeamData(teamId, name, leaderUuid, friendlyFire, createdAt, members);
    }

    @NotNull
    private List<TeamData> loadAllTeamsInTx(Connection conn) throws SQLException {
        String teamsTable = storage.table(TABLE_TEAMS);
        String membersTable = storage.table(TABLE_MEMBERS);

        record RawTeam(UUID teamId, String name, UUID leaderUuid, boolean ff, long createdAt) {
        }

        Map<UUID, RawTeam> rawTeams = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT `team_id`,`name`,`leader_uuid`,`friendly_fire`,`created_at` FROM `" + teamsTable + "`");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                UUID teamId = UUID.fromString(rs.getString("team_id"));
                rawTeams.put(teamId, new RawTeam(
                        teamId,
                        rs.getString("name"),
                        UUID.fromString(rs.getString("leader_uuid")),
                        rs.getBoolean("friendly_fire"),
                        rs.getLong("created_at")
                ));
            }
        }

        Map<UUID, Map<UUID, TeamMember>> memberGroups = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(
                "SELECT `team_id`,`player_uuid`,`role`,`joined_at` FROM `" + membersTable + "` ORDER BY `joined_at` ASC");
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                UUID teamId = UUID.fromString(rs.getString("team_id"));
                UUID playerUuid = UUID.fromString(rs.getString("player_uuid"));
                TeamRole role = TeamRole.parse(rs.getString("role"));
                long joinedAt = rs.getLong("joined_at");
                memberGroups.computeIfAbsent(teamId, k -> new LinkedHashMap<>())
                        .put(playerUuid, new TeamMember(playerUuid, role, joinedAt));
            }
        }

        List<TeamData> out = new ArrayList<>(rawTeams.size());
        for (RawTeam raw : rawTeams.values()) {
            Map<UUID, TeamMember> members = memberGroups.getOrDefault(raw.teamId(), Map.of());
            out.add(new TeamData(raw.teamId(), raw.name(), raw.leaderUuid(), raw.ff(), raw.createdAt(), members));
        }
        return out;
    }
}
