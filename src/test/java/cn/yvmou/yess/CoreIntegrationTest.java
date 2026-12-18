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
import cn.yvmou.yess.core.CoreConfig;
import cn.yvmou.yess.core.EssModule;
import cn.yvmou.yess.core.ServerLocation;
import cn.yvmou.yess.core.SoundEffects;
import cn.yvmou.yess.module.ModuleGroup;
import cn.yvmou.yess.sync.CrossServerMessage;
import cn.yvmou.yess.sync.CrossServerService;
import cn.yvmou.yess.sync.CrossServerTeleportService;
import cn.yvmou.yess.sync.TeleportOptions;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockito.Mockito;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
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
        // 0. YLib 调试日志默认关闭，可通过 config.yml 的 debug 字段热重载切换
        assertFalse(plugin.coreConfig().debug());
        assertFalse(plugin.ylib().getLogger().isDebug(), "YEss should disable YLib debug logging by default");
        plugin.getConfig().set("debug", true);
        plugin.saveConfig();
        plugin.reloadCore();
        assertTrue(plugin.coreConfig().debug());
        assertTrue(plugin.ylib().getLogger().isDebug());
        plugin.getConfig().set("debug", false);
        plugin.saveConfig();
        plugin.reloadCore();
        assertFalse(plugin.ylib().getLogger().isDebug());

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
        // 跨服落地成功后应播放完成音效
        assertEquals(1L, countHeardSound(joining, "entity.enderman.teleport"),
                "Cross-server landing should play complete sound, heard=" + heardSoundNames(joining));
        // 确认票据已被原子消费
        assertTrue(plugin.storage().claimPendingTeleport(incomingUuid, "survival-1", System.currentTimeMillis()).isEmpty());
    }

    @Test
    void soundEffectsResolvesModernDottedCustomAndLegacyEnumNames() {
        assertEquals(Sound.BLOCK_NOTE_BLOCK_BANJO, SoundEffects.resolveBukkitSound("block.note_block.banjo"));
        assertEquals(Sound.BLOCK_NOTE_BLOCK_BANJO, SoundEffects.resolveBukkitSound("minecraft:block.note_block.banjo"));
        assertEquals(Sound.BLOCK_NOTE_BLOCK_BANJO, SoundEffects.resolveBukkitSound("BLOCK_NOTE_BLOCK_BANJO"));
        assertEquals(Key.key("minecraft", "block.note_block.banjo"), SoundEffects.resolveSoundKey("BLOCK_NOTE_BLOCK_BANJO"));

        assertEquals(Sound.ENTITY_ENDERMAN_TELEPORT, SoundEffects.resolveBukkitSound("entity.enderman.teleport"));
        assertEquals(Sound.ENTITY_ENDERMAN_TELEPORT, SoundEffects.resolveBukkitSound("ENTITY_ENDERMAN_TELEPORT"));

        assertEquals(Sound.ENTITY_ITEM_BREAK, SoundEffects.resolveBukkitSound("entity.item.break"));
        assertEquals(Sound.ENTITY_ITEM_BREAK, SoundEffects.resolveBukkitSound("ENTITY_ITEM_BREAK"));

        assertEquals(Sound.ENTITY_EXPERIENCE_ORB_PICKUP, SoundEffects.resolveBukkitSound("entity.experience_orb.pickup"));
        assertEquals(Sound.ENTITY_EXPERIENCE_ORB_PICKUP, SoundEffects.resolveBukkitSound("ENTITY_EXPERIENCE_ORB_PICKUP"));

        // 自定义命名空间资源包音效
        assertNull(SoundEffects.resolveBukkitSound("custom_pack:teleport.whoosh"));
        assertEquals(Key.key("custom_pack", "teleport.whoosh"), SoundEffects.resolveSoundKey("custom_pack:teleport.whoosh"));

        // 空值与非法键返回 null
        assertNull(SoundEffects.resolveSoundKey(null));
        assertNull(SoundEffects.resolveSoundKey("   "));
        assertNull(SoundEffects.resolveSoundKey("NOT_A_VALID_LEGACY_ENUM"));
    }

    @Test
    void warmupCountdownDisplaysEverySecondPlaysSoundsAndCleansUpOnCancelOrSilent() throws Exception {
        World world = server.addSimpleWorld("warmup_world");
        for (int x : new int[]{0, 20}) {
            world.getBlockAt(x, 63, 0).setType(Material.STONE);
            world.getBlockAt(x, 64, 0).setType(Material.AIR);
            world.getBlockAt(x, 65, 0).setType(Material.AIR);
        }
        ServerLocation dest = new ServerLocation("survival-1", "warmup_world", 20.5, 64.0, 0.5, 0f, 0f);

        // 1. 验证 5 种 warmup-display 模式每秒倒计时回调、音效与完成后任务不泄漏
        for (CoreConfig.WarmupDisplayMode mode : CoreConfig.WarmupDisplayMode.values()) {
            plugin.getConfig().set("teleport.warmup-display", mode.name());
            plugin.getConfig().set("teleport.sounds.enabled", true);
            plugin.saveConfig();
            plugin.reloadCore();

            PlayerMock player = server.addPlayer("Warmup_" + mode.name());
            player.teleport(new Location(world, 0.5, 64.0, 0.5));

            List<Integer> seconds = new ArrayList<>();
            List<CoreConfig.WarmupDisplayMode> modes = new ArrayList<>();
            AutoCloseable hook = plugin.teleportService().registerWarmupTickHook((p, sec, m, reason) -> {
                if (p.getUniqueId().equals(player.getUniqueId())) {
                    seconds.add(sec);
                    modes.add(m);
                }
            });

            CompletableFuture<CrossServerTeleportService.TeleportResult> future = plugin.teleportService().teleport(
                    player, dest, TeleportOptions.builder().warmupSeconds(3).reason("test:" + mode.name()).build()
            );
            assertTrue(plugin.teleportService().isWarmingUp(player.getUniqueId()));
            assertEquals(List.of(3), seconds, "Should emit initial second 3 immediately for mode " + mode);

            scheduler.tick(20);
            assertEquals(List.of(3, 2), seconds, "Should emit second 2 at 20 ticks for mode " + mode);

            scheduler.tick(20);
            assertEquals(List.of(3, 2, 1), seconds, "Should emit second 1 at 40 ticks for mode " + mode);

            scheduler.tick(20);
            assertEquals(CrossServerTeleportService.TeleportResult.SUCCESS, future.get());
            assertFalse(plugin.teleportService().isWarmingUp(player.getUniqueId()));
            assertEquals(List.of(mode, mode, mode), modes);
            assertEquals(20.5, player.getLocation().getX(), 1e-6);

            // 验证每秒预热音与传送完成音
            long tickSoundCount = countHeardSound(player, "block.note_block.banjo");
            assertEquals(3L, tickSoundCount, "Expected 3 warmup tick sounds for 3s warmup in mode " + mode
                    + ", heard=" + heardSoundNames(player));
            assertEquals(1L, countHeardSound(player, "entity.enderman.teleport"),
                    "Expected 1 complete sound in mode " + mode + ", heard=" + heardSoundNames(player));

            // 继续推进时钟确认倒计时任务已彻底清理，无泄漏回调
            scheduler.tick(60);
            assertEquals(3, seconds.size(), "Warmup timer leaked after completion for mode " + mode);

            // CHAT 模式应向聊天栏发送每秒倒计时文本；NONE 模式不应向聊天栏发送倒计时文本
            List<String> chatLines = new ArrayList<>();
            String line;
            while ((line = nextPlain(player)) != null) {
                chatLines.add(line);
            }
            if (mode == CoreConfig.WarmupDisplayMode.CHAT) {
                long countdownLines = chatLines.stream().filter(s -> s.contains("传送倒计时")).count();
                assertEquals(3L, countdownLines, "CHAT mode should send 3 countdown messages, got: " + chatLines);
            } else if (mode == CoreConfig.WarmupDisplayMode.NONE) {
                assertTrue(chatLines.stream().noneMatch(s -> s.contains("传送倒计时")),
                        "NONE mode should not emit countdown chat messages: " + chatLines);
            }
            hook.close();
        }

        // 2. 移动打断预热：停止倒计时任务并播放 cancelled 音效
        plugin.getConfig().set("teleport.warmup-display", "ACTION_BAR");
        plugin.saveConfig();
        plugin.reloadCore();

        PlayerMock mover = server.addPlayer("WarmupMover");
        mover.teleport(new Location(world, 0.5, 64.0, 0.5));
        AtomicInteger moverTicks = new AtomicInteger();
        AutoCloseable moverHook = plugin.teleportService().registerWarmupTickHook((p, sec, m, r) -> {
            if (p.getUniqueId().equals(mover.getUniqueId())) moverTicks.incrementAndGet();
        });
        CompletableFuture<CrossServerTeleportService.TeleportResult> moveFuture = plugin.teleportService().teleport(
                mover, dest, TeleportOptions.builder().warmupSeconds(3).cancelOnMove(true).build()
        );
        assertEquals(1, moverTicks.get());
        mover.teleport(new Location(world, 2.5, 64.0, 0.5));
        scheduler.tick(5);
        assertEquals(CrossServerTeleportService.TeleportResult.CANCELLED_MOVE, moveFuture.get());
        assertFalse(plugin.teleportService().isWarmingUp(mover.getUniqueId()));
        assertEquals(1L, countHeardSound(mover, "entity.item.break"),
                "Move cancel should play cancelled sound, heard=" + heardSoundNames(mover));
        scheduler.tick(100);
        assertEquals(1, moverTicks.get(), "Cancelled warmup task must not tick again after move cancel");
        moverHook.close();

        // 3. 受伤打断预热：停止倒计时任务并播放 cancelled 音效
        PlayerMock hurt = server.addPlayer("WarmupHurt");
        hurt.teleport(new Location(world, 0.5, 64.0, 0.5));
        AtomicInteger hurtTicks = new AtomicInteger();
        AutoCloseable hurtHook = plugin.teleportService().registerWarmupTickHook((p, sec, m, r) -> {
            if (p.getUniqueId().equals(hurt.getUniqueId())) hurtTicks.incrementAndGet();
        });
        CompletableFuture<CrossServerTeleportService.TeleportResult> dmgFuture = plugin.teleportService().teleport(
                hurt, dest, TeleportOptions.builder().warmupSeconds(3).cancelOnDamage(true).build()
        );
        Bukkit.getPluginManager().callEvent(new EntityDamageEvent(hurt, EntityDamageEvent.DamageCause.CUSTOM, 2.0));
        assertEquals(CrossServerTeleportService.TeleportResult.CANCELLED_DAMAGE, dmgFuture.get());
        assertFalse(plugin.teleportService().isWarmingUp(hurt.getUniqueId()));
        assertEquals(1L, countHeardSound(hurt, "entity.item.break"),
                "Damage cancel should play cancelled sound, heard=" + heardSoundNames(hurt));
        scheduler.tick(100);
        assertEquals(1, hurtTicks.get(), "Cancelled warmup task must not tick again after damage cancel");
        hurtHook.close();

        // 4. 离线取消预热：清理任务且不向离线玩家播放取消音
        PlayerMock quitter = server.addPlayer("WarmupQuit");
        quitter.teleport(new Location(world, 0.5, 64.0, 0.5));
        CompletableFuture<CrossServerTeleportService.TeleportResult> quitFuture = plugin.teleportService().teleport(
                quitter, dest, TeleportOptions.builder().warmupSeconds(3).build()
        );
        Bukkit.getPluginManager().callEvent(new PlayerQuitEvent(quitter, Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));
        assertEquals(CrossServerTeleportService.TeleportResult.CANCELLED_QUIT, quitFuture.get());
        assertFalse(plugin.teleportService().isWarmingUp(quitter.getUniqueId()));
        assertEquals(0L, countHeardSound(quitter, "entity.item.break"),
                "Quitting player should not receive cancelled sound");

        // 5. TeleportOptions.silent() = true：不发倒计时也不播放任何音效
        PlayerMock silentPlayer = server.addPlayer("WarmupSilent");
        silentPlayer.teleport(new Location(world, 0.5, 64.0, 0.5));
        AtomicInteger silentTicks = new AtomicInteger();
        AutoCloseable silentHook = plugin.teleportService().registerWarmupTickHook((p, sec, m, r) -> {
            if (p.getUniqueId().equals(silentPlayer.getUniqueId())) silentTicks.incrementAndGet();
        });
        CompletableFuture<CrossServerTeleportService.TeleportResult> silentFuture = plugin.teleportService().teleport(
                silentPlayer, dest, TeleportOptions.builder().warmupSeconds(2).silent(true).build()
        );
        scheduler.tick(45);
        assertEquals(CrossServerTeleportService.TeleportResult.SUCCESS, silentFuture.get());
        assertEquals(0, silentTicks.get(), "Silent teleport must not emit warmup ticks");
        assertTrue(silentPlayer.getHeardSounds().isEmpty(), "Silent teleport must not play any sounds");
        assertNull(silentPlayer.nextComponentMessage(), "Silent teleport must not send chat messages");
        silentHook.close();

        // 6. teleport.sounds.enabled = false 时不播放任何音效
        plugin.getConfig().set("teleport.sounds.enabled", false);
        plugin.saveConfig();
        plugin.reloadCore();
        PlayerMock mutedPlayer = server.addPlayer("WarmupMuted");
        mutedPlayer.teleport(new Location(world, 0.5, 64.0, 0.5));
        CompletableFuture<CrossServerTeleportService.TeleportResult> mutedFuture = plugin.teleportService().teleport(
                mutedPlayer, dest, TeleportOptions.builder().warmupSeconds(2).build()
        );
        scheduler.tick(45);
        assertEquals(CrossServerTeleportService.TeleportResult.SUCCESS, mutedFuture.get());
        assertTrue(mutedPlayer.getHeardSounds().isEmpty(), "No sounds should play when teleport.sounds.enabled=false");

        // 7. suppressSuccessMessage(true)：正常读条与播放完成音效，但不发送核心「传送成功！」消息
        plugin.getConfig().set("teleport.sounds.enabled", true);
        plugin.saveConfig();
        plugin.reloadCore();
        PlayerMock customMsgPlayer = server.addPlayer("WarmupSuppressedSuccess");
        customMsgPlayer.teleport(new Location(world, 0.5, 64.0, 0.5));
        CompletableFuture<CrossServerTeleportService.TeleportResult> suppressedFuture = plugin.teleportService().teleport(
                customMsgPlayer, dest, TeleportOptions.builder().warmupSeconds(2).suppressSuccessMessage(true).build()
        );
        scheduler.tick(45);
        assertEquals(CrossServerTeleportService.TeleportResult.SUCCESS, suppressedFuture.get());
        assertEquals(2L, countHeardSound(customMsgPlayer, "block.note_block.banjo"),
                "suppressSuccessMessage must preserve warmup tick sounds");
        assertEquals(1L, countHeardSound(customMsgPlayer, "entity.enderman.teleport"),
                "suppressSuccessMessage must still play complete sound");
        List<String> suppressedLines = new ArrayList<>();
        String sLine;
        while ((sLine = nextPlain(customMsgPlayer)) != null) {
            suppressedLines.add(sLine);
        }
        assertTrue(suppressedLines.stream().anyMatch(s -> s.contains("正在准备传送")),
                "suppressSuccessMessage should keep warmup-start message, got: " + suppressedLines);
        assertTrue(suppressedLines.stream().noneMatch(s -> s.contains("传送成功")),
                "suppressSuccessMessage must suppress core teleport.success message, got: " + suppressedLines);
    }

    private static long countHeardSound(PlayerMock player, String soundKey) {
        String bare = soundKey.startsWith("minecraft:") ? soundKey.substring("minecraft:".length()) : soundKey;
        String namespaced = "minecraft:" + bare;
        return player.getHeardSounds().stream()
                .map(s -> s.getSound())
                .filter(name -> bare.equalsIgnoreCase(name) || namespaced.equalsIgnoreCase(name))
                .count();
    }

    private static List<String> heardSoundNames(PlayerMock player) {
        return player.getHeardSounds().stream().map(s -> s.getSound()).toList();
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

    @Test
    void blankModuleAndCoreMessagesAreSilentlySuppressedWithoutPrefixOrFallback() throws Exception {
        assertTrue(plugin.enableModuleAndSave("demo"));
        PlayerMock player = server.addPlayer("SilentTester");
        player.setOp(true);
        while (player.nextComponentMessage() != null) {
            // drain join messages if any
        }

        // 1. 模块消息设为 "" 或纯空白：send / sendPlain / sendRaw 均不发送前缀或空行
        demoModule.moduleConfig().set("messages.hello", "");
        demoModule.moduleConfig().set("messages.spaces", "   \t  ");
        demoModule.moduleConfig().set("messages.bar", "");
        demoModule.moduleConfig().set("messages.title_a", "");
        demoModule.moduleConfig().set("messages.title_b", "   ");
        demoModule.moduleConfig().set("messages.title_real", "<gold>仅主标题");
        demoModule.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule("demo"));

        demoModule.callSend(player, "hello", player.getName());
        demoModule.callSend(player, "spaces");
        demoModule.callSendPlain(player, "hello", player.getName());
        demoModule.callSendPlain(player, "spaces");
        demoModule.callSendRaw(player, "");
        demoModule.callSendRaw(player, "   ");
        assertNull(player.nextComponentMessage(), "Blank module messages and sendRaw must emit zero chat lines");

        // ActionBar 与 Title 皆为空时不调用底层发送；仅其一非空时正常发送
        Player mockPlayer = Mockito.mock(Player.class);
        demoModule.callSendActionBar(mockPlayer, "bar");
        demoModule.callSendTitle(mockPlayer, "title_a", "title_b", 5, 20, 5);
        demoModule.callSendTitle(mockPlayer, null, "title_b", 5, 20, 5);
        Mockito.verify(mockPlayer, Mockito.never()).sendActionBar(Mockito.any(Component.class));
        Mockito.verify(mockPlayer, Mockito.never()).showTitle(Mockito.any(Title.class));

        demoModule.callSendTitle(mockPlayer, "title_real", "title_b", 5, 20, 5);
        Mockito.verify(mockPlayer, Mockito.times(1)).showTitle(Mockito.any(Title.class));

        // 2. 核心语言文件键设为 ""：模块回退核心语言（无论是否自定义 module prefix）与 sendCore 均静默跳过
        File coreLang = new File(new File(plugin.getDataFolder(), "lang"), "messages_zh_CN.yml");
        assertTrue(coreLang.isFile());
        YamlConfiguration langYaml = YamlConfiguration.loadConfiguration(coreLang);
        langYaml.set("common.no-permission", "");
        langYaml.set("command.help-footer", "");
        langYaml.save(coreLang);
        plugin.coreMessages().reload();

        demoModule.callSend(player, "common.no-permission");
        demoModule.callSendPlain(player, "common.no-permission");
        demoModule.callSendCore(player, "common.no-permission");
        assertNull(player.nextComponentMessage(), "Silenced core key must not emit default prefix");

        // 即使模块配置了自定义 messages.prefix，回退到已静音的核心键也不得强拼前缀
        demoModule.moduleConfig().set("messages.prefix", "<aqua>[CustomDemo] ");
        demoModule.callSend(player, "common.no-permission");
        assertNull(player.nextComponentMessage(), "Silenced core key must not emit custom module prefix");

        // /yess help 中被置空的 command.help-footer 不应输出空行
        server.dispatchCommand(player, "yess help");
        List<String> helpLines = new ArrayList<>();
        String line;
        while ((line = nextPlain(player)) != null) {
            helpLines.add(line);
        }
        assertFalse(helpLines.isEmpty());
        assertTrue(helpLines.stream().noneMatch(String::isBlank),
                "Silenced command.help-footer must not emit blank line, got: " + helpLines);

        // 恢复非空模块消息后正常带自定义前缀发送
        demoModule.moduleConfig().set("messages.hello", "<green>你好 <white>{0}</white>");
        demoModule.callSend(player, "hello", "Steve");
        String normal = nextPlain(player);
        assertEquals("[CustomDemo] 你好 Steve", normal);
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

        void callSend(@NotNull CommandSender sender, @NotNull String key, @NotNull Object... args) {
            send(sender, key, args);
        }

        void callSendPlain(@NotNull CommandSender sender, @NotNull String key, @NotNull Object... args) {
            sendPlain(sender, key, args);
        }

        void callSendRaw(@NotNull CommandSender sender, @NotNull String tpl, @NotNull Object... args) {
            sendRaw(sender, tpl, args);
        }

        void callSendCore(@NotNull CommandSender sender, @NotNull String key, @NotNull Object... args) {
            sendCore(sender, key, args);
        }

        void callSendActionBar(@NotNull Player player, @NotNull String key, @NotNull Object... args) {
            sendActionBar(player, key, args);
        }

        void callSendTitle(@NotNull Player player, @Nullable String t, @Nullable String s, int fi, int st, int fo, @NotNull Object... args) {
            sendTitle(player, t, s, fi, st, fo, args);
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
