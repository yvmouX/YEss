package cn.yvmou.yess.module.world;

import cn.yvmou.ylib.command.args.Argument;
import cn.yvmou.ylib.command.context.CommandContext;
import cn.yvmou.ylib.command.tree.CommandNode;
import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.event.RespawnContext;
import cn.yvmou.ylib.module.ModuleContext;
import cn.yvmou.ylib.scheduler.UniversalTask;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.ComponentFormatter;
import cn.yvmou.yess.core.CoreConfig;
import cn.yvmou.yess.core.EssModule;
import cn.yvmou.yess.core.ModuleIds;
import cn.yvmou.yess.core.PlayerProfile;
import cn.yvmou.yess.core.ServerLocation;
import cn.yvmou.yess.sync.CrossServerMessage;
import cn.yvmou.yess.sync.CrossServerTeleportService;
import cn.yvmou.yess.sync.NetworkPlayer;
import cn.yvmou.yess.sync.TeleportOptions;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.logging.Level;

/**
 * {@code world} 模块 — 跨服多世界管理、上次位置记忆、世界独立出生点、进出动作链、世界级规则与可视化箱子 GUI。
 */
public final class WorldModule extends EssModule {

    // ==================== 权限常量 ====================

    public static final String PERM_USE = "yess.world.use";
    public static final String PERM_OTHERS = "yess.world.others";
    public static final String PERM_LIST = "yess.world.list";
    public static final String PERM_GUI = "yess.world.gui";
    public static final String PERM_INFO = "yess.world.info";
    public static final String PERM_SETSPAWN = "yess.world.setspawn";
    public static final String PERM_LASTPOS = "yess.world.lastpos";
    public static final String PERM_LASTPOS_OTHERS = "yess.world.lastpos.others";
    public static final String PERM_CLEARPOS = "yess.world.clearpos";
    public static final String PERM_CLEARPOS_OTHERS = "yess.world.clearpos.others";
    public static final String PERM_ACCESS_PREFIX = "yess.world.access.";
    public static final String PERM_ACCESS_ALL = "yess.world.access.*";
    public static final String PERM_BYPASS_WARMUP = "yess.world.bypass.warmup";
    public static final String PERM_BYPASS_COOLDOWN = "yess.world.bypass.cooldown";
    public static final String PERM_BYPASS_GAMEMODE = "yess.world.bypass.gamemode";
    public static final String PERM_BYPASS_FLY = "yess.world.bypass.fly";
    public static final String PERM_BYPASS_ELYTRA = "yess.world.bypass.elytra";
    public static final String PERM_BYPASS_COMMANDS = "yess.world.bypass.commands";
    public static final String PERM_SEE_HIDDEN = "yess.world.seehidden";

    // ==================== 跨服动作常量（mod:world） ====================

    public static final String ACTION_CATALOG_SYNC = "world_catalog_sync";
    public static final String ACTION_CATALOG_REQUEST = "world_catalog_request";
    public static final String ACTION_SPAWN_SYNC = "world_spawn_sync";
    public static final String ACTION_LASTPOS_SYNC = "world_lastpos_sync";
    public static final String ACTION_FORCE_TP = "world_force_tp";
    public static final String ACTION_SPAWN_RESOLVE_REQ = "world_spawn_resolve_req";
    public static final String ACTION_SPAWN_RESOLVE_RES = "world_spawn_resolve_res";

    private record RemoteWorldResolveResult(
            @NotNull ServerLocation location,
            @Nullable String alias,
            @NotNull String displayName,
            boolean requirePermission,
            boolean hidden,
            @NotNull String environment
    ) {
    }

    private record ResolvedDestination(
            @NotNull ServerLocation location,
            boolean usedLastLocation,
            boolean requirePermission,
            @Nullable String alias,
            @NotNull String displayName
    ) {
    }

    private record ResolvedPlayerIdentity(@NotNull UUID uuid, @NotNull String name) {
    }

    private record DeathDepartureGuard(@NotNull String worldLower, boolean respawnTeleportInFlight, long token) {
    }

    private WorldRepository repository;
    private volatile WorldConfig config = WorldConfig.empty();
    private final WorldCatalog catalog = new WorldCatalog();

    /** key = serverLower:worldLower */
    private final Map<String, WorldRepository.WorldSpawnRecord> worldSpawnCache = new ConcurrentHashMap<>();
    /** outer key = playerUuid, inner key = serverLower:worldLower */
    private final Map<UUID, Map<String, WorldRepository.WorldLastLocationRecord>> lastLocationCache = new ConcurrentHashMap<>();
    /** 玩家在本地当前所在世界名（Folia 安全人数统计与切换追踪） */
    private final Map<UUID, String> localPlayerWorlds = new ConcurrentHashMap<>();
    /** 记录玩家最近已触发过进入规则/动作链的世界名（防止 PlayerChangedWorldEvent 与 PostTeleportHook 重复触发） */
    private final Map<UUID, String> currentEnteredWorld = new ConcurrentHashMap<>();
    /** PreTeleportHook 捕获的源世界（供 MockBukkit 等不派发 PlayerChangedWorldEvent 时的 PostTeleportHook 兜底） */
    private final Map<UUID, String> pendingPreTeleportFromWorld = new ConcurrentHashMap<>();
    /** 死亡离境保护态（防止死亡/重生切换世界或死亡界面退服把死亡点误写入上次离开位置） */
    private final Map<UUID, DeathDepartureGuard> deathDepartureGuards = new ConcurrentHashMap<>();
    private final AtomicLong deathGuardSequence = new AtomicLong();
    private final Map<UUID, Long> teleportCooldowns = new ConcurrentHashMap<>();
    private final Map<UUID, Long> notifyCooldowns = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<Optional<RemoteWorldResolveResult>>> pendingSpawnResolves = new ConcurrentHashMap<>();

    private volatile UniversalTask catalogSyncTask;

    public WorldModule(@NotNull YEssPlugin plugin) {
        super(plugin, ModuleIds.WORLD, "世界管理",
                "本服与跨服世界传送、上次位置记忆、世界独立出生点、进出动作链、世界级规则与可视化 GUI");
    }

    @Override
    protected void initSchema(@NotNull Database database) throws Exception {
        WorldRepository.migrate(migration(), database);
    }

    @Override
    protected void onModuleEnable(@NotNull ModuleContext context) {
        this.repository = new WorldRepository(storage());
        this.config = WorldConfig.load(moduleConfig(), serverId(), plugin().getLogger());
        clearRuntimeState();

        refreshWorldSpawnsAsync();
        preloadOnlinePlayersState(context);

        context.registerListener(new WorldRulesListener(this));
        onPostRespawn(EventPriority.MONITOR, this::handlePlayerPostRespawn);
        registerPreTeleportHook(this::onBeforeTeleport);
        registerPostTeleportHook(this::onAfterTeleport);

        context.registerCommand(buildWorldCommand());
        context.registerCommand(buildWorldsCommand());

        registerPlaceholder("world_alias", this::resolveWorldAliasPlaceholder);
        registerPlaceholderPrefix("world_players_", this::resolveWorldPlayersPlaceholder);
        registerPlaceholderPrefix("world_has_lastpos_", this::resolveWorldHasLastPosPlaceholder);

        subscribeCrossServer(ACTION_CATALOG_SYNC, this::handleRemoteCatalogSync);
        subscribeCrossServer(ACTION_CATALOG_REQUEST, this::handleRemoteCatalogRequest);
        subscribeCrossServer(ACTION_SPAWN_SYNC, this::handleRemoteSpawnSync);
        subscribeCrossServer(ACTION_LASTPOS_SYNC, this::handleRemoteLastPosSync);
        subscribeCrossServer(ACTION_FORCE_TP, this::handleRemoteForceTp);
        subscribeCrossServer(ACTION_SPAWN_RESOLVE_REQ, this::handleRemoteSpawnResolveReq);
        subscribeCrossServer(ACTION_SPAWN_RESOLVE_RES, this::handleRemoteSpawnResolveRes);

        restartCatalogSyncTask(context);
        broadcastLocalCatalog(null);
        requestRemoteCatalogs();
    }

    @Override
    protected void onModuleReload() {
        this.config = WorldConfig.load(moduleConfig(), serverId(), plugin().getLogger());
        refreshWorldSpawnsAsync();
        ModuleContext ctx = getContext();
        if (ctx != null) {
            restartCatalogSyncTask(ctx);
            enforceFlightAndElytraForOnlinePlayers(ctx);
        }
        broadcastLocalCatalog(null);
    }

    @Override
    protected void onModuleDisable() {
        closeAllOpenWorldGuisOnDisable();
        saveAllOnlinePlayersLocationsOnDisable();
        stopCatalogSyncTask();
        for (CompletableFuture<Optional<RemoteWorldResolveResult>> f : pendingSpawnResolves.values()) {
            f.complete(Optional.empty());
        }
        pendingSpawnResolves.clear();
        clearRuntimeState();
    }

    // ==================== 公开访问器（供测试与外部模块调用） ====================

    @NotNull
    public WorldRepository repository() {
        return repository;
    }

    @NotNull
    public WorldConfig config() {
        return config;
    }

    @NotNull
    public WorldCatalog catalog() {
        return catalog;
    }

    @NotNull
    public Map<String, WorldRepository.WorldSpawnRecord> getCachedWorldSpawns() {
        return Collections.unmodifiableMap(worldSpawnCache);
    }

    @NotNull
    public Map<String, WorldRepository.WorldLastLocationRecord> getCachedLastLocations(@NotNull UUID playerUuid) {
        Map<String, WorldRepository.WorldLastLocationRecord> map = lastLocationCache.get(playerUuid);
        return map == null ? Map.of() : Collections.unmodifiableMap(map);
    }

    // ==================== 命令构建（/world [wtp] 与 /worlds [worldlist]） ====================

    private CommandNode buildWorldCommand() {
        Argument<String> targetArg = Argument.string("target")
                .suggests((sender, ctx, current) -> suggestTargets(sender, current, false));
        Argument<String> clearTargetArg = Argument.string("target")
                .suggests((sender, ctx, current) -> suggestTargets(sender, current, true));
        Argument<String> playerArg = Argument.string("player")
                .suggests((sender, ctx, current) -> networkPlayers().matchOnlinePlayerNames(current));

        return CommandNode.literal("world")
                .aliases("wtp")
                .description("本服与跨服世界传送及世界管理")
                .permission(PERM_USE)
                .permissionDefault("true")
                .executes(this::handleWorldsEntryCommand)
                .then(CommandNode.literal("help")
                        .description("查看世界管理命令帮助")
                        .permission(PERM_USE)
                        .executes(this::handleHelpCommand))
                .then(CommandNode.literal("list")
                        .description("列出全部可用本服与跨服世界")
                        .permission(PERM_LIST)
                        .permissionDefault("true")
                        .executes(this::handleListCommand))
                .then(CommandNode.literal("gui")
                        .description("打开可视化世界选择菜单")
                        .permission(PERM_GUI)
                        .permissionDefault("true")
                        .executes(this::handleGuiCommand))
                .then(CommandNode.literal("info")
                        .description("查看当前世界或指定世界的详细信息与规则")
                        .permission(PERM_INFO)
                        .permissionDefault("true")
                        .executes(this::handleInfoCurrentCommand)
                        .then(CommandNode.argument(targetArg)
                                .permission(PERM_INFO)
                                .executes(this::handleInfoTargetCommand)))
                .then(CommandNode.literal("setspawn")
                        .description("设置当前世界的独立出生点并跨服同步")
                        .permission(PERM_SETSPAWN)
                        .permissionDefault("op")
                        .executes(this::handleSetSpawnCommand))
                .then(CommandNode.literal("spawn")
                        .description("强制传送至目标世界的出生点")
                        .permission(PERM_USE)
                        .then(CommandNode.argument(targetArg)
                                .permission(PERM_USE)
                                .executes((s, c) -> handleWorldTpSelf(s, c.getRequired("target"), true))
                                .then(CommandNode.argument(playerArg)
                                        .permission(PERM_OTHERS)
                                        .permissionDefault("op")
                                        .executes((s, c) -> handleWorldTpOther(s, c.getRequired("target"), c.getRequired("player"), true)))))
                .then(CommandNode.literal("tp")
                        .description("传送自己或他人到指定世界")
                        .permission(PERM_USE)
                        .then(CommandNode.argument(targetArg)
                                .permission(PERM_USE)
                                .executes((s, c) -> handleWorldTpSelf(s, c.getRequired("target"), false))
                                .then(CommandNode.literal("--spawn")
                                        .permission(PERM_USE)
                                        .executes((s, c) -> handleWorldTpSelf(s, c.getRequired("target"), true)))
                                .then(CommandNode.argument(playerArg)
                                        .permission(PERM_OTHERS)
                                        .permissionDefault("op")
                                        .permissionChildren(PERM_LASTPOS_OTHERS, PERM_CLEARPOS_OTHERS)
                                        .executes((s, c) -> handleWorldTpOther(s, c.getRequired("target"), c.getRequired("player"), false))
                                        .then(CommandNode.literal("--spawn")
                                                .permission(PERM_OTHERS)
                                                .executes((s, c) -> handleWorldTpOther(s, c.getRequired("target"), c.getRequired("player"), true))))))
                .then(CommandNode.literal("lastpos")
                        .description("查看某世界记录的上次坐标")
                        .permission(PERM_LASTPOS)
                        .permissionDefault("true")
                        .then(CommandNode.argument(targetArg)
                                .permission(PERM_LASTPOS)
                                .executes(this::handleLastPosSelfCommand)
                                .then(CommandNode.argument(playerArg)
                                        .permission(PERM_LASTPOS_OTHERS)
                                        .permissionDefault("op")
                                        .executes(this::handleLastPosOtherCommand))))
                .then(CommandNode.literal("clearpos")
                        .description("清除某世界或全部世界的上次位置记录")
                        .permission(PERM_CLEARPOS)
                        .permissionDefault("true")
                        .then(CommandNode.argument(clearTargetArg)
                                .permission(PERM_CLEARPOS)
                                .executes(this::handleClearPosSelfCommand)
                                .then(CommandNode.argument(playerArg)
                                        .permission(PERM_CLEARPOS_OTHERS)
                                        .permissionDefault("op")
                                        .executes(this::handleClearPosOtherCommand))))
                .then(CommandNode.argument(targetArg)
                        .permission(PERM_USE)
                        .executes((s, c) -> handleWorldTpSelf(s, c.getRequired("target"), false))
                        .then(CommandNode.literal("--spawn")
                                .permission(PERM_USE)
                                .executes((s, c) -> handleWorldTpSelf(s, c.getRequired("target"), true))));
    }

    private CommandNode buildWorldsCommand() {
        return CommandNode.literal("worlds")
                .aliases("worldlist")
                .description("查看可用世界列表或打开世界导航菜单")
                .permission(PERM_LIST)
                .permissionDefault("true")
                .executes(this::handleWorldsEntryCommand);
    }

    // ==================== 命令执行处理器 ====================

    private void handleWorldsEntryCommand(CommandSender sender, CommandContext ctx) {
        if (sender instanceof Player player && config.gui().openOnWorldsCommand() && hasPermission(player, PERM_GUI)) {
            openWorldGui(player, 0);
            return;
        }
        handleListCommand(sender, ctx);
    }

    private void handleHelpCommand(CommandSender sender, CommandContext ctx) {
        sendPlain(sender, "help-header");
        sendPlain(sender, "help-line", "/world <目标> [--spawn]", "传送到指定世界/别名/server:world");
        sendPlain(sender, "help-line", "/world spawn <目标>", "强制传送到目标世界的出生点");
        sendPlain(sender, "help-line", "/world tp <目标> [玩家]", "传送自己或指定玩家到目标世界");
        sendPlain(sender, "help-line", "/world list | /worlds", "查看全网可用世界列表");
        sendPlain(sender, "help-line", "/world gui", "打开世界导航箱子菜单");
        sendPlain(sender, "help-line", "/world info [目标]", "查看世界详情与生效规则");
        sendPlain(sender, "help-line", "/world setspawn", "设置当前世界独立出生点");
        sendPlain(sender, "help-line", "/world lastpos <目标> [玩家]", "查看某世界记录的上次坐标");
        sendPlain(sender, "help-line", "/world clearpos <目标|all> [玩家]", "清除上次位置记录");
        sendPlain(sender, "help-footer");
    }

    private void handleListCommand(CommandSender sender, CommandContext ctx) {
        List<WorldCatalogEntry> visible = collectVisibleEntries(sender);
        if (visible.isEmpty()) {
            send(sender, "no-worlds");
            return;
        }
        sendPlain(sender, "list-header", visible.size());
        for (WorldCatalogEntry entry : visible) {
            String scopeTag = entry.local() ? "本服" : "跨服";
            String desc = entry.description().isBlank()
                    ? moduleConfig().getString("default-description", "世界")
                    : entry.description();
            String cmd = "/world " + entry.commandTarget();
            sendPlain(sender, "list-entry",
                    formatWorldDisplayName(entry.displayName()),
                    entry.server(),
                    entry.world(),
                    entry.playerCount(),
                    scopeTag,
                    ComponentFormatter.format(desc),
                    cmd);
        }
        sendPlain(sender, "list-footer");
    }

    private void handleGuiCommand(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        openWorldGui(player, 0);
    }

    private void handleInfoCurrentCommand(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        ModuleContext mc = requireContext();
        mc.runTask(player, () -> {
            if (!player.isOnline() || player.getWorld() == null) {
                return;
            }
            String worldName = player.getWorld().getName();
            Optional<WorldCatalog.ResolvedTarget> resolved = resolveTarget(worldName);
            if (resolved.isEmpty()) {
                send(player, "not-found", worldName);
                return;
            }
            sendWorldInfo(player, resolved.get());
        });
    }

    private void handleInfoTargetCommand(CommandSender sender, CommandContext ctx) {
        String rawTarget = ctx.getRequired("target");
        Optional<WorldCatalog.ResolvedTarget> resolved = resolveTarget(rawTarget);
        if (resolved.isEmpty() || !resolved.get().known()) {
            send(sender, "not-found", rawTarget);
            return;
        }
        sendWorldInfo(sender, resolved.get());
    }

    private void sendWorldInfo(@NotNull CommandSender sender, @NotNull WorldCatalog.ResolvedTarget target) {
        WorldCatalogEntry entry = target.entry();
        String env = entry != null ? entry.environment() : "UNKNOWN";
        int players = entry != null ? entry.playerCount() : 0;
        String aliasText = target.alias() != null && !target.alias().isBlank() ? target.alias() : "无";
        String ck = target.compositeKey();
        WorldRepository.WorldSpawnRecord customSpawn = worldSpawnCache.get(ck);
        ServerLocation spawnLoc = customSpawn != null
                ? customSpawn.location()
                : (entry != null ? entry.defaultSpawn() : null);
        String spawnText = spawnLoc != null ? spawnLoc.formatCoords() : "未同步";

        sendPlain(sender, "info-header", formatWorldDisplayName(target.displayName()), target.server(), target.world());
        sendPlain(sender, "info-line", "服务器 / 世界", target.server() + ":" + target.world() + (target.local() ? " (本服)" : " (跨服)"));
        sendPlain(sender, "info-line", "别名 / 维度", aliasText + " / " + env);
        sendPlain(sender, "info-line", "在线人数", String.valueOf(players));
        sendPlain(sender, "info-line", "世界出生点", spawnText + (customSpawn != null ? " (独立设定)" : " (默认)"));

        if (target.local()) {
            WorldConfig.EffectiveWorldRules rules = config.rulesForWorld(target.world());
            sendPlain(sender, "info-line", "记忆上次位置",
                    (rules.rememberLastLocation() ? "开启" : "关闭")
                            + " (死亡清除: " + (rules.clearLastLocationOnDeath() ? "开启" : "关闭") + ")");
            sendPlain(sender, "info-line", "准入权限", rules.requirePermission() ? PERM_ACCESS_PREFIX + target.world().toLowerCase(Locale.ROOT) : "开放");
            sendPlain(sender, "info-line", "强制模式 / 飞行 / 鞘翅",
                    (rules.forcedGameMode() != null ? rules.forcedGameMode().name() : "不限")
                            + " / "
                            + (rules.allowFly() == null ? "默认" : (rules.allowFly() ? "允许" : "禁止"))
                            + " / "
                            + (rules.allowElytra() == null ? "默认" : (rules.allowElytra() ? "允许" : "禁止")));
            sendPlain(sender, "info-line", "PvP / 饥饿 / 伤害",
                    (Boolean.FALSE.equals(rules.pvp()) ? "禁止" : "允许")
                            + " / " + (rules.disableHunger() ? "关闭" : "正常")
                            + " / " + (rules.disableDamage() ? "关闭" : "正常"));
            if (!rules.blockedCommands().isEmpty()) {
                sendPlain(sender, "info-line", "禁用命令", String.join(", ", rules.blockedCommands()));
            }
        }
        if (sender instanceof Player player) {
            WorldRepository.WorldLastLocationRecord last = getCachedLastLocations(player.getUniqueId()).get(ck);
            sendPlain(sender, "info-line", "你的上次位置", last != null ? last.location().formatCoords() : "无记录");
        }
        sendPlain(sender, "info-footer");
    }

    private void handleSetSpawnCommand(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        ModuleContext mc = requireContext();
        mc.runTask(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            Location bukkitLoc = player.getLocation();
            World world = bukkitLoc.getWorld();
            if (world == null) {
                sendCore(player, "common.internal-error");
                return;
            }
            ServerLocation loc = ServerLocation.fromBukkit(serverId(), bukkitLoc);
            long now = System.currentTimeMillis();
            WorldRepository.WorldSpawnRecord record = new WorldRepository.WorldSpawnRecord(loc, now);

            if (config.syncVanillaWorldSpawn()) {
                // World#setSpawnLocation 统一投递至全局线程执行（兼容 Folia/Canvas）
                mc.runTask(() -> {
                    try {
                        world.setSpawnLocation(bukkitLoc);
                    } catch (Throwable ignored) {
                    }
                });
            }

            repository.upsertWorldSpawnAsync(record).whenComplete((ignored, err) -> {
                if (err != null) {
                    plugin().getLogger().log(Level.SEVERE, "保存世界独立出生点失败: " + loc.formatCoords(), err);
                    notifySenderCoreSafe(player, "common.internal-error");
                    return;
                }
                worldSpawnCache.put(record.compositeWorldKey(), record);
                publishCrossServer(ACTION_SPAWN_SYNC, b -> b
                        .put("location", loc)
                        .put("updatedAt", now));
                ModuleContext currentCtx = getContext();
                if (currentCtx != null && isEnabled()) {
                    // 切回全局线程读取 Bukkit 世界清单并广播，避免在异步 DB 线程访问世界/玩家 API
                    currentCtx.runTask(() -> {
                        if (isEnabled()) {
                            broadcastLocalCatalog(null);
                        }
                    });
                }

                notifySenderSafe(player, "setspawn-success", world.getName(), loc.formatCoords());
            });
        });
    }

    private void handleWorldTpSelf(@NotNull CommandSender sender, @NotNull String rawTarget, boolean forceSpawn) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        Optional<WorldCatalog.ResolvedTarget> opt = resolveTarget(rawTarget);
        if (opt.isEmpty()) {
            send(player, "not-found", rawTarget);
            return;
        }
        teleportPlayerToResolvedTarget(player, opt.get(), forceSpawn, false, null);
    }

    private void handleWorldTpOther(
            @NotNull CommandSender sender,
            @NotNull String rawTarget,
            @NotNull String targetPlayerName,
            boolean forceSpawn
    ) {
        if (!requirePermission(sender, PERM_OTHERS)) {
            return;
        }
        Optional<WorldCatalog.ResolvedTarget> opt = resolveTarget(rawTarget);
        if (opt.isEmpty()) {
            send(sender, "not-found", rawTarget);
            return;
        }
        WorldCatalog.ResolvedTarget target = opt.get();

        Player localTarget = findLocalPlayer(targetPlayerName);
        if (localTarget != null) {
            boolean isSelf = localTarget.equals(sender);
            teleportPlayerToResolvedTarget(localTarget, target, forceSpawn, true, !isSelf, resolvedDest -> {
                if (!isSelf) {
                    Component worldDisplay = formatWorldDisplayName(resolvedDest.displayName());
                    notifySenderSafe(sender, "teleported-other-sender", localTarget.getName(), worldDisplay);
                    notifySenderSafe(localTarget, "teleported-other-target", sender.getName(), worldDisplay);
                }
            });
            return;
        }

        Optional<NetworkPlayer> remoteOpt = networkPlayers().findPlayer(targetPlayerName);
        if (remoteOpt.isPresent() && crossServer().isEnabled()) {
            NetworkPlayer remote = remoteOpt.get();
            publishCrossServerTo(remote.server(), ACTION_FORCE_TP, b -> b
                    .put("targetUuid", remote.uuid())
                    .put("targetServer", target.server())
                    .put("targetWorld", target.world())
                    .put("displayName", target.displayName())
                    .put("forceSpawn", forceSpawn)
                    .put("actorName", sender.getName()));
            send(sender, "teleported-other-sender", remote.name(), formatWorldDisplayName(target.displayName()));
            return;
        }

        sendCore(sender, "common.player-offline", targetPlayerName);
    }

    private void handleLastPosSelfCommand(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        String rawTarget = ctx.getRequired("target");
        queryAndShowLastPos(player, new ResolvedPlayerIdentity(player.getUniqueId(), player.getName()), rawTarget, true);
    }

    private void handleLastPosOtherCommand(CommandSender sender, CommandContext ctx) {
        if (!hasPermission(sender, PERM_LASTPOS_OTHERS) && !hasPermission(sender, PERM_OTHERS)) {
            sendCore(sender, "common.no-permission");
            return;
        }
        String rawTarget = ctx.getRequired("target");
        String playerName = ctx.getRequired("player");
        resolvePlayerIdentityAsync(playerName).whenComplete((optId, err) -> {
            if (err != null || optId == null || optId.isEmpty()) {
                notifySenderCoreSafe(sender, "common.player-not-found", playerName);
                return;
            }
            ResolvedPlayerIdentity id = optId.get();
            boolean self = (sender instanceof Player p) && p.getUniqueId().equals(id.uuid());
            queryAndShowLastPos(sender, id, rawTarget, self);
        });
    }

    private void queryAndShowLastPos(
            @NotNull CommandSender sender,
            @NotNull ResolvedPlayerIdentity subject,
            @NotNull String rawTarget,
            boolean self
    ) {
        String[] sw = resolveServerAndWorldForHistory(rawTarget);
        if (sw == null) {
            notifySenderSafe(sender, "not-found", rawTarget);
            return;
        }
        String targetServer = sw[0];
        String targetWorld = sw[1];

        repository.findLastLocationAsync(subject.uuid(), targetServer, targetWorld).whenComplete((opt, err) -> {
            if (err != null) {
                plugin().getLogger().log(Level.WARNING, "查询上次世界位置失败", err);
                notifySenderCoreSafe(sender, "common.internal-error");
                return;
            }
            if (opt == null || opt.isEmpty()) {
                if (self) {
                    notifySenderSafe(sender, "lastpos-empty-self", targetServer + ":" + targetWorld);
                } else {
                    notifySenderSafe(sender, "lastpos-empty-other", subject.name(), targetServer + ":" + targetWorld);
                }
                return;
            }
            WorldRepository.WorldLastLocationRecord rec = opt.get();
            if (self) {
                notifySenderSafe(sender, "lastpos-show-self", targetServer + ":" + targetWorld, rec.location().formatCoords());
            } else {
                notifySenderSafe(sender, "lastpos-show-other", subject.name(), targetServer + ":" + targetWorld, rec.location().formatCoords());
            }
        });
    }

    private void handleClearPosSelfCommand(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        String rawTarget = ctx.getRequired("target");
        executeClearPos(player, new ResolvedPlayerIdentity(player.getUniqueId(), player.getName()), rawTarget, true);
    }

    private void handleClearPosOtherCommand(CommandSender sender, CommandContext ctx) {
        if (!hasPermission(sender, PERM_CLEARPOS_OTHERS) && !hasPermission(sender, PERM_OTHERS)) {
            sendCore(sender, "common.no-permission");
            return;
        }
        String rawTarget = ctx.getRequired("target");
        String playerName = ctx.getRequired("player");
        resolvePlayerIdentityAsync(playerName).whenComplete((optId, err) -> {
            if (err != null || optId == null || optId.isEmpty()) {
                notifySenderCoreSafe(sender, "common.player-not-found", playerName);
                return;
            }
            ResolvedPlayerIdentity id = optId.get();
            boolean self = (sender instanceof Player p) && p.getUniqueId().equals(id.uuid());
            executeClearPos(sender, id, rawTarget, self);
        });
    }

    private void executeClearPos(
            @NotNull CommandSender sender,
            @NotNull ResolvedPlayerIdentity subject,
            @NotNull String rawTarget,
            boolean self
    ) {
        if ("all".equalsIgnoreCase(rawTarget.trim()) || "*".equals(rawTarget.trim())) {
            repository.deleteAllLastLocationsByPlayerAsync(subject.uuid()).whenComplete((count, err) -> {
                if (err != null) {
                    plugin().getLogger().log(Level.WARNING, "清空玩家全部世界历史位置失败: " + subject.uuid(), err);
                    notifySenderCoreSafe(sender, "common.internal-error");
                    return;
                }
                lastLocationCache.remove(subject.uuid());
                publishCrossServer(ACTION_LASTPOS_SYNC, b -> b
                        .put("playerUuid", subject.uuid())
                        .put("deleted", true)
                        .put("clearAll", true));
                int deleted = count == null ? 0 : count;
                if (self) {
                    notifySenderSafe(sender, "clearpos-all-self", deleted);
                } else {
                    notifySenderSafe(sender, "clearpos-all-other", subject.name(), deleted);
                }
            });
            return;
        }

        String[] sw = resolveServerAndWorldForHistory(rawTarget);
        if (sw == null) {
            notifySenderSafe(sender, "not-found", rawTarget);
            return;
        }
        String targetServer = sw[0];
        String targetWorld = sw[1];
        String ck = WorldCatalog.compositeKey(targetServer, targetWorld);

        repository.deleteLastLocationAsync(subject.uuid(), targetServer, targetWorld).whenComplete((deleted, err) -> {
            if (err != null) {
                plugin().getLogger().log(Level.WARNING, "清除玩家世界历史位置失败: " + subject.uuid(), err);
                notifySenderCoreSafe(sender, "common.internal-error");
                return;
            }
            Map<String, WorldRepository.WorldLastLocationRecord> cached = lastLocationCache.get(subject.uuid());
            if (cached != null) {
                cached.remove(ck);
            }
            publishCrossServer(ACTION_LASTPOS_SYNC, b -> b
                    .put("playerUuid", subject.uuid())
                    .put("server", targetServer)
                    .put("world", targetWorld)
                    .put("deleted", true)
                    .put("clearAll", false));
            if (!Boolean.TRUE.equals(deleted)) {
                if (self) {
                    notifySenderSafe(sender, "lastpos-empty-self", targetServer + ":" + targetWorld);
                } else {
                    notifySenderSafe(sender, "lastpos-empty-other", subject.name(), targetServer + ":" + targetWorld);
                }
                return;
            }
            if (self) {
                notifySenderSafe(sender, "clearpos-one-self", targetServer + ":" + targetWorld);
            } else {
                notifySenderSafe(sender, "clearpos-one-other", subject.name(), targetServer + ":" + targetWorld);
            }
        });
    }

    // ==================== GUI 打开与交互 ====================

    public void openWorldGui(@NotNull Player player, int page) {
        ModuleContext mc = getContext();
        if (mc == null || !isEnabled()) {
            return;
        }
        mc.runTask(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            List<WorldCatalogEntry> visible = collectVisibleEntries(player);
            if (visible.isEmpty()) {
                send(player, "no-worlds");
                return;
            }
            Map<String, WorldRepository.WorldLastLocationRecord> lastLocs = getCachedLastLocations(player.getUniqueId());
            WorldGuiMenu.open(player, visible, lastLocs, config, page);
        });
    }

    void handleGuiClick(@NotNull Player player, @NotNull WorldGuiHolder holder, int rawSlot, boolean rightClick) {
        if (!player.getUniqueId().equals(holder.viewerUuid())) {
            return;
        }
        if (rawSlot == holder.closeSlot()) {
            player.closeInventory();
            return;
        }
        if (rawSlot == holder.prevPageSlot()) {
            openWorldGui(player, holder.page() - 1);
            return;
        }
        if (rawSlot == holder.nextPageSlot()) {
            openWorldGui(player, holder.page() + 1);
            return;
        }
        WorldCatalogEntry entry = holder.entryAt(rawSlot);
        if (entry == null) {
            return;
        }
        player.closeInventory();
        WorldCatalog.ResolvedTarget resolved = new WorldCatalog.ResolvedTarget(
                entry.server(), entry.world(), entry.alias(), entry.displayName(), entry.local(), true, entry
        );
        // 左键优先上次位置，右键强制世界出生点
        teleportPlayerToResolvedTarget(player, resolved, rightClick, false, null);
    }

    // ==================== 核心世界传送管线（本服 + 跨服 + 上次位置 + 出生点 + 冷启动解析） ====================

    public void teleportPlayerToResolvedTarget(
            @NotNull Player player,
            @NotNull WorldCatalog.ResolvedTarget target,
            boolean forceSpawn,
            boolean bypassChecks,
            @Nullable Runnable onSuccess
    ) {
        teleportPlayerToResolvedTarget(
                player,
                target,
                forceSpawn,
                bypassChecks,
                false,
                onSuccess == null ? null : ignored -> onSuccess.run()
        );
    }

    private void teleportPlayerToResolvedTarget(
            @NotNull Player player,
            @NotNull WorldCatalog.ResolvedTarget target,
            boolean forceSpawn,
            boolean bypassChecks,
            boolean suppressSelfMessage,
            @Nullable Consumer<ResolvedDestination> onSuccess
    ) {
        if (!bypassChecks && !canAccessTarget(player, target)) {
            send(player, "no-world-permission", formatWorldDisplayName(target.displayName()), target.world());
            return;
        }
        if (!bypassChecks) {
            long cd = getRemainingCooldownSeconds(player, target.server(), target.world());
            if (cd > 0L) {
                send(player, "cooldown", cd);
                return;
            }
        }
        if (!target.local() && !crossServer().isEnabled()) {
            sendCore(player, "teleport.cross-server-unavailable", target.server());
            return;
        }

        // 在进入异步查库前，先在调用线程安全提取本地默认出生点（避免异步线程访问 Bukkit.getWorld/getSpawnLocation）
        ServerLocation preCapturedLocalDefaultSpawn = null;
        if (target.local()) {
            if (target.entry() != null && target.entry().defaultSpawn() != null) {
                preCapturedLocalDefaultSpawn = target.entry().defaultSpawn();
            } else {
                World w = findBukkitWorld(target.world());
                if (w != null) {
                    preCapturedLocalDefaultSpawn = ServerLocation.fromBukkit(serverId(), w.getSpawnLocation());
                }
            }
            if (preCapturedLocalDefaultSpawn == null) {
                send(player, "not-found", target.world());
                return;
            }
        }

        boolean wantLastPos = !forceSpawn && shouldRememberLastLocationForTarget(target);
        resolveDestinationAsync(player.getUniqueId(), target, wantLastPos, preCapturedLocalDefaultSpawn, bypassChecks)
                .whenComplete((optDest, err) -> {
            ModuleContext mc = getContext();
            if (mc == null || !isEnabled()) {
                return;
            }
            mc.runTask(player, () -> {
                if (!player.isOnline()) {
                    return;
                }
                if (err != null) {
                    plugin().getLogger().log(Level.WARNING, "解析目标世界落点失败: " + target.compositeKey(), err);
                    sendCore(player, "common.internal-error");
                    return;
                }
                if (optDest == null || optDest.isEmpty()) {
                    send(player, target.local() ? "not-found" : "world-unreachable",
                            target.local() ? target.world() : target.server() + ":" + target.world());
                    return;
                }
                ResolvedDestination resolvedDest = optDest.get();
                // 冷启动跨服解析返回目标服最新准入规则后，强制复核权限，防止未同步目录时绕过 require-permission
                if (!bypassChecks
                        && resolvedDest.requirePermission()
                        && !checkAccessPermission(player, resolvedDest.location().world(), resolvedDest.alias())) {
                    send(player, "no-world-permission", formatWorldDisplayName(resolvedDest.displayName()), resolvedDest.location().world());
                    return;
                }
                if (target.local() && findBukkitWorld(resolvedDest.location().world()) == null) {
                    send(player, "not-found", resolvedDest.location().world());
                    return;
                }
                final String fromWorldBeforeTp = player.getWorld() != null ? player.getWorld().getName() : "";
                TeleportOptions opts = buildTeleportOptions(player, target, bypassChecks);
                teleportService().teleport(player, resolvedDest.location(), opts).whenComplete((result, tpErr) -> {
                    if (tpErr != null || result == null) {
                        return;
                    }
                    if (result == CrossServerTeleportService.TeleportResult.SUCCESS
                            || result == CrossServerTeleportService.TeleportResult.TRANSFERRED_CROSS_SERVER) {
                        if (!bypassChecks) {
                            recordCooldown(player, target.server(), target.world());
                        }
                        if (!suppressSelfMessage) {
                            Component worldDisplay = formatWorldDisplayName(resolvedDest.displayName());
                            if (result == CrossServerTeleportService.TeleportResult.SUCCESS) {
                                notifySenderSafe(player,
                                        resolvedDest.usedLastLocation() ? "teleported-lastpos" : "teleported-spawn",
                                        worldDisplay);
                            } else {
                                notifySenderSafe(player,
                                        resolvedDest.usedLastLocation() ? "teleported-cross-lastpos" : "teleported-cross-spawn",
                                        target.server(), worldDisplay);
                            }
                        }
                        if (result == CrossServerTeleportService.TeleportResult.SUCCESS
                                && target.local()
                                && wantLastPos
                                && !resolvedDest.usedLastLocation()) {
                            runOnEnterWithoutLastPos(player, fromWorldBeforeTp, resolvedDest.location().world());
                        }
                        if (onSuccess != null) {
                            onSuccess.accept(resolvedDest);
                        }
                    }
                });
            });
        });
    }

    @NotNull
    private CompletableFuture<Optional<ResolvedDestination>> resolveDestinationAsync(
            @NotNull UUID playerUuid,
            @NotNull WorldCatalog.ResolvedTarget target,
            boolean wantLastLocation,
            @Nullable ServerLocation preCapturedLocalDefaultSpawn,
            boolean bypassChecks
    ) {
        // 跨服冷启动（尚无远端目录条目）时，无论是否有历史位置都先向目标服解析元数据（验证世界存在性与 requirePermission）
        boolean needsColdStartMeta = !target.local() && target.entry() == null;
        CompletableFuture<Optional<RemoteWorldResolveResult>> coldStartFuture = needsColdStartMeta
                ? queryRemoteWorldResolveAsync(target.server(), target.world())
                : CompletableFuture.completedFuture(Optional.empty());

        return coldStartFuture.thenCompose(optColdMeta -> {
            if (needsColdStartMeta && (optColdMeta == null || optColdMeta.isEmpty())) {
                return CompletableFuture.completedFuture(Optional.empty());
            }
            RemoteWorldResolveResult coldMeta = optColdMeta == null ? null : optColdMeta.orElse(null);
            boolean effRequirePerm = coldMeta != null
                    ? coldMeta.requirePermission()
                    : (target.entry() != null ? target.entry().requirePermission() : config.defaults().requirePermission());
            String effAlias = coldMeta != null && coldMeta.alias() != null ? coldMeta.alias() : target.alias();
            String effDisplay = coldMeta != null ? coldMeta.displayName() : target.displayName();
            String canonicalWorld = coldMeta != null ? coldMeta.location().world() : target.world();

            CompletableFuture<Optional<WorldRepository.WorldLastLocationRecord>> lastFuture = wantLastLocation
                    ? repository.findLastLocationAsync(playerUuid, target.server(), canonicalWorld)
                    : CompletableFuture.completedFuture(Optional.empty());

            return lastFuture.thenCompose(optLast -> {
                if (optLast != null && optLast.isPresent()) {
                    WorldRepository.WorldLastLocationRecord rec = optLast.get();
                    cacheLastLocation(rec);
                    return CompletableFuture.completedFuture(Optional.of(new ResolvedDestination(
                            rec.location(), true, effRequirePerm, effAlias, effDisplay
                    )));
                }
                return resolveWorldSpawnDestinationAsync(target, canonicalWorld, preCapturedLocalDefaultSpawn, coldMeta)
                        .thenApply(optSpawn -> optSpawn.map(loc -> new ResolvedDestination(
                                loc, false, effRequirePerm, effAlias, effDisplay
                        )));
            });
        });
    }

    @NotNull
    private CompletableFuture<Optional<ServerLocation>> resolveWorldSpawnDestinationAsync(
            @NotNull WorldCatalog.ResolvedTarget target,
            @NotNull String canonicalWorld,
            @Nullable ServerLocation preCapturedLocalDefaultSpawn,
            @Nullable RemoteWorldResolveResult coldMeta
    ) {
        String ck = WorldCatalog.compositeKey(target.server(), canonicalWorld);
        WorldRepository.WorldSpawnRecord cachedSpawn = worldSpawnCache.get(ck);
        if (cachedSpawn != null) {
            return CompletableFuture.completedFuture(Optional.of(cachedSpawn.location()));
        }
        return repository.findWorldSpawnAsync(target.server(), canonicalWorld).thenCompose(optDbSpawn -> {
            if (optDbSpawn != null && optDbSpawn.isPresent()) {
                WorldRepository.WorldSpawnRecord rec = optDbSpawn.get();
                worldSpawnCache.put(rec.compositeWorldKey(), rec);
                return CompletableFuture.completedFuture(Optional.of(rec.location()));
            }
            if (target.local()) {
                return CompletableFuture.completedFuture(Optional.ofNullable(preCapturedLocalDefaultSpawn));
            }
            if (coldMeta != null) {
                return CompletableFuture.completedFuture(Optional.of(coldMeta.location()));
            }
            if (target.entry() != null && target.entry().defaultSpawn() != null) {
                return CompletableFuture.completedFuture(Optional.of(target.entry().defaultSpawn()));
            }
            Optional<WorldCatalogEntry> latestRemote = catalog.findRemoteEntry(target.server(), canonicalWorld);
            if (latestRemote.isPresent() && latestRemote.get().defaultSpawn() != null) {
                return CompletableFuture.completedFuture(Optional.of(latestRemote.get().defaultSpawn()));
            }

            // 远端目录条目的出生点尚未同步：按需向目标服发起一次跨服世界出生点解析
            return queryRemoteWorldResolveAsync(target.server(), canonicalWorld)
                    .thenApply(opt -> opt.map(RemoteWorldResolveResult::location));
        });
    }

    @NotNull
    public CompletableFuture<Optional<ServerLocation>> queryRemoteWorldSpawnAsync(
            @NotNull String targetServer,
            @NotNull String targetWorld
    ) {
        return queryRemoteWorldResolveAsync(targetServer, targetWorld)
                .thenApply(opt -> opt.map(RemoteWorldResolveResult::location));
    }

    @NotNull
    private CompletableFuture<Optional<RemoteWorldResolveResult>> queryRemoteWorldResolveAsync(
            @NotNull String targetServer,
            @NotNull String targetWorld
    ) {
        if (!crossServer().isEnabled()) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        String queryId = UUID.randomUUID().toString();
        CompletableFuture<Optional<RemoteWorldResolveResult>> future = new CompletableFuture<>();
        pendingSpawnResolves.put(queryId, future);

        publishCrossServerTo(targetServer, ACTION_SPAWN_RESOLVE_REQ, b -> b
                .put("queryId", queryId)
                .put("world", targetWorld));

        long timeoutTicks = Math.max(10L, config.crossServerResolveTimeoutMs() / 50L);
        scheduler().runLaterAsync(() -> {
            CompletableFuture<Optional<RemoteWorldResolveResult>> removed = pendingSpawnResolves.remove(queryId);
            if (removed != null && !removed.isDone()) {
                removed.complete(Optional.empty());
            }
        }, timeoutTicks);

        return future;
    }

    // ==================== 传送钩子 & 事件回调（供 WorldRulesListener 与本类调用） ====================

    private void onBeforeTeleport(
            @NotNull Player player,
            @NotNull ServerLocation from,
            @NotNull ServerLocation to,
            @Nullable String reason
    ) {
        UUID uuid = player.getUniqueId();
        // 入服重定向（跨服落地或 spawn 首登/入服回城）期间，绝不记录途经默认世界到上次位置，也不缓存其离开来源
        if (isJoinRedirecting(uuid) || CrossServerTeleportService.isSpawnJoinReason(reason)) {
            pendingPreTeleportFromWorld.remove(uuid);
            return;
        }
        // 死亡重生传送（含跨服重生）：绝不把重生前所在世界坐标写入上次位置，并锁定离境保护直到切换完成
        if (isSpawnRespawnReason(reason)) {
            pendingPreTeleportFromWorld.remove(uuid);
            markRespawnTeleportInFlight(uuid, from.world());
            return;
        }
        // 玩家处于死亡或死亡离境保护期：绝不把死亡坐标写入上次位置
        if (player.isDead() || isDeathDepartureGuarded(uuid, from.world())) {
            pendingPreTeleportFromWorld.remove(uuid);
            return;
        }
        pendingPreTeleportFromWorld.put(uuid, from.world());
        // 只要目标与源不是同一服务器的同一世界（包括同服跨世界或跨服切服），立刻保存离开前位置
        if (!from.isSameWorld(to)) {
            recordDepartureServerLocation(uuid, from);
        }
    }

    private void onAfterTeleport(
            @NotNull Player player,
            @NotNull ServerLocation to,
            @Nullable String reason
    ) {
        if (!isEnabled() || !player.isOnline()) {
            return;
        }
        UUID uuid = player.getUniqueId();
        if (isSpawnRespawnReason(reason)) {
            deathDepartureGuards.computeIfPresent(uuid, (k, existing) -> existing.respawnTeleportInFlight() ? null : existing);
        }
        String fromWorldName = pendingPreTeleportFromWorld.remove(uuid);
        World currentWorld = player.getWorld();
        if (currentWorld == null) {
            return;
        }
        String nowWorldName = currentWorld.getName();
        updateLocalPlayerWorld(uuid, nowWorldName);

        boolean joinRedirect = isJoinRedirecting(uuid) || CrossServerTeleportService.isSpawnJoinReason(reason);
        String alreadyEntered = currentEnteredWorld.get(uuid);
        if (nowWorldName.equals(alreadyEntered)) {
            return;
        }
        if (joinRedirect) {
            handleWorldEnter(player, null, currentWorld, shouldRunActionsOnJoinRedirect(uuid, reason), true);
        } else if (fromWorldName != null && !fromWorldName.equals(nowWorldName)) {
            World prevWorld = findBukkitWorld(fromWorldName);
            if (prevWorld != null) {
                handleWorldLeave(player, prevWorld, true);
            }
            handleWorldEnter(player, fromWorldName, currentWorld, true, true);
        }
    }

    boolean isCrossServerLanding(@NotNull UUID playerUuid) {
        return teleportService().isCrossServerLanding(playerUuid);
    }

    boolean isJoinRedirecting(@NotNull UUID playerUuid) {
        return teleportService().isJoinRedirecting(playerUuid);
    }

    boolean shouldRunActionsOnJoinRedirect(@NotNull UUID playerUuid, @Nullable String reason) {
        String effectiveReason = reason != null ? reason : teleportService().getCrossServerLandingReason(playerUuid);
        if (CrossServerTeleportService.isSpawnJoinReason(effectiveReason)) {
            return config.triggerEnterOnJoin();
        }
        if (isCrossServerLanding(playerUuid)) {
            return true;
        }
        return config.triggerEnterOnJoin();
    }

    void updateLocalPlayerWorld(@NotNull UUID playerUuid, @NotNull String worldName) {
        localPlayerWorlds.put(playerUuid, worldName);
    }

    void recordDepartureLocation(@NotNull Player player, @NotNull Location departureLocation) {
        if (departureLocation.getWorld() == null) {
            return;
        }
        ServerLocation serverLoc = ServerLocation.fromBukkit(serverId(), departureLocation);
        recordDepartureServerLocation(player.getUniqueId(), serverLoc);
    }

    private void recordDepartureServerLocation(@NotNull UUID playerUuid, @NotNull ServerLocation location) {
        if (!shouldRememberLastLocationLocal(location.world())) {
            return;
        }
        long now = System.currentTimeMillis();
        WorldRepository.WorldLastLocationRecord record = new WorldRepository.WorldLastLocationRecord(playerUuid, location, now);
        cacheLastLocation(record);
        repository.upsertLastLocationAsync(record).whenComplete((ignored, err) -> {
            if (err != null) {
                plugin().getLogger().log(Level.WARNING, "异步保存世界离开位置失败: " + playerUuid, err);
                return;
            }
            publishCrossServer(ACTION_LASTPOS_SYNC, b -> b
                    .put("playerUuid", playerUuid)
                    .put("location", location)
                    .put("updatedAt", now)
                    .put("deleted", false)
                    .put("clearAll", false));
        });
    }

    void handlePlayerJoin(@NotNull Player player) {
        UUID uuid = player.getUniqueId();
        if (player.getWorld() != null) {
            localPlayerWorlds.put(uuid, player.getWorld().getName());
        }
        preloadPlayerLastLocationsAsync(uuid);

        // 等待所有入服重定向判定（跨服票据查库 + SpawnModule 首登/入服回主城）确认 settle 后再执行普通入服进入逻辑
        teleportService().awaitJoinSettlement(uuid).whenComplete((redirected, err) -> {
            if (Boolean.TRUE.equals(redirected)) {
                return;
            }
            ModuleContext currentCtx = getContext();
            if (currentCtx == null || !isEnabled()) {
                return;
            }
            currentCtx.runTask(player, () -> {
                if (!isEnabled() || !player.isOnline()) {
                    return;
                }
                if (isJoinRedirecting(uuid) || currentEnteredWorld.containsKey(uuid)) {
                    return;
                }
                World world = player.getWorld();
                if (world != null) {
                    handleWorldEnter(player, null, world, config.triggerEnterOnJoin(), true);
                }
            });
        });
    }

    void handlePlayerDeath(@NotNull Player player) {
        if (!isEnabled()) {
            return;
        }
        World world = player.getWorld();
        if (world == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        String worldName = world.getName();
        deathDepartureGuards.put(uuid, new DeathDepartureGuard(
                worldName.toLowerCase(Locale.ROOT), false, deathGuardSequence.incrementAndGet()
        ));
        if (config.rulesForWorld(worldName).clearLastLocationOnDeath()) {
            clearPlayerLastLocationForLocalWorld(uuid, worldName);
        }
    }

    private void handlePlayerPostRespawn(@NotNull RespawnContext ctx) {
        if (!isEnabled()) {
            return;
        }
        Player player = ctx.getPlayer();
        UUID uuid = player.getUniqueId();
        DeathDepartureGuard guard = deathDepartureGuards.get(uuid);
        if (guard == null || guard.respawnTeleportInFlight()) {
            return;
        }
        ModuleContext mc = getContext();
        if (mc == null) {
            deathDepartureGuards.remove(uuid, guard);
            return;
        }
        // 延迟 4 tick（覆盖 SpawnModule 跨服重生 2 tick 延迟传送），同世界床/锚点重生后自动解除离境保护
        mc.runLater(player, () -> deathDepartureGuards.remove(uuid, guard), 4L);
    }

    private void clearPlayerLastLocationForLocalWorld(@NotNull UUID playerUuid, @NotNull String worldName) {
        String currentServer = serverId();
        String ck = WorldCatalog.compositeKey(currentServer, worldName);
        Map<String, WorldRepository.WorldLastLocationRecord> cached = lastLocationCache.get(playerUuid);
        if (cached != null) {
            cached.remove(ck);
        }
        repository.deleteLastLocationAsync(playerUuid, currentServer, worldName).whenComplete((deleted, err) -> {
            if (err != null) {
                plugin().getLogger().log(Level.WARNING, "死亡后清除玩家世界历史位置失败: " + playerUuid, err);
                return;
            }
            publishCrossServer(ACTION_LASTPOS_SYNC, b -> b
                    .put("playerUuid", playerUuid)
                    .put("server", currentServer)
                    .put("world", worldName)
                    .put("deleted", true)
                    .put("clearAll", false));
        });
    }

    boolean isDeathDepartureGuarded(@NotNull UUID playerUuid, @Nullable String worldName) {
        if (worldName == null || worldName.isBlank()) {
            return false;
        }
        DeathDepartureGuard guard = deathDepartureGuards.get(playerUuid);
        return guard != null && guard.worldLower().equals(worldName.toLowerCase(Locale.ROOT));
    }

    void clearDeathDepartureGuard(@NotNull UUID playerUuid, @Nullable String fromWorldName) {
        if (fromWorldName == null || fromWorldName.isBlank()) {
            return;
        }
        String lower = fromWorldName.toLowerCase(Locale.ROOT);
        deathDepartureGuards.computeIfPresent(playerUuid,
                (k, existing) -> existing.worldLower().equals(lower) ? null : existing);
    }

    private void markRespawnTeleportInFlight(@NotNull UUID playerUuid, @NotNull String fromWorldName) {
        DeathDepartureGuard guard = new DeathDepartureGuard(
                fromWorldName.toLowerCase(Locale.ROOT), true, deathGuardSequence.incrementAndGet()
        );
        deathDepartureGuards.put(playerUuid, guard);
        ModuleContext mc = getContext();
        if (mc != null && isEnabled()) {
            mc.runLaterAsync(() -> deathDepartureGuards.remove(playerUuid, guard), 200L);
        }
    }

    private static boolean isSpawnRespawnReason(@Nullable String reason) {
        return reason != null && reason.startsWith("spawn:respawn");
    }

    private void runOnEnterWithoutLastPos(
            @NotNull Player player,
            @NotNull String fromWorldName,
            @NotNull String targetWorldName
    ) {
        ModuleContext mc = getContext();
        if (mc == null || !isEnabled()) {
            return;
        }
        WorldConfig.EffectiveWorldRules rules = config.rulesForWorld(targetWorldName);
        if (rules.onEnterWithoutLastpos().isEmpty()) {
            return;
        }
        WorldActionExecutor.ActionContext actionCtx = new WorldActionExecutor.ActionContext(
                player.getName(),
                player.getUniqueId(),
                targetWorldName,
                rules.alias() != null ? rules.alias() : rules.displayName(),
                serverId(),
                fromWorldName
        );
        WorldActionExecutor.executeChain(mc, player, rules.onEnterWithoutLastpos(), actionCtx, placeholders(), false);
    }

    void handlePlayerQuit(@NotNull Player player) {
        UUID uuid = player.getUniqueId();
        Location loc = player.getLocation();
        World world = loc.getWorld();
        if (world != null
                && !isJoinRedirecting(uuid)
                && !player.isDead()
                && !isDeathDepartureGuarded(uuid, world.getName())) {
            recordDepartureServerLocation(uuid, ServerLocation.fromBukkit(serverId(), loc));
            if (config.triggerLeaveOnQuit()) {
                handleWorldLeave(player, world, true);
            }
        }
        localPlayerWorlds.remove(uuid);
        currentEnteredWorld.remove(uuid);
        pendingPreTeleportFromWorld.remove(uuid);
        deathDepartureGuards.remove(uuid);
        teleportCooldowns.remove(uuid);
        notifyCooldowns.remove(uuid);
        lastLocationCache.remove(uuid);
    }

    void handleWorldLeave(@NotNull Player player, @NotNull World fromWorld, boolean onPlayerEntityThread) {
        ModuleContext mc = getContext();
        if (mc == null || !isEnabled()) {
            return;
        }
        WorldConfig.EffectiveWorldRules rules = config.rulesForWorld(fromWorld.getName());
        if (rules.onLeave().isEmpty()) {
            return;
        }
        WorldActionExecutor.ActionContext ctx = new WorldActionExecutor.ActionContext(
                player.getName(),
                player.getUniqueId(),
                fromWorld.getName(),
                rules.alias() != null ? rules.alias() : rules.displayName(),
                serverId(),
                fromWorld.getName()
        );
        WorldActionExecutor.executeChain(mc, player, rules.onLeave(), ctx, placeholders(), onPlayerEntityThread);
    }

    void handleWorldEnter(
            @NotNull Player player,
            @Nullable String fromWorldName,
            @NotNull World targetWorld,
            boolean runActions,
            boolean onPlayerEntityThread
    ) {
        ModuleContext mc = getContext();
        if (mc == null || !isEnabled()) {
            return;
        }
        UUID uuid = player.getUniqueId();
        String worldName = targetWorld.getName();
        currentEnteredWorld.put(uuid, worldName);
        localPlayerWorlds.put(uuid, worldName);

        WorldConfig.EffectiveWorldRules rules = config.rulesForWorld(worldName);

        // 1. 玩家实体线程强制应用游戏模式与飞行控制（先应用模式，再应用飞行控制）
        if (onPlayerEntityThread) {
            if (isEnabled() && player.isOnline()) {
                applyWorldPlayerStateOnEntityThread(player, rules);
            }
        } else {
            mc.runTask(player, () -> {
                if (!isEnabled() || !player.isOnline()) {
                    return;
                }
                applyWorldPlayerStateOnEntityThread(player, rules);
            });
        }

        if (!runActions) {
            return;
        }

        WorldActionExecutor.ActionContext actionCtx = new WorldActionExecutor.ActionContext(
                player.getName(),
                uuid,
                worldName,
                rules.alias() != null ? rules.alias() : rules.displayName(),
                serverId(),
                fromWorldName == null ? "" : fromWorldName
        );

        // 2. 原子标记首次进入并触发 on-first-enter（跨服去重；DB 回调为异步线程，传 onPlayerEntityThread=false）
        repository.tryMarkFirstVisitAsync(uuid, serverId(), worldName, System.currentTimeMillis())
                .whenComplete((firstVisit, err) -> {
                    if (err != null) {
                        plugin().getLogger().log(Level.WARNING, "标记首次进入世界记录失败: " + worldName, err);
                        return;
                    }
                    if (Boolean.TRUE.equals(firstVisit) && !rules.onFirstEnter().isEmpty()) {
                        ModuleContext currentCtx = getContext();
                        if (currentCtx != null && isEnabled() && player.isOnline()) {
                            WorldActionExecutor.executeChain(
                                    currentCtx, player, rules.onFirstEnter(), actionCtx, placeholders(), false
                            );
                        }
                    }
                });

        // 3. 触发每次进入 on-enter 动作链
        if (!rules.onEnter().isEmpty()) {
            WorldActionExecutor.executeChain(mc, player, rules.onEnter(), actionCtx, placeholders(), onPlayerEntityThread);
        }
    }

    private void applyWorldPlayerStateOnEntityThread(@NotNull Player player, @NotNull WorldConfig.EffectiveWorldRules rules) {
        GameMode forced = rules.forcedGameMode();
        if (forced != null && !hasPermission(player, PERM_BYPASS_GAMEMODE)) {
            if (player.getGameMode() != forced) {
                player.setGameMode(forced);
            }
        }
        Boolean allowFly = rules.allowFly();
        if (Boolean.FALSE.equals(allowFly)) {
            enforceFlightDisabledOnEntityThread(player, rules.worldName());
        } else if (Boolean.TRUE.equals(allowFly)) {
            if (!player.getAllowFlight()) {
                player.setAllowFlight(true);
            }
        }
        if (Boolean.FALSE.equals(rules.allowElytra())) {
            enforceElytraDisabledOnEntityThread(player, rules.worldName());
        }
    }

    private void enforceFlightDisabledOnEntityThread(@NotNull Player player, @NotNull String worldName) {
        if (!isFlightAllowedForPlayer(player, worldName)) {
            if (player.isFlying()) {
                player.setFlying(false);
            }
            if (player.getAllowFlight()) {
                player.setAllowFlight(false);
            }
        }
    }

    private void enforceElytraDisabledOnEntityThread(@NotNull Player player, @NotNull String worldName) {
        if (!isElytraAllowedForPlayer(player, worldName) && player.isGliding()) {
            player.setGliding(false);
            if (!isPlayerOnGround(player)) {
                player.addPotionEffect(new PotionEffect(
                        PotionEffectType.SLOW_FALLING,
                        3 * 20,
                        0,
                        true,
                        false,
                        false
                ));
            }
            notifyElytraBlocked(player, worldName);
        }
    }

    private void enforceFlightAndElytraForOnlinePlayers(@NotNull ModuleContext context) {
        if (Bukkit.getServer() == null) {
            return;
        }
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (!online.isOnline()) {
                continue;
            }
            context.runTask(online, () -> {
                if (!isEnabled() || !online.isOnline()) {
                    return;
                }
                World world = online.getWorld();
                if (world == null) {
                    return;
                }
                WorldConfig.EffectiveWorldRules rules = config.rulesForWorld(world.getName());
                if (Boolean.FALSE.equals(rules.allowFly())) {
                    enforceFlightDisabledOnEntityThread(online, rules.worldName());
                }
                if (Boolean.FALSE.equals(rules.allowElytra())) {
                    enforceElytraDisabledOnEntityThread(online, rules.worldName());
                }
            });
        }
    }

    void handleGameModeChange(@NotNull Player player, @NotNull GameMode newMode) {
        if (newMode != GameMode.SURVIVAL && newMode != GameMode.ADVENTURE) {
            return;
        }
        ModuleContext mc = getContext();
        if (mc == null || !isEnabled()) {
            return;
        }
        mc.runLater(player, () -> {
            if (!isEnabled() || !player.isOnline()) {
                return;
            }
            World world = player.getWorld();
            if (world == null) {
                return;
            }
            WorldConfig.EffectiveWorldRules rules = config.rulesForWorld(world.getName());
            if (Boolean.FALSE.equals(rules.allowFly())) {
                enforceFlightDisabledOnEntityThread(player, rules.worldName());
            }
            if (Boolean.FALSE.equals(rules.allowElytra())) {
                enforceElytraDisabledOnEntityThread(player, rules.worldName());
            }
        }, 1L);
    }

    @SuppressWarnings("deprecation")
    private static boolean isPlayerOnGround(@NotNull Player player) {
        return player.isOnGround();
    }

    // ==================== 世界规则判定辅助（供 Listener 与单测复用） ====================

    public boolean canAccessLocalWorld(@NotNull CommandSender sender, @NotNull String worldName) {
        WorldConfig.EffectiveWorldRules rules = config.rulesForWorld(worldName);
        if (!rules.requirePermission()) {
            return true;
        }
        return checkAccessPermission(sender, worldName, rules.alias());
    }

    public boolean canAccessTarget(@NotNull CommandSender sender, @NotNull WorldCatalog.ResolvedTarget target) {
        if (target.local()) {
            return canAccessLocalWorld(sender, target.world());
        }
        boolean requirePerm = target.entry() != null
                ? target.entry().requirePermission()
                : config.defaults().requirePermission();
        if (!requirePerm) {
            return true;
        }
        return checkAccessPermission(sender, target.world(), target.alias());
    }

    public boolean canAccessEntry(@NotNull CommandSender sender, @NotNull WorldCatalogEntry entry) {
        if (!entry.requirePermission()) {
            return true;
        }
        return checkAccessPermission(sender, entry.world(), entry.alias());
    }

    private boolean checkAccessPermission(@NotNull CommandSender sender, @NotNull String worldName, @Nullable String alias) {
        if (hasPermission(sender, PERM_ACCESS_ALL)) {
            return true;
        }
        if (sender.hasPermission(PERM_ACCESS_PREFIX + worldName.toLowerCase(Locale.ROOT))) {
            return true;
        }
        return alias != null && !alias.isBlank()
                && sender.hasPermission(PERM_ACCESS_PREFIX + alias.trim().toLowerCase(Locale.ROOT));
    }

    public boolean isFlightAllowedForPlayer(@NotNull Player player, @NotNull String worldName) {
        WorldConfig.EffectiveWorldRules rules = config.rulesForWorld(worldName);
        if (!Boolean.FALSE.equals(rules.allowFly())) {
            return true;
        }
        if (config.allowFlyBypassCreative()) {
            GameMode gm = player.getGameMode();
            if (gm == GameMode.CREATIVE || gm == GameMode.SPECTATOR) {
                return true;
            }
        }
        return hasExplicitPermission(player, PERM_BYPASS_FLY);
    }

    public boolean isElytraAllowedForPlayer(@NotNull Player player, @NotNull String worldName) {
        WorldConfig.EffectiveWorldRules rules = config.rulesForWorld(worldName);
        if (!Boolean.FALSE.equals(rules.allowElytra())) {
            return true;
        }
        if (config.allowElytraBypassCreative()) {
            GameMode gm = player.getGameMode();
            if (gm == GameMode.CREATIVE || gm == GameMode.SPECTATOR) {
                return true;
            }
        }
        return hasExplicitPermission(player, PERM_BYPASS_ELYTRA);
    }

    public boolean isCommandBlockedForPlayer(@NotNull Player player, @NotNull String worldName, @NotNull String rawMessage) {
        WorldConfig.EffectiveWorldRules rules = config.rulesForWorld(worldName);
        if (rules.blockedCommands().isEmpty() || hasPermission(player, PERM_BYPASS_COMMANDS)) {
            return false;
        }
        return rules.isCommandBlocked(rawMessage);
    }

    public boolean isPvpDisabledInWorld(@NotNull String worldName) {
        return Boolean.FALSE.equals(config.rulesForWorld(worldName).pvp());
    }

    public boolean isDamageDisabledInWorld(@NotNull String worldName) {
        return config.rulesForWorld(worldName).disableDamage();
    }

    public boolean isHungerDisabledInWorld(@NotNull String worldName) {
        return config.rulesForWorld(worldName).disableHunger();
    }

    void notifyAccessDenied(@NotNull Player player, @NotNull String worldName) {
        if (shouldNotify(player.getUniqueId())) {
            send(player, "no-world-permission", formatWorldDisplayName(config.rulesForWorld(worldName).displayName()), worldName);
        }
    }

    void notifyFlightBlocked(@NotNull Player player, @NotNull String worldName) {
        if (shouldNotify(player.getUniqueId())) {
            send(player, "fly-disabled", formatWorldDisplayName(config.rulesForWorld(worldName).displayName()));
        }
    }

    void notifyElytraBlocked(@NotNull Player player, @NotNull String worldName) {
        if (shouldNotify(player.getUniqueId())) {
            send(player, "elytra-disabled", formatWorldDisplayName(config.rulesForWorld(worldName).displayName()));
        }
    }

    void notifyCommandBlocked(@NotNull Player player, @NotNull String worldName, @NotNull String rawCmd) {
        if (shouldNotify(player.getUniqueId())) {
            send(player, "command-blocked", formatWorldDisplayName(config.rulesForWorld(worldName).displayName()), rawCmd);
        }
    }

    void notifyPvpBlocked(@NotNull Player attacker, @NotNull String worldName) {
        if (shouldNotify(attacker.getUniqueId())) {
            send(attacker, "pvp-disabled", formatWorldDisplayName(config.rulesForWorld(worldName).displayName()));
        }
    }

    // ==================== 跨服同步消息（mod:world） ====================

    public void broadcastLocalCatalog(@Nullable String targetServer) {
        if (!crossServer().isEnabled() || !config.crossServerCatalogEnabled()) {
            return;
        }
        List<WorldCatalogEntry> locals = buildLocalCatalogEntries();
        JsonArray arr = new JsonArray();
        for (WorldCatalogEntry entry : locals) {
            arr.add(entry.toJsonObject());
        }
        long now = System.currentTimeMillis();
        if (targetServer == null || targetServer.isBlank()) {
            publishCrossServer(ACTION_CATALOG_SYNC, b -> b
                    .put("server", serverId())
                    .put("worlds", arr)
                    .put("updatedAt", now));
        } else {
            publishCrossServerTo(targetServer, ACTION_CATALOG_SYNC, b -> b
                    .put("server", serverId())
                    .put("worlds", arr)
                    .put("updatedAt", now));
        }
    }

    private void requestRemoteCatalogs() {
        if (!crossServer().isEnabled() || !config.crossServerCatalogEnabled()) {
            return;
        }
        publishCrossServer(ACTION_CATALOG_REQUEST, b -> b.put("server", serverId()));
    }

    private void handleRemoteCatalogSync(@NotNull CrossServerMessage msg) {
        String source = msg.getString("server", msg.sourceServer());
        if (source.equalsIgnoreCase(serverId())) {
            return;
        }
        JsonObject payload = msg.payload();
        JsonElement rawWorlds = payload.get("worlds");
        long now = System.currentTimeMillis();
        List<WorldCatalogEntry> parsed = new ArrayList<>();
        if (rawWorlds != null && rawWorlds.isJsonArray()) {
            for (JsonElement el : rawWorlds.getAsJsonArray()) {
                if (!el.isJsonObject()) continue;
                WorldCatalogEntry entry = WorldCatalogEntry.fromJsonObject(el.getAsJsonObject(), source, now);
                if (entry != null) {
                    parsed.add(entry);
                }
            }
        }
        catalog.updateRemoteServer(source, parsed, now);
    }

    private void handleRemoteCatalogRequest(@NotNull CrossServerMessage msg) {
        String requester = msg.getString("server", msg.sourceServer());
        if (requester.isBlank() || requester.equalsIgnoreCase(serverId())) {
            return;
        }
        ModuleContext mc = getContext();
        if (mc != null && isEnabled()) {
            mc.runTask(() -> {
                if (isEnabled()) {
                    broadcastLocalCatalog(requester);
                }
            });
        }
    }

    private void handleRemoteSpawnSync(@NotNull CrossServerMessage msg) {
        ServerLocation loc = msg.getLocation("location");
        if (loc == null) {
            refreshWorldSpawnsAsync();
            return;
        }
        long updatedAt = msg.getLong("updatedAt", System.currentTimeMillis());
        WorldRepository.WorldSpawnRecord rec = new WorldRepository.WorldSpawnRecord(loc, updatedAt);
        worldSpawnCache.put(rec.compositeWorldKey(), rec);
        if (!loc.isSameServer(serverId())) {
            catalog.updateRemoteSpawn(loc, updatedAt);
        }
    }

    private void handleRemoteLastPosSync(@NotNull CrossServerMessage msg) {
        UUID playerUuid = msg.getUuid("playerUuid");
        if (playerUuid == null) {
            return;
        }
        boolean deleted = msg.getBoolean("deleted", false);
        boolean clearAll = msg.getBoolean("clearAll", false);
        if (deleted) {
            if (clearAll) {
                lastLocationCache.remove(playerUuid);
                return;
            }
            String srv = msg.getString("server");
            String w = msg.getString("world");
            if (srv != null && w != null) {
                Map<String, WorldRepository.WorldLastLocationRecord> map = lastLocationCache.get(playerUuid);
                if (map != null) {
                    map.remove(WorldCatalog.compositeKey(srv, w));
                }
            }
            return;
        }
        ServerLocation loc = msg.getLocation("location");
        if (loc == null) {
            return;
        }
        long updatedAt = msg.getLong("updatedAt", System.currentTimeMillis());
        WorldRepository.WorldLastLocationRecord incoming = new WorldRepository.WorldLastLocationRecord(playerUuid, loc, updatedAt);
        // 仅当该玩家在本服已有缓存或在线时更新内存缓存，避免无界增长
        if (lastLocationCache.containsKey(playerUuid) || Bukkit.getPlayer(playerUuid) != null) {
            cacheLastLocation(incoming);
        }
    }

    private void handleRemoteForceTp(@NotNull CrossServerMessage msg) {
        UUID targetUuid = msg.getUuid("targetUuid");
        String targetServer = msg.getString("targetServer");
        String targetWorld = msg.getString("targetWorld");
        String displayName = msg.getString("displayName", targetWorld == null ? "" : targetWorld);
        boolean forceSpawn = msg.getBoolean("forceSpawn", false);
        String actorName = msg.getString("actorName", "Console");
        if (targetUuid == null || targetServer == null || targetWorld == null) {
            return;
        }
        Player target = Bukkit.getPlayer(targetUuid);
        if (target == null || !target.isOnline()) {
            return;
        }
        ModuleContext mc = getContext();
        if (mc == null || !isEnabled()) {
            return;
        }
        mc.runTask(target, () -> {
            if (!target.isOnline()) {
                return;
            }
            String lookup = targetServer + ":" + targetWorld;
            WorldCatalog.ResolvedTarget resolved = resolveTarget(lookup).orElseGet(() ->
                    new WorldCatalog.ResolvedTarget(
                            targetServer, targetWorld, null, displayName,
                            targetServer.equalsIgnoreCase(serverId()), false, null
                    ));
            teleportPlayerToResolvedTarget(target, resolved, forceSpawn, true, true, resolvedDest ->
                    notifySenderSafe(target, "teleported-other-target", actorName, formatWorldDisplayName(resolvedDest.displayName())));
        });
    }

    private void handleRemoteSpawnResolveReq(@NotNull CrossServerMessage msg) {
        String queryId = msg.getString("queryId");
        String requestedWorld = msg.getString("world");
        if (queryId == null || requestedWorld == null || requestedWorld.isBlank()) {
            return;
        }
        ModuleContext mc = getContext();
        if (mc == null || !isEnabled()) {
            return;
        }
        mc.runTask(() -> {
            Optional<WorldCatalog.ResolvedTarget> localResolved = resolveLocalOnly(requestedWorld);
            if (localResolved.isEmpty()) {
                publishCrossServerTo(msg.sourceServer(), ACTION_SPAWN_RESOLVE_RES, b -> b
                        .put("queryId", queryId)
                        .put("found", false));
                return;
            }
            WorldCatalog.ResolvedTarget t = localResolved.get();
            WorldConfig.EffectiveWorldRules rules = config.rulesForWorld(t.world());
            WorldRepository.WorldSpawnRecord custom = worldSpawnCache.get(t.compositeKey());
            ServerLocation loc = custom != null
                    ? custom.location()
                    : (t.entry() != null ? t.entry().defaultSpawn() : null);
            String env = t.entry() != null ? t.entry().environment() : "UNKNOWN";
            if (loc == null) {
                World w = findBukkitWorld(t.world());
                if (w != null) {
                    loc = ServerLocation.fromBukkit(serverId(), w.getSpawnLocation());
                    env = WorldConfig.environmentName(w);
                }
            }
            final ServerLocation finalLoc = loc;
            final String finalEnv = env;
            publishCrossServerTo(msg.sourceServer(), ACTION_SPAWN_RESOLVE_RES, b -> b
                    .put("queryId", queryId)
                    .put("found", finalLoc != null)
                    .put("location", finalLoc)
                    .put("alias", rules.alias())
                    .put("displayName", rules.displayName())
                    .put("requirePermission", rules.requirePermission())
                    .put("hidden", rules.hidden())
                    .put("environment", finalEnv));
        });
    }

    private void handleRemoteSpawnResolveRes(@NotNull CrossServerMessage msg) {
        String queryId = msg.getString("queryId");
        if (queryId == null) {
            return;
        }
        CompletableFuture<Optional<RemoteWorldResolveResult>> future = pendingSpawnResolves.remove(queryId);
        if (future == null) {
            return;
        }
        boolean found = msg.getBoolean("found", false);
        ServerLocation loc = found ? msg.getLocation("location") : null;
        if (loc == null) {
            future.complete(Optional.empty());
            return;
        }
        String alias = msg.getString("alias");
        String displayName = msg.getString("displayName", alias != null && !alias.isBlank() ? alias : loc.world());
        boolean requirePerm = msg.getBoolean("requirePermission", config.defaults().requirePermission());
        boolean hidden = msg.getBoolean("hidden", false);
        String env = msg.getString("environment", "UNKNOWN");
        long now = System.currentTimeMillis();

        WorldCatalogEntry resolvedEntry = new WorldCatalogEntry(
                loc.server(), loc.world(), alias, displayName, "", null, env,
                loc, 0, requirePerm, hidden, false, now
        );
        catalog.updateRemoteResolvedEntry(resolvedEntry, now);
        future.complete(Optional.of(new RemoteWorldResolveResult(
                loc, alias, displayName, requirePerm, hidden, env
        )));
    }

    // ==================== PAPI 占位符解析 ====================

    @NotNull
    private String resolveWorldAliasPlaceholder(@Nullable OfflinePlayer player) {
        if (player == null) {
            return "";
        }
        // 优先从线程安全内存表读取当前世界，彻底避免 Folia/Canvas 异步或跨区域 PAPI 调用触发线程守卫
        String cachedWorld = localPlayerWorlds.get(player.getUniqueId());
        if (cachedWorld != null && !cachedWorld.isBlank()) {
            return config.rulesForWorld(cachedWorld).displayName();
        }
        Player online = player.getPlayer();
        if (online == null || !online.isOnline()) {
            return "";
        }
        if (!scheduler().isFolia() && Bukkit.isPrimaryThread()) {
            try {
                World world = online.getWorld();
                if (world != null) {
                    return config.rulesForWorld(world.getName()).displayName();
                }
            } catch (Throwable ignored) {
            }
        }
        return "";
    }

    @NotNull
    private String resolveWorldPlayersPlaceholder(@Nullable OfflinePlayer player, @NotNull String rawTarget) {
        if (rawTarget.isBlank()) {
            return "0";
        }
        Optional<WorldCatalog.ResolvedTarget> resolved = resolveTarget(rawTarget);
        if (resolved.isEmpty()) {
            return "0";
        }
        WorldCatalog.ResolvedTarget target = resolved.get();
        if (target.local()) {
            World w = findBukkitWorld(target.world());
            return w != null ? String.valueOf(countLocalPlayersInWorld(w)) : "0";
        }
        return target.entry() != null ? String.valueOf(target.entry().playerCount()) : "0";
    }

    @NotNull
    private String resolveWorldHasLastPosPlaceholder(@Nullable OfflinePlayer player, @NotNull String rawTarget) {
        String falseVal = config.papi().hasLastPosFalse();
        if (player == null || rawTarget.isBlank()) {
            return falseVal;
        }
        String[] sw = resolveServerAndWorldForHistory(rawTarget);
        if (sw == null) {
            return falseVal;
        }
        String ck = WorldCatalog.compositeKey(sw[0], sw[1]);
        Map<String, WorldRepository.WorldLastLocationRecord> map = lastLocationCache.get(player.getUniqueId());
        boolean has = map != null && map.containsKey(ck);
        return has ? config.papi().hasLastPosTrue() : falseVal;
    }

    // ==================== 本地目录构建 & 目标解析辅助 ====================

    @NotNull
    public List<WorldCatalogEntry> buildLocalCatalogEntries() {
        List<WorldCatalogEntry> list = new ArrayList<>();
        long now = System.currentTimeMillis();
        if (Bukkit.getServer() == null) {
            return list;
        }
        for (World world : Bukkit.getWorlds()) {
            String worldName = world.getName();
            WorldConfig.EffectiveWorldRules rules = config.rulesForWorld(worldName);
            if (!rules.enabled()) {
                continue;
            }
            String ck = WorldCatalog.compositeKey(serverId(), worldName);
            WorldRepository.WorldSpawnRecord customSpawn = worldSpawnCache.get(ck);
            ServerLocation spawnLoc = customSpawn != null
                    ? customSpawn.location()
                    : ServerLocation.fromBukkit(serverId(), world.getSpawnLocation());
            int count = countLocalPlayersInWorld(world);
            list.add(new WorldCatalogEntry(
                    serverId(),
                    worldName,
                    rules.alias(),
                    rules.displayName(),
                    rules.description(),
                    rules.iconName(),
                    WorldConfig.environmentName(world),
                    spawnLoc,
                    count,
                    rules.requirePermission(),
                    rules.hidden(),
                    true,
                    now
            ));
        }
        return list;
    }

    @NotNull
    public List<WorldCatalogEntry> collectVisibleEntries(@NotNull CommandSender sender) {
        List<WorldCatalogEntry> all = catalog.collectNetworkEntries(
                buildLocalCatalogEntries(), serverId(), config, worldSpawnCache
        );
        boolean seeHidden = hasPermission(sender, PERM_SEE_HIDDEN);
        List<WorldCatalogEntry> out = new ArrayList<>(all.size());
        for (WorldCatalogEntry entry : all) {
            if (entry.hidden() && !seeHidden) {
                continue;
            }
            if (!canAccessEntry(sender, entry)) {
                continue;
            }
            out.add(entry);
        }
        return out;
    }

    @NotNull
    public Optional<WorldCatalog.ResolvedTarget> resolveTarget(@NotNull String rawInput) {
        return catalog.resolveTarget(
                rawInput,
                serverId(),
                buildLocalCatalogEntries(),
                config,
                worldSpawnCache,
                crossServer().isEnabled()
        );
    }

    @NotNull
    private Optional<WorldCatalog.ResolvedTarget> resolveLocalOnly(@NotNull String rawInput) {
        List<WorldCatalogEntry> locals = buildLocalCatalogEntries();
        for (WorldCatalogEntry entry : locals) {
            if (entry.world().equalsIgnoreCase(rawInput)
                    || (entry.alias() != null && entry.alias().equalsIgnoreCase(rawInput))) {
                return Optional.of(new WorldCatalog.ResolvedTarget(
                        serverId(), entry.world(), entry.alias(), entry.displayName(), true, true, entry
                ));
            }
        }
        WorldConfig.WorldProfile profile = config.findProfileByAlias(rawInput);
        if (profile != null && profile.enabled() && profile.isLocal(serverId())) {
            for (WorldCatalogEntry entry : locals) {
                if (entry.world().equalsIgnoreCase(profile.world())) {
                    return Optional.of(new WorldCatalog.ResolvedTarget(
                            serverId(), entry.world(), entry.alias(), entry.displayName(), true, true, entry
                    ));
                }
            }
        }
        return Optional.empty();
    }

    /**
     * 解析 {@code lastpos} / {@code clearpos} / PAPI 用的 {@code [server, world]}（即使远端已离线，也允许显式 {@code server:world} 查删历史）。
     */
    @Nullable
    private String[] resolveServerAndWorldForHistory(@NotNull String rawInput) {
        String trimmed = rawInput.trim();
        if (trimmed.isEmpty()) {
            return null;
        }
        Optional<WorldCatalog.ResolvedTarget> resolved = resolveTarget(trimmed);
        if (resolved.isPresent()) {
            return new String[]{resolved.get().server(), resolved.get().world()};
        }
        int colon = trimmed.indexOf(':');
        if (colon > 0 && colon < trimmed.length() - 1) {
            return new String[]{trimmed.substring(0, colon).trim(), trimmed.substring(colon + 1).trim()};
        }
        return new String[]{serverId(), trimmed};
    }

    private List<String> suggestTargets(@NotNull CommandSender sender, @Nullable String current, boolean includeAll) {
        List<String> suggestions = new ArrayList<>(catalog.suggestTargets(collectVisibleEntries(sender), config, current));
        if (includeAll) {
            String lower = current == null ? "" : current.toLowerCase(Locale.ROOT);
            if ("all".startsWith(lower)) {
                suggestions.add(0, "all");
            }
        }
        return suggestions;
    }

    // ==================== 内部生命周期、缓存与工具方法 ====================

    private void closeAllOpenWorldGuisOnDisable() {
        if (Bukkit.getServer() == null) {
            return;
        }
        boolean pluginActive = plugin().isEnabled();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (!player.isOnline()) {
                continue;
            }
            if (pluginActive) {
                // 使用插件级 scheduler() 投递到玩家实体线程关闭 GUI（不被 ModuleContext#cleanup() 取消，杜绝热停用刷物）
                try {
                    scheduler().runTask(player, () -> closeWorldGuiIfOpen(player));
                } catch (RuntimeException ignored) {
                    closeWorldGuiIfOpen(player);
                }
            } else {
                closeWorldGuiIfOpen(player);
            }
        }
    }

    private static void closeWorldGuiIfOpen(@NotNull Player player) {
        try {
            if (!player.isOnline()) {
                return;
            }
            var view = player.getOpenInventory();
            if (view != null && view.getTopInventory() != null
                    && view.getTopInventory().getHolder() instanceof WorldGuiHolder) {
                view.getTopInventory().clear();
                player.closeInventory();
            }
        } catch (Throwable ignored) {
        }
    }

    private void saveAllOnlinePlayersLocationsOnDisable() {
        if (repository == null || Bukkit.getServer() == null) {
            return;
        }
        if (plugin().isEnabled()) {
            // 运行时停用模块：直接走 scheduler() + storage().runAsync，绝不依赖即将被 ModuleContext#cleanup() 取消的任务
            for (Player player : Bukkit.getOnlinePlayers()) {
                if (!player.isOnline()) {
                    continue;
                }
                final UUID uuid = player.getUniqueId();
                if (isJoinRedirecting(uuid)) {
                    continue;
                }
                final String currentServer = serverId();
                final WorldRepository repo = this.repository;
                final WorldConfig cfgSnapshot = this.config;
                try {
                    scheduler().runTask(player, () -> {
                        if (!player.isOnline() || isJoinRedirecting(uuid) || player.isDead()) {
                            return;
                        }
                        Location loc = player.getLocation();
                        if (loc.getWorld() == null) {
                            return;
                        }
                        if (isDeathDepartureGuarded(uuid, loc.getWorld().getName())) {
                            return;
                        }
                        if (!cfgSnapshot.rulesForWorld(loc.getWorld().getName()).rememberLastLocation()) {
                            return;
                        }
                        ServerLocation serverLoc = ServerLocation.fromBukkit(currentServer, loc);
                        repo.upsertLastLocationAsync(new WorldRepository.WorldLastLocationRecord(
                                uuid, serverLoc, System.currentTimeMillis()
                        ));
                    });
                } catch (RuntimeException ex) {
                    plugin().getLogger().log(Level.FINE, "停用 world 模块调度保存玩家位置失败: " + player.getName(), ex);
                }
            }
            return;
        }

        // 插件全量关闭阶段（调度器即将停用）：尽力同步落库当前在线玩家快照
        List<WorldRepository.WorldLastLocationRecord> batch = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (isJoinRedirecting(player.getUniqueId()) || player.isDead()) {
                continue;
            }
            try {
                Location loc = player.getLocation();
                if (loc.getWorld() != null
                        && !isDeathDepartureGuarded(player.getUniqueId(), loc.getWorld().getName())
                        && shouldRememberLastLocationLocal(loc.getWorld().getName())) {
                    batch.add(new WorldRepository.WorldLastLocationRecord(
                            player.getUniqueId(), ServerLocation.fromBukkit(serverId(), loc), now
                    ));
                }
            } catch (Throwable ignored) {
                // Folia 关服阶段若某玩家所在区域不可读取则跳过
            }
        }
        if (!batch.isEmpty()) {
            try {
                repository.upsertLastLocationsBatch(batch);
            } catch (SQLException ex) {
                plugin().getLogger().log(Level.WARNING, "插件关闭时同步保存玩家世界位置失败", ex);
            }
        }
    }

    private void restartCatalogSyncTask(@NotNull ModuleContext context) {
        stopCatalogSyncTask();
        if (!config.crossServerCatalogEnabled()) {
            return;
        }
        long periodTicks = Math.max(100L, config.catalogSyncIntervalSeconds() * 20L);
        // 在全局线程定时广播本服世界清单并清理过期远端目录（兼容 Paper/Folia/Canvas）
        catalogSyncTask = context.runTimer(() -> {
            if (!isEnabled()) {
                return;
            }
            catalog.pruneExpired(System.currentTimeMillis(), config.catalogTimeoutSeconds() * 1000L);
            broadcastLocalCatalog(null);
        }, periodTicks, periodTicks);
    }

    private void stopCatalogSyncTask() {
        UniversalTask task = catalogSyncTask;
        catalogSyncTask = null;
        if (task != null) {
            task.cancel();
        }
    }

    private void refreshWorldSpawnsAsync() {
        if (repository == null) {
            return;
        }
        repository.findAllWorldSpawnsAsync().whenComplete((all, err) -> {
            if (err != null) {
                plugin().getLogger().log(Level.WARNING, "异步加载世界独立出生点缓存失败", err);
                return;
            }
            worldSpawnCache.clear();
            if (all != null) {
                worldSpawnCache.putAll(all);
            }
        });
    }

    private void preloadOnlinePlayersState(@NotNull ModuleContext context) {
        if (Bukkit.getServer() == null) {
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            UUID uuid = player.getUniqueId();
            // 通过玩家实体线程安全读取当前所在世界，杜绝 Folia/Canvas 热启用跨区域异常
            context.runTask(player, () -> {
                if (!player.isOnline()) {
                    return;
                }
                World world = player.getWorld();
                if (world != null) {
                    localPlayerWorlds.put(uuid, world.getName());
                    currentEnteredWorld.putIfAbsent(uuid, world.getName());
                }
            });
            preloadPlayerLastLocationsAsync(uuid);
        }
    }

    private void preloadPlayerLastLocationsAsync(@NotNull UUID playerUuid) {
        if (repository == null) {
            return;
        }
        repository.findAllLastLocationsByPlayerAsync(playerUuid).whenComplete((all, err) -> {
            if (err != null || all == null) {
                return;
            }
            Map<String, WorldRepository.WorldLastLocationRecord> target =
                    lastLocationCache.computeIfAbsent(playerUuid, k -> new ConcurrentHashMap<>());
            for (Map.Entry<String, WorldRepository.WorldLastLocationRecord> e : all.entrySet()) {
                target.merge(e.getKey(), e.getValue(), (existing, loaded) ->
                        existing.updatedAt() >= loaded.updatedAt() ? existing : loaded);
            }
        });
    }

    private void cacheLastLocation(@NotNull WorldRepository.WorldLastLocationRecord record) {
        lastLocationCache
                .computeIfAbsent(record.playerUuid(), k -> new ConcurrentHashMap<>())
                .compute(record.compositeWorldKey(), (k, existing) ->
                        (existing == null || record.updatedAt() >= existing.updatedAt()) ? record : existing);
    }

    private void clearRuntimeState() {
        catalog.clear();
        worldSpawnCache.clear();
        lastLocationCache.clear();
        localPlayerWorlds.clear();
        currentEnteredWorld.clear();
        pendingPreTeleportFromWorld.clear();
        deathDepartureGuards.clear();
        teleportCooldowns.clear();
        notifyCooldowns.clear();
    }

    private boolean shouldRememberLastLocationLocal(@NotNull String worldName) {
        return config.rulesForWorld(worldName).rememberLastLocation();
    }

    private boolean shouldRememberLastLocationForTarget(@NotNull WorldCatalog.ResolvedTarget target) {
        if (config.isLastLocationBlacklisted(target.world())) {
            return false;
        }
        if (target.local()) {
            return config.rulesForWorld(target.world()).rememberLastLocation();
        }
        WorldConfig.WorldProfile remote = config.findRemoteProfile(target.server(), target.world());
        if (remote != null && remote.rememberLastLocation() != null) {
            return remote.rememberLastLocation();
        }
        return config.defaults().rememberLastLocation();
    }

    private TeleportOptions buildTeleportOptions(
            @NotNull Player player,
            @NotNull WorldCatalog.ResolvedTarget target,
            boolean bypassChecks
    ) {
        WorldConfig.TeleportSettings tpCfg = config.teleportSettingsFor(target.server(), target.world(), serverId());
        CoreConfig.TeleportSettings coreTp = coreConfig().teleport();
        int warmup = tpCfg.warmupSeconds() != null ? tpCfg.warmupSeconds() : coreTp.defaultWarmupSeconds();
        boolean cancelMove = tpCfg.cancelOnMove() != null ? tpCfg.cancelOnMove() : coreTp.cancelOnMove();
        boolean cancelDamage = tpCfg.cancelOnDamage() != null ? tpCfg.cancelOnDamage() : coreTp.cancelOnDamage();
        boolean safe = tpCfg.safeLocation() != null ? tpCfg.safeLocation() : coreTp.safeLocationCheck();
        boolean bypassWarmup = bypassChecks
                || hasPermission(player, PERM_BYPASS_WARMUP)
                || hasPermission(player, CrossServerTeleportService.PERM_BYPASS_WARMUP);
        return TeleportOptions.builder()
                .warmupSeconds(Math.max(0, warmup))
                .cancelOnMove(cancelMove)
                .cancelOnDamage(cancelDamage)
                .safeLocation(safe)
                .bypassWarmup(bypassWarmup)
                .suppressSuccessMessage(true)
                .reason("world:" + target.server() + ":" + target.world())
                .build();
    }

    private long getRemainingCooldownSeconds(@NotNull Player player, @NotNull String server, @NotNull String world) {
        if (hasPermission(player, PERM_BYPASS_COOLDOWN) || hasPermission(player, "yess.teleport.bypass.cooldown")) {
            return 0L;
        }
        WorldConfig.TeleportSettings tp = config.teleportSettingsFor(server, world, serverId());
        int cd = tp.cooldownSeconds() != null ? tp.cooldownSeconds() : 0;
        if (cd <= 0) {
            return 0L;
        }
        Long expires = teleportCooldowns.get(player.getUniqueId());
        if (expires == null) {
            return 0L;
        }
        long now = System.currentTimeMillis();
        if (expires <= now) {
            teleportCooldowns.remove(player.getUniqueId(), expires);
            return 0L;
        }
        return (expires - now + 999L) / 1000L;
    }

    private void recordCooldown(@NotNull Player player, @NotNull String server, @NotNull String world) {
        if (hasPermission(player, PERM_BYPASS_COOLDOWN) || hasPermission(player, "yess.teleport.bypass.cooldown")) {
            return;
        }
        WorldConfig.TeleportSettings tp = config.teleportSettingsFor(server, world, serverId());
        int cd = tp.cooldownSeconds() != null ? tp.cooldownSeconds() : 0;
        if (cd > 0) {
            teleportCooldowns.put(player.getUniqueId(), System.currentTimeMillis() + cd * 1000L);
        }
    }

    private boolean shouldNotify(@NotNull UUID playerUuid) {
        long cdMs = config.notifyCooldownSeconds() * 1000L;
        if (cdMs <= 0L) {
            return true;
        }
        long now = System.currentTimeMillis();
        Long next = notifyCooldowns.get(playerUuid);
        if (next != null && next > now) {
            return false;
        }
        notifyCooldowns.put(playerUuid, now + cdMs);
        return true;
    }

    private int countLocalPlayersInWorld(@NotNull World world) {
        // Folia/Canvas 或非主线程下直接读取线程安全内存表，绝不调用 world.getPlayers() 触发线程守卫
        if (!scheduler().isFolia() && Bukkit.isPrimaryThread()) {
            try {
                return world.getPlayers().size();
            } catch (Throwable ignored) {
            }
        }
        int count = 0;
        String targetName = world.getName();
        for (String wName : localPlayerWorlds.values()) {
            if (targetName.equals(wName)) {
                count++;
            }
        }
        return count;
    }

    @NotNull
    private CompletableFuture<Optional<ResolvedPlayerIdentity>> resolvePlayerIdentityAsync(@NotNull String name) {
        Player local = findLocalPlayer(name);
        if (local != null) {
            return CompletableFuture.completedFuture(Optional.of(new ResolvedPlayerIdentity(local.getUniqueId(), local.getName())));
        }
        Optional<NetworkPlayer> net = networkPlayers().findPlayer(name);
        if (net.isPresent()) {
            return CompletableFuture.completedFuture(Optional.of(new ResolvedPlayerIdentity(net.get().uuid(), net.get().name())));
        }
        CompletableFuture<Optional<ResolvedPlayerIdentity>> future = new CompletableFuture<>();
        scheduler().runAsync(() -> {
            try {
                Optional<PlayerProfile> profile = storage().findPlayerProfileByName(name);
                future.complete(profile.map(p -> new ResolvedPlayerIdentity(p.uuid(), p.name())));
            } catch (Throwable ex) {
                plugin().getLogger().log(Level.WARNING, "异步查询离线玩家档案失败: " + name, ex);
                future.complete(Optional.empty());
            }
        });
        return future;
    }

    @NotNull
    private static Component formatWorldDisplayName(@Nullable String displayName) {
        return ComponentFormatter.format(displayName == null ? "" : displayName);
    }

    private void notifySenderSafe(@NotNull CommandSender sender, @NotNull String key, @NotNull Object... args) {
        if (sender instanceof Player player) {
            ModuleContext mc = getContext();
            if (mc != null) {
                mc.runTask(player, () -> {
                    if (player.isOnline()) {
                        send(player, key, args);
                    }
                });
            }
        } else {
            send(sender, key, args);
        }
    }

    private void notifySenderCoreSafe(@NotNull CommandSender sender, @NotNull String key, @NotNull Object... args) {
        if (sender instanceof Player player) {
            ModuleContext mc = getContext();
            if (mc != null) {
                mc.runTask(player, () -> {
                    if (player.isOnline()) {
                        sendCore(player, key, args);
                    }
                });
            }
        } else {
            sendCore(sender, key, args);
        }
    }

    @Nullable
    private static World findBukkitWorld(@NotNull String worldName) {
        if (Bukkit.getServer() == null) {
            return null;
        }
        World exact = Bukkit.getWorld(worldName);
        if (exact != null) {
            return exact;
        }
        for (World w : Bukkit.getWorlds()) {
            if (w.getName().equalsIgnoreCase(worldName)) {
                return w;
            }
        }
        return null;
    }

    @Nullable
    private static Player findLocalPlayer(@NotNull String name) {
        Player exact = Bukkit.getPlayerExact(name);
        if (exact != null && exact.isOnline()) {
            return exact;
        }
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getName().equalsIgnoreCase(name)) {
                return p;
            }
        }
        return null;
    }
}
