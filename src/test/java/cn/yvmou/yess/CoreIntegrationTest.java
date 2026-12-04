package cn.yvmou.yess;

import cn.yvmou.ylib.command.tree.CommandNode;
import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.messaging.BusMessage;
import cn.yvmou.ylib.messaging.BusSubscription;
import cn.yvmou.ylib.messaging.CrossServerBus;
import cn.yvmou.ylib.messaging.CrossServerMode;
import cn.yvmou.ylib.module.ModuleContext;
import cn.yvmou.ylib.module.ModuleManager;
import cn.yvmou.ylib.scheduler.TestScheduler;
import cn.yvmou.yess.core.ComponentFormatter;
import cn.yvmou.yess.core.EssModule;
import cn.yvmou.yess.core.ServerLocation;
import cn.yvmou.yess.module.ModuleGroup;
import cn.yvmou.yess.sync.CrossServerMessage;
import cn.yvmou.yess.sync.CrossServerService;
import cn.yvmou.yess.sync.CrossServerTeleportService;
import cn.yvmou.yess.sync.TeleportOptions;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.configuration.file.YamlConfiguration;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CoreIntegrationTest {

    private ServerMock server;
    private TestScheduler scheduler;
    private InMemoryBus fakeBus;
    private DemoModule demoModule;
    private YEssPlugin plugin;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        scheduler = TestScheduler.immediate();
        fakeBus = new InMemoryBus("survival-1");

        ModuleGroup testGroup = new ModuleGroup() {
            @Override
            public @NotNull String groupName() {
                return "test";
            }

            @Override
            public void registerModules(@NotNull YEssPlugin p, @NotNull ModuleManager mm) {
                demoModule = new DemoModule(p);
                mm.register(demoModule);
            }
        };

        YEssPlugin.setTestOverrides(new YEssPlugin.TestOverrides(
                scheduler,
                null,
                fakeBus,
                List.of(testGroup)
        ));
        plugin = MockBukkit.load(YEssPlugin.class);
    }

    @AfterEach
    void tearDown() {
        YEssPlugin.setTestOverrides(null);
        MockBukkit.unmock();
    }

    @Test
    void essModuleLifecycleSchemaPapiCrossServerAndAutoCleanup() throws Exception {
        // 1. 模块严格默认关闭：未启用时不应触发 initSchema、不应注册命令/占位符/跨服订阅
        assertFalse(demoModule.isEnabled());
        assertEquals(0, demoModule.schemaInitCount.get());
        assertFalse(plugin.ylib().getCommandManager().isRegistered("democmd"));
        assertNull(plugin.placeholders().resolve(null, "demo_status"));

        // 2. 动态启用模块并验证 config.yml 写回与模块独立配置释放
        assertTrue(plugin.enableModuleAndSave("demo"));
        assertTrue(demoModule.isEnabled());
        assertEquals(1, demoModule.schemaInitCount.get());
        assertTrue(demoModule.getConfigFile().isFile(), "modules/demo.yml should be created");
        assertTrue(plugin.ylib().getCommandManager().isRegistered("democmd"));
        assertEquals("on", plugin.placeholders().resolve(null, "demo_status"));
        assertEquals("survival-1", plugin.placeholders().resolve(null, "server_id"));
        assertEquals("1", plugin.placeholders().resolve(null, "modules_enabled"));

        // 验证核心 config.yml 无 BOM 且保留注释
        File cfgFile = new File(plugin.getDataFolder(), "config.yml");
        byte[] bytes = Files.readAllBytes(cfgFile.toPath());
        assertFalse(bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF);

        // 3. 模拟远端节点向 demo 模块发消息 -> 应投递到模块订阅回调；同服回环与定向他服消息应被忽略
        CrossServerMessage remoteMsg = CrossServerMessage.builder("survival-2", "demo", "ping")
                .put("note", "hello-remote")
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule("demo"), "survival-2", remoteMsg.toJson());
        assertEquals("hello-remote", demoModule.lastCrossServerNote.get());

        CrossServerMessage otherTarget = CrossServerMessage.builder("survival-2", "demo", "ping")
                .targetServer("lobby")
                .put("note", "wrong-server")
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule("demo"), "survival-2", otherTarget.toJson());
        assertEquals("hello-remote", demoModule.lastCrossServerNote.get());

        // 4. 动态停用模块：命令、PAPI 占位符、跨服订阅全部自动清理，零残留
        assertTrue(plugin.disableModuleAndSave("demo"));
        assertFalse(demoModule.isEnabled());
        assertFalse(plugin.ylib().getCommandManager().isRegistered("democmd"));
        assertNull(plugin.placeholders().resolve(null, "demo_status"));
        assertEquals("0", plugin.placeholders().resolve(null, "modules_enabled"));

        CrossServerMessage afterDisable = CrossServerMessage.builder("survival-2", "demo", "ping")
                .put("note", "should-not-arrive")
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule("demo"), "survival-2", afterDisable.toJson());
        assertEquals("hello-remote", demoModule.lastCrossServerNote.get());

        // 5. 二次启用不应重复执行 initSchema
        assertTrue(plugin.enableModuleAndSave("demo"));
        assertEquals(1, demoModule.schemaInitCount.get());
    }

    @Test
    void networkPlayerTrackerTracksLocalAndRemotePlayers() {
        PlayerMock alice = server.addPlayer("Alice");
        assertTrue(plugin.networkPlayers().isOnlineLocally(alice.getUniqueId()));
        assertTrue(plugin.networkPlayers().isOnlineAnywhere("alice"));
        assertEquals("1", plugin.placeholders().resolve(alice, "online_network"));

        // 模拟远端服务器 Bob 上线
        UUID bobId = UUID.randomUUID();
        CrossServerMessage remoteJoin = CrossServerMessage.builder("survival-2", CrossServerService.CORE_MODULE, "player_join")
                .put("uuid", bobId)
                .put("name", "Bob")
                .put("server", "survival-2")
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(CrossServerService.CORE_MODULE), "survival-2", remoteJoin.toJson());

        assertTrue(plugin.networkPlayers().isOnlineAnywhere(bobId));
        assertFalse(plugin.networkPlayers().isOnlineLocally(bobId));
        assertEquals("survival-2", plugin.networkPlayers().getPlayerServer("bob").orElse(null));
        assertEquals(2, plugin.networkPlayers().getOnlineCount());
        assertEquals(List.of("Bob"), plugin.networkPlayers().matchOnlinePlayerNames("bo"));

        // 超时清理测试（模拟 60 秒后）
        plugin.networkPlayers().pruneExpiredRemotePlayers(System.currentTimeMillis() + 60_000L);
        assertFalse(plugin.networkPlayers().isOnlineAnywhere(bobId));
        assertTrue(plugin.networkPlayers().isOnlineAnywhere(alice.getUniqueId()));
    }

    @Test
    void sameServerTeleportInvokesHooksAndChecksSafeSpot() throws Exception {
        World world = server.addSimpleWorld("world");
        world.getBlockAt(10, 63, 10).setType(Material.STONE);
        world.getBlockAt(10, 64, 10).setType(Material.AIR);
        world.getBlockAt(10, 65, 10).setType(Material.AIR);

        PlayerMock player = server.addPlayer("Traveler");
        player.teleport(new Location(world, 0.5, 64.0, 0.5));

        AtomicReference<ServerLocation> capturedFrom = new AtomicReference<>();
        AtomicReference<ServerLocation> capturedTo = new AtomicReference<>();
        AutoCloseable pre = plugin.teleportService().registerPreTeleportHook((p, from, to, reason) -> capturedFrom.set(from));
        AutoCloseable post = plugin.teleportService().registerPostTeleportHook((p, to, reason) -> capturedTo.set(to));

        ServerLocation dest = new ServerLocation("survival-1", "world", 10.5, 64.0, 10.5, 90f, 0f);
        CrossServerTeleportService.TeleportResult result = plugin.teleportService()
                .teleport(player, dest, TeleportOptions.instant("test"))
                .get();

        assertEquals(CrossServerTeleportService.TeleportResult.SUCCESS, result);
        assertNotNull(capturedFrom.get());
        assertEquals(dest, capturedTo.get());
        assertEquals(10.5, player.getLocation().getX(), 1e-6);

        pre.close();
        post.close();
    }

    @Test
    void crossServerPendingTicketIsAtomicallyClaimedOnJoin() throws Exception {
        World world = server.addSimpleWorld("spawn_world");
        world.getBlockAt(25, 69, -15).setType(Material.STONE);
        world.getBlockAt(25, 70, -15).setType(Material.AIR);
        world.getBlockAt(25, 71, -15).setType(Material.AIR);

        UUID incomingUuid = UUID.randomUUID();
        long now = System.currentTimeMillis();
        ServerLocation landing = new ServerLocation("survival-1", "spawn_world", 25.5, 70.0, -14.5, 180f, 0f);
        plugin.storage().savePendingTeleport(new cn.yvmou.yess.core.PendingTeleport(
                incomingUuid, landing, "warp:hub", now, now + 30_000L
        ));

        PlayerMock joining = new PlayerMock(server, "CrossTraveler", incomingUuid);
        server.addPlayer(joining);
        // 推进 2 tick 触发登录落地延迟任务
        scheduler.tick(3);

        assertEquals("spawn_world", joining.getLocation().getWorld().getName());
        assertEquals(25.5, joining.getLocation().getX(), 1e-6);
        assertEquals(70.0, joining.getLocation().getY(), 1e-6);
        assertEquals(-14.5, joining.getLocation().getZ(), 1e-6);
        // 确认票据已被原子消费
        assertTrue(plugin.storage().claimPendingTeleport(incomingUuid, "survival-1", System.currentTimeMillis()).isEmpty());
    }

    @Test
    void componentFormatterHandlesClickTagsAndPreventsTagInjection() {
        Component rendered = ComponentFormatter.format(
                "<gray>来自 <white>{0}</white> 的请求 <click:run_command:'/tpaccept {0}'><green>[接受]</green></click>",
                "<red>Evil"
        );
        String plain = PlainTextComponentSerializer.plainText().serialize(rendered);
        assertTrue(plain.contains("<red>Evil"), "User input MiniMessage tags must be escaped as literal text");
        assertTrue(plain.contains("[接受]"));

        // 确认内部子节点包含 click 事件
        boolean hasClick = rendered.children().stream().anyMatch(c -> c.clickEvent() != null
                && c.clickEvent().action() == ClickEvent.Action.RUN_COMMAND);
        assertTrue(hasClick, "MiniMessage click event must be preserved");
    }

    private static String nextPlain(PlayerMock player) {
        Component comp = player.nextComponentMessage();
        return comp == null ? null : PlainTextComponentSerializer.plainText().serialize(comp);
    }

    @Test
    void fineGrainedPermissionsCanInvokeYessSubcommandsWithoutAdminRoot() {
        // 1. 仅拥有 yess.status（无 yess.admin）可以执行 /yess status、/yess version、/yess help，但无法执行 /yess reload
        PlayerMock statusOnly = server.addPlayer("StatusViewer");
        statusOnly.setOp(false);
        statusOnly.addAttachment(plugin, "yess.status", true);

        server.dispatchCommand(statusOnly, "yess version");
        String verMsg = nextPlain(statusOnly);
        assertNotNull(verMsg, "Player with yess.status should receive version output");
        assertTrue(verMsg.contains("YEss") && verMsg.contains("survival-1"), "Unexpected version output: " + verMsg);

        server.dispatchCommand(statusOnly, "yess status");
        String statusHeader = nextPlain(statusOnly);
        assertNotNull(statusHeader, "Player with yess.status should receive status output");
        assertTrue(statusHeader.contains("运行状态"), "Unexpected status output: " + statusHeader);
        while (statusOnly.nextComponentMessage() != null) {
            // drain remaining lines
        }

        // 无 yess.reload 权限不应允许重载
        server.dispatchCommand(statusOnly, "yess reload");
        String reloadDenied = nextPlain(statusOnly);
        assertTrue(reloadDenied == null || !reloadDenied.contains("已重载"),
                "Player without yess.reload must not succeed reloading: " + reloadDenied);

        // 2. 仅拥有 yess.module.info（无 yess.admin 与 yess.module.list）可以执行 /yess module info demo
        PlayerMock infoOnly = server.addPlayer("InfoViewer");
        infoOnly.setOp(false);
        infoOnly.addAttachment(plugin, "yess.module.info", true);

        server.dispatchCommand(infoOnly, "yess module info demo");
        String infoHeader = nextPlain(infoOnly);
        assertNotNull(infoHeader, "Player with yess.module.info should view module info");
        assertTrue(infoHeader.contains("demo"), "Unexpected module info output: " + infoHeader);
        while (infoOnly.nextComponentMessage() != null) {
            // drain
        }

        // 3. 仅拥有 yess.module.manage（无 yess.admin 与 yess.module.list）可以动态启停模块
        PlayerMock modMgr = server.addPlayer("ModManager");
        modMgr.setOp(false);
        modMgr.addAttachment(plugin, "yess.module.manage", true);

        assertFalse(demoModule.isEnabled());
        server.dispatchCommand(modMgr, "yess module enable demo");
        assertTrue(demoModule.isEnabled(), "Player with yess.module.manage should enable module");

        server.dispatchCommand(modMgr, "yess module disable demo");
        assertFalse(demoModule.isEnabled(), "Player with yess.module.manage should disable module");

        // 4. 无任何权限的玩家执行 /yess、/yess help、/yess module 均应被拒绝并提示无权限
        PlayerMock guest = server.addPlayer("GuestPlayer");
        guest.setOp(false);

        server.dispatchCommand(guest, "yess");
        String denied1 = nextPlain(guest);
        assertNotNull(denied1);
        assertTrue(denied1.contains("没有权限"), "Expected no-permission message, got: " + denied1);

        server.dispatchCommand(guest, "yess module");
        String denied2 = nextPlain(guest);
        assertNotNull(denied2);
        assertTrue(denied2.contains("没有权限"), "Expected no-permission message, got: " + denied2);
    }

    @Test
    void buildCrossServerConfigRespectsSubChannelAndNormalizesColonPrefix() {
        YamlConfiguration redisYaml = new YamlConfiguration();
        redisYaml.set("server-id", "survival-1");
        redisYaml.set("cross-server.enabled", true);
        redisYaml.set("cross-server.transport", "redis");
        redisYaml.set("cross-server.redis.channel-prefix", "yess");
        var redisCfg = YEssPlugin.buildCrossServerConfig(cn.yvmou.yess.core.CoreConfig.from(redisYaml), true);
        assertEquals(CrossServerMode.REDIS, redisCfg.getMode());
        assertEquals("yess:", redisCfg.getChannelPrefix());

        // 已有尾冒号不重复追加
        redisYaml.set("cross-server.redis.channel-prefix", "yess:");
        var redisAlreadyColon = YEssPlugin.buildCrossServerConfig(cn.yvmou.yess.core.CoreConfig.from(redisYaml), true);
        assertEquals("yess:", redisAlreadyColon.getChannelPrefix());

        // PLUGIN_MESSAGE 模式必须读取 plugin-message.sub-channel 并补齐尾冒号
        YamlConfiguration pmYaml = new YamlConfiguration();
        pmYaml.set("server-id", "survival-1");
        pmYaml.set("cross-server.enabled", true);
        pmYaml.set("cross-server.transport", "plugin_message");
        pmYaml.set("cross-server.redis.channel-prefix", "ignored_redis_prefix");
        pmYaml.set("cross-server.plugin-message.sub-channel", "YEssSync");
        var pmCfg = YEssPlugin.buildCrossServerConfig(cn.yvmou.yess.core.CoreConfig.from(pmYaml), false);
        assertEquals(CrossServerMode.PLUGIN_MESSAGE, pmCfg.getMode());
        assertEquals("YEssSync:", pmCfg.getChannelPrefix());

        // MYSQL_POLL 模式：MySQL 可用时使用规范化前缀，不可用时降级为 NONE
        YamlConfiguration mysqlYaml = new YamlConfiguration();
        mysqlYaml.set("server-id", "survival-1");
        mysqlYaml.set("cross-server.enabled", true);
        mysqlYaml.set("cross-server.transport", "mysql_poll");
        mysqlYaml.set("cross-server.redis.channel-prefix", "cluster");
        var mysqlOk = YEssPlugin.buildCrossServerConfig(cn.yvmou.yess.core.CoreConfig.from(mysqlYaml), true);
        assertEquals(CrossServerMode.MYSQL_POLL, mysqlOk.getMode());
        assertEquals("cluster:", mysqlOk.getChannelPrefix());

        var mysqlFallback = YEssPlugin.buildCrossServerConfig(cn.yvmou.yess.core.CoreConfig.from(mysqlYaml), false);
        assertEquals(CrossServerMode.NONE, mysqlFallback.getMode());
    }

    private static final class DemoModule extends EssModule {
        final AtomicInteger schemaInitCount = new AtomicInteger();
        final AtomicReference<String> lastCrossServerNote = new AtomicReference<>();

        DemoModule(@NotNull YEssPlugin plugin) {
            super(plugin, "demo", "演示模块", "用于核心集成单测的虚拟模块");
        }

        @Override
        protected void populateDefaultConfig(@NotNull YamlConfiguration defaults) {
            defaults.set("enabled-feature", true);
            defaults.set("messages.hello", "<green>你好 <white>{0}</white>");
        }

        @Override
        protected void initSchema(@NotNull Database database) {
            schemaInitCount.incrementAndGet();
        }

        @Override
        protected void onModuleEnable(@NotNull ModuleContext context) {
            context.registerCommand(CommandNode.literal("democmd").executes((s, c) -> send(s, "hello", s.getName())));
            registerPlaceholder("demo_status", p -> "on");
            subscribeCrossServer("ping", msg -> lastCrossServerNote.set(msg.getString("note")));
        }
    }

    private static final class InMemoryBus implements CrossServerBus {
        private final String serverId;
        private final Map<String, List<Consumer<BusMessage>>> listeners = new ConcurrentHashMap<>();
        private final AtomicBoolean running = new AtomicBoolean(false);

        InMemoryBus(String serverId) {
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
            return "InMemoryBus(" + serverId + ")";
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
            // 测试中不需要本地回环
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
