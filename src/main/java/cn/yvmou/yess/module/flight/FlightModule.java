package cn.yvmou.yess.module.flight;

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
import cn.yvmou.yess.core.SoundEffects;
import cn.yvmou.yess.module.world.WorldModule;
import cn.yvmou.yess.sync.CrossServerMessage;
import cn.yvmou.yess.sync.NetworkPlayer;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerToggleFlightEvent;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * YEss 第 20 个官方模块：飞行能量系统（{@code flight}）。
 * <p>
 * 提供双池飞行能量模型（每日基础池 + 永久额外储存池）、权限组配额、每日重置/落地自然恢复、
 * 冲刺与分世界消耗倍率、世界黑白名单与 {@code world} 模块和谐共存、Dominion 领地免费飞、
 * PvP/PvE 受击中断、高空断电防摔保护、BossBar/ActionBar 动态反馈、原版/CraftEngine 物品充能、
 * Vault 金币购能、SQLite/MySQL 持久化、跨服实时同步及 7 个 PAPI 占位符。
 * </p>
 */
public final class FlightModule extends EssModule {

    // ==================== 权限常量 ====================

    public static final String PERM_USE = "yess.flight.use";
    public static final String PERM_STATUS = "yess.flight.status";
    public static final String PERM_BAR = "yess.flight.bar";
    public static final String PERM_CHARGE = "yess.flight.charge";
    public static final String PERM_BUY = "yess.flight.buy";
    public static final String PERM_OTHERS = "yess.flight.others";
    public static final String PERM_ADMIN = "yess.flight.admin";
    public static final String PERM_INFINITE = "yess.flight.infinite";
    public static final String PERM_GROUP_PREFIX = "yess.flight.group.";
    public static final String PERM_BYPASS_WORLD = "yess.flight.bypass.world";
    public static final String PERM_BYPASS_COMBAT = "yess.flight.bypass.combat";

    // ==================== 跨服动作常量（mod:flight） ====================

    public static final String ACTION_ENERGY_SYNC = "energy_sync";
    public static final String ACTION_FORCE_TOGGLE = "force_toggle";
    public static final String ACTION_ADMIN_MODIFY = "admin_modify";

    /** 跨服同步早于 PlayerJoinEvent 到达时的短缓冲 TTL（毫秒）。 */
    static final long PENDING_REMOTE_SYNC_TTL_MS = 15_000L;
    /** 右键充能防手抖冷却（毫秒）。 */
    static final long RIGHT_CLICK_CHARGE_COOLDOWN_MS = 350L;
    /** 无上限池安全上界（防双精度溢出为 Infinity 后被归零）。 */
    private static final double MAX_SAFE_ENERGY = 1_000_000_000.0;

    private enum AdminOp {
        GIVE,
        TAKE,
        SET,
        RESET
    }

    private enum PoolTarget {
        EXTRA,
        DAILY
    }

    private record TargetIdentity(@NotNull UUID uuid, @NotNull String name) {
    }

    private record PendingRemoteSync(@NotNull FlightRecord record, long receivedAtMillis) {
    }

    private record StatusViewSnapshot(
            @NotNull FlightRecord record,
            @NotNull FlightConfig.GroupProfile group,
            boolean infinite,
            boolean freeZone,
            @Nullable String freeZoneName
    ) {
    }

    /**
     * 单玩家线程安全运行时飞行状态（以实例锁同步字段读写，确保跨线程 PAPI / 异步落盘 / 实体 Tick 一致）。
     */
    static final class PlayerFlightState {
        final UUID playerUuid;
        double dailyEnergy;
        double extraEnergy;
        String lastResetDay;
        boolean flyEnabled;
        FlightConfig.DisplayMode barMode;
        long totalFlownSeconds;
        double flownSecondAccumulator;
        long updatedAt;
        boolean dirty;
        boolean hydrated;
        boolean transferredOut;
        boolean managedByModule;

        // 供 PAPI 线程安全读取的缓存字段
        FlightConfig.GroupProfile cachedGroup;
        boolean cachedInfinite;
        boolean inFreeZone;
        @Nullable String freeZoneName;
        boolean inDominionFree;

        // 冷却、防摔与低能预警状态
        long lastFlownMillis;
        long combatCooldownUntil;
        long fallProtectedUntil;
        long fallGroundSince;
        final Set<Integer> warnedThresholds = new HashSet<>();

        PlayerFlightState(
                @NotNull FlightRecord rec,
                @NotNull FlightConfig.GroupProfile group,
                boolean infinite,
                boolean hydrated
        ) {
            this.playerUuid = rec.playerUuid();
            this.dailyEnergy = rec.dailyEnergy();
            this.extraEnergy = rec.extraEnergy();
            this.lastResetDay = rec.lastResetDay();
            this.flyEnabled = rec.flyEnabled();
            this.barMode = rec.barMode();
            this.totalFlownSeconds = rec.totalFlownSeconds();
            this.updatedAt = rec.updatedAt();
            this.cachedGroup = group;
            this.cachedInfinite = infinite;
            this.hydrated = hydrated;
        }

        synchronized double totalEnergy() {
            return dailyEnergy + extraEnergy;
        }

        synchronized FlightRecord toRecord() {
            return new FlightRecord(
                    playerUuid,
                    dailyEnergy,
                    extraEnergy,
                    lastResetDay,
                    flyEnabled,
                    barMode,
                    totalFlownSeconds,
                    updatedAt
            );
        }

        synchronized FlightDisplayManager.RenderSnapshot toRenderSnapshot(@NotNull FlightConfig cfg) {
            FlightConfig.DisplayMode effectiveMode = cfg.features().barToggle()
                    ? barMode
                    : cfg.display().defaultMode();
            return new FlightDisplayManager.RenderSnapshot(
                    dailyEnergy,
                    extraEnergy,
                    cachedGroup.dailyCapacity(),
                    cachedInfinite,
                    inFreeZone,
                    freeZoneName,
                    effectiveMode
            );
        }

        synchronized StatusViewSnapshot toStatusSnapshot() {
            return new StatusViewSnapshot(toRecord(), cachedGroup, cachedInfinite, inFreeZone, freeZoneName);
        }
    }

    private FlightRepository repository;
    private volatile FlightConfig config = FlightConfig.empty();
    private volatile Clock clock = Clock.systemUTC();

    private final DominionFlightHook dominionHook = new DominionFlightHook();
    private final CraftEngineItemHook craftEngineHook = new CraftEngineItemHook();
    private final VaultEconomyHook vaultHook = new VaultEconomyHook();
    private final FlightDisplayManager displayManager = new FlightDisplayManager();

    private final Map<UUID, PlayerFlightState> states = new ConcurrentHashMap<>();
    private final Map<UUID, PendingRemoteSync> pendingRemoteSyncs = new ConcurrentHashMap<>();
    private final Map<UUID, Long> lastRightClickChargeMillis = new ConcurrentHashMap<>();
    private final List<String> registeredCommands = new ArrayList<>();

    private volatile UniversalTask tickTask;
    private volatile UniversalTask flushTask;

    public FlightModule(@NotNull YEssPlugin plugin) {
        super(plugin, ModuleIds.FLIGHT, "飞行能量系统",
                "双池飞行能量、每日重置与自然恢复、权限组配额、Dominion 领地免费飞、物品充能、Vault 购能与跨服同步");
    }

    @Override
    protected void initSchema(@NotNull Database database) throws Exception {
        FlightRepository.migrate(migration(), database);
    }

    @Override
    protected void onModuleEnable(@NotNull ModuleContext context) {
        this.repository = new FlightRepository(storage());
        this.config = FlightConfig.load(moduleConfig(), plugin().getLogger());
        states.clear();
        pendingRemoteSyncs.clear();
        lastRightClickChargeMillis.clear();

        context.registerListener(new FlightListener(this));
        onPostRespawn(EventPriority.MONITOR, this::handlePostRespawn);
        registerPreTeleportHook((player, from, to, reason) -> {
            if (!to.isSameServer(serverId())) {
                flushAndSyncPlayerOnTransfer(player.getUniqueId());
            }
        });

        registerModuleCommands(context);
        registerPlaceholders();

        subscribeCrossServer(ACTION_ENERGY_SYNC, this::handleRemoteEnergySync);
        subscribeCrossServer(ACTION_FORCE_TOGGLE, this::handleRemoteForceToggle);
        subscribeCrossServer(ACTION_ADMIN_MODIFY, this::handleRemoteAdminModify);

        restartBackgroundTasks(context);

        // Folia/Canvas 线程安全：热启用时对已在线玩家切回各自实体线程再加载状态
        for (Player online : Bukkit.getOnlinePlayers()) {
            context.runTask(online, () -> {
                if (online.isOnline() && isEnabled()) {
                    loadOnlinePlayerState(online);
                }
            });
        }
    }

    @Override
    protected void onModuleReload() {
        this.config = FlightConfig.load(moduleConfig(), plugin().getLogger());
        ModuleContext ctx = requireContext();
        unregisterModuleCommands(ctx);
        registerModuleCommands(ctx);
        restartBackgroundTasks(ctx);

        for (Player online : Bukkit.getOnlinePlayers()) {
            ctx.runTask(online, () -> {
                if (online.isOnline() && isEnabled()) {
                    refreshPlayerProfileOnEntityThread(online);
                }
            });
        }
    }

    @Override
    protected void onModuleDisable() {
        stopBackgroundTasks();

        // 1. 仅快照已完成加载（hydrated）且未跨服切出的在线玩家记录，严防未加载占位态覆盖数据库
        List<FlightRecord> snapshots = new ArrayList<>();
        Set<UUID> toDisableFlight = new HashSet<>();
        for (PlayerFlightState st : states.values()) {
            synchronized (st) {
                if (st.hydrated && !st.transferredOut) {
                    snapshots.add(st.toRecord());
                }
                if (st.flyEnabled || st.managedByModule) {
                    toDisableFlight.add(st.playerUuid);
                }
            }
        }

        // 2. 通过插件级调度器安全隐藏所有 BossBar 并关闭由本模块开启的飞行（高空停用给予足额缓降防摔死）
        FlightConfig currentCfg = this.config;
        displayManager.clearAllOnDisable(plugin(), scheduler());
        int disableSlowSec = currentCfg.fallProtection().enabled()
                ? Math.max(currentCfg.fallProtection().slowFallingSeconds(), (int) currentCfg.fallProtection().durationSeconds())
                : 0;
        for (UUID uuid : toDisableFlight) {
            Player player = Bukkit.getPlayer(uuid);
            if (player == null || !player.isOnline()) {
                continue;
            }
            runPluginEntityCleanup(player, () -> {
                if (!player.isOnline()) {
                    return;
                }
                if (isSurvivalOrAdventureMode(player.getGameMode())) {
                    boolean airborne = player.isFlying() || !isPlayerOnGround(player);
                    player.setFlying(false);
                    player.setAllowFlight(false);
                    if (airborne && disableSlowSec > 0) {
                        player.addPotionEffect(new PotionEffect(
                                PotionEffectType.SLOW_FALLING,
                                disableSlowSec * 20,
                                0,
                                true,
                                false,
                                false
                        ));
                    }
                }
            });
        }

        // 3. 热停用走插件级异步批量事务落盘；关服停机（plugin.isEnabled()==false）同步落盘防止关库前丢数
        if (repository != null && !snapshots.isEmpty()) {
            if (plugin().isEnabled()) {
                repository.upsertBatchAsync(snapshots);
            } else {
                try {
                    repository.upsertBatch(snapshots);
                } catch (SQLException ex) {
                    plugin().getLogger().log(Level.SEVERE, "关服同步保存飞行能量失败", ex);
                }
            }
        }

        states.clear();
        pendingRemoteSyncs.clear();
        lastRightClickChargeMillis.clear();
        registeredCommands.clear();
    }

    // ==================== 公开访问器与测试注入点 ====================

    @NotNull
    public FlightConfig config() {
        return config;
    }

    @NotNull
    public FlightRepository repository() {
        return repository;
    }

    @NotNull
    public DominionFlightHook dominionHook() {
        return dominionHook;
    }

    @NotNull
    public CraftEngineItemHook craftEngineHook() {
        return craftEngineHook;
    }

    @NotNull
    public VaultEconomyHook vaultHook() {
        return vaultHook;
    }

    @NotNull
    public FlightDisplayManager displayManager() {
        return displayManager;
    }

    public void setClock(@NotNull Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock must not be null");
    }

    @NotNull
    public Optional<FlightRecord> getCachedRecord(@NotNull UUID playerUuid) {
        PlayerFlightState st = states.get(playerUuid);
        if (st == null) {
            return Optional.empty();
        }
        synchronized (st) {
            return st.hydrated ? Optional.of(st.toRecord()) : Optional.empty();
        }
    }

    public boolean isHydrated(@NotNull UUID playerUuid) {
        PlayerFlightState st = states.get(playerUuid);
        if (st == null) {
            return false;
        }
        synchronized (st) {
            return st.hydrated;
        }
    }

    public boolean isFallProtected(@NotNull UUID playerUuid) {
        PlayerFlightState st = states.get(playerUuid);
        if (st == null) {
            return false;
        }
        synchronized (st) {
            return st.fallProtectedUntil > clock.millis();
        }
    }

    public long getCombatCooldownRemainingSeconds(@NotNull UUID playerUuid) {
        PlayerFlightState st = states.get(playerUuid);
        if (st == null) {
            return 0L;
        }
        synchronized (st) {
            long remMs = st.combatCooldownUntil - clock.millis();
            return remMs > 0L ? (remMs + 999L) / 1000L : 0L;
        }
    }

    // ==================== 命令动态注册与回收 ====================

    private void registerModuleCommands(@NotNull ModuleContext context) {
        CommandNode flightCmd = buildFlightCommand();
        context.registerCommand(flightCmd);
        registeredCommands.add(flightCmd.getLiteral());

        if (config.features().flyShortcut()) {
            CommandNode flyShortcut = buildFlyShortcutCommand();
            context.registerCommand(flyShortcut);
            registeredCommands.add(flyShortcut.getLiteral());
        }
    }

    private void unregisterModuleCommands(@NotNull ModuleContext context) {
        for (String cmd : registeredCommands) {
            context.unregisterCommand(cmd);
        }
        registeredCommands.clear();
    }

    private CommandNode buildFlightCommand() {
        Argument<String> playerArg = Argument.string("player")
                .suggests((s, c, cur) -> suggestPlayers(cur));
        Argument<String> amountArg = Argument.string("amount")
                .suggests((s, c, cur) -> filterPrefix(List.of("60", "300", "600", "1800"), cur));
        Argument<String> poolArg = Argument.string("pool")
                .suggests((s, c, cur) -> filterPrefix(List.of("extra", "daily"), cur));

        CommandNode root = CommandNode.literal("flight")
                .aliases("fe", "flyenergy")
                .description("飞行能量系统主命令")
                .permission(PERM_USE)
                .permissionDefault("true")
                .executes((s, c) -> handleToggleCommand(s, null))
                .then(CommandNode.literal("toggle")
                        .description("切换飞行开关")
                        .permission(PERM_USE)
                        .permissionDefault("true")
                        .executes((s, c) -> handleToggleCommand(s, null))
                        .then(CommandNode.argument(playerArg)
                                .permission(PERM_OTHERS)
                                .permissionDefault("op")
                                .executes((s, c) -> handleToggleCommand(s, c.getRequired("player")))))
                .then(CommandNode.literal("status")
                        .aliases("info")
                        .description("查看飞行能量状态")
                        .permission(PERM_STATUS)
                        .permissionDefault("true")
                        .executes((s, c) -> handleStatusCommand(s, null))
                        .then(CommandNode.argument(playerArg)
                                .permission(PERM_OTHERS)
                                .permissionDefault("op")
                                .executes((s, c) -> handleStatusCommand(s, c.getRequired("player")))))
                .then(CommandNode.literal("give")
                        .description("管理员给予玩家飞行能量")
                        .permission(PERM_ADMIN)
                        .permissionDefault("op")
                        .then(CommandNode.argument(playerArg)
                                .permission(PERM_ADMIN)
                                .then(CommandNode.argument(amountArg)
                                        .permission(PERM_ADMIN)
                                        .executes((s, c) -> handleAdminEnergyCommand(s, AdminOp.GIVE, c.getRequired("player"), c.getRequired("amount"), null))
                                        .then(CommandNode.argument(poolArg)
                                                .permission(PERM_ADMIN)
                                                .executes((s, c) -> handleAdminEnergyCommand(s, AdminOp.GIVE, c.getRequired("player"), c.getRequired("amount"), c.getRequired("pool")))))))
                .then(CommandNode.literal("take")
                        .description("管理员扣除玩家飞行能量")
                        .permission(PERM_ADMIN)
                        .permissionDefault("op")
                        .then(CommandNode.argument(playerArg)
                                .permission(PERM_ADMIN)
                                .then(CommandNode.argument(amountArg)
                                        .permission(PERM_ADMIN)
                                        .executes((s, c) -> handleAdminEnergyCommand(s, AdminOp.TAKE, c.getRequired("player"), c.getRequired("amount"), null))
                                        .then(CommandNode.argument(poolArg)
                                                .permission(PERM_ADMIN)
                                                .executes((s, c) -> handleAdminEnergyCommand(s, AdminOp.TAKE, c.getRequired("player"), c.getRequired("amount"), c.getRequired("pool")))))))
                .then(CommandNode.literal("set")
                        .description("管理员设置玩家飞行能量")
                        .permission(PERM_ADMIN)
                        .permissionDefault("op")
                        .then(CommandNode.argument(playerArg)
                                .permission(PERM_ADMIN)
                                .then(CommandNode.argument(amountArg)
                                        .permission(PERM_ADMIN)
                                        .executes((s, c) -> handleAdminEnergyCommand(s, AdminOp.SET, c.getRequired("player"), c.getRequired("amount"), null))
                                        .then(CommandNode.argument(poolArg)
                                                .permission(PERM_ADMIN)
                                                .executes((s, c) -> handleAdminEnergyCommand(s, AdminOp.SET, c.getRequired("player"), c.getRequired("amount"), c.getRequired("pool")))))))
                .then(CommandNode.literal("reset")
                        .description("管理员重置玩家每日飞行额度")
                        .permission(PERM_ADMIN)
                        .permissionDefault("op")
                        .then(CommandNode.argument(playerArg)
                                .permission(PERM_ADMIN)
                                .executes((s, c) -> handleAdminResetCommand(s, c.getRequired("player")))))
                .then(CommandNode.literal("help")
                        .description("查看飞行能量命令帮助")
                        .permission(PERM_USE)
                        .permissionDefault("true")
                        .executes(this::handleHelpCommand));

        if (config.features().barToggle()) {
            Argument<String> barModeArg = Argument.string("mode")
                    .suggests((s, c, cur) -> filterPrefix(List.of("bossbar", "actionbar", "none"), cur));
            root.then(CommandNode.literal("bar")
                    .description("切换个人能量条展示方式")
                    .permission(PERM_BAR)
                    .permissionDefault("true")
                    .executes((s, c) -> handleBarCommand(s, null))
                    .then(CommandNode.argument(barModeArg)
                            .permission(PERM_BAR)
                            .executes((s, c) -> handleBarCommand(s, c.getRequired("mode")))));
        }

        if (config.features().itemCharge()) {
            root.then(CommandNode.literal("charge")
                    .description("使用手持充能物品补充额外飞行能量")
                    .permission(PERM_CHARGE)
                    .permissionDefault("true")
                    .executes((s, c) -> handleChargeCommand(s, false))
                    .then(CommandNode.literal("all")
                            .permission(PERM_CHARGE)
                            .executes((s, c) -> handleChargeCommand(s, true))));
        }

        if (config.features().vaultBuy()) {
            Argument<Integer> buyAmountArg = Argument.integer("amount")
                    .suggests((s, c, cur) -> filterPrefix(List.of("60", "300", "600"), cur));
            root.then(CommandNode.literal("buy")
                    .description("使用" + resolveBuyCurrencyLabel() + "购买额外飞行能量")
                    .permission(PERM_BUY)
                    .permissionDefault("true")
                    .then(CommandNode.argument(buyAmountArg)
                            .permission(PERM_BUY)
                            .executes((s, c) -> handleBuyCommand(s, c.getRequired("amount")))));
        }

        return root;
    }

    private CommandNode buildFlyShortcutCommand() {
        Argument<String> playerArg = Argument.string("player")
                .suggests((s, c, cur) -> suggestPlayers(cur));
        return CommandNode.literal("fly")
                .description("快捷切换飞行能量开关")
                .permission(PERM_USE)
                .permissionDefault("true")
                .executes((s, c) -> handleToggleCommand(s, null))
                .then(CommandNode.argument(playerArg)
                        .permission(PERM_OTHERS)
                        .permissionDefault("op")
                        .executes((s, c) -> handleToggleCommand(s, c.getRequired("player"))));
    }

    // ==================== 定时任务管理 ====================

    private void restartBackgroundTasks(@NotNull ModuleContext context) {
        stopBackgroundTasks();
        long tickPeriod = Math.max(5L, config.consumption().tickIntervalTicks());
        double dtSeconds = tickPeriod / 20.0;
        this.tickTask = context.runTimerAsync(() -> dispatchOnlineTicks(dtSeconds), tickPeriod, tickPeriod);

        long flushPeriod = Math.max(100L, config.flushIntervalSeconds() * 20L);
        this.flushTask = context.runTimerAsync(this::flushDirtyStatesAsync, flushPeriod, flushPeriod);
    }

    private void stopBackgroundTasks() {
        UniversalTask t = this.tickTask;
        if (t != null) {
            t.cancel();
            this.tickTask = null;
        }
        UniversalTask f = this.flushTask;
        if (f != null) {
            f.cancel();
            this.flushTask = null;
        }
    }

    private void dispatchOnlineTicks(double dtSeconds) {
        if (!isEnabled()) {
            return;
        }
        ModuleContext ctx = getContext();
        if (ctx == null) {
            return;
        }
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (!online.isOnline()) {
                continue;
            }
            ctx.runTask(online, () -> {
                if (online.isOnline() && isEnabled()) {
                    tickPlayerOnEntityThread(online, dtSeconds);
                }
            });
        }
    }

    private void flushDirtyStatesAsync() {
        if (!isEnabled() || repository == null) {
            return;
        }
        pruneExpiredPendingRemoteSyncs(clock.millis());
        List<FlightRecord> dirtyRecords = new ArrayList<>();
        for (PlayerFlightState st : states.values()) {
            synchronized (st) {
                if (st.hydrated && !st.transferredOut && st.dirty) {
                    st.dirty = false;
                    dirtyRecords.add(st.toRecord());
                }
            }
        }
        if (!dirtyRecords.isEmpty()) {
            repository.upsertBatchAsync(dirtyRecords);
        }
    }

    // ==================== 玩家生命周期处理 ====================

    void handlePlayerJoin(@NotNull Player player) {
        loadOnlinePlayerState(player);
    }

    private void loadOnlinePlayerState(@NotNull Player player) {
        UUID uuid = player.getUniqueId();
        FlightConfig cfg = this.config;
        FlightConfig.GroupProfile group = cfg.resolveGroup(player);
        boolean infinite = cfg.isInfiniteFor(player, group);
        long now = clock.millis();
        String today = currentLogicalDay(cfg, Instant.ofEpochMilli(now));

        // 仅放入未水合占位态（hydrated=false, updatedAt=0L），绝不覆盖历史 DB 记录
        FlightRecord placeholder = new FlightRecord(
                uuid,
                0.0,
                0.0,
                today,
                false,
                cfg.display().defaultMode(),
                0L,
                0L
        );
        states.put(uuid, new PlayerFlightState(placeholder, group, infinite, false));

        if (repository == null) {
            return;
        }
        repository.findAsync(uuid).whenComplete((optRec, err) -> {
            if (err != null) {
                plugin().getLogger().log(Level.WARNING, "异步加载玩家飞行能量失败: " + uuid, err);
                return;
            }
            ModuleContext ctx = getContext();
            if (ctx == null || !isEnabled()) {
                return;
            }
            ctx.runTask(player, () -> {
                if (!player.isOnline() || !isEnabled()) {
                    return;
                }
                FlightConfig activeCfg = this.config;
                FlightConfig.GroupProfile resolvedGroup = activeCfg.resolveGroup(player);
                boolean isInf = activeCfg.isInfiniteFor(player, resolvedGroup);
                long ts = clock.millis();
                String currentDay = currentLogicalDay(activeCfg, Instant.ofEpochMilli(ts));

                FlightRecord dbOrNew = optRec.orElseGet(() -> new FlightRecord(
                        uuid,
                        resolvedGroup.isInfinite() ? 0.0 : resolvedGroup.dailyCapacity(),
                        0.0,
                        currentDay,
                        false,
                        activeCfg.display().defaultMode(),
                        0L,
                        ts
                ));

                // 合并早于 PlayerJoinEvent 到达的跨服 energy_sync 缓冲包（按 updatedAt 单调取最新）
                FlightRecord effective = dbOrNew;
                boolean mergedPendingNewer = false;
                PendingRemoteSync buffered = consumePendingRemoteSync(uuid, ts);
                if (buffered != null && (optRec.isEmpty() || buffered.record().updatedAt() >= dbOrNew.updatedAt())) {
                    effective = buffered.record();
                    mergedPendingNewer = true;
                }

                final FlightRecord finalRecord = effective;
                PlayerFlightState st = states.compute(uuid, (id, existing) -> {
                    if (existing != null) {
                        synchronized (existing) {
                            if (existing.hydrated && existing.updatedAt >= finalRecord.updatedAt()) {
                                existing.cachedGroup = resolvedGroup;
                                existing.cachedInfinite = isInf;
                                return existing;
                            }
                        }
                    }
                    return new PlayerFlightState(finalRecord, resolvedGroup, isInf, true);
                });

                boolean resetApplied;
                synchronized (st) {
                    resetApplied = checkAndApplyDailyResetLocked(st, resolvedGroup, activeCfg, currentDay, ts);
                }
                boolean shouldPersist = optRec.isEmpty() || resetApplied || mergedPendingNewer;

                reconcileFlightStateOnEntityThread(player, st, activeCfg, false);

                if (shouldPersist) {
                    FlightRecord snap;
                    synchronized (st) {
                        st.dirty = false;
                        snap = st.toRecord();
                    }
                    repository.upsertAsync(snap);
                }
            });
        });
    }

    void handlePlayerQuit(@NotNull Player player) {
        UUID uuid = player.getUniqueId();
        displayManager.hideOnEntityThread(player);
        lastRightClickChargeMillis.remove(uuid);
        PlayerFlightState removed = states.remove(uuid);
        if (removed == null) {
            return;
        }
        FlightRecord snap = null;
        synchronized (removed) {
            // 未水合占位态或已跨服切出的玩家绝不重复落盘或伪造新时间戳覆盖目标服数据
            if (removed.hydrated && !removed.transferredOut && removed.dirty) {
                removed.updatedAt = Math.max(removed.updatedAt + 1L, clock.millis());
                removed.dirty = false;
                snap = removed.toRecord();
            }
        }
        if (snap != null) {
            if (repository != null) {
                repository.upsertAsync(snap);
            }
            broadcastEnergySync(snap);
        }
    }

    private void flushAndSyncPlayerOnTransfer(@NotNull UUID uuid) {
        PlayerFlightState st = states.get(uuid);
        if (st == null) {
            return;
        }
        FlightRecord snap = null;
        synchronized (st) {
            if (!st.hydrated || st.transferredOut) {
                return;
            }
            st.transferredOut = true;
            st.dirty = false;
            st.updatedAt = Math.max(st.updatedAt + 1L, clock.millis());
            snap = st.toRecord();
        }
        if (repository != null) {
            repository.upsertAsync(snap);
        }
        broadcastEnergySync(snap);
    }

    void handlePlayerChangedWorld(@NotNull Player player) {
        ModuleContext ctx = getContext();
        if (ctx == null || !isEnabled()) {
            return;
        }
        // 延迟 1 tick 检查，确保 WorldModule 的 allow-fly: false 先执行且不被本模块覆盖
        ctx.runLater(player, () -> {
            if (!player.isOnline() || !isEnabled()) {
                return;
            }
            PlayerFlightState st = states.get(player.getUniqueId());
            if (st != null && isStateReadyLocked(st)) {
                reconcileFlightStateOnEntityThread(player, st, this.config, true);
            }
        }, 1L);
    }

    void handleGameModeChange(@NotNull Player player) {
        ModuleContext ctx = getContext();
        if (ctx == null || !isEnabled()) {
            return;
        }
        ctx.runLater(player, () -> {
            if (!player.isOnline() || !isEnabled()) {
                return;
            }
            if (!isSurvivalOrAdventureMode(player.getGameMode())) {
                displayManager.hideOnEntityThread(player);
                return;
            }
            PlayerFlightState st = states.get(player.getUniqueId());
            if (st != null && isStateReadyLocked(st)) {
                reconcileFlightStateOnEntityThread(player, st, this.config, false);
            }
        }, 1L);
    }

    private void handlePostRespawn(@NotNull RespawnContext respawnCtx) {
        if (!isEnabled()) {
            return;
        }
        Player player = respawnCtx.getPlayer();
        ModuleContext ctx = getContext();
        if (ctx == null || !player.isOnline()) {
            return;
        }
        ctx.runLater(player, () -> {
            if (!player.isOnline() || !isEnabled()) {
                return;
            }
            PlayerFlightState st = states.get(player.getUniqueId());
            if (st != null && isStateReadyLocked(st)) {
                reconcileFlightStateOnEntityThread(player, st, this.config, false);
            }
        }, 1L);
    }

    private void refreshPlayerProfileOnEntityThread(@NotNull Player player) {
        PlayerFlightState st = states.get(player.getUniqueId());
        if (st == null) {
            loadOnlinePlayerState(player);
            return;
        }
        if (!isStateReadyLocked(st)) {
            return;
        }
        FlightConfig cfg = this.config;
        FlightConfig.GroupProfile group = cfg.resolveGroup(player);
        boolean infinite = cfg.isInfiniteFor(player, group);
        synchronized (st) {
            st.cachedGroup = group;
            st.cachedInfinite = infinite;
        }
        reconcileFlightStateOnEntityThread(player, st, cfg, false);
    }

    /**
     * 在实体线程协调玩家飞行开关、世界禁飞限制、Dominion 免费区与能量条显示。
     */
    private void reconcileFlightStateOnEntityThread(
            @NotNull Player player,
            @NotNull PlayerFlightState st,
            @NotNull FlightConfig cfg,
            boolean notifyIfBlocked
    ) {
        if (!isSurvivalOrAdventureMode(player.getGameMode())) {
            displayManager.hideOnEntityThread(player);
            return;
        }
        String worldName = player.getWorld() != null ? player.getWorld().getName() : "";
        boolean blocked = isFlightBlockedInWorld(player, worldName, cfg);
        FreeZoneInfo freeInfo = evaluateFreeZoneOnEntityThread(player, worldName, cfg);

        boolean flyEnabled;
        boolean managed;
        boolean infinite;
        double total;
        boolean inCombat;
        long now = clock.millis();

        synchronized (st) {
            if (!st.hydrated || st.transferredOut) {
                return;
            }
            st.inFreeZone = freeInfo.free();
            st.freeZoneName = freeInfo.zoneName();
            st.inDominionFree = freeInfo.fromDominion();
            flyEnabled = st.flyEnabled;
            managed = st.managedByModule;
            infinite = st.cachedInfinite;
            total = st.totalEnergy();
            inCombat = st.combatCooldownUntil > now && !hasPermission(player, PERM_BYPASS_COMBAT);
        }

        if (blocked) {
            // 仅关闭由本模块开启或托管的飞行，绝不误伤其他插件（如 WorldModule allow-fly: true）赋予的飞行
            if (flyEnabled || managed) {
                boolean wasAirborne = player.isFlying() || !isPlayerOnGround(player);
                disableFlightOnEntityThread(player, st, cfg, wasAirborne, true);
                if (notifyIfBlocked) {
                    send(player, "world-disabled", worldName);
                }
            }
            return;
        }

        if (flyEnabled) {
            if (inCombat) {
                boolean wasAirborne = player.isFlying() || !isPlayerOnGround(player);
                disableFlightOnEntityThread(player, st, cfg, wasAirborne, true);
                return;
            }
            if (!infinite && !freeInfo.free() && total <= 1e-9) {
                boolean wasAirborne = player.isFlying() || !isPlayerOnGround(player);
                disableFlightOnEntityThread(player, st, cfg, wasAirborne, true);
                return;
            }
            player.setAllowFlight(true);
            synchronized (st) {
                st.managedByModule = true;
            }
            updateDisplayOnEntityThread(player, st, cfg);
        } else {
            displayManager.hideOnEntityThread(player);
        }
    }

    // ==================== 核心实体线程 Tick（消耗 / 恢复 / 领地切换 / 预警 / 防摔） ====================

    /**
     * 执行单名玩家的一次飞行能量 Tick（必须在玩家实体线程调用；供定时任务与单测直接触发）。
     */
    public void tickPlayerOnEntityThread(@NotNull Player player, double dtSeconds) {
        if (!isEnabled() || !player.isOnline() || dtSeconds <= 0.0) {
            return;
        }
        FlightConfig cfg = this.config;
        PlayerFlightState st = states.get(player.getUniqueId());
        if (st == null || !isStateReadyLocked(st)) {
            return;
        }
        long now = clock.millis();
        Instant nowInstant = Instant.ofEpochMilli(now);

        // 1. 刷新权限组与每日逻辑日重置
        FlightConfig.GroupProfile group = cfg.resolveGroup(player);
        boolean infinite = cfg.isInfiniteFor(player, group);
        String today = currentLogicalDay(cfg, nowInstant);

        boolean didReset;
        synchronized (st) {
            if (!st.hydrated || st.transferredOut) {
                return;
            }
            st.cachedGroup = group;
            st.cachedInfinite = infinite;
            didReset = checkAndApplyDailyResetLocked(st, group, cfg, today, now);
        }
        if (didReset) {
            send(player, "daily-reset", FlightEngine.formatDuration(group.dailyCapacity(), group.isInfinite(), cfg.display().infiniteText()));
            persistAndSyncAsync(st);
        }

        // 2. 更新一次性防摔保护的落地宽限倒计时
        updateFallProtectionExpirationOnEntityThread(player, st, cfg, now);

        // 3. 创造/旁观模式不消耗且隐藏能量条
        if (!isSurvivalOrAdventureMode(player.getGameMode())) {
            displayManager.hideOnEntityThread(player);
            return;
        }

        String worldName = player.getWorld() != null ? player.getWorld().getName() : "";

        // 4. 禁飞世界强拦截（同时尊重 WorldModule allow-fly: false）
        if (isFlightBlockedInWorld(player, worldName, cfg)) {
            boolean needDisable;
            synchronized (st) {
                needDisable = st.flyEnabled || st.managedByModule;
            }
            if (needDisable) {
                boolean airborne = player.isFlying() || !isPlayerOnGround(player);
                disableFlightOnEntityThread(player, st, cfg, airborne, true);
                send(player, "world-disabled", worldName);
            }
            return;
        }

        // 5. Dominion 免费区 / 世界 0 倍率检测与进出边界状态迁移
        FreeZoneInfo freeInfo = evaluateFreeZoneOnEntityThread(player, worldName, cfg);
        boolean prevDomFree;
        boolean flyEnabled;
        double currentTotal;
        synchronized (st) {
            prevDomFree = st.inDominionFree;
            st.inFreeZone = freeInfo.free();
            st.freeZoneName = freeInfo.zoneName();
            st.inDominionFree = freeInfo.fromDominion();
            flyEnabled = st.flyEnabled;
            currentTotal = st.totalEnergy();
        }

        if (freeInfo.fromDominion() && !prevDomFree && flyEnabled) {
            send(player, "dominion-enter", freeInfo.zoneName() == null ? "领地" : freeInfo.zoneName());
        } else if (!freeInfo.fromDominion() && prevDomFree) {
            if (flyEnabled && !infinite && !freeInfo.free() && currentTotal <= 1e-9) {
                boolean airborne = player.isFlying() || !isPlayerOnGround(player);
                disableFlightOnEntityThread(player, st, cfg, airborne, true);
                playEffectSound(player, cfg.effects().depletedSound());
                send(player, "dominion-leave-depleted");
                persistAndSyncAsync(st);
                return;
            } else if (flyEnabled) {
                send(player, "dominion-leave");
            }
        }

        // 6. 能量消耗 vs 落地自然恢复
        boolean isFlying = player.isFlying();
        boolean shouldConsume = flyEnabled && (cfg.consumption().consumeWhileHoveringOnly() ? isFlying : player.getAllowFlight());

        if (isFlying) {
            synchronized (st) {
                st.lastFlownMillis = now;
                st.flownSecondAccumulator += dtSeconds;
                long whole = (long) Math.floor(st.flownSecondAccumulator);
                if (whole > 0L) {
                    st.totalFlownSeconds += whole;
                    st.flownSecondAccumulator -= whole;
                    st.dirty = true;
                }
            }
        }

        if (shouldConsume) {
            if (!infinite && !freeInfo.free()) {
                double worldMult = cfg.worlds().multiplierForWorld(worldName);
                double sprintMult = player.isSprinting() ? cfg.consumption().sprintMultiplier() : 1.0;
                double drain = cfg.consumption().basePerSecond() * worldMult * sprintMult * dtSeconds;

                if (drain > 0.0) {
                    double prevTotal;
                    FlightEngine.ConsumeResult res;
                    List<Integer> triggeredWarnings = new ArrayList<>();

                    synchronized (st) {
                        prevTotal = st.totalEnergy();
                        res = FlightEngine.consume(st.dailyEnergy, st.extraEnergy, drain, cfg.consumption().consumeOrder());
                        st.dailyEnergy = res.dailyAfter();
                        st.extraEnergy = res.extraAfter();
                        st.updatedAt = Math.max(st.updatedAt, now);
                        st.dirty = true;

                        for (int threshold : cfg.display().lowWarningThresholds()) {
                            if (prevTotal > threshold && res.totalAfter() <= threshold && st.warnedThresholds.add(threshold)) {
                                triggeredWarnings.add(threshold);
                            }
                        }
                    }

                    for (int threshold : triggeredWarnings) {
                        playEffectSound(player, cfg.effects().lowWarningSound());
                        send(player, "low-energy-warning", threshold);
                    }

                    if (res.depleted()) {
                        boolean airborne = isFlying || !isPlayerOnGround(player);
                        disableFlightOnEntityThread(player, st, cfg, airborne, true);
                        playEffectSound(player, cfg.effects().depletedSound());
                        send(player, "energy-depleted");
                        persistAndSyncAsync(st);
                        return;
                    }
                }
            }
        } else if (cfg.recovery().mode().supportsPassiveRegen() && !infinite && !group.isInfinite()) {
            double regenRate = group.effectiveRegenPerSecond(cfg.recovery().passiveRatePerSecond());
            if (regenRate > 0.0) {
                boolean canGround = !cfg.recovery().passiveRequireOnGround() || isPlayerOnGround(player);
                long delayMs = cfg.recovery().passiveDelayAfterFlightSeconds() * 1000L;
                synchronized (st) {
                    boolean delayElapsed = (now - st.lastFlownMillis) >= delayMs;
                    if (canGround && delayElapsed && st.dailyEnergy < group.dailyCapacity()) {
                        double updated = FlightEngine.applyPassiveRegen(st.dailyEnergy, group.dailyCapacity(), regenRate, dtSeconds);
                        if (updated > st.dailyEnergy + 1e-9) {
                            st.dailyEnergy = updated;
                            st.updatedAt = Math.max(st.updatedAt, now);
                            st.dirty = true;
                            clearSurpassedWarningsLocked(st);
                        }
                    }
                }
            }
        }

        // 7. 维持 allowFlight 与能量条显示
        if (flyEnabled) {
            boolean inCombat;
            synchronized (st) {
                inCombat = st.combatCooldownUntil > now && !hasPermission(player, PERM_BYPASS_COMBAT);
            }
            if (!inCombat && !player.getAllowFlight()) {
                player.setAllowFlight(true);
            }
            updateDisplayOnEntityThread(player, st, cfg);
        } else {
            displayManager.hideOnEntityThread(player);
        }
    }

    // ==================== 飞行事件（起飞 / 战斗打断 / 防摔消费） ====================

    void handleToggleFlightEvent(@NotNull PlayerToggleFlightEvent event) {
        if (!event.isFlying()) {
            Player player = event.getPlayer();
            if (isSurvivalOrAdventureMode(player.getGameMode())) {
                playEffectSound(player, config.effects().landSound());
            }
            return;
        }
        Player player = event.getPlayer();
        if (!isSurvivalOrAdventureMode(player.getGameMode())) {
            return;
        }
        FlightConfig cfg = this.config;
        PlayerFlightState st = states.get(player.getUniqueId());
        if (st == null || !isStateReadyLocked(st)) {
            event.setCancelled(true);
            send(player, "loading-data");
            return;
        }
        long now = clock.millis();

        // 1. 战斗冷却检查
        if (!hasPermission(player, PERM_BYPASS_COMBAT)) {
            long remSec = getCombatCooldownRemainingSeconds(player.getUniqueId());
            if (remSec > 0L) {
                event.setCancelled(true);
                disableFlightOnEntityThread(player, st, cfg, false, false);
                send(player, "combat-cooldown", remSec);
                return;
            }
        }

        // 2. 世界禁飞检查
        String worldName = player.getWorld() != null ? player.getWorld().getName() : "";
        if (isFlightBlockedInWorld(player, worldName, cfg)) {
            event.setCancelled(true);
            disableFlightOnEntityThread(player, st, cfg, false, false);
            send(player, "world-disabled", worldName);
            return;
        }

        // 3. 能量或免费区检查
        FreeZoneInfo freeInfo = evaluateFreeZoneOnEntityThread(player, worldName, cfg);
        FlightConfig.GroupProfile group = cfg.resolveGroup(player);
        boolean infinite = cfg.isInfiniteFor(player, group);
        double total;
        synchronized (st) {
            st.cachedGroup = group;
            st.cachedInfinite = infinite;
            st.inFreeZone = freeInfo.free();
            st.freeZoneName = freeInfo.zoneName();
            st.inDominionFree = freeInfo.fromDominion();
            total = st.totalEnergy();
        }

        if (!infinite && !freeInfo.free() && total <= 1e-9) {
            event.setCancelled(true);
            disableFlightOnEntityThread(player, st, cfg, false, false);
            playEffectSound(player, cfg.effects().depletedSound());
            send(player, "energy-depleted");
            return;
        }

        synchronized (st) {
            st.flyEnabled = true;
            st.managedByModule = true;
            st.lastFlownMillis = now;
            st.fallProtectedUntil = 0L;
            st.fallGroundSince = 0L;
            st.updatedAt = Math.max(st.updatedAt, now);
            st.dirty = true;
        }
        playEffectSound(player, cfg.effects().takeoffSound());
        spawnEffectParticle(player, cfg.effects().takeoffParticle(), 8);
        updateDisplayOnEntityThread(player, st, cfg);
    }

    void handleCombatHitOnEntityThread(@NotNull Player victim, boolean isPvp) {
        if (!isEnabled() || !victim.isOnline() || !isSurvivalOrAdventureMode(victim.getGameMode())) {
            return;
        }
        if (hasPermission(victim, PERM_BYPASS_COMBAT)) {
            return;
        }
        FlightConfig cfg = this.config;
        PlayerFlightState st = states.get(victim.getUniqueId());
        if (st == null || !isStateReadyLocked(st)) {
            return;
        }
        long now = clock.millis();
        long cdSec = cfg.combat().cooldownSeconds();

        boolean wasActive;
        synchronized (st) {
            if (cdSec > 0L) {
                st.combatCooldownUntil = Math.max(st.combatCooldownUntil, now + cdSec * 1000L);
            }
            wasActive = st.flyEnabled || victim.isFlying() || (st.managedByModule && victim.getAllowFlight());
        }

        if (wasActive) {
            boolean airborne = victim.isFlying() || !isPlayerOnGround(victim);
            boolean grantFall = cfg.combat().grantFallProtection() && airborne;
            disableFlightOnEntityThread(victim, st, cfg, grantFall, true);
            playEffectSound(victim, cfg.effects().combatCancelSound());
            send(victim, isPvp ? "combat-cancelled-pvp" : "combat-cancelled-pve", cdSec);
            persistAndSyncAsync(st);
        }
    }

    boolean consumeFallProtectionOnFallDamage(@NotNull Player player) {
        PlayerFlightState st = states.get(player.getUniqueId());
        if (st == null) {
            return false;
        }
        long now = clock.millis();
        synchronized (st) {
            if (st.fallProtectedUntil > now) {
                st.fallProtectedUntil = 0L;
                st.fallGroundSince = 0L;
                return true;
            }
        }
        return false;
    }

    boolean tryAcquireRightClickChargeSlot(@NotNull UUID playerUuid) {
        long now = clock.millis();
        Long prev = lastRightClickChargeMillis.get(playerUuid);
        if (prev != null && (now - prev) < RIGHT_CLICK_CHARGE_COOLDOWN_MS) {
            return false;
        }
        lastRightClickChargeMillis.put(playerUuid, now);
        return true;
    }

    private void activateFallProtectionOnEntityThread(
            @NotNull Player player,
            @NotNull PlayerFlightState st,
            @NotNull FlightConfig cfg
    ) {
        if (!cfg.fallProtection().enabled()) {
            return;
        }
        long now = clock.millis();
        synchronized (st) {
            st.fallProtectedUntil = now + cfg.fallProtection().durationSeconds() * 1000L;
            st.fallGroundSince = 0L;
        }
        int slowSec = cfg.fallProtection().slowFallingSeconds();
        if (slowSec > 0 && player.isOnline()) {
            player.addPotionEffect(new PotionEffect(
                    PotionEffectType.SLOW_FALLING,
                    slowSec * 20,
                    0,
                    true,
                    false,
                    false
            ));
        }
    }

    private void updateFallProtectionExpirationOnEntityThread(
            @NotNull Player player,
            @NotNull PlayerFlightState st,
            @NotNull FlightConfig cfg,
            long now
    ) {
        long graceMs = cfg.fallProtection().groundGraceTicks() * 50L;
        boolean grounded = isPlayerOnGround(player);
        synchronized (st) {
            if (st.fallProtectedUntil <= 0L) {
                return;
            }
            if (now > st.fallProtectedUntil) {
                st.fallProtectedUntil = 0L;
                st.fallGroundSince = 0L;
                return;
            }
            if (grounded) {
                if (st.fallGroundSince == 0L) {
                    st.fallGroundSince = now;
                } else if (now - st.fallGroundSince >= graceMs) {
                    st.fallProtectedUntil = 0L;
                    st.fallGroundSince = 0L;
                }
            } else {
                st.fallGroundSince = 0L;
            }
        }
    }

    private void disableFlightOnEntityThread(
            @NotNull Player player,
            @NotNull PlayerFlightState st,
            @NotNull FlightConfig cfg,
            boolean grantFallProtection,
            boolean markDirty
    ) {
        if (isSurvivalOrAdventureMode(player.getGameMode())) {
            if (player.isFlying()) {
                player.setFlying(false);
            }
            if (player.getAllowFlight()) {
                player.setAllowFlight(false);
            }
        }
        if (grantFallProtection) {
            activateFallProtectionOnEntityThread(player, st, cfg);
        }
        synchronized (st) {
            st.flyEnabled = false;
            st.managedByModule = false;
            if (markDirty) {
                st.updatedAt = Math.max(st.updatedAt, clock.millis());
                st.dirty = true;
            }
        }
        displayManager.hideOnEntityThread(player);
    }

    private void updateDisplayOnEntityThread(
            @NotNull Player player,
            @NotNull PlayerFlightState st,
            @NotNull FlightConfig cfg
    ) {
        if (!isSurvivalOrAdventureMode(player.getGameMode())) {
            displayManager.hideOnEntityThread(player);
            return;
        }
        if (cfg.display().showOnlyWhenFlying() && !player.isFlying()) {
            displayManager.hideOnEntityThread(player);
            return;
        }
        FlightDisplayManager.RenderSnapshot snap = st.toRenderSnapshot(cfg);
        displayManager.renderOnEntityThread(player, snap, cfg.display());
    }

    // ==================== 命令处理器 ====================

    private void handleToggleCommand(@NotNull CommandSender sender, @Nullable String targetName) {
        if (targetName == null || targetName.isBlank()) {
            Player player = requirePlayer(sender);
            if (player == null) {
                return;
            }
            toggleLocalPlayer(sender, player, null, null);
            return;
        }
        if (!requirePermission(sender, PERM_OTHERS)) {
            return;
        }
        Player localTarget = Bukkit.getPlayerExact(targetName);
        if (localTarget != null && localTarget.isOnline()) {
            toggleLocalPlayer(sender, localTarget, null, null);
            return;
        }
        Optional<NetworkPlayer> remote = networkPlayers().findPlayer(targetName);
        if (remote.isPresent() && crossServer().isEnabled() && !remote.get().server().equalsIgnoreCase(serverId())) {
            NetworkPlayer np = remote.get();
            publishCrossServerTo(np.server(), ACTION_FORCE_TOGGLE, b -> b
                    .put("targetUuid", np.uuid())
                    .put("actorName", sender.getName()));
            send(sender, "toggle-other-remote", np.name(), np.server());
            return;
        }
        sendCore(sender, "common.player-offline", targetName);
    }

    private void toggleLocalPlayer(
            @NotNull CommandSender sender,
            @NotNull Player target,
            @Nullable Boolean desiredState,
            @Nullable String overrideActorName
    ) {
        ModuleContext ctx = getContext();
        if (ctx == null) {
            return;
        }
        boolean self = overrideActorName == null && sender.equals(target);
        String actorDisplay = overrideActorName != null ? overrideActorName : sender.getName();
        ctx.runTask(target, () -> {
            if (!target.isOnline() || !isEnabled()) {
                return;
            }
            FlightConfig cfg = this.config;
            PlayerFlightState st = states.get(target.getUniqueId());
            if (st == null || !isStateReadyLocked(st)) {
                send(sender, "loading-data");
                return;
            }
            FlightConfig.GroupProfile group = cfg.resolveGroup(target);
            boolean infinite = cfg.isInfiniteFor(target, group);
            String worldName = target.getWorld() != null ? target.getWorld().getName() : "";
            FreeZoneInfo freeInfo = evaluateFreeZoneOnEntityThread(target, worldName, cfg);
            long now = clock.millis();

            boolean currentlyEnabled;
            double total;
            synchronized (st) {
                st.cachedGroup = group;
                st.cachedInfinite = infinite;
                st.inFreeZone = freeInfo.free();
                st.freeZoneName = freeInfo.zoneName();
                st.inDominionFree = freeInfo.fromDominion();
                currentlyEnabled = st.flyEnabled;
                total = st.totalEnergy();
            }

            boolean targetState = desiredState != null ? desiredState : !currentlyEnabled;
            if (targetState) {
                if (!isSurvivalOrAdventureMode(target.getGameMode())) {
                    send(sender, "gamemode-not-applicable");
                    return;
                }
                if (isFlightBlockedInWorld(target, worldName, cfg)) {
                    send(sender, self ? "world-disabled" : "world-disabled-other", worldName, target.getName());
                    return;
                }
                if (self && !hasPermission(target, PERM_BYPASS_COMBAT)) {
                    long cdRem = getCombatCooldownRemainingSeconds(target.getUniqueId());
                    if (cdRem > 0L) {
                        send(target, "combat-cooldown", cdRem);
                        return;
                    }
                }
                if (!infinite && !freeInfo.free() && total <= 1e-9) {
                    send(sender, self ? "no-energy-to-enable" : "no-energy-other", target.getName());
                    return;
                }
                synchronized (st) {
                    st.flyEnabled = true;
                    st.managedByModule = true;
                    st.fallProtectedUntil = 0L;
                    st.fallGroundSince = 0L;
                    st.updatedAt = Math.max(st.updatedAt, now);
                    st.dirty = true;
                }
                target.setAllowFlight(true);
                updateDisplayOnEntityThread(target, st, cfg);
                playEffectSound(target, cfg.effects().takeoffSound());
                spawnEffectParticle(target, cfg.effects().takeoffParticle(), 8);

                if (self) {
                    String formatted = FlightEngine.formatDuration(total, infinite, cfg.display().infiniteText());
                    if (freeInfo.free() && !infinite) {
                        send(target, "toggle-on-free", freeInfo.zoneName() == null ? "免费区" : freeInfo.zoneName());
                    } else {
                        send(target, "toggle-on", formatted);
                    }
                } else {
                    if (overrideActorName == null) {
                        send(sender, "toggle-other", target.getName(), component(sender, "state-on"));
                    }
                    send(target, "toggle-by-other", actorDisplay, component(target, "state-on"));
                }
            } else {
                boolean airborne = target.isFlying() || !isPlayerOnGround(target);
                disableFlightOnEntityThread(target, st, cfg, airborne, true);
                playEffectSound(target, cfg.effects().landSound());
                if (self) {
                    send(target, "toggle-off");
                } else {
                    if (overrideActorName == null) {
                        send(sender, "toggle-other", target.getName(), component(sender, "state-off"));
                    }
                    send(target, "toggle-by-other", actorDisplay, component(target, "state-off"));
                }
            }
            persistAndSyncAsync(st);
        });
    }

    private void handleStatusCommand(@NotNull CommandSender sender, @Nullable String targetName) {
        if (targetName == null || targetName.isBlank()) {
            Player player = requirePlayer(sender);
            if (player == null) {
                return;
            }
            sendOnlinePlayerStatus(sender, player);
            return;
        }
        if (!requirePermission(sender, PERM_OTHERS)) {
            return;
        }
        Player local = Bukkit.getPlayerExact(targetName);
        if (local != null && local.isOnline()) {
            sendOnlinePlayerStatus(sender, local);
            return;
        }
        resolveTargetIdentityAsync(targetName).thenCompose(optId -> {
            if (optId.isEmpty()) {
                sendCore(sender, "common.player-not-found", targetName);
                return CompletableFuture.completedFuture(null);
            }
            TargetIdentity id = optId.get();
            return repository.findAsync(id.uuid()).thenAccept(optRec -> {
                FlightConfig cfg = this.config;
                FlightRecord rec = optRec.orElseGet(() -> new FlightRecord(
                        id.uuid(),
                        cfg.defaultGroup().isInfinite() ? 0.0 : cfg.defaultGroup().dailyCapacity(),
                        0.0,
                        currentLogicalDay(cfg, clock.instant()),
                        false,
                        cfg.display().defaultMode(),
                        0L,
                        clock.millis()
                ));
                renderStatusToSender(sender, id.name(), rec, cfg.defaultGroup(), cfg.defaultGroup().isInfinite(), false, null);
            });
        });
    }

    private void sendOnlinePlayerStatus(@NotNull CommandSender sender, @NotNull Player target) {
        ModuleContext ctx = getContext();
        if (ctx == null) {
            return;
        }
        ctx.runTask(target, () -> {
            if (!target.isOnline() || !isEnabled()) {
                return;
            }
            PlayerFlightState st = states.get(target.getUniqueId());
            if (st == null || !isStateReadyLocked(st)) {
                send(sender, "loading-data");
                return;
            }
            FlightConfig cfg = this.config;
            FlightConfig.GroupProfile group = cfg.resolveGroup(target);
            boolean inf = cfg.isInfiniteFor(target, group);
            String worldName = target.getWorld() != null ? target.getWorld().getName() : "";
            FreeZoneInfo freeInfo = evaluateFreeZoneOnEntityThread(target, worldName, cfg);
            StatusViewSnapshot snap;
            synchronized (st) {
                st.cachedGroup = group;
                st.cachedInfinite = inf;
                st.inFreeZone = freeInfo.free();
                st.freeZoneName = freeInfo.zoneName();
                st.inDominionFree = freeInfo.fromDominion();
                snap = st.toStatusSnapshot();
            }
            renderStatusToSender(sender, target.getName(), snap.record(), snap.group(), snap.infinite(), snap.freeZone(), snap.freeZoneName());
        });
    }

    private void renderStatusToSender(
            @NotNull CommandSender sender,
            @NotNull String targetName,
            @NotNull FlightRecord rec,
            @NotNull FlightConfig.GroupProfile group,
            boolean infinite,
            boolean freeZone,
            @Nullable String freeZoneName
    ) {
        FlightConfig cfg = this.config;
        String infText = cfg.display().infiniteText();
        String totalFmt = FlightEngine.formatDuration(rec.totalEnergy(), infinite, infText);
        String dailyStr = infinite ? infText : String.valueOf(FlightEngine.toWholeEnergy(rec.dailyEnergy()));
        String maxStr = infinite ? infText : String.valueOf(FlightEngine.toWholeEnergy(group.dailyCapacity()));
        String extraStr = String.valueOf(FlightEngine.toWholeEnergy(rec.extraEnergy()));
        String extraCapStr = group.isExtraUnlimited() ? infText : String.valueOf(FlightEngine.toWholeEnergy(group.maxExtraCapacity()));
        String stateText = infinite ? "无限" : (freeZone ? "免费领地(" + (freeZoneName == null ? "领地" : freeZoneName) + ")" : (rec.flyEnabled() ? "开启" : "关闭"));

        FlightConfig.DisplayMode effectiveBarMode = cfg.features().barToggle()
                ? rec.barMode()
                : cfg.display().defaultMode();

        sendPlain(sender, "status-header", targetName);
        sendPlain(sender, "status-group", group.id(), stateText, effectiveBarMode.cliName());
        sendPlain(sender, "status-energy", totalFmt, dailyStr, maxStr, extraStr, extraCapStr);
        sendPlain(sender, "status-flown", FlightEngine.formatDuration(rec.totalFlownSeconds(), false, infText));
    }

    private void handleBarCommand(@NotNull CommandSender sender, @Nullable String rawMode) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        ModuleContext ctx = getContext();
        if (ctx == null) {
            return;
        }
        ctx.runTask(player, () -> {
            if (!player.isOnline() || !isEnabled()) {
                return;
            }
            FlightConfig cfg = this.config;
            if (!cfg.features().barToggle()) {
                return;
            }
            PlayerFlightState st = states.get(player.getUniqueId());
            if (st == null || !isStateReadyLocked(st)) {
                send(player, "loading-data");
                return;
            }
            FlightConfig.DisplayMode nextMode;
            boolean currentlyFlying;
            synchronized (st) {
                if (rawMode == null || rawMode.isBlank()) {
                    nextMode = st.barMode.next();
                } else {
                    nextMode = FlightConfig.DisplayMode.parseStrict(rawMode);
                    if (nextMode == null) {
                        send(player, "bar-invalid");
                        return;
                    }
                }
                st.barMode = nextMode;
                st.updatedAt = Math.max(st.updatedAt, clock.millis());
                st.dirty = true;
                currentlyFlying = st.flyEnabled;
            }
            if (currentlyFlying) {
                updateDisplayOnEntityThread(player, st, cfg);
            } else {
                displayManager.hideOnEntityThread(player);
            }
            send(player, "bar-changed", nextMode.cliName());
            persistAndSyncAsync(st);
        });
    }

    private void handleChargeCommand(@NotNull CommandSender sender, boolean consumeAll) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        if (!requirePermission(player, PERM_CHARGE)) {
            return;
        }
        ModuleContext ctx = getContext();
        if (ctx == null) {
            return;
        }
        ctx.runTask(player, () -> {
            if (player.isOnline() && isEnabled()) {
                chargeFromMainHandOnEntityThread(player, consumeAll);
            }
        });
    }

    boolean canUseItemCharge(@NotNull Player player) {
        return hasPermission(player, PERM_CHARGE);
    }

    /**
     * 按配置规则识别物品（优先 CraftEngine 自定义 ID，其次 Material+CMD，其次纯 Material；
     * CraftEngine 自定义物品与携带未注册 CustomModelData 的第三方物品绝不回退匹配纯原版材质规则，杜绝误烧神器）。
     */
    @Nullable
    public FlightConfig.ChargeItemRule matchChargeItem(@Nullable ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return null;
        }
        List<FlightConfig.ChargeItemRule> rules = config.itemCharge().items();
        if (rules.isEmpty()) {
            return null;
        }
        String ceId = craftEngineHook.getCustomItemId(stack);
        if (ceId != null) {
            for (FlightConfig.ChargeItemRule rule : rules) {
                if (rule.craftEngineId() != null && rule.craftEngineId().equalsIgnoreCase(ceId)) {
                    return rule;
                }
            }
            return null;
        }

        ItemMeta meta = stack.getItemMeta();
        Integer itemCmd = (meta != null && meta.hasCustomModelData()) ? meta.getCustomModelData() : null;
        for (FlightConfig.ChargeItemRule rule : rules) {
            if (rule.craftEngineId() != null) {
                continue;
            }
            if (rule.material() == null || rule.material() != stack.getType()) {
                continue;
            }
            if (rule.customModelData() != null) {
                if (Objects.equals(rule.customModelData(), itemCmd)) {
                    return rule;
                }
            } else if (itemCmd == null) {
                // 纯原版材质规则严禁匹配带 CustomModelData 的第三方插件自定义道具
                return rule;
            }
        }
        return null;
    }

    void chargeFromMainHandOnEntityThread(@NotNull Player player, boolean consumeAll) {
        FlightConfig cfg = this.config;
        if (!cfg.features().itemCharge()) {
            return;
        }
        if (!isSurvivalOrAdventureMode(player.getGameMode())) {
            send(player, "charge-creative-denied");
            return;
        }
        if (hasExternalContainerOpen(player)) {
            send(player, "charge-inventory-open");
            return;
        }
        PlayerFlightState st = states.get(player.getUniqueId());
        if (st == null || !isStateReadyLocked(st)) {
            send(player, "loading-data");
            return;
        }

        PlayerInventory inv = player.getInventory();
        ItemStack hand = inv.getItemInMainHand();
        if (hand.getType().isAir()) {
            send(player, "charge-empty");
            return;
        }
        FlightConfig.ChargeItemRule rule = matchChargeItem(hand);
        if (rule == null) {
            send(player, "charge-not-supported");
            return;
        }

        FlightConfig.GroupProfile group = cfg.resolveGroup(player);
        long now = clock.millis();

        FlightEngine.ItemChargePlan plan;
        double currentExtra;
        synchronized (st) {
            st.cachedGroup = group;
            currentExtra = st.extraEnergy;
            plan = FlightEngine.planItemCharge(
                    hand.getAmount(),
                    rule.energy(),
                    currentExtra,
                    group.maxExtraCapacity(),
                    consumeAll
            );
        }

        if (plan.alreadyFull()) {
            send(player, "extra-capacity-full", FlightEngine.toWholeEnergy(group.maxExtraCapacity()));
            return;
        }
        if (plan.insufficientRoomForOne()) {
            double room = Math.max(0.0, group.maxExtraCapacity() - currentExtra);
            send(player, "charge-insufficient-room", FlightEngine.toWholeEnergy(room), FlightEngine.toWholeEnergy(rule.energy()));
            return;
        }
        if (!plan.canProceed()) {
            send(player, "charge-not-supported");
            return;
        }

        // 原子实体线程扣除精确数量
        int newAmount = hand.getAmount() - plan.itemsToConsume();
        if (newAmount <= 0) {
            inv.setItemInMainHand(null);
        } else {
            hand.setAmount(newAmount);
            inv.setItemInMainHand(hand);
        }

        double newExtra;
        double newTotal;
        boolean flyOn;
        boolean inf;
        synchronized (st) {
            st.extraEnergy = clampExtra(st.extraEnergy + plan.energyToAdd(), group.maxExtraCapacity());
            st.updatedAt = Math.max(st.updatedAt, now);
            st.dirty = true;
            clearSurpassedWarningsLocked(st);
            newExtra = st.extraEnergy;
            newTotal = st.totalEnergy();
            flyOn = st.flyEnabled;
            inf = st.cachedInfinite;
        }

        playEffectSound(player, cfg.effects().chargeSound());
        spawnEffectParticle(player, cfg.effects().chargeParticle(), 12);
        if (flyOn) {
            updateDisplayOnEntityThread(player, st, cfg);
        }

        Component itemDisplay = ComponentFormatter.format(rule.displayName());
        send(player, "charge-success",
                plan.itemsToConsume(),
                itemDisplay,
                FlightEngine.toWholeEnergy(plan.energyToAdd()),
                FlightEngine.toWholeEnergy(newExtra),
                FlightEngine.formatDuration(newTotal, inf, cfg.display().infiniteText()));
        persistAndSyncAsync(st);
    }

    private void handleBuyCommand(@NotNull CommandSender sender, int amount) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        if (!requirePermission(player, PERM_BUY)) {
            return;
        }
        ModuleContext ctx = getContext();
        if (ctx == null) {
            return;
        }
        ctx.runTask(player, () -> {
            if (!player.isOnline() || !isEnabled()) {
                return;
            }
            FlightConfig cfg = this.config;
            if (!cfg.features().vaultBuy()) {
                return;
            }
            if (!vaultHook.isAvailable()) {
                send(player, "vault-unavailable");
                return;
            }
            FlightConfig.VaultBuySettings buyCfg = cfg.vaultBuy();
            if (amount < buyCfg.minAmount() || amount > buyCfg.maxAmount()) {
                send(player, "buy-invalid-range", buyCfg.minAmount(), buyCfg.maxAmount());
                return;
            }
            PlayerFlightState st = states.get(player.getUniqueId());
            if (st == null || !isStateReadyLocked(st)) {
                send(player, "loading-data");
                return;
            }

            FlightConfig.GroupProfile group = cfg.resolveGroup(player);
            double currentExtra;
            synchronized (st) {
                st.cachedGroup = group;
                currentExtra = st.extraEnergy;
            }
            if (!group.isExtraUnlimited()) {
                double room = Math.max(0.0, group.maxExtraCapacity() - currentExtra);
                if (room < 1.0 - 1e-9) {
                    send(player, "extra-capacity-full", FlightEngine.toWholeEnergy(group.maxExtraCapacity()));
                    return;
                }
                if (amount > room + 1e-9) {
                    send(player, "buy-exceeds-capacity", FlightEngine.toWholeEnergy(room));
                    return;
                }
            }

            BigDecimal costBd = BigDecimal.valueOf(buyCfg.pricePerEnergy())
                    .multiply(BigDecimal.valueOf(amount))
                    .setScale(2, RoundingMode.HALF_UP);
            double totalCost = costBd.doubleValue();
            if (!Double.isFinite(totalCost) || totalCost <= 0.0) {
                send(player, "buy-failed", "Invalid price calculation");
                return;
            }

            String formattedCost = vaultHook.format(totalCost, resolveBuyCurrencyLabel());
            if (!vaultHook.has(player, totalCost)) {
                send(player, "buy-insufficient-funds", formattedCost);
                return;
            }

            // 严格原子校验 EconomyResponse.transactionSuccess()，绝不白给能量或白扣钱
            VaultEconomyHook.WithdrawResult withdraw = vaultHook.withdraw(player, totalCost);
            if (!withdraw.success()) {
                send(player, "buy-failed", withdraw.errorMessage());
                return;
            }

            long now = clock.millis();
            double newExtra;
            double newTotal;
            boolean flyOn;
            boolean inf;
            synchronized (st) {
                st.extraEnergy = clampExtra(st.extraEnergy + amount, group.maxExtraCapacity());
                st.updatedAt = Math.max(st.updatedAt, now);
                st.dirty = true;
                clearSurpassedWarningsLocked(st);
                newExtra = st.extraEnergy;
                newTotal = st.totalEnergy();
                flyOn = st.flyEnabled;
                inf = st.cachedInfinite;
            }

            playEffectSound(player, cfg.effects().buySound());
            if (flyOn) {
                updateDisplayOnEntityThread(player, st, cfg);
            }
            send(player, "buy-success",
                    amount,
                    formattedCost,
                    FlightEngine.toWholeEnergy(newExtra),
                    FlightEngine.formatDuration(newTotal, inf, cfg.display().infiniteText()));
            persistAndSyncAsync(st);
        });
    }

    private void handleAdminEnergyCommand(
            @NotNull CommandSender sender,
            @NotNull AdminOp op,
            @NotNull String targetName,
            @NotNull String rawAmount,
            @Nullable String rawPool
    ) {
        if (!requirePermission(sender, PERM_ADMIN)) {
            return;
        }
        Optional<Double> parsedAmt = parsePositiveOrZeroAmount(rawAmount, op == AdminOp.SET);
        if (parsedAmt.isEmpty()) {
            sendCore(sender, "common.invalid-number", rawAmount);
            return;
        }
        double amount = parsedAmt.get();
        PoolTarget pool = parsePoolTarget(rawPool);
        if (pool == null) {
            send(sender, "admin-invalid-pool");
            return;
        }

        // 1. 本地在线玩家：直接切至实体线程按真实组执行
        Player local = Bukkit.getPlayerExact(targetName);
        if (local != null && local.isOnline()) {
            executeLocalAdminModify(sender, local, op, pool, amount, null);
            return;
        }

        // 2. 跨服远端在线玩家：定向转发至目标服实体线程按真实权限组执行，避免误用 defaultGroup 或回滚实时消耗
        Optional<NetworkPlayer> remote = networkPlayers().findPlayer(targetName);
        if (remote.isPresent() && crossServer().isEnabled() && !remote.get().server().equalsIgnoreCase(serverId())) {
            NetworkPlayer np = remote.get();
            publishCrossServerTo(np.server(), ACTION_ADMIN_MODIFY, b -> b
                    .put("targetUuid", np.uuid())
                    .put("op", op.name())
                    .put("pool", pool.name())
                    .put("amount", amount)
                    .put("actorName", sender.getName()));
            send(sender, "admin-remote-sent", np.name(), np.server());
            return;
        }

        // 3. 真正离线玩家：异步查库修改、落盘并广播
        resolveTargetIdentityAsync(targetName).thenCompose(optId -> {
            if (optId.isEmpty()) {
                sendCore(sender, "common.player-not-found", targetName);
                return CompletableFuture.completedFuture(null);
            }
            TargetIdentity id = optId.get();
            return repository.findAsync(id.uuid()).thenCompose(optRec -> {
                FlightConfig cfg = this.config;
                long now = clock.millis();
                FlightRecord base = optRec.orElseGet(() -> new FlightRecord(
                        id.uuid(),
                        cfg.defaultGroup().isInfinite() ? 0.0 : cfg.defaultGroup().dailyCapacity(),
                        0.0,
                        currentLogicalDay(cfg, Instant.ofEpochMilli(now)),
                        false,
                        cfg.display().defaultMode(),
                        0L,
                        now
                ));
                PlayerFlightState tmp = new PlayerFlightState(base, cfg.defaultGroup(), cfg.defaultGroup().isInfinite(), true);
                double resultVal = applyAdminOpLocked(tmp, cfg.defaultGroup(), op, pool, amount, now);
                FlightRecord updated = tmp.toRecord();
                return repository.upsertAsync(updated).thenRun(() -> {
                    broadcastEnergySync(updated);
                    notifyAdminOpSuccess(sender, null, id.name(), op, pool, amount, resultVal, null);
                });
            });
        });
    }

    private void handleAdminResetCommand(@NotNull CommandSender sender, @NotNull String targetName) {
        if (!requirePermission(sender, PERM_ADMIN)) {
            return;
        }
        Player local = Bukkit.getPlayerExact(targetName);
        if (local != null && local.isOnline()) {
            executeLocalAdminModify(sender, local, AdminOp.RESET, PoolTarget.DAILY, 0.0, null);
            return;
        }

        Optional<NetworkPlayer> remote = networkPlayers().findPlayer(targetName);
        if (remote.isPresent() && crossServer().isEnabled() && !remote.get().server().equalsIgnoreCase(serverId())) {
            NetworkPlayer np = remote.get();
            publishCrossServerTo(np.server(), ACTION_ADMIN_MODIFY, b -> b
                    .put("targetUuid", np.uuid())
                    .put("op", AdminOp.RESET.name())
                    .put("pool", PoolTarget.DAILY.name())
                    .put("amount", 0.0)
                    .put("actorName", sender.getName()));
            send(sender, "admin-remote-sent", np.name(), np.server());
            return;
        }

        resolveTargetIdentityAsync(targetName).thenCompose(optId -> {
            if (optId.isEmpty()) {
                sendCore(sender, "common.player-not-found", targetName);
                return CompletableFuture.completedFuture(null);
            }
            TargetIdentity id = optId.get();
            return repository.findAsync(id.uuid()).thenCompose(optRec -> {
                FlightConfig cfg = this.config;
                long now = clock.millis();
                String today = currentLogicalDay(cfg, Instant.ofEpochMilli(now));
                double targetDaily = cfg.defaultGroup().isInfinite() ? 0.0 : cfg.defaultGroup().dailyCapacity();
                FlightRecord base = optRec.orElseGet(() -> new FlightRecord(
                        id.uuid(), targetDaily, 0.0, today, false, cfg.display().defaultMode(), 0L, now
                ));
                long nextTs = Math.max(base.updatedAt() + 1L, now);
                FlightRecord updated = new FlightRecord(
                        id.uuid(),
                        targetDaily,
                        base.extraEnergy(),
                        today,
                        base.flyEnabled(),
                        base.barMode(),
                        base.totalFlownSeconds(),
                        nextTs
                );
                return repository.upsertAsync(updated).thenRun(() -> {
                    broadcastEnergySync(updated);
                    send(sender, "admin-reset-success", id.name(), FlightEngine.toWholeEnergy(targetDaily));
                });
            });
        });
    }

    private void executeLocalAdminModify(
            @Nullable CommandSender sender,
            @NotNull Player local,
            @NotNull AdminOp op,
            @NotNull PoolTarget pool,
            double amount,
            @Nullable String remoteActorName
    ) {
        ModuleContext ctx = getContext();
        if (ctx == null) {
            return;
        }
        ctx.runTask(local, () -> {
            if (!local.isOnline() || !isEnabled()) {
                return;
            }
            FlightConfig cfg = this.config;
            PlayerFlightState st = states.get(local.getUniqueId());
            if (st == null || !isStateReadyLocked(st)) {
                if (sender != null) {
                    send(sender, "loading-data");
                }
                return;
            }
            FlightConfig.GroupProfile group = cfg.resolveGroup(local);
            boolean inf = cfg.isInfiniteFor(local, group);
            long now = clock.millis();
            double resultVal;
            boolean flyOn;
            boolean freeZone;
            double totalAfter;

            synchronized (st) {
                st.cachedGroup = group;
                st.cachedInfinite = inf;
                if (op == AdminOp.RESET) {
                    String today = currentLogicalDay(cfg, Instant.ofEpochMilli(now));
                    double targetDaily = group.isInfinite() ? 0.0 : group.dailyCapacity();
                    st.dailyEnergy = targetDaily;
                    st.lastResetDay = today;
                    st.updatedAt = Math.max(st.updatedAt + 1L, now);
                    st.dirty = true;
                    clearSurpassedWarningsLocked(st);
                    resultVal = targetDaily;
                } else {
                    resultVal = applyAdminOpLocked(st, group, op, pool, amount, now);
                }
                flyOn = st.flyEnabled;
                freeZone = st.inFreeZone;
                totalAfter = st.totalEnergy();
            }

            if (flyOn) {
                if (!inf && !freeZone && totalAfter <= 1e-9) {
                    boolean airborne = local.isFlying() || !isPlayerOnGround(local);
                    disableFlightOnEntityThread(local, st, cfg, airborne, true);
                } else {
                    updateDisplayOnEntityThread(local, st, cfg);
                }
            }
            persistAndSyncAsync(st);

            if (op == AdminOp.RESET) {
                if (sender != null) {
                    send(sender, "admin-reset-success", local.getName(), FlightEngine.toWholeEnergy(resultVal));
                }
                if (sender == null || !sender.equals(local)) {
                    send(local, "daily-reset", FlightEngine.formatDuration(resultVal, group.isInfinite(), cfg.display().infiniteText()));
                }
            } else {
                notifyAdminOpSuccess(sender, local, local.getName(), op, pool, amount, resultVal, remoteActorName);
            }
        });
    }

    private void handleHelpCommand(@NotNull CommandSender sender, @NotNull CommandContext ctx) {
        sendPlain(sender, "help-header");
        sendPlain(sender, "help-line", "/flight [toggle]", "开启或关闭飞行能量模式");
        sendPlain(sender, "help-line", "/flight status [玩家]", "查看当前飞行能量、权限组与累计飞行时长");
        if (config.features().barToggle()) {
            sendPlain(sender, "help-line", "/flight bar [bossbar|actionbar|none]", "切换能量条展示模式");
        }
        if (config.features().itemCharge()) {
            sendPlain(sender, "help-line", "/flight charge [all]", "消耗主手充能道具补充额外飞行能量");
        }
        if (config.features().vaultBuy()) {
            sendPlain(sender, "help-line", "/flight buy <数量>", "使用" + resolveBuyCurrencyLabel() + "购买额外飞行能量");
        }
        if (hasPermission(sender, PERM_ADMIN)) {
            sendPlain(sender, "help-line", "/flight give|take|set <玩家> <数量> [extra|daily]", "管理修改玩家飞行能量");
            sendPlain(sender, "help-line", "/flight reset <玩家>", "重置玩家每日基础飞行额度");
        }
    }

    @NotNull
    private String resolveBuyCurrencyLabel() {
        FlightConfig cfg = this.config;
        if (cfg != null) {
            String configured = cfg.vaultBuy().currencySymbol();
            if (!configured.isBlank()) {
                return configured;
            }
        }
        String vaultName = vaultHook.currencyName();
        return (vaultName != null && !vaultName.isBlank()) ? vaultName : "像素币";
    }

    // ==================== 跨服同步处理（mod:flight） ====================

    private void broadcastEnergySync(@NotNull FlightRecord rec) {
        if (!crossServer().isEnabled()) {
            return;
        }
        publishCrossServer(ACTION_ENERGY_SYNC, b -> b
                .put("uuid", rec.playerUuid())
                .put("dailyEnergy", rec.dailyEnergy())
                .put("extraEnergy", rec.extraEnergy())
                .put("lastResetDay", rec.lastResetDay())
                .put("flyEnabled", rec.flyEnabled())
                .put("barMode", rec.barMode().name())
                .put("totalFlownSeconds", rec.totalFlownSeconds())
                .put("updatedAt", rec.updatedAt()));
    }

    private void handleRemoteEnergySync(@NotNull CrossServerMessage msg) {
        UUID uuid = msg.getUuid("uuid");
        if (uuid == null) {
            return;
        }
        double daily = sanitizeEnergy(msg.getDouble("dailyEnergy", 0.0));
        double extra = sanitizeEnergy(msg.getDouble("extraEnergy", 0.0));
        String resetDay = msg.getString("lastResetDay", currentLogicalDay(this.config, clock.instant()));
        boolean flyEnabled = msg.getBoolean("flyEnabled", false);
        FlightConfig.DisplayMode barMode = FlightConfig.DisplayMode.parse(msg.getString("barMode"), config.display().defaultMode());
        long totalFlown = Math.max(0L, msg.getLong("totalFlownSeconds", 0L));
        long now = clock.millis();
        long incomingUpdatedAt = msg.getLong("updatedAt", now);

        FlightRecord incoming = new FlightRecord(uuid, daily, extra, resetDay, flyEnabled, barMode, totalFlown, incomingUpdatedAt);

        PlayerFlightState st = states.get(uuid);
        if (st == null) {
            bufferPendingRemoteSync(incoming, now);
            return;
        }
        boolean shouldBuffer = false;
        synchronized (st) {
            if (!st.hydrated) {
                shouldBuffer = true;
            } else {
                if (st.transferredOut || incomingUpdatedAt < st.updatedAt) {
                    return;
                }
                st.dailyEnergy = daily;
                st.extraEnergy = extra;
                st.lastResetDay = resetDay;
                st.flyEnabled = flyEnabled;
                st.barMode = barMode;
                st.totalFlownSeconds = Math.max(st.totalFlownSeconds, totalFlown);
                st.updatedAt = incomingUpdatedAt;
                st.dirty = false;
                clearSurpassedWarningsLocked(st);
            }
        }
        if (shouldBuffer) {
            bufferPendingRemoteSync(incoming, now);
            return;
        }

        Player local = Bukkit.getPlayer(uuid);
        ModuleContext ctx = getContext();
        if (local != null && local.isOnline() && ctx != null && isEnabled()) {
            ctx.runTask(local, () -> {
                if (local.isOnline() && isEnabled()) {
                    reconcileFlightStateOnEntityThread(local, st, this.config, false);
                }
            });
        }
    }

    private void handleRemoteForceToggle(@NotNull CrossServerMessage msg) {
        UUID targetUuid = msg.getUuid("targetUuid");
        if (targetUuid == null) {
            return;
        }
        Player local = Bukkit.getPlayer(targetUuid);
        if (local == null || !local.isOnline()) {
            return;
        }
        String actor = msg.getString("actorName", "Admin");
        Boolean desired = msg.has("desiredState") ? msg.getBoolean("desiredState", false) : null;
        ModuleContext ctx = getContext();
        if (ctx == null || !isEnabled()) {
            return;
        }
        ctx.runTask(local, () -> {
            if (!local.isOnline() || !isEnabled()) {
                return;
            }
            PlayerFlightState st = states.get(local.getUniqueId());
            if (st == null || !isStateReadyLocked(st)) {
                return;
            }
            boolean current;
            synchronized (st) {
                current = st.flyEnabled;
            }
            boolean next = desired != null ? desired : !current;
            toggleLocalPlayer(Bukkit.getConsoleSender(), local, next, actor);
        });
    }

    private void handleRemoteAdminModify(@NotNull CrossServerMessage msg) {
        UUID targetUuid = msg.getUuid("targetUuid");
        String rawOp = msg.getString("op");
        if (targetUuid == null || rawOp == null) {
            return;
        }
        AdminOp op;
        try {
            op = AdminOp.valueOf(rawOp.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ex) {
            return;
        }
        PoolTarget pool = parsePoolTarget(msg.getString("pool"));
        if (pool == null) {
            pool = PoolTarget.EXTRA;
        }
        double amount = sanitizeEnergy(msg.getDouble("amount", 0.0));
        String actor = msg.getString("actorName", "Admin");

        Player local = Bukkit.getPlayer(targetUuid);
        if (local == null || !local.isOnline()) {
            return;
        }
        executeLocalAdminModify(null, local, op, pool, amount, actor);
    }

    private void bufferPendingRemoteSync(@NotNull FlightRecord rec, long nowMillis) {
        pendingRemoteSyncs.compute(rec.playerUuid(), (id, existing) -> {
            if (existing != null
                    && (nowMillis - existing.receivedAtMillis()) <= PENDING_REMOTE_SYNC_TTL_MS
                    && existing.record().updatedAt() > rec.updatedAt()) {
                return existing;
            }
            return new PendingRemoteSync(rec, nowMillis);
        });
    }

    @Nullable
    private PendingRemoteSync consumePendingRemoteSync(@NotNull UUID uuid, long nowMillis) {
        PendingRemoteSync entry = pendingRemoteSyncs.remove(uuid);
        if (entry == null) {
            return null;
        }
        if ((nowMillis - entry.receivedAtMillis()) > PENDING_REMOTE_SYNC_TTL_MS) {
            return null;
        }
        return entry;
    }

    private void pruneExpiredPendingRemoteSyncs(long nowMillis) {
        pendingRemoteSyncs.entrySet().removeIf(e -> (nowMillis - e.getValue().receivedAtMillis()) > PENDING_REMOTE_SYNC_TTL_MS);
    }

    // ==================== PlaceholderAPI（7 个官方占位符，严格线程安全） ====================

    private void registerPlaceholders() {
        registerPlaceholder("flight_energy", this::resolveEnergyPlaceholder);
        registerPlaceholder("flight_daily", this::resolveDailyPlaceholder);
        registerPlaceholder("flight_extra", this::resolveExtraPlaceholder);
        registerPlaceholder("flight_max", this::resolveMaxPlaceholder);
        registerPlaceholder("flight_formatted", this::resolveFormattedPlaceholder);
        registerPlaceholder("flight_percent", this::resolvePercentPlaceholder);
        registerPlaceholder("flight_status", this::resolveStatusPlaceholder);
    }

    @NotNull
    private String resolveEnergyPlaceholder(@Nullable OfflinePlayer player) {
        if (player == null) {
            return "0";
        }
        PlayerFlightState st = states.get(player.getUniqueId());
        if (st == null) {
            return "0";
        }
        synchronized (st) {
            if (st.cachedInfinite) {
                return config.display().infiniteText();
            }
            return String.valueOf(FlightEngine.toWholeEnergy(st.totalEnergy()));
        }
    }

    @NotNull
    private String resolveDailyPlaceholder(@Nullable OfflinePlayer player) {
        if (player == null) {
            return "0";
        }
        PlayerFlightState st = states.get(player.getUniqueId());
        if (st == null) {
            return "0";
        }
        synchronized (st) {
            if (st.cachedInfinite) {
                return config.display().infiniteText();
            }
            return String.valueOf(FlightEngine.toWholeEnergy(st.dailyEnergy));
        }
    }

    @NotNull
    private String resolveExtraPlaceholder(@Nullable OfflinePlayer player) {
        if (player == null) {
            return "0";
        }
        PlayerFlightState st = states.get(player.getUniqueId());
        if (st == null) {
            return "0";
        }
        synchronized (st) {
            return String.valueOf(FlightEngine.toWholeEnergy(st.extraEnergy));
        }
    }

    @NotNull
    private String resolveMaxPlaceholder(@Nullable OfflinePlayer player) {
        FlightConfig cfg = this.config;
        String defaultMax = cfg.defaultGroup().isInfinite()
                ? cfg.display().infiniteText()
                : String.valueOf(FlightEngine.toWholeEnergy(cfg.defaultGroup().dailyCapacity()));
        if (player == null) {
            return defaultMax;
        }
        PlayerFlightState st = states.get(player.getUniqueId());
        if (st == null) {
            return defaultMax;
        }
        synchronized (st) {
            if (st.cachedInfinite || st.cachedGroup.isInfinite()) {
                return cfg.display().infiniteText();
            }
            return String.valueOf(FlightEngine.toWholeEnergy(st.cachedGroup.dailyCapacity()));
        }
    }

    @NotNull
    private String resolveFormattedPlaceholder(@Nullable OfflinePlayer player) {
        if (player == null) {
            return "0秒";
        }
        PlayerFlightState st = states.get(player.getUniqueId());
        if (st == null) {
            return "0秒";
        }
        synchronized (st) {
            return FlightEngine.formatDuration(st.totalEnergy(), st.cachedInfinite, config.display().infiniteText());
        }
    }

    @NotNull
    private String resolvePercentPlaceholder(@Nullable OfflinePlayer player) {
        if (player == null) {
            return "0";
        }
        PlayerFlightState st = states.get(player.getUniqueId());
        if (st == null) {
            return "0";
        }
        synchronized (st) {
            return String.valueOf(FlightEngine.computePercent(
                    st.totalEnergy(), st.cachedGroup.dailyCapacity(), st.cachedInfinite
            ));
        }
    }

    @NotNull
    private String resolveStatusPlaceholder(@Nullable OfflinePlayer player) {
        if (player == null) {
            return "off";
        }
        PlayerFlightState st = states.get(player.getUniqueId());
        if (st == null) {
            return "off";
        }
        synchronized (st) {
            if (st.cachedInfinite) {
                return "infinite";
            }
            if (st.inFreeZone) {
                return "free";
            }
            return st.flyEnabled ? "on" : "off";
        }
    }

    // ==================== 内部工具与辅助判定 ====================

    private record FreeZoneInfo(boolean free, boolean fromDominion, @Nullable String zoneName) {
        static final FreeZoneInfo NONE = new FreeZoneInfo(false, false, null);
    }

    @NotNull
    private FreeZoneInfo evaluateFreeZoneOnEntityThread(
            @NotNull Player player,
            @NotNull String worldName,
            @NotNull FlightConfig cfg
    ) {
        if (cfg.dominion().enabled()) {
            Location loc = player.getLocation();
            DominionFlightHook.DominionFlightStatus dom = dominionHook.evaluate(
                    player, loc, cfg.dominion().requirePermission(), cfg.dominion().allowMembers()
            );
            if (dom.freeFlightAllowed()) {
                return new FreeZoneInfo(true, true, dom.dominionName());
            }
        }
        if (cfg.worlds().multiplierForWorld(worldName) <= 0.0) {
            return new FreeZoneInfo(true, false, worldName);
        }
        return FreeZoneInfo.NONE;
    }

    private boolean isFlightBlockedInWorld(@NotNull Player player, @NotNull String worldName, @NotNull FlightConfig cfg) {
        if (!isSurvivalOrAdventureMode(player.getGameMode())) {
            return false;
        }
        if (!hasExplicitPermission(player, PERM_BYPASS_WORLD) && !cfg.worlds().isWorldAllowed(worldName)) {
            return true;
        }
        // 和谐共存：若 world 模块已启用且该世界配置了 allow-fly: false，绝不越权覆盖
        return plugin().moduleManager().getModule(ModuleIds.WORLD)
                .filter(m -> m.isEnabled() && m instanceof WorldModule)
                .map(m -> !((WorldModule) m).isFlightAllowedForPlayer(player, worldName))
                .orElse(false);
    }

    private static boolean isStateReadyLocked(@NotNull PlayerFlightState st) {
        synchronized (st) {
            return st.hydrated && !st.transferredOut;
        }
    }

    private boolean checkAndApplyDailyResetLocked(
            @NotNull PlayerFlightState st,
            @NotNull FlightConfig.GroupProfile group,
            @NotNull FlightConfig cfg,
            @NotNull String currentDay,
            long nowMillis
    ) {
        if (!cfg.recovery().mode().supportsDailyReset()) {
            return false;
        }
        if (currentDay.equals(st.lastResetDay)) {
            return false;
        }
        if (!group.isInfinite()) {
            st.dailyEnergy = group.dailyCapacity();
        }
        st.lastResetDay = currentDay;
        st.updatedAt = Math.max(st.updatedAt + 1L, nowMillis);
        st.dirty = true;
        clearSurpassedWarningsLocked(st);
        return true;
    }

    private double applyAdminOpLocked(
            @NotNull PlayerFlightState st,
            @NotNull FlightConfig.GroupProfile group,
            @NotNull AdminOp op,
            @NotNull PoolTarget pool,
            double amount,
            long nowMillis
    ) {
        double safeAmt = sanitizeEnergy(amount);
        double updated;
        if (pool == PoolTarget.EXTRA) {
            updated = switch (op) {
                case GIVE -> clampExtra(FlightEngine.addExtra(st.extraEnergy, safeAmt, group.maxExtraCapacity()).extraAfter(), group.maxExtraCapacity());
                case TAKE -> Math.max(0.0, st.extraEnergy - safeAmt);
                case SET -> clampExtra(safeAmt, group.maxExtraCapacity());
                case RESET -> st.extraEnergy;
            };
            st.extraEnergy = updated;
        } else {
            double maxDaily = group.isInfinite() ? MAX_SAFE_ENERGY : group.dailyCapacity();
            updated = switch (op) {
                case GIVE -> Math.min(maxDaily, sanitizeEnergy(st.dailyEnergy + safeAmt));
                case TAKE -> Math.max(0.0, st.dailyEnergy - safeAmt);
                case SET -> Math.max(0.0, Math.min(maxDaily, safeAmt));
                case RESET -> group.isInfinite() ? 0.0 : group.dailyCapacity();
            };
            st.dailyEnergy = updated;
        }
        st.updatedAt = Math.max(st.updatedAt + 1L, nowMillis);
        st.dirty = true;
        clearSurpassedWarningsLocked(st);
        return updated;
    }

    private void notifyAdminOpSuccess(
            @Nullable CommandSender sender,
            @Nullable Player localTarget,
            @NotNull String targetName,
            @NotNull AdminOp op,
            @NotNull PoolTarget pool,
            double amount,
            double resultVal,
            @Nullable String remoteActorName
    ) {
        String poolLabel = pool == PoolTarget.EXTRA ? "额外池" : "基础池";
        String msgKey = switch (op) {
            case GIVE -> "admin-give-success";
            case TAKE -> "admin-take-success";
            case SET -> "admin-set-success";
            case RESET -> "admin-reset-success";
        };
        if (sender != null) {
            send(sender, msgKey, targetName, poolLabel, FlightEngine.toWholeEnergy(amount), FlightEngine.toWholeEnergy(resultVal));
        }
        if (localTarget != null && localTarget.isOnline() && (sender == null || !sender.equals(localTarget))) {
            String actor = remoteActorName != null ? remoteActorName : (sender != null ? sender.getName() : "Admin");
            String targetKey = switch (op) {
                case GIVE -> "admin-give-target";
                case TAKE -> "admin-take-target";
                case SET -> "admin-set-target";
                case RESET -> "daily-reset";
            };
            send(localTarget, targetKey, actor, poolLabel, FlightEngine.toWholeEnergy(amount), FlightEngine.toWholeEnergy(resultVal));
        }
    }

    private void clearSurpassedWarningsLocked(@NotNull PlayerFlightState st) {
        double total = st.totalEnergy();
        st.warnedThresholds.removeIf(t -> total > t);
    }

    private void persistAndSyncAsync(@NotNull PlayerFlightState st) {
        FlightRecord snap;
        synchronized (st) {
            if (!st.hydrated || st.transferredOut) {
                return;
            }
            st.dirty = false;
            st.updatedAt = Math.max(st.updatedAt + 1L, clock.millis());
            snap = st.toRecord();
        }
        if (repository != null) {
            repository.upsertAsync(snap);
        }
        broadcastEnergySync(snap);
    }

    private CompletableFuture<Optional<TargetIdentity>> resolveTargetIdentityAsync(@NotNull String rawName) {
        Player local = Bukkit.getPlayerExact(rawName);
        if (local != null) {
            return CompletableFuture.completedFuture(Optional.of(new TargetIdentity(local.getUniqueId(), local.getName())));
        }
        Optional<NetworkPlayer> net = networkPlayers().findPlayer(rawName);
        if (net.isPresent()) {
            return CompletableFuture.completedFuture(Optional.of(new TargetIdentity(net.get().uuid(), net.get().name())));
        }
        return profiles().findByName(rawName).thenApply(optProfile -> {
            if (optProfile.isPresent()) {
                PlayerProfile p = optProfile.get();
                return Optional.of(new TargetIdentity(p.uuid(), p.name()));
            }
            try {
                OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(rawName);
                if (cached != null) {
                    String name = cached.getName() != null ? cached.getName() : rawName;
                    return Optional.of(new TargetIdentity(cached.getUniqueId(), name));
                }
            } catch (Throwable ignored) {
            }
            return Optional.empty();
        });
    }

    private void playEffectSound(@NotNull Player player, @NotNull CoreConfig.SoundSpec spec) {
        if (config.effects().soundsEnabled()) {
            SoundEffects.play(player, spec);
        }
    }

    private void spawnEffectParticle(@NotNull Player player, @Nullable Particle particle, int count) {
        if (!config.effects().particlesEnabled() || particle == null || !player.isOnline()) {
            return;
        }
        try {
            World world = player.getWorld();
            if (world != null) {
                world.spawnParticle(particle, player.getLocation().add(0.0, 0.2, 0.0), count, 0.35, 0.15, 0.35, 0.02);
            }
        } catch (Throwable ignored) {
        }
    }

    private void runPluginEntityCleanup(@NotNull Player player, @NotNull Runnable task) {
        if (plugin().isEnabled()) {
            try {
                scheduler().runTask(player, task);
                return;
            } catch (IllegalStateException ignored) {
            }
        }
        if (!scheduler().isFolia()) {
            task.run();
        }
    }

    boolean isSurvivalOrAdventureMode(@NotNull GameMode mode) {
        return mode == GameMode.SURVIVAL || mode == GameMode.ADVENTURE;
    }

    private static boolean hasExternalContainerOpen(@NotNull Player player) {
        try {
            InventoryView view = player.getOpenInventory();
            if (view == null || view.getTopInventory() == null) {
                return false;
            }
            InventoryType type = view.getTopInventory().getType();
            return type != InventoryType.CRAFTING
                    && type != InventoryType.CREATIVE
                    && type != InventoryType.PLAYER;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static double sanitizeEnergy(double value) {
        if (!Double.isFinite(value) || value <= 0.0) {
            return 0.0;
        }
        return Math.min(MAX_SAFE_ENERGY, value);
    }

    private static double clampExtra(double value, double maxExtraCapacity) {
        double safe = sanitizeEnergy(value);
        if (maxExtraCapacity < 0.0) {
            return safe;
        }
        return Math.min(maxExtraCapacity, safe);
    }

    @NotNull
    private static String currentLogicalDay(@NotNull FlightConfig cfg, @NotNull Instant now) {
        return FlightEngine.logicalResetDay(now, cfg.recovery().dailyResetTime(), cfg.recovery().timezone());
    }

    @SuppressWarnings("deprecation")
    private static boolean isPlayerOnGround(@NotNull Player player) {
        return player.isOnGround();
    }

    private static Optional<Double> parsePositiveOrZeroAmount(@NotNull String raw, boolean allowZero) {
        var cap = FlightConfig.parseCapacity(raw);
        if (cap.isEmpty()) {
            return Optional.empty();
        }
        double v = cap.getAsDouble();
        if (!Double.isFinite(v) || v < 0.0 || v > MAX_SAFE_ENERGY) {
            return Optional.empty();
        }
        if (!allowZero && v <= 0.0) {
            return Optional.empty();
        }
        return Optional.of(v);
    }

    @Nullable
    private static PoolTarget parsePoolTarget(@Nullable String rawPool) {
        if (rawPool == null || rawPool.isBlank() || "extra".equalsIgnoreCase(rawPool.trim())) {
            return PoolTarget.EXTRA;
        }
        if ("daily".equalsIgnoreCase(rawPool.trim())) {
            return PoolTarget.DAILY;
        }
        return null;
    }

    private List<String> suggestPlayers(@Nullable String current) {
        String prefix = current == null ? "" : current;
        return networkPlayers().matchOnlinePlayerNames(prefix);
    }

    private static List<String> filterPrefix(@NotNull List<String> candidates, @Nullable String current) {
        String lower = current == null ? "" : current.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String item : candidates) {
            if (item.toLowerCase(Locale.ROOT).startsWith(lower)) {
                out.add(item);
            }
        }
        return out;
    }
}
