package cn.yvmou.yess.core;

import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.database.DatabaseType;
import cn.yvmou.ylib.database.SqlFunction;
import cn.yvmou.ylib.scheduler.TestScheduler;
import cn.yvmou.yess.storage.StorageManager;
import org.bukkit.configuration.file.YamlConfiguration;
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
import java.util.Optional;
import java.util.UUID;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PlayerProfileServiceTest {

    @TempDir
    Path tempDir;

    private StorageManager storage;
    private PlayerProfileService service;

    @BeforeEach
    void setUp() throws Exception {
        Database db = new SimpleSqliteDb(tempDir.resolve("profile_test.db"));
        db.open();
        TestScheduler scheduler = TestScheduler.immediate();
        storage = new StorageManager(db, scheduler, Logger.getLogger("ProfileTest"));
        storage.initCoreSchema();
        CoreConfig cfg = CoreConfig.from(new YamlConfiguration());
        service = new PlayerProfileService(storage, scheduler, () -> cfg, Logger.getLogger("ProfileTest"));
    }

    @AfterEach
    void tearDown() {
        if (service != null) {
            service.shutdown();
        }
        if (storage != null) {
            storage.close();
        }
    }

    @Test
    void joinQuitAndOfflineLookup() throws Exception {
        UUID uuid = UUID.randomUUID();
        long joinTime = 1_700_000_000_000L;
        service.handleJoin(uuid, "Steve", "10.0.0.1", joinTime);

        Optional<PlayerProfile> cached = service.getCached(uuid);
        assertTrue(cached.isPresent());
        assertEquals("Steve", cached.get().name());
        assertEquals("10.0.0.1", cached.get().lastIp());

        // 模拟在线 90 秒后退出
        service.handleQuit(uuid, joinTime + 90_000L);

        PlayerProfile stored = storage.findPlayerProfile(uuid).orElseThrow();
        assertEquals(90L, stored.playtimeSeconds());

        Optional<PlayerProfile> byName = service.findByName("sTeVe").get();
        assertTrue(byName.isPresent());
        assertEquals(uuid, byName.get().uuid());
        assertEquals(90L, byName.get().playtimeSeconds());
    }

    private static final class SimpleSqliteDb implements Database {
        private final Path dbPath;
        private Connection conn;

        SimpleSqliteDb(Path dbPath) {
            this.dbPath = dbPath;
        }

        @Override
        public @NotNull DatabaseType getType() {
            return DatabaseType.SQLITE;
        }

        @Override
        public @NotNull String getTablePrefix() {
            return "yess_";
        }

        @Override
        public @NotNull String describe() {
            return "SQLite";
        }

        @Override
        public void open() throws SQLException {
            conn = DriverManager.getConnection("jdbc:sqlite:" + dbPath.toAbsolutePath());
            try (Statement st = conn.createStatement()) {
                st.execute("PRAGMA foreign_keys=ON");
            }
        }

        @Override
        public boolean isOpen() {
            return conn != null;
        }

        @Override
        public <T> T withConnection(@NotNull SqlFunction<T> work) throws SQLException {
            return work.apply(conn);
        }

        @Override
        public <T> T inTransaction(@NotNull SqlFunction<T> work) throws SQLException {
            return work.apply(conn);
        }

        @Override
        public void close() {
            if (conn != null) {
                try {
                    conn.close();
                } catch (SQLException ignored) {
                }
            }
        }
    }
}
