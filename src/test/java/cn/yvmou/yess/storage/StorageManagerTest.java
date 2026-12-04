package cn.yvmou.yess.storage;

import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.database.DatabaseType;
import cn.yvmou.ylib.database.SqlFunction;
import cn.yvmou.ylib.scheduler.TestScheduler;
import cn.yvmou.yess.core.PendingTeleport;
import cn.yvmou.yess.core.PlayerProfile;
import cn.yvmou.yess.core.ServerLocation;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StorageManagerTest {

    @TempDir
    Path tempDir;

    private SqliteTestDatabase testDb;
    private TestScheduler scheduler;
    private StorageManager storage;

    @BeforeEach
    void setUp() throws Exception {
        testDb = new SqliteTestDatabase(tempDir.resolve("yess_test.db"), "yess_");
        testDb.open();
        scheduler = TestScheduler.immediate();
        storage = new StorageManager(testDb, scheduler, Logger.getLogger("StorageManagerTest"));
        storage.initCoreSchema();
    }

    @AfterEach
    void tearDown() {
        if (storage != null) {
            storage.close();
        }
    }

    @Test
    void playerProfileCrudAndPlaytimeAccumulation() throws Exception {
        UUID uuid = UUID.randomUUID();
        long t0 = 1_700_000_000_000L;
        PlayerProfile created = new PlayerProfile(uuid, "Alex", t0, t0, "survival-1", 120L, "127.0.0.1");
        storage.upsertPlayerProfile(created);

        Optional<PlayerProfile> loaded = storage.findPlayerProfile(uuid);
        assertTrue(loaded.isPresent());
        assertEquals("Alex", loaded.get().name());
        assertEquals(120L, loaded.get().playtimeSeconds());
        assertEquals("127.0.0.1", loaded.get().lastIp());

        // 大小写不敏感按名称查找
        Optional<PlayerProfile> byName = storage.findPlayerProfileByName("aLeX");
        assertTrue(byName.isPresent());
        assertEquals(uuid, byName.get().uuid());

        // 累加游玩时长与换服更新
        storage.addPlaytime(uuid, 45L, t0 + 45_000L, "survival-2");
        PlayerProfile updated = storage.findPlayerProfile(uuid).orElseThrow();
        assertEquals(165L, updated.playtimeSeconds());
        assertEquals("survival-2", updated.lastServer());
        assertEquals(t0 + 45_000L, updated.lastSeen());
    }

    @Test
    void pendingTeleportAtomicClaimAndExpiry() throws Exception {
        UUID uuid = UUID.randomUUID();
        long now = System.currentTimeMillis();
        ServerLocation dest = new ServerLocation("survival-2", "world", 10.5, 70.0, -20.5, 45f, 0f);
        storage.savePendingTeleport(new PendingTeleport(uuid, dest, "home:base", now, now + 30_000L));

        // 目标服务器不匹配时不消费票据
        assertTrue(storage.claimPendingTeleport(uuid, "survival-1", now + 1000L).isEmpty());

        // 目标服务器匹配时原子领取并删除
        Optional<PendingTeleport> claimed = storage.claimPendingTeleport(uuid, "survival-2", now + 2000L);
        assertTrue(claimed.isPresent());
        assertEquals(dest, claimed.get().destination());
        assertEquals("home:base", claimed.get().reason());

        // 二次领取必须为空
        assertTrue(storage.claimPendingTeleport(uuid, "survival-2", now + 3000L).isEmpty());

        // 已过期票据自动丢弃并清理
        storage.savePendingTeleport(new PendingTeleport(uuid, dest, "expired", now - 60_000L, now - 1_000L));
        assertTrue(storage.claimPendingTeleport(uuid, "survival-2", now).isEmpty());
    }

    @Test
    void playerKvCrudAndNamespaceQueries() throws Exception {
        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();

        storage.setPlayerFlag(p1, "player-utility", "glow", true);
        storage.setPlayerKv(p1, "player-utility", "speed", "0.3");
        storage.setPlayerFlag(p2, "player-utility", "glow", false);
        storage.setPlayerKv(p1, "nick", "display", "<aqua>Legend</aqua>");

        assertTrue(storage.getPlayerFlag(p1, "player-utility", "glow", false));
        assertFalse(storage.getPlayerFlag(p2, "player-utility", "glow", true));
        assertEquals(Optional.of("0.3"), storage.getPlayerKv(p1, "player-utility", "speed"));

        Map<String, String> p1Util = storage.getPlayerKvNamespace(p1, "player-utility");
        assertEquals(2, p1Util.size());
        assertEquals("true", p1Util.get("glow"));
        assertEquals("0.3", p1Util.get("speed"));

        Map<UUID, String> allGlow = storage.findAllByKvKey("player-utility", "glow");
        assertEquals(2, allGlow.size());
        assertEquals("true", allGlow.get(p1));
        assertEquals("false", allGlow.get(p2));

        assertTrue(storage.deletePlayerKv(p1, "player-utility", "speed"));
        assertFalse(storage.deletePlayerKv(p1, "player-utility", "speed"));
        assertTrue(storage.getPlayerKv(p1, "player-utility", "speed").isEmpty());
    }

    @Test
    void asyncOperationsRunThroughScheduler() throws Exception {
        UUID p1 = UUID.randomUUID();
        var setFuture = storage.setPlayerKvAsync(p1, "afk", "reason", "dinner");
        setFuture.get();

        var getFuture = storage.getPlayerKvAsync(p1, "afk", "reason");
        assertEquals(Optional.of("dinner"), getFuture.get());
        assertFalse(scheduler.dispatches(TestScheduler.Scope.ASYNC).isEmpty());
    }

    /**
     * 轻量 SQLite 测试数据库实现（无需初始化 Bukkit/YLib 单例即可验证真实 SQL）。
     */
    static final class SqliteTestDatabase implements Database {
        private final Path dbPath;
        private final String prefix;
        private Connection conn;

        SqliteTestDatabase(Path dbPath, String prefix) {
            this.dbPath = dbPath;
            this.prefix = prefix;
        }

        @Override
        public @NotNull DatabaseType getType() {
            return DatabaseType.SQLITE;
        }

        @Override
        public @NotNull String getTablePrefix() {
            return prefix;
        }

        @Override
        public @NotNull String describe() {
            return "SQLite(" + dbPath.getFileName() + ")";
        }

        @Override
        public synchronized void open() throws SQLException {
            conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA journal_mode=WAL");
                st.execute("PRAGMA foreign_keys=ON");
            }
        }

        @Override
        public synchronized boolean isOpen() {
            try {
                return conn != null && !conn.isClosed();
            } catch (SQLException e) {
                return false;
            }
        }

        @Override
        public synchronized <T> T withConnection(@NotNull SqlFunction<T> work) throws SQLException {
            return work.apply(conn);
        }

        @Override
        public synchronized <T> T inTransaction(@NotNull SqlFunction<T> work) throws SQLException {
            boolean prev = conn.getAutoCommit();
            conn.setAutoCommit(false);
            try {
                T result = work.apply(conn);
                conn.commit();
                return result;
            } catch (SQLException | RuntimeException ex) {
                conn.rollback();
                throw ex;
            } finally {
                conn.setAutoCommit(prev);
            }
        }

        @Override
        public synchronized void close() {
            if (conn != null) {
                try {
                    conn.close();
                } catch (SQLException ignored) {
                }
                conn = null;
            }
        }
    }
}
