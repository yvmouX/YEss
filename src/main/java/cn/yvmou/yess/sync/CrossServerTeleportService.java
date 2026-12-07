package cn.yvmou.yess.sync;

import cn.yvmou.ylib.message.MessageService;
import cn.yvmou.ylib.messaging.BusSubscription;
import cn.yvmou.ylib.scheduler.UniversalScheduler;
import cn.yvmou.ylib.scheduler.UniversalTask;
import cn.yvmou.yess.core.CoreConfig;
import cn.yvmou.yess.core.PendingTeleport;
import cn.yvmou.yess.core.ServerLocation;
import cn.yvmou.yess.core.SoundEffects;
import cn.yvmou.yess.storage.StorageManager;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 统一跨服与同服安全异步传送管线（100% 遵循 Folia/Canvas 实体与区域线程模型）。
 * <p>
 * 能力覆盖：
 * <ul>
 *     <li>同服传送：实体线程读条预热、移动/受伤取消、同区块区域线程安全落点检测、{@link UniversalScheduler#teleportAsync} 异步落地。</li>
 *     <li>跨服传送：读条完成后写入 {@code {prefix}pending_teleports} 票据并通过 {@code ProxyBridge.connect} 切服，
 *         玩家登入目标服时原子领取票据并落地至精确坐标。</li>
 *     <li>跨服寻人传送：{@link #teleportToPlayer(Player, UUID, TeleportOptions)} 自动通过跨服消息查询目标玩家实时坐标并执行传送。</li>
 *     <li>生命周期钩子：支持模块注册 {@link PreTeleportHook}（如 {@code teleport} 模块记录 {@code /back}）与 {@link PostTeleportHook}。</li>
 * </ul>
 * </p>
 */
public final class CrossServerTeleportService implements Listener {

    public static final String PERM_BYPASS_WARMUP = "yess.teleport.bypass.warmup";
    private static final double MOVE_CANCEL_DISTANCE_SQ = 0.25 * 0.25;
    private static final String ACTION_LOCATE_REQ = "tp_locate_req";
    private static final String ACTION_LOCATE_RES = "tp_locate_res";

    private static final Set<Material> HAZARDOUS_MATERIALS = Set.of(
            Material.LAVA,
            Material.FIRE,
            Material.SOUL_FIRE,
            Material.MAGMA_BLOCK,
            Material.CACTUS,
            Material.CAMPFIRE,
            Material.SOUL_CAMPFIRE,
            Material.SWEET_BERRY_BUSH,
            Material.POWDER_SNOW,
            Material.POINTED_DRIPSTONE,
            Material.WITHER_ROSE
    );

    public enum TeleportResult {
        SUCCESS,
        TRANSFERRED_CROSS_SERVER,
        CANCELLED_MOVE,
        CANCELLED_DAMAGE,
        CANCELLED_QUIT,
        CANCELLED_REPLACED,
        ALREADY_WARMING_UP,
        WORLD_NOT_FOUND,
        UNSAFE_LOCATION,
        CROSS_SERVER_UNAVAILABLE,
        TARGET_OFFLINE,
        FAILED
    }

    @FunctionalInterface
    public interface PreTeleportHook {
        void beforeTeleport(@NotNull Player player, @NotNull ServerLocation from, @NotNull ServerLocation to, @Nullable String reason);
    }

    @FunctionalInterface
    public interface PostTeleportHook {
        void afterTeleport(@NotNull Player player, @NotNull ServerLocation to, @Nullable String reason);
    }

    @FunctionalInterface
    public interface WarmupTickHook {
        void onWarmupTick(
                @NotNull Player player,
                int secondsRemaining,
                @NotNull CoreConfig.WarmupDisplayMode displayMode,
                @Nullable String reason
        );
    }

    private final StorageManager storage;
    private final CrossServerService crossServer;
    private final NetworkPlayerTracker playerTracker;
    private final UniversalScheduler scheduler;
    private final MessageService messages;
    private final Supplier<CoreConfig> configSupplier;
    private final Logger logger;

    private final Map<UUID, WarmupSession> activeWarmups = new ConcurrentHashMap<>();
    private final Map<UUID, String> crossServerLandingReasons = new ConcurrentHashMap<>();
    private final Map<UUID, CompletableFuture<Boolean>> pendingLandingChecks = new ConcurrentHashMap<>();
    private final Map<UUID, JoinRedirectHandle> joinRedirects = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<Optional<ServerLocation>>> pendingLocateQueries = new ConcurrentHashMap<>();
    private final List<PreTeleportHook> preHooks = new CopyOnWriteArrayList<>();
    private final List<PostTeleportHook> postHooks = new CopyOnWriteArrayList<>();
    private final List<WarmupTickHook> warmupTickHooks = new CopyOnWriteArrayList<>();

    private volatile BusSubscription locateReqSub;
    private volatile BusSubscription locateResSub;
    private volatile UniversalTask purgeTask;

    public CrossServerTeleportService(
            @NotNull StorageManager storage,
            @NotNull CrossServerService crossServer,
            @NotNull NetworkPlayerTracker playerTracker,
            @NotNull UniversalScheduler scheduler,
            @NotNull MessageService messages,
            @NotNull Supplier<CoreConfig> configSupplier,
            @NotNull Logger logger
    ) {
        this.storage = Objects.requireNonNull(storage, "storage must not be null");
        this.crossServer = Objects.requireNonNull(crossServer, "crossServer must not be null");
        this.playerTracker = Objects.requireNonNull(playerTracker, "playerTracker must not be null");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler must not be null");
        this.messages = Objects.requireNonNull(messages, "messages must not be null");
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier must not be null");
        this.logger = Objects.requireNonNull(logger, "logger must not be null");
    }

    public void start() {
        locateReqSub = crossServer.subscribe(CrossServerService.CORE_MODULE, ACTION_LOCATE_REQ, this::handleLocateRequest);
        locateResSub = crossServer.subscribe(CrossServerService.CORE_MODULE, ACTION_LOCATE_RES, this::handleLocateResponse);
        // 每 60 秒清理一次过期的跨服传送票据
        purgeTask = scheduler.runTimerAsync(() -> {
            try {
                storage.purgeExpiredPendingTeleports(System.currentTimeMillis());
            } catch (SQLException ex) {
                logger.log(Level.WARNING, "清理过期跨服传送票据失败", ex);
            }
        }, 1200L, 1200L);
    }

    public void shutdown() {
        if (purgeTask != null) {
            purgeTask.cancel();
            purgeTask = null;
        }
        if (locateReqSub != null) {
            locateReqSub.unsubscribe();
            locateReqSub = null;
        }
        if (locateResSub != null) {
            locateResSub.unsubscribe();
            locateResSub = null;
        }
        for (UUID uuid : activeWarmups.keySet()) {
            cancelWarmupInternal(uuid, TeleportResult.FAILED, false);
        }
        activeWarmups.clear();
        crossServerLandingReasons.clear();
        for (CompletableFuture<Boolean> f : pendingLandingChecks.values()) {
            f.complete(Boolean.FALSE);
        }
        pendingLandingChecks.clear();
        for (JoinRedirectHandle h : joinRedirects.values()) {
            h.finish(false);
        }
        joinRedirects.clear();
        for (CompletableFuture<Optional<ServerLocation>> f : pendingLocateQueries.values()) {
            f.complete(Optional.empty());
        }
        pendingLocateQueries.clear();
        preHooks.clear();
        postHooks.clear();
        warmupTickHooks.clear();
    }

    // ==================== 钩子注册 ====================

    @NotNull
    public AutoCloseable registerPreTeleportHook(@NotNull PreTeleportHook hook) {
        Objects.requireNonNull(hook, "hook must not be null");
        preHooks.add(hook);
        return () -> preHooks.remove(hook);
    }

    @NotNull
    public AutoCloseable registerPostTeleportHook(@NotNull PostTeleportHook hook) {
        Objects.requireNonNull(hook, "hook must not be null");
        postHooks.add(hook);
        return () -> postHooks.remove(hook);
    }

    @NotNull
    public AutoCloseable registerWarmupTickHook(@NotNull WarmupTickHook hook) {
        Objects.requireNonNull(hook, "hook must not be null");
        warmupTickHooks.add(hook);
        return () -> warmupTickHooks.remove(hook);
    }

    // ==================== 公开传送 API ====================

    @NotNull
    public CompletableFuture<TeleportResult> teleport(@NotNull Player player, @NotNull ServerLocation destination) {
        return teleport(player, destination, TeleportOptions.defaults());
    }

    @NotNull
    public CompletableFuture<TeleportResult> teleport(
            @NotNull Player player,
            @NotNull Location localDestination,
            @NotNull TeleportOptions options
    ) {
        ServerLocation serverLoc = ServerLocation.fromBukkit(configSupplier.get().serverId(), localDestination);
        return teleport(player, serverLoc, options);
    }

    @NotNull
    public CompletableFuture<TeleportResult> teleport(
            @NotNull Player player,
            @NotNull ServerLocation destination,
            @NotNull TeleportOptions options
    ) {
        Objects.requireNonNull(player, "player must not be null");
        Objects.requireNonNull(destination, "destination must not be null");
        Objects.requireNonNull(options, "options must not be null");

        CoreConfig cfg = configSupplier.get();
        boolean sameServer = destination.isSameServer(cfg.serverId());
        if (!sameServer && !crossServer.isEnabled()) {
            if (!options.silent()) {
                messages.send(player, "teleport.cross-server-unavailable", destination.server());
            }
            return CompletableFuture.completedFuture(TeleportResult.CROSS_SERVER_UNAVAILABLE);
        }

        UUID uuid = player.getUniqueId();
        if (activeWarmups.containsKey(uuid)) {
            if (!options.silent()) {
                messages.send(player, "teleport.already-warming-up");
            }
            return CompletableFuture.completedFuture(TeleportResult.ALREADY_WARMING_UP);
        }

        int warmupSec = options.warmupSeconds() != null
                ? options.warmupSeconds()
                : cfg.teleport().defaultWarmupSeconds();
        boolean bypass = options.bypassWarmup() || player.hasPermission(PERM_BYPASS_WARMUP);
        if (bypass || warmupSec <= 0) {
            return executeTeleportNow(player, destination, options);
        }

        boolean cancelOnMove = options.cancelOnMove() != null ? options.cancelOnMove() : cfg.teleport().cancelOnMove();
        boolean cancelOnDamage = options.cancelOnDamage() != null ? options.cancelOnDamage() : cfg.teleport().cancelOnDamage();

        CompletableFuture<TeleportResult> resultFuture = new CompletableFuture<>();
        WarmupSession session = new WarmupSession(
                player, destination, options, warmupSec * 20, cancelOnMove, cancelOnDamage, resultFuture
        );
        if (activeWarmups.putIfAbsent(uuid, session) != null) {
            if (!options.silent()) {
                messages.send(player, "teleport.already-warming-up");
            }
            return CompletableFuture.completedFuture(TeleportResult.ALREADY_WARMING_UP);
        }

        // 在玩家实体线程启动读条，100% Folia/Canvas 线程安全
        scheduler.runTask(player, () -> {
            if (activeWarmups.get(uuid) != session) {
                return;
            }
            if (!player.isOnline()) {
                cancelWarmup(uuid, TeleportResult.CANCELLED_QUIT);
                return;
            }
            session.origin = player.getLocation().clone();
            if (!options.silent()) {
                messages.send(player, "teleport.warmup-start", warmupSec);
                emitWarmupTick(player, session, warmupSec);
            }
            final int checkInterval = 5;
            session.assignTask(scheduler.runTimer(player, () -> {
                if (activeWarmups.get(uuid) != session) {
                    session.cancelTask();
                    return;
                }
                if (!player.isOnline()) {
                    cancelWarmup(uuid, TeleportResult.CANCELLED_QUIT);
                    return;
                }
                if (session.cancelOnMove && hasMoved(session.origin, player.getLocation())) {
                    cancelWarmup(uuid, TeleportResult.CANCELLED_MOVE);
                    return;
                }
                session.remainingTicks -= checkInterval;
                if (session.remainingTicks <= 0) {
                    if (activeWarmups.remove(uuid, session)) {
                        session.cancelTask();
                        if (!options.silent()) {
                            clearWarmupDisplayIfNeeded(player, configSupplier.get().teleport().warmupDisplay());
                        }
                        executeTeleportNow(player, destination, options).whenComplete((res, err) -> {
                            if (err != null) {
                                resultFuture.complete(TeleportResult.FAILED);
                            } else {
                                resultFuture.complete(res);
                            }
                        });
                    }
                    return;
                }
                int secLeft = (session.remainingTicks + 19) / 20;
                if (secLeft != session.lastDisplayedSecond) {
                    session.lastDisplayedSecond = secLeft;
                    emitWarmupTick(player, session, secLeft);
                }
            }, checkInterval, () -> cancelWarmup(uuid, TeleportResult.CANCELLED_QUIT), checkInterval));
        });

        return resultFuture;
    }

    /**
     * 传送到指定在线玩家身边（自动兼容同服与跨服）。
     */
    @NotNull
    public CompletableFuture<TeleportResult> teleportToPlayer(
            @NotNull Player player,
            @NotNull UUID targetUuid,
            @NotNull TeleportOptions options
    ) {
        Player localTarget = Bukkit.getPlayer(targetUuid);
        if (localTarget != null && localTarget.isOnline()) {
            CompletableFuture<TeleportResult> future = new CompletableFuture<>();
            // 切换到目标玩家所在实体线程安全读取坐标
            scheduler.runTask(localTarget, () -> {
                if (!localTarget.isOnline()) {
                    future.complete(TeleportResult.TARGET_OFFLINE);
                    return;
                }
                ServerLocation targetLoc = ServerLocation.fromBukkit(configSupplier.get().serverId(), localTarget.getLocation());
                teleport(player, targetLoc, options).whenComplete((res, err) -> {
                    if (err != null) future.complete(TeleportResult.FAILED);
                    else future.complete(res);
                });
            });
            return future;
        }

        Optional<String> remoteServer = playerTracker.getPlayerServer(targetUuid);
        if (remoteServer.isEmpty() || !crossServer.isEnabled()) {
            return CompletableFuture.completedFuture(TeleportResult.TARGET_OFFLINE);
        }

        return locateRemotePlayer(remoteServer.get(), targetUuid).thenCompose(optLoc -> {
            if (optLoc.isEmpty()) {
                return CompletableFuture.completedFuture(TeleportResult.TARGET_OFFLINE);
            }
            return teleport(player, optLoc.get(), options);
        });
    }

    /**
     * 跨服查询远端在线玩家的实时位置（最多等待 3 秒）。
     */
    @NotNull
    public CompletableFuture<Optional<ServerLocation>> locateRemotePlayer(@NotNull String targetServer, @NotNull UUID targetUuid) {
        if (!crossServer.isEnabled()) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        String queryId = UUID.randomUUID().toString();
        CompletableFuture<Optional<ServerLocation>> future = new CompletableFuture<>();
        pendingLocateQueries.put(queryId, future);

        crossServer.publishTo(targetServer, CrossServerService.CORE_MODULE, ACTION_LOCATE_REQ, b -> b
                .put("queryId", queryId)
                .put("targetUuid", targetUuid));

        scheduler.runLaterAsync(() -> {
            CompletableFuture<Optional<ServerLocation>> removed = pendingLocateQueries.remove(queryId);
            if (removed != null && !removed.isDone()) {
                removed.complete(Optional.empty());
            }
        }, 60L);

        return future;
    }

    public boolean isWarmingUp(@NotNull UUID playerUuid) {
        return activeWarmups.containsKey(playerUuid);
    }

    /**
     * 判断传送原因是否属于入服自动回主城（首登或每次入服回主城）。
     */
    public static boolean isSpawnJoinReason(@Nullable String reason) {
        return "spawn:first-join".equals(reason) || "spawn:join".equals(reason);
    }

    /**
     * 返回指定玩家是否正处于跨服传送票据查库期或落地迁移窗口期（用于避免临时登录世界覆盖原世界记录或误触发离开/普通入服逻辑）。
     */
    public boolean isCrossServerLanding(@NotNull UUID playerUuid) {
        if (crossServerLandingReasons.containsKey(playerUuid)) {
            return true;
        }
        CompletableFuture<Boolean> check = pendingLandingChecks.get(playerUuid);
        return check != null && !check.isDone();
    }

    /**
     * 若指定玩家正在执行跨服票据落地迁移，返回对应票据的 {@code reason}；否则返回 {@code null}。
     */
    @Nullable
    public String getCrossServerLandingReason(@NotNull UUID playerUuid) {
        String reason = crossServerLandingReasons.get(playerUuid);
        return (reason == null || reason.isEmpty()) ? null : reason;
    }

    /**
     * 等待本次登录的跨服传送票据异步查库完成。
     *
     * @return 完成时为 {@code true} 表示已领取到跨服落地票据；{@code false} 表示本次为普通登录
     */
    @NotNull
    public CompletableFuture<Boolean> awaitCrossServerLandingCheck(@NotNull UUID playerUuid) {
        if (crossServerLandingReasons.containsKey(playerUuid)) {
            return CompletableFuture.completedFuture(Boolean.TRUE);
        }
        CompletableFuture<Boolean> check = pendingLandingChecks.get(playerUuid);
        if (check != null) {
            return check;
        }
        return CompletableFuture.completedFuture(Boolean.FALSE);
    }

    /**
     * 返回指定玩家是否正处于任意入服重定向窗口期（包含跨服票据查库/落地期，以及 {@code spawn} 等模块的入服重定向查库/延迟传送/跨服切出期）。
     */
    public boolean isJoinRedirecting(@NotNull UUID playerUuid) {
        return isCrossServerLanding(playerUuid) || joinRedirects.containsKey(playerUuid);
    }

    /**
     * 为指定玩家开启一次入服重定向检查/迁移保护窗口（建议在 {@code PlayerJoinEvent(HIGH)} 同步调用）。
     * 在返回的句柄调用 {@link JoinRedirectHandle#finish(boolean)} 或 {@link JoinRedirectHandle#finishCrossServerTransfer()} 之前，
     * {@link #isJoinRedirecting(UUID)} 恒为 {@code true} 且 {@link #awaitJoinSettlement(UUID)} 会保持等待。
     */
    @NotNull
    public JoinRedirectHandle beginJoinRedirectCheck(@NotNull UUID playerUuid) {
        Objects.requireNonNull(playerUuid, "playerUuid must not be null");
        JoinRedirectHandle handle = new JoinRedirectHandle(playerUuid);
        JoinRedirectHandle previous = joinRedirects.put(playerUuid, handle);
        if (previous != null) {
            previous.finish(false);
        }
        return handle;
    }

    /**
     * 标记当前玩家的入服重定向已确认进入延迟/传送执行期（保持窗口打开直至落地或失败/退出）。
     */
    public void markJoinRedirectInProgress(@NotNull UUID playerUuid) {
        JoinRedirectHandle handle = joinRedirects.get(playerUuid);
        if (handle != null) {
            handle.markInProgress();
        }
    }

    /**
     * 结束入服重定向检查阶段：{@code redirected=true} 保持窗口进入迁移期，{@code false} 立即释放窗口并通知等待方。
     */
    public void completeJoinRedirectCheck(@NotNull UUID playerUuid, boolean redirected) {
        JoinRedirectHandle handle = joinRedirects.get(playerUuid);
        if (handle == null) {
            return;
        }
        if (redirected) {
            handle.markInProgress();
        } else {
            handle.finish(false);
        }
    }

    /**
     * 结束指定玩家的入服重定向迁移窗口（默认按重定向成功完成）。
     */
    public void finishJoinRedirect(@NotNull UUID playerUuid) {
        finishJoinRedirect(playerUuid, true);
    }

    /**
     * 结束指定玩家的入服重定向迁移窗口并通知 {@link #awaitJoinSettlement(UUID)} 等待方。
     */
    public void finishJoinRedirect(@NotNull UUID playerUuid, boolean redirected) {
        JoinRedirectHandle handle = joinRedirects.get(playerUuid);
        if (handle != null) {
            handle.finish(redirected);
        }
    }

    /**
     * 统一等待本次登录的所有入服重定向判定与迁移（跨服传送票据 + {@code spawn} 等入服回主城）完成。
     *
     * @return 完成时为 {@code true} 表示玩家已被跨服票据或入服重定向接管落地/切服，调用方无需再对临时默认世界触发普通入服逻辑；
     *         {@code false} 表示本次为普通登录（或重定向未生效/失败）
     */
    @NotNull
    public CompletableFuture<Boolean> awaitJoinSettlement(@NotNull UUID playerUuid) {
        CompletableFuture<Boolean> crossCheck = awaitCrossServerLandingCheck(playerUuid);
        JoinRedirectHandle redirect = joinRedirects.get(playerUuid);
        if (redirect == null) {
            return crossCheck;
        }
        return crossCheck.thenCombine(redirect.settlementFuture, (crossClaimed, redirected) ->
                Boolean.TRUE.equals(crossClaimed) || Boolean.TRUE.equals(redirected));
    }

    public boolean cancelWarmup(@NotNull UUID playerUuid, @NotNull TeleportResult reason) {
        return cancelWarmupInternal(playerUuid, reason, true);
    }

    private boolean cancelWarmupInternal(@NotNull UUID playerUuid, @NotNull TeleportResult reason, boolean notifyPlayer) {
        WarmupSession session = activeWarmups.remove(playerUuid);
        if (session == null) {
            return false;
        }
        session.cancelTask();
        if (notifyPlayer && !session.options.silent() && reason != TeleportResult.CANCELLED_QUIT && session.player.isOnline()) {
            String key = switch (reason) {
                case CANCELLED_MOVE -> "teleport.warmup-cancelled-move";
                case CANCELLED_DAMAGE -> "teleport.warmup-cancelled-damage";
                default -> "teleport.warmup-cancelled-other";
            };
            Player player = session.player;
            try {
                // 严格切回玩家实体线程清理视觉提示并播放取消音效（100% Folia/Canvas 线程安全）
                scheduler.runTask(player, () -> {
                    if (!player.isOnline()) {
                        return;
                    }
                    CoreConfig.TeleportSettings tpCfg = configSupplier.get().teleport();
                    clearWarmupDisplayIfNeeded(player, tpCfg.warmupDisplay());
                    messages.send(player, key);
                    playConfiguredSound(player, tpCfg.sounds(), tpCfg.sounds().cancelled());
                });
            } catch (RuntimeException ignored) {
                // 插件关闭阶段无法提交新调度任务时安全忽略
            }
        }
        session.future.complete(reason);
        return true;
    }

    // ==================== 事件监听（取消判定 + 跨服落地） ====================

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPlayerDamage(EntityDamageEvent event) {
        if (!(event.getEntity() instanceof Player player)) {
            return;
        }
        WarmupSession session = activeWarmups.get(player.getUniqueId());
        if (session != null && session.cancelOnDamage) {
            cancelWarmup(player.getUniqueId(), TeleportResult.CANCELLED_DAMAGE);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        cancelWarmup(uuid, TeleportResult.CANCELLED_QUIT);
        crossServerLandingReasons.remove(uuid);
        CompletableFuture<Boolean> pendingCheck = pendingLandingChecks.remove(uuid);
        if (pendingCheck != null && !pendingCheck.isDone()) {
            pendingCheck.complete(Boolean.FALSE);
        }
        JoinRedirectHandle redirect = joinRedirects.remove(uuid);
        if (redirect != null) {
            redirect.finish(false);
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        String currentServer = configSupplier.get().serverId();

        // 在同步 HIGH 阶段立即登记查库 Future，彻底消除慢速 MySQL 查询与 MONITOR 登录监听之间的竞态窗口
        CompletableFuture<Boolean> checkFuture = new CompletableFuture<>();
        CompletableFuture<Boolean> previous = pendingLandingChecks.put(uuid, checkFuture);
        if (previous != null && !previous.isDone()) {
            previous.complete(Boolean.FALSE);
        }

        scheduler.runAsync(() -> {
            Optional<PendingTeleport> claimed;
            try {
                claimed = storage.claimPendingTeleport(uuid, currentServer, System.currentTimeMillis());
            } catch (SQLException ex) {
                logger.log(Level.SEVERE, "领取跨服传送票据失败: " + uuid, ex);
                pendingLandingChecks.remove(uuid, checkFuture);
                checkFuture.complete(Boolean.FALSE);
                return;
            }
            if (claimed.isEmpty()) {
                pendingLandingChecks.remove(uuid, checkFuture);
                checkFuture.complete(Boolean.FALSE);
                return;
            }
            PendingTeleport ticket = claimed.get();
            crossServerLandingReasons.put(uuid, ticket.reason() == null ? "" : ticket.reason());
            pendingLandingChecks.remove(uuid, checkFuture);
            checkFuture.complete(Boolean.TRUE);
            // 延迟 2 tick 在玩家实体线程落地，确保客户端完成登录世界同步
            scheduler.runLater(player, () -> {
                if (!player.isOnline()) {
                    crossServerLandingReasons.remove(uuid);
                    return;
                }
                boolean safeCheck = configSupplier.get().teleport().safeLocationCheck();
                boolean silentLanding = isSilentCrossServerReason(ticket.reason());
                performLocalTeleport(player, ticket.destination(), safeCheck, ticket.reason(), silentLanding, false, true)
                        .whenComplete((res, err) -> crossServerLandingReasons.remove(uuid));
            }, 2L);
        });
    }

    // ==================== 内部执行逻辑 ====================

    private CompletableFuture<TeleportResult> executeTeleportNow(
            Player player,
            ServerLocation destination,
            TeleportOptions options
    ) {
        CoreConfig cfg = configSupplier.get();
        boolean safeCheck = options.safeLocation() != null ? options.safeLocation() : cfg.teleport().safeLocationCheck();

        if (destination.isSameServer(cfg.serverId())) {
            CompletableFuture<TeleportResult> future = new CompletableFuture<>();
            scheduler.runTask(player, () -> {
                if (!player.isOnline()) {
                    future.complete(TeleportResult.CANCELLED_QUIT);
                    return;
                }
                firePreHooks(player, ServerLocation.fromBukkit(cfg.serverId(), player.getLocation()), destination, options.reason());
                performLocalTeleport(player, destination, safeCheck, options.reason(), options.silent(), options.suppressSuccessMessage(), false)
                        .whenComplete((res, err) -> {
                            if (err != null) future.complete(TeleportResult.FAILED);
                            else future.complete(res);
                        });
            });
            return future;
        }

        // 跨服传送：写票据 -> 切服
        CompletableFuture<TeleportResult> future = new CompletableFuture<>();
        scheduler.runTask(player, () -> {
            if (!player.isOnline()) {
                future.complete(TeleportResult.CANCELLED_QUIT);
                return;
            }
            firePreHooks(player, ServerLocation.fromBukkit(cfg.serverId(), player.getLocation()), destination, options.reason());
            long now = System.currentTimeMillis();
            long expiresAt = now + cfg.crossServer().teleportTicketTtlSeconds() * 1000L;
            PendingTeleport ticket = new PendingTeleport(player.getUniqueId(), destination, options.reason(), now, expiresAt);

            scheduler.runAsync(() -> {
                try {
                    storage.savePendingTeleport(ticket);
                } catch (SQLException ex) {
                    logger.log(Level.SEVERE, "写入跨服传送票据失败: " + player.getName(), ex);
                    future.complete(TeleportResult.FAILED);
                    return;
                }
                scheduler.runTask(player, () -> {
                    if (!player.isOnline()) {
                        future.complete(TeleportResult.CANCELLED_QUIT);
                        return;
                    }
                    if (!options.silent() && !options.suppressSuccessMessage()) {
                        messages.send(player, "teleport.cross-server-transfer", destination.server());
                    }
                    boolean sent = crossServer.connectPlayer(player, destination.server());
                    future.complete(sent ? TeleportResult.TRANSFERRED_CROSS_SERVER : TeleportResult.FAILED);
                });
            });
        });
        return future;
    }

    private CompletableFuture<TeleportResult> performLocalTeleport(
            Player player,
            ServerLocation destination,
            boolean safeCheck,
            @Nullable String reason,
            boolean silent,
            boolean suppressSuccessMessage,
            boolean crossServerLanding
    ) {
        Location rawTarget = destination.toBukkitLocation();
        if (rawTarget == null) {
            if (!silent && player.isOnline()) {
                messages.send(player, "teleport.failed");
            }
            return CompletableFuture.completedFuture(TeleportResult.WORLD_NOT_FOUND);
        }

        CompletableFuture<TeleportResult> future = new CompletableFuture<>();
        if (!safeCheck) {
            dispatchAsyncTeleport(player, rawTarget, destination, reason, silent, suppressSuccessMessage, crossServerLanding, future);
            return future;
        }

        // 切至目标位置所在 Folia 区域线程检查并修正安全落点（严守同区块边界，杜绝跨区域越界）
        scheduler.runTask(rawTarget, () -> {
            Location safe = findSafeLocationInChunk(rawTarget);
            if (safe == null) {
                scheduler.runTask(player, () -> {
                    if (!silent && player.isOnline()) {
                        messages.send(player, "teleport.unsafe-location");
                    }
                    future.complete(TeleportResult.UNSAFE_LOCATION);
                });
                return;
            }
            ServerLocation finalDest = ServerLocation.fromBukkit(destination.server(), safe);
            dispatchAsyncTeleport(player, safe, finalDest, reason, silent, suppressSuccessMessage, crossServerLanding, future);
        });
        return future;
    }

    private void dispatchAsyncTeleport(
            Player player,
            Location target,
            ServerLocation finalDest,
            @Nullable String reason,
            boolean silent,
            boolean suppressSuccessMessage,
            boolean crossServerLanding,
            CompletableFuture<TeleportResult> future
    ) {
        scheduler.teleportAsync(player, target).whenComplete((ok, err) -> {
            if (err != null || !Boolean.TRUE.equals(ok)) {
                if (!silent && player.isOnline()) {
                    scheduler.runTask(player, () -> messages.send(player, "teleport.failed"));
                }
                future.complete(TeleportResult.FAILED);
                return;
            }
            scheduler.runTask(player, () -> {
                firePostHooks(player, finalDest, reason);
                if (!silent && player.isOnline()) {
                    CoreConfig.TeleportSettings tpCfg = configSupplier.get().teleport();
                    if (!suppressSuccessMessage) {
                        messages.send(player, crossServerLanding ? "teleport.cross-server-landed" : "teleport.success");
                    }
                    playConfiguredSound(player, tpCfg.sounds(), tpCfg.sounds().complete());
                }
                future.complete(TeleportResult.SUCCESS);
            });
        });
    }

    private static boolean isSilentCrossServerReason(@Nullable String reason) {
        return isSpawnJoinReason(reason);
    }

    /**
     * 在当前 Folia 区域拥有的同一区块内查找安全落点；原位置本身安全时直接原样返回。
     */
    @Nullable
    public static Location findSafeLocationInChunk(@NotNull Location origin) {
        World world = origin.getWorld();
        if (world == null) {
            return null;
        }
        int bx = origin.getBlockX();
        int by = origin.getBlockY();
        int bz = origin.getBlockZ();
        int chunkX = bx >> 4;
        int chunkZ = bz >> 4;

        if (isSafeSpot(world, bx, by, bz)) {
            return origin;
        }
        // 优先在原坐标垂直方向 ±8 格查找
        for (int dy = 1; dy <= 8; dy++) {
            if (isSafeSpot(world, bx, by + dy, bz)) {
                return centeredAt(world, bx, by + dy, bz, origin.getYaw(), origin.getPitch());
            }
            if (isSafeSpot(world, bx, by - dy, bz)) {
                return centeredAt(world, bx, by - dy, bz, origin.getYaw(), origin.getPitch());
            }
        }
        // 在同一区块内小范围水平偏移查找（绝不跨越区块，Folia 100% 区域安全）
        for (int r = 1; r <= 2; r++) {
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.abs(dx) != r && Math.abs(dz) != r) continue;
                    int nx = bx + dx;
                    int nz = bz + dz;
                    if ((nx >> 4) != chunkX || (nz >> 4) != chunkZ) continue;
                    for (int dy = 0; dy <= 4; dy++) {
                        if (isSafeSpot(world, nx, by + dy, nz)) {
                            return centeredAt(world, nx, by + dy, nz, origin.getYaw(), origin.getPitch());
                        }
                        if (dy > 0 && isSafeSpot(world, nx, by - dy, nz)) {
                            return centeredAt(world, nx, by - dy, nz, origin.getYaw(), origin.getPitch());
                        }
                    }
                }
            }
        }
        return null;
    }

    private static boolean isSafeSpot(World world, int x, int y, int z) {
        if (y < world.getMinHeight() + 1 || y > world.getMaxHeight() - 2) {
            return false;
        }
        Block floor = world.getBlockAt(x, y - 1, z);
        Block feet = world.getBlockAt(x, y, z);
        Block head = world.getBlockAt(x, y + 1, z);
        if (!floor.getType().isSolid() || HAZARDOUS_MATERIALS.contains(floor.getType())) {
            return false;
        }
        if (!isPassableBlock(feet) || HAZARDOUS_MATERIALS.contains(feet.getType())) {
            return false;
        }
        return isPassableBlock(head) && !HAZARDOUS_MATERIALS.contains(head.getType());
    }

    private static boolean isPassableBlock(Block block) {
        Material type = block.getType();
        if (type.isAir()) {
            return true;
        }
        try {
            return block.isPassable();
        } catch (RuntimeException ex) {
            return !type.isSolid();
        }
    }

    private static Location centeredAt(World world, int x, int y, int z, float yaw, float pitch) {
        return new Location(world, x + 0.5, y, z + 0.5, yaw, pitch);
    }

    private void handleLocateRequest(CrossServerMessage msg) {
        String queryId = msg.getString("queryId");
        UUID targetUuid = msg.getUuid("targetUuid");
        if (queryId == null || targetUuid == null) {
            return;
        }
        Player target = Bukkit.getPlayer(targetUuid);
        if (target == null || !target.isOnline()) {
            crossServer.publishTo(msg.sourceServer(), CrossServerService.CORE_MODULE, ACTION_LOCATE_RES, b -> b
                    .put("queryId", queryId)
                    .put("found", false));
            return;
        }
        scheduler.runTask(target, () -> {
            if (!target.isOnline()) {
                crossServer.publishTo(msg.sourceServer(), CrossServerService.CORE_MODULE, ACTION_LOCATE_RES, b -> b
                        .put("queryId", queryId)
                        .put("found", false));
                return;
            }
            ServerLocation loc = ServerLocation.fromBukkit(configSupplier.get().serverId(), target.getLocation());
            crossServer.publishTo(msg.sourceServer(), CrossServerService.CORE_MODULE, ACTION_LOCATE_RES, b -> b
                    .put("queryId", queryId)
                    .put("found", true)
                    .put("location", loc));
        });
    }

    private void handleLocateResponse(CrossServerMessage msg) {
        String queryId = msg.getString("queryId");
        if (queryId == null) {
            return;
        }
        CompletableFuture<Optional<ServerLocation>> future = pendingLocateQueries.remove(queryId);
        if (future == null) {
            return;
        }
        boolean found = msg.getBoolean("found", false);
        ServerLocation loc = found ? msg.getLocation("location") : null;
        future.complete(Optional.ofNullable(loc));
    }

    private void emitWarmupTick(@NotNull Player player, @NotNull WarmupSession session, int secLeft) {
        if (session.options.silent() || !player.isOnline()) {
            return;
        }
        CoreConfig.TeleportSettings tpCfg = configSupplier.get().teleport();
        CoreConfig.WarmupDisplayMode mode = tpCfg.warmupDisplay();
        renderWarmupDisplay(player, mode, secLeft);
        playConfiguredSound(player, tpCfg.sounds(), tpCfg.sounds().warmupTick());
        fireWarmupTickHooks(player, secLeft, mode, session.options.reason());
    }

    private void renderWarmupDisplay(
            @NotNull Player player,
            @NotNull CoreConfig.WarmupDisplayMode mode,
            int secLeft
    ) {
        switch (mode) {
            case ACTION_BAR -> messages.sendActionBar(player, "teleport.warmup-tick", secLeft);
            case TITLE -> messages.sendTitle(player, "teleport.warmup-title", "teleport.warmup-subtitle", 0, 25, 5, secLeft);
            case SUBTITLE -> messages.sendTitle(player, null, "teleport.warmup-tick", 0, 25, 5, secLeft);
            case CHAT -> messages.send(player, "teleport.warmup-tick", secLeft);
            case NONE -> {
                // NONE 模式下仅保留开始/取消/完成消息，不推送每秒倒计时视觉刷新
            }
        }
    }

    private static void clearWarmupDisplayIfNeeded(
            @NotNull Player player,
            @NotNull CoreConfig.WarmupDisplayMode mode
    ) {
        if (mode == CoreConfig.WarmupDisplayMode.TITLE || mode == CoreConfig.WarmupDisplayMode.SUBTITLE) {
            try {
                player.clearTitle();
            } catch (Throwable ignored) {
            }
        } else if (mode == CoreConfig.WarmupDisplayMode.ACTION_BAR) {
            try {
                player.sendActionBar(Component.empty());
            } catch (Throwable ignored) {
            }
        }
    }

    private static void playConfiguredSound(
            @NotNull Player player,
            @NotNull CoreConfig.TeleportSounds sounds,
            @NotNull CoreConfig.SoundSpec spec
    ) {
        if (!sounds.enabled() || !spec.isPlayable()) {
            return;
        }
        SoundEffects.play(player, spec);
    }

    private void fireWarmupTickHooks(
            @NotNull Player player,
            int secLeft,
            @NotNull CoreConfig.WarmupDisplayMode mode,
            @Nullable String reason
    ) {
        for (WarmupTickHook hook : warmupTickHooks) {
            try {
                hook.onWarmupTick(player, secLeft, mode, reason);
            } catch (Throwable ex) {
                logger.log(Level.WARNING, "执行 WarmupTickHook 异常", ex);
            }
        }
    }

    private void firePreHooks(Player player, ServerLocation from, ServerLocation to, @Nullable String reason) {
        for (PreTeleportHook hook : preHooks) {
            try {
                hook.beforeTeleport(player, from, to, reason);
            } catch (Throwable ex) {
                logger.log(Level.WARNING, "执行 PreTeleportHook 异常", ex);
            }
        }
    }

    private void firePostHooks(Player player, ServerLocation to, @Nullable String reason) {
        for (PostTeleportHook hook : postHooks) {
            try {
                hook.afterTeleport(player, to, reason);
            } catch (Throwable ex) {
                logger.log(Level.WARNING, "执行 PostTeleportHook 异常", ex);
            }
        }
    }

    private static boolean hasMoved(@Nullable Location origin, @NotNull Location current) {
        if (origin == null || origin.getWorld() == null || current.getWorld() == null) {
            return false;
        }
        if (!origin.getWorld().equals(current.getWorld())) {
            return true;
        }
        double dx = origin.getX() - current.getX();
        double dy = origin.getY() - current.getY();
        double dz = origin.getZ() - current.getZ();
        return (dx * dx + dy * dy + dz * dz) > MOVE_CANCEL_DISTANCE_SQ;
    }

    /**
     * 会话安全的入服重定向保护句柄（基于对象引用移除，防止玩家瞬断重连时旧异步回调误清会话）。
     */
    public final class JoinRedirectHandle {
        private final UUID playerUuid;
        private final CompletableFuture<Boolean> settlementFuture = new CompletableFuture<>();
        private final AtomicBoolean closed = new AtomicBoolean(false);
        private volatile boolean inProgress;

        private JoinRedirectHandle(@NotNull UUID playerUuid) {
            this.playerUuid = playerUuid;
        }

        @NotNull
        public UUID playerUuid() {
            return playerUuid;
        }

        public boolean isInProgress() {
            return inProgress;
        }

        public boolean isClosed() {
            return closed.get();
        }

        /** 确认进入延迟/异步重定向迁移阶段，保持保护窗口打开直至传送完成或失败/退出。 */
        public void markInProgress() {
            if (!closed.get()) {
                this.inProgress = true;
            }
        }

        /** 结束入服重定向窗口：{@code redirected=true} 表示已成功落地至目标位置；{@code false} 表示未重定向或失败。 */
        public void finish(boolean redirected) {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            joinRedirects.remove(playerUuid, this);
            settlementFuture.complete(redirected);
        }

        /**
         * 标记已成功触发跨服切服：通知本服登录等待方重定向已生效，同时保留 {@link #isJoinRedirecting(UUID)} 为 {@code true}
         * 直至代理断开触发 {@code PlayerQuitEvent} 清理，杜绝切服瞬间把途经默认世界坐标覆盖进历史记录。
         */
        public void finishCrossServerTransfer() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            this.inProgress = true;
            settlementFuture.complete(Boolean.TRUE);
            try {
                scheduler.runLaterAsync(() -> joinRedirects.remove(playerUuid, this), 200L);
            } catch (RuntimeException ignored) {
                joinRedirects.remove(playerUuid, this);
            }
        }
    }

    private static final class WarmupSession {
        final Player player;
        final ServerLocation destination;
        final TeleportOptions options;
        final boolean cancelOnMove;
        final boolean cancelOnDamage;
        final CompletableFuture<TeleportResult> future;
        int remainingTicks;
        int lastDisplayedSecond;
        Location origin;
        private volatile boolean cancelled;
        private volatile UniversalTask task;

        WarmupSession(
                Player player,
                ServerLocation destination,
                TeleportOptions options,
                int totalTicks,
                boolean cancelOnMove,
                boolean cancelOnDamage,
                CompletableFuture<TeleportResult> future
        ) {
            this.player = player;
            this.destination = destination;
            this.options = options;
            this.remainingTicks = totalTicks;
            this.lastDisplayedSecond = (totalTicks + 19) / 20;
            this.cancelOnMove = cancelOnMove;
            this.cancelOnDamage = cancelOnDamage;
            this.future = future;
        }

        void assignTask(@NotNull UniversalTask newTask) {
            this.task = newTask;
            if (cancelled) {
                cancelTask();
            }
        }

        void cancelTask() {
            cancelled = true;
            UniversalTask t = task;
            task = null;
            if (t != null) {
                t.cancel();
            }
        }
    }
}
