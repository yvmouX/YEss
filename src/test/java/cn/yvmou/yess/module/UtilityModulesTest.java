package cn.yvmou.yess.module;

import cn.yvmou.ylib.messaging.BusMessage;
import cn.yvmou.ylib.messaging.BusSubscription;
import cn.yvmou.ylib.messaging.CrossServerBus;
import cn.yvmou.ylib.messaging.CrossServerMode;
import cn.yvmou.ylib.scheduler.TestScheduler;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.ModuleIds;
import cn.yvmou.yess.core.PlayerProfile;
import cn.yvmou.yess.module.afk.AfkModule;
import cn.yvmou.yess.module.afk.AfkStateTracker;
import cn.yvmou.yess.module.kit.KitDefinition;
import cn.yvmou.yess.module.kit.KitGuiHolders;
import cn.yvmou.yess.module.kit.KitItemSerializer;
import cn.yvmou.yess.module.kit.KitModule;
import cn.yvmou.yess.module.kit.KitRepository;
import cn.yvmou.yess.module.kit.SweetMailKitHook;
import cn.yvmou.yess.module.playerinfo.PlayerInfoModule;
import cn.yvmou.yess.module.playerinfo.PlaytimeLeaderboardRepository;
import cn.yvmou.yess.module.playerutility.PlayerUtilityModule;
import cn.yvmou.yess.module.playerutility.UtilityCooldownTracker;
import cn.yvmou.yess.module.playerutility.UtilityParsers;
import cn.yvmou.yess.module.workbench.ShulkerBoxManager;
import cn.yvmou.yess.module.workbench.TrashHolder;
import cn.yvmou.yess.module.workbench.WorkbenchModule;
import cn.yvmou.yess.sync.CrossServerMessage;
import cn.yvmou.yess.sync.CrossServerService;
import com.destroystokyo.paper.event.player.PlayerPostRespawnEvent;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.WeatherType;
import org.bukkit.World;
import org.bukkit.block.ShulkerBox;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.potion.PotionEffectType;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UtilityModulesTest {

    private ServerMock server;
    private TestScheduler scheduler;
    private InMemoryBus fakeBus;
    private YEssPlugin plugin;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        scheduler = TestScheduler.immediate();
        fakeBus = new InMemoryBus("survival-1");
        YEssPlugin.setTestOverrides(new YEssPlugin.TestOverrides(
                scheduler,
                null,
                fakeBus,
                null
        ));
        plugin = MockBukkit.load(YEssPlugin.class);
    }

    @AfterEach
    void tearDown() {
        YEssPlugin.setTestOverrides(null);
        MockBukkit.unmock();
    }

    // ==================== 1. 模块注册、默认配置与 UTF-8 无 BOM 校验 ====================

    @Test
    void allSixUtilityModulesRegisteredDisabledByDefaultWithValidConfigs() throws Exception {
        List<String> expectedIds = List.of(
                ModuleIds.WORKBENCH,
                ModuleIds.PLAYER_UTILITY,
                ModuleIds.PLAYER_INFO,
                ModuleIds.KIT,
                ModuleIds.AFK,
                ModuleIds.FLIGHT
        );

        for (String id : expectedIds) {
            var opt = plugin.moduleManager().getModule(id);
            assertTrue(opt.isPresent(), "Module should be registered: " + id);
            assertFalse(opt.get().isEnabled(), "Module must be disabled by default: " + id);

            String resource = "modules/" + id + ".yml";
            try (InputStream in = plugin.getResource(resource)) {
                assertNotNull(in, "Default config resource must exist: " + resource);
                byte[] raw = in.readAllBytes();
                assertFalse(raw.length >= 3 && (raw[0] & 0xFF) == 0xEF && (raw[1] & 0xFF) == 0xBB && (raw[2] & 0xFF) == 0xBF,
                        "YAML config must be UTF-8 without BOM: " + resource);
            }
            try (InputStream in = plugin.getResource(resource);
                 InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                YamlConfiguration yaml = YamlConfiguration.loadConfiguration(reader);
                assertNotNull(yaml.getConfigurationSection("messages"), "messages section required in " + resource);
            }
        }
    }

    // ==================== 2. Workbench 模块测试 ====================

    @Test
    void workbenchFeatureTogglesTrashAndShulkerAntiDupe() {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.WORKBENCH));
        WorkbenchModule mod = (WorkbenchModule) plugin.moduleManager().getModule(ModuleIds.WORKBENCH).orElseThrow();

        // 默认开启的子命令全部注册
        assertTrue(plugin.ylib().getCommandManager().isRegistered("craft"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("ec"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("anvil"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("smithing"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("grindstone"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("loom"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("stonecutter"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("cartography"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("trash"));
        assertNotNull(mod.shulkerBoxManager());

        // /trash 打开独立 TrashHolder 并在关闭后自动清空
        PlayerMock player = server.addPlayer("Builder");
        player.setOp(true);
        assertTrue(player.performCommand("trash"));
        Inventory top = player.getOpenInventory().getTopInventory();
        assertTrue(top.getHolder() instanceof TrashHolder);
        top.setItem(0, new ItemStack(Material.COBBLESTONE, 64));
        player.closeInventory();
        assertNull(top.getItem(0), "Trash inventory must be cleared on close");

        // 手持潜影盒直开与安全写回校验
        ItemStack shulkerItem = new ItemStack(Material.SHULKER_BOX, 1);
        ShulkerBoxManager shulkerMgr = mod.shulkerBoxManager();
        assertNotNull(shulkerMgr);
        player.getInventory().setHeldItemSlot(0);
        player.getInventory().setItem(0, shulkerItem);
        assertTrue(shulkerMgr.openShulkerFromMainHand(player));
        assertTrue(shulkerMgr.hasActiveSession(player.getUniqueId()));
        assertTrue(player.getOpenInventory().getTopInventory().getHolder() instanceof ShulkerBoxManager.ShulkerHolder);

        // 向潜影盒 GUI 放入物品后关闭 -> 应原子写回主手潜影盒
        player.getOpenInventory().getTopInventory().setItem(0, new ItemStack(Material.DIAMOND, 3));
        player.closeInventory();
        assertFalse(shulkerMgr.hasActiveSession(player.getUniqueId()));
        ItemStack updatedShulker = player.getInventory().getItem(0);
        assertNotNull(updatedShulker);
        BlockStateMeta updatedMeta = (BlockStateMeta) updatedShulker.getItemMeta();
        ShulkerBox updatedBox = (ShulkerBox) updatedMeta.getBlockState();
        ItemStack storedDiamond = updatedBox.getInventory().getItem(0);
        assertNotNull(storedDiamond);
        assertEquals(Material.DIAMOND, storedDiamond.getType());
        assertEquals(3, storedDiamond.getAmount());

        // 篡改测试：打开后若原槽位被旁路替换成其他物品 -> 写回必须安全中止，不得覆盖
        assertTrue(shulkerMgr.openShulkerFromMainHand(player));
        player.getOpenInventory().getTopInventory().setItem(1, new ItemStack(Material.GOLD_INGOT, 5));
        player.getInventory().setItem(0, new ItemStack(Material.DIRT, 1));
        assertFalse(shulkerMgr.flushAndCloseSession(player, true));
        assertEquals(Material.DIRT, player.getInventory().getItem(0).getType());

        // 关闭部分子功能后热重载 -> 对应命令与潜影盒管理器自动注销，零残留
        mod.moduleConfig().set("features.anvil", false);
        mod.moduleConfig().set("features.trash", false);
        mod.moduleConfig().set("features.shulker-open", false);
        mod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.WORKBENCH));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("anvil"));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("trash"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("craft"));
        assertNull(mod.shulkerBoxManager());

        // 停用模块全部清理
        assertTrue(plugin.disableModuleAndSave(ModuleIds.WORKBENCH));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("craft"));
    }

    // ==================== 3. PlayerUtility 模块测试 ====================

    @Test
    void playerUtilityParsersCooldownsKvPersistenceAndFeatureIsolation() throws Exception {
        // 纯逻辑解析与换算验证
        assertEquals(0.2f, UtilityParsers.toBukkitSpeed(1.0, false), 1e-4f);
        assertEquals(1.0f, UtilityParsers.toBukkitSpeed(10.0, false), 1e-4f);
        assertEquals(0.1f, UtilityParsers.toBukkitSpeed(1.0, true), 1e-4f);
        assertEquals(1.0f, UtilityParsers.toBukkitSpeed(10.0, true), 1e-4f);
        assertTrue(UtilityParsers.parseSpeed("0").isEmpty());
        assertTrue(UtilityParsers.parseSpeed("11").isEmpty());
        assertEquals(5.5, UtilityParsers.parseSpeed("5.5").orElseThrow(), 1e-6);

        assertEquals(1000L, UtilityParsers.parsePlayerTime("day").orElseThrow());
        assertEquals(13000L, UtilityParsers.parsePlayerTime("night").orElseThrow());
        assertEquals(6500L, UtilityParsers.parsePlayerTime("6500").orElseThrow());
        assertTrue(UtilityParsers.parsePlayerTime("99999").isEmpty());
        assertEquals(WeatherType.CLEAR, UtilityParsers.parsePlayerWeather("clear").orElseThrow());
        assertEquals(WeatherType.DOWNFALL, UtilityParsers.parsePlayerWeather("rain").orElseThrow());

        // 冷却追踪器确定性时钟测试
        AtomicLong fakeClock = new AtomicLong(10_000L);
        UtilityCooldownTracker cd = new UtilityCooldownTracker(fakeClock::get);
        UUID uid = UUID.randomUUID();
        assertEquals(0L, cd.remainingSeconds("heal", uid));
        cd.record("heal", uid, 30L);
        assertEquals(30L, cd.remainingSeconds("heal", uid));
        fakeClock.addAndGet(15_000L);
        assertEquals(15L, cd.remainingSeconds("heal", uid));
        fakeClock.addAndGet(15_000L);
        assertEquals(0L, cd.remainingSeconds("heal", uid));

        // 启用 player-utility 模块
        assertTrue(plugin.enableModuleAndSave(ModuleIds.PLAYER_UTILITY));
        PlayerUtilityModule mod = (PlayerUtilityModule) plugin.moduleManager().getModule(ModuleIds.PLAYER_UTILITY).orElseThrow();

        PlayerMock alice = server.addPlayer("Alice");
        alice.setOp(true);
        assertEquals("off", plugin.placeholders().resolve(alice, "glow_status"));
        assertEquals("off", plugin.placeholders().resolve(alice, "nv_status"));

        // /glow 切换 + KV 持久化 + PAPI 精准返回 on/off
        assertTrue(alice.performCommand("glow"));
        assertTrue(alice.isGlowing());
        assertEquals("on", plugin.placeholders().resolve(alice, "glow_status"));
        assertTrue(plugin.storage().getPlayerFlag(alice.getUniqueId(), ModuleIds.PLAYER_UTILITY, PlayerUtilityModule.KV_GLOW, false));

        // /nv 切换 + KV 持久化 + PAPI
        assertTrue(alice.performCommand("nv"));
        assertEquals("on", plugin.placeholders().resolve(alice, "nv_status"));
        assertTrue(plugin.storage().getPlayerFlag(alice.getUniqueId(), ModuleIds.PLAYER_UTILITY, PlayerUtilityModule.KV_NV, false));

        // /god 切换 + 拦截伤害事件
        assertTrue(alice.performCommand("god"));
        assertTrue(mod.isGodEnabled(alice.getUniqueId()));
        EntityDamageEvent dmg = new EntityDamageEvent(alice, EntityDamageEvent.DamageCause.FALL, 6.0);
        Bukkit.getPluginManager().callEvent(dmg);
        assertTrue(dmg.isCancelled(), "God mode must cancel damage");

        // 跨服同步消息将 glow 设为关闭 -> 本地即时生效
        CrossServerMessage syncOff = CrossServerMessage.builder("survival-2", ModuleIds.PLAYER_UTILITY, PlayerUtilityModule.ACTION_STATE_SYNC)
                .put("uuid", alice.getUniqueId())
                .put("key", PlayerUtilityModule.KV_GLOW)
                .put("value", false)
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.PLAYER_UTILITY), "survival-2", syncOff.toJson());
        assertFalse(alice.isGlowing());
        assertEquals("off", plugin.placeholders().resolve(alice, "glow_status"));

        // /repair 修复受损装备
        ItemStack sword = new ItemStack(Material.DIAMOND_SWORD);
        Damageable dm = (Damageable) sword.getItemMeta();
        dm.setDamage(50);
        sword.setItemMeta(dm);
        alice.getInventory().setItemInMainHand(sword);
        assertTrue(alice.performCommand("repair"));
        assertEquals(0, ((Damageable) alice.getInventory().getItemInMainHand().getItemMeta()).getDamage());

        // /hat 佩戴物品（忽略黑名单材质）
        alice.getInventory().setHelmet(null);
        alice.getInventory().setItemInMainHand(new ItemStack(Material.GLASS, 2));
        assertTrue(alice.performCommand("hat"));
        assertNotNull(alice.getInventory().getHelmet());
        assertEquals(Material.GLASS, alice.getInventory().getHelmet().getType());
        assertEquals(1, alice.getInventory().getHelmet().getAmount());
        assertEquals(1, alice.getInventory().getItemInMainHand().getAmount());

        // /feed, /heal, /speed, /ptime, /pweather, /ping, /near 冒烟测试
        alice.setFoodLevel(5);
        assertTrue(alice.performCommand("feed"));
        assertEquals(20, alice.getFoodLevel());

        alice.setHealth(6.0);
        assertTrue(alice.performCommand("heal"));
        assertEquals(20.0, alice.getHealth(), 1e-6);

        assertTrue(alice.performCommand("speed 5"));
        assertEquals(UtilityParsers.toBukkitSpeed(5.0, false), alice.getWalkSpeed(), 1e-4f);
        assertTrue(alice.performCommand("speed reset"));
        assertEquals(UtilityParsers.DEFAULT_WALK_SPEED, alice.getWalkSpeed(), 1e-4f);

        assertTrue(alice.performCommand("ptime night"));
        assertTrue(alice.performCommand("pweather rain"));
        assertTrue(alice.performCommand("ping"));
        assertTrue(alice.performCommand("near 100"));

        // 模拟与 SweetFlight 共存：关闭 features.fly 后重载 -> /fly 与 %yess_fly_status% 不再注册
        mod.moduleConfig().set("features.fly", false);
        mod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.PLAYER_UTILITY));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("fly"));
        assertNull(plugin.placeholders().resolve(alice, "fly_status"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("glow"));

        // 登录自动恢复持久化状态验证
        UUID rejoinId = UUID.randomUUID();
        plugin.storage().setPlayerFlag(rejoinId, ModuleIds.PLAYER_UTILITY, PlayerUtilityModule.KV_GLOW, true);
        PlayerMock bob = new PlayerMock(server, "Bob", rejoinId);
        server.addPlayer(bob);
        assertTrue(bob.isGlowing(), "Persisted glow state should be restored on login");
        assertEquals("on", plugin.placeholders().resolve(bob, "glow_status"));
    }

    @Test
    void playerUtilityPostRespawnRestoresNightVisionGlowAndFlyWithZeroLeak() {
        World world = server.addSimpleWorld("world");
        assertTrue(plugin.enableModuleAndSave(ModuleIds.PLAYER_UTILITY));
        PlayerUtilityModule mod = (PlayerUtilityModule) plugin.moduleManager().getModule(ModuleIds.PLAYER_UTILITY).orElseThrow();

        PlayerMock hero = server.addPlayer("RespawnHero");
        hero.setOp(true);
        assertTrue(hero.performCommand("nv"));
        assertTrue(hero.performCommand("glow"));
        assertTrue(hero.performCommand("fly"));
        assertTrue(hero.hasPotionEffect(PotionEffectType.NIGHT_VISION));
        assertTrue(hero.isGlowing());
        assertTrue(hero.getAllowFlight());

        // 模拟死亡重置玩家药水效果、发光与飞行权限
        hero.removePotionEffect(PotionEffectType.NIGHT_VISION);
        hero.setGlowing(false);
        hero.setAllowFlight(false);
        assertFalse(hero.hasPotionEffect(PotionEffectType.NIGHT_VISION));
        assertFalse(hero.isGlowing());
        assertFalse(hero.getAllowFlight());

        // 触发跨平台 onPostRespawn（MockBukkit + Paper API 下由 PlayerPostRespawnEvent 驱动）
        Bukkit.getPluginManager().callEvent(new PlayerPostRespawnEvent(hero, new Location(world, 0.5, 64.0, 0.5), false));
        assertTrue(hero.hasPotionEffect(PotionEffectType.NIGHT_VISION), "Night vision should be restored after respawn");
        assertTrue(hero.isGlowing(), "Glow state should be restored after respawn");
        assertTrue(hero.getAllowFlight(), "Fly permission should be restored after respawn");

        // 关闭 night-vision.restore-on-respawn 后仅恢复 glow 与 fly，不重新赋予夜视
        mod.moduleConfig().set("night-vision.restore-on-respawn", false);
        hero.removePotionEffect(PotionEffectType.NIGHT_VISION);
        hero.setGlowing(false);
        hero.setAllowFlight(false);
        Bukkit.getPluginManager().callEvent(new PlayerPostRespawnEvent(hero, new Location(world, 0.5, 64.0, 0.5), false));
        assertFalse(hero.hasPotionEffect(PotionEffectType.NIGHT_VISION),
                "Night vision must not be restored when night-vision.restore-on-respawn is false");
        assertTrue(hero.isGlowing());
        assertTrue(hero.getAllowFlight());

        // 热重载后订阅无重复泄漏且依然正常恢复
        mod.moduleConfig().set("night-vision.restore-on-respawn", true);
        mod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.PLAYER_UTILITY));
        hero.removePotionEffect(PotionEffectType.NIGHT_VISION);
        hero.setGlowing(false);
        hero.setAllowFlight(false);
        Bukkit.getPluginManager().callEvent(new PlayerPostRespawnEvent(hero, new Location(world, 0.5, 64.0, 0.5), false));
        assertTrue(hero.hasPotionEffect(PotionEffectType.NIGHT_VISION));
        assertTrue(hero.isGlowing());
        assertTrue(hero.getAllowFlight());

        // 停用模块后自动注销跨平台重生订阅（零残留）
        assertTrue(plugin.disableModuleAndSave(ModuleIds.PLAYER_UTILITY));
        hero.removePotionEffect(PotionEffectType.NIGHT_VISION);
        hero.setGlowing(false);
        hero.setAllowFlight(false);
        Bukkit.getPluginManager().callEvent(new PlayerPostRespawnEvent(hero, new Location(world, 0.5, 64.0, 0.5), false));
        assertFalse(hero.hasPotionEffect(PotionEffectType.NIGHT_VISION));
        assertFalse(hero.isGlowing());
        assertFalse(hero.getAllowFlight());
    }

    // ==================== 4. PlayerInfo 模块测试 ====================

    @Test
    void playerInfoLeaderboardCrossServerListSeenAndWhois() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.PLAYER_INFO));
        PlayerInfoModule mod = (PlayerInfoModule) plugin.moduleManager().getModule(ModuleIds.PLAYER_INFO).orElseThrow();

        long now = System.currentTimeMillis();
        plugin.storage().upsertPlayerProfile(new PlayerProfile(UUID.randomUUID(), "TopOne", now - 100_000, now, "survival-1", 7200L, "127.0.0.1"));
        plugin.storage().upsertPlayerProfile(new PlayerProfile(UUID.randomUUID(), "TopTwo", now - 200_000, now, "survival-2", 3600L, "127.0.0.2"));
        plugin.storage().upsertPlayerProfile(new PlayerProfile(UUID.randomUUID(), "TopThree", now - 300_000, now, "lobby", 1800L, "127.0.0.3"));

        PlaytimeLeaderboardRepository.LeaderboardPage page1 = mod.leaderboardRepository().queryPageAsync(1, 2, 100).get();
        assertEquals(1, page1.page());
        assertEquals(2, page1.totalPages());
        assertEquals(2, page1.entries().size());
        assertEquals("TopOne", page1.entries().get(0).name());
        assertEquals(1, page1.entries().get(0).rank());
        assertEquals("TopTwo", page1.entries().get(1).name());

        PlaytimeLeaderboardRepository.LeaderboardPage page2 = mod.leaderboardRepository().queryPageAsync(2, 2, 100).get();
        assertEquals(2, page2.page());
        assertEquals(1, page2.entries().size());
        assertEquals("TopThree", page2.entries().get(0).name());
        assertEquals(3, page2.entries().get(0).rank());

        // 模拟本地与远端在线玩家
        PlayerMock viewer = server.addPlayer("Viewer");
        viewer.setOp(true);
        UUID remoteId = UUID.randomUUID();
        CrossServerMessage remoteJoin = CrossServerMessage.builder("survival-2", CrossServerService.CORE_MODULE, "player_join")
                .put("uuid", remoteId)
                .put("name", "RemoteHero")
                .put("server", "survival-2")
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(CrossServerService.CORE_MODULE), "survival-2", remoteJoin.toJson());

        assertTrue(viewer.performCommand("list"));
        assertTrue(viewer.performCommand("seen TopOne"));
        assertTrue(viewer.performCommand("whois Viewer"));
        assertTrue(viewer.performCommand("playtime"));
        assertTrue(viewer.performCommand("playtime TopTwo"));
        assertTrue(viewer.performCommand("playtime top 1"));
    }

    // ==================== 5. Kit 模块测试 ====================

    @Test
    void kitMigrationSerializationAtomicCooldownMaxClaimsFirstJoinAndPerSessionGui() throws Exception {
        // 1. 物品 Base64 往返编解码验证
        ItemStack sword = new ItemStack(Material.IRON_SWORD, 1);
        ItemMeta meta = sword.getItemMeta();
        meta.displayName(Component.text("新手长剑"));
        sword.setItemMeta(meta);
        ItemStack apples = new ItemStack(Material.GOLDEN_APPLE, 8);
        ItemStack[] layout = new ItemStack[9];
        layout[0] = sword;
        layout[4] = apples;

        String encoded = KitItemSerializer.serializeToBase64(layout);
        assertFalse(encoded.isBlank());
        ItemStack[] decoded = KitItemSerializer.deserializeFromBase64(encoded);
        assertEquals(9, decoded.length);
        assertNotNull(decoded[0]);
        assertEquals(Material.IRON_SWORD, decoded[0].getType());
        assertNotNull(decoded[4]);
        assertEquals(Material.GOLDEN_APPLE, decoded[4].getType());
        assertEquals(8, decoded[4].getAmount());

        // 2. 启用 kit 模块 -> 自动迁移 SQLite 建表
        assertTrue(plugin.enableModuleAndSave(ModuleIds.KIT));
        KitModule mod = (KitModule) plugin.moduleManager().getModule(ModuleIds.KIT).orElseThrow();
        assertTrue(plugin.ylib().getCommandManager().isRegistered("kit"));

        KitRepository repo = mod.repository();
        long t0 = 1_700_000_000_000L;
        KitDefinition starter = new KitDefinition("starter", "<green>新手礼包", null, 60L, 2, true, false, encoded, t0);
        repo.saveKit(starter);
        mod.reloadKitCacheAsync().get();

        Optional<KitDefinition> loaded = repo.findKit("STARTER");
        assertTrue(loaded.isPresent());
        assertEquals(60L, loaded.get().cooldownSeconds());
        assertEquals(2, loaded.get().maxClaims());
        assertTrue(loaded.get().firstJoin());

        // 3. 原子冷却与最大领取次数测试
        UUID playerUuid = UUID.randomUUID();
        var claim1 = repo.tryClaimAtomic(playerUuid, starter, t0);
        assertEquals(KitRepository.ClaimStatus.SUCCESS, claim1.status());
        assertEquals(1, claim1.claimCount());

        // 冷却未结束 -> 拒绝并返回准确剩余秒数
        var duringCd = repo.tryClaimAtomic(playerUuid, starter, t0 + 25_000L);
        assertEquals(KitRepository.ClaimStatus.ON_COOLDOWN, duringCd.status());
        assertEquals(35L, duringCd.remainingCooldownSeconds());

        // 冷却结束后第二次领取成功
        var claim2 = repo.tryClaimAtomic(playerUuid, starter, t0 + 61_000L);
        assertEquals(KitRepository.ClaimStatus.SUCCESS, claim2.status());
        assertEquals(2, claim2.claimCount());

        // 达到最大领取次数上限 -> 即使冷却结束也必须拒绝
        var claim3 = repo.tryClaimAtomic(playerUuid, starter, t0 + 500_000L);
        assertEquals(KitRepository.ClaimStatus.MAX_CLAIMS_REACHED, claim3.status());
        assertEquals(2, claim3.claimCount());
        assertEquals(2, claim3.maxClaims());

        // 4. 首次入服跨服去重测试（同一玩家多次触发仅成功一次）
        UUID newbieUuid = UUID.randomUUID();
        assertTrue(repo.tryClaimFirstJoinAtomic(newbieUuid, "starter", t0));
        assertFalse(repo.tryClaimFirstJoinAtomic(newbieUuid, "starter", t0 + 5_000L));

        // 5. 多玩家并发 /kit preview 独立 Holder 测试（杜绝旧版单例串数据）
        PlayerMock p1 = server.addPlayer("KitViewer1");
        PlayerMock p2 = server.addPlayer("KitViewer2");
        p1.setOp(true);
        p2.setOp(true);
        assertTrue(p1.performCommand("kit preview starter"));
        assertTrue(p2.performCommand("kit look starter"));

        Inventory inv1 = p1.getOpenInventory().getTopInventory();
        Inventory inv2 = p2.getOpenInventory().getTopInventory();
        assertTrue(inv1.getHolder() instanceof KitGuiHolders.KitPreviewHolder);
        assertTrue(inv2.getHolder() instanceof KitGuiHolders.KitPreviewHolder);
        assertNotSame(inv1.getHolder(), inv2.getHolder(), "Each preview session must use a dedicated InventoryHolder");
        assertNotSame(inv1, inv2);

        // 预览 GUI 点击拦截校验（只读）
        InventoryClickEvent click = new InventoryClickEvent(
                p1.getOpenInventory(), InventoryType.SlotType.CONTAINER, 0, ClickType.LEFT, InventoryAction.PICKUP_ALL);
        Bukkit.getPluginManager().callEvent(click);
        assertTrue(click.isCancelled(), "Kit preview GUI must be strictly read-only");

        // 6. 管理员关闭编辑 GUI 保存写库校验
        assertTrue(p1.performCommand("kit edit starter"));
        Inventory editorInv = p1.getOpenInventory().getTopInventory();
        assertTrue(editorInv.getHolder() instanceof KitGuiHolders.KitEditorHolder);
        editorInv.setItem(2, new ItemStack(Material.EMERALD, 12));
        while (p1.nextComponentMessage() != null) {
            // drain
        }
        p1.closeInventory();
        KitDefinition afterEdit = repo.findKit("starter").orElseThrow();
        ItemStack[] editedItems = KitItemSerializer.deserializeFromBase64(afterEdit.itemsBlob());
        assertEquals(Material.EMERALD, editedItems[2].getType());
        assertEquals(12, editedItems[2].getAmount());

        // 6b. MiniMessage displayName (<green>新手礼包) 在保存、列表、发放提示中均正常渲染且不泄露 <green> 字面量
        Component savedComp = p1.nextComponentMessage();
        assertNotNull(savedComp, "Expected kit saved confirmation");
        String savedPlain = PlainTextComponentSerializer.plainText().serialize(savedComp);
        assertTrue(savedPlain.contains("新手礼包") && !savedPlain.contains("<green>"),
                "Kit saved message must render MiniMessage displayName without leaking tags: " + savedPlain);

        while (p2.nextComponentMessage() != null) {
            // drain
        }
        assertTrue(p2.performCommand("kit list"));
        boolean foundKitEntry = false;
        Component listComp;
        while ((listComp = p2.nextComponentMessage()) != null) {
            String plain = PlainTextComponentSerializer.plainText().serialize(listComp);
            assertFalse(plain.contains("<green>"), "/kit list must not leak <green> tag: " + plain);
            if (plain.contains("新手礼包")) {
                foundKitEntry = true;
            }
        }
        assertTrue(foundKitEntry, "/kit list should display rendered kit displayName 新手礼包");

        assertTrue(p2.performCommand("kit get starter"));
        Component claimedComp = p2.nextComponentMessage();
        assertNotNull(claimedComp);
        String claimedPlain = PlainTextComponentSerializer.plainText().serialize(claimedComp);
        assertTrue(claimedPlain.contains("新手礼包") && !claimedPlain.contains("<green>"),
                "/kit get must render MiniMessage displayName without leaking tags: " + claimedPlain);

        // 7. 再次停用与启用（验证迁移幂等不报错）
        assertTrue(plugin.disableModuleAndSave(ModuleIds.KIT));
        assertTrue(plugin.enableModuleAndSave(ModuleIds.KIT));
    }

    @Test
    void kitAutoEquipArmorOffhandConflictPoliciesAndRejectSlotCounting() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.KIT));
        KitModule mod = (KitModule) plugin.moduleManager().getModule(ModuleIds.KIT).orElseThrow();

        ItemStack[] armorSet = new ItemStack[9];
        armorSet[0] = new ItemStack(Material.IRON_HELMET, 1);
        armorSet[1] = new ItemStack(Material.IRON_CHESTPLATE, 1);
        armorSet[2] = new ItemStack(Material.IRON_LEGGINGS, 1);
        armorSet[3] = new ItemStack(Material.IRON_BOOTS, 1);
        armorSet[4] = new ItemStack(Material.SHIELD, 1);
        armorSet[5] = new ItemStack(Material.IRON_SWORD, 1);
        armorSet[6] = new ItemStack(Material.GOLDEN_HELMET, 1); // 第二个头盔应进入背包而非覆盖同礼包第一顶
        String armorBlob = KitItemSerializer.serializeToBase64(armorSet);

        mod.repository().saveKit(new KitDefinition(
                "knight", "骑士套", null, 0L, 0, false, false, armorBlob, System.currentTimeMillis()
        ));
        mod.reloadKitCacheAsync().get();

        PlayerMock admin = server.addPlayer("EquipAdmin");
        admin.setOp(true);

        // 1. /kit setautoequip knight true 持久化到数据库并同步缓存
        assertTrue(admin.performCommand("kit setautoequip knight true"));
        assertTrue(mod.getCachedKit("knight").orElseThrow().autoEquip());
        assertTrue(mod.repository().findKit("knight").orElseThrow().autoEquip());

        // 2. 空槽自动穿戴四件盔甲；默认 include-offhand=false 盾牌入包；第二个头盔与武器入包
        PlayerMock newbie = server.addPlayer("EquipNewbie");
        newbie.setOp(true);
        assertTrue(newbie.performCommand("kit get knight"));
        assertEquals(Material.IRON_HELMET, newbie.getInventory().getHelmet().getType());
        assertEquals(Material.IRON_CHESTPLATE, newbie.getInventory().getChestplate().getType());
        assertEquals(Material.IRON_LEGGINGS, newbie.getInventory().getLeggings().getType());
        assertEquals(Material.IRON_BOOTS, newbie.getInventory().getBoots().getType());
        assertTrue(newbie.getInventory().getItemInOffHand().getType().isAir(), "Default include-offhand=false must keep shield in storage");
        assertTrue(newbie.getInventory().contains(Material.SHIELD));
        assertTrue(newbie.getInventory().contains(Material.IRON_SWORD));
        assertTrue(newbie.getInventory().contains(Material.GOLDEN_HELMET));

        // 3. EMPTY_ONLY 冲突策略：玩家已穿戴钻石头盔时绝不顶掉，礼包装备进背包
        PlayerMock veteran = server.addPlayer("EquipVeteran");
        veteran.setOp(true);
        veteran.getInventory().setHelmet(new ItemStack(Material.DIAMOND_HELMET, 1));
        assertTrue(admin.performCommand("kit give EquipVeteran knight"));
        assertEquals(Material.DIAMOND_HELMET, veteran.getInventory().getHelmet().getType(), "EMPTY_ONLY must preserve existing equipped helmet");
        assertEquals(Material.IRON_CHESTPLATE, veteran.getInventory().getChestplate().getType());
        assertTrue(veteran.getInventory().contains(Material.IRON_HELMET));

        // 4. REPLACE 冲突策略 + include-offhand=true：顶替原头盔并将旧头盔退回背包，同时自动装备盾牌至副手
        mod.moduleConfig().set("auto-equip.conflict-policy", "REPLACE");
        mod.moduleConfig().set("auto-equip.include-offhand", true);
        PlayerMock replacer = server.addPlayer("EquipReplacer");
        replacer.setOp(true);
        replacer.getInventory().setHelmet(new ItemStack(Material.NETHERITE_HELMET, 1));
        assertTrue(replacer.performCommand("kit get knight"));
        assertEquals(Material.IRON_HELMET, replacer.getInventory().getHelmet().getType(), "REPLACE must equip kit helmet");
        assertTrue(replacer.getInventory().contains(Material.NETHERITE_HELMET), "Replaced helmet must be safely returned to inventory");
        assertEquals(Material.SHIELD, replacer.getInventory().getItemInOffHand().getType(), "include-offhand=true must equip shield");

        // 5. REJECT 满包预检扣除可直接穿入空槽的装备，且全局 default-enabled=true 对未单独标记的礼包生效
        mod.moduleConfig().set("inventory-full-policy", "REJECT");
        mod.moduleConfig().set("auto-equip.default-enabled", true);
        ItemStack[] pureArmor = new ItemStack[]{
                new ItemStack(Material.TURTLE_HELMET, 1),
                new ItemStack(Material.ELYTRA, 1)
        };
        mod.repository().saveKit(new KitDefinition(
                "glider", "滑翔套", null, 0L, 0, false, false, KitItemSerializer.serializeToBase64(pureArmor), System.currentTimeMillis()
        ));
        mod.reloadKitCacheAsync().get();

        PlayerMock fullBag = server.addPlayer("FullBagFlyer");
        fullBag.setOp(true);
        for (int slot = 0; slot < 36; slot++) {
            fullBag.getInventory().setItem(slot, new ItemStack(Material.COBBLESTONE, 64));
        }
        assertTrue(fullBag.performCommand("kit get glider"));
        assertEquals(Material.TURTLE_HELMET, fullBag.getInventory().getHelmet().getType(),
                "REJECT check should allow pure armor kit when target armor slots are empty");
        assertEquals(Material.ELYTRA, fullBag.getInventory().getChestplate().getType());
    }

    @Test
    void kitSweetMailOverflowHookDeliveryFallbackAndReflectionContract() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.KIT));
        KitModule mod = (KitModule) plugin.moduleManager().getModule(ModuleIds.KIT).orElseThrow();

        ItemStack[] bundle = new ItemStack[9];
        bundle[0] = new ItemStack(Material.IRON_SWORD, 1);
        bundle[1] = new ItemStack(Material.IRON_PICKAXE, 1);
        bundle[2] = new ItemStack(Material.IRON_AXE, 1);
        bundle[3] = new ItemStack(Material.IRON_SHOVEL, 1);
        bundle[4] = new ItemStack(Material.IRON_HOE, 1);
        String blob = KitItemSerializer.serializeToBase64(bundle);

        mod.repository().saveKit(new KitDefinition(
                "supply", "<green>新手补给", null, 0L, 0, false, false, blob, System.currentTimeMillis()
        ));
        mod.reloadKitCacheAsync().get();

        AtomicBoolean shouldSucceed = new AtomicBoolean(true);
        AtomicInteger mailCalls = new AtomicInteger(0);
        AtomicReference<String> capturedSender = new AtomicReference<>();
        AtomicReference<String> capturedTitle = new AtomicReference<>();
        AtomicReference<String> capturedIcon = new AtomicReference<>();
        AtomicReference<List<String>> capturedPages = new AtomicReference<>();
        AtomicReference<List<ItemStack>> capturedItems = new AtomicReference<>();
        AtomicLong capturedExpire = new AtomicLong(0L);

        mod.sweetMailHook().setOverrideBackend((receiver, sender, title, icon, pages, items, expireAt) -> {
            mailCalls.incrementAndGet();
            capturedSender.set(sender);
            capturedTitle.set(title);
            capturedIcon.set(icon);
            capturedPages.set(pages);
            capturedItems.set(items);
            capturedExpire.set(expireAt);
            return shouldSucceed.get();
        });

        // 1. 启用 SweetMail 钩子（即使配置了 inventory-full-policy=REJECT 也不拒领，溢出 4 组进邮箱并发送正确提示）
        mod.moduleConfig().set("inventory-full-policy", "REJECT");
        mod.moduleConfig().set("hooks.sweetmail.enabled", true);
        mod.moduleConfig().set("hooks.sweetmail.sender", "系统");

        PlayerMock fullPlayer = server.addPlayer("MailOverflowPlayer");
        fullPlayer.setOp(true);
        // 仅留 1 个普通空位（同时填满 MockBukkit 的盔甲/副手槽以贴近真实 Paper addItem 仅写入 0..35 槽的行为）
        fillPlayerBagExcept(fullPlayer, 1, Material.STONE);
        while (fullPlayer.nextComponentMessage() != null) {
            // drain
        }

        assertTrue(fullPlayer.performCommand("kit get supply"));
        assertEquals(1, mailCalls.get(), "Overflow items must be bundled into a single SweetMail mail");
        assertEquals("系统", capturedSender.get());
        assertEquals("【礼包补发】新手补给", capturedTitle.get());
        assertEquals("CHEST", capturedIcon.get());
        assertTrue(capturedExpire.get() > System.currentTimeMillis());
        assertEquals(4, capturedItems.get().size());
        assertTrue(capturedPages.get().stream().anyMatch(p -> p.contains("4") && p.contains("系统")));
        assertTrue(fullPlayer.getInventory().contains(Material.IRON_SWORD), "First item should enter the remaining inventory slot");
        assertTrue(fullPlayer.getWorld().getEntitiesByClass(org.bukkit.entity.Item.class).isEmpty(),
                "Successfully mailed overflow items must not drop on the ground");

        List<String> msgs = new ArrayList<>();
        Component c;
        while ((c = fullPlayer.nextComponentMessage()) != null) {
            msgs.add(PlainTextComponentSerializer.plainText().serialize(c));
        }
        assertTrue(msgs.stream().anyMatch(m -> m.contains("背包空间不足，剩余 4 组礼包物品已由系统寄送至你的邮箱，请输入 /mail 或前往邮局查收！")),
                "Expected SweetMail overflow prompt with sender '系统', got: " + msgs);

        // 2. 自定义发件人（例如 "温妮"）+ /kit give 同样生效
        mod.moduleConfig().set("hooks.sweetmail.sender", "温妮");
        PlayerMock admin = server.addPlayer("MailKitAdmin");
        admin.setOp(true);
        PlayerMock giveTarget = server.addPlayer("MailGiveTarget");
        fillPlayerBagExcept(giveTarget, 0, Material.DIRT);
        while (giveTarget.nextComponentMessage() != null) {
            // drain
        }
        assertTrue(admin.performCommand("kit give MailGiveTarget supply"));
        assertEquals(2, mailCalls.get());
        assertEquals("温妮", capturedSender.get());
        assertEquals(5, capturedItems.get().size());
        List<String> giveMsgs = new ArrayList<>();
        while ((c = giveTarget.nextComponentMessage()) != null) {
            giveMsgs.add(PlainTextComponentSerializer.plainText().serialize(c));
        }
        assertTrue(giveMsgs.stream().anyMatch(m -> m.contains("剩余 5 组礼包物品已由温妮寄送至你的邮箱")),
                "Expected custom sender '温妮' in /kit give overflow prompt, got: " + giveMsgs);

        // 3. SweetMail 发送失败时自动回退掉落脚下防丢物，并提示 claimed-dropped 而非 overflow-mailed
        shouldSucceed.set(false);
        PlayerMock fallbackPlayer = server.addPlayer("MailFallbackPlayer");
        fallbackPlayer.setOp(true);
        fillPlayerBagExcept(fallbackPlayer, 0, Material.COBBLESTONE);
        while (fallbackPlayer.nextComponentMessage() != null) {
            // drain
        }
        int groundItemsBefore = fallbackPlayer.getWorld().getEntitiesByClass(org.bukkit.entity.Item.class).size();
        assertTrue(fallbackPlayer.performCommand("kit get supply"));
        int groundItemsAfter = fallbackPlayer.getWorld().getEntitiesByClass(org.bukkit.entity.Item.class).size();
        assertEquals(groundItemsBefore + 5, groundItemsAfter, "Failed SweetMail delivery must safely fall back to ground drops");
        List<String> fallbackMsgs = new ArrayList<>();
        while ((c = fallbackPlayer.nextComponentMessage()) != null) {
            fallbackMsgs.add(PlainTextComponentSerializer.plainText().serialize(c));
        }
        assertTrue(fallbackMsgs.stream().anyMatch(m -> m.contains("掉落至脚下")),
                "Fallback should emit claimed-dropped message, got: " + fallbackMsgs);
        assertTrue(fallbackMsgs.stream().noneMatch(m -> m.contains("寄送至你的邮箱")));

        // 4. 关闭钩子 hooks.sweetmail.enabled=false -> 不再调用 SweetMail，且恢复 REJECT 拒领
        shouldSucceed.set(true);
        mod.moduleConfig().set("hooks.sweetmail.enabled", false);
        int callsBeforeDisabled = mailCalls.get();
        while (fallbackPlayer.nextComponentMessage() != null) {
            // drain
        }
        assertTrue(fallbackPlayer.performCommand("kit get supply"));
        assertEquals(callsBeforeDisabled, mailCalls.get(), "Disabled SweetMail hook must not be invoked");

        // 5. 若仓库存在真实 SweetMail JAR，直接校验 100% 反射签名契约
        File sweetMailJar = new File("../../生存一区/plugins/SweetMail-1.1.12-plugin.jar");
        if (sweetMailJar.isFile()) {
            try (URLClassLoader cl = new URLClassLoader(new URL[]{sweetMailJar.toURI().toURL()}, getClass().getClassLoader())) {
                List<String> errors = SweetMailKitHook.verifyReflectionContract(cl);
                assertTrue(errors.isEmpty(), "SweetMail reflection contract mismatches: " + errors);
            }
        }
    }

    private static void fillPlayerBagExcept(PlayerMock player, int freeStorageSlots, Material filler) {
        int fillCount = Math.max(0, 36 - freeStorageSlots);
        for (int slot = 0; slot < fillCount; slot++) {
            player.getInventory().setItem(slot, new ItemStack(filler, 64));
        }
        player.getInventory().setHelmet(new ItemStack(Material.IRON_HELMET, 1));
        player.getInventory().setChestplate(new ItemStack(Material.IRON_CHESTPLATE, 1));
        player.getInventory().setLeggings(new ItemStack(Material.IRON_LEGGINGS, 1));
        player.getInventory().setBoots(new ItemStack(Material.IRON_BOOTS, 1));
        player.getInventory().setItemInOffHand(new ItemStack(Material.SHIELD, 1));
    }

    // ==================== 6. AFK 模块测试 ====================

    @Test
    void afkTrackerTimeoutsProtectionsPlaceholdersAndCrossServerSync() {
        // 1. 纯状态机超时与踢出判定测试
        AtomicLong clock = new AtomicLong(1_000_000L);
        AfkStateTracker tracker = new AfkStateTracker(clock::get);
        UUID u1 = UUID.randomUUID();
        tracker.recordJoin(u1);

        clock.addAndGet(299_000L);
        assertTrue(tracker.evaluateTimeouts(300L, true, 900L).toEnterAfk().isEmpty());

        clock.addAndGet(2_000L); // 累计 301s
        var scan1 = tracker.evaluateTimeouts(300L, true, 900L);
        assertEquals(List.of(u1), scan1.toEnterAfk());
        assertTrue(scan1.toKick().isEmpty());

        assertTrue(tracker.enterLocalAfk(u1, "survival-1", null));
        assertTrue(tracker.isLocalAfk(u1));

        // 已 AFK 不重复触发 toEnterAfk；到达 900s 触发 toKick
        clock.addAndGet(600_000L); // 累计 901s
        var scan2 = tracker.evaluateTimeouts(300L, true, 900L);
        assertTrue(scan2.toEnterAfk().isEmpty());
        assertEquals(List.of(u1), scan2.toKick());

        // 活动刷新立即退出 AFK
        assertTrue(tracker.touchActivity(u1));
        assertFalse(tracker.isLocalAfk(u1));

        // 2. 完整模块命令、保护、移动解除、PAPI 与跨服同步测试
        assertTrue(plugin.enableModuleAndSave(ModuleIds.AFK));
        AfkModule mod = (AfkModule) plugin.moduleManager().getModule(ModuleIds.AFK).orElseThrow();

        World world = server.addSimpleWorld("afk_world");
        PlayerMock player = server.addPlayer("Sleeper");
        player.setOp(true);
        player.teleport(new Location(world, 10.5, 64.0, 10.5));

        assertEquals("false", plugin.placeholders().resolve(player, "afk"));
        assertEquals("", plugin.placeholders().resolve(player, "afk_tag"));

        // /afk 附带多词原因
        assertTrue(player.performCommand("afk 出去吃晚饭 马上回来"));
        assertTrue(mod.isAfk(player.getUniqueId()));
        assertFalse(player.isCollidable(), "AFK prevent-push should disable collidable");
        assertEquals("true", plugin.placeholders().resolve(player, "afk"));
        assertEquals("[AFK]", plugin.placeholders().resolve(player, "afk_tag"));
        assertEquals("出去吃晚饭 马上回来", mod.tracker().getAfkRecord(player.getUniqueId()).orElseThrow().reason());

        // 挂机防伤害保护
        EntityDamageEvent damage = new EntityDamageEvent(player, EntityDamageEvent.DamageCause.ENTITY_ATTACK, 5.0);
        Bukkit.getPluginManager().callEvent(damage);
        assertTrue(damage.isCancelled(), "AFK player should be protected from damage");

        // 移动到相邻方块自动解除挂机并恢复碰撞
        Location from = new Location(world, 10.5, 64.0, 10.5);
        Location to = new Location(world, 11.5, 64.0, 10.5);
        Bukkit.getPluginManager().callEvent(new PlayerMoveEvent(player, from, to));
        assertFalse(mod.isAfk(player.getUniqueId()));
        assertTrue(player.isCollidable());
        assertEquals("false", plugin.placeholders().resolve(player, "afk"));
        assertEquals("", plugin.placeholders().resolve(player, "afk_tag"));

        // 跨服同步远端 AFK 状态 -> PAPI 可识别远端挂机玩家
        UUID remoteUuid = UUID.randomUUID();
        OfflinePlayer remoteOffline = Bukkit.getOfflinePlayer(remoteUuid);
        CrossServerMessage remoteAfk = CrossServerMessage.builder("survival-2", ModuleIds.AFK, AfkModule.ACTION_AFK_STATE)
                .put("uuid", remoteUuid)
                .put("name", "RemoteSleeper")
                .put("server", "survival-2")
                .put("afk", true)
                .put("reason", "away")
                .put("broadcast", false)
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.AFK), "survival-2", remoteAfk.toJson());
        assertEquals("true", plugin.placeholders().resolve(remoteOffline, "afk"));
        assertEquals("[AFK]", plugin.placeholders().resolve(remoteOffline, "afk_tag"));

        // 停用模块后 PAPI 清理归 null
        assertTrue(plugin.disableModuleAndSave(ModuleIds.AFK));
        assertNull(plugin.placeholders().resolve(player, "afk"));
        assertNull(plugin.placeholders().resolve(player, "afk_tag"));
    }

    // ==================== 7. 审计回归测试（停用清理 / 音效键 / near 退役兜底） ====================

    @Test
    void shulkerSoundKeysSupportModernDottedAndLegacyEnumNames() {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.WORKBENCH));
        WorkbenchModule mod = (WorkbenchModule) plugin.moduleManager().getModule(ModuleIds.WORKBENCH).orElseThrow();
        assertEquals("block.shulker_box.open", mod.moduleConfig().getString("shulker.open-sound"));
        assertEquals("block.shulker_box.close", mod.moduleConfig().getString("shulker.close-sound"));

        Key openKey = ShulkerBoxManager.resolveSoundKey("block.shulker_box.open");
        Key closeKey = ShulkerBoxManager.resolveSoundKey("block.shulker_box.close");
        assertEquals(Key.key("minecraft", "block.shulker_box.open"), openKey);
        assertEquals(Key.key("minecraft", "block.shulker_box.close"), closeKey);

        // 旧枚举名格式回退解析应与点分键解析为同一 Sound
        org.bukkit.Sound dotted = ShulkerBoxManager.resolveBukkitSound("block.shulker_box.open");
        org.bukkit.Sound legacy = ShulkerBoxManager.resolveBukkitSound("BLOCK_SHULKER_BOX_OPEN");
        assertNotNull(dotted, "Modern dotted key block.shulker_box.open should resolve from Registry.SOUNDS");
        assertEquals(dotted, legacy, "Legacy enum style BLOCK_SHULKER_BOX_OPEN should fallback cleanly to block.shulker_box.open");
    }

    @Test
    void nearCompletesGracefullyWhenOtherPlayerRetires() {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.PLAYER_UTILITY));

        World world = server.addSimpleWorld("near_world");
        PlayerMock scanner = server.addPlayer("Scanner");
        scanner.setOp(true);
        scanner.teleport(new Location(world, 0.5, 64.0, 0.5));

        PlayerMock nearBuddy = server.addPlayer("NearBuddy");
        nearBuddy.teleport(new Location(world, 10.5, 64.0, 0.5));

        PlayerMock retiredBuddy = server.addPlayer("RetiredBuddy");
        retiredBuddy.teleport(new Location(world, 5.5, 64.0, 0.5));
        // 模拟 Folia 下目标实体在调度瞬间已退役，导致实体任务立即被取消
        scheduler.retireEntity(retiredBuddy);

        scanner.nextComponentMessage();
        assertTrue(scanner.performCommand("near 100"));

        Component lastMsg = null;
        Component msg;
        while ((msg = scanner.nextComponentMessage()) != null) {
            lastMsg = msg;
        }
        assertNotNull(lastMsg, "/near must complete and respond even when another player retires mid-dispatch");
        String plain = PlainTextComponentSerializer.plainText().serialize(lastMsg);
        assertTrue(plain.contains("NearBuddy"), "Result should contain active nearby player: " + plain);
        assertFalse(plain.contains("RetiredBuddy"), "Retired player should be skipped gracefully: " + plain);
    }

    @Test
    void disableCleanupTasksSurviveModuleContextCancellation() {
        // 使用 manual 调度器精确复现真实 Paper/Folia 下“onModuleDisable 提交任务 -> ModuleContext#cleanup 立刻取消上下文任务”的时序
        MockBukkit.unmock();
        server = MockBukkit.mock();
        TestScheduler manualScheduler = TestScheduler.manual();
        fakeBus = new InMemoryBus("survival-1");
        YEssPlugin.setTestOverrides(new YEssPlugin.TestOverrides(manualScheduler, null, fakeBus, null));
        plugin = MockBukkit.load(YEssPlugin.class);
        manualScheduler.runPending();

        assertTrue(plugin.enableModuleAndSave(ModuleIds.WORKBENCH));
        assertTrue(plugin.enableModuleAndSave(ModuleIds.AFK));
        manualScheduler.runPending();

        WorkbenchModule wb = (WorkbenchModule) plugin.moduleManager().getModule(ModuleIds.WORKBENCH).orElseThrow();
        AfkModule afk = (AfkModule) plugin.moduleManager().getModule(ModuleIds.AFK).orElseThrow();
        ShulkerBoxManager shulkerMgr = wb.shulkerBoxManager();
        assertNotNull(shulkerMgr);

        PlayerMock player = server.addPlayer("DisableTester");
        player.setOp(true);
        manualScheduler.runPending();

        // 1. 打开手持潜影盒并放入绿宝石
        player.getInventory().setHeldItemSlot(0);
        player.getInventory().setItem(0, new ItemStack(Material.SHULKER_BOX, 1));
        assertTrue(shulkerMgr.openShulkerFromMainHand(player));
        player.getOpenInventory().getTopInventory().setItem(0, new ItemStack(Material.EMERALD, 7));

        // 2. 进入 AFK（防推动将 collidable 设为 false）
        assertTrue(player.performCommand("afk"));
        manualScheduler.runPending();
        assertTrue(afk.isAfk(player.getUniqueId()));
        assertFalse(player.isCollidable());

        // 3. 停用模块（此时 ModuleManager 会立刻对 ModuleContext 执行 cleanup 取消全部上下文内任务）
        assertTrue(plugin.disableModuleAndSave(ModuleIds.WORKBENCH));
        assertTrue(plugin.disableModuleAndSave(ModuleIds.AFK));

        // 4. 推进挂起任务：验证通过 scheduler() 提交的停用清理任务未被 ModuleContext#cleanup 取消
        manualScheduler.runPending();

        assertFalse(shulkerMgr.hasActiveSession(player.getUniqueId()), "Shulker session should be flushed after disable");
        ItemStack afterShulker = player.getInventory().getItem(0);
        assertNotNull(afterShulker);
        BlockStateMeta meta = (BlockStateMeta) afterShulker.getItemMeta();
        ShulkerBox box = (ShulkerBox) meta.getBlockState();
        ItemStack savedEmerald = box.getInventory().getItem(0);
        assertNotNull(savedEmerald, "Emerald inside shulker must be persisted on disable cleanup");
        assertEquals(Material.EMERALD, savedEmerald.getType());
        assertEquals(7, savedEmerald.getAmount());

        assertTrue(player.isCollidable(), "AFK disable cleanup must restore player collidable=true");
    }

    @Test
    void emptyMessagesSilenceKitFirstJoinAfkBroadcastAndSuicideBroadcastWithoutFallback() throws Exception {
        // 1. Kit 模块：将 modules/kit.yml 的 messages.first-join-granted 设为 "" 后重载，首次入服照常发物品但不发任何消息/前缀
        assertTrue(plugin.enableModuleAndSave(ModuleIds.KIT));
        KitModule kitMod = (KitModule) plugin.moduleManager().getModule(ModuleIds.KIT).orElseThrow();

        ItemStack[] starterItems = new ItemStack[9];
        starterItems[0] = new ItemStack(Material.IRON_SWORD, 1);
        starterItems[1] = new ItemStack(Material.BREAD, 5);
        String blob = KitItemSerializer.serializeToBase64(starterItems);
        kitMod.repository().saveKit(new KitDefinition(
                "starter", "新手礼包", null, 0L, 1, true, false, blob, System.currentTimeMillis()
        ));
        kitMod.reloadKitCacheAsync().get();

        // 直接写回磁盘 modules/kit.yml 并热重载，验证不会回退 JAR 内置默认文案
        kitMod.moduleConfig().set("messages.first-join-granted", "");
        kitMod.moduleConfig().set("messages.claimed", "   ");
        kitMod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.KIT));
        assertEquals("", kitMod.moduleConfig().getString("messages.first-join-granted"),
                "Explicit empty string in modules/kit.yml must not fall back to JAR default");

        PlayerMock newbie = server.addPlayer("SilentNewbie");
        while (newbie.nextComponentMessage() != null) {
            // drain any pre-existing messages
        }
        // 推进 25 tick 触发 first-join.delay-ticks (默认 20 tick)
        scheduler.tick(25);

        assertTrue(newbie.getInventory().contains(Material.IRON_SWORD), "First-join kit sword should be delivered");
        assertTrue(newbie.getInventory().contains(Material.BREAD), "First-join kit bread should be delivered");
        assertNull(newbie.nextComponentMessage(),
                "Silenced messages.first-join-granted must send neither [YEss] prefix nor default text");

        // 2. 手动领取另一个礼包时 messages.claimed 为纯空白也完全静音
        kitMod.repository().saveKit(new KitDefinition(
                "daily", "每日补给", null, 0L, 0, false, false, blob, System.currentTimeMillis()
        ));
        kitMod.reloadKitCacheAsync().get();
        newbie.setOp(true);
        assertTrue(newbie.performCommand("kit get daily"));
        assertNull(newbie.nextComponentMessage(),
                "Whitespace messages.claimed must send zero chat lines");

        // 3. AFK 广播与 Suicide 广播置空时均不得绕过静默逻辑发送空行或 [YEss] 前缀
        assertTrue(plugin.enableModuleAndSave(ModuleIds.AFK));
        AfkModule afkMod = (AfkModule) plugin.moduleManager().getModule(ModuleIds.AFK).orElseThrow();
        afkMod.moduleConfig().set("messages.afk-enter-broadcast", "");
        afkMod.moduleConfig().set("messages.afk-leave-broadcast", "   ");
        afkMod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.AFK));

        PlayerMock bystander = server.addPlayer("SilentBystander");
        while (bystander.nextComponentMessage() != null) {
            // drain
        }
        assertTrue(newbie.performCommand("afk"));
        assertTrue(afkMod.isAfk(newbie.getUniqueId()));
        assertNull(bystander.nextComponentMessage(), "Silenced afk-enter-broadcast must not broadcast empty lines");

        assertTrue(plugin.enableModuleAndSave(ModuleIds.PLAYER_UTILITY));
        PlayerUtilityModule utilMod = (PlayerUtilityModule) plugin.moduleManager().getModule(ModuleIds.PLAYER_UTILITY).orElseThrow();
        utilMod.moduleConfig().set("suicide.broadcast", true);
        utilMod.moduleConfig().set("messages.suicide-self", "");
        utilMod.moduleConfig().set("messages.suicide-broadcast", "");
        utilMod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.PLAYER_UTILITY));

        assertTrue(newbie.performCommand("suicide"));
        assertNull(newbie.nextComponentMessage(), "Silenced suicide-self/broadcast must not send prefix");
        assertNull(bystander.nextComponentMessage(), "Silenced suicide-broadcast must not send [YEss] prefix to others");
    }

    // ==================== 内存跨服总线 Mock ====================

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
