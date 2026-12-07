package cn.yvmou.yess.module;

import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.database.DatabaseType;
import cn.yvmou.ylib.database.SchemaMigration;
import cn.yvmou.ylib.database.SqlFunction;
import cn.yvmou.ylib.messaging.BusMessage;
import cn.yvmou.ylib.messaging.BusSubscription;
import cn.yvmou.ylib.messaging.CrossServerBus;
import cn.yvmou.ylib.messaging.CrossServerMode;
import cn.yvmou.ylib.scheduler.TestScheduler;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.ModuleIds;
import cn.yvmou.yess.core.ServerLocation;
import cn.yvmou.yess.module.moderation.DurationParser;
import cn.yvmou.yess.module.moderation.ModerationConfig;
import cn.yvmou.yess.module.moderation.ModerationModule;
import cn.yvmou.yess.module.moderation.PunishmentRecord;
import cn.yvmou.yess.module.moderation.PunishmentRepository;
import cn.yvmou.yess.module.moderation.PunishmentType;
import cn.yvmou.yess.module.nick.NickModule;
import cn.yvmou.yess.module.nick.NickValidator;
import cn.yvmou.yess.module.portalregion.PortalActionType;
import cn.yvmou.yess.module.portalregion.PortalRegion;
import cn.yvmou.yess.module.portalregion.PortalRegionModule;
import cn.yvmou.yess.module.portalregion.VanillaPortalRules;
import cn.yvmou.yess.module.signext.SignActionType;
import cn.yvmou.yess.module.signext.SignExtModule;
import cn.yvmou.yess.module.signext.SignParser;
import cn.yvmou.yess.sync.CrossServerMessage;
import cn.yvmou.yess.sync.CrossServerService;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.jetbrains.annotations.NotNull;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.mockbukkit.mockbukkit.MockBukkit;
import org.mockbukkit.mockbukkit.ServerMock;
import org.mockbukkit.mockbukkit.entity.PlayerMock;

import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 管理与扩展模块组（nick / sign-ext / portal-region / moderation）单元与集成测试套件。
 */
class AdminModulesTest {

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    @TempDir
    Path tempDir;

    private ServerMock server;
    private TestScheduler scheduler;
    private InMemoryBus fakeBus;
    private YEssPlugin plugin;

    @AfterEach
    void tearDown() {
        YEssPlugin.setTestOverrides(null);
        if (MockBukkit.isMocked()) {
            MockBukkit.unmock();
        }
        server = null;
        scheduler = null;
        fakeBus = null;
        plugin = null;
    }

    private void bootPlugin() {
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
        // 打开配置中的跨服标志并写盘重载，以便测试跨服总线发布与订阅
        plugin.getConfig().set("cross-server.enabled", true);
        plugin.saveConfig();
        plugin.reloadCore();
    }

    // =========================================================================
    // 1. 模块配置资源 UTF-8 无 BOM 与结构校验
    // =========================================================================

    @Test
    void allFourModuleConfigsAreValidUtf8WithoutBomAndHaveExpectedDefaults() throws IOException {
        String[] paths = {
                "modules/nick.yml",
                "modules/sign-ext.yml",
                "modules/portal-region.yml",
                "modules/moderation.yml"
        };
        for (String path : paths) {
            byte[] bytes = readResourceBytes(path);
            assertTrue(bytes.length > 0, "Empty resource: " + path);
            boolean hasBom = bytes.length >= 3
                    && (bytes[0] & 0xFF) == 0xEF
                    && (bytes[1] & 0xFF) == 0xBB
                    && (bytes[2] & 0xFF) == 0xBF;
            assertFalse(hasBom, "Resource must be UTF-8 without BOM: " + path);

            YamlConfiguration yaml = loadResourceYaml(path);
            assertNotNull(yaml.getConfigurationSection("messages"), "Missing messages section in " + path);
        }

        // 确认 moderation 默认关闭 inventory-inspect 以避让 OpenInv
        YamlConfiguration modYaml = loadResourceYaml("modules/moderation.yml");
        ModerationConfig modCfg = ModerationConfig.from(modYaml);
        assertTrue(modCfg.punishmentsEnabled());
        assertTrue(modCfg.muteEnabled());
        assertTrue(modCfg.freezeEnabled());
        assertTrue(modCfg.gamemodeEnabled());
        assertTrue(modCfg.vanishEnabled());
        assertFalse(modCfg.inventoryInspectEnabled(), "inventory-inspect must default to false to avoid OpenInv conflict");
        assertTrue(modCfg.staffChatEnabled());
        assertTrue(modCfg.sudoEnabled());
    }

    // =========================================================================
    // 2. 时长解析（DurationParser）测试
    // =========================================================================

    @Test
    void durationParserSupportsUnitsCompoundAndRejectsInvalidInputs() {
        assertEquals(30_000L, DurationParser.parseMillis("30s").orElseThrow());
        assertEquals(600_000L, DurationParser.parseMillis("10m").orElseThrow());
        assertEquals(7_200_000L, DurationParser.parseMillis("2h").orElseThrow());
        assertEquals(7L * 86_400_000L, DurationParser.parseMillis("7d").orElseThrow());
        assertEquals(7L * 86_400_000L, DurationParser.parseMillis("1w").orElseThrow());
        assertEquals(86_400_000L + 12 * 3_600_000L + 30 * 60_000L, DurationParser.parseMillis("1d12h30m").orElseThrow());
        assertEquals(600_000L, DurationParser.parseMillis("10M").orElseThrow());

        assertTrue(DurationParser.isPermanentKeyword("perm"));
        assertTrue(DurationParser.isPermanentKeyword("PERMANENT"));
        assertTrue(DurationParser.isPermanentKeyword("-1"));
        assertFalse(DurationParser.isPermanentKeyword("10m"));

        assertTrue(DurationParser.parseMillis("").isEmpty());
        assertTrue(DurationParser.parseMillis("0s").isEmpty());
        assertTrue(DurationParser.parseMillis("-5m").isEmpty());
        assertTrue(DurationParser.parseMillis("10x").isEmpty());
        assertTrue(DurationParser.parseMillis("abc").isEmpty());
        assertTrue(DurationParser.parseMillis("10mabc").isEmpty());

        assertEquals("永久", DurationParser.formatRemaining(-1L, 1000L));
        assertEquals("已过期", DurationParser.formatRemaining(1000L, 2000L));
        assertTrue(DurationParser.formatDuration(7L * 86_400_000L + 7_200_000L).contains("7天"));
    }

    // =========================================================================
    // 3. Punishment 表 SQLite 迁移与封禁/解封/禁言/历史 CRUD 测试
    // =========================================================================

    @Test
    void punishmentRepositoryMigrationAndFullCrudOnSqlite() throws Exception {
        SqliteTestDatabase db = new SqliteTestDatabase(tempDir.resolve("punishments.db"), "yess_");
        db.open();
        try {
            PunishmentRepository repo = new PunishmentRepository(db);
            SchemaMigration migration = SchemaMigration.create("yess:moderation");
            repo.initSchema(migration);
            // 二次迁移必须幂等（版本已记录）
            assertEquals(1, migration.getCurrentVersion(db));
            assertEquals(0, migration.migrate(db));

            UUID targetUuid = UUID.randomUUID();
            UUID actorUuid = UUID.randomUUID();
            long t0 = 1_700_000_000_000L;

            // 1. 临时封禁 -> 生效中 -> 过期后自动失效
            PunishmentRecord tempBan = repo.issueExclusive(
                    PunishmentType.BAN, targetUuid, "Griefer",
                    actorUuid, "Admin", "破坏建筑", t0, t0 + 60_000L
            );
            assertTrue(tempBan.id() > 0L);
            assertTrue(repo.findActive(targetUuid, PunishmentType.BAN, t0 + 10_000L).isPresent());
            assertTrue(repo.findActive(targetUuid, PunishmentType.BAN, t0 + 61_000L).isEmpty(), "Expired tempban must auto-deactivate");

            // 2. 永久封禁 -> 解封 -> 不再生效
            PunishmentRecord permBan = repo.issueExclusive(
                    PunishmentType.BAN, targetUuid, "Griefer",
                    null, "CONSOLE", "严重作弊", t0 + 70_000L, -1L
            );
            assertTrue(permBan.isPermanent());
            assertTrue(repo.findActive(targetUuid, PunishmentType.BAN, t0 + 999_999L).isPresent());
            assertEquals(1, repo.revokeActive(targetUuid, PunishmentType.BAN, "Moderator", t0 + 80_000L));
            assertEquals(0, repo.revokeActive(targetUuid, PunishmentType.BAN, "Moderator", t0 + 81_000L));
            assertTrue(repo.findActive(targetUuid, PunishmentType.BAN, t0 + 82_000L).isEmpty());

            // 3. 禁言 + 覆盖新禁言 + 解禁
            PunishmentRecord mute1 = repo.issueExclusive(
                    PunishmentType.MUTE, targetUuid, "Griefer",
                    actorUuid, "Admin", "刷屏", t0 + 90_000L, t0 + 150_000L
            );
            PunishmentRecord mute2 = repo.issueExclusive(
                    PunishmentType.MUTE, targetUuid, "Griefer",
                    actorUuid, "Admin", "辱骂", t0 + 100_000L, t0 + 700_000L
            );
            Optional<PunishmentRecord> activeMute = repo.findActive(targetUuid, PunishmentType.MUTE, t0 + 120_000L);
            assertTrue(activeMute.isPresent());
            assertEquals(mute2.id(), activeMute.get().id());
            assertEquals("辱骂", activeMute.get().reason());
            assertTrue(mute1.id() < mute2.id());
            assertEquals(1, repo.revokeActive(targetUuid, PunishmentType.MUTE, "Admin", t0 + 130_000L));

            // 4. 警告与踢出审计 + 全历史倒序查询
            repo.insert(PunishmentType.WARN, targetUuid, "Griefer", actorUuid, "Admin", "第一次警告", t0 + 140_000L, -1L, true);
            repo.insert(PunishmentType.KICK, targetUuid, "Griefer", actorUuid, "Admin", "挂机卡位", t0 + 150_000L, -1L, false);

            List<PunishmentRecord> history = repo.findHistory(targetUuid, 20);
            assertEquals(6, history.size());
            assertEquals(PunishmentType.KICK, history.get(0).type());
            assertEquals(PunishmentType.WARN, history.get(1).type());
        } finally {
            db.close();
        }
    }

    // =========================================================================
    // 4. 昵称校验器（NickValidator）正则 / 长度 / 权限 / 黑名单测试
    // =========================================================================

    @Test
    void nickValidatorEnforcesLengthRegexBlacklistAndFormatPermissions() {
        NickValidator validator = new NickValidator(
                2, 12, 48,
                "^[\\p{L}\\p{N}_\\-]+$",
                List.of("admin", "服主")
        );

        // 正常中文/英文纯文本
        var okPlain = validator.validate("星辰_01", false, false);
        assertTrue(okPlain.valid());
        assertEquals("星辰_01", okPlain.plainText());

        // 过短与过长
        assertEquals(NickValidator.ErrorCode.TOO_SHORT, validator.validate("A", false, false).errorCode());
        assertEquals(NickValidator.ErrorCode.TOO_LONG, validator.validate("TooLongNickname123", false, false).errorCode());

        // 原始长度超限
        assertEquals(NickValidator.ErrorCode.RAW_TOO_LONG,
                validator.validate("<gradient:#111111:#222222:#333333:#444444>Star</gradient>", true, true).errorCode());

        // 非法字符正则拦截
        assertEquals(NickValidator.ErrorCode.INVALID_CHARACTERS, validator.validate("Bad!@#", false, false).errorCode());

        // 黑名单大小写不敏感拦截
        assertEquals(NickValidator.ErrorCode.BLACKLISTED, validator.validate("SuperADMIN99", false, false).errorCode());
        assertEquals(NickValidator.ErrorCode.BLACKLISTED, validator.validate("我是服主", false, false).errorCode());

        // 颜色权限门禁
        assertEquals(NickValidator.ErrorCode.NO_COLOR_PERMISSION, validator.validate("&bHero", false, false).errorCode());
        var okLegacy = validator.validate("&bHero", true, false);
        assertTrue(okLegacy.valid());
        assertEquals("Hero", okLegacy.plainText());

        // MiniMessage 权限门禁（可视长度不计标签）
        assertEquals(NickValidator.ErrorCode.NO_MINIMESSAGE_PERMISSION,
                validator.validate("<aqua>Hero</aqua>", true, false).errorCode());
        var okMini = validator.validate("<gradient:#38BDF8:#818CF8>Hero</gradient>", true, true);
        assertTrue(okMini.valid());
        assertEquals("Hero", okMini.plainText());
    }

    // =========================================================================
    // 5. 区域传送门 AABB 判定与原版维度传送门规则测试
    // =========================================================================

    @Test
    void portalRegionAabbNormalizationAndVanillaPortalRulesWork() {
        // 故意传反的 min/max 坐标必须自动归一化
        PortalRegion region = new PortalRegion(
                "lobby_gate", true, "world",
                10, 70, 20,
                5, 64, 15,
                PortalActionType.SERVER, "lobby", null, null,
                5, "yess.vip", null
        );

        assertEquals(5, region.minX());
        assertEquals(10, region.maxX());
        assertEquals(64, region.minY());
        assertEquals(70, region.maxY());
        assertEquals(15, region.minZ());
        assertEquals(20, region.maxZ());

        assertTrue(region.containsBlock("world", 5, 64, 15));
        assertTrue(region.containsBlock("WORLD", 10, 70, 20));
        assertTrue(region.containsBlock("world", 7, 66, 18));
        assertFalse(region.containsBlock("world", 4, 66, 18));
        assertFalse(region.containsBlock("world", 7, 71, 18));
        assertFalse(region.containsBlock("world_nether", 7, 66, 18));

        assertEquals(Optional.of(PortalActionType.COMMAND_CONSOLE), PortalActionType.parse("command-console"));
        assertTrue(PortalActionType.parse("unknown").isEmpty());

        VanillaPortalRules rules = new VanillaPortalRules(
                true, 3, false,
                Map.of(
                        VanillaPortalRules.VanillaPortalType.NETHER, List.of("world_event"),
                        VanillaPortalRules.VanillaPortalType.END, List.of("*"),
                        VanillaPortalRules.VanillaPortalType.END_GATEWAY, List.of("world_the_end")
                )
        );
        assertTrue(rules.isDisabled(VanillaPortalRules.VanillaPortalType.NETHER, "WORLD_EVENT"));
        assertFalse(rules.isDisabled(VanillaPortalRules.VanillaPortalType.NETHER, "world"));
        assertTrue(rules.isDisabled(VanillaPortalRules.VanillaPortalType.END, "any_world"));
        assertTrue(rules.isDisabled(VanillaPortalRules.VanillaPortalType.END_GATEWAY, "world_the_end"));
    }

    // =========================================================================
    // 6. 功能木牌解析与彩色渲染测试
    // =========================================================================

    @Test
    void signParserParsesAllTypesConsoleCommandAndColorRendering() {
        var warp = SignParser.parsePlainLines(List.of("&1[Warp]", "market", "", "")).orElseThrow();
        assertEquals(SignActionType.WARP, warp.type());
        assertEquals("market", warp.argument());
        assertTrue(SignParser.hasValidArguments(warp));

        var missingWarp = SignParser.parsePlainLines(List.of("[Warp]", "   ", "", "")).orElseThrow();
        assertFalse(SignParser.hasValidArguments(missingWarp));

        var serverSign = SignParser.parsePlainLines(List.of("[server]", "lobby", "", "")).orElseThrow();
        assertEquals(SignActionType.SERVER, serverSign.type());
        assertEquals("lobby", serverSign.argument());

        var consoleCmd = SignParser.parsePlainLines(List.of("[Command]", "console:give %player%", "diamond 1", "")).orElseThrow();
        assertEquals(SignActionType.COMMAND, consoleCmd.type());
        assertTrue(consoleCmd.consoleCommand());
        assertEquals("give %player% diamond 1", consoleCmd.argument());
        assertEquals("give Steve diamond 1",
                SignParser.applyCommandPlaceholders(consoleCmd.argument(), "Steve", "u-1"));

        var playerCmd = SignParser.parsePlainLines(List.of("[Command]", "/spawn", "", "")).orElseThrow();
        assertFalse(playerCmd.consoleCommand());
        assertEquals("spawn", playerCmd.argument());

        var heal = SignParser.parsePlainLines(List.of("[Heal]", "", "", "")).orElseThrow();
        assertTrue(SignParser.hasValidArguments(heal));

        // 仅允许传统颜色码时不应解析 MiniMessage 标签
        Component legacyOnly = SignParser.renderSignLine("&aHello <red>Tag", true, false);
        assertEquals("Hello <red>Tag", PLAIN.serialize(legacyOnly));

        Component withMini = SignParser.renderSignLine("<aqua>Hello</aqua>", false, true);
        assertEquals("Hello", PLAIN.serialize(withMini));
    }

    // =========================================================================
    // 7. MockBukkit 集成测试：nick 模块（命令、缓存、防冒充、PAPI、跨服同步、零泄漏停用）
    // =========================================================================

    @Test
    void nickModuleFullLifecycleAndCrossServerIntegration() throws Exception {
        bootPlugin();

        // 默认严格关闭
        assertFalse(plugin.moduleManager().getModule(ModuleIds.NICK).orElseThrow().isEnabled());
        assertTrue(plugin.enableModuleAndSave(ModuleIds.NICK));
        NickModule nickMod = (NickModule) plugin.moduleManager().getModule(ModuleIds.NICK).orElseThrow();

        PlayerMock alice = server.addPlayer("Alice");
        PlayerMock bob = server.addPlayer("Bob");
        alice.addAttachment(plugin, NickModule.PERM_USE, true);
        alice.addAttachment(plugin, NickModule.PERM_COLOR, true);
        alice.addAttachment(plugin, NickModule.PERM_REALNAME, true);

        // 无昵称时 %yess_nick% 回退原名
        assertEquals("Alice", plugin.placeholders().resolve(alice, "nick"));

        // 防止冒充 Bob 用户名
        server.dispatchCommand(alice, "nick Bob");
        assertNull(nickMod.getCachedRawNickname(alice.getUniqueId()));

        // 设置彩色昵称 -> 持久化到 player_kv + 更新 displayName / playerListName / PAPI
        server.dispatchCommand(alice, "nick &bStarLight");
        assertEquals("&bStarLight", nickMod.getCachedRawNickname(alice.getUniqueId()));
        assertEquals("StarLight", PLAIN.serialize(alice.displayName()));
        assertEquals("StarLight", PLAIN.serialize(alice.playerListName()));
        assertTrue(plugin.placeholders().resolve(alice, "nick").contains("StarLight"));
        assertEquals(Optional.of("&bStarLight"), plugin.storage().getPlayerKv(alice.getUniqueId(), "nick", "nickname"));

        // /realname 模糊反查
        alice.nextMessage(); // 消耗之前的消息
        server.dispatchCommand(alice, "realname star");
        StringBuilder rnOutput = new StringBuilder();
        String line;
        while ((line = alice.nextMessage()) != null) {
            rnOutput.append(line).append('\n');
        }
        assertTrue(rnOutput.toString().contains("Alice"), "Expected /realname output to include Alice, got: " + rnOutput);

        // 模拟远端跨服 sync 广播刷新 Bob 的昵称
        CrossServerMessage remoteSync = CrossServerMessage.builder("survival-2", ModuleIds.NICK, NickModule.ACTION_SYNC)
                .put("uuid", bob.getUniqueId())
                .put("rawNick", "<gold>BuilderBob</gold>")
                .put("plainNick", "BuilderBob")
                .build();
        fakeBus.deliverFromRemote(CrossServerService.busChannelForModule(ModuleIds.NICK), "survival-2", remoteSync.toJson());
        assertEquals("BuilderBob", PLAIN.serialize(bob.displayName()));

        // /nick off 恢复原名
        server.dispatchCommand(alice, "nick off");
        assertNull(nickMod.getCachedRawNickname(alice.getUniqueId()));
        assertTrue(plugin.storage().getPlayerKv(alice.getUniqueId(), "nick", "nickname").isEmpty());
        assertEquals("Alice", plugin.placeholders().resolve(alice, "nick"));

        // 停用模块：命令与 PAPI 自动清理
        assertTrue(plugin.disableModuleAndSave(ModuleIds.NICK));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("nick"));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("realname"));
        assertNull(plugin.placeholders().resolve(alice, "nick"));
    }

    // =========================================================================
    // 8. MockBukkit 集成测试：sign-ext 与 portal-region 模块
    // =========================================================================

    @Test
    void signExtPermissionsColorRenderingAndInteractiveActions() {
        bootPlugin();
        assertTrue(plugin.enableModuleAndSave(ModuleIds.SIGN_EXT));

        World world = server.addSimpleWorld("world");
        Block signBlock = world.getBlockAt(0, 64, 0);
        signBlock.setType(Material.OAK_SIGN);

        PlayerMock player = server.addPlayer("SignUser");
        player.setHealth(10.0);
        player.setFoodLevel(6);

        // 1. 无创建权限时创建 [Heal] 木牌必须被取消
        SignChangeEvent deniedCreate = new SignChangeEvent(
                signBlock, player,
                new ArrayList<>(List.of(Component.text("[Heal]"), Component.empty(), Component.empty(), Component.empty())),
                Side.FRONT
        );
        server.getPluginManager().callEvent(deniedCreate);
        assertTrue(deniedCreate.isCancelled(), "Creating [Heal] sign without permission must be cancelled");

        // 2. 拥有 yess.sign.create.heal 后允许创建，首行自动渲染样式
        player.addAttachment(plugin, SignActionType.HEAL.createPermission(), true);
        SignChangeEvent allowedCreate = new SignChangeEvent(
                signBlock, player,
                new ArrayList<>(List.of(Component.text("[Heal]"), Component.empty(), Component.empty(), Component.empty())),
                Side.FRONT
        );
        server.getPluginManager().callEvent(allowedCreate);
        assertFalse(allowedCreate.isCancelled());
        assertEquals("[Heal]", PLAIN.serialize(allowedCreate.line(0)));

        // 3. 普通彩色木牌渲染（yess.sign.color）
        player.addAttachment(plugin, SignExtModule.PERM_COLOR, true);
        SignChangeEvent colorSign = new SignChangeEvent(
                signBlock, player,
                new ArrayList<>(List.of(Component.text("&aWelcome"), Component.empty(), Component.empty(), Component.empty())),
                Side.FRONT
        );
        server.getPluginManager().callEvent(colorSign);
        assertFalse(colorSign.isCancelled());
        assertEquals("Welcome", PLAIN.serialize(colorSign.line(0)));

        // 4. [Command] console: 需要额外权限 yess.sign.create.command.console
        player.addAttachment(plugin, SignActionType.COMMAND.createPermission(), true);
        SignChangeEvent deniedConsole = new SignChangeEvent(
                signBlock, player,
                new ArrayList<>(List.of(Component.text("[Command]"), Component.text("console:say hi"), Component.empty(), Component.empty())),
                Side.FRONT
        );
        server.getPluginManager().callEvent(deniedConsole);
        assertTrue(deniedConsole.isCancelled(), "console: command sign requires yess.sign.create.command.console");

        // 5. 右键激活 [Heal] 木牌恢复满血
        Sign signState = (Sign) signBlock.getState();
        signState.getSide(Side.FRONT).line(0, Component.text("[Heal]"));
        signState.update();

        player.addAttachment(plugin, SignActionType.HEAL.usePermission(), true);
        PlayerInteractEvent interact = new PlayerInteractEvent(
                player, Action.RIGHT_CLICK_BLOCK, null, signBlock, BlockFace.NORTH, EquipmentSlot.HAND
        );
        server.getPluginManager().callEvent(interact);
        assertTrue(interact.isCancelled(), "Functional sign right-click must cancel vanilla sign edit");
        assertEquals(20.0, player.getHealth(), 1e-6);

        // 6. 右键激活 [Feed] 木牌恢复饱食度（跳过防手抖冷却测试换另一个玩家）
        PlayerMock hungry = server.addPlayer("HungryUser");
        hungry.setFoodLevel(4);
        hungry.addAttachment(plugin, SignActionType.FEED.usePermission(), true);
        signState.getSide(Side.FRONT).line(0, Component.text("[Feed]"));
        signState.update();
        PlayerInteractEvent feedInteract = new PlayerInteractEvent(
                hungry, Action.RIGHT_CLICK_BLOCK, null, signBlock, BlockFace.NORTH, EquipmentSlot.HAND
        );
        server.getPluginManager().callEvent(feedInteract);
        assertTrue(feedInteract.isCancelled());
        assertEquals(20, hungry.getFoodLevel());

        // 7. 右键激活 [Trash] 木牌打开垃圾桶界面
        PlayerMock cleaner = server.addPlayer("CleanerUser");
        cleaner.addAttachment(plugin, SignActionType.TRASH.usePermission(), true);
        signState.getSide(Side.FRONT).line(0, Component.text("[Trash]"));
        signState.update();
        PlayerInteractEvent trashInteract = new PlayerInteractEvent(
                cleaner, Action.RIGHT_CLICK_BLOCK, null, signBlock, BlockFace.NORTH, EquipmentSlot.HAND
        );
        server.getPluginManager().callEvent(trashInteract);
        assertTrue(trashInteract.isCancelled());
        assertEquals(36, cleaner.getOpenInventory().getTopInventory().getSize());
    }

    @Test
    void portalRegionTeleportTriggerAndVanillaPortalBlocking() throws Exception {
        bootPlugin();
        assertTrue(plugin.enableModuleAndSave(ModuleIds.PORTAL_REGION));
        PortalRegionModule portalMod = (PortalRegionModule) plugin.moduleManager().getModule(ModuleIds.PORTAL_REGION).orElseThrow();

        // 写入测试区域传送门与原版下界门禁用配置并热重载
        String customYaml = """
                regions:
                  - id: "test_tp"
                    enabled: true
                    world: "world"
                    min: { x: 10, y: 64, z: 10 }
                    max: { x: 12, y: 66, z: 12 }
                    action: "TELEPORT"
                    destination:
                      server: "survival-1"
                      world: "world"
                      x: 50.5
                      y: 70.0
                      z: 50.5
                    cooldown-seconds: 5
                  - id: "test_tp_msg"
                    enabled: true
                    world: "world"
                    min: { x: 20, y: 64, z: 20 }
                    max: { x: 22, y: 66, z: 22 }
                    action: "TELEPORT"
                    destination:
                      server: "survival-1"
                      world: "world"
                      x: 60.5
                      y: 70.0
                      z: 60.5
                    cooldown-seconds: 5
                    message: "<aqua>欢迎通过传送门前往竞技场！"
                vanilla-portals:
                  enabled: true
                  notify-cooldown-seconds: 1
                  disabled-worlds:
                    nether: ["world"]
                    end: []
                    end-gateway: []
                """;
        Files.writeString(portalMod.getConfigFile().toPath(), customYaml, StandardCharsets.UTF_8);
        assertTrue(plugin.reloadSingleModule(ModuleIds.PORTAL_REGION));
        assertEquals(2, portalMod.getLoadedRegions().size());

        World world = server.addSimpleWorld("world");
        PlayerMock player = server.addPlayer("Runner");
        Location outside = new Location(world, 5.5, 64.0, 5.5);
        player.teleport(outside);

        // 1. 方块坐标未变化（仅转头/微移）不应触发区域传送
        Location sameBlockTurn = new Location(world, 5.8, 64.0, 5.8, 90f, 10f);
        server.getPluginManager().callEvent(new PlayerMoveEvent(player, outside, sameBlockTurn));
        assertEquals(5.5, player.getLocation().getX(), 1e-6);

        // 2. 步入无自定义 message 的 AABB 区域 -> 仅收到 1 条核心「传送成功！」
        drainMessages(player);
        Location inside = new Location(world, 11.2, 65.0, 11.2);
        server.getPluginManager().callEvent(new PlayerMoveEvent(player, outside, inside));
        assertEquals(50.5, player.getLocation().getX(), 1e-6);
        assertEquals(70.0, player.getLocation().getY(), 1e-6);
        List<String> defaultPortalMsgs = new ArrayList<>();
        Component pm;
        while ((pm = player.nextComponentMessage()) != null) {
            defaultPortalMsgs.add(PLAIN.serialize(pm));
        }
        assertEquals(1, defaultPortalMsgs.size(), "Portal without custom message should send 1 core success msg: " + defaultPortalMsgs);
        assertTrue(defaultPortalMsgs.get(0).contains("传送成功"));

        // 2b. 步入带自定义 message 的 AABB 区域 -> 仅收到 1 条自定义消息（绝不叠发「传送成功！」）
        Location outside2 = new Location(world, 18.5, 65.0, 18.5);
        Location inside2 = new Location(world, 21.2, 65.0, 21.2);
        server.getPluginManager().callEvent(new PlayerMoveEvent(player, outside2, inside2));
        assertEquals(60.5, player.getLocation().getX(), 1e-6);
        List<String> customPortalMsgs = new ArrayList<>();
        while ((pm = player.nextComponentMessage()) != null) {
            customPortalMsgs.add(PLAIN.serialize(pm));
        }
        assertEquals(1, customPortalMsgs.size(), "Portal with custom message must send exactly 1 message: " + customPortalMsgs);
        assertTrue(customPortalMsgs.get(0).contains("欢迎通过传送门前往竞技场"));
        assertFalse(customPortalMsgs.get(0).contains("传送成功"));

        // 3. 原版下界门在 world 中被禁用；拥有 yess.portal.bypass 后放行
        PlayerPortalEvent blockedPortal = new PlayerPortalEvent(
                player, new Location(world, 0, 64, 0), null, PlayerTeleportEvent.TeleportCause.NETHER_PORTAL
        );
        server.getPluginManager().callEvent(blockedPortal);
        assertTrue(blockedPortal.isCancelled(), "Nether portal must be cancelled in disabled world");

        player.addAttachment(plugin, PortalRegionModule.PERM_BYPASS, true);
        PlayerPortalEvent bypassedPortal = new PlayerPortalEvent(
                player, new Location(world, 0, 64, 0), null, PlayerTeleportEvent.TeleportCause.NETHER_PORTAL
        );
        server.getPluginManager().callEvent(bypassedPortal);
        assertFalse(bypassedPortal.isCancelled(), "Player with yess.portal.bypass must bypass disabled portal");
    }

    // =========================================================================
    // 9. MockBukkit 集成测试：moderation 模块（子开关隔离、封禁、禁言、冻结、隐身、gm、sudo、热重载）
    // =========================================================================

    @Test
    void moderationSubFeatureTogglesPunishmentsFreezeVanishGamemodeAndSudo() throws Exception {
        bootPlugin();
        assertTrue(plugin.enableModuleAndSave(ModuleIds.MODERATION));
        ModerationModule mod = (ModerationModule) plugin.moduleManager().getModule(ModuleIds.MODERATION).orElseThrow();

        // 验证默认子开关：inventory-inspect 默认关闭 -> invsee/ecsee 绝不注册！
        assertFalse(plugin.ylib().getCommandManager().isRegistered("invsee"));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("ecsee"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("ban"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("tempban"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("mute"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("freeze"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("gm"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("vanish"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("staffchat"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("sudo"));

        PlayerMock staff = server.addPlayer("Staff");
        staff.setOp(true);
        PlayerMock victim = server.addPlayer("Victim");
        PlayerMock viewer = server.addPlayer("Viewer");

        // 1. /gm c 切换模式
        server.dispatchCommand(staff, "gm c Victim");
        assertEquals(GameMode.CREATIVE, victim.getGameMode());
        server.dispatchCommand(staff, "gm 0 Victim");
        assertEquals(GameMode.SURVIVAL, victim.getGameMode());
        assertEquals(GameMode.SPECTATOR, ModerationModule.parseGameMode("sp"));

        // 2. /vanish 隐身 + PAPI + player_kv 持久化 + 可见性控制
        assertEquals("false", plugin.placeholders().resolve(staff, "vanish"));
        server.dispatchCommand(staff, "vanish");
        assertTrue(mod.isVanished(staff.getUniqueId()));
        assertEquals("true", plugin.placeholders().resolve(staff, "vanish"));
        assertTrue(plugin.storage().getPlayerFlag(staff.getUniqueId(), ModuleIds.MODERATION, ModerationModule.KV_KEY_VANISHED, false));
        assertFalse(viewer.canSee(staff), "Normal viewer must not see vanished staff");

        // 3. /freeze 冻结拦截移动与破坏方块
        server.dispatchCommand(staff, "freeze Victim");
        assertTrue(mod.isFrozen(victim.getUniqueId()));
        World world = server.addSimpleWorld("world");
        Location p1 = new Location(world, 0.5, 64.0, 0.5);
        Location p2 = new Location(world, 3.5, 64.0, 0.5);
        PlayerMoveEvent moveEvent = new PlayerMoveEvent(victim, p1, p2);
        server.getPluginManager().callEvent(moveEvent);
        assertEquals(0.5, moveEvent.getTo().getX(), 1e-6, "Frozen player must be locked in place");

        BlockBreakEvent breakEvent = new BlockBreakEvent(world.getBlockAt(1, 64, 1), victim);
        server.getPluginManager().callEvent(breakEvent);
        assertTrue(breakEvent.isCancelled(), "Frozen player cannot break blocks");
        server.dispatchCommand(staff, "freeze Victim");
        assertFalse(mod.isFrozen(victim.getUniqueId()));

        // 4. /mute 10m 拦截私聊指令 & /unmute 放行
        server.dispatchCommand(staff, "mute Victim 10m 刷屏广告");
        PlayerCommandPreprocessEvent whisperBlocked = new PlayerCommandPreprocessEvent(victim, "/msg Viewer hi");
        server.getPluginManager().callEvent(whisperBlocked);
        assertTrue(whisperBlocked.isCancelled(), "Muted player must be blocked from whisper commands");

        server.dispatchCommand(staff, "unmute Victim");
        PlayerCommandPreprocessEvent whisperAllowed = new PlayerCommandPreprocessEvent(victim, "/msg Viewer hi");
        server.getPluginManager().callEvent(whisperAllowed);
        assertFalse(whisperAllowed.isCancelled(), "Unmuted player must be allowed to use whisper commands");

        // 5. /sudo 保护 yess.mod.sudo.exempt 目标
        victim.addAttachment(plugin, ModerationModule.PERM_SUDO_EXEMPT, true);
        staff.nextMessage();
        server.dispatchCommand(staff, "sudo Victim c:hello");
        String sudoReply = drainMessages(staff);
        assertTrue(sudoReply.contains("受保护") || sudoReply.contains("exempt"), "Sudo must reject exempt target, got: " + sudoReply);

        // 6. /ban + AsyncPlayerPreLoginEvent 异步拦截 + /unban 放行（完整支持离线 UUID）
        UUID offlineUuid = UUID.randomUUID();
        server.dispatchCommand(staff, "ban " + offlineUuid + " 离线封禁测试");
        @SuppressWarnings("removal")
        AsyncPlayerPreLoginEvent preLoginBlocked = new AsyncPlayerPreLoginEvent(
                "OfflineTarget", InetAddress.getLoopbackAddress(), offlineUuid
        );
        CompletableFuture.runAsync(() -> server.getPluginManager().callEvent(preLoginBlocked)).join();
        assertEquals(AsyncPlayerPreLoginEvent.Result.KICK_BANNED, preLoginBlocked.getLoginResult());

        server.dispatchCommand(staff, "unban " + offlineUuid);
        @SuppressWarnings("removal")
        AsyncPlayerPreLoginEvent preLoginAllowed = new AsyncPlayerPreLoginEvent(
                "OfflineTarget", InetAddress.getLoopbackAddress(), offlineUuid
        );
        CompletableFuture.runAsync(() -> server.getPluginManager().callEvent(preLoginAllowed)).join();
        assertEquals(AsyncPlayerPreLoginEvent.Result.ALLOWED, preLoginAllowed.getLoginResult());

        // 7. /warn + /history 校验
        server.dispatchCommand(staff, "warn Victim 请勿刷屏");
        List<PunishmentRecord> history = mod.repository().findHistory(victim.getUniqueId(), 10);
        assertTrue(history.stream().anyMatch(r -> r.type() == PunishmentType.WARN && r.reason().contains("请勿刷屏")));

        // 8. 热重载动态开启 inventory-inspect 并动态关闭 sudo
        YamlConfiguration updated = YamlConfiguration.loadConfiguration(mod.getConfigFile());
        updated.set("features.inventory-inspect", true);
        updated.set("features.sudo", false);
        updated.save(mod.getConfigFile());
        assertTrue(plugin.reloadSingleModule(ModuleIds.MODERATION));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("invsee"));
        assertTrue(plugin.ylib().getCommandManager().isRegistered("ecsee"));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("sudo"));

        // 9. 停用模块：全部命令与 PAPI 零泄漏回收
        assertTrue(plugin.disableModuleAndSave(ModuleIds.MODERATION));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("ban"));
        assertFalse(plugin.ylib().getCommandManager().isRegistered("invsee"));
        assertNull(plugin.placeholders().resolve(staff, "vanish"));
    }

    @Test
    void disableModuleRestoreTasksSurviveContextCleanupUnderDeferredScheduler() {
        // 使用手动虚拟时钟模拟真实 Paper/Folia 的延迟执行：验证 disableModule() 后 context.cleanup() 不会取消状态恢复任务
        server = MockBukkit.mock();
        scheduler = TestScheduler.manual();
        fakeBus = new InMemoryBus("survival-1");
        YEssPlugin.setTestOverrides(new YEssPlugin.TestOverrides(
                scheduler,
                null,
                fakeBus,
                null
        ));
        plugin = MockBukkit.load(YEssPlugin.class);
        scheduler.runPending();

        assertTrue(plugin.enableModuleAndSave(ModuleIds.NICK));
        assertTrue(plugin.enableModuleAndSave(ModuleIds.MODERATION));
        scheduler.runPending();

        PlayerMock staff = server.addPlayer("StaffDeferred");
        staff.setOp(true);
        PlayerMock viewer = server.addPlayer("ViewerDeferred");
        scheduler.runPending();

        // 1. 设置昵称并开启隐身，随后驱动队列让变更生效
        server.dispatchCommand(staff, "nick &aDeferredNick");
        server.dispatchCommand(staff, "vanish");
        scheduler.runPending();

        assertEquals("DeferredNick", PLAIN.serialize(staff.displayName()));
        assertEquals("DeferredNick", PLAIN.serialize(staff.playerListName()));
        assertFalse(viewer.canSee(staff));

        // 2. 停用 nick 与 moderation：此时 context.cleanup() 已立刻运行，恢复任务仍在 scheduler 队列中等待下 tick
        assertTrue(plugin.disableModuleAndSave(ModuleIds.NICK));
        assertTrue(plugin.disableModuleAndSave(ModuleIds.MODERATION));

        // 停用刚结束尚未推进 tick 前，变更尚未执行
        assertEquals("DeferredNick", PLAIN.serialize(staff.displayName()));
        assertFalse(viewer.canSee(staff));

        // 驱动虚拟时钟执行停用时排入的实体恢复任务，验证未被 ModuleContext#cleanup 取消
        scheduler.runPending();

        Component restoredDisplay = staff.displayName();
        assertTrue(restoredDisplay == null || "StaffDeferred".equals(PLAIN.serialize(restoredDisplay)),
                "Nick displayName restore task must survive ModuleContext cleanup");
        Component restoredTab = staff.playerListName();
        assertTrue(restoredTab == null || "StaffDeferred".equals(PLAIN.serialize(restoredTab)),
                "Nick tab name restore task must survive ModuleContext cleanup");
        assertTrue(viewer.canSee(staff), "Vanish reveal task must survive ModuleContext cleanup");
    }

    // =========================================================================
    // 测试工具与内存跨服总线 / SQLite 辅助实现
    // =========================================================================

    private static String drainMessages(PlayerMock player) {
        StringBuilder sb = new StringBuilder();
        String msg;
        while ((msg = player.nextMessage()) != null) {
            sb.append(msg).append('\n');
        }
        return sb.toString();
    }

    private static YamlConfiguration loadResourceYaml(String path) throws IOException {
        try (InputStream in = AdminModulesTest.class.getClassLoader().getResourceAsStream(path)) {
            assertNotNull(in, "Missing resource: " + path);
            try (InputStreamReader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
                return YamlConfiguration.loadConfiguration(reader);
            }
        }
    }

    private static byte[] readResourceBytes(String path) throws IOException {
        try (InputStream in = AdminModulesTest.class.getClassLoader().getResourceAsStream(path)) {
            assertNotNull(in, "Missing resource: " + path);
            return in.readAllBytes();
        }
    }

    private static final class SqliteTestDatabase implements Database {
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
            // 测试不触发本地回环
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
