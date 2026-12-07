package cn.yvmou.yess.storage;

import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.database.SqlConsumer;
import cn.yvmou.ylib.database.SqlFunction;
import cn.yvmou.ylib.scheduler.UniversalScheduler;
import cn.yvmou.yess.core.PendingTeleport;
import cn.yvmou.yess.core.PlayerProfile;
import cn.yvmou.yess.core.ServerLocation;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * YEss 统一存储层管理器，封装 YLib {@link Database}（SQLite / MySQL 双引擎无缝切换）。
 * <p>
 * 内置三张核心表：
 * <ul>
 *     <li>{@code {prefix}players} — 玩家档案与累计游玩时长</li>
 *     <li>{@code {prefix}pending_teleports} — 跨服传送落地票据</li>
 *     <li>{@code {prefix}player_kv} — 通用玩家跨服键值状态表（供 glow/nv/tptoggle/vanish/nick 等模块复用）</li>
 * </ul>
 * 同时向各模块开放底层 {@link #database()}、{@link #table(String)} 与异步执行封装，
 * 模块既可直接复用 {@code player_kv}，也可按需建立独立业务表。
 * </p>
 */
public final class StorageManager {

    private final Database database;
    private final UniversalScheduler scheduler;
    private final Logger logger;

    public StorageManager(@NotNull Database database, @NotNull UniversalScheduler scheduler, @NotNull Logger logger) {
        this.database = Objects.requireNonNull(database, "database must not be null");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler must not be null");
        this.logger = Objects.requireNonNull(logger, "logger must not be null");
    }

    @NotNull
    public Database database() {
        return database;
    }

    public boolean isMysql() {
        return database.isMysql();
    }

    public boolean isSqlite() {
        return database.isSqlite();
    }

    @NotNull
    public String table(@NotNull String baseName) {
        return database.table(baseName);
    }

    @NotNull
    public String describe() {
        return database.describe();
    }

    @FunctionalInterface
    public interface IoTask<T> {
        T run() throws Exception;
    }

    @FunctionalInterface
    public interface IoAction {
        void run() throws Exception;
    }

    private <T> CompletableFuture<T> execAsync(@NotNull IoTask<T> task) {
        CompletableFuture<T> future = new CompletableFuture<>();
        scheduler.runAsync(() -> {
            try {
                future.complete(task.run());
            } catch (Throwable ex) {
                logger.log(Level.SEVERE, "YEss 异步存储操作失败", ex);
                future.completeExceptionally(ex);
            }
        });
        return future;
    }

    private CompletableFuture<Void> execAsyncVoid(@NotNull IoAction action) {
        return execAsync(() -> {
            action.run();
            return null;
        });
    }

    /**
     * 在异步线程执行带返回值的数据库操作。
     */
    @NotNull
    public <T> CompletableFuture<T> supplyAsync(@NotNull SqlFunction<T> work) {
        return execAsync(() -> database.withConnection(work));
    }

    /**
     * 在异步线程执行无返回值的数据库操作。
     */
    @NotNull
    public CompletableFuture<Void> runAsync(@NotNull SqlConsumer work) {
        return execAsyncVoid(() -> database.execute(work));
    }

    /**
     * 在异步线程以事务执行带返回值的数据库操作。
     */
    @NotNull
    public <T> CompletableFuture<T> supplyInTransactionAsync(@NotNull SqlFunction<T> work) {
        return execAsync(() -> database.inTransaction(work));
    }

    /**
     * 初始化 YEss 核心数据表（幂等，兼容 SQLite 与 MySQL）。
     */
    public void initCoreSchema() throws SQLException {
        String players = table("players");
        String pending = table("pending_teleports");
        String kv = table("player_kv");
        boolean mysql = database.isMysql();

        database.execute(conn -> {
            try (Statement st = conn.createStatement()) {
                if (mysql) {
                    st.executeUpdate("CREATE TABLE IF NOT EXISTS `" + players + "` ("
                            + "`uuid` VARCHAR(36) NOT NULL,"
                            + "`name` VARCHAR(32) NOT NULL,"
                            + "`name_lower` VARCHAR(32) NOT NULL,"
                            + "`first_join` BIGINT NOT NULL,"
                            + "`last_seen` BIGINT NOT NULL,"
                            + "`last_server` VARCHAR(64) NOT NULL,"
                            + "`playtime_seconds` BIGINT NOT NULL DEFAULT 0,"
                            + "`last_ip` VARCHAR(64) NULL,"
                            + "PRIMARY KEY (`uuid`),"
                            + "INDEX `idx_yess_players_name_lower` (`name_lower`)"
                            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");

                    st.executeUpdate("CREATE TABLE IF NOT EXISTS `" + pending + "` ("
                            + "`player_uuid` VARCHAR(36) NOT NULL,"
                            + "`target_server` VARCHAR(64) NOT NULL,"
                            + "`target_world` VARCHAR(128) NOT NULL,"
                            + "`x` DOUBLE NOT NULL,"
                            + "`y` DOUBLE NOT NULL,"
                            + "`z` DOUBLE NOT NULL,"
                            + "`yaw` FLOAT NOT NULL,"
                            + "`pitch` FLOAT NOT NULL,"
                            + "`reason` VARCHAR(128) NULL,"
                            + "`created_at` BIGINT NOT NULL,"
                            + "`expires_at` BIGINT NOT NULL,"
                            + "PRIMARY KEY (`player_uuid`),"
                            + "INDEX `idx_yess_pending_tp_server` (`target_server`, `expires_at`)"
                            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");

                    st.executeUpdate("CREATE TABLE IF NOT EXISTS `" + kv + "` ("
                            + "`player_uuid` VARCHAR(36) NOT NULL,"
                            + "`namespace` VARCHAR(64) NOT NULL,"
                            + "`k` VARCHAR(128) NOT NULL,"
                            + "`v` TEXT NOT NULL,"
                            + "`updated_at` BIGINT NOT NULL,"
                            + "PRIMARY KEY (`player_uuid`, `namespace`, `k`),"
                            + "INDEX `idx_yess_kv_ns_k` (`namespace`, `k`)"
                            + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci");
                } else {
                    st.executeUpdate("CREATE TABLE IF NOT EXISTS `" + players + "` ("
                            + "`uuid` VARCHAR(36) NOT NULL PRIMARY KEY,"
                            + "`name` VARCHAR(32) NOT NULL,"
                            + "`name_lower` VARCHAR(32) NOT NULL,"
                            + "`first_join` BIGINT NOT NULL,"
                            + "`last_seen` BIGINT NOT NULL,"
                            + "`last_server` VARCHAR(64) NOT NULL,"
                            + "`playtime_seconds` BIGINT NOT NULL DEFAULT 0,"
                            + "`last_ip` VARCHAR(64)"
                            + ")");
                    st.executeUpdate("CREATE INDEX IF NOT EXISTS `idx_" + players + "_name_lower` ON `" + players + "` (`name_lower`)");

                    st.executeUpdate("CREATE TABLE IF NOT EXISTS `" + pending + "` ("
                            + "`player_uuid` VARCHAR(36) NOT NULL PRIMARY KEY,"
                            + "`target_server` VARCHAR(64) NOT NULL,"
                            + "`target_world` VARCHAR(128) NOT NULL,"
                            + "`x` DOUBLE NOT NULL,"
                            + "`y` DOUBLE NOT NULL,"
                            + "`z` DOUBLE NOT NULL,"
                            + "`yaw` FLOAT NOT NULL,"
                            + "`pitch` FLOAT NOT NULL,"
                            + "`reason` VARCHAR(128),"
                            + "`created_at` BIGINT NOT NULL,"
                            + "`expires_at` BIGINT NOT NULL"
                            + ")");
                    st.executeUpdate("CREATE INDEX IF NOT EXISTS `idx_" + pending + "_server` ON `" + pending + "` (`target_server`, `expires_at`)");

                    st.executeUpdate("CREATE TABLE IF NOT EXISTS `" + kv + "` ("
                            + "`player_uuid` VARCHAR(36) NOT NULL,"
                            + "`namespace` VARCHAR(64) NOT NULL,"
                            + "`k` VARCHAR(128) NOT NULL,"
                            + "`v` TEXT NOT NULL,"
                            + "`updated_at` BIGINT NOT NULL,"
                            + "PRIMARY KEY (`player_uuid`, `namespace`, `k`)"
                            + ")");
                    st.executeUpdate("CREATE INDEX IF NOT EXISTS `idx_" + kv + "_ns_k` ON `" + kv + "` (`namespace`, `k`)");
                }
            }
        });
    }

    // =========================================================================
    // 核心表 1：{prefix}players 玩家档案 CRUD
    // =========================================================================

    public void upsertPlayerProfile(@NotNull PlayerProfile profile) throws SQLException {
        String table = table("players");
        String sql = database.isMysql()
                ? "INSERT INTO `" + table + "` (`uuid`,`name`,`name_lower`,`first_join`,`last_seen`,`last_server`,`playtime_seconds`,`last_ip`) "
                  + "VALUES (?,?,?,?,?,?,?,?) "
                  + "ON DUPLICATE KEY UPDATE `name`=VALUES(`name`),`name_lower`=VALUES(`name_lower`),"
                  + "`first_join`=LEAST(`first_join`,VALUES(`first_join`)),"
                  + "`last_seen`=GREATEST(`last_seen`,VALUES(`last_seen`)),"
                  + "`last_server`=VALUES(`last_server`),"
                  + "`playtime_seconds`=GREATEST(`playtime_seconds`,VALUES(`playtime_seconds`)),"
                  + "`last_ip`=COALESCE(VALUES(`last_ip`),`last_ip`)"
                : "INSERT INTO `" + table + "` (`uuid`,`name`,`name_lower`,`first_join`,`last_seen`,`last_server`,`playtime_seconds`,`last_ip`) "
                  + "VALUES (?,?,?,?,?,?,?,?) "
                  + "ON CONFLICT(`uuid`) DO UPDATE SET `name`=excluded.`name`,`name_lower`=excluded.`name_lower`,"
                  + "`first_join`=MIN(`first_join`,excluded.`first_join`),"
                  + "`last_seen`=MAX(`last_seen`,excluded.`last_seen`),"
                  + "`last_server`=excluded.`last_server`,"
                  + "`playtime_seconds`=MAX(`playtime_seconds`,excluded.`playtime_seconds`),"
                  + "`last_ip`=COALESCE(excluded.`last_ip`,`last_ip`)";

        database.execute(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, profile.uuid().toString());
                ps.setString(2, profile.name());
                ps.setString(3, profile.name().toLowerCase(Locale.ROOT));
                ps.setLong(4, profile.firstJoin());
                ps.setLong(5, profile.lastSeen());
                ps.setString(6, profile.lastServer());
                ps.setLong(7, profile.playtimeSeconds());
                ps.setString(8, profile.lastIp());
                ps.executeUpdate();
            }
        });
    }

    /**
     * 原子累加玩家在线游玩时长并刷新最近活跃时间与所在服务器。
     */
    public void addPlaytime(@NotNull UUID uuid, long deltaSeconds, long nowMillis, @NotNull String serverId) throws SQLException {
        long safeDelta = Math.max(0L, deltaSeconds);
        String sql = "UPDATE `" + table("players") + "` SET `playtime_seconds`=`playtime_seconds`+?, `last_seen`=?, `last_server`=? WHERE `uuid`=?";
        database.execute(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setLong(1, safeDelta);
                ps.setLong(2, nowMillis);
                ps.setString(3, serverId);
                ps.setString(4, uuid.toString());
                ps.executeUpdate();
            }
        });
    }

    @NotNull
    public Optional<PlayerProfile> findPlayerProfile(@NotNull UUID uuid) throws SQLException {
        String sql = "SELECT `uuid`,`name`,`first_join`,`last_seen`,`last_server`,`playtime_seconds`,`last_ip` "
                + "FROM `" + table("players") + "` WHERE `uuid`=?";
        return database.withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, uuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapProfile(rs)) : Optional.empty();
                }
            }
        });
    }

    @NotNull
    public Optional<PlayerProfile> findPlayerProfileByName(@NotNull String name) throws SQLException {
        String sql = "SELECT `uuid`,`name`,`first_join`,`last_seen`,`last_server`,`playtime_seconds`,`last_ip` "
                + "FROM `" + table("players") + "` WHERE `name_lower`=? ORDER BY `last_seen` DESC LIMIT 1";
        return database.withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, name.toLowerCase(Locale.ROOT));
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.of(mapProfile(rs)) : Optional.empty();
                }
            }
        });
    }

    private static PlayerProfile mapProfile(ResultSet rs) throws SQLException {
        return new PlayerProfile(
                UUID.fromString(rs.getString("uuid")),
                rs.getString("name"),
                rs.getLong("first_join"),
                rs.getLong("last_seen"),
                rs.getString("last_server"),
                rs.getLong("playtime_seconds"),
                rs.getString("last_ip")
        );
    }

    // =========================================================================
    // 核心表 2：{prefix}pending_teleports 跨服落地传送票据 CRUD
    // =========================================================================

    public void savePendingTeleport(@NotNull PendingTeleport ticket) throws SQLException {
        String table = table("pending_teleports");
        String sql = database.isMysql()
                ? "INSERT INTO `" + table + "` (`player_uuid`,`target_server`,`target_world`,`x`,`y`,`z`,`yaw`,`pitch`,`reason`,`created_at`,`expires_at`) "
                  + "VALUES (?,?,?,?,?,?,?,?,?,?,?) "
                  + "ON DUPLICATE KEY UPDATE `target_server`=VALUES(`target_server`),`target_world`=VALUES(`target_world`),"
                  + "`x`=VALUES(`x`),`y`=VALUES(`y`),`z`=VALUES(`z`),`yaw`=VALUES(`yaw`),`pitch`=VALUES(`pitch`),"
                  + "`reason`=VALUES(`reason`),`created_at`=VALUES(`created_at`),`expires_at`=VALUES(`expires_at`)"
                : "INSERT INTO `" + table + "` (`player_uuid`,`target_server`,`target_world`,`x`,`y`,`z`,`yaw`,`pitch`,`reason`,`created_at`,`expires_at`) "
                  + "VALUES (?,?,?,?,?,?,?,?,?,?,?) "
                  + "ON CONFLICT(`player_uuid`) DO UPDATE SET `target_server`=excluded.`target_server`,`target_world`=excluded.`target_world`,"
                  + "`x`=excluded.`x`,`y`=excluded.`y`,`z`=excluded.`z`,`yaw`=excluded.`yaw`,`pitch`=excluded.`pitch`,"
                  + "`reason`=excluded.`reason`,`created_at`=excluded.`created_at`,`expires_at`=excluded.`expires_at`";

        ServerLocation d = ticket.destination();
        database.execute(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, ticket.playerUuid().toString());
                ps.setString(2, d.server());
                ps.setString(3, d.world());
                ps.setDouble(4, d.x());
                ps.setDouble(5, d.y());
                ps.setDouble(6, d.z());
                ps.setFloat(7, d.yaw());
                ps.setFloat(8, d.pitch());
                ps.setString(9, ticket.reason());
                ps.setLong(10, ticket.createdAt());
                ps.setLong(11, ticket.expiresAt());
                ps.executeUpdate();
            }
        });
    }

    /**
     * 在事务中原子领取并删除指向当前服务器且未过期的跨服传送票据。
     */
    @NotNull
    public Optional<PendingTeleport> claimPendingTeleport(@NotNull UUID playerUuid, @NotNull String currentServerId, long nowMillis) throws SQLException {
        String table = table("pending_teleports");
        String selectSql = "SELECT `player_uuid`,`target_server`,`target_world`,`x`,`y`,`z`,`yaw`,`pitch`,`reason`,`created_at`,`expires_at` "
                + "FROM `" + table + "` WHERE `player_uuid`=?";
        String deleteSql = "DELETE FROM `" + table + "` WHERE `player_uuid`=?";

        return database.inTransaction(conn -> {
            PendingTeleport found = null;
            try (PreparedStatement ps = conn.prepareStatement(selectSql)) {
                ps.setString(1, playerUuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    if (rs.next()) {
                        found = new PendingTeleport(
                                UUID.fromString(rs.getString("player_uuid")),
                                new ServerLocation(
                                        rs.getString("target_server"),
                                        rs.getString("target_world"),
                                        rs.getDouble("x"),
                                        rs.getDouble("y"),
                                        rs.getDouble("z"),
                                        rs.getFloat("yaw"),
                                        rs.getFloat("pitch")
                                ),
                                rs.getString("reason"),
                                rs.getLong("created_at"),
                                rs.getLong("expires_at")
                        );
                    }
                }
            }
            if (found == null) {
                return Optional.empty();
            }
            // 若已过期或目标正是当前服，立即清理记录，避免脏票据滞留
            if (found.isExpired(nowMillis)) {
                try (PreparedStatement del = conn.prepareStatement(deleteSql)) {
                    del.setString(1, playerUuid.toString());
                    del.executeUpdate();
                }
                return Optional.empty();
            }
            if (!found.destination().isSameServer(currentServerId)) {
                return Optional.empty();
            }
            try (PreparedStatement del = conn.prepareStatement(deleteSql)) {
                del.setString(1, playerUuid.toString());
                del.executeUpdate();
            }
            return Optional.of(found);
        });
    }

    /**
     * 只读检查指定玩家在当前服务器是否存在尚未过期的跨服落地传送票据（不消费、不删除）。
     */
    public boolean hasPendingTeleport(@NotNull UUID playerUuid, @NotNull String currentServerId, long nowMillis) throws SQLException {
        String sql = "SELECT `target_server`,`expires_at` FROM `" + table("pending_teleports") + "` WHERE `player_uuid`=?";
        return database.withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    if (!rs.next()) {
                        return false;
                    }
                    long expiresAt = rs.getLong("expires_at");
                    if (expiresAt > 0L && nowMillis > expiresAt) {
                        return false;
                    }
                    String targetServer = rs.getString("target_server");
                    return targetServer != null && targetServer.equalsIgnoreCase(currentServerId);
                }
            }
        });
    }

    public int purgeExpiredPendingTeleports(long nowMillis) throws SQLException {
        String sql = "DELETE FROM `" + table("pending_teleports") + "` WHERE `expires_at` > 0 AND `expires_at` < ?";
        return database.withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setLong(1, nowMillis);
                return ps.executeUpdate();
            }
        });
    }

    // =========================================================================
    // 核心表 3：{prefix}player_kv 通用玩家键值状态表 CRUD
    // =========================================================================

    public void setPlayerKv(@NotNull UUID playerUuid, @NotNull String namespace, @NotNull String key, @NotNull String value) throws SQLException {
        String table = table("player_kv");
        String sql = database.isMysql()
                ? "INSERT INTO `" + table + "` (`player_uuid`,`namespace`,`k`,`v`,`updated_at`) VALUES (?,?,?,?,?) "
                  + "ON DUPLICATE KEY UPDATE `v`=VALUES(`v`),`updated_at`=VALUES(`updated_at`)"
                : "INSERT INTO `" + table + "` (`player_uuid`,`namespace`,`k`,`v`,`updated_at`) VALUES (?,?,?,?,?) "
                  + "ON CONFLICT(`player_uuid`,`namespace`,`k`) DO UPDATE SET `v`=excluded.`v`,`updated_at`=excluded.`updated_at`";

        database.execute(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, namespace);
                ps.setString(3, key);
                ps.setString(4, value);
                ps.setLong(5, System.currentTimeMillis());
                ps.executeUpdate();
            }
        });
    }

    @NotNull
    public CompletableFuture<Void> setPlayerKvAsync(@NotNull UUID playerUuid, @NotNull String namespace, @NotNull String key, @NotNull String value) {
        return execAsyncVoid(() -> setPlayerKv(playerUuid, namespace, key, value));
    }

    @NotNull
    public Optional<String> getPlayerKv(@NotNull UUID playerUuid, @NotNull String namespace, @NotNull String key) throws SQLException {
        String sql = "SELECT `v` FROM `" + table("player_kv") + "` WHERE `player_uuid`=? AND `namespace`=? AND `k`=?";
        return database.withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, namespace);
                ps.setString(3, key);
                try (ResultSet rs = ps.executeQuery()) {
                    return rs.next() ? Optional.ofNullable(rs.getString("v")) : Optional.empty();
                }
            }
        });
    }

    @NotNull
    public CompletableFuture<Optional<String>> getPlayerKvAsync(@NotNull UUID playerUuid, @NotNull String namespace, @NotNull String key) {
        return execAsync(() -> getPlayerKv(playerUuid, namespace, key));
    }

    public boolean getPlayerFlag(@NotNull UUID playerUuid, @NotNull String namespace, @NotNull String key, boolean defaultValue) throws SQLException {
        return getPlayerKv(playerUuid, namespace, key)
                .map(Boolean::parseBoolean)
                .orElse(defaultValue);
    }

    @NotNull
    public CompletableFuture<Boolean> getPlayerFlagAsync(@NotNull UUID playerUuid, @NotNull String namespace, @NotNull String key, boolean defaultValue) {
        return getPlayerKvAsync(playerUuid, namespace, key)
                .thenApply(opt -> opt.map(Boolean::parseBoolean).orElse(defaultValue));
    }

    public void setPlayerFlag(@NotNull UUID playerUuid, @NotNull String namespace, @NotNull String key, boolean value) throws SQLException {
        setPlayerKv(playerUuid, namespace, key, Boolean.toString(value));
    }

    @NotNull
    public CompletableFuture<Void> setPlayerFlagAsync(@NotNull UUID playerUuid, @NotNull String namespace, @NotNull String key, boolean value) {
        return setPlayerKvAsync(playerUuid, namespace, key, Boolean.toString(value));
    }

    public boolean deletePlayerKv(@NotNull UUID playerUuid, @NotNull String namespace, @NotNull String key) throws SQLException {
        String sql = "DELETE FROM `" + table("player_kv") + "` WHERE `player_uuid`=? AND `namespace`=? AND `k`=?";
        return database.withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, namespace);
                ps.setString(3, key);
                return ps.executeUpdate() > 0;
            }
        });
    }

    @NotNull
    public CompletableFuture<Boolean> deletePlayerKvAsync(@NotNull UUID playerUuid, @NotNull String namespace, @NotNull String key) {
        return execAsync(() -> deletePlayerKv(playerUuid, namespace, key));
    }

    /**
     * 读取指定玩家在某命名空间下的全部键值映射。
     */
    @NotNull
    public Map<String, String> getPlayerKvNamespace(@NotNull UUID playerUuid, @NotNull String namespace) throws SQLException {
        String sql = "SELECT `k`,`v` FROM `" + table("player_kv") + "` WHERE `player_uuid`=? AND `namespace`=?";
        return database.withConnection(conn -> {
            Map<String, String> out = new LinkedHashMap<>();
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, namespace);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.put(rs.getString("k"), rs.getString("v"));
                    }
                }
            }
            return out;
        });
    }

    @NotNull
    public CompletableFuture<Map<String, String>> getPlayerKvNamespaceAsync(@NotNull UUID playerUuid, @NotNull String namespace) {
        return execAsync(() -> getPlayerKvNamespace(playerUuid, namespace));
    }

    /**
     * 查找某命名空间+键下对应全部玩家的值（例如查询昵称占用、全部开启某状态的玩家）。
     */
    @NotNull
    public Map<UUID, String> findAllByKvKey(@NotNull String namespace, @NotNull String key) throws SQLException {
        String sql = "SELECT `player_uuid`,`v` FROM `" + table("player_kv") + "` WHERE `namespace`=? AND `k`=?";
        return database.withConnection(conn -> {
            Map<UUID, String> out = new LinkedHashMap<>();
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, namespace);
                ps.setString(2, key);
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.put(UUID.fromString(rs.getString("player_uuid")), rs.getString("v"));
                    }
                }
            }
            return out;
        });
    }

    @NotNull
    public CompletableFuture<Map<UUID, String>> findAllByKvKeyAsync(@NotNull String namespace, @NotNull String key) {
        return execAsync(() -> findAllByKvKey(namespace, key));
    }

    public void close() {
        database.close();
    }
}
