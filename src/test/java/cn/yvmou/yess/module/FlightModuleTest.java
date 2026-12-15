package cn.yvmou.yess.module;

import cn.yvmou.ylib.messaging.BusMessage;
import cn.yvmou.ylib.messaging.BusSubscription;
import cn.yvmou.ylib.messaging.CrossServerBus;
import cn.yvmou.ylib.messaging.CrossServerMode;
import cn.yvmou.ylib.scheduler.TestScheduler;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.ModuleIds;
import cn.yvmou.yess.core.PlayerProfile;
import cn.yvmou.yess.core.ServerLocation;
import cn.yvmou.yess.module.flight.DominionFlightHook;
import cn.yvmou.yess.module.flight.FlightConfig;
import cn.yvmou.yess.module.flight.FlightEngine;
import cn.yvmou.yess.module.flight.FlightModule;
import cn.yvmou.yess.module.flight.FlightRecord;
import cn.yvmou.yess.module.flight.FlightRepository;
import cn.yvmou.yess.module.world.WorldModule;
import cn.yvmou.yess.sync.CrossServerMessage;
import cn.yvmou.yess.sync.CrossServerService;
import cn.yvmou.yess.sync.TeleportOptions;
import net.kyori.adventure.bossbar.BossBar;
import net.milkbowl.vault.economy.Economy;
import net.milkbowl.vault.economy.EconomyResponse;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.EntityType;
import org.bukkit.entity.Zombie;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.potion.PotionEffectType;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockito.Mockito;

import java.io.File;
import java.net.URL;
import java.net.URLClassLoader;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;

class FlightModuleTest {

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

    // ==================== 1. 引擎纯逻辑 + SQLite 迁移与 CRUD ====================

    @Test
    void engineDualPoolConsumeLogicalResetDayPassiveRegenAndSqliteCrud() throws Exception {
        // 容量与时长解析
        assertEquals(300.0, FlightConfig.parseCapacity("300").orElseThrow(), 1e-6);
        assertEquals(300.0, FlightConfig.parseCapacity("5m").orElseThrow(), 1e-6);
        assertEquals(7200.0, FlightConfig.parseCapacity("2h").orElseThrow(), 1e-6);
        assertEquals(5400.0, FlightConfig.parseCapacity("1h30m").orElseThrow(), 1e-6);
        assertEquals(-1.0, FlightConfig.parseCapacity("infinite").orElseThrow(), 1e-6);
        assertEquals(-1.0, FlightConfig.parseCapacity(-1).orElseThrow(), 1e-6);

        // 双池消耗顺序：DAILY_FIRST vs EXTRA_FIRST
        var dailyFirst = FlightEngine.consume(50.0, 100.0, 70.0, FlightConfig.ConsumeOrder.DAILY_FIRST);
        assertEquals(0.0, dailyFirst.dailyAfter(), 1e-6);
        assertEquals(80.0, dailyFirst.extraAfter(), 1e-6);
        assertFalse(dailyFirst.depleted());

        var extraFirst = FlightEngine.consume(50.0, 100.0, 120.0, FlightConfig.ConsumeOrder.EXTRA_FIRST);
        assertEquals(30.0, extraFirst.dailyAfter(), 1e-6);
        assertEquals(0.0, extraFirst.extraAfter(), 1e-6);
        assertFalse(extraFirst.depleted());

        var depleted = FlightEngine.consume(10.0, 5.0, 20.0, FlightConfig.ConsumeOrder.DAILY_FIRST);
        assertEquals(0.0, depleted.dailyAfter(), 1e-6);
        assertEquals(0.0, depleted.extraAfter(), 1e-6);
        assertTrue(depleted.depleted());

        // 逻辑重置日边界测试（Asia/Shanghai 04:00）
        ZoneId shanghai = ZoneId.of("Asia/Shanghai");
        Instant beforeReset = Instant.parse("2026-12-07T19:59:00Z"); // 2026-12-08 03:59 +08:00
        Instant atReset = Instant.parse("2026-12-07T20:00:00Z");     // 2026-12-08 04:00 +08:00
        assertEquals("2026-12-07", FlightEngine.logicalResetDay(beforeReset, LocalTime.of(4, 0), shanghai));
        assertEquals("2026-12-08", FlightEngine.logicalResetDay(atReset, LocalTime.of(4, 0), shanghai));

        // 友好时长格式化
        assertEquals("29分45秒", FlightEngine.formatDuration(1785, false, "无限"));
        assertEquals("无限", FlightEngine.formatDuration(0, true, "无限"));
        assertEquals("1小时1分5秒", FlightEngine.formatDuration(3665, false, "无限"));

        // 落地自然恢复上限裁切
        assertEquals(295.0, FlightEngine.applyPassiveRegen(290.0, 300.0, 2.5, 2.0), 1e-6);
        assertEquals(300.0, FlightEngine.applyPassiveRegen(298.0, 300.0, 2.5, 2.0), 1e-6);

        // SQLite 建表迁移与 CRUD 往返校验
        assertTrue(plugin.enableModuleAndSave(ModuleIds.FLIGHT));
        FlightModule mod = flightModule();
        FlightRepository repo = mod.repository();

        UUID uid = UUID.randomUUID();
        FlightRecord created = new FlightRecord(uid, 240.5, 600.0, "2026-12-08", true, FlightConfig.DisplayMode.ACTION_BAR, 123L, 1_700_000_000_000L);
        repo.upsert(created);

        Optional<FlightRecord> loaded = repo.find(uid);
        assertTrue(loaded.isPresent());
        assertEquals(240.5, loaded.get().dailyEnergy(), 1e-6);
        assertEquals(600.0, loaded.get().extraEnergy(), 1e-6);
        assertEquals("2026-12-08", loaded.get().lastResetDay());
        assertTrue(loaded.get().flyEnabled());
        assertEquals(FlightConfig.DisplayMode.ACTION_BAR, loaded.get().barMode());
        assertEquals(123L, loaded.get().totalFlownSeconds());

        // 覆写更新与删除
        FlightRecord updated = new FlightRecord(uid, 300.0, 900.0, "2026-12-09", false, FlightConfig.DisplayMode.NONE, 200L, 1_700_000_050_000L);
        repo.upsert(updated);
        FlightRecord reloaded = repo.find(uid).orElseThrow();
        assertEquals(300.0, reloaded.dailyEnergy(), 1e-6);
        assertEquals(900.0, reloaded.extraEnergy(), 1e-6);
        assertFalse(reloaded.flyEnabled());
        assertEquals(FlightConfig.DisplayMode.NONE, reloaded.barMode());
        assertTrue(repo.delete(uid));
        assertTrue(repo.find(uid).isEmpty());
    }

    // ==================== 2. 权限组优先级、每日跨天重置与落地自然恢复 ====================

    @Test
    void groupPriorityDailyResetRolloverAndPassiveRegen() {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.FLIGHT));
        FlightModule mod = flightModule();
        World world = server.addSimpleWorld("world");

        // 设定固定时钟在 2026-12-08 03:59 (Asia/Shanghai)
        MutableClock testClock = new MutableClock(Instant.parse("2026-12-07T19:59:00Z"));
        mod.setClock(testClock);

        // 同时拥有 vip(priority=40) 与 mvp(priority=20) -> 数值最小 mvp 胜出（1h = 3600）
        PlayerMock player = server.addPlayer("VipFlyer");
        player.setOp(false);
        player.setGameMode(GameMode.SURVIVAL);
        player.teleport(new Location(world, 0.5, 64.0, 0.5));
        player.addAttachment(plugin, "yess.flight.group.vip", true);
        player.addAttachment(plugin, "yess.flight.group.mvp", true);

        FlightConfig.GroupProfile resolved = mod.config().resolveGroup(player);
        assertEquals("mvp", resolved.id());
        assertEquals(3600.0, resolved.dailyCapacity(), 1e-6);

        // 拥有 infinite 组或 yess.flight.infinite -> 判定为无限飞行
        PlayerMock infPlayer = server.addPlayer("InfFlyer");
        infPlayer.setOp(false);
        infPlayer.addAttachment(plugin, FlightModule.PERM_INFINITE, true);
        assertTrue(mod.config().isInfiniteFor(infPlayer, mod.config().resolveGroup(infPlayer)));

        // 普通玩家先消耗部分每日池并给予 200 点额外池
        PlayerMock normal = server.addPlayer("DailyTester");
        normal.setOp(false);
        normal.setGameMode(GameMode.SURVIVAL);
        normal.teleport(new Location(world, 5.5, 64.0, 5.5));
        assertTrue(normal.performCommand("flight"));
        assertTrue(normal.getAllowFlight());
        normal.setFlying(true);

        // 模拟飞行 10 秒 -> 基础池 300 -> 290
        mod.tickPlayerOnEntityThread(normal, 10.0);
        assertEquals(290.0, mod.getCachedRecord(normal.getUniqueId()).orElseThrow().dailyEnergy(), 1e-6);

        // 管理员给予 200 extra
        PlayerMock admin = server.addPlayer("AdminOne");
        admin.setOp(true);
        assertTrue(admin.performCommand("flight give DailyTester 200 extra"));
        assertEquals(200.0, mod.getCachedRecord(normal.getUniqueId()).orElseThrow().extraEnergy(), 1e-6);

        // 时钟推进至 04:00 跨逻辑日 -> 每日池补满 300，额外池 200 永久保留不归零！
        testClock.setInstant(Instant.parse("2026-12-07T20:00:05Z"));
        mod.tickPlayerOnEntityThread(normal, 1.0);
        FlightRecord afterReset = mod.getCachedRecord(normal.getUniqueId()).orElseThrow();
        // 重置补满 300 后当前仍在飞行扣 1 秒 -> 299，extra 保持 200
        assertEquals(299.0, afterReset.dailyEnergy(), 1e-6);
        assertEquals(200.0, afterReset.extraEnergy(), 1e-6);
        assertEquals("2026-12-08", afterReset.lastResetDay());

        // 切换为 BOTH 模式并测试落地延迟自然恢复
        mod.moduleConfig().set("recovery.mode", "BOTH");
        mod.moduleConfig().set("recovery.passive.rate-per-second", 2.0);
        mod.moduleConfig().set("recovery.passive.require-on-ground", false);
        mod.moduleConfig().set("recovery.passive.delay-after-flight-seconds", 5);
        mod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.FLIGHT));

        normal.setFlying(false);
        mod.tickPlayerOnEntityThread(normal, 10.0); // 先把每日池降至 250 方便观测
        assertTrue(admin.performCommand("flight set DailyTester 250 daily"));
        // 刚停止飞行仅过 2 秒（< 5s 延迟），不恢复
        testClock.advanceSeconds(2);
        mod.tickPlayerOnEntityThread(normal, 1.0);
        assertEquals(250.0, mod.getCachedRecord(normal.getUniqueId()).orElseThrow().dailyEnergy(), 1e-6);

        // 再过 4 秒（累计 6 秒 >= 5s 延迟），按 2.0/s 恢复 5 秒 -> 260
        testClock.advanceSeconds(4);
        mod.tickPlayerOnEntityThread(normal, 5.0);
        assertEquals(260.0, mod.getCachedRecord(normal.getUniqueId()).orElseThrow().dailyEnergy(), 1e-6);
    }

    // ==================== 3. 冲刺倍率、分世界倍率、世界限制与 WorldModule 共存 ====================

    @Test
    void sprintMultiplierWorldRulesAndWorldModuleCoexistence() {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.FLIGHT));
        assertTrue(plugin.enableModuleAndSave(ModuleIds.WORLD));
        FlightModule mod = flightModule();
        WorldModule worldMod = (WorldModule) plugin.moduleManager().getModule(ModuleIds.WORLD).orElseThrow();

        World mainWorld = server.addSimpleWorld("world");
        World nether = server.addSimpleWorld("world_nether");
        World freeLobby = server.addSimpleWorld("world_lobby");
        World bannedWorld = server.addSimpleWorld("world_banned");
        World wmNoFlyWorld = server.addSimpleWorld("world_arena");

        mod.moduleConfig().set("worlds.mode", "HANDLE_ALL");
        mod.moduleConfig().set("worlds.blacklist", List.of("world_banned"));
        mod.moduleConfig().set("worlds.multipliers.world_nether", 2.0);
        mod.moduleConfig().set("worlds.multipliers.world_lobby", 0.0);
        mod.moduleConfig().set("consumption.sprint-multiplier", 1.5);
        mod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.FLIGHT));

        // world 模块禁止 world_arena 飞行
        worldMod.moduleConfig().set("worlds.world_arena.allow-fly", false);
        worldMod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.WORLD));

        PlayerMock flyer = server.addPlayer("SpeedFlyer");
        flyer.setOp(false);
        flyer.setGameMode(GameMode.SURVIVAL);
        flyer.teleport(new Location(nether, 0.5, 64.0, 0.5));
        assertTrue(flyer.performCommand("flight"));
        flyer.setFlying(true);
        flyer.setSprinting(true);

        // 地狱 2.0x * 冲刺 1.5x * 10s = 30.0 能量消耗（300 -> 270）
        mod.tickPlayerOnEntityThread(flyer, 10.0);
        assertEquals(270.0, mod.getCachedRecord(flyer.getUniqueId()).orElseThrow().dailyEnergy(), 1e-6);

        // 切换至免费世界 world_lobby (0.0x) -> 0 耗能
        flyer.setSprinting(false);
        flyer.teleport(new Location(freeLobby, 0.5, 64.0, 0.5));
        mod.tickPlayerOnEntityThread(flyer, 10.0);
        assertEquals(270.0, mod.getCachedRecord(flyer.getUniqueId()).orElseThrow().dailyEnergy(), 1e-6);
        assertEquals("free", plugin.placeholders().resolve(flyer, "flight_status"));

        // 切换至黑名单禁飞世界 world_banned -> 延迟 1 tick 强制关飞
        flyer.teleport(new Location(bannedWorld, 0.5, 64.0, 0.5));
        Bukkit.getPluginManager().callEvent(new PlayerChangedWorldEvent(flyer, freeLobby));
        scheduler.tick(2);
        assertFalse(flyer.getAllowFlight());
        assertFalse(mod.getCachedRecord(flyer.getUniqueId()).orElseThrow().flyEnabled());

        // 回到正常世界开飞后再进入 world 模块 allow-fly: false 的 world_arena -> 绝不覆盖 world 模块的禁飞规则
        flyer.teleport(new Location(mainWorld, 0.5, 64.0, 0.5));
        assertTrue(flyer.performCommand("flight"));
        assertTrue(flyer.getAllowFlight());

        flyer.teleport(new Location(wmNoFlyWorld, 0.5, 64.0, 0.5));
        Bukkit.getPluginManager().callEvent(new PlayerChangedWorldEvent(flyer, mainWorld));
        scheduler.tick(2);
        assertFalse(flyer.getAllowFlight(), "FlightModule must respect WorldModule allow-fly=false");
        assertFalse(mod.getCachedRecord(flyer.getUniqueId()).orElseThrow().flyEnabled());

        // 拥有 yess.flight.bypass.world 绕过黑名单禁飞世界
        flyer.addAttachment(plugin, FlightModule.PERM_BYPASS_WORLD, true);
        flyer.teleport(new Location(bannedWorld, 0.5, 64.0, 0.5));
        assertTrue(flyer.performCommand("flight"));
        assertTrue(flyer.getAllowFlight(), "Player with yess.flight.bypass.world should fly in blacklisted world");
    }

    // ==================== 4. PvP/PvE 受击中断、冷却与高空防摔死保护 ====================

    @Test
    void combatInterruptCooldownAndOneShotFallProtection() {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.FLIGHT));
        FlightModule mod = flightModule();
        MutableClock testClock = new MutableClock(Instant.parse("2026-12-08T08:00:00Z"));
        mod.setClock(testClock);

        mod.moduleConfig().set("combat.cancel-on-pvp", true);
        mod.moduleConfig().set("combat.cancel-on-pve", true);
        mod.moduleConfig().set("combat.cooldown-seconds", 10);
        mod.moduleConfig().set("combat.grant-fall-protection", true);
        mod.moduleConfig().set("fall-protection.enabled", true);
        mod.moduleConfig().set("fall-protection.slow-falling-seconds", 3);
        mod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.FLIGHT));

        World world = server.addSimpleWorld("pvp_world");
        PlayerMock victim = server.addPlayer("SkyVictim");
        PlayerMock attacker = server.addPlayer("Archer");
        victim.setOp(false);
        attacker.setOp(false);
        victim.setGameMode(GameMode.SURVIVAL);
        victim.teleport(new Location(world, 0.5, 100.0, 0.5));
        attacker.teleport(new Location(world, 5.5, 100.0, 0.5));

        assertTrue(victim.performCommand("flight"));
        victim.setFlying(true);

        // PvP 投射物（箭矢）命中空中玩家 -> 强制关飞 + 进入 10s 战斗冷却 + 赋予一次性免摔保护与缓降
        Arrow arrow = Mockito.mock(Arrow.class);
        Mockito.when(arrow.getShooter()).thenReturn(attacker);
        EntityDamageByEntityEvent pvpHit = new EntityDamageByEntityEvent(
                arrow, victim, EntityDamageEvent.DamageCause.PROJECTILE, 4.0
        );
        Bukkit.getPluginManager().callEvent(pvpHit);

        assertFalse(victim.isFlying());
        assertFalse(victim.getAllowFlight());
        assertTrue(mod.getCombatCooldownRemainingSeconds(victim.getUniqueId()) > 0L);
        assertTrue(mod.isFallProtected(victim.getUniqueId()));
        assertTrue(victim.hasPotionEffect(PotionEffectType.SLOW_FALLING));

        // 冷却期内无法重新开启飞行
        assertTrue(victim.performCommand("flight"));
        assertFalse(victim.getAllowFlight(), "Combat cooldown must prevent re-enabling flight");

        // 第一次落地摔伤被免摔保护取消并消费；第二次摔伤恢复正常扣血
        EntityDamageEvent fall1 = new EntityDamageEvent(victim, EntityDamageEvent.DamageCause.FALL, 12.0);
        Bukkit.getPluginManager().callEvent(fall1);
        assertTrue(fall1.isCancelled(), "First fall impact after mid-air cancel must be protected");
        assertFalse(mod.isFallProtected(victim.getUniqueId()), "One-shot fall protection must be consumed");

        EntityDamageEvent fall2 = new EntityDamageEvent(victim, EntityDamageEvent.DamageCause.FALL, 12.0);
        Bukkit.getPluginManager().callEvent(fall2);
        assertFalse(fall2.isCancelled(), "Subsequent fall after protection consumption must not be cancelled");

        // 战斗冷却结束 + PvE 僵尸受击打断测试
        testClock.advanceSeconds(11);
        assertTrue(victim.performCommand("flight"));
        assertTrue(victim.getAllowFlight());
        victim.setFlying(true);

        Zombie zombie = (Zombie) world.spawnEntity(new Location(world, 1.5, 100.0, 0.5), EntityType.ZOMBIE);
        Bukkit.getPluginManager().callEvent(new EntityDamageByEntityEvent(
                zombie, victim, EntityDamageEvent.DamageCause.ENTITY_ATTACK, 3.0
        ));
        assertFalse(victim.getAllowFlight(), "PvE damage must disable flight when cancel-on-pve=true");

        // 拥有 yess.flight.bypass.combat 免疫战斗打断
        testClock.advanceSeconds(11);
        victim.addAttachment(plugin, FlightModule.PERM_BYPASS_COMBAT, true);
        assertTrue(victim.performCommand("flight"));
        victim.setFlying(true);
        Bukkit.getPluginManager().callEvent(new EntityDamageByEntityEvent(
                attacker, victim, EntityDamageEvent.DamageCause.ENTITY_ATTACK, 2.0
        ));
        assertTrue(victim.getAllowFlight(), "Player with yess.flight.bypass.combat must not be interrupted");
    }

    // ==================== 5. 物品充能（原版 + CMD + CraftEngine + 防溢出精确扣件） ====================

    @Test
    void itemChargingVanillaCmdCraftEngineAntiOverflowAndRightClick() {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.FLIGHT));
        FlightModule mod = flightModule();

        // 限制 default 组 extra 上限为 200，并追加一个带 CMD 的原版物品规则
        mod.moduleConfig().set("groups.default.max-extra-capacity", 200);
        mod.moduleConfig().set("item-charge.items.magic_feather.material", "FEATHER");
        mod.moduleConfig().set("item-charge.items.magic_feather.custom-model-data", 1001);
        mod.moduleConfig().set("item-charge.items.magic_feather.energy", 50);
        mod.moduleConfig().set("item-charge.items.magic_feather.name", "<aqua>风之羽");
        mod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.FLIGHT));

        // 注入模拟 CraftEngine 回调：带自定义名 "CE_CRYSTAL" 视为 pt:flight_crystal；"CE_OTHER" 视为其他自定义物品
        mod.craftEngineHook().setOverrideResolver(stack -> {
            ItemMeta meta = stack.getItemMeta();
            if (meta != null && meta.hasDisplayName()) {
                String plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(meta.displayName());
                if ("CE_CRYSTAL".equals(plain)) return "pt:flight_crystal";
                if ("CE_OTHER".equals(plain)) return "pt:some_other_item";
            }
            return null;
        });

        PlayerMock player = server.addPlayer("Charger");
        player.setOp(false);
        player.setGameMode(GameMode.SURVIVAL);

        // 1. CraftEngine 非充能物品即便底层材质是 PHANTOM_MEMBRANE，也绝不误匹配原版幻翼膜规则！
        ItemStack fakeCe = new ItemStack(Material.PHANTOM_MEMBRANE, 5);
        ItemMeta fakeMeta = fakeCe.getItemMeta();
        fakeMeta.displayName(net.kyori.adventure.text.Component.text("CE_OTHER"));
        fakeCe.setItemMeta(fakeMeta);
        assertNull(mod.matchChargeItem(fakeCe), "Unregistered CraftEngine item must never fallback to vanilla material");

        // 2. 原版材料 + CMD 精准匹配
        ItemStack cmdFeather = new ItemStack(Material.FEATHER, 2);
        ItemMeta featherMeta = cmdFeather.getItemMeta();
        featherMeta.setCustomModelData(1001);
        cmdFeather.setItemMeta(featherMeta);
        player.getInventory().setItemInMainHand(cmdFeather);
        assertTrue(player.performCommand("flight charge"));
        assertEquals(1, player.getInventory().getItemInMainHand().getAmount());
        assertEquals(50.0, mod.getCachedRecord(player.getUniqueId()).orElseThrow().extraEnergy(), 1e-6);

        // 3. 原版幻翼膜（60点/个）执行 /flight charge all，剩余空间 150 -> 精确消耗 2 个（+120 -> 170），保留 3 个绝不溢出浪费！
        player.getInventory().setItemInMainHand(new ItemStack(Material.PHANTOM_MEMBRANE, 5));
        assertTrue(player.performCommand("flight charge all"));
        assertEquals(3, player.getInventory().getItemInMainHand().getAmount(), "Anti-overflow must deduct exact 2 items");
        assertEquals(170.0, mod.getCachedRecord(player.getUniqueId()).orElseThrow().extraEnergy(), 1e-6);

        // 4. 仅剩 30 空间，再试图充能 60 点的幻翼膜 -> 阻止消耗防止浪费
        assertTrue(player.performCommand("flight charge"));
        assertEquals(3, player.getInventory().getItemInMainHand().getAmount());
        assertEquals(170.0, mod.getCachedRecord(player.getUniqueId()).orElseThrow().extraEnergy(), 1e-6);

        // 5. 提高上限后验证 CraftEngine 物品右键直接充能（无需潜行）
        mod.moduleConfig().set("groups.default.max-extra-capacity", 1000);
        mod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.FLIGHT));

        ItemStack ceCrystal = new ItemStack(Material.AMETHYST_SHARD, 2);
        ItemMeta ceMeta = ceCrystal.getItemMeta();
        ceMeta.displayName(net.kyori.adventure.text.Component.text("CE_CRYSTAL"));
        ceCrystal.setItemMeta(ceMeta);
        player.getInventory().setItemInMainHand(ceCrystal);

        PlayerInteractEvent rightClick = new PlayerInteractEvent(
                player, Action.RIGHT_CLICK_AIR, ceCrystal, null, org.bukkit.block.BlockFace.SELF, EquipmentSlot.HAND
        );
        Bukkit.getPluginManager().callEvent(rightClick);
        assertTrue(rightClick.isCancelled());
        assertEquals(1, player.getInventory().getItemInMainHand().getAmount());
        assertEquals(470.0, mod.getCachedRecord(player.getUniqueId()).orElseThrow().extraEnergy(), 1e-6);
    }

    // ==================== 6. Vault 模拟经济扣款购能（成功 / 余额不足 / 扣款失败 / 超上限） ====================

    @Test
    void vaultEconomyBuyAtomicWithdrawAndErrorHandling() {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.FLIGHT));
        FlightModule mod = flightModule();

        // 注册模拟 Vault Economy 服务，真实走过 VaultEconomyHook 的反射路径
        AtomicReference<Double> balance = new AtomicReference<>(1000.0);
        AtomicBoolean forceFailWithdraw = new AtomicBoolean(false);
        Economy mockEcon = Mockito.mock(Economy.class);
        Mockito.when(mockEcon.isEnabled()).thenReturn(true);
        Mockito.when(mockEcon.getBalance(any(OfflinePlayer.class))).thenAnswer(inv -> balance.get());
        Mockito.when(mockEcon.has(any(OfflinePlayer.class), anyDouble()))
                .thenAnswer(inv -> balance.get() >= inv.getArgument(1, Double.class));
        Mockito.when(mockEcon.format(anyDouble())).thenAnswer(inv -> String.format("%.0fG", inv.getArgument(0, Double.class)));
        Mockito.when(mockEcon.withdrawPlayer(any(OfflinePlayer.class), anyDouble())).thenAnswer(inv -> {
            double amt = inv.getArgument(1, Double.class);
            if (forceFailWithdraw.get() || balance.get() < amt) {
                return new EconomyResponse(0, balance.get(), EconomyResponse.ResponseType.FAILURE, "Insufficient or failed");
            }
            balance.set(balance.get() - amt);
            return new EconomyResponse(amt, balance.get(), EconomyResponse.ResponseType.SUCCESS, "");
        });
        Bukkit.getServicesManager().register(Economy.class, mockEcon, plugin, ServicePriority.Normal);

        assertTrue(mod.vaultHook().isAvailable());

        PlayerMock buyer = server.addPlayer("Buyer");
        buyer.setOp(false);
        buyer.setGameMode(GameMode.SURVIVAL);

        // 1. 正常购能 50 点（单价 10 -> 500G）
        assertTrue(buyer.performCommand("flight buy 50"));
        assertEquals(500.0, balance.get(), 1e-6);
        assertEquals(50.0, mod.getCachedRecord(buyer.getUniqueId()).orElseThrow().extraEnergy(), 1e-6);

        // 2. 余额不足拒发（购 100 点需 1000G，当前仅 500G）
        assertTrue(buyer.performCommand("flight buy 100"));
        assertEquals(500.0, balance.get(), 1e-6);
        assertEquals(50.0, mod.getCachedRecord(buyer.getUniqueId()).orElseThrow().extraEnergy(), 1e-6);

        // 3. EconomyResponse 返回 FAILURE -> 绝不白给能量
        forceFailWithdraw.set(true);
        assertTrue(buyer.performCommand("flight buy 20"));
        assertEquals(500.0, balance.get(), 1e-6);
        assertEquals(50.0, mod.getCachedRecord(buyer.getUniqueId()).orElseThrow().extraEnergy(), 1e-6);

        // 4. /flight help 货币名称读取配置的 vault-buy.currency-symbol，留空时动态回退到 Vault currencyNameSingular
        mod.moduleConfig().set("vault-buy.currency-symbol", "像素币");
        mod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.FLIGHT));
        while (buyer.nextMessage() != null) {
        }
        assertTrue(buyer.performCommand("flight help"));
        StringBuilder helpOut1 = new StringBuilder();
        String msg;
        while ((msg = buyer.nextMessage()) != null) {
            helpOut1.append(msg).append('\n');
        }
        assertTrue(helpOut1.toString().contains("使用像素币购买额外飞行能量"),
                "配置 vault-buy.currency-symbol=像素币 时帮助文案应显示像素币: " + helpOut1);

        Mockito.when(mockEcon.currencyNameSingular()).thenReturn("海岛币");
        mod.moduleConfig().set("vault-buy.currency-symbol", "");
        mod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.FLIGHT));
        assertTrue(buyer.performCommand("flight help"));
        StringBuilder helpOut2 = new StringBuilder();
        while ((msg = buyer.nextMessage()) != null) {
            helpOut2.append(msg).append('\n');
        }
        assertTrue(helpOut2.toString().contains("使用海岛币购买额外飞行能量"),
                "留空 currency-symbol 时应自动回退到 Vault 实时货币名: " + helpOut2);
    }

    // ==================== 7. Dominion 领地免费飞、离开恢复与真实 JAR 反射契约验证 ====================

    @Test
    void dominionFreeFlightLeaveDropAndReflectionContractVerification() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.FLIGHT));
        FlightModule mod = flightModule();

        World world = server.addSimpleWorld("dom_world");
        AtomicBoolean insideFreeDominion = new AtomicBoolean(true);
        mod.dominionHook().setOverrideProvider((p, loc, reqPerm, allowMembers) ->
                insideFreeDominion.get()
                        ? new DominionFlightHook.DominionFlightStatus(true, true, "我的家园")
                        : DominionFlightHook.DominionFlightStatus.NONE
        );

        PlayerMock owner = server.addPlayer("DomOwner");
        owner.setOp(false);
        owner.setGameMode(GameMode.SURVIVAL);
        owner.teleport(new Location(world, 0.5, 80.0, 0.5));

        // 1. 领地内飞行 0 耗能，BossBar 为绿色且 PAPI 状态为 free
        assertTrue(owner.performCommand("flight"));
        owner.setFlying(true);
        mod.tickPlayerOnEntityThread(owner, 20.0);
        assertEquals(300.0, mod.getCachedRecord(owner.getUniqueId()).orElseThrow().dailyEnergy(), 1e-6);
        assertEquals("free", plugin.placeholders().resolve(owner, "flight_status"));
        BossBar bar = mod.displayManager().getActiveBossBar(owner.getUniqueId());
        assertNotNull(bar);
        assertEquals(BossBar.Color.GREEN, bar.color());

        // 2. 离开领地 -> 恢复正常扣能
        insideFreeDominion.set(false);
        mod.tickPlayerOnEntityThread(owner, 10.0);
        assertEquals(290.0, mod.getCachedRecord(owner.getUniqueId()).orElseThrow().dailyEnergy(), 1e-6);
        assertEquals("on", plugin.placeholders().resolve(owner, "flight_status"));

        // 3. 能量归 0 时在领地内依然可免费起飞；一旦离开领地立即安全停飞并给免摔保护
        PlayerMock admin = server.addPlayer("DomAdmin");
        admin.setOp(true);
        assertTrue(admin.performCommand("flight set DomOwner 0 daily"));
        assertTrue(admin.performCommand("flight set DomOwner 0 extra"));
        insideFreeDominion.set(true);
        assertTrue(owner.performCommand("flight"));
        assertTrue(owner.getAllowFlight(), "Zero-energy player should be able to fly inside their own Dominion");
        owner.setFlying(true);
        mod.tickPlayerOnEntityThread(owner, 5.0);
        assertTrue(owner.isFlying());

        insideFreeDominion.set(false);
        mod.tickPlayerOnEntityThread(owner, 1.0);
        assertFalse(owner.getAllowFlight(), "Leaving Dominion with 0 energy must disable flight");
        assertTrue(mod.isFallProtected(owner.getUniqueId()), "Leaving Dominion mid-air with 0 energy must grant fall protection");

        // 4. 若本仓库存在 Dominion-4.9.10-release-lite.jar，直接验证 100% 反射签名匹配
        File domJar = new File("../../生存一区/plugins/Dominion-4.9.10-release-lite.jar");
        if (domJar.isFile()) {
            try (URLClassLoader cl = new URLClassLoader(new URL[]{domJar.toURI().toURL()}, getClass().getClassLoader())) {
                List<String> errors = DominionFlightHook.verifyReflectionContract(cl);
                assertTrue(errors.isEmpty(), "Dominion reflection contract mismatches: " + errors);
            }
        }
    }

    // ==================== 8. 7 个 PAPI 占位符、/flight bar、跨服同步、离线管理与 /fly 快捷开关 ====================

    @Test
    void placeholdersBarModesCrossServerSyncOfflineAdminAndFlyShortcut() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.FLIGHT));
        FlightModule mod = flightModule();
        World world = server.addSimpleWorld("sync_world");

        PlayerMock alice = server.addPlayer("AliceSky");
        alice.setOp(false);
        alice.setGameMode(GameMode.SURVIVAL);
        alice.teleport(new Location(world, 0.5, 64.0, 0.5));

        // 1. 7 个 PAPI 占位符全面校验
        assertEquals("300", plugin.placeholders().resolve(alice, "flight_energy"));
        assertEquals("300", plugin.placeholders().resolve(alice, "flight_daily"));
        assertEquals("0", plugin.placeholders().resolve(alice, "flight_extra"));
        assertEquals("300", plugin.placeholders().resolve(alice, "flight_max"));
        assertEquals("5分", plugin.placeholders().resolve(alice, "flight_formatted"));
        assertEquals("100", plugin.placeholders().resolve(alice, "flight_percent"));
        assertEquals("off", plugin.placeholders().resolve(alice, "flight_status"));

        // 2. 开启飞行 + 能量跨越低能阈值 -> BossBar 自动变黄/变红 + 低能预警触发不刷屏
        assertTrue(alice.performCommand("flight"));
        alice.setFlying(true);
        assertEquals("on", plugin.placeholders().resolve(alice, "flight_status"));
        assertEquals(BossBar.Color.BLUE, mod.displayManager().getActiveBossBar(alice.getUniqueId()).color());

        // 消耗至 45 点（15%，<= 20% 变黄）
        mod.tickPlayerOnEntityThread(alice, 255.0);
        assertEquals(BossBar.Color.YELLOW, mod.displayManager().getActiveBossBar(alice.getUniqueId()).color());

        // 消耗至 20 点（7%，<= 10% 变红，并跨越 30 秒预警阈值）
        mod.tickPlayerOnEntityThread(alice, 25.0);
        assertEquals(BossBar.Color.RED, mod.displayManager().getActiveBossBar(alice.getUniqueId()).color());
        assertEquals("20", plugin.placeholders().resolve(alice, "flight_energy"));
        assertEquals("20秒", plugin.placeholders().resolve(alice, "flight_formatted"));

        // 3. /flight bar 切换 actionbar 与 none
        assertTrue(alice.performCommand("flight bar actionbar"));
        assertFalse(mod.displayManager().hasActiveBossBar(alice.getUniqueId()));
        assertEquals(FlightConfig.DisplayMode.ACTION_BAR, mod.getCachedRecord(alice.getUniqueId()).orElseThrow().barMode());

        assertTrue(alice.performCommand("flight bar none"));
        assertEquals(FlightConfig.DisplayMode.NONE, mod.getCachedRecord(alice.getUniqueId()).orElseThrow().barMode());

        // 4. 跨服 energy_sync 同步即时刷新本地余额与状态
        long futureTs = System.currentTimeMillis() + 60_000L;
        CrossServerMessage syncMsg = CrossServerMessage.builder("survival-2", ModuleIds.FLIGHT, FlightModule.ACTION_ENERGY_SYNC)
                .put("uuid", alice.getUniqueId())
                .put("dailyEnergy", 180.0)
                .put("extraEnergy", 420.0)
                .put("lastResetDay", "2026-12-08")
                .put("flyEnabled", true)
                .put("barMode", "BOSS_BAR")
                .put("totalFlownSeconds", 500L)
                .put("updatedAt", futureTs)
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.FLIGHT), "survival-2", syncMsg.toJson());
        assertEquals("600", plugin.placeholders().resolve(alice, "flight_energy"));
        assertEquals("180", plugin.placeholders().resolve(alice, "flight_daily"));
        assertEquals("420", plugin.placeholders().resolve(alice, "flight_extra"));

        // 5. 启用跨服后验证远端 force_toggle 强制关飞与 PreTeleportHook 切服前立刻落盘最新余额
        plugin.getConfig().set("cross-server.enabled", true);
        plugin.getConfig().set("cross-server.transport", "redis");
        plugin.saveConfig();
        plugin.reloadCore();

        // 远端 force_toggle 强制关闭本地在线玩家飞行
        CrossServerMessage forceOff = CrossServerMessage.builder("survival-2", ModuleIds.FLIGHT, FlightModule.ACTION_FORCE_TOGGLE)
                .targetServer("survival-1")
                .put("targetUuid", alice.getUniqueId())
                .put("actorName", "RemoteAdmin")
                .put("desiredState", false)
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.FLIGHT), "survival-2", forceOff.toJson());
        assertFalse(alice.getAllowFlight(), "Remote force_toggle(false) must disable local player flight");

        // PreTeleportHook 跨服切服前立刻落盘最新余额
        plugin.teleportService().teleport(
                alice,
                new ServerLocation("survival-2", "world", 0.5, 64.0, 0.5, 0f, 0f),
                TeleportOptions.instant("test-cross-server")
        );
        FlightRecord persistedBeforeTransfer = mod.repository().find(alice.getUniqueId()).orElseThrow();
        assertEquals(180.0, persistedBeforeTransfer.dailyEnergy(), 1e-6);
        assertEquals(420.0, persistedBeforeTransfer.extraEnergy(), 1e-6);
        assertFalse(persistedBeforeTransfer.flyEnabled());

        // 6. 离线玩家管理命令（give / take / reset）
        UUID offlineUuid = UUID.randomUUID();
        long now = System.currentTimeMillis();
        plugin.storage().upsertPlayerProfile(new PlayerProfile(offlineUuid, "OfflineHero", now, now, "survival-1", 0L, null));
        PlayerMock admin = server.addPlayer("FlightAdmin");
        admin.setOp(true);
        assertTrue(admin.performCommand("flight give OfflineHero 150 extra"));
        assertEquals(150.0, mod.repository().find(offlineUuid).orElseThrow().extraEnergy(), 1e-6);
        assertTrue(admin.performCommand("flight take OfflineHero 50 extra"));
        assertEquals(100.0, mod.repository().find(offlineUuid).orElseThrow().extraEnergy(), 1e-6);
        assertTrue(admin.performCommand("flight reset OfflineHero"));
        assertEquals(300.0, mod.repository().find(offlineUuid).orElseThrow().dailyEnergy(), 1e-6);

        // 7. 动态 /fly 快捷开关（默认 false 绝不注册；设为 true 重载后动态注册；改回 false 自动注销）
        assertFalse(plugin.ylib().getCommandManager().isRegistered("fly"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("flight"));
        mod.moduleConfig().set("features.fly-shortcut", true);
        mod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.FLIGHT));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("fly"));

        mod.moduleConfig().set("features.fly-shortcut", false);
        mod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.FLIGHT));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("fly"));

        // 8. 停用模块后 PAPI 全部自动注销
        assertTrue(plugin.disableModuleAndSave(ModuleIds.FLIGHT));
        assertNull(plugin.placeholders().resolve(alice, "flight_energy"));
        assertNull(plugin.placeholders().resolve(alice, "flight_status"));
    }

    // ==================== 9. 热停用 BossBar 清理与延迟调度落库存活（Manual 调度器） ====================

    @Test
    void disableCleanupBossBarFlightAndDbFlushSurviveModuleContextCancellation() throws Exception {
        MockBukkit.unmock();
        server = MockBukkit.mock();
        TestScheduler manualScheduler = TestScheduler.manual();
        fakeBus = new InMemoryBus("survival-1");
        YEssPlugin.setTestOverrides(new YEssPlugin.TestOverrides(manualScheduler, null, fakeBus, null));
        plugin = MockBukkit.load(YEssPlugin.class);
        manualScheduler.runPending();

        assertTrue(plugin.enableModuleAndSave(ModuleIds.FLIGHT));
        manualScheduler.runPending();

        FlightModule mod = flightModule();
        World world = server.addSimpleWorld("disable_world");
        PlayerMock player = server.addPlayer("DisableFlyer");
        player.setOp(false);
        player.setGameMode(GameMode.SURVIVAL);
        player.teleport(new Location(world, 0.5, 90.0, 0.5));
        manualScheduler.runPending();

        // 开飞并消耗 40 秒能量（此时尚未到达 30s 定时刷盘，最新值仅在内存中）
        assertTrue(player.performCommand("flight"));
        manualScheduler.runPending();
        player.setFlying(true);
        mod.tickPlayerOnEntityThread(player, 40.0);
        assertTrue(mod.displayManager().hasActiveBossBar(player.getUniqueId()));
        assertTrue(player.getAllowFlight());

        // 立刻停用 flight 模块（ModuleContext#cleanup 会立刻取消所有上下文内挂起任务）
        assertTrue(plugin.disableModuleAndSave(ModuleIds.FLIGHT));

        // 推进挂起的插件级清理与异步落盘任务
        manualScheduler.runPending();

        assertFalse(mod.displayManager().hasActiveBossBar(player.getUniqueId()), "BossBar must be cleared on disable");
        assertFalse(player.getAllowFlight(), "Flight must be disabled on disable");
        assertFalse(player.isFlying());
        assertTrue(player.hasPotionEffect(PotionEffectType.SLOW_FALLING), "Mid-air player should receive brief slow falling on disable");
        assertTrue(player.getPotionEffect(PotionEffectType.SLOW_FALLING).getDuration() >= 15 * 20,
                "High-altitude disable slow falling must cover full fall-protection.duration-seconds");

        FlightRecord persisted = mod.repository().find(player.getUniqueId()).orElseThrow();
        assertEquals(260.0, persisted.dailyEnergy(), 1e-6, "Latest energy must survive ModuleContext cancellation and flush to DB");
    }

    // ==================== 11. 审计回归：老玩家重登保留 DB 余额 & 未水合窗口防覆盖 ====================

    @Test
    void rejoinHydrationPreservesDbDailyAndExtraAndGuardsUnhydratedWindow() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.FLIGHT));
        FlightModule mod = flightModule();
        MutableClock testClock = new MutableClock(Instant.parse("2026-12-08T08:00:00Z"));
        mod.setClock(testClock);
        World world = server.addSimpleWorld("rejoin_world");

        UUID uid = UUID.randomUUID();
        PlayerMock p1 = new PlayerMock(server, "Veteran", uid);
        server.addPlayer(p1);
        p1.setOp(false);
        p1.setGameMode(GameMode.SURVIVAL);
        p1.teleport(new Location(world, 0.5, 64.0, 0.5));

        assertTrue(p1.performCommand("flight"));
        p1.setFlying(true);
        mod.tickPlayerOnEntityThread(p1, 180.0); // 300 -> 120 daily
        PlayerMock admin = server.addPlayer("AdminVet");
        admin.setOp(true);
        assertTrue(admin.performCommand("flight give Veteran 500 extra"));
        assertEquals(120.0, mod.getCachedRecord(uid).orElseThrow().dailyEnergy(), 1e-6);
        assertEquals(500.0, mod.getCachedRecord(uid).orElseThrow().extraEnergy(), 1e-6);

        // 退服落盘
        Bukkit.getPluginManager().callEvent(new PlayerQuitEvent(p1, net.kyori.adventure.text.Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));
        p1.disconnect();

        // 1 分钟后重新登录 -> 必须准确还原 daily=120 & extra=500，绝不能重置成 (300, 0)！
        testClock.advanceSeconds(60);
        PlayerMock p2 = new PlayerMock(server, "Veteran", uid);
        server.addPlayer(p2);
        assertTrue(mod.isHydrated(uid));
        FlightRecord afterRejoin = mod.getCachedRecord(uid).orElseThrow();
        assertEquals(120.0, afterRejoin.dailyEnergy(), 1e-6, "Rejoining player must preserve consumed daily energy");
        assertEquals(500.0, afterRejoin.extraEnergy(), 1e-6, "Rejoining player must preserve extra energy");

        // Manual 调度器下验证未水合窗口：DB 查库未完成时禁止开飞，且立即退服绝不覆盖 DB 历史数据
        MockBukkit.unmock();
        server = MockBukkit.mock();
        TestScheduler manualScheduler = TestScheduler.manual();
        fakeBus = new InMemoryBus("survival-1");
        YEssPlugin.setTestOverrides(new YEssPlugin.TestOverrides(manualScheduler, null, fakeBus, null));
        plugin = MockBukkit.load(YEssPlugin.class);
        manualScheduler.runPending();

        assertTrue(plugin.enableModuleAndSave(ModuleIds.FLIGHT));
        manualScheduler.runPending();
        FlightModule manualMod = flightModule();
        manualMod.setClock(testClock);

        // 先在 DB 中预存老玩家余额 (120, 500)
        String today = FlightEngine.logicalResetDay(testClock.instant(), manualMod.config().recovery().dailyResetTime(), manualMod.config().recovery().timezone());
        manualMod.repository().upsert(new FlightRecord(uid, 120.0, 500.0, today, false, FlightConfig.DisplayMode.BOSS_BAR, 180L, testClock.millis() - 10_000L));

        PlayerMock earlyQuit = new PlayerMock(server, "Veteran", uid);
        server.addPlayer(earlyQuit);
        assertFalse(manualMod.isHydrated(uid), "Should remain unhydrated until async DB load completes");
        assertTrue(earlyQuit.performCommand("flight"));
        assertFalse(earlyQuit.getAllowFlight(), "Unhydrated player must not be allowed to enable flight");

        // 未等查库完成直接退服 -> DB 历史记录必须完好无损
        Bukkit.getPluginManager().callEvent(new PlayerQuitEvent(earlyQuit, net.kyori.adventure.text.Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));
        manualScheduler.runPending();
        FlightRecord stillIntact = manualMod.repository().find(uid).orElseThrow();
        assertEquals(120.0, stillIntact.dailyEnergy(), 1e-6);
        assertEquals(500.0, stillIntact.extraEnergy(), 1e-6);
    }

    // ==================== 12. 审计回归：跨服切服退服竞态、早到同步缓冲与远端管理转发 ====================

    @Test
    void crossServerTransferRacePendingSyncBeforeJoinAndRemoteAdminForwarding() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.FLIGHT));
        plugin.getConfig().set("cross-server.enabled", true);
        plugin.getConfig().set("cross-server.transport", "redis");
        plugin.saveConfig();
        plugin.reloadCore();

        FlightModule mod = flightModule();
        MutableClock testClock = new MutableClock(Instant.parse("2026-12-08T09:00:00Z"));
        mod.setClock(testClock);
        World world = server.addSimpleWorld("cs_world");

        // 1. 远端 energy_sync 先于 PlayerJoinEvent 到达（旧 DB 为 100/50，同步包为 220/800）
        UUID incomingUuid = UUID.randomUUID();
        String today = FlightEngine.logicalResetDay(testClock.instant(), mod.config().recovery().dailyResetTime(), mod.config().recovery().timezone());
        mod.repository().upsert(new FlightRecord(incomingUuid, 100.0, 50.0, today, false, FlightConfig.DisplayMode.BOSS_BAR, 10L, testClock.millis() - 5000L));

        CrossServerMessage earlySync = CrossServerMessage.builder("survival-2", ModuleIds.FLIGHT, FlightModule.ACTION_ENERGY_SYNC)
                .put("uuid", incomingUuid)
                .put("dailyEnergy", 220.0)
                .put("extraEnergy", 800.0)
                .put("lastResetDay", today)
                .put("flyEnabled", false)
                .put("barMode", "ACTION_BAR")
                .put("totalFlownSeconds", 99L)
                .put("updatedAt", testClock.millis())
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.FLIGHT), "survival-2", earlySync.toJson());

        PlayerMock incoming = new PlayerMock(server, "EarlySyncPlayer", incomingUuid);
        server.addPlayer(incoming);
        FlightRecord merged = mod.getCachedRecord(incomingUuid).orElseThrow();
        assertEquals(220.0, merged.dailyEnergy(), 1e-6, "Buffered energy_sync arriving before join must win over stale DB row");
        assertEquals(800.0, merged.extraEnergy(), 1e-6);
        assertEquals(FlightConfig.DisplayMode.ACTION_BAR, merged.barMode());

        // 2. 畸形 NaN / Infinity energy_sync 必须被安全消毒为 0
        CrossServerMessage poisonSync = CrossServerMessage.builder("survival-2", ModuleIds.FLIGHT, FlightModule.ACTION_ENERGY_SYNC)
                .put("uuid", incomingUuid)
                .put("dailyEnergy", Double.NaN)
                .put("extraEnergy", Double.POSITIVE_INFINITY)
                .put("lastResetDay", today)
                .put("flyEnabled", false)
                .put("barMode", "BOSS_BAR")
                .put("totalFlownSeconds", 99L)
                .put("updatedAt", testClock.millis() + 5000L)
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.FLIGHT), "survival-2", poisonSync.toJson());
        assertEquals(0.0, mod.getCachedRecord(incomingUuid).orElseThrow().dailyEnergy(), 1e-6);
        assertEquals(0.0, mod.getCachedRecord(incomingUuid).orElseThrow().extraEnergy(), 1e-6);

        // 3. 切服后源服延迟触发 PlayerQuitEvent 绝不得再次广播或覆写目标服更新数据
        PlayerMock mover = server.addPlayer("TransferPlayer");
        mover.setOp(false);
        mover.setGameMode(GameMode.SURVIVAL);
        mover.teleport(new Location(world, 0.5, 64.0, 0.5));
        fakeBus.publishedPayloads.clear();

        plugin.teleportService().teleport(
                mover,
                new ServerLocation("survival-2", "world", 0.5, 64.0, 0.5, 0f, 0f),
                TeleportOptions.instant("transfer-test")
        );
        long flightSyncAfterTransfer = fakeBus.publishedPayloads.stream()
                .filter(p -> p.contains("\"module\":\"flight\"") && p.contains("\"action\":\"energy_sync\""))
                .count();
        assertEquals(1L, flightSyncAfterTransfer, "Cross-server PreTeleportHook should publish exactly 1 flight energy_sync");

        testClock.advanceSeconds(5);
        Bukkit.getPluginManager().callEvent(new PlayerQuitEvent(mover, net.kyori.adventure.text.Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));
        long flightSyncAfterQuit = fakeBus.publishedPayloads.stream()
                .filter(p -> p.contains("\"module\":\"flight\"") && p.contains("\"action\":\"energy_sync\""))
                .count();
        assertEquals(flightSyncAfterTransfer, flightSyncAfterQuit,
                "Quit after cross-server transfer must not re-broadcast stale flight energy_sync with bumped updatedAt");

        // 4. 跨服在线玩家管理命令定向转发 ACTION_ADMIN_MODIFY，目标服按真实组（MVP=3600）执行
        UUID remoteMvpUuid = UUID.randomUUID();
        CrossServerMessage remoteJoin = CrossServerMessage.builder("survival-2", CrossServerService.CORE_MODULE, "player_join")
                .put("uuid", remoteMvpUuid)
                .put("name", "RemoteMvp")
                .put("server", "survival-2")
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(CrossServerService.CORE_MODULE), "survival-2", remoteJoin.toJson());

        PlayerMock admin = server.addPlayer("NetAdmin");
        admin.setOp(true);
        fakeBus.publishedPayloads.clear();
        assertTrue(admin.performCommand("flight reset RemoteMvp"));
        boolean sentAdminModify = fakeBus.publishedPayloads.stream()
                .anyMatch(json -> json.contains("\"action\":\"" + FlightModule.ACTION_ADMIN_MODIFY + "\"")
                        && json.contains("\"targetServer\":\"survival-2\""));
        assertTrue(sentAdminModify, "Admin reset on remote online player must forward ACTION_ADMIN_MODIFY to target server");

        // 本服收到远端转发的 RESET 作用于本地 MVP 玩家 -> 必须按 MVP 组补满 3600 而非 default 的 300！
        PlayerMock localMvp = server.addPlayer("LocalMvp");
        localMvp.setOp(false);
        localMvp.setGameMode(GameMode.SURVIVAL);
        localMvp.addAttachment(plugin, "yess.flight.group.mvp", true);
        assertTrue(admin.performCommand("flight set LocalMvp 10 daily"));
        assertEquals(10.0, mod.getCachedRecord(localMvp.getUniqueId()).orElseThrow().dailyEnergy(), 1e-6);

        CrossServerMessage incomingReset = CrossServerMessage.builder("survival-2", ModuleIds.FLIGHT, FlightModule.ACTION_ADMIN_MODIFY)
                .targetServer("survival-1")
                .put("targetUuid", localMvp.getUniqueId())
                .put("op", "RESET")
                .put("pool", "DAILY")
                .put("amount", 0.0)
                .put("actorName", "NetAdmin")
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.FLIGHT), "survival-2", incomingReset.toJson());
        assertEquals(3600.0, mod.getCachedRecord(localMvp.getUniqueId()).orElseThrow().dailyEnergy(), 1e-6,
                "Remote admin RESET must apply target player's real MVP daily capacity (3600)");
    }

    // ==================== 13. 审计回归：充能安全（创造/容器/可交互方块/防手抖/第三方 CMD） ====================

    @Test
    void itemChargingSecurityCreativeContainerInteractableDebounceAndThirdPartyCmd() {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.FLIGHT));
        FlightModule mod = flightModule();
        MutableClock testClock = new MutableClock(Instant.parse("2026-12-08T10:00:00Z"));
        mod.setClock(testClock);
        World world = server.addSimpleWorld("charge_sec_world");

        mod.craftEngineHook().setOverrideResolver(stack -> {
            ItemMeta meta = stack.getItemMeta();
            if (meta != null && meta.hasDisplayName()) {
                String plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(meta.displayName());
                if ("CE_CRYSTAL".equals(plain)) return "pt:flight_crystal";
            }
            return null;
        });

        PlayerMock player = server.addPlayer("SafeCharger");
        player.setOp(false);
        player.teleport(new Location(world, 0.5, 64.0, 0.5));

        // 1. 第三方带未知 CMD 的原版材质物品（如 MythicMobs 幻翼膜道具 CMD=9999）绝不误匹配纯原版幻翼膜规则
        ItemStack thirdPartyItem = new ItemStack(Material.PHANTOM_MEMBRANE, 3);
        ItemMeta tpMeta = thirdPartyItem.getItemMeta();
        tpMeta.setCustomModelData(9999);
        thirdPartyItem.setItemMeta(tpMeta);
        assertNull(mod.matchChargeItem(thirdPartyItem),
                "Plain vanilla material rule must not match third-party item carrying CustomModelData");

        // 2. 创造模式下禁止 /flight charge 与右键充能
        player.setGameMode(GameMode.CREATIVE);
        player.getInventory().setItemInMainHand(new ItemStack(Material.PHANTOM_MEMBRANE, 4));
        assertTrue(player.performCommand("flight charge"));
        assertEquals(4, player.getInventory().getItemInMainHand().getAmount());
        assertEquals(0.0, mod.getCachedRecord(player.getUniqueId()).orElseThrow().extraEnergy(), 1e-6);

        // 3. 切回生存但打开外部箱子容器界面时禁止 /flight charge
        player.setGameMode(GameMode.SURVIVAL);
        player.openInventory(Bukkit.createInventory(null, 27, net.kyori.adventure.text.Component.text("TestChest")));
        assertTrue(player.performCommand("flight charge"));
        assertEquals(4, player.getInventory().getItemInMainHand().getAmount());
        assertEquals(0.0, mod.getCachedRecord(player.getUniqueId()).orElseThrow().extraEnergy(), 1e-6);
        player.closeInventory();

        // 4. 手持 CraftEngine 水晶未潜行右键箱子方块 -> 放行开箱，绝不误烧水晶
        ItemStack ceCrystal = new ItemStack(Material.AMETHYST_SHARD, 3);
        ItemMeta ceMeta = ceCrystal.getItemMeta();
        ceMeta.displayName(net.kyori.adventure.text.Component.text("CE_CRYSTAL"));
        ceCrystal.setItemMeta(ceMeta);
        player.getInventory().setItemInMainHand(ceCrystal);

        world.getBlockAt(1, 64, 0).setType(Material.CHEST);
        PlayerInteractEvent clickChest = new PlayerInteractEvent(
                player, Action.RIGHT_CLICK_BLOCK, ceCrystal, world.getBlockAt(1, 64, 0),
                org.bukkit.block.BlockFace.UP, EquipmentSlot.HAND
        );
        Bukkit.getPluginManager().callEvent(clickChest);
        assertFalse(clickChest.isCancelled(), "Un-sneaked right click on interactable chest must not burn flight crystal");
        assertEquals(3, player.getInventory().getItemInMainHand().getAmount());

        // 5. 右键防手抖冷却：350ms 内连点两次仅消耗 1 件且两次事件均取消；超过 350ms 后正常充第 2 件
        PlayerInteractEvent clickAir1 = new PlayerInteractEvent(
                player, Action.RIGHT_CLICK_AIR, ceCrystal, null, org.bukkit.block.BlockFace.SELF, EquipmentSlot.HAND
        );
        Bukkit.getPluginManager().callEvent(clickAir1);
        assertTrue(clickAir1.isCancelled());
        assertEquals(2, player.getInventory().getItemInMainHand().getAmount());
        assertEquals(300.0, mod.getCachedRecord(player.getUniqueId()).orElseThrow().extraEnergy(), 1e-6);

        // 100ms 后快速连点 -> 事件仍取消但不二次扣件
        testClock.setInstant(testClock.instant().plusMillis(100));
        PlayerInteractEvent clickAir2 = new PlayerInteractEvent(
                player, Action.RIGHT_CLICK_AIR, player.getInventory().getItemInMainHand(), null, org.bukkit.block.BlockFace.SELF, EquipmentSlot.HAND
        );
        Bukkit.getPluginManager().callEvent(clickAir2);
        assertTrue(clickAir2.isCancelled(), "Debounced right-click must still cancel default interact action");
        assertEquals(2, player.getInventory().getItemInMainHand().getAmount());
        assertEquals(300.0, mod.getCachedRecord(player.getUniqueId()).orElseThrow().extraEnergy(), 1e-6);

        // 再过 300ms（累计 400ms >= 350ms）-> 第二次正常充能
        testClock.setInstant(testClock.instant().plusMillis(300));
        PlayerInteractEvent clickAir3 = new PlayerInteractEvent(
                player, Action.RIGHT_CLICK_AIR, player.getInventory().getItemInMainHand(), null, org.bukkit.block.BlockFace.SELF, EquipmentSlot.HAND
        );
        Bukkit.getPluginManager().callEvent(clickAir3);
        assertTrue(clickAir3.isCancelled());
        assertEquals(1, player.getInventory().getItemInMainHand().getAmount());
        assertEquals(600.0, mod.getCachedRecord(player.getUniqueId()).orElseThrow().extraEnergy(), 1e-6);
    }

    // ==================== 14. 审计回归：Vault BigDecimal 精度、剩余<1满容校验、起飞清免摔与关服同步落盘 ====================

    @Test
    void vaultBigDecimalPrecisionTakeoffClearsFallProtectionAndShutdownSyncFlush() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.FLIGHT));
        FlightModule mod = flightModule();
        World world = server.addSimpleWorld("vault_prec_world");

        mod.moduleConfig().set("vault-buy.price-per-energy", 0.1);
        mod.moduleConfig().set("vault-buy.min-amount", 1);
        mod.moduleConfig().set("groups.default.max-extra-capacity", 10);
        mod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.FLIGHT));

        AtomicReference<Double> lastCharged = new AtomicReference<>(0.0);
        Economy mockEcon = Mockito.mock(Economy.class);
        Mockito.when(mockEcon.isEnabled()).thenReturn(true);
        Mockito.when(mockEcon.has(any(OfflinePlayer.class), anyDouble())).thenReturn(true);
        Mockito.when(mockEcon.format(anyDouble())).thenAnswer(inv -> String.valueOf(inv.getArgument(0, Double.class)));
        Mockito.when(mockEcon.withdrawPlayer(any(OfflinePlayer.class), anyDouble())).thenAnswer(inv -> {
            double amt = inv.getArgument(1, Double.class);
            lastCharged.set(amt);
            return new EconomyResponse(amt, 100.0, EconomyResponse.ResponseType.SUCCESS, "");
        });
        Bukkit.getServicesManager().register(Economy.class, mockEcon, plugin, ServicePriority.Normal);

        PlayerMock player = server.addPlayer("PrecisionBuyer");
        player.setOp(false);
        player.setGameMode(GameMode.SURVIVAL);
        player.teleport(new Location(world, 0.5, 80.0, 0.5));

        // 3 * 0.1 使用 BigDecimal 精确为 0.3，无 0.30000000000000004 浮点噪声
        assertTrue(player.performCommand("flight buy 3"));
        assertEquals(0.3, lastCharged.get(), 1e-12);
        assertEquals(3.0, mod.getCachedRecord(player.getUniqueId()).orElseThrow().extraEnergy(), 1e-6);

        // 满容校验（extra=10/10）不再触发 withdrawPlayer
        assertTrue(player.performCommand("flight buy 7"));
        lastCharged.set(-1.0);
        assertTrue(player.performCommand("flight buy 1"));
        assertEquals(-1.0, lastCharged.get(), 1e-12, "Full extra capacity must reject before calling Vault");

        // 起飞/重开飞行必须清零旧免摔保护
        assertTrue(player.performCommand("flight"));
        player.setFlying(true);
        assertTrue(player.performCommand("flight")); // 空中关闭 -> 获得免摔保护
        assertTrue(mod.isFallProtected(player.getUniqueId()));
        assertTrue(player.performCommand("flight")); // 再次开启 -> 立即清除旧免摔保护
        assertFalse(mod.isFallProtected(player.getUniqueId()), "Re-enabling flight must clear previous fall protection");

        // 关服同步落盘验证：使用 manual 调度器，不推进挂起异步队列直接 disablePlugin -> 必须同步落入 SQLite
        MockBukkit.unmock();
        server = MockBukkit.mock();
        TestScheduler manualScheduler = TestScheduler.manual();
        fakeBus = new InMemoryBus("survival-1");
        YEssPlugin.setTestOverrides(new YEssPlugin.TestOverrides(manualScheduler, null, fakeBus, null));
        plugin = MockBukkit.load(YEssPlugin.class);
        manualScheduler.runPending();

        assertTrue(plugin.enableModuleAndSave(ModuleIds.FLIGHT));
        manualScheduler.runPending();
        FlightModule shutdownMod = flightModule();
        World sw = server.addSimpleWorld("shutdown_world");
        PlayerMock p = server.addPlayer("ShutdownFlyer");
        p.setOp(false);
        p.setGameMode(GameMode.SURVIVAL);
        p.teleport(new Location(sw, 0.5, 80.0, 0.5));
        manualScheduler.runPending();

        assertTrue(p.performCommand("flight"));
        manualScheduler.runPending();
        p.setFlying(true);
        shutdownMod.tickPlayerOnEntityThread(p, 55.0); // 内存变为 245，尚未到达定时刷盘

        File dbFile = new File(plugin.getDataFolder(), "yess.db");
        // 触发真实关服路径（plugin.isEnabled()==false -> disableAll -> onModuleDisable 同步落盘 -> storage.close()）
        Bukkit.getPluginManager().disablePlugin(plugin);

        // 直接用原生 JDBC 读取落盘后的 SQLite 文件，确认最后 55 秒消耗未丢失！
        try (java.sql.Connection conn = java.sql.DriverManager.getConnection("jdbc:sqlite:" + dbFile.getAbsolutePath());
             java.sql.PreparedStatement ps = conn.prepareStatement("SELECT daily_energy FROM yess_flight_energy WHERE player_uuid=?")) {
            ps.setString(1, p.getUniqueId().toString());
            try (java.sql.ResultSet rs = ps.executeQuery()) {
                assertTrue(rs.next(), "Shutdown sync flush must persist row before DB closes");
                assertEquals(245.0, rs.getDouble("daily_energy"), 1e-6);
            }
        }
    }

    // ==================== 10. 全部 20 个官方模块全启零命令冲突 ====================

    @Test
    void allTwentyOfficialModulesEnableSimultaneouslyWithZeroCommandConflicts() {
        assertEquals(20, ModuleIds.ALL.size());
        for (String id : ModuleIds.ALL) {
            assertTrue(plugin.enableModuleAndSave(id), "Module should enable with zero conflict: " + id);
        }
        assertEquals(20, plugin.moduleManager().getEnabledModules().size());
        assertTrue(plugin.ylib().getCommandManager().isRegistered("flight"));
        // player-utility 默认注册 /fly，flight 默认 features.fly-shortcut=false 零冲突共存
        assertTrue(plugin.ylib().getCommandManager().isRegistered("fly"));

        for (String id : ModuleIds.ALL) {
            assertTrue(plugin.disableModuleAndSave(id), "Module should disable cleanly: " + id);
        }
        assertEquals(0, plugin.moduleManager().getEnabledModules().size());
        assertFalse(plugin.ylib().getCommandManager().isRegistered("flight"));
    }

    @Test
    void commandsYmlSubcommandDisableSurvivesYessReload() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.FLIGHT));
        FlightModule mod = flightModule();
        PlayerMock player = server.addPlayer("BarToggleTester");
        player.setOp(false);
        player.setGameMode(GameMode.SURVIVAL);

        // 先修改磁盘上的 commands.yml 将 flight.subcommands.bar.enabled 设为 false
        java.io.File commandsFile = new java.io.File(plugin.getDataFolder(), "commands.yml");
        assertTrue(commandsFile.exists());
        org.bukkit.configuration.file.YamlConfiguration cmdYaml =
                org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(commandsFile);
        cmdYaml.set("flight.subcommands.bar.enabled", false);
        cmdYaml.save(commandsFile);

        // 执行全量重载（/yess reload 核心路径），验证不会把磁盘的 enabled: false 覆盖回 true 且 bar 子命令已禁用
        plugin.reloadCore();

        org.bukkit.configuration.file.YamlConfiguration reloadedYaml =
                org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(commandsFile);
        assertFalse(reloadedYaml.getBoolean("flight.subcommands.bar.enabled", true),
                "reloadCore must load updated commands.yml instead of overwriting enabled: false back to true");

        FlightConfig.DisplayMode beforeMode = mod.getCachedRecord(player.getUniqueId()).orElseThrow().barMode();
        player.performCommand("flight bar actionbar");
        FlightConfig.DisplayMode afterMode = mod.getCachedRecord(player.getUniqueId()).orElseThrow().barMode();
        assertEquals(beforeMode, afterMode, "Disabled subcommand 'bar' must not execute after reloadCore");
    }

    @Test
    void barToggleFeatureSwitchControlsCommandAndDisplayFallback() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.FLIGHT));
        FlightModule mod = flightModule();
        World world = server.addSimpleWorld("bar_toggle_world");
        PlayerMock player = server.addPlayer("BarFeatureTester");
        player.setOp(false);
        player.setGameMode(GameMode.SURVIVAL);
        player.teleport(new Location(world, 0.5, 64.0, 0.5));

        // 1. 默认 features.bar-toggle=true：可自由切换为 actionbar，隐藏 BossBar
        assertTrue(mod.config().features().barToggle());
        assertTrue(player.performCommand("flight"));
        player.setFlying(true);
        assertTrue(mod.displayManager().hasActiveBossBar(player.getUniqueId()));
        assertTrue(player.performCommand("flight bar actionbar"));
        assertEquals(FlightConfig.DisplayMode.ACTION_BAR, mod.getCachedRecord(player.getUniqueId()).orElseThrow().barMode());
        assertFalse(mod.displayManager().hasActiveBossBar(player.getUniqueId()));

        // 2. 在 modules/flight.yml 关闭 features.bar-toggle 并热重载 -> 注销 /flight bar，且展示统一回退至 display.default-mode (BOSS_BAR)
        mod.moduleConfig().set("features.bar-toggle", false);
        mod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.FLIGHT));
        assertFalse(mod.config().features().barToggle());
        assertTrue(mod.displayManager().hasActiveBossBar(player.getUniqueId()),
                "When features.bar-toggle is false, display should uniformly follow display.default-mode");

        player.performCommand("flight bar none");
        assertEquals(FlightConfig.DisplayMode.ACTION_BAR, mod.getCachedRecord(player.getUniqueId()).orElseThrow().barMode(),
                "Disabled /flight bar subcommand must not mutate stored barMode");

        // 3. 重新开启 features.bar-toggle 并热重载 -> 重新注册 /flight bar 且恢复生效
        mod.moduleConfig().set("features.bar-toggle", true);
        mod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.FLIGHT));
        assertTrue(mod.config().features().barToggle());
        assertFalse(mod.displayManager().hasActiveBossBar(player.getUniqueId()),
                "Re-enabling bar-toggle should restore the player's saved ACTION_BAR preference");

        assertTrue(player.performCommand("flight bar none"));
        assertEquals(FlightConfig.DisplayMode.NONE, mod.getCachedRecord(player.getUniqueId()).orElseThrow().barMode());
    }

    @Test
    void opInSurvivalBlockedInBlacklistedAndNoFlyWorldUnlessCreativeOrExplicitBypass() {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.FLIGHT));
        assertTrue(plugin.enableModuleAndSave(ModuleIds.WORLD));
        FlightModule flightMod = flightModule();
        WorldModule worldMod = (WorldModule) plugin.moduleManager().getModule(ModuleIds.WORLD).orElseThrow();

        World mainWorld = server.addSimpleWorld("world");
        World mxWorld = server.addSimpleWorld("worlds_mx1");

        flightMod.moduleConfig().set("features.fly-shortcut", true);
        flightMod.moduleConfig().set("worlds.mode", "HANDLE_ALL");
        flightMod.moduleConfig().set("worlds.blacklist", List.of("worlds_mx1"));
        flightMod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.FLIGHT));

        worldMod.moduleConfig().set("worlds.worlds_mx1.allow-fly", false);
        worldMod.moduleConfig().set("worlds.worlds_mx1.allow-elytra", false);
        worldMod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.WORLD));

        // 1. 生存模式 OP（无显式绕过权限）在 worlds_mx1 执行 /fly 与 /flight 均被禁止
        PlayerMock survivalOp = server.addPlayer("SurvivalOpFlight");
        survivalOp.setOp(true);
        survivalOp.setGameMode(GameMode.SURVIVAL);
        survivalOp.teleport(new Location(mxWorld, 0.5, 64.0, 0.5));

        assertTrue(survivalOp.performCommand("fly"));
        assertFalse(survivalOp.getAllowFlight(), "Survival OP must NOT bypass blacklisted/allow-fly=false world");
        assertTrue(survivalOp.performCommand("flight"));
        assertFalse(survivalOp.getAllowFlight());

        // 2. 在主世界开飞后切入 worlds_mx1 -> 生存 OP 同样被强制关飞
        survivalOp.teleport(new Location(mainWorld, 0.5, 64.0, 0.5));
        assertTrue(survivalOp.performCommand("fly"));
        assertTrue(survivalOp.getAllowFlight());
        survivalOp.setFlying(true);

        survivalOp.teleport(new Location(mxWorld, 0.5, 64.0, 0.5));
        Bukkit.getPluginManager().callEvent(new PlayerChangedWorldEvent(survivalOp, mainWorld));
        scheduler.tick(2);
        assertFalse(survivalOp.getAllowFlight(), "Survival OP entering worlds_mx1 must have flight disabled");
        assertFalse(flightMod.getCachedRecord(survivalOp.getUniqueId()).orElseThrow().flyEnabled());

        // 3. 创造模式下不受 FlightModule 禁飞干扰
        survivalOp.setGameMode(GameMode.CREATIVE);
        survivalOp.setAllowFlight(true);
        survivalOp.setFlying(true);
        flightMod.tickPlayerOnEntityThread(survivalOp, 5.0);
        assertTrue(survivalOp.getAllowFlight(), "Creative mode flight must remain untouched in worlds_mx1");

        // 4. 仅授予 yess.flight.bypass.world 但无 yess.world.bypass.fly -> 仍受 WorldModule allow-fly=false 拦截
        survivalOp.setGameMode(GameMode.SURVIVAL);
        survivalOp.setAllowFlight(false);
        survivalOp.addAttachment(plugin, FlightModule.PERM_BYPASS_WORLD, true);
        assertTrue(survivalOp.performCommand("fly"));
        assertFalse(survivalOp.getAllowFlight(), "WorldModule allow-fly=false must still block without yess.world.bypass.fly");

        // 5. 同时显式授予 yess.world.bypass.fly -> 生存 OP 可在 worlds_mx1 正常开启飞行
        survivalOp.addAttachment(plugin, WorldModule.PERM_BYPASS_FLY, true);
        assertTrue(survivalOp.performCommand("fly"));
        assertTrue(survivalOp.getAllowFlight(), "Explicit yess.flight.bypass.world + yess.world.bypass.fly must allow flight");

        // 6. 关闭 world 模块，验证仅 flight.yml blacklist 下无显式 yess.flight.bypass.world 的生存 OP 同样被拦截
        assertTrue(plugin.disableModuleAndSave(ModuleIds.WORLD));
        PlayerMock opBlacklistOnly = server.addPlayer("OpBlacklistOnly");
        opBlacklistOnly.setOp(true);
        opBlacklistOnly.setGameMode(GameMode.SURVIVAL);
        opBlacklistOnly.teleport(new Location(mxWorld, 0.5, 64.0, 0.5));
        assertTrue(opBlacklistOnly.performCommand("fly"));
        assertFalse(opBlacklistOnly.getAllowFlight(), "FlightModule blacklist alone must block Survival OP without explicit bypass");
    }

    private FlightModule flightModule() {
        return (FlightModule) plugin.moduleManager().getModule(ModuleIds.FLIGHT).orElseThrow();
    }

    private static final class MutableClock extends Clock {
        private volatile Instant instant;

        MutableClock(Instant initial) {
            this.instant = initial;
        }

        void setInstant(Instant next) {
            this.instant = next;
        }

        void advanceSeconds(long seconds) {
            this.instant = this.instant.plusSeconds(seconds);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return instant;
        }
    }

    private static final class InMemoryBus implements CrossServerBus {
        private final String serverId;
        private final Map<String, List<Consumer<BusMessage>>> listeners = new ConcurrentHashMap<>();
        private final List<String> publishedPayloads = new CopyOnWriteArrayList<>();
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
            publishedPayloads.add(payload);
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
