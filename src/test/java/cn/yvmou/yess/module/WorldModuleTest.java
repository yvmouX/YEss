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
import cn.yvmou.yess.module.spawn.SpawnModule;
import cn.yvmou.yess.module.spawn.SpawnRecord;
import cn.yvmou.yess.module.world.WorldActionExecutor;
import cn.yvmou.yess.module.world.WorldCatalog;
import cn.yvmou.yess.module.world.WorldCatalogEntry;
import cn.yvmou.yess.module.world.WorldGuiHolder;
import cn.yvmou.yess.module.world.WorldModule;
import cn.yvmou.yess.module.world.WorldRepository;
import cn.yvmou.yess.sync.CrossServerMessage;
import cn.yvmou.yess.sync.CrossServerService;
import cn.yvmou.yess.sync.TeleportOptions;
import com.destroystokyo.paper.event.player.PlayerElytraBoostEvent;
import com.destroystokyo.paper.event.player.PlayerPostRespawnEvent;
import com.google.gson.JsonArray;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.TextComponent;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Arrow;
import org.bukkit.entity.Firework;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Zombie;
import org.bukkit.event.entity.AreaEffectCloudApplyEvent;
import org.bukkit.event.entity.EntityCombustByEntityEvent;
import org.bukkit.event.entity.EntityCombustEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityToggleGlideEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryAction;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.player.PlayerToggleFlightEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.permissions.Permission;
import org.bukkit.permissions.PermissionDefault;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;
import org.mockito.Mockito;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WorldModuleTest {

    private ServerMock server;
    private TestScheduler scheduler;
    private InMemoryCrossServerBus fakeBus;
    private YEssPlugin plugin;
    private World mainWorld;
    private World resourceWorld;
    private World arenaWorld;

    @BeforeEach
    void setUp() {
        server = MockBukkit.mock();
        mainWorld = server.addSimpleWorld("world");
        resourceWorld = server.addSimpleWorld("world_resource");
        arenaWorld = server.addSimpleWorld("world_arena");
        prepareSafeSpot(mainWorld, 0, 64, 0);
        prepareSafeSpot(resourceWorld, 0, 64, 0);
        prepareSafeSpot(arenaWorld, 0, 64, 0);
        mainWorld.setSpawnLocation(0, 64, 0);
        resourceWorld.setSpawnLocation(0, 64, 0);
        arenaWorld.setSpawnLocation(0, 64, 0);

        scheduler = TestScheduler.immediate();
        fakeBus = new InMemoryCrossServerBus("survival-1");

        YEssPlugin.setTestOverrides(new YEssPlugin.TestOverrides(
                scheduler,
                null,
                fakeBus,
                null
        ));
        plugin = MockBukkit.load(YEssPlugin.class);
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
    // 1. 配置文件 UTF-8 无 BOM、默认关闭与停用零泄漏（含停用落库当前在线玩家）
    // =========================================================================

    @Test
    void worldResourceValidNoBomDefaultDisabledAndZeroLeakOnDisable() throws Exception {
        String path = "modules/world.yml";
        byte[] bytes;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(path)) {
            assertNotNull(in, "Missing modules/world.yml");
            bytes = in.readAllBytes();
        }
        assertTrue(bytes.length > 0);
        assertFalse(bytes.length >= 3 && (bytes[0] & 0xFF) == 0xEF
                && (bytes[1] & 0xFF) == 0xBB && (bytes[2] & 0xFF) == 0xBF, "world.yml must be UTF-8 without BOM");

        YamlConfiguration yaml;
        try (InputStream in = getClass().getClassLoader().getResourceAsStream(path);
             InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            yaml = YamlConfiguration.loadConfiguration(reader);
        }
        assertNotNull(yaml.getConfigurationSection("defaults"));
        assertNotNull(yaml.getConfigurationSection("worlds"));
        assertNotNull(yaml.getConfigurationSection("gui"));
        assertNotNull(yaml.getConfigurationSection("messages"));

        // 默认必须关闭，命令与 PAPI 未注册
        var modOpt = plugin.moduleManager().getModule(ModuleIds.WORLD);
        assertTrue(modOpt.isPresent(), "TeleportModuleGroup must register world module");
        assertFalse(modOpt.get().isEnabled(), "world module must default to disabled");
        assertFalse(plugin.ylib().getCommandManager().isRegistered("world"));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("worlds"));
        assertNull(plugin.placeholders().resolve(null, "world_alias"));
        assertNull(plugin.placeholders().resolve(null, "world_players_world"));
        assertNull(plugin.placeholders().resolve(null, "world_has_lastpos_world"));

        // 启用后验证命令与 PAPI 就绪
        assertTrue(plugin.enableModuleAndSave(ModuleIds.WORLD));
        WorldModule worldMod = (WorldModule) modOpt.get();
        assertTrue(plugin.ylib().getCommandManager().isRegistered("world"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("worlds"));

        PlayerMock alice = server.addPlayer("AliceDisableSave");
        prepareSafeSpot(mainWorld, 88, 72, -33);
        alice.teleport(new Location(mainWorld, 88.5, 72.0, -32.5, 45f, 10f));
        assertEquals("<green>主世界", plugin.placeholders().resolve(alice, "world_alias"));
        assertEquals("1", plugin.placeholders().resolve(alice, "world_players_world"));
        assertEquals("false", plugin.placeholders().resolve(alice, "world_has_lastpos_world"));

        // 停用模块：先保存当前在线玩家位置，再彻底卸载命令/PAPI/监听/跨服订阅
        assertTrue(plugin.disableModuleAndSave(ModuleIds.WORLD));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("world"));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("worlds"));
        assertNull(plugin.placeholders().resolve(alice, "world_alias"));
        assertNull(plugin.placeholders().resolve(alice, "world_players_world"));
        assertNull(plugin.placeholders().resolve(alice, "world_has_lastpos_world"));

        // 校验停用时已将 Alice 当前位置通过 storage().runAsync 持久化（未被 ModuleContext#cleanup 取消）
        Optional<WorldRepository.WorldLastLocationRecord> savedOnDisable =
                worldMod.repository().findLastLocation(alice.getUniqueId(), "survival-1", "world");
        assertTrue(savedOnDisable.isPresent(), "onModuleDisable must persist online player locations");
        assertEquals(88.5, savedOnDisable.get().location().x(), 1e-6);
        assertEquals(72.0, savedOnDisable.get().location().y(), 1e-6);
        assertEquals(-32.5, savedOnDisable.get().location().z(), 1e-6);

        // 停用后跨服目录同步消息不应被处理
        CrossServerMessage ignoredMsg = CrossServerMessage.builder("survival-2", ModuleIds.WORLD, WorldModule.ACTION_CATALOG_SYNC)
                .put("server", "survival-2")
                .put("worlds", new JsonArray())
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.WORLD), "survival-2", ignoredMsg.toJson());
        assertTrue(worldMod.catalog().getAllRemoteEntries().isEmpty(), "Disabled module must unsubscribe cross-server handlers");
    }

    // =========================================================================
    // 2. SQLite 三表迁移（world_last_locations / world_spawns / world_visits）与 CRUD
    // =========================================================================

    @Test
    void repositoryMigrationAndCrudForAllThreeTables() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.WORLD));
        WorldModule worldMod = (WorldModule) plugin.moduleManager().getModule(ModuleIds.WORLD).orElseThrow();
        WorldRepository repo = worldMod.repository();

        UUID playerId = UUID.randomUUID();
        ServerLocation locA = new ServerLocation("survival-1", "world", 12.5, 65.0, -24.5, 90f, 5f);
        ServerLocation locB = new ServerLocation("survival-2", "resource", 300.5, 70.0, 400.5, -45f, 0f);

        // 1. world_last_locations CRUD + 覆盖更新 + 大小写不敏感查询
        repo.upsertLastLocation(new WorldRepository.WorldLastLocationRecord(playerId, locA, 1000L));
        repo.upsertLastLocation(new WorldRepository.WorldLastLocationRecord(playerId, locB, 2000L));

        Optional<WorldRepository.WorldLastLocationRecord> loadedA = repo.findLastLocation(playerId, "SURVIVAL-1", "WORLD");
        assertTrue(loadedA.isPresent());
        assertEquals(locA, loadedA.get().location());

        ServerLocation locAUpdated = new ServerLocation("survival-1", "world", 99.5, 80.0, 11.5, 180f, -10f);
        repo.upsertLastLocation(new WorldRepository.WorldLastLocationRecord(playerId, locAUpdated, 3000L));
        assertEquals(99.5, repo.findLastLocation(playerId, "survival-1", "world").orElseThrow().location().x(), 1e-6);

        Map<String, WorldRepository.WorldLastLocationRecord> allForPlayer = repo.findAllLastLocationsByPlayer(playerId);
        assertEquals(2, allForPlayer.size());
        assertTrue(repo.deleteLastLocation(playerId, "survival-1", "world"));
        assertTrue(repo.findLastLocation(playerId, "survival-1", "world").isEmpty());
        assertEquals(1, repo.deleteAllLastLocationsByPlayer(playerId));
        assertTrue(repo.findAllLastLocationsByPlayer(playerId).isEmpty());

        // 2. world_spawns CRUD
        ServerLocation customSpawn = new ServerLocation("survival-1", "world_resource", 50.5, 68.0, 50.5, 180f, 0f);
        repo.upsertWorldSpawn(new WorldRepository.WorldSpawnRecord(customSpawn, 5000L));
        Optional<WorldRepository.WorldSpawnRecord> loadedSpawn = repo.findWorldSpawn("SURVIVAL-1", "WORLD_RESOURCE");
        assertTrue(loadedSpawn.isPresent());
        assertEquals(customSpawn, loadedSpawn.get().location());
        assertEquals(1, repo.findAllWorldSpawns().size());
        assertTrue(repo.deleteWorldSpawn("survival-1", "world_resource"));
        assertTrue(repo.findWorldSpawn("survival-1", "world_resource").isEmpty());

        // 3. world_visits 原子首次进入去重
        assertFalse(repo.hasVisited(playerId, "survival-1", "world_resource"));
        assertTrue(repo.tryMarkFirstVisit(playerId, "survival-1", "world_resource", 1000L),
                "First visit must return true");
        assertFalse(repo.tryMarkFirstVisit(playerId, "SURVIVAL-1", "WORLD_RESOURCE", 2000L),
                "Duplicate visit (even different casing) must return false");
        assertTrue(repo.hasVisited(playerId, "survival-1", "world_resource"));
        assertTrue(repo.findVisitedKeysByPlayer(playerId).contains("survival-1:world_resource"));
        assertTrue(repo.deleteVisit(playerId, "survival-1", "world_resource"));
        assertFalse(repo.hasVisited(playerId, "survival-1", "world_resource"));
    }

    // =========================================================================
    // 3. 离开坐标精准捕获（严防 PlayerChangedWorldEvent 坑）、自动回上次位置、--spawn、setspawn、lastpos、clearpos
    // =========================================================================

    @Test
    void lastLocationRecordingAutoReturnForceSpawnSetSpawnAndClearPos() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.WORLD));
        WorldModule worldMod = (WorldModule) plugin.moduleManager().getModule(ModuleIds.WORLD).orElseThrow();
        worldMod.moduleConfig().set("defaults.teleport.warmup-seconds", 0);
        worldMod.moduleConfig().set("defaults.teleport.cooldown-seconds", 0);
        worldMod.moduleConfig().set("worlds.world_resource.alias", "res");
        worldMod.moduleConfig().set("worlds.world_resource.display-name", "<gold>资源世界");
        worldMod.moduleConfig().set("worlds.world_resource.remember-last-location", true);
        worldMod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.WORLD));

        prepareSafeSpot(mainWorld, 123, 70, -45);
        prepareSafeSpot(mainWorld, 50, 68, 50);
        prepareSafeSpot(resourceWorld, 20, 66, 20);
        prepareSafeSpot(resourceWorld, 5, 64, 5);
        resourceWorld.setSpawnLocation(5, 64, 5);

        PlayerMock player = server.addPlayer("Explorer");
        player.setOp(true);
        Location startInMain = new Location(mainWorld, 123.5, 70.0, -44.5, 90f, 0f);
        player.teleport(startInMain);

        // 1. 触发跨世界 PlayerTeleportEvent -> 必须精准记录 event.getFrom()（mainWorld 123.5, 70, -44.5），绝不写入新世界坐标！
        Location destInResource = new Location(resourceWorld, 20.5, 66.0, 20.5, 0f, 0f);
        PlayerTeleportEvent tpEvent = new PlayerTeleportEvent(player, startInMain, destInResource, PlayerTeleportEvent.TeleportCause.PLUGIN);
        Bukkit.getPluginManager().callEvent(tpEvent);
        player.teleport(destInResource);
        // 再模拟触发 PlayerChangedWorldEvent（此时 player.getLocation() 已经在 resourceWorld！）
        Bukkit.getPluginManager().callEvent(new PlayerChangedWorldEvent(player, mainWorld));

        Optional<WorldRepository.WorldLastLocationRecord> savedMain =
                worldMod.repository().findLastLocation(player.getUniqueId(), "survival-1", "world");
        assertTrue(savedMain.isPresent(), "Departure from main world must be saved");
        assertEquals("world", savedMain.get().location().world());
        assertEquals(123.5, savedMain.get().location().x(), 1e-6, "Must capture pre-teleport from.x, not new world x");
        assertEquals(70.0, savedMain.get().location().y(), 1e-6);
        assertEquals(-44.5, savedMain.get().location().z(), 1e-6);
        assertEquals("true", plugin.placeholders().resolve(player, "world_has_lastpos_world"));
        assertEquals("true", plugin.placeholders().resolve(player, "world_has_lastpos_main"));

        // 2. 通过别名 /world main 传回主世界 -> 自动回到上次位置 (123.5, 70, -44.5)，并自动保存 resourceWorld 的 (20.5, 66, 20.5)
        assertTrue(player.performCommand("world main"));
        assertEquals("world", player.getLocation().getWorld().getName());
        assertEquals(123.5, player.getLocation().getX(), 1e-6);
        assertEquals(70.0, player.getLocation().getY(), 1e-6);

        Optional<WorldRepository.WorldLastLocationRecord> savedRes =
                worldMod.repository().findLastLocation(player.getUniqueId(), "survival-1", "world_resource");
        assertTrue(savedRes.isPresent(), "Leaving resourceWorld via /world must save its departure location");
        assertEquals(20.5, savedRes.get().location().x(), 1e-6);

        // 3. 在主世界 (50.5, 68, 50.5) 执行 /world setspawn -> 写入 world_spawns 并广播 world_spawn_sync
        player.teleport(new Location(mainWorld, 50.5, 68.0, 50.5, 180f, 0f));
        fakeBus.published.clear();
        assertTrue(player.performCommand("world setspawn"));
        assertTrue(worldMod.repository().findWorldSpawn("survival-1", "world").isPresent());
        assertTrue(fakeBus.published.stream().anyMatch(m -> m.channel.equals(CrossServerService.busChannelForModule(ModuleIds.WORLD))
                && m.payload.contains(WorldModule.ACTION_SPAWN_SYNC)));

        // 先切回资源世界（回到上次位置 20.5, 66, 20.5）
        assertTrue(player.performCommand("world res"));
        assertEquals("world_resource", player.getLocation().getWorld().getName());
        assertEquals(20.5, player.getLocation().getX(), 1e-6);

        // 4. 使用 --spawn 强制回主世界独立出生点 (50.5, 68, 50.5)，而非上次位置
        // 先把 main 的 lastpos 更新到一个不同点（在 setspawn 时已经离开过 main，所以现在 lastpos 是 50.5；先移动再测试）
        player.teleport(new Location(mainWorld, 123.5, 70.0, -44.5));
        assertTrue(player.performCommand("world res"));
        assertEquals(123.5, worldMod.repository().findLastLocation(player.getUniqueId(), "survival-1", "world")
                .orElseThrow().location().x(), 1e-6);

        assertTrue(player.performCommand("world main --spawn"));
        assertEquals("world", player.getLocation().getWorld().getName());
        assertEquals(50.5, player.getLocation().getX(), 1e-6, "--spawn must ignore last location and use world spawn");
        assertEquals(68.0, player.getLocation().getY(), 1e-6);

        // /world spawn res 同样强制回资源世界默认出生点 (5, 64, 5)
        assertTrue(player.performCommand("world spawn res"));
        assertEquals("world_resource", player.getLocation().getWorld().getName());
        assertEquals(5.0, player.getLocation().getX(), 1.0);

        // 5. /world lastpos 与 /world clearpos（单个与 all）
        drainMessages(player);
        assertTrue(player.performCommand("world lastpos main"));
        String lastPosMsg = nextPlain(player);
        assertNotNull(lastPosMsg);
        assertTrue(lastPosMsg.contains("survival-1:world"), "Expected lastpos output, got: " + lastPosMsg);

        fakeBus.published.clear();
        assertTrue(player.performCommand("world clearpos main"));
        assertTrue(worldMod.repository().findLastLocation(player.getUniqueId(), "survival-1", "world").isEmpty());
        assertEquals("false", plugin.placeholders().resolve(player, "world_has_lastpos_main"));
        assertTrue(fakeBus.published.stream().anyMatch(m -> m.payload.contains(WorldModule.ACTION_LASTPOS_SYNC)
                && m.payload.contains("\"deleted\":true")));

        assertTrue(player.performCommand("world clearpos all"));
        assertTrue(worldMod.repository().findAllLastLocationsByPlayer(player.getUniqueId()).isEmpty());

        // 6. PlayerQuitEvent 自动保存当前位置
        player.teleport(new Location(resourceWorld, 20.5, 66.0, 20.5));
        Bukkit.getPluginManager().callEvent(new PlayerQuitEvent(player, Component.empty(), PlayerQuitEvent.QuitReason.DISCONNECTED));
        Optional<WorldRepository.WorldLastLocationRecord> savedOnQuit =
                worldMod.repository().findLastLocation(player.getUniqueId(), "survival-1", "world_resource");
        assertTrue(savedOnQuit.isPresent(), "PlayerQuitEvent must persist current world location");
        assertEquals(20.5, savedOnQuit.get().location().x(), 1e-6);
    }

    // =========================================================================
    // 4. 跨服世界目录同步、server:world 与全局别名路由、跨服传送票据与跨服落地动作链
    // =========================================================================

    @Test
    void crossServerCatalogSyncAliasRoutingPendingTicketColdStartResolveAndLanding() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.WORLD));
        WorldModule worldMod = (WorldModule) plugin.moduleManager().getModule(ModuleIds.WORLD).orElseThrow();
        worldMod.moduleConfig().set("defaults.teleport.warmup-seconds", 0);
        worldMod.moduleConfig().set("defaults.teleport.cooldown-seconds", 0);
        worldMod.moduleConfig().set("worlds.world_resource.forced-gamemode", "ADVENTURE");
        worldMod.moduleConfig().set("worlds.world_resource.on-first-enter", List.of("[message] <gold>FIRST_LAND_%world%"));
        worldMod.moduleConfig().set("worlds.world_resource.on-enter", List.of("[message] <aqua>ENTER_LAND_%world%"));
        worldMod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.WORLD));

        // 1. 模拟远端节点 survival-2 广播世界目录
        ServerLocation remoteResSpawn = new ServerLocation("survival-2", "resource", 200.5, 65.0, -100.5, 0f, 0f);
        WorldCatalogEntry remoteEntry = new WorldCatalogEntry(
                "survival-2", "resource", "zy", "<gold>资源服采集区", "跨服资源世界",
                "DIAMOND_PICKAXE", "NORMAL", remoteResSpawn, 12, false, false, false, System.currentTimeMillis()
        );
        JsonArray remoteWorlds = new JsonArray();
        remoteWorlds.add(remoteEntry.toJsonObject());

        CrossServerMessage catalogMsg = CrossServerMessage.builder("survival-2", ModuleIds.WORLD, WorldModule.ACTION_CATALOG_SYNC)
                .put("server", "survival-2")
                .put("worlds", remoteWorlds)
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.WORLD), "survival-2", catalogMsg.toJson());

        // 验证 PAPI 与目标解析支持 server:world 与远端别名
        assertEquals("12", plugin.placeholders().resolve(null, "world_players_survival-2:resource"));
        assertEquals("12", plugin.placeholders().resolve(null, "world_players_zy"));

        Optional<WorldCatalog.ResolvedTarget> byColon = worldMod.resolveTarget("survival-2:resource");
        assertTrue(byColon.isPresent());
        assertFalse(byColon.get().local());
        assertEquals("survival-2", byColon.get().server());
        assertEquals("resource", byColon.get().world());

        Optional<WorldCatalog.ResolvedTarget> byAlias = worldMod.resolveTarget("zy");
        assertTrue(byAlias.isPresent());
        assertEquals("survival-2", byAlias.get().server());
        assertEquals("resource", byAlias.get().world());

        // 验证 Tab 补全包含本服、别名与远端 server:world
        PlayerMock traveler = server.addPlayer("CrossPlayer");
        List<String> suggestions = worldMod.catalog().suggestTargets(worldMod.collectVisibleEntries(traveler), worldMod.config(), "");
        assertTrue(suggestions.contains("world"));
        assertTrue(suggestions.contains("main"));
        assertTrue(suggestions.contains("survival-2:resource"));
        assertTrue(suggestions.contains("zy"));

        // 2. 跨服传送无上次记录 -> 写入指向远端出生点 (200.5, 65.0, -100.5) 的跨服票据
        assertTrue(traveler.performCommand("world survival-2:resource"));
        Optional<PendingTeleport> ticketSpawn = plugin.storage().claimPendingTeleport(
                traveler.getUniqueId(), "survival-2", System.currentTimeMillis());
        assertTrue(ticketSpawn.isPresent(), "Cross-server /world must create pending teleport ticket");
        assertEquals("resource", ticketSpawn.get().destination().world());
        assertEquals(200.5, ticketSpawn.get().destination().x(), 1e-6);
        assertEquals(-100.5, ticketSpawn.get().destination().z(), 1e-6);

        // 3. 若玩家在 (survival-2, resource) 有上次位置 -> /world zy 必须精准落地到上次位置！
        ServerLocation remoteLastPos = new ServerLocation("survival-2", "resource", 777.5, 80.0, 888.5, 90f, 0f);
        worldMod.repository().upsertLastLocation(new WorldRepository.WorldLastLocationRecord(
                traveler.getUniqueId(), remoteLastPos, System.currentTimeMillis()
        ));
        assertTrue(traveler.performCommand("world zy"));
        Optional<PendingTeleport> ticketLastPos = plugin.storage().claimPendingTeleport(
                traveler.getUniqueId(), "survival-2", System.currentTimeMillis());
        assertTrue(ticketLastPos.isPresent());
        assertEquals(777.5, ticketLastPos.get().destination().x(), 1e-6);
        assertEquals(888.5, ticketLastPos.get().destination().z(), 1e-6);

        // 4. /world zy --spawn -> 忽略上次位置，落地到远端出生点
        assertTrue(traveler.performCommand("world zy --spawn"));
        Optional<PendingTeleport> ticketForceSpawn = plugin.storage().claimPendingTeleport(
                traveler.getUniqueId(), "survival-2", System.currentTimeMillis());
        assertTrue(ticketForceSpawn.isPresent());
        assertEquals(200.5, ticketForceSpawn.get().destination().x(), 1e-6);

        // 5. 跨服冷启动兜底：目标服 survival-3 未同步目录 -> 发起 world_spawn_resolve_req 并按响应写入票据
        fakeBus.published.clear();
        assertTrue(traveler.performCommand("world survival-3:cold_world"));
        PublishedMessage resolveReq = fakeBus.published.stream()
                .filter(m -> m.payload.contains(WorldModule.ACTION_SPAWN_RESOLVE_REQ))
                .findFirst()
                .orElse(null);
        assertNotNull(resolveReq, "Cold-start cross-server world must emit world_spawn_resolve_req");
        CrossServerMessage reqParsed = CrossServerMessage.fromJson(resolveReq.payload);
        String queryId = reqParsed.getString("queryId");
        assertNotNull(queryId);

        ServerLocation coldSpawn = new ServerLocation("survival-3", "cold_world", 10.5, 70.0, 10.5, 0f, 0f);
        CrossServerMessage resolveRes = CrossServerMessage.builder("survival-3", ModuleIds.WORLD, WorldModule.ACTION_SPAWN_RESOLVE_RES)
                .targetServer("survival-1")
                .put("queryId", queryId)
                .put("found", true)
                .put("location", coldSpawn)
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.WORLD), "survival-3", resolveRes.toJson());

        Optional<PendingTeleport> ticketCold = plugin.storage().claimPendingTeleport(
                traveler.getUniqueId(), "survival-3", System.currentTimeMillis());
        assertTrue(ticketCold.isPresent(), "Resolved cold-start remote world must create pending teleport ticket");
        assertEquals(10.5, ticketCold.get().destination().x(), 1e-6);

        // 6. 跨服落地到本服 world_resource：触发规则 + on-first-enter + on-enter，且不污染默认世界已有上次位置！
        prepareSafeSpot(resourceWorld, 40, 70, 40);
        UUID incomingUuid = UUID.randomUUID();
        ServerLocation preservedMainPos = new ServerLocation("survival-1", "world", 555.5, 72.0, -555.5, 0f, 0f);
        worldMod.repository().upsertLastLocation(new WorldRepository.WorldLastLocationRecord(
                incomingUuid, preservedMainPos, System.currentTimeMillis()
        ));
        long now = System.currentTimeMillis();
        plugin.storage().savePendingTeleport(new PendingTeleport(
                incomingUuid,
                new ServerLocation("survival-1", "world_resource", 40.5, 70.0, 40.5, 0f, 0f),
                "world:survival-1:world_resource",
                now,
                now + 30_000L
        ));

        PlayerMock incoming = new PlayerMock(server, "IncomingHero", incomingUuid);
        incoming.setGameMode(GameMode.SURVIVAL);
        server.addPlayer(incoming);
        // 推进 5 tick（2 tick 跨服落地 + 4 tick 登录检测）
        scheduler.tick(5);

        assertEquals("world_resource", incoming.getLocation().getWorld().getName());
        assertEquals(40.5, incoming.getLocation().getX(), 1e-6);
        assertEquals(GameMode.ADVENTURE, incoming.getGameMode(), "Cross-server landing must enforce target world gamemode");

        List<String> landedMessages = drainAllPlain(incoming);
        assertEquals(1L, landedMessages.stream().filter(s -> s.contains("FIRST_LAND_world_resource")).count(),
                "on-first-enter must fire exactly once on cross-server landing, got: " + landedMessages);
        assertEquals(1L, landedMessages.stream().filter(s -> s.contains("ENTER_LAND_world_resource")).count(),
                "on-enter must fire exactly once on cross-server landing, got: " + landedMessages);

        // 确认默认世界原有坐标 (555.5, 72, -555.5) 未被跨服瞬态登录覆盖！
        WorldRepository.WorldLastLocationRecord stillPreserved =
                worldMod.repository().findLastLocation(incomingUuid, "survival-1", "world").orElseThrow();
        assertEquals(555.5, stillPreserved.location().x(), 1e-6,
                "Cross-server transient join spawn must NOT overwrite existing last location in default world");
    }

    // =========================================================================
    // 5. 动作链解析、变量替换与首次进入去重
    // =========================================================================

    @Test
    void actionChainParsingVariablesDelayedExecutionAndFirstEnterDedup() throws Exception {
        // 1. 静态语法解析单元测试
        WorldActionExecutor.ParsedAction delayColon = WorldActionExecutor.parseLine("[delay:20]");
        assertNotNull(delayColon);
        assertEquals(WorldActionExecutor.ActionType.DELAY, delayColon.type());
        assertEquals(20L, delayColon.inlineDelayTicks());

        WorldActionExecutor.ParsedAction inlineDelayMsg = WorldActionExecutor.parseLine("[delay:15] [message] <green>Hi %player%");
        assertNotNull(inlineDelayMsg);
        assertEquals(WorldActionExecutor.ActionType.MESSAGE, inlineDelayMsg.type());
        assertEquals(15L, inlineDelayMsg.inlineDelayTicks());
        assertEquals("<green>Hi %player%", inlineDelayMsg.body());

        WorldActionExecutor.ParsedTitle titleSpec = WorldActionExecutor.parseTitleBody("<gold>主标题|<gray>副标题|5|30|10");
        assertEquals("<gold>主标题", titleSpec.title());
        assertEquals("<gray>副标题", titleSpec.subtitle());
        assertEquals(5, titleSpec.fadeInTicks());
        assertEquals(30, titleSpec.stayTicks());
        assertEquals(10, titleSpec.fadeOutTicks());

        WorldActionExecutor.ParsedSound soundSpec = WorldActionExecutor.parseSoundBody("entity.player.levelup 0.9 1.3");
        assertNotNull(soundSpec);
        assertEquals("entity.player.levelup", soundSpec.soundKey());
        assertEquals(0.9f, soundSpec.volume(), 1e-4f);
        assertEquals(1.3f, soundSpec.pitch(), 1e-4f);

        // 2. 变量替换与内部 %yess_*% 占位符展开
        UUID uid = UUID.randomUUID();
        WorldActionExecutor.ActionContext ctx = new WorldActionExecutor.ActionContext(
                "Steve", uid, "world_arena", "竞技场", "survival-1", "world"
        );
        String expanded = WorldActionExecutor.applyVariables(
                "%player%|%uuid%|%world%|%world_alias%|%server%|%from_world%|%yess_server_id%",
                ctx, null, plugin.placeholders()
        );
        assertEquals("Steve|" + uid + "|world_arena|竞技场|survival-1|world|survival-1", expanded);

        // 3. 端到端进出世界动作链与首次进入去重
        assertTrue(plugin.enableModuleAndSave(ModuleIds.WORLD));
        WorldModule worldMod = (WorldModule) plugin.moduleManager().getModule(ModuleIds.WORLD).orElseThrow();
        worldMod.moduleConfig().set("worlds.world_arena.alias", "arena");
        worldMod.moduleConfig().set("worlds.world_arena.on-first-enter", List.of(
                "[message] <gold>FIRST_%player%_%world_alias%",
                "[sound] entity.player.levelup 1.0 1.2"
        ));
        worldMod.moduleConfig().set("worlds.world_arena.on-enter", List.of(
                "[message] <aqua>ENTER_%from_world%_TO_%world%",
                "[actionbar] <green>AB_%world%",
                "[title] <gold>T_%world%|<gray>S_%player%|5|20|5",
                "[delay:10]",
                "[message] <yellow>DELAYED_%player%"
        ));
        worldMod.moduleConfig().set("worlds.world_arena.on-leave", List.of(
                "[message] <gray>LEAVE_%world%"
        ));
        worldMod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.WORLD));

        PlayerMock actor = server.addPlayer("ChainTester");
        actor.teleport(new Location(mainWorld, 0.5, 64.0, 0.5));
        scheduler.tick(5);
        drainMessages(actor);

        // 首次进入 world_arena
        actor.teleport(new Location(arenaWorld, 0.5, 64.0, 0.5));
        Bukkit.getPluginManager().callEvent(new PlayerChangedWorldEvent(actor, mainWorld));

        List<String> immediate = drainAllPlain(actor);
        assertTrue(immediate.stream().anyMatch(s -> s.contains("FIRST_ChainTester_arena")),
                "First enter must fire on-first-enter, got: " + immediate);
        assertTrue(immediate.stream().anyMatch(s -> s.contains("ENTER_world_TO_world_arena")),
                "First enter must fire on-enter, got: " + immediate);
        assertFalse(immediate.stream().anyMatch(s -> s.contains("DELAYED_ChainTester")),
                "Delayed action must not fire before delay ticks");
        assertTrue(actor.getHeardSounds().stream().anyMatch(s -> s.getSound().contains("player.levelup")),
                "Sound action must play configured sound");

        // 推进 10 tick 触发延迟动作
        scheduler.tick(10);
        List<String> delayed = drainAllPlain(actor);
        assertTrue(delayed.stream().anyMatch(s -> s.contains("DELAYED_ChainTester")),
                "Delayed action must fire after 10 ticks, got: " + delayed);

        // 离开 world_arena -> 触发 on-leave
        actor.teleport(new Location(mainWorld, 0.5, 64.0, 0.5));
        Bukkit.getPluginManager().callEvent(new PlayerChangedWorldEvent(actor, arenaWorld));
        List<String> leftMsgs = drainAllPlain(actor);
        assertTrue(leftMsgs.stream().anyMatch(s -> s.contains("LEAVE_world_arena")),
                "Leaving world must fire on-leave, got: " + leftMsgs);

        // 再次进入 world_arena -> 仅触发 on-enter，不再触发 on-first-enter！
        actor.teleport(new Location(arenaWorld, 0.5, 64.0, 0.5));
        Bukkit.getPluginManager().callEvent(new PlayerChangedWorldEvent(actor, mainWorld));
        List<String> secondEnter = drainAllPlain(actor);
        assertFalse(secondEnter.stream().anyMatch(s -> s.contains("FIRST_ChainTester_arena")),
                "on-first-enter must NOT fire a second time, got: " + secondEnter);
        assertTrue(secondEnter.stream().anyMatch(s -> s.contains("ENTER_world_TO_world_arena")),
                "on-enter must fire on re-entry, got: " + secondEnter);
    }

    // =========================================================================
    // 6. 世界级规则（强制模式、禁飞、准入权限、禁用命令、禁 PvP/投射物、禁伤害、禁饥饿）
    // =========================================================================

    @Test
    void worldRulesEnforcedAndRespectBypassPermissions() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.WORLD));
        WorldModule worldMod = (WorldModule) plugin.moduleManager().getModule(ModuleIds.WORLD).orElseThrow();
        worldMod.moduleConfig().set("worlds.world_arena.alias", "vip_arena");
        worldMod.moduleConfig().set("worlds.world_arena.require-permission", true);
        worldMod.moduleConfig().set("worlds.world_arena.forced-gamemode", "ADVENTURE");
        worldMod.moduleConfig().set("worlds.world_arena.allow-fly", false);
        worldMod.moduleConfig().set("worlds.world_arena.pvp", false);
        worldMod.moduleConfig().set("worlds.world_arena.disable-hunger", true);
        worldMod.moduleConfig().set("worlds.world_arena.disable-damage", false);
        worldMod.moduleConfig().set("worlds.world_arena.blocked-commands", List.of("sethome", "warp shop"));
        worldMod.moduleConfig().set("worlds.world_resource.disable-damage", true);
        worldMod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.WORLD));

        PlayerMock guest = server.addPlayer("RuleGuest");
        guest.setOp(false);
        guest.setGameMode(GameMode.SURVIVAL);
        guest.teleport(new Location(mainWorld, 0.5, 64.0, 0.5));

        // 1. 准入权限拦截（无权限 -> PlayerTeleportEvent 被取消；授予别名权限后放行）
        PlayerTeleportEvent deniedTp = new PlayerTeleportEvent(
                guest, new Location(mainWorld, 0.5, 64.0, 0.5),
                new Location(arenaWorld, 0.5, 64.0, 0.5),
                PlayerTeleportEvent.TeleportCause.PLUGIN
        );
        Bukkit.getPluginManager().callEvent(deniedTp);
        assertTrue(deniedTp.isCancelled(), "Cross-world teleport without access permission must be cancelled");

        guest.addAttachment(plugin, "yess.world.access.vip_arena", true);
        PlayerTeleportEvent allowedTp = new PlayerTeleportEvent(
                guest, new Location(mainWorld, 0.5, 64.0, 0.5),
                new Location(arenaWorld, 0.5, 64.0, 0.5),
                PlayerTeleportEvent.TeleportCause.PLUGIN
        );
        Bukkit.getPluginManager().callEvent(allowedTp);
        assertFalse(allowedTp.isCancelled(), "Player with yess.world.access.<alias> must be allowed");

        // 2. 强制游戏模式 + 禁止飞行（进入时自动切 ADVENTURE 且取消飞行；尝试起飞也被拦截）
        guest.setAllowFlight(true);
        guest.setFlying(true);
        guest.teleport(new Location(arenaWorld, 0.5, 64.0, 0.5));
        Bukkit.getPluginManager().callEvent(new PlayerChangedWorldEvent(guest, mainWorld));
        assertEquals(GameMode.ADVENTURE, guest.getGameMode());
        assertFalse(guest.isFlying());
        assertFalse(guest.getAllowFlight());

        PlayerToggleFlightEvent flyAttempt = new PlayerToggleFlightEvent(guest, true);
        Bukkit.getPluginManager().callEvent(flyAttempt);
        assertTrue(flyAttempt.isCancelled(), "Flight toggle must be cancelled in allow-fly: false world");

        // 拥有绕过权限的玩家跳过强制模式与禁飞
        PlayerMock vip = server.addPlayer("BypassVip");
        vip.setOp(false);
        vip.setGameMode(GameMode.SURVIVAL);
        vip.setAllowFlight(true);
        vip.setFlying(true);
        vip.addAttachment(plugin, WorldModule.PERM_BYPASS_GAMEMODE, true);
        vip.addAttachment(plugin, WorldModule.PERM_BYPASS_FLY, true);
        vip.addAttachment(plugin, WorldModule.PERM_BYPASS_COMMANDS, true);
        vip.addAttachment(plugin, WorldModule.PERM_ACCESS_ALL, true);
        vip.teleport(new Location(arenaWorld, 0.5, 64.0, 0.5));
        Bukkit.getPluginManager().callEvent(new PlayerChangedWorldEvent(vip, mainWorld));
        assertEquals(GameMode.SURVIVAL, vip.getGameMode());
        assertTrue(vip.isFlying());

        // 3. 禁用命令（含命名空间绕过拦截、多词命令拦截与权限绕过）
        PlayerCommandPreprocessEvent blocked1 = new PlayerCommandPreprocessEvent(guest, "/sethome base");
        Bukkit.getPluginManager().callEvent(blocked1);
        assertTrue(blocked1.isCancelled());

        PlayerCommandPreprocessEvent blockedNamespaced = new PlayerCommandPreprocessEvent(guest, "/essentials:sethome base");
        Bukkit.getPluginManager().callEvent(blockedNamespaced);
        assertTrue(blockedNamespaced.isCancelled(), "Namespaced plugin:cmd bypass must also be blocked");

        PlayerCommandPreprocessEvent blockedMulti = new PlayerCommandPreprocessEvent(guest, "/warp shop");
        Bukkit.getPluginManager().callEvent(blockedMulti);
        assertTrue(blockedMulti.isCancelled());

        PlayerCommandPreprocessEvent allowedCmd = new PlayerCommandPreprocessEvent(guest, "/warp spawn");
        Bukkit.getPluginManager().callEvent(allowedCmd);
        assertFalse(allowedCmd.isCancelled());

        PlayerCommandPreprocessEvent bypassCmd = new PlayerCommandPreprocessEvent(vip, "/sethome base");
        Bukkit.getPluginManager().callEvent(bypassCmd);
        assertFalse(bypassCmd.isCancelled(), "yess.world.bypass.commands must bypass blocked commands");

        // 4. 禁 PvP（直击与投射物均拦截，非玩家怪物攻击放行）
        @SuppressWarnings("removal")
        EntityDamageByEntityEvent meleePvp = new EntityDamageByEntityEvent(
                vip, guest, EntityDamageEvent.DamageCause.ENTITY_ATTACK, 5.0
        );
        Bukkit.getPluginManager().callEvent(meleePvp);
        assertTrue(meleePvp.isCancelled(), "Melee PvP must be cancelled when pvp=false");

        Arrow arrow = Mockito.mock(Arrow.class);
        Mockito.when(arrow.getShooter()).thenReturn(vip);
        @SuppressWarnings("removal")
        EntityDamageByEntityEvent arrowPvp = new EntityDamageByEntityEvent(
                arrow, guest, EntityDamageEvent.DamageCause.PROJECTILE, 4.0
        );
        Bukkit.getPluginManager().callEvent(arrowPvp);
        assertTrue(arrowPvp.isCancelled(), "Projectile PvP must be cancelled when pvp=false");

        Zombie zombie = Mockito.mock(Zombie.class);
        @SuppressWarnings("removal")
        EntityDamageByEntityEvent pveDamage = new EntityDamageByEntityEvent(
                zombie, guest, EntityDamageEvent.DamageCause.ENTITY_ATTACK, 3.0
        );
        Bukkit.getPluginManager().callEvent(pveDamage);
        assertFalse(pveDamage.isCancelled(), "PvE damage must remain allowed when disable-damage=false");

        // 5. 禁饥饿（仅拦截饥饿值下降，放行进食恢复）
        guest.setFoodLevel(20);
        FoodLevelChangeEvent hungerLoss = new FoodLevelChangeEvent(guest, 17);
        Bukkit.getPluginManager().callEvent(hungerLoss);
        assertTrue(hungerLoss.isCancelled(), "Hunger loss must be cancelled when disable-hunger=true");

        guest.setFoodLevel(14);
        FoodLevelChangeEvent hungerGain = new FoodLevelChangeEvent(guest, 20);
        Bukkit.getPluginManager().callEvent(hungerGain);
        assertFalse(hungerGain.isCancelled(), "Food restoration should remain allowed");

        // 6. 禁所有伤害（disable-damage: true）
        guest.teleport(new Location(resourceWorld, 0.5, 64.0, 0.5));
        @SuppressWarnings("removal")
        EntityDamageEvent fallDamage = new EntityDamageEvent(guest, EntityDamageEvent.DamageCause.FALL, 6.0);
        Bukkit.getPluginManager().callEvent(fallDamage);
        assertTrue(fallDamage.isCancelled(), "All player damage must be cancelled when disable-damage=true");
    }

    // =========================================================================
    // 7. 可视化箱子 GUI（左键上次位置 / 右键出生点 / 点击保护）与 /world tp 他人
    // =========================================================================

    @Test
    void worldGuiOpensClicksTeleportAndAdminTpOther() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.WORLD));
        WorldModule worldMod = (WorldModule) plugin.moduleManager().getModule(ModuleIds.WORLD).orElseThrow();
        worldMod.moduleConfig().set("defaults.teleport.warmup-seconds", 0);
        worldMod.moduleConfig().set("defaults.teleport.cooldown-seconds", 0);
        worldMod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.WORLD));

        prepareSafeSpot(resourceWorld, 33, 68, 33);
        prepareSafeSpot(resourceWorld, 10, 65, 10);
        worldMod.repository().upsertWorldSpawn(new WorldRepository.WorldSpawnRecord(
                new ServerLocation("survival-1", "world_resource", 10.5, 65.0, 10.5, 0f, 0f),
                System.currentTimeMillis()
        ));
        assertTrue(plugin.reloadSingleModule(ModuleIds.WORLD));

        PlayerMock player = server.addPlayer("GuiPlayer");
        player.teleport(new Location(mainWorld, 0.5, 64.0, 0.5));
        worldMod.repository().upsertLastLocation(new WorldRepository.WorldLastLocationRecord(
                player.getUniqueId(),
                new ServerLocation("survival-1", "world_resource", 33.5, 68.0, 33.5, 0f, 0f),
                System.currentTimeMillis()
        ));

        // 打开 /world gui，确认独立 WorldGuiHolder 并找到 world_resource 槽位
        assertTrue(player.performCommand("world gui"));
        InventoryView openView = player.getOpenInventory();
        assertNotNull(openView);
        Inventory topInv = openView.getTopInventory();
        assertTrue(topInv.getHolder() instanceof WorldGuiHolder, "Top inventory must use WorldGuiHolder");
        WorldGuiHolder holder = (WorldGuiHolder) topInv.getHolder();

        int resSlot = -1;
        for (Map.Entry<Integer, WorldCatalogEntry> e : holder.slotEntries().entrySet()) {
            if ("world_resource".equals(e.getValue().world())) {
                resSlot = e.getKey();
                break;
            }
        }
        assertTrue(resSlot >= 0, "world_resource should appear in GUI");

        // 左键点击 -> 取消物品拿取并传送至上次位置 (33.5, 68, 33.5)
        InventoryClickEvent leftClick = new InventoryClickEvent(
                openView, InventoryType.SlotType.CONTAINER, resSlot, ClickType.LEFT, InventoryAction.PICKUP_ALL
        );
        Bukkit.getPluginManager().callEvent(leftClick);
        assertTrue(leftClick.isCancelled(), "GUI click must be cancelled to prevent item theft");
        assertEquals("world_resource", player.getLocation().getWorld().getName());
        assertEquals(33.5, player.getLocation().getX(), 1e-6, "Left-click should teleport to last location");

        // 再次打开 GUI 右键点击 -> 强制传送至世界独立出生点 (10.5, 65, 10.5)
        assertTrue(player.performCommand("world gui"));
        InventoryView view2 = player.getOpenInventory();
        InventoryClickEvent rightClick = new InventoryClickEvent(
                view2, InventoryType.SlotType.CONTAINER, resSlot, ClickType.RIGHT, InventoryAction.PICKUP_HALF
        );
        Bukkit.getPluginManager().callEvent(rightClick);
        assertTrue(rightClick.isCancelled());
        assertEquals(10.5, player.getLocation().getX(), 1e-6, "Right-click should force teleport to world spawn");

        // 管理员 /world tp <target> <otherPlayer>
        PlayerMock admin = server.addPlayer("WorldAdmin");
        admin.setOp(true);
        assertTrue(admin.performCommand("world tp world_arena GuiPlayer"));
        assertEquals("world_arena", player.getLocation().getWorld().getName());

        // /world tp <target> <remotePlayer> -> 向远端发送 world_force_tp
        UUID remoteId = UUID.randomUUID();
        CrossServerMessage remoteJoin = CrossServerMessage.builder("survival-2", CrossServerService.CORE_MODULE, "player_join")
                .put("uuid", remoteId)
                .put("name", "RemoteBob")
                .put("server", "survival-2")
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(CrossServerService.CORE_MODULE), "survival-2", remoteJoin.toJson());

        fakeBus.published.clear();
        assertTrue(admin.performCommand("world tp world_arena RemoteBob"));
        assertTrue(fakeBus.published.stream().anyMatch(m -> m.channel.equals(CrossServerService.busChannelForModule(ModuleIds.WORLD))
                && m.payload.contains(WorldModule.ACTION_FORCE_TP)
                && m.payload.contains(remoteId.toString())));
    }

    // =========================================================================
    // 8. 延迟调度器下停用落库不被 ModuleContext#cleanup 取消
    // =========================================================================

    @Test
    void disableLastLocationSaveSurvivesContextCleanupUnderManualScheduler() throws Exception {
        // 切至手动延迟调度器模拟真实 Folia/Paper 异步执行顺序
        MockBukkit.unmock();
        server = MockBukkit.mock();
        mainWorld = server.addSimpleWorld("world");
        prepareSafeSpot(mainWorld, 77, 70, 88);
        TestScheduler manual = TestScheduler.manual();
        InMemoryCrossServerBus bus = new InMemoryCrossServerBus("survival-1");
        YEssPlugin.setTestOverrides(new YEssPlugin.TestOverrides(manual, null, bus, null));
        plugin = MockBukkit.load(YEssPlugin.class);
        manual.runPending();

        assertTrue(plugin.enableModuleAndSave(ModuleIds.WORLD));
        manual.runPending();
        WorldModule worldMod = (WorldModule) plugin.moduleManager().getModule(ModuleIds.WORLD).orElseThrow();

        PlayerMock player = server.addPlayer("DeferredHero");
        player.teleport(new Location(mainWorld, 77.5, 70.0, 88.5, 120f, 0f));
        manual.runPending();

        // 停用模块（此时 ModuleContext#cleanup 会立刻取消所有挂在 ModuleContext 上的任务）
        assertTrue(plugin.disableModuleAndSave(ModuleIds.WORLD));
        // 随后驱动插件级 scheduler 队列执行
        manual.runPending();

        Optional<WorldRepository.WorldLastLocationRecord> saved =
                worldMod.repository().findLastLocation(player.getUniqueId(), "survival-1", "world");
        assertTrue(saved.isPresent(), "onModuleDisable save task must survive ModuleContext#cleanup()");
        assertEquals(77.5, saved.get().location().x(), 1e-6);
        assertEquals(88.5, saved.get().location().z(), 1e-6);
    }

    // =========================================================================
    // 9. 跨服落地到默认同名世界（不触发 PlayerChangedWorldEvent）与黑名单世界跳过记录
    // =========================================================================

    @Test
    void crossServerLandingIntoDefaultWorldTriggersEnterOnceAndBlacklistSkipsSave() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.WORLD));
        WorldModule worldMod = (WorldModule) plugin.moduleManager().getModule(ModuleIds.WORLD).orElseThrow();
        worldMod.moduleConfig().set("last-location-blacklist", List.of("world_arena"));
        worldMod.moduleConfig().set("worlds.world_resource.remember-last-location", false);
        worldMod.moduleConfig().set("worlds.world.forced-gamemode", "ADVENTURE");
        worldMod.moduleConfig().set("worlds.world.on-first-enter", List.of("[message] <gold>DEFAULT_WORLD_FIRST"));
        worldMod.moduleConfig().set("worlds.world.on-enter", List.of("[message] <aqua>DEFAULT_WORLD_ENTER"));
        worldMod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.WORLD));

        // 1. 跨服落地到本服默认世界 world (PlayerChangedWorldEvent 不会触发，由 PostTeleportHook 兜底精确触发一次)
        prepareSafeSpot(mainWorld, 66, 70, 66);
        UUID incomingUuid = UUID.randomUUID();
        long now = System.currentTimeMillis();
        plugin.storage().savePendingTeleport(new PendingTeleport(
                incomingUuid,
                new ServerLocation("survival-1", "world", 66.5, 70.0, 66.5, 0f, 0f),
                "world:survival-1:world",
                now,
                now + 30_000L
        ));
        PlayerMock incoming = new PlayerMock(server, "SameWorldLand", incomingUuid);
        incoming.setGameMode(GameMode.SURVIVAL);
        server.addPlayer(incoming);
        scheduler.tick(5);

        assertEquals(66.5, incoming.getLocation().getX(), 1e-6);
        assertEquals(GameMode.ADVENTURE, incoming.getGameMode());
        List<String> msgs = drainAllPlain(incoming);
        assertEquals(1L, msgs.stream().filter(s -> s.contains("DEFAULT_WORLD_FIRST")).count(),
                "on-first-enter must fire once even when cross-server landing targets default world, got: " + msgs);
        assertEquals(1L, msgs.stream().filter(s -> s.contains("DEFAULT_WORLD_ENTER")).count(),
                "on-enter must fire once even when cross-server landing targets default world, got: " + msgs);

        // 2. 黑名单世界 world_arena 与 remember-last-location=false 世界 world_resource 不应保存上次位置
        PlayerMock p = server.addPlayer("BlacklistTester");
        Location arenaLoc = new Location(arenaWorld, 15.5, 64.0, 15.5);
        Location resLoc = new Location(resourceWorld, 25.5, 64.0, 25.5);
        Location mainLoc = new Location(mainWorld, 0.5, 64.0, 0.5);

        p.teleport(arenaLoc);
        Bukkit.getPluginManager().callEvent(new PlayerTeleportEvent(p, arenaLoc, resLoc, PlayerTeleportEvent.TeleportCause.PLUGIN));
        p.teleport(resLoc);
        Bukkit.getPluginManager().callEvent(new PlayerTeleportEvent(p, resLoc, mainLoc, PlayerTeleportEvent.TeleportCause.PLUGIN));

        assertTrue(worldMod.repository().findLastLocation(p.getUniqueId(), "survival-1", "world_arena").isEmpty(),
                "Blacklisted world must not record last location");
        assertTrue(worldMod.repository().findLastLocation(p.getUniqueId(), "survival-1", "world_resource").isEmpty(),
                "World with remember-last-location=false must not record last location");
    }

    // =========================================================================
    // 10. 全部 20 个官方模块同时启停零命令冲突校验
    // =========================================================================

    @Test
    void allTwentyModulesEnableSimultaneouslyWithZeroCommandConflicts() {
        assertEquals(20, ModuleIds.ALL.size());
        for (String id : ModuleIds.ALL) {
            assertTrue(plugin.enableModuleAndSave(id), "Should enable module without conflict: " + id);
        }
        assertEquals(20, plugin.moduleManager().getEnabledModules().size());
        assertTrue(plugin.ylib().getCommandManager().isRegistered("world"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("worlds"));

        for (String id : ModuleIds.ALL) {
            assertTrue(plugin.disableModuleAndSave(id), "Should disable module cleanly: " + id);
        }
        assertEquals(0, plugin.moduleManager().getEnabledModules().size());
        assertFalse(plugin.ylib().getCommandManager().isRegistered("world"));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("worlds"));
    }

    // =========================================================================
    // 11. 回归测试：延迟 [console] 实体线程展开 + 离线中止 + 离服立即 [console]
    // =========================================================================

    @Test
    void delayedConsoleActionAbortsWhenOfflineAndUsesEntityThenGlobalThread() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.WORLD));
        WorldModule worldMod = (WorldModule) plugin.moduleManager().getModule(ModuleIds.WORLD).orElseThrow();

        List<String> executedConsoleCmds = new CopyOnWriteArrayList<>();
        server.getCommandMap().register("testprobe", new Command("probe") {
            @Override
            public boolean execute(@NotNull CommandSender sender, @NotNull String label, @NotNull String[] args) {
                executedConsoleCmds.add(String.join(" ", args));
                return true;
            }
        });

        worldMod.moduleConfig().set("rules.trigger-leave-on-quit", true);
        worldMod.moduleConfig().set("worlds.world_arena.on-enter", List.of(
                "[delay:10]",
                "[console] probe delayed %player% %world%"
        ));
        worldMod.moduleConfig().set("worlds.world_arena.on-leave", List.of(
                "[console] probe left %player% %world%"
        ));
        worldMod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.WORLD));

        // 1. 延迟 [console]：玩家提前离线则必须中止，绝不派发控制台命令
        PlayerMock leaver = server.addPlayer("EarlyLeaver");
        leaver.teleport(new Location(arenaWorld, 0.5, 64.0, 0.5));
        Bukkit.getPluginManager().callEvent(new PlayerChangedWorldEvent(leaver, mainWorld));
        scheduler.tick(5);
        assertTrue(executedConsoleCmds.isEmpty(), "Delayed console command must not run before delay");

        // 离线触发 on-leave 立即控制台命令，同时让延迟中的 on-enter 控制台命令失效
        leaver.disconnect();
        assertTrue(executedConsoleCmds.contains("left EarlyLeaver world_arena"),
                "Immediate on-leave console command during quit must still dispatch to global thread, got: " + executedConsoleCmds);

        scheduler.tick(10);
        assertFalse(executedConsoleCmds.contains("delayed EarlyLeaver world_arena"),
                "Delayed [console] action must abort when player goes offline, got: " + executedConsoleCmds);

        // 2. 在线玩家延迟 [console]：先经 ENTITY 延迟等待并展开变量，再经 GLOBAL 派发命令
        executedConsoleCmds.clear();
        PlayerMock stayer = server.addPlayer("OnlineStayer");
        scheduler.clearDispatches();
        stayer.teleport(new Location(arenaWorld, 0.5, 64.0, 0.5));
        Bukkit.getPluginManager().callEvent(new PlayerChangedWorldEvent(stayer, mainWorld));
        assertTrue(scheduler.dispatches(TestScheduler.Scope.ENTITY).stream().anyMatch(d -> d.getDelay() == 10L),
                "Delayed [console] must wait on ENTITY thread for player state/PAPI safety");

        scheduler.tick(10);
        assertTrue(executedConsoleCmds.contains("delayed OnlineStayer world_arena"),
                "Online player's delayed [console] must dispatch after 10 ticks, got: " + executedConsoleCmds);
        assertTrue(scheduler.dispatches(TestScheduler.Scope.GLOBAL).stream().anyMatch(d -> d.getDelay() == 0L),
                "Expanded [console] command must dispatch on GLOBAL thread");
    }

    // =========================================================================
    // 12. 回归测试：慢速异步 DB 下跨服落地竞态（trigger-enter-on-join=false & 查库窗口内断线）
    // =========================================================================

    @Test
    void slowAsyncDbCrossServerLandingCheckPreventsRaceAndQuitOverwrite() throws Exception {
        MockBukkit.unmock();
        server = MockBukkit.mock();
        mainWorld = server.addSimpleWorld("world");
        prepareSafeSpot(mainWorld, 66, 70, 66);
        mainWorld.setSpawnLocation(0, 64, 0);

        TestScheduler manual = TestScheduler.manual();
        InMemoryCrossServerBus bus = new InMemoryCrossServerBus("survival-1");
        YEssPlugin.setTestOverrides(new YEssPlugin.TestOverrides(manual, null, bus, null));
        plugin = MockBukkit.load(YEssPlugin.class);
        manual.runPending();

        assertTrue(plugin.enableModuleAndSave(ModuleIds.WORLD));
        manual.runPending();
        WorldModule worldMod = (WorldModule) plugin.moduleManager().getModule(ModuleIds.WORLD).orElseThrow();
        worldMod.moduleConfig().set("rules.trigger-enter-on-join", false);
        worldMod.moduleConfig().set("worlds.world.on-first-enter", List.of("[message] <gold>SLOW_DB_FIRST"));
        worldMod.moduleConfig().set("worlds.world.on-enter", List.of("[message] <aqua>SLOW_DB_ENTER"));
        worldMod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.WORLD));
        manual.runPending();

        // 1. 跨服落地到默认世界 world，且 trigger-enter-on-join=false：在 DB 查库完成前 isCrossServerLanding 必须已为 true
        UUID heroId = UUID.randomUUID();
        long now = System.currentTimeMillis();
        plugin.storage().savePendingTeleport(new PendingTeleport(
                heroId,
                new ServerLocation("survival-1", "world", 66.5, 70.0, 66.5, 0f, 0f),
                "world:survival-1:world",
                now,
                now + 30_000L
        ));
        PlayerMock hero = new PlayerMock(server, "SlowDbHero", heroId);
        server.addPlayer(hero);

        assertTrue(plugin.teleportService().isCrossServerLanding(heroId),
                "isCrossServerLanding must be true immediately during async pending-ticket DB check");
        assertFalse(worldMod.repository().hasVisited(heroId, "survival-1", "world"),
                "Normal join must not prematurely mark world_visits before async ticket check finishes");

        // 模拟慢速 DB 返回 + 推进 3 tick 完成落地
        manual.runPending();
        manual.tick(3);
        manual.runPending();

        assertEquals(66.5, hero.getLocation().getX(), 1e-6);
        List<String> msgs = drainAllPlain(hero);
        assertEquals(1L, msgs.stream().filter(s -> s.contains("SLOW_DB_FIRST")).count(),
                "Cross-server landing must still fire on-first-enter even when trigger-enter-on-join=false, got: " + msgs);
        assertEquals(1L, msgs.stream().filter(s -> s.contains("SLOW_DB_ENTER")).count(),
                "Cross-server landing must still fire on-enter even when trigger-enter-on-join=false, got: " + msgs);

        // 2. 查库窗口内玩家断线：不得将临时登录点覆盖进已有 last_location
        UUID quitterId = UUID.randomUUID();
        ServerLocation oldMainPos = new ServerLocation("survival-1", "world", 321.5, 70.0, 654.5, 0f, 0f);
        worldMod.repository().upsertLastLocation(new WorldRepository.WorldLastLocationRecord(quitterId, oldMainPos, now));
        PlayerMock quitter = new PlayerMock(server, "QuickQuitter", quitterId);
        server.addPlayer(quitter);
        assertTrue(plugin.teleportService().isCrossServerLanding(quitterId));

        // DB 查库尚未返回就触发断线
        quitter.disconnect();
        manual.runPending();

        WorldRepository.WorldLastLocationRecord preserved =
                worldMod.repository().findLastLocation(quitterId, "survival-1", "world").orElseThrow();
        assertEquals(321.5, preserved.location().x(), 1e-6,
                "Quitting during pending-ticket check window must not overwrite existing last location");
    }

    // =========================================================================
    // 13. 回归测试：热停用自动关闭 GUI（防刷物）、双空格禁令、滞留药水/火焰禁 PvP、冷启动准入校验、defaults 继承
    // =========================================================================

    @Test
    void auditRegressionsGuiCloseDoubleSpaceCloudCombustColdStartPermAndDefaultsInheritance() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.WORLD));
        WorldModule worldMod = (WorldModule) plugin.moduleManager().getModule(ModuleIds.WORLD).orElseThrow();
        worldMod.moduleConfig().set("defaults.teleport.warmup-seconds", 0);
        worldMod.moduleConfig().set("defaults.teleport.cooldown-seconds", 0);
        worldMod.moduleConfig().set("defaults.on-enter", List.of("[message] <green>INHERITED_DEFAULT_%world%"));
        worldMod.moduleConfig().set("worlds.world_arena.pvp", false);
        worldMod.moduleConfig().set("worlds.world_arena.blocked-commands", List.of("warp  shop"));
        worldMod.moduleConfig().set("worlds.world_resource.disable-damage", true);
        worldMod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.WORLD));

        // 1. 主世界 worlds.world 不再被空列表遮蔽，完整继承 defaults.on-enter
        assertEquals(List.of("[message] <green>INHERITED_DEFAULT_%world%"),
                worldMod.config().rulesForWorld("world").onEnter(),
                "worlds.world must inherit defaults.on-enter instead of being shadowed by JAR empty defaults");

        // 2. 双空格与制表符绕过多词禁用命令必须被彻底拦截
        PlayerMock guest = server.addPlayer("SecurityGuest");
        guest.setOp(false);
        guest.teleport(new Location(arenaWorld, 0.5, 64.0, 0.5));

        PlayerCommandPreprocessEvent doubleSpace = new PlayerCommandPreprocessEvent(guest, "/warp   shop");
        Bukkit.getPluginManager().callEvent(doubleSpace);
        assertTrue(doubleSpace.isCancelled(), "Double-space '/warp   shop' must be blocked");

        PlayerCommandPreprocessEvent namespacedTab = new PlayerCommandPreprocessEvent(guest, "/essentials:warp\t\tshop   vip");
        Bukkit.getPluginManager().callEvent(namespacedTab);
        assertTrue(namespacedTab.isCancelled(), "Namespaced tabbed '/essentials:warp\\t\\tshop vip' must be blocked");

        // 3. 滞留药水云 (AreaEffectCloudApplyEvent) 与火焰点燃 (EntityCombustByEntityEvent / EntityCombustEvent) 拦截
        PlayerMock attacker = server.addPlayer("FireAttacker");
        attacker.teleport(new Location(arenaWorld, 1.5, 64.0, 0.5));

        AreaEffectCloud cloud = Mockito.mock(AreaEffectCloud.class);
        Mockito.when(cloud.getSource()).thenReturn(attacker);
        Mockito.when(cloud.getCustomEffects()).thenReturn(List.of(new PotionEffect(PotionEffectType.POISON, 100, 0)));
        List<LivingEntity> affected = new ArrayList<>(List.of(guest));
        AreaEffectCloudApplyEvent cloudEvent = new AreaEffectCloudApplyEvent(cloud, affected);
        Bukkit.getPluginManager().callEvent(cloudEvent);
        assertFalse(cloudEvent.getAffectedEntities().contains(guest),
                "Harmful lingering potion cloud must be stripped from PvP victim in pvp=false world");

        Arrow flameArrow = Mockito.mock(Arrow.class);
        Mockito.when(flameArrow.getShooter()).thenReturn(attacker);
        @SuppressWarnings("removal")
        EntityCombustByEntityEvent flameCombust = new EntityCombustByEntityEvent(flameArrow, guest, 5);
        Bukkit.getPluginManager().callEvent(flameCombust);
        assertTrue(flameCombust.isCancelled(), "Flame arrow ignition must be cancelled in pvp=false world");

        guest.teleport(new Location(resourceWorld, 0.5, 64.0, 0.5));
        @SuppressWarnings("removal")
        EntityCombustEvent fireInNoDamage = new EntityCombustEvent(guest, 5);
        Bukkit.getPluginManager().callEvent(fireInNoDamage);
        assertTrue(fireInNoDamage.isCancelled(), "Player combustion must be cancelled in disable-damage=true world");

        // 4. 跨服冷启动准入校验（即使玩家之前有历史位置，目标服返回 requirePermission=true 且无权时必须拦截！）
        worldMod.repository().upsertLastLocation(new WorldRepository.WorldLastLocationRecord(
                guest.getUniqueId(),
                new ServerLocation("survival-4", "secret_realm", 10.5, 70.0, 10.5, 0f, 0f),
                System.currentTimeMillis()
        ));
        fakeBus.published.clear();
        drainMessages(guest);
        assertTrue(guest.performCommand("world survival-4:secret_realm"));
        PublishedMessage coldReq = fakeBus.published.stream()
                .filter(m -> m.payload.contains(WorldModule.ACTION_SPAWN_RESOLVE_REQ))
                .findFirst()
                .orElse(null);
        assertNotNull(coldReq, "Cold-start remote world must emit world_spawn_resolve_req even if lastpos exists");
        String qid = CrossServerMessage.fromJson(coldReq.payload).getString("queryId");
        assertNotNull(qid);

        CrossServerMessage coldRes = CrossServerMessage.builder("survival-4", ModuleIds.WORLD, WorldModule.ACTION_SPAWN_RESOLVE_RES)
                .targetServer("survival-1")
                .put("queryId", qid)
                .put("found", true)
                .put("location", new ServerLocation("survival-4", "secret_realm", 0.5, 64.0, 0.5, 0f, 0f))
                .put("alias", "secret")
                .put("displayName", "<red>秘密领域")
                .put("requirePermission", true)
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.WORLD), "survival-4", coldRes.toJson());

        assertTrue(plugin.storage().claimPendingTeleport(guest.getUniqueId(), "survival-4", System.currentTimeMillis()).isEmpty(),
                "Cold-start remote world with requirePermission=true must deny unauthorized player");
        List<String> deniedMsgs = drainAllPlain(guest);
        assertTrue(deniedMsgs.stream().anyMatch(s -> s.contains("没有权限")),
                "Unauthorized player should receive no-world-permission message, got: " + deniedMsgs);

        // 授予别名准入权限 yess.world.access.secret 后应放行并落地至历史位置 (10.5, 70, 10.5)
        guest.addAttachment(plugin, "yess.world.access.secret", true);
        assertTrue(guest.performCommand("world survival-4:secret_realm"));
        Optional<PendingTeleport> allowedTicket = plugin.storage()
                .claimPendingTeleport(guest.getUniqueId(), "survival-4", System.currentTimeMillis());
        assertTrue(allowedTicket.isPresent(), "Authorized player must receive cross-server teleport ticket");
        assertEquals(10.5, allowedTicket.get().destination().x(), 1e-6);

        // 5. 热停用自动关闭并清空玩家打开中的 WorldGuiHolder，彻底杜绝刷物漏洞
        assertTrue(guest.performCommand("world gui"));
        InventoryView openGui = guest.getOpenInventory();
        assertNotNull(openGui);
        assertTrue(openGui.getTopInventory().getHolder() instanceof WorldGuiHolder);

        assertTrue(plugin.disableModuleAndSave(ModuleIds.WORLD));
        InventoryView afterDisable = guest.getOpenInventory();
        assertFalse(afterDisable != null && afterDisable.getTopInventory() != null
                        && afterDisable.getTopInventory().getHolder() instanceof WorldGuiHolder,
                "Disabling world module must close open WorldGuiHolder inventories to prevent item theft");
    }

    // =========================================================================
    // 14. 回归测试：单条传送提示去重 & MiniMessage display-name 正常渲染（无 <green> 泄露）
    // =========================================================================

    @Test
    void worldTeleportMessageDedupAndMiniMessageDisplayNameRendering() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.WORLD));
        WorldModule worldMod = (WorldModule) plugin.moduleManager().getModule(ModuleIds.WORLD).orElseThrow();
        worldMod.moduleConfig().set("defaults.teleport.warmup-seconds", 0);
        worldMod.moduleConfig().set("defaults.teleport.cooldown-seconds", 0);
        worldMod.moduleConfig().set("worlds.world_resource.display-name", "<gold>资源世界");
        worldMod.moduleConfig().set("worlds.world_resource.on-enter", List.of("[message] <aqua>欢迎来到 %world_alias%"));
        worldMod.moduleConfig().set("worlds.world_arena.display-name", "<red>竞技场");
        worldMod.moduleConfig().set("worlds.world_arena.allow-fly", false);
        worldMod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.WORLD));

        prepareSafeSpot(mainWorld, 12, 65, 12);
        prepareSafeSpot(resourceWorld, 20, 66, 20);
        prepareSafeSpot(arenaWorld, 0, 64, 0);

        PlayerMock target = server.addPlayer("SteveTarget");
        target.setOp(false);
        target.teleport(new Location(resourceWorld, 20.5, 66.0, 20.5));
        // 预先写入一条主世界上次位置，确保控制台 /world tp 时走到「回到上次位置」路径
        worldMod.repository().upsertLastLocation(new WorldRepository.WorldLastLocationRecord(
                target.getUniqueId(),
                new ServerLocation("survival-1", "world", 12.5, 65.0, 12.5, 0f, 0f),
                System.currentTimeMillis()
        ));
        drainMessages(target);
        long soundsBeforeConsoleTp = countHeardSound(target, "entity.enderman.teleport");

        // 1. 控制台执行 /world tp world <player>：目标玩家恰好只收到 1 条消息，不含 <green>、不含「传送成功！」、不含重复「已传送至世界」
        assertTrue(server.dispatchCommand(server.getConsoleSender(), "world tp world SteveTarget"));
        assertEquals("world", target.getLocation().getWorld().getName());
        assertEquals(12.5, target.getLocation().getX(), 1e-6);

        List<Component> consoleTpComps = drainAllComponents(target);
        List<String> consoleTpPlains = consoleTpComps.stream()
                .map(c -> PlainTextComponentSerializer.plainText().serialize(c))
                .toList();
        assertEquals(1, consoleTpComps.size(),
                "Console /world tp must send exactly 1 message to target, got: " + consoleTpPlains);
        String targetLine = consoleTpPlains.get(0);
        assertTrue(targetLine.contains("你已被管理员") && targetLine.contains("主世界"),
                "Expected teleported-other-target with rendered world name, got: " + targetLine);
        assertFalse(targetLine.contains("传送成功"), "Must not emit core teleport.success: " + targetLine);
        assertFalse(targetLine.contains("已传送至世界"), "Must not duplicate teleported-lastpos/spawn: " + targetLine);
        assertFalse(targetLine.contains("<green>"), "MiniMessage <green> tag must not leak as literal text: " + targetLine);
        assertTrue(hasColoredText(consoleTpComps.get(0), "主世界", NamedTextColor.GREEN),
                "display-name '<green>主世界' must render with GREEN color");
        assertEquals(soundsBeforeConsoleTp + 1, countHeardSound(target, "entity.enderman.teleport"),
                "Teleport complete sound must still play when core success chat is suppressed");

        // 2. 玩家自己执行 /world world（上次位置）与 /world world --spawn（出生点）：各恰好 1 条消息且无 <green> 泄露
        target.teleport(new Location(resourceWorld, 20.5, 66.0, 20.5));
        drainMessages(target);
        assertTrue(target.performCommand("world world"));
        List<Component> selfLastPosComps = drainAllComponents(target);
        List<String> selfLastPosPlains = selfLastPosComps.stream()
                .map(c -> PlainTextComponentSerializer.plainText().serialize(c))
                .toList();
        assertEquals(1, selfLastPosComps.size(),
                "Self /world world must send exactly 1 message, got: " + selfLastPosPlains);
        assertTrue(selfLastPosPlains.get(0).contains("已传送至世界 主世界（回到上次离开位置）"),
                "Unexpected self lastpos message: " + selfLastPosPlains);
        assertFalse(selfLastPosPlains.get(0).contains("<green>"));
        assertTrue(hasColoredText(selfLastPosComps.get(0), "主世界", NamedTextColor.GREEN));

        drainMessages(target);
        assertTrue(target.performCommand("world world --spawn"));
        List<Component> selfSpawnComps = drainAllComponents(target);
        List<String> selfSpawnPlains = selfSpawnComps.stream()
                .map(c -> PlainTextComponentSerializer.plainText().serialize(c))
                .toList();
        assertEquals(1, selfSpawnComps.size(),
                "Self /world world --spawn must send exactly 1 message, got: " + selfSpawnPlains);
        assertTrue(selfSpawnPlains.get(0).contains("已传送至世界 主世界 的出生点"),
                "Unexpected self spawn message: " + selfSpawnPlains);
        assertFalse(selfSpawnPlains.get(0).contains("<green>"));

        // 3. 管理员执行 /world tp world <自己>（sender == target）：仅收 1 条，绝不叠加 teleported-other-sender
        PlayerMock admin = server.addPlayer("SelfTpAdmin");
        admin.setOp(true);
        admin.teleport(new Location(resourceWorld, 20.5, 66.0, 20.5));
        drainMessages(admin);
        assertTrue(admin.performCommand("world tp world SelfTpAdmin"));
        List<String> adminSelfPlains = drainAllPlain(admin);
        assertEquals(1, adminSelfPlains.size(),
                "Admin /world tp world <self> must send exactly 1 message, got: " + adminSelfPlains);
        assertTrue(adminSelfPlains.get(0).contains("已传送至世界 主世界"),
                "Expected self teleported message, got: " + adminSelfPlains);
        assertFalse(adminSelfPlains.get(0).contains("<green>"));

        // 4. 跨服远程 ACTION_FORCE_TP：仅收 1 条 teleported-other-target 且无 <green> 泄露
        target.teleport(new Location(resourceWorld, 20.5, 66.0, 20.5));
        drainMessages(target);
        CrossServerMessage forceTpMsg = CrossServerMessage.builder("survival-2", ModuleIds.WORLD, WorldModule.ACTION_FORCE_TP)
                .targetServer("survival-1")
                .put("targetUuid", target.getUniqueId())
                .put("targetServer", "survival-1")
                .put("targetWorld", "world")
                .put("displayName", "<green>主世界")
                .put("forceSpawn", false)
                .put("actorName", "RemoteMod")
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.WORLD), "survival-2", forceTpMsg.toJson());
        List<Component> remoteForceComps = drainAllComponents(target);
        List<String> remoteForcePlains = remoteForceComps.stream()
                .map(c -> PlainTextComponentSerializer.plainText().serialize(c))
                .toList();
        assertEquals(1, remoteForceComps.size(),
                "Remote ACTION_FORCE_TP must send exactly 1 message, got: " + remoteForcePlains);
        assertTrue(remoteForcePlains.get(0).contains("RemoteMod") && remoteForcePlains.get(0).contains("主世界"),
                "Unexpected remote force tp message: " + remoteForcePlains);
        assertFalse(remoteForcePlains.get(0).contains("<green>"));
        assertTrue(hasColoredText(remoteForceComps.get(0), "主世界", NamedTextColor.GREEN));

        // 5. 跨服自己传送：源服仅发 1 条 teleported-cross-*，不叠发核心 cross-server-transfer，且 <gold> 正确渲染
        WorldCatalogEntry remoteEntry = new WorldCatalogEntry(
                "survival-2", "resource", "zy", "<gold>资源服采集区", "跨服资源",
                "DIAMOND_PICKAXE", "NORMAL",
                new ServerLocation("survival-2", "resource", 10.5, 65.0, 10.5, 0f, 0f),
                3, false, false, false, System.currentTimeMillis()
        );
        JsonArray remoteArr = new JsonArray();
        remoteArr.add(remoteEntry.toJsonObject());
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.WORLD), "survival-2",
                CrossServerMessage.builder("survival-2", ModuleIds.WORLD, WorldModule.ACTION_CATALOG_SYNC)
                        .put("server", "survival-2")
                        .put("worlds", remoteArr)
                        .build().toJson());
        drainMessages(target);
        assertTrue(target.performCommand("world zy"));
        List<Component> crossSelfComps = drainAllComponents(target);
        List<String> crossSelfPlains = crossSelfComps.stream()
                .map(c -> PlainTextComponentSerializer.plainText().serialize(c))
                .toList();
        assertEquals(1, crossSelfComps.size(),
                "Cross-server /world must send exactly 1 transfer message on source server, got: " + crossSelfPlains);
        assertTrue(crossSelfPlains.get(0).contains("资源服采集区") && !crossSelfPlains.get(0).contains("<gold>"),
                "Unexpected cross-server message: " + crossSelfPlains);
        assertTrue(hasColoredText(crossSelfComps.get(0), "资源服采集区", NamedTextColor.GOLD));

        // 6. /world list、/world info 与规则拦截提示均不泄露 <green>/<red> 标签
        drainMessages(admin);
        assertTrue(admin.performCommand("world list"));
        List<String> listPlains = drainAllPlain(admin);
        assertTrue(listPlains.stream().anyMatch(s -> s.contains("主世界")), "Expected 主世界 in /world list: " + listPlains);
        assertTrue(listPlains.stream().noneMatch(s -> s.contains("<green>") || s.contains("<gold>") || s.contains("<red>")),
                "/world list must not leak MiniMessage tags: " + listPlains);

        assertTrue(admin.performCommand("world info world"));
        List<String> infoPlains = drainAllPlain(admin);
        assertTrue(infoPlains.stream().anyMatch(s -> s.contains("主世界")), "Expected 主世界 in /world info: " + infoPlains);
        assertTrue(infoPlains.stream().noneMatch(s -> s.contains("<green>")),
                "/world info must not leak MiniMessage tags: " + infoPlains);

        // 7. WorldActionExecutor 的 %world_alias% 在无 alias 时回退 display-name (<gold>资源世界) 并正常渲染色彩
        target.teleport(new Location(mainWorld, 0.5, 64.0, 0.5));
        drainMessages(target);
        target.teleport(new Location(resourceWorld, 20.5, 66.0, 20.5));
        Bukkit.getPluginManager().callEvent(new PlayerChangedWorldEvent(target, mainWorld));
        List<Component> actionComps = drainAllComponents(target);
        Optional<Component> welcomeComp = actionComps.stream()
                .filter(c -> PlainTextComponentSerializer.plainText().serialize(c).contains("欢迎来到"))
                .findFirst();
        assertTrue(welcomeComp.isPresent(), "Expected on-enter [message] with %world_alias%");
        String welcomePlain = PlainTextComponentSerializer.plainText().serialize(welcomeComp.get());
        assertFalse(welcomePlain.contains("<gold>"), "%world_alias% must render color in [message]: " + welcomePlain);
        assertTrue(welcomePlain.contains("资源世界"), "Expected 资源世界 in action message: " + welcomePlain);
        assertTrue(hasColoredText(welcomeComp.get(), "资源世界", NamedTextColor.GOLD));
    }

    // =========================================================================
    // 15. 回归测试：SpawnModule 首登主城（直达出生事件 + 延迟 3 tick 双路径）与 WorldModule 零竞态协同
    // =========================================================================

    @Test
    void spawnFirstJoinAndWorldOnFirstEnterZeroRaceAcrossDirectAndDelayedPaths() throws Exception {
        World cityWorld = server.addSimpleWorld("worlds_city");
        prepareSafeSpot(cityWorld, 10, 65, 10);
        cityWorld.setSpawnLocation(10, 65, 10);

        List<String> rtpInvocations = new CopyOnWriteArrayList<>();
        server.getCommandMap().register("testrtp", new Command("rtp") {
            @Override
            public boolean execute(@NotNull CommandSender sender, @NotNull String label, @NotNull String[] args) {
                rtpInvocations.add(sender.getName());
                return true;
            }
        });

        assertTrue(plugin.enableModuleAndSave(ModuleIds.SPAWN));
        assertTrue(plugin.enableModuleAndSave(ModuleIds.WORLD));

        SpawnModule spawnMod = (SpawnModule) plugin.moduleManager().getModule(ModuleIds.SPAWN).orElseThrow();
        spawnMod.moduleConfig().set("first-join.enabled", true);
        spawnMod.moduleConfig().set("first-join.delay-ticks", 3);
        spawnMod.moduleConfig().set("join.enabled", false);
        spawnMod.moduleConfig().set("teleport.warmup-seconds", 0);
        spawnMod.moduleConfig().set("teleport.safe-location", true);
        spawnMod.saveModuleConfig();

        ServerLocation citySpawn = new ServerLocation("survival-1", "worlds_city", 10.5, 65.0, 10.5, 90f, 0f);
        spawnMod.repository().upsert(new SpawnRecord("default", citySpawn, System.currentTimeMillis()));
        spawnMod.refreshCacheAsync();

        WorldModule worldMod = (WorldModule) plugin.moduleManager().getModule(ModuleIds.WORLD).orElseThrow();
        worldMod.moduleConfig().set("rules.trigger-enter-on-join", true);
        worldMod.moduleConfig().set("defaults.teleport.warmup-seconds", 0);
        worldMod.moduleConfig().set("defaults.teleport.cooldown-seconds", 0);
        worldMod.moduleConfig().set("worlds.world.alias", "main");
        worldMod.moduleConfig().set("worlds.world.remember-last-location", true);
        worldMod.moduleConfig().set("worlds.world.on-first-enter", List.of("[delay:1][player] rtp"));
        worldMod.moduleConfig().set("worlds.world.on-leave", List.of("[message] <red>WORLD_LEAVE_POLLUTED"));
        worldMod.moduleConfig().set("worlds.worlds_city.alias", "city");
        worldMod.moduleConfig().set("worlds.worlds_city.on-first-enter", List.of("[message] <aqua>CITY_FIRST_ENTER"));
        worldMod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.WORLD));

        // --- 场景 A：直接 PlayerSpawnLocationEvent 路径（Paper 1.21.4-1.21.8）---
        PlayerMock newbieSync = new PlayerMock(server, "NewbieSync", UUID.randomUUID());
        newbieSync.setLocation(new Location(mainWorld, 0.5, 64.0, 0.5));
        PlayerSpawnLocationEvent spawnEvent = new PlayerSpawnLocationEvent(newbieSync, new Location(mainWorld, 0.5, 64.0, 0.5));
        Bukkit.getPluginManager().callEvent(spawnEvent);
        assertEquals("worlds_city", spawnEvent.getSpawnLocation().getWorld().getName(),
                "PlayerSpawnLocationEvent must redirect brand-new player directly to worlds_city");
        assertEquals(10.5, spawnEvent.getSpawnLocation().getX(), 1e-6);

        // 模拟服务端按 PlayerSpawnLocationEvent 结果在入服前直接把玩家放入 worlds_city（登录放置不派发 PlayerTeleportEvent）
        newbieSync.setLocation(spawnEvent.getSpawnLocation());
        server.addPlayer(newbieSync);
        scheduler.tick(5);

        assertEquals("worlds_city", newbieSync.getLocation().getWorld().getName());
        assertEquals(10.5, newbieSync.getLocation().getX(), 1e-6);
        assertTrue(plugin.storage().getPlayerFlag(
                        newbieSync.getUniqueId(), ModuleIds.SPAWN, SpawnModule.KV_FIRST_JOIN_DONE, false),
                "first_join_done must be true after direct spawn-location join");
        assertEquals(0L, rtpInvocations.stream().filter("NewbieSync"::equals).count(),
                "Direct spawn-location first join must NEVER trigger world on-first-enter (/rtp)");
        assertFalse(worldMod.repository().hasVisited(newbieSync.getUniqueId(), "survival-1", "world"),
                "yess_world_visits must not contain world after direct spawn-location first join");
        assertTrue(worldMod.repository().findLastLocation(newbieSync.getUniqueId(), "survival-1", "world").isEmpty(),
                "yess_world_last_locations must not contain world after direct spawn-location first join");
        List<String> syncJoinMsgs = drainAllPlain(newbieSync);
        assertEquals(1L, syncJoinMsgs.stream().filter(s -> s.contains("CITY_FIRST_ENTER")).count(),
                "worlds_city on-first-enter should fire once on join, got: " + syncJoinMsgs);
        assertTrue(syncJoinMsgs.stream().noneMatch(s -> s.contains("WORLD_LEAVE_POLLUTED")),
                "Default world on-leave must never fire on join, got: " + syncJoinMsgs);

        // 从 worlds_city 主动 /world main 进入 world -> 此时才精准触发 1 次 world.on-first-enter (/rtp) 并写入 world_visits
        assertTrue(newbieSync.performCommand("world main"));
        scheduler.tick(2);
        assertEquals("world", newbieSync.getLocation().getWorld().getName());
        assertEquals(1L, rtpInvocations.stream().filter("NewbieSync"::equals).count(),
                "Explicit /world main from worlds_city must trigger world on-first-enter (/rtp) exactly once");
        assertTrue(worldMod.repository().hasVisited(newbieSync.getUniqueId(), "survival-1", "world"),
                "yess_world_visits must record world after explicit /world main");

        // --- 场景 B：Canvas 26.x / Paper 1.21.9+ 异步出生定位路径（AsyncPlayerSpawnLocationEvent 逻辑）---
        UUID asyncUuid = UUID.randomUUID();
        AtomicReference<Location> asyncSpawnTarget = new AtomicReference<>();
        spawnMod.handleAsyncSpawnLocation(asyncUuid, true, asyncSpawnTarget::set);
        assertNotNull(asyncSpawnTarget.get(), "Async spawn location must redirect new player to worlds_city");
        assertEquals("worlds_city", asyncSpawnTarget.get().getWorld().getName());
        assertEquals(10.5, asyncSpawnTarget.get().getX(), 1e-6);

        PlayerMock newbieAsync = new PlayerMock(server, "NewbieAsync", asyncUuid);
        newbieAsync.setLocation(asyncSpawnTarget.get());
        server.addPlayer(newbieAsync);
        scheduler.tick(5);

        assertEquals("worlds_city", newbieAsync.getLocation().getWorld().getName());
        assertTrue(plugin.storage().getPlayerFlag(asyncUuid, ModuleIds.SPAWN, SpawnModule.KV_FIRST_JOIN_DONE, false));
        assertEquals(0L, rtpInvocations.stream().filter("NewbieAsync"::equals).count());
        assertFalse(worldMod.repository().hasVisited(asyncUuid, "survival-1", "world"));
        assertTrue(worldMod.repository().findLastLocation(asyncUuid, "survival-1", "world").isEmpty());

        assertTrue(newbieAsync.performCommand("world main"));
        scheduler.tick(2);
        assertEquals(1L, rtpInvocations.stream().filter("NewbieAsync"::equals).count());
        assertTrue(worldMod.repository().hasVisited(asyncUuid, "survival-1", "world"));

        // --- 场景 C：无出生事件、仅走 PlayerJoinEvent 延迟 3 tick 路径（第二道防线）---
        PlayerMock newbieDelayed = new PlayerMock(server, "NewbieDelayed", UUID.randomUUID());
        newbieDelayed.setLocation(new Location(mainWorld, 0.5, 64.0, 0.5));
        server.addPlayer(newbieDelayed);

        // 第 0~2 tick 等待期间处于入服重定向窗口：world 绝对不触发 /rtp、不写 visits、不写 last_locations
        assertTrue(plugin.teleportService().isJoinRedirecting(newbieDelayed.getUniqueId()),
                "Join redirect window must remain active during 3-tick delay");
        scheduler.tick(2);
        assertEquals(0L, rtpInvocations.stream().filter("NewbieDelayed"::equals).count(),
                "Must not trigger world /rtp during 3-tick spawn delay");
        assertFalse(worldMod.repository().hasVisited(newbieDelayed.getUniqueId(), "survival-1", "world"));
        assertTrue(worldMod.repository().findLastLocation(newbieDelayed.getUniqueId(), "survival-1", "world").isEmpty());

        // 推进至第 3 tick（+ 额外 3 tick 验证无残留延迟动作）：落地 worlds_city 且零污染 world
        scheduler.tick(4);
        assertFalse(plugin.teleportService().isJoinRedirecting(newbieDelayed.getUniqueId()),
                "Join redirect window must close once delayed spawn teleport completes");
        assertEquals("worlds_city", newbieDelayed.getLocation().getWorld().getName());
        assertEquals(10.5, newbieDelayed.getLocation().getX(), 1e-6);
        assertTrue(plugin.storage().getPlayerFlag(
                        newbieDelayed.getUniqueId(), ModuleIds.SPAWN, SpawnModule.KV_FIRST_JOIN_DONE, false),
                "first_join_done must be true after delayed spawn teleport");
        assertEquals(0L, rtpInvocations.stream().filter("NewbieDelayed"::equals).count(),
                "Delayed first-join spawn must NEVER trigger world on-first-enter (/rtp)");
        assertFalse(worldMod.repository().hasVisited(newbieDelayed.getUniqueId(), "survival-1", "world"),
                "yess_world_visits must NOT contain world after delayed first-join spawn");
        assertTrue(worldMod.repository().findLastLocation(newbieDelayed.getUniqueId(), "survival-1", "world").isEmpty(),
                "yess_world_last_locations must NOT contain world after delayed first-join spawn");
        List<String> delayedJoinMsgs = drainAllPlain(newbieDelayed);
        assertEquals(1L, delayedJoinMsgs.stream().filter(s -> s.contains("CITY_FIRST_ENTER")).count(),
                "worlds_city on-first-enter should fire once after delayed landing, got: " + delayedJoinMsgs);
        assertTrue(delayedJoinMsgs.stream().noneMatch(s -> s.contains("WORLD_LEAVE_POLLUTED")),
                "Transient world on-leave must NOT fire on delayed spawn redirect, got: " + delayedJoinMsgs);

        // 玩家随后主动 /world main 进入 world -> 精准触发 1 次 /rtp 并写入 yess_world_visits
        assertTrue(newbieDelayed.performCommand("world main"));
        scheduler.tick(2);
        assertEquals("world", newbieDelayed.getLocation().getWorld().getName());
        assertEquals(1L, rtpInvocations.stream().filter("NewbieDelayed"::equals).count(),
                "Explicit /world main after delayed spawn must trigger world on-first-enter (/rtp) exactly once");
        assertTrue(worldMod.repository().hasVisited(newbieDelayed.getUniqueId(), "survival-1", "world"),
                "yess_world_visits must record world after explicit /world main");
    }

    @Test
    void slowAsyncDbSpawnJoinRedirectRespectsTriggerEnterOnJoinAndProtectsQuitAndCrossServer() throws Exception {
        MockBukkit.unmock();
        server = MockBukkit.mock();
        mainWorld = server.addSimpleWorld("world");
        World cityWorld = server.addSimpleWorld("worlds_city");
        prepareSafeSpot(mainWorld, 0, 64, 0);
        prepareSafeSpot(cityWorld, 10, 65, 10);
        mainWorld.setSpawnLocation(0, 64, 0);
        cityWorld.setSpawnLocation(10, 65, 10);

        List<String> rtpInvocations = new CopyOnWriteArrayList<>();
        server.getCommandMap().register("testrtp2", new Command("rtp") {
            @Override
            public boolean execute(@NotNull CommandSender sender, @NotNull String label, @NotNull String[] args) {
                rtpInvocations.add(sender.getName());
                return true;
            }
        });

        TestScheduler manual = TestScheduler.manual();
        InMemoryCrossServerBus bus = new InMemoryCrossServerBus("survival-1");
        YEssPlugin.setTestOverrides(new YEssPlugin.TestOverrides(manual, null, bus, null));
        plugin = MockBukkit.load(YEssPlugin.class);
        plugin.getConfig().set("cross-server.enabled", true);
        plugin.getConfig().set("cross-server.transport", "redis");
        plugin.saveConfig();
        plugin.reloadCore();
        manual.runPending();

        assertTrue(plugin.enableModuleAndSave(ModuleIds.SPAWN));
        assertTrue(plugin.enableModuleAndSave(ModuleIds.WORLD));
        manual.runPending();

        SpawnModule spawnMod = (SpawnModule) plugin.moduleManager().getModule(ModuleIds.SPAWN).orElseThrow();
        spawnMod.moduleConfig().set("first-join.enabled", true);
        spawnMod.moduleConfig().set("first-join.delay-ticks", 3);
        spawnMod.moduleConfig().set("teleport.warmup-seconds", 0);
        spawnMod.saveModuleConfig();
        spawnMod.repository().upsert(new SpawnRecord(
                "default", new ServerLocation("survival-1", "worlds_city", 10.5, 65.0, 10.5, 0f, 0f), System.currentTimeMillis()
        ));
        spawnMod.refreshCacheAsync();
        manual.runPending();

        WorldModule worldMod = (WorldModule) plugin.moduleManager().getModule(ModuleIds.WORLD).orElseThrow();
        worldMod.moduleConfig().set("rules.trigger-enter-on-join", false);
        worldMod.moduleConfig().set("rules.trigger-leave-on-quit", true);
        worldMod.moduleConfig().set("worlds.world.on-first-enter", List.of("[delay:1][player] rtp"));
        worldMod.moduleConfig().set("worlds.world.on-leave", List.of("[message] <red>WORLD_LEAVE_POLLUTED"));
        worldMod.moduleConfig().set("worlds.worlds_city.forced-gamemode", "ADVENTURE");
        worldMod.moduleConfig().set("worlds.worlds_city.on-first-enter", List.of("[message] <aqua>CITY_ACTION"));
        worldMod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.WORLD));
        manual.runPending();

        // 1. 慢速 DB 下延迟首登回主城且 trigger-enter-on-join=false：应用 worlds_city 强制模式，不触发动作链，零污染 world
        PlayerMock slowNewbie = new PlayerMock(server, "SlowNewbie", UUID.randomUUID());
        slowNewbie.setGameMode(GameMode.SURVIVAL);
        server.addPlayer(slowNewbie);

        assertTrue(plugin.teleportService().isJoinRedirecting(slowNewbie.getUniqueId()));
        manual.runPending();
        assertTrue(plugin.teleportService().isJoinRedirecting(slowNewbie.getUniqueId()));

        manual.tick(3);
        manual.runPending();
        assertEquals("worlds_city", slowNewbie.getLocation().getWorld().getName());
        assertEquals(GameMode.ADVENTURE, slowNewbie.getGameMode(),
                "Target spawn world forced-gamemode must still apply when trigger-enter-on-join=false");
        assertEquals(0L, rtpInvocations.stream().filter("SlowNewbie"::equals).count());
        assertFalse(worldMod.repository().hasVisited(slowNewbie.getUniqueId(), "survival-1", "world"));
        assertTrue(worldMod.repository().findLastLocation(slowNewbie.getUniqueId(), "survival-1", "world").isEmpty());
        assertTrue(drainAllPlain(slowNewbie).stream().noneMatch(s -> s.contains("CITY_ACTION")),
                "Spawn join redirect must respect trigger-enter-on-join=false");

        // 2. 重定向窗口期内玩家断线：不得把途经的 world 写入 last_locations 或触发 world.on-leave
        PlayerMock midQuit = new PlayerMock(server, "MidRedirectQuit", UUID.randomUUID());
        server.addPlayer(midQuit);
        manual.runPending();
        assertTrue(plugin.teleportService().isJoinRedirecting(midQuit.getUniqueId()));
        midQuit.disconnect();
        manual.runPending();
        assertTrue(worldMod.repository().findLastLocation(midQuit.getUniqueId(), "survival-1", "world").isEmpty(),
                "Quitting during spawn join redirect window must not pollute world_last_locations");
        assertTrue(drainAllPlain(midQuit).stream().noneMatch(s -> s.contains("WORLD_LEAVE_POLLUTED")));

        // 3. 跨服主城首登切服：发起切服与随后离服均不把本服途经的 world 写入 last_locations 或 world_visits
        spawnMod.repository().upsert(new SpawnRecord(
                "default", new ServerLocation("lobby", "worlds_city", 10.5, 65.0, 10.5, 0f, 0f), System.currentTimeMillis()
        ));
        spawnMod.refreshCacheAsync();
        manual.runPending();

        PlayerMock crossNewbie = new PlayerMock(server, "CrossSpawnNewbie", UUID.randomUUID());
        server.addPlayer(crossNewbie);
        manual.runPending();
        manual.tick(3);
        manual.runPending();
        // 切服票据已写入 lobby，随后代理断开当前服触发 quit
        assertTrue(plugin.storage().claimPendingTeleport(crossNewbie.getUniqueId(), "lobby", System.currentTimeMillis()).isPresent());
        crossNewbie.disconnect();
        manual.runPending();
        assertFalse(worldMod.repository().hasVisited(crossNewbie.getUniqueId(), "survival-1", "world"));
        assertTrue(worldMod.repository().findLastLocation(crossNewbie.getUniqueId(), "survival-1", "world").isEmpty(),
                "Cross-server spawn transfer and subsequent quit must not pollute local default world last_locations");
    }

    // =========================================================================
    // 16. 鞘翅禁用规则（allow-elytra）、烟花推进拦截、空中防摔缓降与生存 OP 不自动绕过
    // =========================================================================

    @Test
    void elytraRestrictionOpSafeBypassBoostCancelMidAirSafetyAndConfigParsing() throws Exception {
        // 1. plugin.yml 必须将三个绕过权限声明为 default: false（绝不向普通 OP 自动放行）
        Permission flyBypassPerm = Bukkit.getPluginManager().getPermission(WorldModule.PERM_BYPASS_FLY);
        Permission elytraBypassPerm = Bukkit.getPluginManager().getPermission(WorldModule.PERM_BYPASS_ELYTRA);
        Permission flightWorldBypassPerm = Bukkit.getPluginManager().getPermission("yess.flight.bypass.world");
        assertNotNull(flyBypassPerm, "plugin.yml must register yess.world.bypass.fly");
        assertNotNull(elytraBypassPerm, "plugin.yml must register yess.world.bypass.elytra");
        assertNotNull(flightWorldBypassPerm, "plugin.yml must register yess.flight.bypass.world");
        assertEquals(PermissionDefault.FALSE, flyBypassPerm.getDefault());
        assertEquals(PermissionDefault.FALSE, elytraBypassPerm.getDefault());
        assertEquals(PermissionDefault.FALSE, flightWorldBypassPerm.getDefault());

        World mxWorld = server.addSimpleWorld("worlds_mx1");
        prepareSafeSpot(mxWorld, 0, 64, 0);
        mxWorld.setSpawnLocation(0, 64, 0);

        assertTrue(plugin.enableModuleAndSave(ModuleIds.WORLD));
        WorldModule worldMod = (WorldModule) plugin.moduleManager().getModule(ModuleIds.WORLD).orElseThrow();

        // 2. 验证 WorldConfig 默认解析（defaults.allow-elytra=NONE, rules.allow-elytra-bypass-creative=true）
        assertNull(worldMod.config().defaults().allowElytra());
        assertTrue(worldMod.config().allowElytraBypassCreative());
        assertNotNull(worldMod.moduleConfig().getString("messages.elytra-disabled"));

        // 配置 defaults.allow-elytra=false、worlds_mx1 禁飞+禁鞘翅、world 显式覆写 allow-elytra=true
        worldMod.moduleConfig().set("rules.notify-cooldown-seconds", 0);
        worldMod.moduleConfig().set("rules.allow-fly-bypass-creative", true);
        worldMod.moduleConfig().set("rules.allow-elytra-bypass-creative", true);
        worldMod.moduleConfig().set("defaults.allow-elytra", false);
        worldMod.moduleConfig().set("worlds.world.allow-elytra", true);
        worldMod.moduleConfig().set("worlds.worlds_mx1.alias", "mx1");
        worldMod.moduleConfig().set("worlds.worlds_mx1.display-name", "<gold>冒险世界");
        worldMod.moduleConfig().set("worlds.worlds_mx1.allow-fly", false);
        worldMod.moduleConfig().set("worlds.worlds_mx1.allow-elytra", false);
        worldMod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.WORLD));

        assertEquals(Boolean.FALSE, worldMod.config().defaults().allowElytra());
        assertEquals(Boolean.TRUE, worldMod.config().rulesForWorld("world").allowElytra());
        assertEquals(Boolean.FALSE, worldMod.config().rulesForWorld("worlds_mx1").allowFly());
        assertEquals(Boolean.FALSE, worldMod.config().rulesForWorld("worlds_mx1").allowElytra());
        assertEquals(Boolean.FALSE, worldMod.config().rulesForWorld("world_resource").allowElytra(),
                "Unconfigured world must inherit defaults.allow-elytra=false");

        // 恢复 defaults.allow-elytra=NONE 便于仅验证 worlds_mx1 限制
        worldMod.moduleConfig().set("defaults.allow-elytra", "NONE");
        worldMod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.WORLD));
        assertNull(worldMod.config().rulesForWorld("world_resource").allowElytra());
        assertEquals(Boolean.FALSE, worldMod.config().rulesForWorld("worlds_mx1").allowElytra());

        // 3. 普通生存玩家在 worlds_mx1 禁飞禁鞘翅，在 world 允许
        PlayerMock player = server.addPlayer("MxPlayer");
        player.setOp(false);
        player.setGameMode(GameMode.SURVIVAL);
        player.teleport(new Location(mainWorld, 0.5, 64.0, 0.5));
        assertTrue(worldMod.isElytraAllowedForPlayer(player, "world"));
        assertFalse(worldMod.isElytraAllowedForPlayer(player, "worlds_mx1"));
        assertFalse(worldMod.isFlightAllowedForPlayer(player, "worlds_mx1"));

        // 4. 生存/冒险模式 OP（未显式授予绕过权限，尽管拥有 yess.admin）同样被禁飞、禁鞘翅、禁烟花推进！
        PlayerMock survivalOp = server.addPlayer("SurvivalOp");
        survivalOp.setOp(true);
        survivalOp.setGameMode(GameMode.SURVIVAL);
        survivalOp.teleport(new Location(mxWorld, 0.5, 64.0, 0.5));
        drainMessages(survivalOp);

        assertFalse(worldMod.isFlightAllowedForPlayer(survivalOp, "worlds_mx1"),
                "Survival OP without explicit yess.world.bypass.fly must be blocked");
        assertFalse(worldMod.isElytraAllowedForPlayer(survivalOp, "worlds_mx1"),
                "Survival OP without explicit yess.world.bypass.elytra must be blocked");

        survivalOp.setGameMode(GameMode.ADVENTURE);
        assertFalse(worldMod.isFlightAllowedForPlayer(survivalOp, "worlds_mx1"));
        assertFalse(worldMod.isElytraAllowedForPlayer(survivalOp, "worlds_mx1"));
        survivalOp.setGameMode(GameMode.SURVIVAL);

        // 生存 OP 尝试双击空格起飞 -> 取消并关闭飞行
        survivalOp.setAllowFlight(true);
        PlayerToggleFlightEvent opFlyEvent = new PlayerToggleFlightEvent(survivalOp, true);
        Bukkit.getPluginManager().callEvent(opFlyEvent);
        assertTrue(opFlyEvent.isCancelled(), "Survival OP flight toggle must be cancelled");
        assertFalse(survivalOp.getAllowFlight());
        assertFalse(survivalOp.isFlying());

        // 生存 OP 尝试张开鞘翅 -> 取消、关闭滑翔、并发送渲染后的禁鞘翅提示（无 <gold> 标签泄露）
        drainMessages(survivalOp);
        EntityToggleGlideEvent opGlideEvent = new EntityToggleGlideEvent(survivalOp, true);
        Bukkit.getPluginManager().callEvent(opGlideEvent);
        assertTrue(opGlideEvent.isCancelled(), "Survival OP elytra glide must be cancelled");
        assertFalse(survivalOp.isGliding());
        List<String> glideMsgs = drainAllPlain(survivalOp);
        assertTrue(glideMsgs.stream().anyMatch(m -> m.contains("冒险世界") && m.contains("禁止使用鞘翅飞行")),
                "Expected elytra-disabled notice, got: " + glideMsgs);
        assertTrue(glideMsgs.stream().noneMatch(m -> m.contains("<gold>")),
                "MiniMessage tag must not leak: " + glideMsgs);

        // 生存 OP 尝试烟花推进 -> 取消、不消耗烟花（shouldConsume=false）、并关闭滑翔
        survivalOp.setGliding(true);
        Firework mockFirework = Mockito.mock(Firework.class);
        PlayerElytraBoostEvent opBoostEvent = new PlayerElytraBoostEvent(
                survivalOp, new ItemStack(Material.FIREWORK_ROCKET, 16), mockFirework, EquipmentSlot.HAND
        );
        Bukkit.getPluginManager().callEvent(opBoostEvent);
        assertTrue(opBoostEvent.isCancelled(), "Survival OP firework elytra boost must be cancelled");
        assertFalse(opBoostEvent.shouldConsume(), "Cancelled elytra boost must NOT consume firework rocket");
        assertFalse(survivalOp.isGliding(), "Cancelled elytra boost must stop gliding");

        // 5. 创造与旁观模式自动放行（allow-fly-bypass-creative=true, allow-elytra-bypass-creative=true）
        survivalOp.setGameMode(GameMode.CREATIVE);
        assertTrue(worldMod.isFlightAllowedForPlayer(survivalOp, "worlds_mx1"));
        assertTrue(worldMod.isElytraAllowedForPlayer(survivalOp, "worlds_mx1"));
        EntityToggleGlideEvent creativeGlide = new EntityToggleGlideEvent(survivalOp, true);
        Bukkit.getPluginManager().callEvent(creativeGlide);
        assertFalse(creativeGlide.isCancelled(), "Creative mode should bypass elytra restriction");

        PlayerElytraBoostEvent creativeBoost = new PlayerElytraBoostEvent(
                survivalOp, new ItemStack(Material.FIREWORK_ROCKET, 16), mockFirework, EquipmentSlot.HAND
        );
        Bukkit.getPluginManager().callEvent(creativeBoost);
        assertFalse(creativeBoost.isCancelled(), "Creative mode should bypass elytra boost restriction");

        survivalOp.setGameMode(GameMode.SPECTATOR);
        assertTrue(worldMod.isFlightAllowedForPlayer(survivalOp, "worlds_mx1"));
        assertTrue(worldMod.isElytraAllowedForPlayer(survivalOp, "worlds_mx1"));

        // 切回生存模式时（创造空中滑翔 -> /gm s）1 tick 后自动收翼并给缓降
        survivalOp.setGameMode(GameMode.CREATIVE);
        survivalOp.teleport(new Location(mxWorld, 0.5, 95.0, 0.5));
        survivalOp.setOnGround(false);
        survivalOp.setGliding(true);
        survivalOp.setGameMode(GameMode.SURVIVAL);
        Bukkit.getPluginManager().callEvent(new PlayerGameModeChangeEvent(
                survivalOp, GameMode.SURVIVAL, PlayerGameModeChangeEvent.Cause.COMMAND, null
        ));
        scheduler.tick(1);
        assertFalse(survivalOp.isGliding(), "Switching from Creative to Survival mid-glide must stop gliding");
        assertTrue(survivalOp.hasPotionEffect(PotionEffectType.SLOW_FALLING),
                "Stopping mid-air glide on gamemode switch must grant brief SLOW_FALLING");

        // 6. 显式授予绕过权限后，生存 OP 也可放行对应能力（独立控制 fly 与 elytra）
        survivalOp.addAttachment(plugin, WorldModule.PERM_BYPASS_ELYTRA, true);
        assertTrue(worldMod.isElytraAllowedForPlayer(survivalOp, "worlds_mx1"),
                "Explicit yess.world.bypass.elytra must allow elytra in survival");
        assertFalse(worldMod.isFlightAllowedForPlayer(survivalOp, "worlds_mx1"),
                "yess.world.bypass.elytra must not implicitly grant flight bypass");

        survivalOp.addAttachment(plugin, WorldModule.PERM_BYPASS_FLY, true);
        assertTrue(worldMod.isFlightAllowedForPlayer(survivalOp, "worlds_mx1"),
                "Explicit yess.world.bypass.fly must allow flight in survival");

        // 7. 空中滑翔跨世界切入 worlds_mx1 -> 立即收翼 + 3 秒缓降 + 提示
        player.teleport(new Location(mainWorld, 0.5, 95.0, 0.5));
        player.setGliding(true);
        player.setOnGround(false);
        player.removePotionEffect(PotionEffectType.SLOW_FALLING);
        drainMessages(player);

        player.teleport(new Location(mxWorld, 0.5, 95.0, 0.5));
        player.setOnGround(false);
        Bukkit.getPluginManager().callEvent(new PlayerChangedWorldEvent(player, mainWorld));
        assertFalse(player.isGliding(), "Entering allow-elytra=false world mid-glide must stop gliding immediately");
        assertTrue(player.hasPotionEffect(PotionEffectType.SLOW_FALLING),
                "Stopping mid-air glide on world enter must grant brief SLOW_FALLING");
        assertTrue(player.getPotionEffect(PotionEffectType.SLOW_FALLING).getDuration() >= 60);
        List<String> enterMsgs = drainAllPlain(player);
        assertTrue(enterMsgs.stream().anyMatch(m -> m.contains("禁止使用鞘翅飞行")),
                "Entering mid-glide must notify elytra-disabled, got: " + enterMsgs);

        // 8. 空中滑翔在 worlds_mx1 登录重连 -> 立即收翼 + 缓降
        PlayerMock rejoiningGlider = new PlayerMock(server, "RejoinGlider", UUID.randomUUID());
        rejoiningGlider.setOp(false);
        rejoiningGlider.setGameMode(GameMode.SURVIVAL);
        rejoiningGlider.setLocation(new Location(mxWorld, 0.5, 95.0, 0.5));
        rejoiningGlider.setOnGround(false);
        rejoiningGlider.setGliding(true);
        server.addPlayer(rejoiningGlider);
        scheduler.tick(3);
        assertFalse(rejoiningGlider.isGliding(), "Joining directly into allow-elytra=false world mid-glide must stop gliding");
        assertTrue(rejoiningGlider.hasPotionEffect(PotionEffectType.SLOW_FALLING));

        // 9. 热重载新启用 allow-elytra: false 时立刻停止在线玩家滑翔并给缓降
        PlayerMock reloadGlider = server.addPlayer("ReloadGlider");
        reloadGlider.setOp(false);
        reloadGlider.setGameMode(GameMode.SURVIVAL);
        reloadGlider.teleport(new Location(resourceWorld, 0.5, 95.0, 0.5));
        reloadGlider.setOnGround(false);
        reloadGlider.setGliding(true);
        worldMod.moduleConfig().set("worlds.world_resource.allow-elytra", false);
        worldMod.moduleConfig().set("rules.allow-elytra-bypass-creative", false);
        worldMod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.WORLD));
        assertFalse(reloadGlider.isGliding(), "Reloading allow-elytra=false must stop online gliding player");
        assertTrue(reloadGlider.hasPotionEffect(PotionEffectType.SLOW_FALLING));
        assertFalse(worldMod.config().allowElytraBypassCreative());

        // 当 allow-elytra-bypass-creative=false 时，无显式权限的创造玩家亦受限
        PlayerMock creativeNoPerm = server.addPlayer("CreativeBlocked");
        creativeNoPerm.setOp(false);
        creativeNoPerm.setGameMode(GameMode.CREATIVE);
        assertFalse(worldMod.isElytraAllowedForPlayer(creativeNoPerm, "worlds_mx1"));

        // 10. /world info 正确展示飞行与鞘翅状态
        drainMessages(survivalOp);
        assertTrue(survivalOp.performCommand("world info mx1"));
        List<String> infoLines = drainAllPlain(survivalOp);
        assertTrue(infoLines.stream().anyMatch(l -> l.contains("鞘翅") && l.contains("禁止")),
                "/world info must display allow-elytra status, got: " + infoLines);
    }

    // =========================================================================
    // 10. 死亡清除上次位置、禁止记录死亡/重生坐标与无上次位置动作链（on-enter-without-lastpos）
    // =========================================================================

    @Test
    void deathClearsLastLocationGuardsRespawnDepartureAndRunsNoLastPosActions() throws Exception {
        assertTrue(plugin.enableModuleAndSave(ModuleIds.WORLD));
        WorldModule worldMod = (WorldModule) plugin.moduleManager().getModule(ModuleIds.WORLD).orElseThrow();
        worldMod.moduleConfig().set("defaults.teleport.cooldown-seconds", 0);
        worldMod.moduleConfig().set("defaults.teleport.warmup-seconds", 0);
        worldMod.moduleConfig().set("defaults.clear-last-location-on-death", true);
        worldMod.moduleConfig().set("worlds.world.remember-last-location", true);
        worldMod.moduleConfig().set("worlds.world.clear-last-location-on-death", true);
        worldMod.moduleConfig().set("worlds.world.on-enter-without-lastpos", List.of(
                "[delay:1][message] <gold>NO_LASTPOS_TRIGGERED:%world%:%from_world%"
        ));
        worldMod.moduleConfig().set("worlds.world_resource.remember-last-location", true);
        worldMod.moduleConfig().set("worlds.world_resource.clear-last-location-on-death", false);
        worldMod.moduleConfig().set("worlds.world_arena.remember-last-location", false);
        worldMod.saveModuleConfig();
        assertTrue(plugin.reloadSingleModule(ModuleIds.WORLD));

        prepareSafeSpot(mainWorld, 40, 65, 40);
        prepareSafeSpot(mainWorld, 120, 65, 120);
        prepareSafeSpot(resourceWorld, 55, 65, 55);
        prepareSafeSpot(resourceWorld, 99, 65, 99);
        prepareSafeSpot(arenaWorld, 0, 64, 0);

        PlayerMock hero = server.addPlayer("DeathGuardHero");
        hero.setOp(false);
        hero.teleport(new Location(mainWorld, 40.5, 65.0, 40.5));
        scheduler.tick(3);

        // 1. 正常存活离开 world -> 记录上次位置 (40.5, 65, 40.5)，再 /world world 回到该点且不触发 on-enter-without-lastpos
        assertTrue(hero.performCommand("world world_arena"));
        assertEquals("world_arena", hero.getWorld().getName());
        Optional<WorldRepository.WorldLastLocationRecord> livingSaved = worldMod.repository()
                .findLastLocationAsync(hero.getUniqueId(), "survival-1", "world").join();
        assertTrue(livingSaved.isPresent(), "Living departure from world must save last location");
        assertEquals(40.5, livingSaved.get().location().x(), 0.2);

        drainMessages(hero);
        assertTrue(hero.performCommand("world world"));
        scheduler.tick(3);
        assertEquals("world", hero.getWorld().getName());
        assertEquals(40.5, hero.getLocation().getX(), 1.0, "Normal return with lastpos must go to saved living spot");
        List<String> returnWithLastPosMsgs = drainAllPlain(hero);
        assertTrue(returnWithLastPosMsgs.stream().noneMatch(m -> m.contains("NO_LASTPOS_TRIGGERED")),
                "Returning to saved last location must NOT trigger on-enter-without-lastpos: " + returnWithLastPosMsgs);

        // 2. 在 world 的 (120.5, 65, 120.5) 死亡 -> 立即清空缓存与数据库记录，并发送跨服删除同步
        Location deathSpot = new Location(mainWorld, 120.5, 65.0, 120.5);
        hero.teleport(deathSpot);
        fakeBus.published.clear();
        Bukkit.getPluginManager().callEvent(new PlayerDeathEvent(hero, null, List.of(), 0, (Component) null));

        assertFalse(worldMod.getCachedLastLocations(hero.getUniqueId()).containsKey("survival-1:world"),
                "Cached last location for death world must be cleared immediately");
        assertTrue(worldMod.repository().findLastLocationAsync(hero.getUniqueId(), "survival-1", "world").join().isEmpty(),
                "Database last location for death world must be deleted on death");
        assertTrue(fakeBus.published.stream().anyMatch(m ->
                        m.payload().contains(WorldModule.ACTION_LASTPOS_SYNC)
                                && m.payload().contains("\"world\":\"world\"")
                                && m.payload().contains("\"deleted\":true")
                                && m.payload().contains("\"clearAll\":false")),
                "Death clear must broadcast cross-server lastpos deletion");

        // 3. 死亡后重生跨世界（PlayerTeleportEvent 与 spawn:respawn 传送钩子）均不得把死亡点写回上次位置
        Location arenaSpawn = new Location(arenaWorld, 0.5, 64.0, 0.5);
        Bukkit.getPluginManager().callEvent(new PlayerTeleportEvent(
                hero, deathSpot, arenaSpawn, PlayerTeleportEvent.TeleportCause.PLUGIN));
        assertTrue(worldMod.repository().findLastLocationAsync(hero.getUniqueId(), "survival-1", "world").join().isEmpty(),
                "Respawn PlayerTeleportEvent must NOT record death spot into last location");

        plugin.teleportService().teleport(hero, ServerLocation.fromBukkit("survival-1", arenaSpawn),
                TeleportOptions.builder().warmupSeconds(0).bypassWarmup(true).safeLocation(false).reason("spawn:respawn").build()).join();
        Bukkit.getPluginManager().callEvent(new PlayerChangedWorldEvent(hero, mainWorld));
        assertTrue(worldMod.repository().findLastLocationAsync(hero.getUniqueId(), "survival-1", "world").join().isEmpty(),
                "spawn:respawn teleport must NOT record death spot into last location");

        // 4. 在主城重生后，通过控制台命令 yess:world tp world <player> 回到主世界 -> 落世界出生点（非死亡点）且触发 on-enter-without-lastpos
        drainMessages(hero);
        assertTrue(Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "world tp world " + hero.getName()));
        scheduler.tick(3);
        assertEquals("world", hero.getWorld().getName());
        assertEquals(0.5, hero.getLocation().getX(), 1.5, "Returning after death must land at world spawn, not death spot");
        assertTrue(Math.abs(hero.getLocation().getX() - 120.5) > 20.0, "Must not return to death location");
        List<String> noLastPosMsgs = drainAllPlain(hero);
        assertTrue(noLastPosMsgs.stream().anyMatch(m -> m.contains("NO_LASTPOS_TRIGGERED:world:world_arena")),
                "Entering without lastpos must run on-enter-without-lastpos, got: " + noLastPosMsgs);

        // 5. 显式 --spawn / /world spawn 强制回出生点时，绝不触发 on-enter-without-lastpos
        hero.teleport(arenaSpawn);
        worldMod.repository().deleteLastLocationAsync(hero.getUniqueId(), "survival-1", "world").join();
        drainMessages(hero);
        assertTrue(hero.performCommand("world spawn world"));
        scheduler.tick(3);
        assertEquals("world", hero.getWorld().getName());
        List<String> forceSpawnMsgs = drainAllPlain(hero);
        assertTrue(forceSpawnMsgs.stream().noneMatch(m -> m.contains("NO_LASTPOS_TRIGGERED")),
                "Explicit /world spawn must NOT trigger on-enter-without-lastpos: " + forceSpawnMsgs);

        // 6. 死亡界面直接退服 -> 不得把死亡坐标写入上次位置
        PlayerMock quitDead = server.addPlayer("QuitOnDeathScreen");
        quitDead.setOp(false);
        quitDead.teleport(deathSpot);
        Bukkit.getPluginManager().callEvent(new PlayerDeathEvent(quitDead, null, List.of(), 0, (Component) null));
        Bukkit.getPluginManager().callEvent(new PlayerQuitEvent(quitDead, Component.empty()));
        assertTrue(worldMod.repository().findLastLocationAsync(quitDead.getUniqueId(), "survival-1", "world").join().isEmpty(),
                "Quitting after death must NOT record death spot as last location");

        // 7. 单世界覆写 clear-last-location-on-death: false -> 死亡保留生前旧坐标，且不覆盖为死亡点
        PlayerMock keeper = server.addPlayer("KeepOldLastPos");
        keeper.setOp(false);
        keeper.teleport(new Location(resourceWorld, 55.5, 65.0, 55.5));
        assertTrue(keeper.performCommand("world world_arena"));
        assertEquals(55.5, worldMod.repository()
                .findLastLocationAsync(keeper.getUniqueId(), "survival-1", "world_resource").join()
                .orElseThrow().location().x(), 0.2);

        keeper.teleport(new Location(resourceWorld, 99.5, 65.0, 99.5));
        Bukkit.getPluginManager().callEvent(new PlayerDeathEvent(keeper, null, List.of(), 0, (Component) null));
        Bukkit.getPluginManager().callEvent(new PlayerTeleportEvent(
                keeper, new Location(resourceWorld, 99.5, 65.0, 99.5), arenaSpawn, PlayerTeleportEvent.TeleportCause.PLUGIN));
        WorldRepository.WorldLastLocationRecord kept = worldMod.repository()
                .findLastLocationAsync(keeper.getUniqueId(), "survival-1", "world_resource").join().orElseThrow();
        assertEquals(55.5, kept.location().x(), 0.2,
                "clear-last-location-on-death=false must preserve prior living lastpos without overwriting with death spot");

        // 8. 同世界床重生后 4 tick 解除死亡离境保护，后续正常存活离开可重新记录上次位置
        PlayerMock bedPlayer = server.addPlayer("SameWorldBedRespawn");
        bedPlayer.setOp(false);
        bedPlayer.teleport(deathSpot);
        Bukkit.getPluginManager().callEvent(new PlayerDeathEvent(bedPlayer, null, List.of(), 0, (Component) null));
        Location bedSpot = new Location(mainWorld, 40.5, 65.0, 40.5);
        bedPlayer.teleport(bedSpot);
        Bukkit.getPluginManager().callEvent(new PlayerPostRespawnEvent(bedPlayer, bedSpot, true));
        scheduler.tick(5);
        assertTrue(bedPlayer.performCommand("world world_arena"));
        Optional<WorldRepository.WorldLastLocationRecord> afterBedLeave = worldMod.repository()
                .findLastLocationAsync(bedPlayer.getUniqueId(), "survival-1", "world").join();
        assertTrue(afterBedLeave.isPresent(), "After same-world respawn guard expires, living departure must record normally");
        assertEquals(40.5, afterBedLeave.get().location().x(), 0.2);

        // 9. /world info 正确展示死亡清除状态
        drainMessages(hero);
        assertTrue(hero.performCommand("world info world"));
        List<String> infoWorld = drainAllPlain(hero);
        assertTrue(infoWorld.stream().anyMatch(l -> l.contains("死亡清除") && l.contains("开启")),
                "/world info must display clear-last-location-on-death=true: " + infoWorld);
    }

    // ==================== 辅助工具 ====================

    private static void prepareSafeSpot(World w, int x, int y, int z) {
        w.getBlockAt(x, y - 1, z).setType(Material.STONE);
        w.getBlockAt(x, y, z).setType(Material.AIR);
        w.getBlockAt(x, y + 1, z).setType(Material.AIR);
    }

    private static String nextPlain(PlayerMock player) {
        Component comp = player.nextComponentMessage();
        return comp == null ? null : PlainTextComponentSerializer.plainText().serialize(comp);
    }

    private static void drainMessages(PlayerMock player) {
        while (player.nextComponentMessage() != null) {
            // drain
        }
    }

    private static List<String> drainAllPlain(PlayerMock player) {
        List<String> list = new ArrayList<>();
        String line;
        while ((line = nextPlain(player)) != null) {
            list.add(line);
        }
        return list;
    }

    private static List<Component> drainAllComponents(PlayerMock player) {
        List<Component> list = new ArrayList<>();
        Component comp;
        while ((comp = player.nextComponentMessage()) != null) {
            list.add(comp);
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

    private static boolean hasColoredText(Component component, String expectedText, NamedTextColor expectedColor) {
        return hasColoredText(component, expectedText, expectedColor, null);
    }

    private static boolean hasColoredText(
            Component component,
            String expectedText,
            NamedTextColor expectedColor,
            net.kyori.adventure.text.format.TextColor inheritedColor
    ) {
        net.kyori.adventure.text.format.TextColor effective = component.color() != null ? component.color() : inheritedColor;
        if (component instanceof TextComponent tc && tc.content().contains(expectedText) && expectedColor.equals(effective)) {
            return true;
        }
        for (Component child : component.children()) {
            if (hasColoredText(child, expectedText, expectedColor, effective)) {
                return true;
            }
        }
        return false;
    }

    private record PublishedMessage(String channel, String payload) {
    }

    private static final class InMemoryCrossServerBus implements CrossServerBus {
        private final String serverId;
        private final Map<String, List<Consumer<BusMessage>>> listeners = new ConcurrentHashMap<>();
        final List<PublishedMessage> published = new CopyOnWriteArrayList<>();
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
            published.add(new PublishedMessage(channel, payload));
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
