package cn.yvmou.yess.module.world;

import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.database.SchemaMigration;
import cn.yvmou.yess.core.ServerLocation;
import cn.yvmou.yess.storage.StorageManager;
import org.jetbrains.annotations.NotNull;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * {@code world} 模块数据访问层（严格兼容 SQLite 与 MySQL 双引擎）。
 * <p>
 * 托管三张表：
 * <ul>
 *     <li>{@code {prefix}world_last_locations} — 玩家在各子服各世界的上次离开位置</li>
 *     <li>{@code {prefix}world_spawns} — 各子服各世界的独立出生点</li>
 *     <li>{@code {prefix}world_visits} — 玩家首次进入某子服某世界的跨服去重访问记录</li>
 * </ul>
 * </p>
 */
public final class WorldRepository {

    public static final String TABLE_LAST_LOCATIONS = "world_last_locations";
    public static final String TABLE_SPAWNS = "world_spawns";
    public static final String TABLE_VISITS = "world_visits";

    public record WorldLastLocationRecord(
            @NotNull UUID playerUuid,
            @NotNull ServerLocation location,
            long updatedAt
    ) {
        public WorldLastLocationRecord {
            Objects.requireNonNull(playerUuid, "playerUuid must not be null");
            Objects.requireNonNull(location, "location must not be null");
        }

        @NotNull
        public String compositeWorldKey() {
            return WorldCatalog.compositeKey(location.server(), location.world());
        }
    }

    public record WorldSpawnRecord(
            @NotNull ServerLocation location,
            long updatedAt
    ) {
        public WorldSpawnRecord {
            Objects.requireNonNull(location, "location must not be null");
        }

        @NotNull
        public String compositeWorldKey() {
            return WorldCatalog.compositeKey(location.server(), location.world());
        }
    }

    private final StorageManager storage;

    public WorldRepository(@NotNull StorageManager storage) {
        this.storage = Objects.requireNonNull(storage, "storage must not be null");
    }

    public static void migrate(@NotNull SchemaMigration migration, @NotNull Database database) throws SQLException {
        migration
                .step(1, "Create world_last_locations table",
                        List.of(
                                "CREATE TABLE IF NOT EXISTS `{prefix}world_last_locations` ("
                                        + "`player_uuid` VARCHAR(36) NOT NULL,"
                                        + "`server` VARCHAR(64) NOT NULL,"
                                        + "`world` VARCHAR(128) NOT NULL,"
                                        + "`x` DOUBLE NOT NULL,"
                                        + "`y` DOUBLE NOT NULL,"
                                        + "`z` DOUBLE NOT NULL,"
                                        + "`yaw` FLOAT NOT NULL,"
                                        + "`pitch` FLOAT NOT NULL,"
                                        + "`updated_at` BIGINT NOT NULL,"
                                        + "PRIMARY KEY (`player_uuid`, `server`, `world`)"
                                        + ")",
                                "CREATE INDEX IF NOT EXISTS `idx_{prefix}world_last_loc_player` "
                                        + "ON `{prefix}world_last_locations` (`player_uuid`)"
                        ),
                        List.of(
                                "CREATE TABLE IF NOT EXISTS `{prefix}world_last_locations` ("
                                        + "`player_uuid` VARCHAR(36) NOT NULL,"
                                        + "`server` VARCHAR(64) NOT NULL,"
                                        + "`world` VARCHAR(128) NOT NULL,"
                                        + "`x` DOUBLE NOT NULL,"
                                        + "`y` DOUBLE NOT NULL,"
                                        + "`z` DOUBLE NOT NULL,"
                                        + "`yaw` FLOAT NOT NULL,"
                                        + "`pitch` FLOAT NOT NULL,"
                                        + "`updated_at` BIGINT NOT NULL,"
                                        + "PRIMARY KEY (`player_uuid`, `server`, `world`),"
                                        + "INDEX `idx_yess_world_last_loc_player` (`player_uuid`)"
                                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci"
                        )
                )
                .step(2, "Create world_spawns table",
                        "CREATE TABLE IF NOT EXISTS `{prefix}world_spawns` ("
                                + "`server` VARCHAR(64) NOT NULL,"
                                + "`world` VARCHAR(128) NOT NULL,"
                                + "`x` DOUBLE NOT NULL,"
                                + "`y` DOUBLE NOT NULL,"
                                + "`z` DOUBLE NOT NULL,"
                                + "`yaw` FLOAT NOT NULL,"
                                + "`pitch` FLOAT NOT NULL,"
                                + "`updated_at` BIGINT NOT NULL,"
                                + "PRIMARY KEY (`server`, `world`)"
                                + ")",
                        "CREATE TABLE IF NOT EXISTS `{prefix}world_spawns` ("
                                + "`server` VARCHAR(64) NOT NULL,"
                                + "`world` VARCHAR(128) NOT NULL,"
                                + "`x` DOUBLE NOT NULL,"
                                + "`y` DOUBLE NOT NULL,"
                                + "`z` DOUBLE NOT NULL,"
                                + "`yaw` FLOAT NOT NULL,"
                                + "`pitch` FLOAT NOT NULL,"
                                + "`updated_at` BIGINT NOT NULL,"
                                + "PRIMARY KEY (`server`, `world`)"
                                + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci"
                )
                .step(3, "Create world_visits table",
                        List.of(
                                "CREATE TABLE IF NOT EXISTS `{prefix}world_visits` ("
                                        + "`player_uuid` VARCHAR(36) NOT NULL,"
                                        + "`server` VARCHAR(64) NOT NULL,"
                                        + "`world` VARCHAR(128) NOT NULL,"
                                        + "`first_enter_at` BIGINT NOT NULL,"
                                        + "PRIMARY KEY (`player_uuid`, `server`, `world`)"
                                        + ")",
                                "CREATE INDEX IF NOT EXISTS `idx_{prefix}world_visits_player` "
                                        + "ON `{prefix}world_visits` (`player_uuid`)"
                        ),
                        List.of(
                                "CREATE TABLE IF NOT EXISTS `{prefix}world_visits` ("
                                        + "`player_uuid` VARCHAR(36) NOT NULL,"
                                        + "`server` VARCHAR(64) NOT NULL,"
                                        + "`world` VARCHAR(128) NOT NULL,"
                                        + "`first_enter_at` BIGINT NOT NULL,"
                                        + "PRIMARY KEY (`player_uuid`, `server`, `world`),"
                                        + "INDEX `idx_yess_world_visits_player` (`player_uuid`)"
                                        + ") ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci"
                        )
                )
                .migrate(database);
    }

    // =========================================================================
    // 1. {prefix}world_last_locations CRUD
    // =========================================================================

    public void upsertLastLocation(@NotNull WorldLastLocationRecord record) throws SQLException {
        storage.database().execute(conn -> upsertLastLocationWithConn(conn, record));
    }

    @NotNull
    public CompletableFuture<Void> upsertLastLocationAsync(@NotNull WorldLastLocationRecord record) {
        return storage.runAsync(conn -> upsertLastLocationWithConn(conn, record));
    }

    public void upsertLastLocationsBatch(@NotNull Collection<WorldLastLocationRecord> records) throws SQLException {
        if (records.isEmpty()) {
            return;
        }
        storage.database().inTransaction(conn -> {
            for (WorldLastLocationRecord rec : records) {
                upsertLastLocationWithConn(conn, rec);
            }
            return null;
        });
    }

    @NotNull
    public CompletableFuture<Void> upsertLastLocationsBatchAsync(@NotNull Collection<WorldLastLocationRecord> records) {
        if (records.isEmpty()) {
            return CompletableFuture.completedFuture(null);
        }
        List<WorldLastLocationRecord> snapshot = List.copyOf(records);
        return storage.runAsync(conn -> {
            for (WorldLastLocationRecord rec : snapshot) {
                upsertLastLocationWithConn(conn, rec);
            }
        });
    }

    private void upsertLastLocationWithConn(@NotNull Connection conn, @NotNull WorldLastLocationRecord record) throws SQLException {
        String table = storage.table(TABLE_LAST_LOCATIONS);
        String sql = storage.isMysql()
                ? "INSERT INTO `" + table + "` (`player_uuid`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`updated_at`) "
                  + "VALUES (?,?,?,?,?,?,?,?,?) "
                  + "ON DUPLICATE KEY UPDATE `x`=VALUES(`x`),`y`=VALUES(`y`),`z`=VALUES(`z`),"
                  + "`yaw`=VALUES(`yaw`),`pitch`=VALUES(`pitch`),`updated_at`=VALUES(`updated_at`)"
                : "INSERT INTO `" + table + "` (`player_uuid`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`updated_at`) "
                  + "VALUES (?,?,?,?,?,?,?,?,?) "
                  + "ON CONFLICT(`player_uuid`,`server`,`world`) DO UPDATE SET "
                  + "`x`=excluded.`x`,`y`=excluded.`y`,`z`=excluded.`z`,"
                  + "`yaw`=excluded.`yaw`,`pitch`=excluded.`pitch`,`updated_at`=excluded.`updated_at`";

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
    public Optional<WorldLastLocationRecord> findLastLocation(
            @NotNull UUID playerUuid,
            @NotNull String server,
            @NotNull String world
    ) throws SQLException {
        return storage.database().withConnection(conn -> queryLastLocation(conn, playerUuid, server, world));
    }

    @NotNull
    public CompletableFuture<Optional<WorldLastLocationRecord>> findLastLocationAsync(
            @NotNull UUID playerUuid,
            @NotNull String server,
            @NotNull String world
    ) {
        return storage.supplyAsync(conn -> queryLastLocation(conn, playerUuid, server, world));
    }

    private Optional<WorldLastLocationRecord> queryLastLocation(
            @NotNull Connection conn,
            @NotNull UUID playerUuid,
            @NotNull String server,
            @NotNull String world
    ) throws SQLException {
        String sql = "SELECT `player_uuid`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`updated_at` "
                + "FROM `" + storage.table(TABLE_LAST_LOCATIONS) + "` "
                + "WHERE `player_uuid`=? AND LOWER(`server`)=LOWER(?) AND LOWER(`world`)=LOWER(?) "
                + "ORDER BY `updated_at` DESC LIMIT 1";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            ps.setString(2, server.trim());
            ps.setString(3, world.trim());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapLastLocation(rs)) : Optional.empty();
            }
        }
    }

    @NotNull
    public Map<String, WorldLastLocationRecord> findAllLastLocationsByPlayer(@NotNull UUID playerUuid) throws SQLException {
        return storage.database().withConnection(conn -> queryAllLastLocationsByPlayer(conn, playerUuid));
    }

    @NotNull
    public CompletableFuture<Map<String, WorldLastLocationRecord>> findAllLastLocationsByPlayerAsync(@NotNull UUID playerUuid) {
        return storage.supplyAsync(conn -> queryAllLastLocationsByPlayer(conn, playerUuid));
    }

    private Map<String, WorldLastLocationRecord> queryAllLastLocationsByPlayer(
            @NotNull Connection conn,
            @NotNull UUID playerUuid
    ) throws SQLException {
        String sql = "SELECT `player_uuid`,`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`updated_at` "
                + "FROM `" + storage.table(TABLE_LAST_LOCATIONS) + "` WHERE `player_uuid`=? ORDER BY `updated_at` DESC";
        Map<String, WorldLastLocationRecord> out = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            try (ResultSet rs = ps.executeQuery()) {
                while (rs.next()) {
                    WorldLastLocationRecord rec = mapLastLocation(rs);
                    out.putIfAbsent(rec.compositeWorldKey(), rec);
                }
            }
        }
        return out;
    }

    public boolean deleteLastLocation(
            @NotNull UUID playerUuid,
            @NotNull String server,
            @NotNull String world
    ) throws SQLException {
        return storage.database().withConnection(conn -> executeDeleteLastLocation(conn, playerUuid, server, world));
    }

    @NotNull
    public CompletableFuture<Boolean> deleteLastLocationAsync(
            @NotNull UUID playerUuid,
            @NotNull String server,
            @NotNull String world
    ) {
        return storage.supplyAsync(conn -> executeDeleteLastLocation(conn, playerUuid, server, world));
    }

    private boolean executeDeleteLastLocation(
            @NotNull Connection conn,
            @NotNull UUID playerUuid,
            @NotNull String server,
            @NotNull String world
    ) throws SQLException {
        String sql = "DELETE FROM `" + storage.table(TABLE_LAST_LOCATIONS) + "` "
                + "WHERE `player_uuid`=? AND LOWER(`server`)=LOWER(?) AND LOWER(`world`)=LOWER(?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            ps.setString(2, server.trim());
            ps.setString(3, world.trim());
            return ps.executeUpdate() > 0;
        }
    }

    public int deleteAllLastLocationsByPlayer(@NotNull UUID playerUuid) throws SQLException {
        return storage.database().withConnection(conn -> executeDeleteAllLastLocations(conn, playerUuid));
    }

    @NotNull
    public CompletableFuture<Integer> deleteAllLastLocationsByPlayerAsync(@NotNull UUID playerUuid) {
        return storage.supplyAsync(conn -> executeDeleteAllLastLocations(conn, playerUuid));
    }

    private int executeDeleteAllLastLocations(@NotNull Connection conn, @NotNull UUID playerUuid) throws SQLException {
        String sql = "DELETE FROM `" + storage.table(TABLE_LAST_LOCATIONS) + "` WHERE `player_uuid`=?";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            return ps.executeUpdate();
        }
    }

    // =========================================================================
    // 2. {prefix}world_spawns CRUD
    // =========================================================================

    public void upsertWorldSpawn(@NotNull WorldSpawnRecord record) throws SQLException {
        storage.database().execute(conn -> upsertWorldSpawnWithConn(conn, record));
    }

    @NotNull
    public CompletableFuture<Void> upsertWorldSpawnAsync(@NotNull WorldSpawnRecord record) {
        return storage.runAsync(conn -> upsertWorldSpawnWithConn(conn, record));
    }

    private void upsertWorldSpawnWithConn(@NotNull Connection conn, @NotNull WorldSpawnRecord record) throws SQLException {
        String table = storage.table(TABLE_SPAWNS);
        String sql = storage.isMysql()
                ? "INSERT INTO `" + table + "` (`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`updated_at`) "
                  + "VALUES (?,?,?,?,?,?,?,?) "
                  + "ON DUPLICATE KEY UPDATE `x`=VALUES(`x`),`y`=VALUES(`y`),`z`=VALUES(`z`),"
                  + "`yaw`=VALUES(`yaw`),`pitch`=VALUES(`pitch`),`updated_at`=VALUES(`updated_at`)"
                : "INSERT INTO `" + table + "` (`server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`updated_at`) "
                  + "VALUES (?,?,?,?,?,?,?,?) "
                  + "ON CONFLICT(`server`,`world`) DO UPDATE SET "
                  + "`x`=excluded.`x`,`y`=excluded.`y`,`z`=excluded.`z`,"
                  + "`yaw`=excluded.`yaw`,`pitch`=excluded.`pitch`,`updated_at`=excluded.`updated_at`";

        ServerLocation loc = record.location();
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, loc.server());
            ps.setString(2, loc.world());
            ps.setDouble(3, loc.x());
            ps.setDouble(4, loc.y());
            ps.setDouble(5, loc.z());
            ps.setFloat(6, loc.yaw());
            ps.setFloat(7, loc.pitch());
            ps.setLong(8, record.updatedAt());
            ps.executeUpdate();
        }
    }

    @NotNull
    public Optional<WorldSpawnRecord> findWorldSpawn(@NotNull String server, @NotNull String world) throws SQLException {
        return storage.database().withConnection(conn -> queryWorldSpawn(conn, server, world));
    }

    @NotNull
    public CompletableFuture<Optional<WorldSpawnRecord>> findWorldSpawnAsync(@NotNull String server, @NotNull String world) {
        return storage.supplyAsync(conn -> queryWorldSpawn(conn, server, world));
    }

    private Optional<WorldSpawnRecord> queryWorldSpawn(
            @NotNull Connection conn,
            @NotNull String server,
            @NotNull String world
    ) throws SQLException {
        String sql = "SELECT `server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`updated_at` "
                + "FROM `" + storage.table(TABLE_SPAWNS) + "` "
                + "WHERE LOWER(`server`)=LOWER(?) AND LOWER(`world`)=LOWER(?) "
                + "ORDER BY `updated_at` DESC LIMIT 1";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, server.trim());
            ps.setString(2, world.trim());
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() ? Optional.of(mapWorldSpawn(rs)) : Optional.empty();
            }
        }
    }

    @NotNull
    public Map<String, WorldSpawnRecord> findAllWorldSpawns() throws SQLException {
        return storage.database().withConnection(this::queryAllWorldSpawns);
    }

    @NotNull
    public CompletableFuture<Map<String, WorldSpawnRecord>> findAllWorldSpawnsAsync() {
        return storage.supplyAsync(this::queryAllWorldSpawns);
    }

    private Map<String, WorldSpawnRecord> queryAllWorldSpawns(@NotNull Connection conn) throws SQLException {
        String sql = "SELECT `server`,`world`,`x`,`y`,`z`,`yaw`,`pitch`,`updated_at` FROM `" + storage.table(TABLE_SPAWNS) + "`";
        Map<String, WorldSpawnRecord> out = new LinkedHashMap<>();
        try (PreparedStatement ps = conn.prepareStatement(sql);
             ResultSet rs = ps.executeQuery()) {
            while (rs.next()) {
                WorldSpawnRecord rec = mapWorldSpawn(rs);
                out.put(rec.compositeWorldKey(), rec);
            }
        }
        return out;
    }

    public boolean deleteWorldSpawn(@NotNull String server, @NotNull String world) throws SQLException {
        return storage.database().withConnection(conn -> executeDeleteWorldSpawn(conn, server, world));
    }

    @NotNull
    public CompletableFuture<Boolean> deleteWorldSpawnAsync(@NotNull String server, @NotNull String world) {
        return storage.supplyAsync(conn -> executeDeleteWorldSpawn(conn, server, world));
    }

    private boolean executeDeleteWorldSpawn(
            @NotNull Connection conn,
            @NotNull String server,
            @NotNull String world
    ) throws SQLException {
        String sql = "DELETE FROM `" + storage.table(TABLE_SPAWNS) + "` WHERE LOWER(`server`)=LOWER(?) AND LOWER(`world`)=LOWER(?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, server.trim());
            ps.setString(2, world.trim());
            return ps.executeUpdate() > 0;
        }
    }

    // =========================================================================
    // 3. {prefix}world_visits 首次进入跨服去重 CRUD
    // =========================================================================

    /**
     * 原子尝试登记玩家首次进入 {@code (server, world)}。
     *
     * @return 若本次为全网首次进入则返回 {@code true}；已进入过则返回 {@code false}
     */
    public boolean tryMarkFirstVisit(
            @NotNull UUID playerUuid,
            @NotNull String server,
            @NotNull String world,
            long nowMillis
    ) throws SQLException {
        return storage.database().withConnection(conn -> executeTryMarkFirstVisit(conn, playerUuid, server, world, nowMillis));
    }

    @NotNull
    public CompletableFuture<Boolean> tryMarkFirstVisitAsync(
            @NotNull UUID playerUuid,
            @NotNull String server,
            @NotNull String world,
            long nowMillis
    ) {
        return storage.supplyAsync(conn -> executeTryMarkFirstVisit(conn, playerUuid, server, world, nowMillis));
    }

    private boolean executeTryMarkFirstVisit(
            @NotNull Connection conn,
            @NotNull UUID playerUuid,
            @NotNull String server,
            @NotNull String world,
            long nowMillis
    ) throws SQLException {
        String table = storage.table(TABLE_VISITS);
        String sql = storage.isMysql()
                ? "INSERT IGNORE INTO `" + table + "` (`player_uuid`,`server`,`world`,`first_enter_at`) VALUES (?,?,?,?)"
                : "INSERT OR IGNORE INTO `" + table + "` (`player_uuid`,`server`,`world`,`first_enter_at`) VALUES (?,?,?,?)";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            ps.setString(2, normalizeKeyPart(server));
            ps.setString(3, normalizeKeyPart(world));
            ps.setLong(4, nowMillis);
            return ps.executeUpdate() > 0;
        }
    }

    public boolean hasVisited(@NotNull UUID playerUuid, @NotNull String server, @NotNull String world) throws SQLException {
        return storage.database().withConnection(conn -> queryHasVisited(conn, playerUuid, server, world));
    }

    @NotNull
    public CompletableFuture<Boolean> hasVisitedAsync(@NotNull UUID playerUuid, @NotNull String server, @NotNull String world) {
        return storage.supplyAsync(conn -> queryHasVisited(conn, playerUuid, server, world));
    }

    private boolean queryHasVisited(
            @NotNull Connection conn,
            @NotNull UUID playerUuid,
            @NotNull String server,
            @NotNull String world
    ) throws SQLException {
        String sql = "SELECT 1 FROM `" + storage.table(TABLE_VISITS) + "` "
                + "WHERE `player_uuid`=? AND `server`=? AND `world`=? LIMIT 1";
        try (PreparedStatement ps = conn.prepareStatement(sql)) {
            ps.setString(1, playerUuid.toString());
            ps.setString(2, normalizeKeyPart(server));
            ps.setString(3, normalizeKeyPart(world));
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next();
            }
        }
    }

    @NotNull
    public Set<String> findVisitedKeysByPlayer(@NotNull UUID playerUuid) throws SQLException {
        String sql = "SELECT `server`,`world` FROM `" + storage.table(TABLE_VISITS) + "` WHERE `player_uuid`=?";
        return storage.database().withConnection(conn -> {
            Set<String> out = new LinkedHashSet<>();
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                try (ResultSet rs = ps.executeQuery()) {
                    while (rs.next()) {
                        out.add(WorldCatalog.compositeKey(rs.getString("server"), rs.getString("world")));
                    }
                }
            }
            return out;
        });
    }

    public boolean deleteVisit(@NotNull UUID playerUuid, @NotNull String server, @NotNull String world) throws SQLException {
        String sql = "DELETE FROM `" + storage.table(TABLE_VISITS) + "` WHERE `player_uuid`=? AND `server`=? AND `world`=?";
        return storage.database().withConnection(conn -> {
            try (PreparedStatement ps = conn.prepareStatement(sql)) {
                ps.setString(1, playerUuid.toString());
                ps.setString(2, normalizeKeyPart(server));
                ps.setString(3, normalizeKeyPart(world));
                return ps.executeUpdate() > 0;
            }
        });
    }

    @NotNull
    private static String normalizeKeyPart(@NotNull String raw) {
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    @NotNull
    private static WorldLastLocationRecord mapLastLocation(@NotNull ResultSet rs) throws SQLException {
        return new WorldLastLocationRecord(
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
                rs.getLong("updated_at")
        );
    }

    @NotNull
    private static WorldSpawnRecord mapWorldSpawn(@NotNull ResultSet rs) throws SQLException {
        return new WorldSpawnRecord(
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
