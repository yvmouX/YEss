package cn.yvmou.yess.module;

import cn.yvmou.ylib.messaging.BusMessage;
import cn.yvmou.ylib.messaging.BusSubscription;
import cn.yvmou.ylib.messaging.CrossServerBus;
import cn.yvmou.ylib.messaging.CrossServerMode;
import cn.yvmou.ylib.scheduler.TestScheduler;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.ModuleIds;
import cn.yvmou.yess.core.PendingTeleport;
import cn.yvmou.yess.core.ServerLocation;
import cn.yvmou.yess.module.home.HomeModule;
import cn.yvmou.yess.module.home.HomeRecord;
import cn.yvmou.yess.module.home.HomeRepository;
import cn.yvmou.yess.module.spawn.SpawnModule;
import cn.yvmou.yess.module.spawn.SpawnRecord;
import cn.yvmou.yess.module.spawn.SpawnRepository;
import cn.yvmou.yess.module.teleport.BackLocationRecord;
import cn.yvmou.yess.module.teleport.BackLocationRepository;
import cn.yvmou.yess.module.teleport.SafeRandomTeleportFinder;
import cn.yvmou.yess.module.teleport.TeleportModule;
import cn.yvmou.yess.module.tpa.TpaModule;
import cn.yvmou.yess.module.tpa.TpaRequest;
import cn.yvmou.yess.module.tpa.TpaRequestManager;
import cn.yvmou.yess.module.warp.WarpModule;
import cn.yvmou.yess.module.warp.WarpRecord;
import cn.yvmou.yess.module.warp.WarpRepository;
import cn.yvmou.yess.sync.CrossServerMessage;
import cn.yvmou.yess.sync.CrossServerService;
import cn.yvmou.yess.sync.TeleportOptions;
import com.destroystokyo.paper.event.player.PlayerPostRespawnEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.spigotmc.event.player.PlayerSpawnLocationEvent;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TeleportModulesTest {

    private ServerMock server;
    private TestScheduler scheduler;
    private InMemoryCrossServerBus fakeBus;
    private YEssPlugin plugin;
    private World world;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        world = server.addSimpleWorld("world");
        scheduler = TestScheduler.immediate();
        fakeBus = new InMemoryCrossServerBus("survival-1");

        YEssPlugin.setTestOverrides(new YEssPlugin.TestOverrides(
                scheduler,
                null,
                fakeBus,
                null
        ));
        plugin = MockBukkit.load(YEssPlugin.class);
        // 打开跨服总开关并保存以便测试跨服广播/定向消息路由
        plugin.getConfig().set("cross-server.enabled", true);
        plugin.getConfig().set("cross-server.transport", "redis");
        plugin.saveConfig();
        plugin.reloadCore();
    }

    @AfterEach
    void tearDown() {
        YEssPlugin.setTestOverrides(null);
        MockBukkit.unmock();
    }

    // =========================================================================
    // 1. 配置文件完整性、UTF-8 无 BOM 与模块零泄漏启停校验
    // =========================================================================

    @Test
    void moduleYamlResourcesAreValidUtf8WithoutBom() throws IOException {
        String[] modules = {"spawn", "home", "warp", "tpa", "teleport"};
        for (String id : modules) {
            String path = "modules/" + id + ".yml";
            byte[] bytes;
            try (InputStream in = getClass().getClassLoader().getResourceAsStream(path)) {
                assertNotNull(in, "Missing module default config resource: " + path);
                bytes = in.readAllBytes();
            }
            assertTrue(bytes.length > 0, "Empty resource: " + path);
            if (bytes.length >= 3) {
                boolean hasBom = (bytes[0] & 0xFF) == 0xEF
                        && (bytes[1] & 0xFF) == 0xBB
                        && (bytes[2] & 0xFF) == 0xBF;
                assertFalse(hasBom, "Module config must be UTF-8 without BOM: " + path);
            }
            YamlConfiguration yaml;
            try (InputStream in = getClass().getClassLoader().getResourceAsStream(path);
                 InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                yaml = YamlConfiguration.loadConfiguration(reader);
            }
            assertNotNull(yaml.getConfigurationSection("messages"), "Module YAML must define messages section: " + path);
        }
    }

    @Test
    void allFiveModulesRegisteredDisabledByDefaultAndCleanUpOnDisable() {
        String[] ids = {ModuleIds.SPAWN, ModuleIds.HOME, ModuleIds.WARP, ModuleIds.TPA, ModuleIds.TELEPORT};
        for (String id : ids) {
            var mod = plugin.moduleManager().getModule(id);
            assertTrue(mod.isPresent(), "TeleportModuleGroup must register module: " + id);
            assertFalse(mod.get().isEnabled(), "Module must default to disabled: " + id);
        }

        // 逐一启用并验证对应命令已注册
        for (String id : ids) {
            assertTrue(plugin.enableModuleAndSave(id), "Should enable module: " + id);
        }
        String[] expectedCommands = {
                "setspawn", "spawn",
                "sethome", "home", "delhome", "homes",
                "setwarp", "warp", "delwarp", "warps",
                "tpa", "tpahere", "tpaccept", "tpdeny", "tptoggle",
                "tp", "tphere", "tppos", "top", "back", "rtp"
        };
        for (String cmd : expectedCommands) {
            assertTrue(plugin.ylib().getCommandManager().isRegistered(cmd), "Command should be registered: " + cmd);
        }
        assertFalse(plugin.ylib().getCommandManager().isRegistered("tpignore"), "Should not register /tpignore alias");
        assertNotNull(plugin.placeholders().resolve(null, "home_count"));
        assertNotNull(plugin.placeholders().resolve(null, "home_max"));
        assertNotNull(plugin.placeholders().resolve(null, "tptoggle"));

        // 全部停用并验证命令与 PAPI 占位符零残留
        for (String id : ids) {
            assertTrue(plugin.disableModuleAndSave(id), "Should disable module: " + id);
        }
        for (String cmd : expectedCommands) {
            assertFalse(plugin.ylib().getCommandManager().isRegistered(cmd), "Command leaked after disable: " + cmd);
        }
        assertNull(plugin.placeholders().resolve(null, "home_count"));
        assertNull(plugin.placeholders().resolve(null, "home_max"));
        assertNull(plugin.placeholders().resolve(null, "tptoggle"));
    }

    // =========================================================================
    // 2. spawn 模块测试（建表 CRUD、主城命令、跨服缓存同步、首登与死亡重生）
    // =========================================================================

    @Test
    void spawnCrudCommandsCrossServerSyncFirstJoinAndRespawn() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.SPAWN));
        SpawnModule spawnMod = (SpawnModule) plugin.moduleManager().getModule(ModuleIds.SPAWN).orElseThrow();
        spawnMod.moduleConfig().set("teleport.warmup-seconds", 0);
        spawnMod.moduleConfig().set("teleport.cooldown-seconds", 0);

        // 准备安全方块地面
        prepareSafeSpot(world, 30, 70, -20);
        prepareSafeSpot(world, 0, 64, 0);

        // 1. Repository CRUD 校验（SQLite 真实迁移表）
        SpawnRepository repo = spawnMod.repository();
        ServerLocation hubLoc = new ServerLocation("survival-1", "world", 30.5, 70.0, -19.5, 90f, 0f);
        repo.upsert(new SpawnRecord("default", hubLoc, 1000L));
        Optional<SpawnRecord> loaded = repo.findByKey("DEFAULT");
        assertTrue(loaded.isPresent());
        assertEquals(hubLoc, loaded.get().location());

        // 2. /setspawn 命令写入、缓存刷新与跨服广播
        PlayerMock admin = server.addPlayer("SpawnAdmin");
        admin.setOp(true);
        admin.teleport(new Location(world, 30.5, 70.0, -19.5, 180f, 5f));
        fakeBus.published.clear();
        assertTrue(admin.performCommand("setspawn"));
        assertTrue(spawnMod.getCachedActiveSpawn().isPresent());
        assertEquals(30.5, spawnMod.getCachedActiveSpawn().get().location().x(), 1e-6);
        assertTrue(fakeBus.published.stream().anyMatch(m -> m.channel.equals(CrossServerService.busChannelForModule("spawn"))
                && m.payload.contains(SpawnModule.ACTION_SYNC_SPAWN)));

        // 3. /spawn 命令传送玩家回主城
        PlayerMock guest = server.addPlayer("GuestPlayer");
        guest.teleport(new Location(world, 0.5, 64.0, 0.5));
        assertTrue(guest.performCommand("spawn"));
        assertEquals(30.5, guest.getLocation().getX(), 1e-6);
        assertEquals(70.0, guest.getLocation().getY(), 1e-6);

        // 4. 死亡重生自动返回主城（非床/非重生锚重生 -> Paper/Canvas 路径原地修改重生点）
        PlayerRespawnEvent respawnEvent = new PlayerRespawnEvent(
                guest, new Location(world, 0.5, 64.0, 0.5), false, false, PlayerRespawnEvent.RespawnReason.DEATH);
        Bukkit.getPluginManager().callEvent(respawnEvent);
        assertEquals(30.5, respawnEvent.getRespawnLocation().getX(), 1e-6);
        assertEquals(70.0, respawnEvent.getRespawnLocation().getY(), 1e-6);

        // 尊重床重生点与重生锚重生点
        Location bedLoc = new Location(world, 12.5, 64.0, 12.5);
        PlayerRespawnEvent bedRespawn = new PlayerRespawnEvent(
                guest, bedLoc, true, false, PlayerRespawnEvent.RespawnReason.DEATH);
        Bukkit.getPluginManager().callEvent(bedRespawn);
        assertEquals(12.5, bedRespawn.getRespawnLocation().getX(), 1e-6);

        Location anchorLoc = new Location(world, 18.5, 64.0, 18.5);
        PlayerRespawnEvent anchorRespawn = new PlayerRespawnEvent(
                guest, anchorLoc, false, true, PlayerRespawnEvent.RespawnReason.DEATH);
        Bukkit.getPluginManager().callEvent(anchorRespawn);
        assertEquals(18.5, anchorRespawn.getRespawnLocation().getX(), 1e-6);

        // 5. 跨服 sync_spawn 广播更新缓存，且跨服主城重生通过 onPostRespawn 延迟写入跨服传送票据
        ServerLocation remoteHub = new ServerLocation("lobby", "hub_world", 100.5, 80.0, 100.5, 0f, 0f);
        CrossServerMessage syncMsg = CrossServerMessage.builder("lobby", ModuleIds.SPAWN, SpawnModule.ACTION_SYNC_SPAWN)
                .put("spawnKey", "default")
                .put("location", remoteHub)
                .put("updatedAt", System.currentTimeMillis())
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.SPAWN), "lobby", syncMsg.toJson());
        assertEquals("lobby", spawnMod.getCachedActiveSpawn().orElseThrow().location().server());

        // 床重生时跨服主城同样保持尊重（不触发跨服传送票据）
        Bukkit.getPluginManager().callEvent(new PlayerRespawnEvent(
                guest, bedLoc, true, false, PlayerRespawnEvent.RespawnReason.DEATH));
        Bukkit.getPluginManager().callEvent(new PlayerPostRespawnEvent(guest, bedLoc, true));
        scheduler.tick(5L);
        assertTrue(plugin.storage().claimPendingTeleport(guest.getUniqueId(), "lobby", System.currentTimeMillis()).isEmpty());

        // 重生锚重生时（即使 Paper PlayerPostRespawnEvent 仅提供 isBedSpawn）跨服主城同样保持尊重
        Bukkit.getPluginManager().callEvent(new PlayerRespawnEvent(
                guest, anchorLoc, false, true, PlayerRespawnEvent.RespawnReason.DEATH));
        Bukkit.getPluginManager().callEvent(new PlayerPostRespawnEvent(guest, anchorLoc, false));
        scheduler.tick(5L);
        assertTrue(plugin.storage().claimPendingTeleport(guest.getUniqueId(), "lobby", System.currentTimeMillis()).isEmpty(),
                "Anchor respawn must still be respected when cross-server post-respawn fires");

        // 非床重生时通过 onPostRespawn 延迟 2 tick 触发跨服回主城票据
        Bukkit.getPluginManager().callEvent(new PlayerRespawnEvent(
                guest, new Location(world, 0.5, 64.0, 0.5), false, false, PlayerRespawnEvent.RespawnReason.DEATH));
        Bukkit.getPluginManager().callEvent(new PlayerPostRespawnEvent(guest, new Location(world, 0.5, 64.0, 0.5), false));
        scheduler.tick(5L);
        Optional<PendingTeleport> crossTicket = plugin.storage()
                .claimPendingTeleport(guest.getUniqueId(), "lobby", System.currentTimeMillis());
        assertTrue(crossTicket.isPresent(), "Cross-server spawn respawn should create pending teleport ticket via onPostRespawn");
        assertEquals("spawn:respawn", crossTicket.get().reason());
        assertEquals(100.5, crossTicket.get().destination().x(), 1e-6);

        // 6. 切换 global-spawn: false 使用本服独立主城键
        spawnMod.moduleConfig().set("global-spawn", false);
        assertEquals("survival-1", spawnMod.activeSpawnKey());

        assertTrue(repo.delete("default"));
        assertTrue(repo.findByKey("default").isEmpty());

        // 7. 停用模块后自动注销跨平台重生订阅（零泄漏）
        spawnMod.moduleConfig().set("global-spawn", true);
        repo.upsert(new SpawnRecord("default", hubLoc, 2000L));
        spawnMod.refreshCacheAsync();
        assertTrue(plugin.disableModuleAndSave(ModuleIds.SPAWN));
        Location afterDisableOrigin = new Location(world, 2.5, 64.0, 2.5);
        PlayerRespawnEvent afterDisableRespawn = new PlayerRespawnEvent(
                guest, afterDisableOrigin, false, false, PlayerRespawnEvent.RespawnReason.DEATH);
        Bukkit.getPluginManager().callEvent(afterDisableRespawn);
        assertEquals(2.5, afterDisableRespawn.getRespawnLocation().getX(), 1e-6,
                "Disabled spawn module must not intercept respawn events");
    }

    @Test
    void spawnFirstJoinDeferredFlagSafeLocationAndWarningLog() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.SPAWN));
        SpawnModule spawnMod = (SpawnModule) plugin.moduleManager().getModule(ModuleIds.SPAWN).orElseThrow();
        spawnMod.moduleConfig().set("first-join.enabled", true);
        spawnMod.moduleConfig().set("first-join.delay-ticks", 1);
        spawnMod.moduleConfig().set("teleport.warmup-seconds", 0);

        List<String> warningLogs = new CopyOnWriteArrayList<>();
        Handler logCapture = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record != null && record.getLevel().intValue() >= Level.WARNING.intValue()
                        && record.getMessage() != null) {
                    warningLogs.add(record.getMessage());
                }
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };
        plugin.getLogger().addHandler(logCapture);
        try {
            // 1. 未设置主城时首次入服：不得提前写入 first_join_done，并输出 WARNING 日志
            PlayerMock newbieNoSpawn = server.addPlayer("NewbieNoSpawn");
            scheduler.tick(3L);
            assertFalse(plugin.storage().getPlayerFlag(
                            newbieNoSpawn.getUniqueId(), ModuleIds.SPAWN, SpawnModule.KV_FIRST_JOIN_DONE, false),
                    "first_join_done must not be marked when spawn is not configured");
            assertTrue(warningLogs.stream().anyMatch(msg -> msg.contains("spawn:first-join") && msg.contains("尚未设置")),
                    "Should log WARNING when first-join spawn is missing, got: " + warningLogs);

            // 2. 主城设在不安全悬空点且模块 safe-location=true：传送失败、不落标、输出 WARNING
            warningLogs.clear();
            for (int dx = -2; dx <= 2; dx++) {
                for (int dz = -2; dz <= 2; dz++) {
                    for (int y = 75; y <= 95; y++) {
                        world.getBlockAt(100 + dx, y, 100 + dz).setType(Material.AIR);
                    }
                }
            }
            ServerLocation unsafeLoc = new ServerLocation("survival-1", "world", 100.5, 85.0, 100.5, 0f, 0f);
            spawnMod.repository().upsert(new SpawnRecord("default", unsafeLoc, 1000L));
            spawnMod.refreshCacheAsync();
            spawnMod.moduleConfig().set("teleport.safe-location", true);

            PlayerMock newbieUnsafe = server.addPlayer("NewbieUnsafe");
            scheduler.tick(3L);
            assertFalse(plugin.storage().getPlayerFlag(
                            newbieUnsafe.getUniqueId(), ModuleIds.SPAWN, SpawnModule.KV_FIRST_JOIN_DONE, false),
                    "first_join_done must not be marked when first-join teleport fails due to UNSAFE_LOCATION");
            assertTrue(warningLogs.stream().anyMatch(msg -> msg.contains("UNSAFE_LOCATION")),
                    "Should log WARNING with UNSAFE_LOCATION, got: " + warningLogs);

            // 3. 模块级 teleport.safe-location=false（即使核心 safe-location-check=true）：放行传送并落标
            warningLogs.clear();
            spawnMod.moduleConfig().set("teleport.safe-location", false);
            PlayerMock newbieBypassSafe = server.addPlayer("NewbieBypassSafe");
            scheduler.tick(3L);
            assertEquals(100.5, newbieBypassSafe.getLocation().getX(), 1e-6);
            assertEquals(85.0, newbieBypassSafe.getLocation().getY(), 1e-6);
            assertTrue(plugin.storage().getPlayerFlag(
                            newbieBypassSafe.getUniqueId(), ModuleIds.SPAWN, SpawnModule.KV_FIRST_JOIN_DONE, false),
                    "first_join_done should be marked once module safe-location=false teleport succeeds");

            // 4. 设置安全主城且 safe-location=true：首次入服成功落地并写入 first_join_done=true
            spawnMod.moduleConfig().set("teleport.safe-location", true);
            prepareSafeSpot(world, 30, 70, -20);
            ServerLocation safeHub = new ServerLocation("survival-1", "world", 30.5, 70.0, -19.5, 90f, 0f);
            spawnMod.repository().upsert(new SpawnRecord("default", safeHub, 2000L));
            spawnMod.refreshCacheAsync();

            PlayerMock newbieOk = server.addPlayer("NewbieOk");
            scheduler.tick(3L);
            assertEquals(30.5, newbieOk.getLocation().getX(), 1e-6);
            assertEquals(70.0, newbieOk.getLocation().getY(), 1e-6);
            assertTrue(plugin.storage().getPlayerFlag(
                            newbieOk.getUniqueId(), ModuleIds.SPAWN, SpawnModule.KV_FIRST_JOIN_DONE, false),
                    "first_join_done must be written after successful first-join spawn teleport");
        } finally {
            plugin.getLogger().removeHandler(logCapture);
        }
    }

    @Test
    void spawnLocationEventsHandleJoinBypassCrossServerTicketAndZeroLeakOnDisable() throws Exception {
        World cityWorld = server.addSimpleWorld("worlds_city");
        prepareSafeSpot(cityWorld, 20, 70, 20);
        prepareSafeSpot(world, 0, 64, 0);

        assertTrue(plugin.enableModuleAndSave(ModuleIds.SPAWN));
        SpawnModule spawnMod = (SpawnModule) plugin.moduleManager().getModule(ModuleIds.SPAWN).orElseThrow();
        spawnMod.moduleConfig().set("first-join.enabled", true);
        spawnMod.moduleConfig().set("join.enabled", true);
        spawnMod.moduleConfig().set("teleport.safe-location", true);
        spawnMod.saveModuleConfig();

        ServerLocation cityHub = new ServerLocation("survival-1", "worlds_city", 20.5, 70.0, 20.5, 180f, 0f);
        spawnMod.repository().upsert(new SpawnRecord("default", cityHub, System.currentTimeMillis()));
        spawnMod.refreshCacheAsync();

        // 1. join.enabled=true 且玩家拥有 yess.spawn.bypass-join 且已首登过 -> 不改写出生点
        PlayerMock builder = new PlayerMock(server, "BypassBuilder", UUID.randomUUID());
        builder.addAttachment(plugin, SpawnModule.PERM_BYPASS_JOIN, true);
        plugin.storage().setPlayerFlag(builder.getUniqueId(), ModuleIds.SPAWN, SpawnModule.KV_FIRST_JOIN_DONE, true);
        Location buildSite = new Location(world, 12.5, 64.0, 12.5);
        PlayerSpawnLocationEvent bypassEvt = new PlayerSpawnLocationEvent(builder, buildSite);
        Bukkit.getPluginManager().callEvent(bypassEvt);
        assertEquals("world", bypassEvt.getSpawnLocation().getWorld().getName(),
                "Player with yess.spawn.bypass-join must keep original spawn location when first_join_done=true");

        // 2. 携带指向本服的跨服落地票据 -> 同步与异步出生定位事件均不得抢占
        UUID ticketUserId = UUID.randomUUID();
        long now = System.currentTimeMillis();
        plugin.storage().savePendingTeleport(new PendingTeleport(
                ticketUserId,
                new ServerLocation("survival-1", "world", 50.5, 64.0, 50.5, 0f, 0f),
                "world:survival-1:world",
                now,
                now + 30_000L
        ));
        AtomicReference<Location> asyncTicketOut = new AtomicReference<>();
        spawnMod.handleAsyncSpawnLocation(ticketUserId, true, asyncTicketOut::set);
        assertNull(asyncTicketOut.get(), "Async spawn location must not hijack incoming cross-server teleport ticket");

        PlayerMock ticketPlayer = new PlayerMock(server, "TicketTraveler", ticketUserId);
        PlayerSpawnLocationEvent ticketEvt = new PlayerSpawnLocationEvent(ticketPlayer, new Location(world, 0.5, 64.0, 0.5));
        Bukkit.getPluginManager().callEvent(ticketEvt);
        assertEquals("world", ticketEvt.getSpawnLocation().getWorld().getName(),
                "Sync spawn location must not hijack incoming cross-server teleport ticket");

        // 3. 异步出生定位事件不校验区块方块（即使主城位于悬空坐标也能直接设置精确坐标，避免异步线程访问 world.getBlockAt）
        UUID asyncNewbieId = UUID.randomUUID();
        ServerLocation skyHub = new ServerLocation("survival-1", "worlds_city", 88.5, 120.0, 88.5, 0f, 0f);
        spawnMod.repository().upsert(new SpawnRecord("default", skyHub, System.currentTimeMillis()));
        spawnMod.refreshCacheAsync();
        AtomicReference<Location> asyncSkyOut = new AtomicReference<>();
        spawnMod.handleAsyncSpawnLocation(asyncNewbieId, true, asyncSkyOut::set);
        assertNotNull(asyncSkyOut.get(), "Async spawn location must directly apply configured spawn without async block checks");
        assertEquals("worlds_city", asyncSkyOut.get().getWorld().getName());
        assertEquals(88.5, asyncSkyOut.get().getX(), 1e-6);

        // 4. 停用 spawn 模块后，动态注册的出生定位监听器必须零残留注销
        spawnMod.repository().upsert(new SpawnRecord("default", cityHub, System.currentTimeMillis()));
        spawnMod.refreshCacheAsync();
        assertTrue(plugin.disableModuleAndSave(ModuleIds.SPAWN));
        PlayerMock afterDisable = new PlayerMock(server, "AfterDisableNewbie", UUID.randomUUID());
        PlayerSpawnLocationEvent afterEvt = new PlayerSpawnLocationEvent(afterDisable, new Location(world, 0.5, 64.0, 0.5));
        Bukkit.getPluginManager().callEvent(afterEvt);
        assertEquals("world", afterEvt.getSpawnLocation().getWorld().getName(),
                "Disabled spawn module must unregister spawn location listener with zero leak");
    }

    // =========================================================================
    // 3. home 模块测试（建表 CRUD、权限上限计算、世界黑名单、PAPI 与命令）
    // =========================================================================

    @Test
    void homeCrudLimitCalculationWorldBlacklistPapiAndCommands() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.HOME));
        HomeModule homeMod = (HomeModule) plugin.moduleManager().getModule(ModuleIds.HOME).orElseThrow();
        homeMod.moduleConfig().set("teleport.warmup-seconds", 0);
        homeMod.moduleConfig().set("teleport.cooldown-seconds", 0);
        homeMod.moduleConfig().set("default-limit", 2);
        homeMod.moduleConfig().set("disabled-worlds", List.of("blocked_world"));

        prepareSafeSpot(world, 15, 66, 15);
        prepareSafeSpot(world, 50, 68, -10);
        prepareSafeSpot(world, 0, 64, 0);

        // 1. Repository CRUD
        HomeRepository repo = homeMod.repository();
        UUID ownerId = UUID.randomUUID();
        ServerLocation loc1 = new ServerLocation("survival-1", "world", 15.5, 66.0, 15.5, 0f, 0f);
        repo.upsert(new HomeRecord(ownerId, "Base", loc1, 1000L, 1000L));
        Optional<HomeRecord> fetched = repo.findOne(ownerId, "base");
        assertTrue(fetched.isPresent());
        assertEquals(1000L, fetched.get().createdAt());
        assertEquals(1, repo.countByOwner(ownerId));

        // 2. 权限上限计算（默认 / 多重 limit.<n> 取最大 / unlimited）
        PlayerMock vip = server.addPlayer("VipPlayer");
        assertEquals(2, HomeModule.calculateHomeLimit(vip, 2));
        vip.addAttachment(plugin, "yess.home.limit.3", true);
        vip.addAttachment(plugin, "yess.home.limit.7", true);
        assertEquals(7, HomeModule.calculateHomeLimit(vip, 2));
        assertEquals("7", plugin.placeholders().resolve(vip, "home_max"));

        vip.addAttachment(plugin, HomeModule.PERM_LIMIT_UNLIMITED, true);
        assertEquals(HomeModule.UNLIMITED, HomeModule.calculateHomeLimit(vip, 2));
        assertEquals("∞", plugin.placeholders().resolve(vip, "home_max"));

        // 3. 普通玩家上限限制 + 覆盖已有家允许 + PAPI 实时更新
        PlayerMock player = server.addPlayer("HomeOwner");
        player.teleport(new Location(world, 15.5, 66.0, 15.5));
        assertTrue(player.performCommand("sethome base"));
        assertEquals("1", plugin.placeholders().resolve(player, "home_count"));
        assertEquals("2", plugin.placeholders().resolve(player, "home_max"));

        player.teleport(new Location(world, 50.5, 68.0, -9.5));
        assertTrue(player.performCommand("sethome mine"));
        assertEquals("2", plugin.placeholders().resolve(player, "home_count"));

        // 达到上限 2/2 后新建第 3 个家被拒，但覆盖已有家 base 允许
        assertTrue(player.performCommand("sethome extra"));
        assertEquals(2, homeMod.getCachedHomes(player.getUniqueId()).size());
        assertTrue(player.performCommand("sethome base"));
        assertEquals(50.5, homeMod.getCachedHomes(player.getUniqueId()).get("base").location().x(), 1e-6);

        // 4. 禁止设家世界黑名单校验
        World blockedWorld = server.addSimpleWorld("blocked_world");
        player.teleport(new Location(blockedWorld, 0.5, 64.0, 0.5));
        assertTrue(homeMod.isWorldDisabled("BLOCKED_WORLD"));
        assertTrue(player.performCommand("delhome mine"));
        assertEquals(1, homeMod.getCachedHomes(player.getUniqueId()).size());
        assertTrue(player.performCommand("sethome netherbase"));
        assertFalse(homeMod.getCachedHomes(player.getUniqueId()).containsKey("netherbase"));

        // 5. 仅剩 1 个家时，直接 /home 无参数直传
        player.teleport(new Location(world, 0.5, 64.0, 0.5));
        assertTrue(player.performCommand("home"));
        assertEquals(50.5, player.getLocation().getX(), 1e-6);
        assertEquals(68.0, player.getLocation().getY(), 1e-6);
    }

    // =========================================================================
    // 4. warp 模块测试（建表 CRUD、贪婪描述、独立地标权限、跨服同步）
    // =========================================================================

    @Test
    void warpCrudGreedyDescriptionPermissionsAndCrossServerSync() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.WARP));
        WarpModule warpMod = (WarpModule) plugin.moduleManager().getModule(ModuleIds.WARP).orElseThrow();
        warpMod.moduleConfig().set("teleport.warmup-seconds", 0);
        warpMod.moduleConfig().set("teleport.cooldown-seconds", 0);

        prepareSafeSpot(world, 80, 72, 40);
        prepareSafeSpot(world, 0, 64, 0);

        // 1. /setwarp 支持多词贪婪描述
        PlayerMock admin = server.addPlayer("WarpAdmin");
        admin.setOp(true);
        admin.teleport(new Location(world, 80.5, 72.0, 40.5));
        assertTrue(admin.performCommand("setwarp market 商业中心 自由交易广场"));

        WarpRecord market = warpMod.getCachedWarp("market").orElseThrow();
        assertEquals("商业中心 自由交易广场", market.description());
        assertEquals(80.5, market.location().x(), 1e-6);

        // 2. 独立地标权限校验（per-warp-permission 与 permissionRequired）
        WarpRepository repo = warpMod.repository();
        WarpRecord vipArea = new WarpRecord(
                "vip_lounge",
                new ServerLocation("survival-1", "world", 80.5, 72.0, 40.5, 0f, 0f),
                "VIP 专属休息室",
                true,
                "WarpAdmin",
                System.currentTimeMillis()
        );
        repo.upsert(vipArea);
        warpMod.refreshCacheAsync();

        PlayerMock normal = server.addPlayer("NormalPlayer");
        normal.teleport(new Location(world, 0.5, 64.0, 0.5));
        assertTrue(WarpModule.checkWarpPermission(normal, market, false));
        assertFalse(WarpModule.checkWarpPermission(normal, vipArea, false));
        assertFalse(WarpModule.checkWarpPermission(normal, market, true));

        // 赋予独立权限后允许前往
        normal.addAttachment(plugin, "yess.warp.use.vip_lounge", true);
        assertTrue(WarpModule.checkWarpPermission(normal, vipArea, false));
        assertTrue(normal.performCommand("warp vip_lounge"));
        assertEquals(80.5, normal.getLocation().getX(), 1e-6);

        // 3. 跨服 sync_warp 与 delete_warp 同步缓存
        ServerLocation remoteWarpLoc = new ServerLocation("survival-2", "resource", 10.5, 65.0, 10.5, 0f, 0f);
        CrossServerMessage syncWarp = CrossServerMessage.builder("survival-2", ModuleIds.WARP, WarpModule.ACTION_SYNC_WARP)
                .put("warpName", "resource_zone")
                .put("location", remoteWarpLoc)
                .put("description", "资源服采集区")
                .put("permissionRequired", false)
                .put("createdBy", "Admin2")
                .put("updatedAt", System.currentTimeMillis())
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.WARP), "survival-2", syncWarp.toJson());
        assertTrue(warpMod.getCachedWarp("resource_zone").isPresent());
        assertEquals("survival-2", warpMod.getCachedWarp("resource_zone").get().location().server());

        CrossServerMessage delWarp = CrossServerMessage.builder("survival-2", ModuleIds.WARP, WarpModule.ACTION_DELETE_WARP)
                .put("warpName", "resource_zone")
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.WARP), "survival-2", delWarp.toJson());
        assertTrue(warpMod.getCachedWarp("resource_zone").isEmpty());

        // 4. /delwarp 删除地标
        assertTrue(admin.performCommand("delwarp market"));
        assertTrue(warpMod.getCachedWarp("market").isEmpty());
        assertTrue(repo.findByName("market").isEmpty());
    }

    // =========================================================================
    // 5. tpa 模块测试（状态机、防重复、过期清理、同服与跨服互传、tptoggle）
    // =========================================================================

    @Test
    void tpaStateMachineSameServerAndCrossServerFlows() {
        // 1. 纯状态机验证（重复防刷、多请求按最新/按名消费、超时过期）
        TpaRequestManager mgr = new TpaRequestManager();
        UUID aliceId = UUID.randomUUID();
        UUID bobId = UUID.randomUUID();
        UUID carolId = UUID.randomUUID();
        long t0 = 1_000_000L;

        TpaRequest r1 = new TpaRequest(UUID.randomUUID(), TpaRequest.Type.TPA,
                aliceId, "Alice", "s1", bobId, "Bob", "s1", t0, t0 + 30_000L);
        assertTrue(mgr.addIncoming(r1, t0));
        assertFalse(mgr.addIncoming(r1, t0 + 1000L), "Duplicate request from same requester must be rejected");

        TpaRequest r2 = new TpaRequest(UUID.randomUUID(), TpaRequest.Type.TPAHERE,
                carolId, "Carol", "s2", bobId, "Bob", "s1", t0 + 2000L, t0 + 32_000L);
        assertTrue(mgr.addIncoming(r2, t0 + 2000L));
        assertEquals(List.of("Alice", "Carol"), mgr.matchPendingRequesterNames(bobId, "", t0 + 3000L));

        // 不传名消费最新一条（Carol）
        Optional<TpaRequest> latest = mgr.consumeIncoming(bobId, null, t0 + 3000L);
        assertTrue(latest.isPresent());
        assertEquals("Carol", latest.get().requesterName());

        // 超时过期自动清理 Alice 的请求
        List<TpaRequest> expired = mgr.pruneExpired(t0 + 40_000L);
        assertEquals(1, expired.size());
        assertEquals("Alice", expired.get(0).requesterName());
        assertTrue(mgr.consumeIncoming(bobId, "Alice", t0 + 40_000L).isEmpty());

        // 2. 启用模块并验证同服 /tpa + /tpaccept 与 /tptoggle
        assertTrue(plugin.enableModuleAndSave(ModuleIds.TPA));
        TpaModule tpaMod = (TpaModule) plugin.moduleManager().getModule(ModuleIds.TPA).orElseThrow();
        tpaMod.moduleConfig().set("teleport.warmup-seconds", 0);
        tpaMod.moduleConfig().set("request-cooldown-seconds", 0);

        prepareSafeSpot(world, 0, 64, 0);
        prepareSafeSpot(world, 40, 70, 40);

        PlayerMock sender = server.addPlayer("Requester");
        PlayerMock receiver = server.addPlayer("Receiver");
        sender.teleport(new Location(world, 0.5, 64.0, 0.5));
        receiver.teleport(new Location(world, 40.5, 70.0, 40.5));

        assertTrue(sender.performCommand("tpa Receiver"));
        // 验证目标收到的提示包含可点击的 /tpaccept 与 /tpdeny 按钮，且播放了 tpa-request 音效
        Component receivedMsg = receiver.nextComponentMessage();
        assertNotNull(receivedMsg);
        assertTrue(containsClickCommand(receivedMsg, "/tpaccept Requester"), "TPA prompt must contain clickable /tpaccept button");
        assertTrue(containsClickCommand(receivedMsg, "/tpdeny Requester"), "TPA prompt must contain clickable /tpdeny button");
        assertEquals(1L, countHeardSound(receiver, "entity.experience_orb.pickup"),
                "Local TPA request should play tpa-request sound");

        assertTrue(receiver.performCommand("tpaccept"));
        assertEquals(40.5, sender.getLocation().getX(), 1e-6);
        assertEquals(70.0, sender.getLocation().getY(), 1e-6);
        assertEquals(1L, countHeardSound(sender, "entity.enderman.teleport"),
                "Accepted TPA teleport should play complete sound");

        // 3. /tptoggle 持久化与拦截 + %yess_tptoggle% 占位符切换 + 跨服同步
        assertEquals("false", plugin.placeholders().resolve(null, "tptoggle"));
        assertEquals("false", plugin.placeholders().resolve(receiver, "tptoggle"));
        assertTrue(receiver.performCommand("tptoggle"));
        assertTrue(tpaMod.isBlockingRequests(receiver.getUniqueId()));
        assertEquals("true", plugin.placeholders().resolve(receiver, "tptoggle"));
        assertTrue(plugin.storage().getPlayerFlagAsync(receiver.getUniqueId(), ModuleIds.TPA, "blocked", false).join());
        assertTrue(sender.performCommand("tpa Receiver"));
        assertTrue(tpaMod.requestManager().getPendingForTarget(receiver.getUniqueId(), System.currentTimeMillis()).isEmpty());
        // 关闭免打扰
        assertTrue(receiver.performCommand("tptoggle"));
        assertFalse(tpaMod.isBlockingRequests(receiver.getUniqueId()));
        assertEquals("false", plugin.placeholders().resolve(receiver, "tptoggle"));

        // 模拟远端服务器同步 toggle_sync -> %yess_tptoggle% 实时跟随更新
        CrossServerMessage remoteBlock = CrossServerMessage.builder("survival-2", ModuleIds.TPA, TpaModule.ACTION_TOGGLE_SYNC)
                .put("playerUuid", receiver.getUniqueId())
                .put("blocked", true)
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.TPA), "survival-2", remoteBlock.toJson());
        assertEquals("true", plugin.placeholders().resolve(receiver, "tptoggle"));

        // 自定义 modules/tpa.yml 的 papi.blocked / papi.allowed 返回值
        tpaMod.moduleConfig().set("papi.blocked", "yes");
        tpaMod.moduleConfig().set("papi.allowed", "no");
        assertEquals("yes", plugin.placeholders().resolve(receiver, "tptoggle"));

        CrossServerMessage remoteAllow = CrossServerMessage.builder("survival-2", ModuleIds.TPA, TpaModule.ACTION_TOGGLE_SYNC)
                .put("playerUuid", receiver.getUniqueId())
                .put("blocked", false)
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.TPA), "survival-2", remoteAllow.toJson());
        assertEquals("no", plugin.placeholders().resolve(receiver, "tptoggle"));

        // 恢复默认 papi 返回值
        tpaMod.moduleConfig().set("papi.blocked", "true");
        tpaMod.moduleConfig().set("papi.allowed", "false");

        // 4. 跨服收到远端 TPA 请求并在本服接受 -> 播放 tpa-request 音效并向远端发 accept_execute
        long beforeRemoteSounds = countHeardSound(receiver, "entity.experience_orb.pickup");
        UUID remoteReqUuid = UUID.randomUUID();
        CrossServerMessage remoteJoin = CrossServerMessage.builder("survival-2", CrossServerService.CORE_MODULE, "player_join")
                .put("uuid", remoteReqUuid)
                .put("name", "RemoteAlice")
                .put("server", "survival-2")
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(CrossServerService.CORE_MODULE), "survival-2", remoteJoin.toJson());

        long now = System.currentTimeMillis();
        CrossServerMessage remoteTpa = CrossServerMessage.builder("survival-2", ModuleIds.TPA, TpaModule.ACTION_REQUEST)
                .targetServer("survival-1")
                .put("requestId", UUID.randomUUID())
                .put("type", "TPA")
                .put("requesterUuid", remoteReqUuid)
                .put("requesterName", "RemoteAlice")
                .put("requesterServer", "survival-2")
                .put("targetUuid", receiver.getUniqueId())
                .put("targetName", receiver.getName())
                .put("createdAt", now)
                .put("expiresAt", now + 60_000L)
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.TPA), "survival-2", remoteTpa.toJson());

        assertEquals(1, tpaMod.requestManager().getPendingForTarget(receiver.getUniqueId(), now + 1000L).size());
        long afterRemoteSounds = countHeardSound(receiver, "entity.experience_orb.pickup");
        assertEquals(beforeRemoteSounds + 1, afterRemoteSounds, "Cross-server TPA request must play tpa-request sound");

        // 验证 modules/tpa.yml 独立音效覆盖（sound.override: true）与静音覆盖（sound.enabled: false）
        tpaMod.moduleConfig().set("sound.override", true);
        tpaMod.moduleConfig().set("sound.enabled", true);
        tpaMod.moduleConfig().set("sound.sound", "block.note_block.pling");
        assertTrue(sender.performCommand("tpahere Receiver"));
        assertEquals(1L, countHeardSound(receiver, "block.note_block.pling"),
                "Overridden TPA request sound should play block.note_block.pling");

        assertTrue(receiver.performCommand("tpdeny Requester"));
        tpaMod.moduleConfig().set("sound.enabled", false);
        int soundCountBeforeMute = receiver.getHeardSounds().size();
        assertTrue(sender.performCommand("tpa Receiver"));
        assertEquals(soundCountBeforeMute, receiver.getHeardSounds().size(),
                "Overridden sound.enabled=false should mute TPA request sound");
        assertTrue(receiver.performCommand("tpdeny Requester"));

        // 恢复默认跟随核心配置，并验证核心 teleport.sounds.enabled=false 同步静音 TPA 请求音
        tpaMod.moduleConfig().set("sound.override", false);
        plugin.getConfig().set("teleport.sounds.enabled", false);
        plugin.saveConfig();
        plugin.reloadCore();
        int soundCountBeforeCoreMute = receiver.getHeardSounds().size();
        assertTrue(sender.performCommand("tpa Receiver"));
        assertEquals(soundCountBeforeCoreMute, receiver.getHeardSounds().size(),
                "Core teleport.sounds.enabled=false should mute default TPA request sound");
        assertTrue(receiver.performCommand("tpdeny Requester"));
        plugin.getConfig().set("teleport.sounds.enabled", true);
        plugin.saveConfig();
        plugin.reloadCore();

        fakeBus.published.clear();
        assertTrue(receiver.performCommand("tpaccept RemoteAlice"));
        assertTrue(fakeBus.published.stream().anyMatch(m -> m.channel.equals(CrossServerService.busChannelForModule(ModuleIds.TPA))
                && m.payload.contains(TpaModule.ACTION_ACCEPT_EXECUTE)
                && m.payload.contains(remoteReqUuid.toString())));

        // 停用 tpa 模块后 %yess_tptoggle% 应自动注销
        assertTrue(plugin.disableModuleAndSave(ModuleIds.TPA));
        assertNull(plugin.placeholders().resolve(receiver, "tptoggle"));
    }

    // =========================================================================
    // 6. teleport 模块测试（子开关、/tp /tphere /tppos /top /back /rtp）
    // =========================================================================

    @Test
    void teleportCommandsBackRecordingDeathPermAndSafeRtp() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.TELEPORT));
        TeleportModule tpMod = (TeleportModule) plugin.moduleManager().getModule(ModuleIds.TELEPORT).orElseThrow();
        tpMod.moduleConfig().set("back.warmup-seconds", 0);
        tpMod.moduleConfig().set("back.cooldown-seconds", 0);
        tpMod.moduleConfig().set("rtp.warmup-seconds", 0);
        tpMod.moduleConfig().set("rtp.cooldown-seconds", 0);
        tpMod.moduleConfig().set("rtp.min-radius", 1);
        tpMod.moduleConfig().set("rtp.max-radius", 4);
        tpMod.moduleConfig().set("rtp.use-world-spawn-center", false);
        tpMod.moduleConfig().set("rtp.center-x", 0.0);
        tpMod.moduleConfig().set("rtp.center-z", 0.0);
        tpMod.moduleConfig().set("rtp.respect-world-border", false);

        // 准备地形用于 /tppos、/top、/back、/rtp
        for (int x = -5; x <= 5; x++) {
            for (int z = -5; z <= 5; z++) {
                prepareSafeSpot(world, x, 64, z);
            }
        }
        prepareSafeSpot(world, 20, 64, 20);
        // 在 (20, 90, 20) 搭一块更高的平台测试 /top
        world.getBlockAt(20, 89, 20).setType(Material.STONE);
        world.getBlockAt(20, 90, 20).setType(Material.AIR);
        world.getBlockAt(20, 91, 20).setType(Material.AIR);

        // 1. BackLocationRepository CRUD 校验
        BackLocationRepository backRepo = tpMod.backRepository();
        UUID sampleId = UUID.randomUUID();
        ServerLocation prevLoc = new ServerLocation("survival-2", "world", 12.5, 65.0, -8.5, 0f, 0f);
        backRepo.upsert(new BackLocationRecord(sampleId, prevLoc, BackLocationRecord.REASON_DEATH, 5000L));
        Optional<BackLocationRecord> loadedBack = backRepo.findByPlayer(sampleId);
        assertTrue(loadedBack.isPresent());
        assertTrue(loadedBack.get().isDeathLocation());
        assertEquals(prevLoc, loadedBack.get().location());

        // 2. /tppos 与 /top 与 /back 自动记录
        PlayerMock admin = server.addPlayer("TpAdmin");
        admin.setOp(true);
        admin.teleport(new Location(world, 2.5, 64.0, 2.5));

        assertTrue(admin.performCommand("tppos 20.5 64 20.5"));
        assertEquals(20.5, admin.getLocation().getX(), 1e-6);
        assertEquals(64.0, admin.getLocation().getY(), 1e-6);

        // /tppos 前自动写入了 /back 记录
        Optional<BackLocationRecord> recorded = backRepo.findByPlayer(admin.getUniqueId());
        assertTrue(recorded.isPresent());
        assertEquals(2.5, recorded.get().location().x(), 1e-6);

        // /top 升顶至 Y=90
        assertTrue(admin.performCommand("top"));
        assertEquals(90.0, admin.getLocation().getY(), 1e-6);

        // /back 返回升顶前的位置 (20.5, 64, 20.5)
        assertTrue(admin.performCommand("back"));
        assertEquals(64.0, admin.getLocation().getY(), 1e-6);

        // 3. 死亡点返回权限 yess.teleport.back.death 校验
        PlayerMock mortal = server.addPlayer("MortalPlayer");
        mortal.teleport(new Location(world, 3.5, 64.0, 3.5));
        PlayerDeathEvent deathEvent = new PlayerDeathEvent(mortal, null, List.of(), 0, (Component) null);
        Bukkit.getPluginManager().callEvent(deathEvent);
        mortal.teleport(new Location(world, 20.5, 64.0, 20.5));

        // 无 yess.teleport.back.death 时拒绝返回死亡点
        assertTrue(mortal.performCommand("back"));
        assertEquals(20.5, mortal.getLocation().getX(), 1e-6);

        // 赋予 yess.teleport.back.death 后成功返回死亡点
        mortal.addAttachment(plugin, TeleportModule.PERM_BACK_DEATH, true);
        assertTrue(mortal.performCommand("back"));
        assertEquals(3.5, mortal.getLocation().getX(), 1e-6);

        // 4. SafeRandomTeleportFinder 拒绝岩浆/水并识别安全石面，且 /rtp 成功落点
        world.getBlockAt(100, 63, 100).setType(Material.LAVA);
        world.getBlockAt(100, 64, 100).setType(Material.AIR);
        world.getBlockAt(100, 65, 100).setType(Material.AIR);
        assertFalse(SafeRandomTeleportFinder.isSafeLandingSpot(world, 100, 64, 100, true));

        world.getBlockAt(101, 63, 101).setType(Material.OAK_LEAVES);
        world.getBlockAt(101, 64, 101).setType(Material.AIR);
        world.getBlockAt(101, 65, 101).setType(Material.AIR);
        assertFalse(SafeRandomTeleportFinder.isSafeLandingSpot(world, 101, 64, 101, true));
        assertTrue(SafeRandomTeleportFinder.isSafeLandingSpot(world, 101, 64, 101, false));

        mortal.teleport(new Location(world, 20.5, 64.0, 20.5));
        assertTrue(mortal.performCommand("rtp"));
        // world.getChunkAtAsync 可能在后台线程池完成，等待异步探测落点完成
        long rtpDeadline = System.currentTimeMillis() + 3000L;
        while (Math.abs(mortal.getLocation().getX() - 20.5) < 1e-6 && System.currentTimeMillis() < rtpDeadline) {
            Thread.sleep(10L);
        }
        // 落点位于 [-5, 5] 范围内且 Y=64
        assertTrue(Math.abs(mortal.getLocation().getX()) <= 5.5,
                "Expected RTP X within [-5.5, 5.5], got " + mortal.getLocation() + ", msg=" + mortal.nextMessage());
        assertEquals(64.0, mortal.getLocation().getY(), 1e-6);

        // 5. 独立子开关动态生效（关闭 rtp 后热重载注销命令）
        tpMod.moduleConfig().set("features.rtp", false);
        tpMod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.TELEPORT));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("rtp"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("back"));
    }

    // =========================================================================
    // 7. 回归测试：全传送模块（spawn/warp/teleport/home）单条消息去重 + 音效保留
    // =========================================================================

    @Test
    void teleportModulesEmitSingleSuccessMessageWithoutCoreDuplicate() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.SPAWN));
        assertTrue(plugin.enableModuleAndSave(ModuleIds.WARP));
        assertTrue(plugin.enableModuleAndSave(ModuleIds.TELEPORT));
        assertTrue(plugin.enableModuleAndSave(ModuleIds.HOME));

        SpawnModule spawnMod = (SpawnModule) plugin.moduleManager().getModule(ModuleIds.SPAWN).orElseThrow();
        WarpModule warpMod = (WarpModule) plugin.moduleManager().getModule(ModuleIds.WARP).orElseThrow();
        TeleportModule tpMod = (TeleportModule) plugin.moduleManager().getModule(ModuleIds.TELEPORT).orElseThrow();
        HomeModule homeMod = (HomeModule) plugin.moduleManager().getModule(ModuleIds.HOME).orElseThrow();

        spawnMod.moduleConfig().set("teleport.warmup-seconds", 0);
        spawnMod.moduleConfig().set("teleport.cooldown-seconds", 0);
        warpMod.moduleConfig().set("teleport.warmup-seconds", 0);
        warpMod.moduleConfig().set("teleport.cooldown-seconds", 0);
        homeMod.moduleConfig().set("teleport.warmup-seconds", 0);
        homeMod.moduleConfig().set("teleport.cooldown-seconds", 0);
        tpMod.moduleConfig().set("back.warmup-seconds", 0);
        tpMod.moduleConfig().set("back.cooldown-seconds", 0);
        tpMod.moduleConfig().set("rtp.warmup-seconds", 0);
        tpMod.moduleConfig().set("rtp.cooldown-seconds", 0);
        tpMod.moduleConfig().set("rtp.min-radius", 1);
        tpMod.moduleConfig().set("rtp.max-radius", 3);
        tpMod.moduleConfig().set("rtp.use-world-spawn-center", false);
        tpMod.moduleConfig().set("rtp.center-x", 0.0);
        tpMod.moduleConfig().set("rtp.center-z", 0.0);
        tpMod.moduleConfig().set("rtp.respect-world-border", false);

        for (int x = -4; x <= 4; x++) {
            for (int z = -4; z <= 4; z++) {
                prepareSafeSpot(world, x, 64, z);
            }
        }
        prepareSafeSpot(world, 30, 70, 30);
        prepareSafeSpot(world, 40, 72, 40);
        world.getBlockAt(30, 89, 30).setType(Material.STONE);
        world.getBlockAt(30, 90, 30).setType(Material.AIR);
        world.getBlockAt(30, 91, 30).setType(Material.AIR);

        PlayerMock admin = server.addPlayer("DedupAdmin");
        admin.setOp(true);
        admin.teleport(new Location(world, 30.5, 70.0, 30.5));
        assertTrue(admin.performCommand("setspawn"));
        assertTrue(admin.performCommand("setwarp plaza 中心广场"));

        PlayerMock player = server.addPlayer("DedupPlayer");
        player.setOp(true);
        player.teleport(new Location(world, 40.5, 72.0, 40.5));
        assertTrue(player.performCommand("sethome base"));

        // 1. /spawn <other>（控制台）：目标玩家恰好收到 1 条 teleported-other-target（无「传送成功！」）且播放音效
        player.teleport(new Location(world, 40.5, 72.0, 40.5));
        drainAllPlain(player);
        long soundsBefore = countHeardSound(player, "entity.enderman.teleport");
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "spawn DedupPlayer"));
        List<String> spawnOtherMsgs = drainAllPlain(player);
        assertEquals(1, spawnOtherMsgs.size(), "Console /spawn <player> must send exactly 1 message, got: " + spawnOtherMsgs);
        assertTrue(spawnOtherMsgs.get(0).contains("你已被管理员") && spawnOtherMsgs.get(0).contains("主城"));
        assertEquals(soundsBefore + 1, countHeardSound(player, "entity.enderman.teleport"));

        // 2. /spawn（自己）：恰好收到 1 条核心「传送成功！」
        player.teleport(new Location(world, 40.5, 72.0, 40.5));
        drainAllPlain(player);
        assertTrue(player.performCommand("spawn"));
        List<String> spawnSelfMsgs = drainAllPlain(player);
        assertEquals(1, spawnSelfMsgs.size(), "/spawn self must send exactly 1 message, got: " + spawnSelfMsgs);
        assertTrue(spawnSelfMsgs.get(0).contains("传送成功"));

        // 3. /warp <name> <other>（控制台）：目标玩家恰好收到 1 条 teleported-other-target（无「传送成功！」）
        player.teleport(new Location(world, 40.5, 72.0, 40.5));
        drainAllPlain(player);
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "warp plaza DedupPlayer"));
        List<String> warpOtherMsgs = drainAllPlain(player);
        assertEquals(1, warpOtherMsgs.size(), "Console /warp <name> <player> must send exactly 1 message, got: " + warpOtherMsgs);
        assertTrue(warpOtherMsgs.get(0).contains("你已被管理员") && warpOtherMsgs.get(0).contains("plaza"));

        // 4. /tp <target>：执行者恰好收到 1 条 tp.self-success（无「传送成功！」）
        player.teleport(new Location(world, 40.5, 72.0, 40.5));
        drainAllPlain(player);
        assertTrue(player.performCommand("tp DedupAdmin"));
        List<String> tpSelfMsgs = drainAllPlain(player);
        assertEquals(1, tpSelfMsgs.size(), "/tp <target> must send exactly 1 message, got: " + tpSelfMsgs);
        assertTrue(tpSelfMsgs.get(0).contains("已传送至玩家") && tpSelfMsgs.get(0).contains("DedupAdmin"));

        // 5. /tphere <target>：目标玩家恰好收到 1 条 tphere.target-notified（无「传送成功！」）
        player.teleport(new Location(world, 40.5, 72.0, 40.5));
        drainAllPlain(player);
        drainAllPlain(admin);
        assertTrue(admin.performCommand("tphere DedupPlayer"));
        List<String> tphereTargetMsgs = drainAllPlain(player);
        assertEquals(1, tphereTargetMsgs.size(), "/tphere target must receive exactly 1 message, got: " + tphereTargetMsgs);
        assertTrue(tphereTargetMsgs.get(0).contains("你已被管理员") && tphereTargetMsgs.get(0).contains("DedupAdmin"));

        // 6. /tppos：恰好收到 1 条 tppos.success（无「传送成功！」）
        drainAllPlain(player);
        assertTrue(player.performCommand("tppos 30.5 70 30.5"));
        List<String> tpposMsgs = drainAllPlain(player);
        assertEquals(1, tpposMsgs.size(), "/tppos must send exactly 1 message, got: " + tpposMsgs);
        assertTrue(tpposMsgs.get(0).contains("已传送至坐标"));

        // 7. /top：恰好收到 1 条 top.success（无「传送成功！」）
        drainAllPlain(player);
        assertTrue(player.performCommand("top"));
        List<String> topMsgs = drainAllPlain(player);
        assertEquals(1, topMsgs.size(), "/top must send exactly 1 message, got: " + topMsgs);
        assertTrue(topMsgs.get(0).contains("已升顶至高度"));

        // 8. /back：恰好收到 1 条核心「传送成功！」
        drainAllPlain(player);
        assertTrue(player.performCommand("back"));
        List<String> backMsgs = drainAllPlain(player);
        assertEquals(1, backMsgs.size(), "/back must send exactly 1 message, got: " + backMsgs);
        assertTrue(backMsgs.get(0).contains("传送成功"));

        // 9. /home：恰好收到 1 条核心「传送成功！」
        drainAllPlain(player);
        assertTrue(player.performCommand("home"));
        List<String> homeMsgs = drainAllPlain(player);
        assertEquals(1, homeMsgs.size(), "/home must send exactly 1 message, got: " + homeMsgs);
        assertTrue(homeMsgs.get(0).contains("传送成功"));

        // 10. /rtp：仅收到搜寻提示 + 1 条 rtp.success（无额外「传送成功！」）
        player.teleport(new Location(world, 40.5, 72.0, 40.5));
        drainAllPlain(player);
        assertTrue(player.performCommand("rtp"));
        long deadline = System.currentTimeMillis() + 3000L;
        while (Math.abs(player.getLocation().getX() - 40.5) < 1e-6 && System.currentTimeMillis() < deadline) {
            Thread.sleep(10L);
        }
        List<String> rtpMsgs = drainAllPlain(player);
        assertTrue(rtpMsgs.stream().anyMatch(s -> s.contains("随机传送完成")), "Expected rtp.success, got: " + rtpMsgs);
        assertTrue(rtpMsgs.stream().noneMatch(s -> s.contains("传送成功")),
                "/rtp must not emit duplicate core teleport.success, got: " + rtpMsgs);

        // 11. 远端 ACTION_FORCE_SPAWN / ACTION_FORCE_WARP / ACTION_REMOTE_TP_LOC(tphere)：各仅收 1 条
        player.teleport(new Location(world, 40.5, 72.0, 40.5));
        drainAllPlain(player);
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.SPAWN), "survival-2",
                CrossServerMessage.builder("survival-2", ModuleIds.SPAWN, SpawnModule.ACTION_FORCE_SPAWN)
                        .targetServer("survival-1")
                        .put("targetUuid", player.getUniqueId())
                        .put("destination", new ServerLocation("survival-1", "world", 30.5, 70.0, 30.5, 0f, 0f))
                        .put("actorName", "RemoteAdmin")
                        .build().toJson());
        List<String> remoteSpawnMsgs = drainAllPlain(player);
        assertEquals(1, remoteSpawnMsgs.size(), "Remote force spawn must send 1 message, got: " + remoteSpawnMsgs);
        assertTrue(remoteSpawnMsgs.get(0).contains("RemoteAdmin"));

        player.teleport(new Location(world, 40.5, 72.0, 40.5));
        drainAllPlain(player);
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.WARP), "survival-2",
                CrossServerMessage.builder("survival-2", ModuleIds.WARP, WarpModule.ACTION_FORCE_WARP)
                        .targetServer("survival-1")
                        .put("targetUuid", player.getUniqueId())
                        .put("warpName", "plaza")
                        .put("destination", new ServerLocation("survival-1", "world", 30.5, 70.0, 30.5, 0f, 0f))
                        .put("actorName", "RemoteAdmin")
                        .build().toJson());
        List<String> remoteWarpMsgs = drainAllPlain(player);
        assertEquals(1, remoteWarpMsgs.size(), "Remote force warp must send 1 message, got: " + remoteWarpMsgs);
        assertTrue(remoteWarpMsgs.get(0).contains("plaza"));

        player.teleport(new Location(world, 40.5, 72.0, 40.5));
        drainAllPlain(player);
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.TELEPORT), "survival-2",
                CrossServerMessage.builder("survival-2", ModuleIds.TELEPORT, TeleportModule.ACTION_REMOTE_TP_LOC)
                        .targetServer("survival-1")
                        .put("targetUuid", player.getUniqueId())
                        .put("destination", new ServerLocation("survival-1", "world", 30.5, 70.0, 30.5, 0f, 0f))
                        .put("actorName", "RemoteAdmin")
                        .put("reason", "tphere")
                        .build().toJson());
        List<String> remoteTpHereMsgs = drainAllPlain(player);
        assertEquals(1, remoteTpHereMsgs.size(), "Remote tphere must send 1 message, got: " + remoteTpHereMsgs);
        assertTrue(remoteTpHereMsgs.get(0).contains("RemoteAdmin"));
    }

    // =========================================================================
    // 8. 死亡后可点击 /back 返回提示（权限校验、重生/死亡时机、非死亡重生过滤与静默配置）
    // =========================================================================

    @Test
    void deathBackClickablePromptRespectsPermissionsTimingAndSilentConfig() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.TELEPORT));
        TeleportModule tpMod = (TeleportModule) plugin.moduleManager().getModule(ModuleIds.TELEPORT).orElseThrow();
        tpMod.moduleConfig().set("back.record-on-death", true);
        tpMod.moduleConfig().set("back.require-death-permission", true);
        tpMod.moduleConfig().set("back.death-notify.enabled", true);
        tpMod.moduleConfig().set("back.death-notify.timing", "ON_RESPAWN");
        tpMod.moduleConfig().set("back.death-notify.delay-ticks", 1);

        Location deathSpot = new Location(world, 12.6, 65.0, -34.2);
        Location spawnSpot = new Location(world, 0.5, 64.0, 0.5);

        // 1. 有 yess.teleport.back 但缺 yess.teleport.back.death（且 require-death-permission=true）-> 不发提示
        PlayerMock noDeathPerm = server.addPlayer("NoDeathBackPerm");
        noDeathPerm.setOp(false);
        noDeathPerm.teleport(deathSpot);
        drainAllPlain(noDeathPerm);
        Bukkit.getPluginManager().callEvent(new PlayerDeathEvent(noDeathPerm, null, List.of(), 0, (Component) null));
        Bukkit.getPluginManager().callEvent(new PlayerPostRespawnEvent(noDeathPerm, spawnSpot, false));
        scheduler.tick(3L);
        assertTrue(drainAllPlain(noDeathPerm).isEmpty(),
                "Player lacking yess.teleport.back.death must not receive death back prompt when required");

        // 2. 拥有 yess.teleport.back + yess.teleport.back.death 且 timing=ON_RESPAWN -> 死亡瞬间不发，重生后发送可点击 /back death
        PlayerMock vip = server.addPlayer("DeathBackVip");
        vip.setOp(false);
        vip.addAttachment(plugin, TeleportModule.PERM_BACK_DEATH, true);
        vip.teleport(deathSpot);
        drainAllPlain(vip);
        Bukkit.getPluginManager().callEvent(new PlayerDeathEvent(vip, null, List.of(), 0, (Component) null));
        assertNull(vip.nextComponentMessage(), "ON_RESPAWN mode must wait until respawn before sending prompt");

        Bukkit.getPluginManager().callEvent(new PlayerPostRespawnEvent(vip, spawnSpot, false));
        scheduler.tick(2L);
        Component respawnPrompt = vip.nextComponentMessage();
        assertNotNull(respawnPrompt, "Player with death back permission must receive prompt after respawn");
        String plainPrompt = PlainTextComponentSerializer.plainText().serialize(respawnPrompt);
        assertTrue(plainPrompt.contains("world") && plainPrompt.contains("12, 65, -35"),
                "Prompt should contain death world and floored coordinates, got: " + plainPrompt);
        assertTrue(containsClickCommand(respawnPrompt, "/back death"),
                "Prompt must contain RUN_COMMAND /back death click event, got: " + respawnPrompt);

        // 3. 非死亡触发的重生（如末地传送门返回）绝不误发死亡提示
        Bukkit.getPluginManager().callEvent(new PlayerPostRespawnEvent(vip, spawnSpot, false));
        scheduler.tick(2L);
        assertNull(vip.nextComponentMessage(), "Non-death respawn must not send death back prompt");

        // 4. require-death-permission=false 时：普通玩家仅凭 yess.teleport.back 即可收到提示；明确禁用 yess.teleport.back 时不发
        tpMod.moduleConfig().set("back.require-death-permission", false);
        drainAllPlain(noDeathPerm);
        noDeathPerm.teleport(deathSpot);
        Bukkit.getPluginManager().callEvent(new PlayerDeathEvent(noDeathPerm, null, List.of(), 0, (Component) null));
        Bukkit.getPluginManager().callEvent(new PlayerPostRespawnEvent(noDeathPerm, spawnSpot, false));
        scheduler.tick(2L);
        Component normalPrompt = noDeathPerm.nextComponentMessage();
        assertNotNull(normalPrompt, "Player with yess.teleport.back should receive prompt when require-death-permission=false");
        assertTrue(containsClickCommand(normalPrompt, "/back death"));

        PlayerMock deniedBack = server.addPlayer("DeniedBackUser");
        deniedBack.setOp(false);
        deniedBack.addAttachment(plugin, TeleportModule.PERM_BACK, false);
        deniedBack.teleport(deathSpot);
        drainAllPlain(deniedBack);
        Bukkit.getPluginManager().callEvent(new PlayerDeathEvent(deniedBack, null, List.of(), 0, (Component) null));
        Bukkit.getPluginManager().callEvent(new PlayerPostRespawnEvent(deniedBack, spawnSpot, false));
        scheduler.tick(2L);
        assertNull(deniedBack.nextComponentMessage(), "Player explicitly denied yess.teleport.back must not receive prompt");

        // 5. timing=ON_DEATH：死亡瞬间立即发送且重生不再重复发送
        tpMod.moduleConfig().set("back.death-notify.timing", "ON_DEATH");
        drainAllPlain(vip);
        vip.teleport(deathSpot);
        Bukkit.getPluginManager().callEvent(new PlayerDeathEvent(vip, null, List.of(), 0, (Component) null));
        Component immediatePrompt = vip.nextComponentMessage();
        assertNotNull(immediatePrompt, "ON_DEATH mode must send prompt immediately on death");
        assertTrue(containsClickCommand(immediatePrompt, "/back death"));
        Bukkit.getPluginManager().callEvent(new PlayerPostRespawnEvent(vip, spawnSpot, false));
        scheduler.tick(2L);
        assertNull(vip.nextComponentMessage(), "ON_DEATH mode must not emit duplicate prompt on respawn");

        // 6. 关闭开关或留空消息模板均静默不发
        tpMod.moduleConfig().set("back.death-notify.enabled", false);
        Bukkit.getPluginManager().callEvent(new PlayerDeathEvent(vip, null, List.of(), 0, (Component) null));
        assertNull(vip.nextComponentMessage());

        tpMod.moduleConfig().set("back.death-notify.enabled", true);
        tpMod.moduleConfig().set("messages.back.death-prompt", "");
        Bukkit.getPluginManager().callEvent(new PlayerDeathEvent(vip, null, List.of(), 0, (Component) null));
        assertNull(vip.nextComponentMessage(), "Blank death-prompt template must be silently suppressed");
    }

    @Test
    void backDeathSubcommandPreservesDeathSpotAcrossSubsequentTeleportsAndSyncsCrossServer() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.TELEPORT));
        TeleportModule tpMod = (TeleportModule) plugin.moduleManager().getModule(ModuleIds.TELEPORT).orElseThrow();
        tpMod.moduleConfig().set("back.record-on-death", true);
        tpMod.moduleConfig().set("back.record-on-back", false);
        tpMod.moduleConfig().set("back.require-death-permission", true);
        tpMod.moduleConfig().set("back.warmup-seconds", 0);
        tpMod.moduleConfig().set("back.cooldown-seconds", 0);
        tpMod.moduleConfig().set("back.safe-location", false);

        World townWorld = server.addSimpleWorld("worlds_town");
        Location deathSpot = new Location(world, 88.5, 70.0, -44.5);
        Location townSpot = new Location(townWorld, 10.5, 64.0, 10.5);
        Location survivalSpawn = new Location(world, 0.5, 64.0, 0.5);

        // 1. 尚无死亡记录执行 /back death -> 提示无死亡位置
        PlayerMock player = server.addPlayer("IndependentDeathBack");
        player.setOp(false);
        player.addAttachment(plugin, TeleportModule.PERM_BACK_DEATH, true);
        player.teleport(townSpot);
        drainAllPlain(player);
        assertTrue(player.performCommand("back death"));
        List<String> emptyMsgs = drainAllPlain(player);
        assertTrue(emptyMsgs.stream().anyMatch(m -> m.contains("没有可返回的死亡位置记录")),
                "Expected no-death-location notice, got: " + emptyMsgs);

        // 2. 在生存世界死亡 -> 复活主城 -> 再从主城传送回生存世界（覆盖普通 /back 为主城）
        player.teleport(deathSpot);
        fakeBus.published.clear();
        Bukkit.getPluginManager().callEvent(new PlayerDeathEvent(player, null, List.of(), 0, (Component) null));
        assertTrue(tpMod.backRepository().findDeathByPlayer(player.getUniqueId()).isPresent(),
                "Death location must persist in death_locations table");
        assertTrue(fakeBus.published.stream().anyMatch(m -> m.payload().contains(TeleportModule.ACTION_DEATH_BACK_SYNC)),
                "Death location save must broadcast death_back_sync cross-server");

        player.teleport(townSpot);
        plugin.teleportService().teleport(
                player,
                ServerLocation.fromBukkit("survival-1", survivalSpawn),
                TeleportOptions.builder()
                        .warmupSeconds(0)
                        .bypassWarmup(true)
                        .safeLocation(false)
                        .reason("world:survival-1:world")
                        .build()
        ).join();
        assertEquals("world", player.getWorld().getName());
        assertEquals(0.5, player.getLocation().getX(), 0.2);

        // 3. 普通 /back 回到主城（上次传送出发点），而 /back death（及别名 /back d）仍精准回到死亡点
        assertTrue(player.performCommand("back"));
        assertEquals("worlds_town", player.getWorld().getName());
        assertEquals(10.5, player.getLocation().getX(), 0.2, "Plain /back should return to last teleport origin (town)");

        assertTrue(player.performCommand("back death"));
        assertEquals("world", player.getWorld().getName());
        assertEquals(88.5, player.getLocation().getX(), 0.2, "/back death must return to preserved death location");
        assertEquals(-44.5, player.getLocation().getZ(), 0.2);

        player.teleport(townSpot);
        assertTrue(player.performCommand("back d"));
        assertEquals("world", player.getWorld().getName());
        assertEquals(88.5, player.getLocation().getX(), 0.2, "/back d alias must also return to death location");

        // 4. require-death-permission=true 时无 yess.teleport.back.death 权限被拦截
        PlayerMock noPerm = server.addPlayer("NoDeathPermBack");
        noPerm.setOp(false);
        noPerm.teleport(deathSpot);
        Bukkit.getPluginManager().callEvent(new PlayerDeathEvent(noPerm, null, List.of(), 0, (Component) null));
        noPerm.teleport(townSpot);
        drainAllPlain(noPerm);
        assertTrue(noPerm.performCommand("back death"));
        assertEquals("worlds_town", noPerm.getWorld().getName(), "Player without back.death perm must not teleport");
        List<String> deniedMsgs = drainAllPlain(noPerm);
        assertTrue(deniedMsgs.stream().anyMatch(m -> m.contains("没有权限返回死亡点")),
                "Expected no-death-permission notice, got: " + deniedMsgs);

        // 5. 跨服同步 death_back_sync 可直接更新远端玩家独立死亡缓存
        PlayerMock remoteArrived = server.addPlayer("RemoteDeathSynced");
        remoteArrived.setOp(false);
        remoteArrived.addAttachment(plugin, TeleportModule.PERM_BACK_DEATH, true);
        remoteArrived.teleport(townSpot);
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.TELEPORT), "survival-2",
                CrossServerMessage.builder("survival-2", ModuleIds.TELEPORT, TeleportModule.ACTION_DEATH_BACK_SYNC)
                        .put("playerUuid", remoteArrived.getUniqueId())
                        .put("location", ServerLocation.fromBukkit("survival-1", deathSpot))
                        .put("updatedAt", System.currentTimeMillis() + 5000L)
                        .build().toJson());
        assertTrue(remoteArrived.performCommand("back death"));
        assertEquals("world", remoteArrived.getWorld().getName());
        assertEquals(88.5, remoteArrived.getLocation().getX(), 0.2);
    }

    // =========================================================================
    // 辅助方法与内存总线桩
    // =========================================================================

    private static void prepareSafeSpot(World w, int x, int y, int z) {
        w.getBlockAt(x, y - 1, z).setType(Material.STONE);
        w.getBlockAt(x, y, z).setType(Material.AIR);
        w.getBlockAt(x, y + 1, z).setType(Material.AIR);
    }

    private static List<String> drainAllPlain(PlayerMock player) {
        List<String> list = new ArrayList<>();
        Component comp;
        while ((comp = player.nextComponentMessage()) != null) {
            list.add(PlainTextComponentSerializer.plainText().serialize(comp));
        }
        return list;
    }

    private static long countHeardSound(PlayerMock player, String soundKey) {
        String bare = soundKey.startsWith("minecraft:") ? soundKey.substring("minecraft:".length()) : soundKey;
        String namespaced = "minecraft:" + bare;
        return player.getHeardSounds().stream()
                .map(s -> s.getSound())
                .filter(name -> bare.equalsIgnoreCase(name) || namespaced.equalsIgnoreCase(name))
                .count();
    }

    private static boolean containsClickCommand(Component component, String expectedCommand) {
        if (component.clickEvent() != null
                && component.clickEvent().action() == ClickEvent.Action.RUN_COMMAND
                && expectedCommand.equals(component.clickEvent().value())) {
            return true;
        }
        for (Component child : component.children()) {
            if (containsClickCommand(child, expectedCommand)) {
                return true;
            }
        }
        return false;
    }

    private record PublishedFrame(String channel, String payload) {
    }

    private static final class InMemoryCrossServerBus implements CrossServerBus {
        private final String serverId;
        private final Map<String, List<Consumer<BusMessage>>> listeners = new ConcurrentHashMap<>();
        private final List<PublishedFrame> published = new CopyOnWriteArrayList<>();
        private final AtomicBoolean running = new AtomicBoolean(false);

        InMemoryCrossServerBus(String serverId) {
            this.serverId = serverId;
        }

        void deliverFromRemote(String channel, String sourceServer, String payload) {
            BusMessage msg = new BusMessage(channel, sourceServer, payload, System.currentTimeMillis());
            List<Consumer<BusMessage>> list = listeners.get(channel);
            if (list != null) {
                for (Consumer<BusMessage> c : list) {
                    c.accept(msg);
                }
            }
        }

        @Override
        public @NotNull CrossServerMode getMode() {
            return CrossServerMode.REDIS;
        }

        @Override
        public @NotNull String getServerId() {
            return serverId;
        }

        @Override
        public @NotNull String describe() {
            return "InMemoryCrossServerBus(" + serverId + ")";
        }

        @Override
        public void start() {
            running.set(true);
        }

        @Override
        public boolean isRunning() {
            return running.get();
        }

        @Override
        public void publish(@NotNull String channel, @NotNull String payload) {
            published.add(new PublishedFrame(channel, payload));
        }

        @Override
        public @NotNull BusSubscription subscribe(@NotNull String channel, @NotNull Consumer<BusMessage> listener) {
            listeners.computeIfAbsent(channel, k -> new CopyOnWriteArrayList<>()).add(listener);
            AtomicBoolean active = new AtomicBoolean(true);
            return new BusSubscription() {
                @Override
                public @NotNull String getChannel() {
                    return channel;
                }

                @Override
                public boolean isActive() {
                    return active.get();
                }

                @Override
                public void unsubscribe() {
                    if (active.compareAndSet(true, false)) {
                        List<Consumer<BusMessage>> list = listeners.get(channel);
                        if (list != null) {
                            list.remove(listener);
                        }
                    }
                }

                @Override
                public void close() {
                    unsubscribe();
                }
            };
        }

        @Override
        public @NotNull BusSubscription subscribeAll(@NotNull Consumer<BusMessage> listener) {
            return subscribe("*", listener);
        }

        @Override
        public void close() {
            running.set(false);
            listeners.clear();
        }
    }
}
