package cn.yvmou.yess.module.teleport;

import cn.yvmou.ylib.command.args.Argument;
import cn.yvmou.ylib.command.context.CommandContext;
import cn.yvmou.ylib.command.exception.CommandParseException;
import cn.yvmou.ylib.command.tree.CommandNode;
import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.event.RespawnContext;
import cn.yvmou.ylib.event.RespawnSubscription;
import cn.yvmou.ylib.module.ModuleContext;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.EssModule;
import cn.yvmou.yess.core.ModuleIds;
import cn.yvmou.yess.core.ServerLocation;
import cn.yvmou.yess.sync.CrossServerMessage;
import cn.yvmou.yess.sync.CrossServerTeleportService;
import cn.yvmou.yess.sync.NetworkPlayer;
import cn.yvmou.yess.sync.TeleportOptions;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * {@code teleport} 模块 — 通用跨服传送工具集（/tp、/tphere、/tppos、/top、/back、/rtp），
 * 支持每个子命令独立开关控制。
 */
public final class TeleportModule extends EssModule implements Listener {

    public static final String PERM_TP = "yess.teleport.tp";
    public static final String PERM_TPHERE = "yess.teleport.tphere";
    public static final String PERM_TPPOS = "yess.teleport.tppos";
    public static final String PERM_TOP = "yess.teleport.top";
    public static final String PERM_BACK = "yess.teleport.back";
    public static final String PERM_BACK_DEATH = "yess.teleport.back.death";
    public static final String PERM_BACK_BYPASS_WARMUP = "yess.teleport.back.bypass-warmup";
    public static final String PERM_BACK_BYPASS_COOLDOWN = "yess.teleport.back.bypass-cooldown";
    public static final String PERM_RTP = "yess.teleport.rtp";
    public static final String PERM_RTP_BYPASS_WARMUP = "yess.teleport.rtp.bypass-warmup";
    public static final String PERM_RTP_BYPASS_COOLDOWN = "yess.teleport.rtp.bypass-cooldown";

    public static final String ACTION_REMOTE_TP_LOC = "remote_tp_loc";
    public static final String ACTION_REMOTE_TP_PLAYER = "remote_tp_player";
    public static final String ACTION_BACK_SYNC = "back_sync";
    public static final String ACTION_DEATH_BACK_SYNC = "death_back_sync";

    private BackLocationRepository backRepository;
    private final Map<UUID, BackLocationRecord> backCache = new ConcurrentHashMap<>();
    private final Map<UUID, BackLocationRecord> deathBackCache = new ConcurrentHashMap<>();
    private final Map<UUID, ServerLocation> pendingDeathPrompts = new ConcurrentHashMap<>();
    private final Map<UUID, Long> backCooldowns = new ConcurrentHashMap<>();
    private final Map<UUID, Long> rtpCooldowns = new ConcurrentHashMap<>();
    private final Set<UUID> activeRtpSearches = ConcurrentHashMap.newKeySet();

    private volatile AutoCloseable backPreTeleportHook;
    private volatile RespawnSubscription backDeathRespawnSub;

    public TeleportModule(@NotNull YEssPlugin plugin) {
        super(plugin, ModuleIds.TELEPORT, "通用传送工具", "跨服传送与返回工具集（/tp、/tphere、/tppos、/top、/back、/rtp）");
    }

    @Override
    protected void initSchema(@NotNull Database database) throws Exception {
        BackLocationRepository.migrate(migration(), database);
    }

    @Override
    protected void onModuleEnable(@NotNull ModuleContext context) {
        this.backRepository = new BackLocationRepository(storage());
        this.backCache.clear();
        this.deathBackCache.clear();
        this.pendingDeathPrompts.clear();
        this.backCooldowns.clear();
        this.rtpCooldowns.clear();
        this.activeRtpSearches.clear();
        this.backPreTeleportHook = null;
        this.backDeathRespawnSub = null;

        context.registerListener(this);
        syncSubFeatures(context);

        subscribeCrossServer(ACTION_REMOTE_TP_LOC, this::handleRemoteTpLocation);
        subscribeCrossServer(ACTION_REMOTE_TP_PLAYER, this::handleRemoteTpPlayer);
        subscribeCrossServer(ACTION_BACK_SYNC, this::handleRemoteBackSync);
        subscribeCrossServer(ACTION_DEATH_BACK_SYNC, this::handleRemoteDeathBackSync);
    }

    @Override
    protected void onModuleReload() {
        syncSubFeatures(requireContext());
    }

    @Override
    protected void onModuleDisable() {
        closeBackHook();
        closeDeathRespawnSub();
        backCache.clear();
        deathBackCache.clear();
        pendingDeathPrompts.clear();
        backCooldowns.clear();
        rtpCooldowns.clear();
        activeRtpSearches.clear();
    }

    // ==================== 公开访问（供单测与扩展） ====================

    @NotNull
    public BackLocationRepository backRepository() {
        return backRepository;
    }

    public boolean isFeatureEnabled(@NotNull String featureKey) {
        return moduleConfig().getBoolean("features." + featureKey, true);
    }

    public boolean isRtpWorldAllowed(@NotNull String worldName) {
        List<String> whitelist = moduleConfig().getStringList("rtp.world-whitelist");
        if (!whitelist.isEmpty()) {
            boolean matched = false;
            for (String w : whitelist) {
                if (w != null && w.equalsIgnoreCase(worldName)) {
                    matched = true;
                    break;
                }
            }
            if (!matched) {
                return false;
            }
        }
        List<String> blacklist = moduleConfig().getStringList("rtp.world-blacklist");
        for (String w : blacklist) {
            if (w != null && w.equalsIgnoreCase(worldName)) {
                return false;
            }
        }
        return true;
    }

    // ==================== 子开关同步 ====================

    private void syncSubFeatures(@NotNull ModuleContext context) {
        syncCommand(context, "tp", isFeatureEnabled("tp"), this::buildTpCommand);
        syncCommand(context, "tphere", isFeatureEnabled("tphere"), this::buildTpHereCommand);
        syncCommand(context, "tppos", isFeatureEnabled("tppos"), this::buildTpPosCommand);
        syncCommand(context, "top", isFeatureEnabled("top"), this::buildTopCommand);
        syncCommand(context, "back", isFeatureEnabled("back"), this::buildBackCommand);
        syncCommand(context, "rtp", isFeatureEnabled("rtp"), this::buildRtpCommand);

        if (isFeatureEnabled("back")) {
            if (backPreTeleportHook == null) {
                backPreTeleportHook = registerPreTeleportHook(this::onBeforeTeleportRecordBack);
            }
            if (backDeathRespawnSub == null) {
                backDeathRespawnSub = onPostRespawn(EventPriority.MONITOR, this::handleDeathPostRespawn);
            }
        } else {
            closeBackHook();
            closeDeathRespawnSub();
            pendingDeathPrompts.clear();
        }
    }

    private void syncCommand(
            @NotNull ModuleContext context,
            @NotNull String cmdName,
            boolean shouldEnable,
            @NotNull java.util.function.Supplier<CommandNode> builder
    ) {
        boolean registered = context.getRegisteredCommands().contains(cmdName);
        if (shouldEnable && !registered) {
            context.registerCommand(builder.get());
        } else if (!shouldEnable && registered) {
            context.unregisterCommand(cmdName);
        }
    }

    private void closeBackHook() {
        AutoCloseable hook = backPreTeleportHook;
        backPreTeleportHook = null;
        if (hook != null) {
            try {
                hook.close();
            } catch (Exception ignored) {
            }
        }
    }

    private void closeDeathRespawnSub() {
        RespawnSubscription sub = backDeathRespawnSub;
        backDeathRespawnSub = null;
        if (sub != null) {
            try {
                sub.unregister();
            } catch (Exception ignored) {
            }
        }
    }

    // ==================== 命令构建 ====================

    private CommandNode buildTpCommand() {
        Argument<String> targetArg = Argument.string("target")
                .suggests((sender, ctx, current) -> networkPlayers().matchOnlinePlayerNames(current));
        Argument<String> destArg = Argument.string("destPlayer")
                .suggests((sender, ctx, current) -> networkPlayers().matchOnlinePlayerNames(current));

        return CommandNode.literal("tp")
                .description("传送至目标玩家或将指定玩家传送至另一玩家身边")
                .permission(PERM_TP)
                .permissionDefault("op")
                .then(CommandNode.argument(targetArg)
                        .permission(PERM_TP)
                        .executes(this::handleTpSelf)
                        .then(CommandNode.argument(destArg)
                                .permission(PERM_TP)
                                .executes(this::handleTpOtherToOther)));
    }

    private CommandNode buildTpHereCommand() {
        Argument<String> playerArg = Argument.string("player")
                .suggests((sender, ctx, current) -> networkPlayers().matchOnlinePlayerNames(current));

        return CommandNode.literal("tphere")
                .aliases("s")
                .description("将指定玩家（支持跨服）传送至你身边")
                .permission(PERM_TPHERE)
                .permissionDefault("op")
                .then(CommandNode.argument(playerArg)
                        .permission(PERM_TPHERE)
                        .executes(this::handleTpHere));
    }

    private CommandNode buildTpPosCommand() {
        Argument<String> xArg = coordArgument("x");
        Argument<String> yArg = coordArgument("y");
        Argument<String> zArg = coordArgument("z");
        Argument<World> worldArg = Argument.world("world");

        return CommandNode.literal("tppos")
                .description("传送至指定精确坐标")
                .permission(PERM_TPPOS)
                .permissionDefault("op")
                .then(CommandNode.argument(xArg)
                        .then(CommandNode.argument(yArg)
                                .then(CommandNode.argument(zArg)
                                        .executes(this::handleTpPos)
                                        .then(CommandNode.argument(worldArg)
                                                .executes(this::handleTpPos)))));
    }

    private CommandNode buildTopCommand() {
        return CommandNode.literal("top")
                .description("安全传送至当前位置正上方的最高方块")
                .permission(PERM_TOP)
                .permissionDefault("op")
                .executes(this::handleTop);
    }

    private CommandNode buildBackCommand() {
        return CommandNode.literal("back")
                .description("返回上一次传送前的位置或死亡地点（支持跨服）")
                .permission(PERM_BACK)
                .permissionDefault("true")
                .executes(this::handleBack)
                .then(CommandNode.literal("death")
                        .aliases("d")
                        .description("返回最近一次死亡地点（不被普通传送覆盖）")
                        .permission(PERM_BACK)
                        .executes(this::handleBackDeath));
    }

    private CommandNode buildRtpCommand() {
        Argument<String> worldArg = Argument.string("world")
                .suggests((sender, ctx, current) -> suggestAllowedRtpWorlds(current));

        return CommandNode.literal("rtp")
                .aliases("wild", "wilderness")
                .description("异步探测安全落点并随机传送")
                .permission(PERM_RTP)
                .permissionDefault("true")
                .executes(this::handleRtp)
                .then(CommandNode.argument(worldArg)
                        .permission(PERM_RTP)
                        .executes(this::handleRtp));
    }

    // ==================== /tp 与 /tphere ====================

    private void handleTpSelf(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        String targetInput = ctx.getRequired("target");
        ResolvedOnlineTarget target = resolveOnlineTarget(targetInput);
        if (target == null) {
            sendCore(player, "common.player-offline", targetInput);
            return;
        }
        if (target.uuid().equals(player.getUniqueId())) {
            send(player, "tp.cannot-self");
            return;
        }
        if (!target.server().equalsIgnoreCase(serverId()) && !crossServer().isEnabled()) {
            sendCore(player, "teleport.cross-server-unavailable", target.server());
            return;
        }
        teleportService().teleportToPlayer(player, target.uuid(), TeleportOptions.instant("tp", true))
                .whenComplete((res, err) -> {
                    if (err == null && (res == CrossServerTeleportService.TeleportResult.SUCCESS
                            || res == CrossServerTeleportService.TeleportResult.TRANSFERRED_CROSS_SERVER)) {
                        notifySenderSafe(player, "tp.self-success", target.name());
                    } else if (res == CrossServerTeleportService.TeleportResult.TARGET_OFFLINE) {
                        notifySenderCoreSafe(player, "common.player-offline", target.name());
                    }
                });
    }

    private void handleTpOtherToOther(CommandSender sender, CommandContext ctx) {
        if (!requirePermission(sender, PERM_TP)) {
            return;
        }
        String targetInput = ctx.getRequired("target");
        String destInput = ctx.getRequired("destPlayer");

        ResolvedOnlineTarget subject = resolveOnlineTarget(targetInput);
        if (subject == null) {
            sendCore(sender, "common.player-offline", targetInput);
            return;
        }
        ResolvedOnlineTarget dest = resolveOnlineTarget(destInput);
        if (dest == null) {
            sendCore(sender, "common.player-offline", destInput);
            return;
        }
        if (subject.uuid().equals(dest.uuid())) {
            send(sender, "tp.cannot-self");
            return;
        }

        if (subject.localPlayer() != null) {
            Player localSubject = subject.localPlayer();
            if (!dest.server().equalsIgnoreCase(serverId()) && !crossServer().isEnabled()) {
                sendCore(sender, "teleport.cross-server-unavailable", dest.server());
                return;
            }
            teleportService().teleportToPlayer(localSubject, dest.uuid(), TeleportOptions.instant("tp:others", localSubject.equals(sender)))
                    .whenComplete((res, err) -> {
                        if (err == null && (res == CrossServerTeleportService.TeleportResult.SUCCESS
                                || res == CrossServerTeleportService.TeleportResult.TRANSFERRED_CROSS_SERVER)) {
                            notifySenderSafe(sender, "tp.other-success", subject.name(), dest.name());
                        }
                    });
            return;
        }

        // subject 在远端服
        if (!crossServer().isEnabled()) {
            sendCore(sender, "teleport.cross-server-unavailable", subject.server());
            return;
        }
        if (dest.localPlayer() != null) {
            Player localDest = dest.localPlayer();
            requireContext().runTask(localDest, () -> {
                if (!localDest.isOnline()) {
                    notifySenderCoreSafe(sender, "common.player-offline", dest.name());
                    return;
                }
                ServerLocation destLoc = ServerLocation.fromBukkit(serverId(), localDest.getLocation());
                publishCrossServerTo(subject.server(), ACTION_REMOTE_TP_LOC, b -> b
                        .put("targetUuid", subject.uuid())
                        .put("destination", destLoc)
                        .put("actorName", sender.getName())
                        .put("reason", "tp:others"));
                notifySenderSafe(sender, "tp.other-success", subject.name(), dest.name());
            });
            return;
        }

        publishCrossServerTo(subject.server(), ACTION_REMOTE_TP_PLAYER, b -> b
                .put("targetUuid", subject.uuid())
                .put("destUuid", dest.uuid())
                .put("destName", dest.name())
                .put("actorName", sender.getName())
                .put("reason", "tp:others"));
        send(sender, "tp.other-success", subject.name(), dest.name());
    }

    private void handleTpHere(CommandSender sender, CommandContext ctx) {
        Player actor = requirePlayer(sender);
        if (actor == null) {
            return;
        }
        String targetInput = ctx.getRequired("player");
        ResolvedOnlineTarget target = resolveOnlineTarget(targetInput);
        if (target == null) {
            sendCore(actor, "common.player-offline", targetInput);
            return;
        }
        if (target.uuid().equals(actor.getUniqueId())) {
            send(actor, "tp.cannot-self");
            return;
        }

        requireContext().runTask(actor, () -> {
            if (!actor.isOnline()) {
                return;
            }
            ServerLocation actorLoc = ServerLocation.fromBukkit(serverId(), actor.getLocation());
            if (target.localPlayer() != null) {
                Player localTarget = target.localPlayer();
                teleportService().teleport(localTarget, actorLoc, TeleportOptions.instant("tphere", true))
                        .whenComplete((res, err) -> {
                            if (err == null && (res == CrossServerTeleportService.TeleportResult.SUCCESS
                                    || res == CrossServerTeleportService.TeleportResult.TRANSFERRED_CROSS_SERVER)) {
                                notifySenderSafe(actor, "tphere.sender-success", localTarget.getName());
                                requireContext().runTask(localTarget, () -> {
                                    if (localTarget.isOnline()) {
                                        send(localTarget, "tphere.target-notified", actor.getName());
                                    }
                                });
                            }
                        });
                return;
            }

            if (!crossServer().isEnabled()) {
                sendCore(actor, "teleport.cross-server-unavailable", target.server());
                return;
            }
            publishCrossServerTo(target.server(), ACTION_REMOTE_TP_LOC, b -> b
                    .put("targetUuid", target.uuid())
                    .put("destination", actorLoc)
                    .put("actorName", actor.getName())
                    .put("reason", "tphere"));
            send(actor, "tphere.sender-success", target.name());
        });
    }

    // ==================== /tppos 与 /top ====================

    private void handleTpPos(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        String rawX = ctx.getRequired("x");
        String rawY = ctx.getRequired("y");
        String rawZ = ctx.getRequired("z");
        World explicitWorld = ctx.get("world");

        requireContext().runTask(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            Location base = player.getLocation();
            World world = explicitWorld != null ? explicitWorld : base.getWorld();
            if (world == null) {
                sendCore(player, "teleport.failed");
                return;
            }
            double x;
            double y;
            double z;
            try {
                x = parseCoordinate(rawX, base.getX());
                y = parseCoordinate(rawY, base.getY());
                z = parseCoordinate(rawZ, base.getZ());
            } catch (NumberFormatException ex) {
                sendCore(player, "common.invalid-number", ex.getMessage());
                return;
            }
            ServerLocation dest = new ServerLocation(serverId(), world.getName(), x, y, z, base.getYaw(), base.getPitch());
            boolean safeCheck = moduleConfig().getBoolean("tppos.safe-location", false);
            TeleportOptions opts = TeleportOptions.builder()
                    .warmupSeconds(0)
                    .bypassWarmup(true)
                    .safeLocation(safeCheck)
                    .suppressSuccessMessage(true)
                    .reason("tppos")
                    .build();
            teleportService().teleport(player, dest, opts).whenComplete((res, err) -> {
                if (err == null && res == CrossServerTeleportService.TeleportResult.SUCCESS) {
                    notifySenderSafe(player, "tppos.success", dest.formatCoords());
                }
            });
        });
    }

    private void handleTop(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        requireContext().runTask(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            Location current = player.getLocation();
            World world = current.getWorld();
            if (world == null) {
                sendCore(player, "teleport.failed");
                return;
            }
            int bx = current.getBlockX();
            int bz = current.getBlockZ();
            int minY = world.getMinHeight() + 1;
            int maxY = world.getMaxHeight() - 2;
            Location topSpot = SafeRandomTeleportFinder.findSafeYAtColumn(world, bx, bz, minY, maxY, false);
            if (topSpot == null) {
                send(player, "top.no-safe-spot");
                return;
            }
            topSpot.setYaw(current.getYaw());
            topSpot.setPitch(current.getPitch());
            ServerLocation dest = ServerLocation.fromBukkit(serverId(), topSpot);
            TeleportOptions opts = TeleportOptions.builder()
                    .warmupSeconds(0)
                    .bypassWarmup(true)
                    .safeLocation(false)
                    .suppressSuccessMessage(true)
                    .reason("top")
                    .build();
            teleportService().teleport(player, dest, opts).whenComplete((res, err) -> {
                if (err == null && res == CrossServerTeleportService.TeleportResult.SUCCESS) {
                    notifySenderSafe(player, "top.success", topSpot.getBlockY());
                }
            });
        });
    }

    // ==================== /back 与自动位置记录 ====================

    private void onBeforeTeleportRecordBack(
            @NotNull Player player,
            @NotNull ServerLocation from,
            @NotNull ServerLocation to,
            @Nullable String reason
    ) {
        if (!isFeatureEnabled("back")) {
            return;
        }
        if (reason != null) {
            if (CrossServerTeleportService.isSpawnJoinReason(reason) || reason.startsWith("spawn:respawn")) {
                return;
            }
            if ("back".equalsIgnoreCase(reason) && !moduleConfig().getBoolean("back.record-on-back", true)) {
                return;
            }
        }
        saveBackLocationAsync(player.getUniqueId(), from, BackLocationRecord.REASON_TELEPORT);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerDeath(PlayerDeathEvent event) {
        if (!isFeatureEnabled("back") || !moduleConfig().getBoolean("back.record-on-death", true)) {
            return;
        }
        Player player = event.getEntity();
        Location deathLoc = player.getLocation();
        if (deathLoc.getWorld() == null) {
            return;
        }
        ServerLocation serverLoc = ServerLocation.fromBukkit(serverId(), deathLoc);
        saveBackLocationAsync(player.getUniqueId(), serverLoc, BackLocationRecord.REASON_DEATH);
        saveDeathLocationAsync(player.getUniqueId(), serverLoc);

        if (!isDeathNotifyEnabled() || !canBackToDeath(player)) {
            pendingDeathPrompts.remove(player.getUniqueId());
            return;
        }
        if (isNotifyOnDeath()) {
            pendingDeathPrompts.remove(player.getUniqueId());
            sendDeathBackPrompt(player, serverLoc);
        } else {
            pendingDeathPrompts.put(player.getUniqueId(), serverLoc);
        }
    }

    private void handleDeathPostRespawn(@NotNull RespawnContext ctx) {
        Player player = ctx.getPlayer();
        ServerLocation deathLoc = pendingDeathPrompts.remove(player.getUniqueId());
        if (deathLoc == null) {
            return;
        }
        if (!isEnabled() || !isFeatureEnabled("back") || !isDeathNotifyEnabled() || !canBackToDeath(player)) {
            return;
        }
        ModuleContext mc = getContext();
        if (mc == null) {
            return;
        }
        long delayTicks = Math.max(0L, moduleConfig().getLong("back.death-notify.delay-ticks", 1L));
        Runnable task = () -> {
            if (!player.isOnline() || !isEnabled() || !isFeatureEnabled("back")
                    || !isDeathNotifyEnabled() || !canBackToDeath(player)) {
                return;
            }
            sendDeathBackPrompt(player, deathLoc);
        };
        if (delayTicks == 0L) {
            mc.runTask(player, task);
        } else {
            mc.runLater(player, task, delayTicks);
        }
    }

    private boolean isDeathNotifyEnabled() {
        return moduleConfig().getBoolean("back.death-notify.enabled", true);
    }

    private boolean isNotifyOnDeath() {
        String raw = moduleConfig().getString("back.death-notify.timing", "ON_RESPAWN");
        return raw != null && "ON_DEATH".equalsIgnoreCase(raw.trim());
    }

    private boolean canBackToDeath(@NotNull Player player) {
        if (!hasPermission(player, PERM_BACK)) {
            return false;
        }
        if (moduleConfig().getBoolean("back.require-death-permission", true)
                && !hasPermission(player, PERM_BACK_DEATH)) {
            return false;
        }
        return true;
    }

    private void sendDeathBackPrompt(@NotNull Player player, @NotNull ServerLocation deathLoc) {
        send(player, "back.death-prompt",
                deathLoc.world(),
                (int) Math.floor(deathLoc.x()),
                (int) Math.floor(deathLoc.y()),
                (int) Math.floor(deathLoc.z()),
                "/back death");
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        pendingDeathPrompts.remove(uuid);
        backCooldowns.remove(uuid);
        rtpCooldowns.remove(uuid);
        activeRtpSearches.remove(uuid);
    }

    private void saveBackLocationAsync(@NotNull UUID playerUuid, @NotNull ServerLocation location, @NotNull String reason) {
        long now = System.currentTimeMillis();
        BackLocationRecord record = new BackLocationRecord(playerUuid, location, reason, now);
        backCache.put(playerUuid, record);
        backRepository.upsertAsync(record).whenComplete((ignored, err) -> {
            if (err != null) {
                plugin().getLogger().log(Level.WARNING, "异步保存 /back 返回点失败: " + playerUuid, err);
                return;
            }
            publishCrossServer(ACTION_BACK_SYNC, b -> b
                    .put("playerUuid", playerUuid)
                    .put("location", location)
                    .put("reason", reason)
                    .put("updatedAt", now));
        });
    }

    private void saveDeathLocationAsync(@NotNull UUID playerUuid, @NotNull ServerLocation location) {
        long now = System.currentTimeMillis();
        BackLocationRecord record = new BackLocationRecord(playerUuid, location, BackLocationRecord.REASON_DEATH, now);
        deathBackCache.put(playerUuid, record);
        backRepository.upsertDeathAsync(record).whenComplete((ignored, err) -> {
            if (err != null) {
                plugin().getLogger().log(Level.WARNING, "异步保存独立死亡返回点失败: " + playerUuid, err);
                return;
            }
            publishCrossServer(ACTION_DEATH_BACK_SYNC, b -> b
                    .put("playerUuid", playerUuid)
                    .put("location", location)
                    .put("updatedAt", now));
        });
    }

    private void handleBack(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        long remaining = getRemainingCooldownSeconds(player, backCooldowns,
                PERM_BACK_BYPASS_COOLDOWN, "back.cooldown-seconds");
        if (remaining > 0) {
            send(player, "back.cooldown", remaining);
            return;
        }

        UUID uuid = player.getUniqueId();
        ModuleContext mc = requireContext();
        BackLocationRecord cached = backCache.get(uuid);
        if (cached != null) {
            executeBackTeleport(player, cached);
            return;
        }
        backRepository.findByPlayerAsync(uuid).whenComplete((opt, err) -> mc.runTask(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            if (err != null) {
                sendCore(player, "common.internal-error");
                return;
            }
            if (opt == null || opt.isEmpty()) {
                send(player, "back.no-location");
                return;
            }
            BackLocationRecord rec = opt.get();
            backCache.put(uuid, rec);
            executeBackTeleport(player, rec);
        }));
    }

    private void handleBackDeath(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        long remaining = getRemainingCooldownSeconds(player, backCooldowns,
                PERM_BACK_BYPASS_COOLDOWN, "back.cooldown-seconds");
        if (remaining > 0) {
            send(player, "back.cooldown", remaining);
            return;
        }

        UUID uuid = player.getUniqueId();
        ModuleContext mc = requireContext();
        BackLocationRecord cached = deathBackCache.get(uuid);
        if (cached != null) {
            executeBackTeleport(player, cached);
            return;
        }
        backRepository.findDeathByPlayerAsync(uuid).whenComplete((opt, err) -> mc.runTask(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            if (err != null) {
                sendCore(player, "common.internal-error");
                return;
            }
            if (opt == null || opt.isEmpty()) {
                send(player, "back.no-death-location");
                return;
            }
            BackLocationRecord rec = opt.get();
            deathBackCache.put(uuid, rec);
            executeBackTeleport(player, rec);
        }));
    }

    private void executeBackTeleport(@NotNull Player player, @NotNull BackLocationRecord record) {
        if (record.isDeathLocation()
                && moduleConfig().getBoolean("back.require-death-permission", true)
                && !hasPermission(player, PERM_BACK_DEATH)) {
            send(player, "back.no-death-permission");
            return;
        }
        int warmup = moduleConfig().getInt("back.warmup-seconds", coreConfig().teleport().defaultWarmupSeconds());
        boolean cancelMove = moduleConfig().getBoolean("back.cancel-on-move", coreConfig().teleport().cancelOnMove());
        boolean cancelDamage = moduleConfig().getBoolean("back.cancel-on-damage", coreConfig().teleport().cancelOnDamage());
        boolean safe = moduleConfig().getBoolean("back.safe-location", coreConfig().teleport().safeLocationCheck());
        boolean bypassWarmup = hasPermission(player, PERM_BACK_BYPASS_WARMUP)
                || hasPermission(player, CrossServerTeleportService.PERM_BYPASS_WARMUP);

        TeleportOptions opts = TeleportOptions.builder()
                .warmupSeconds(Math.max(0, warmup))
                .cancelOnMove(cancelMove)
                .cancelOnDamage(cancelDamage)
                .safeLocation(safe)
                .bypassWarmup(bypassWarmup)
                .reason("back")
                .build();

        teleportService().teleport(player, record.location(), opts).whenComplete((res, err) -> {
            if (err == null && (res == CrossServerTeleportService.TeleportResult.SUCCESS
                    || res == CrossServerTeleportService.TeleportResult.TRANSFERRED_CROSS_SERVER)) {
                recordCooldown(player, backCooldowns, PERM_BACK_BYPASS_COOLDOWN, "back.cooldown-seconds");
            }
        });
    }

    // ==================== /rtp 异步安全随机传送 ====================

    private void handleRtp(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        long remaining = getRemainingCooldownSeconds(player, rtpCooldowns,
                PERM_RTP_BYPASS_COOLDOWN, "rtp.cooldown-seconds");
        if (remaining > 0) {
            send(player, "rtp.cooldown", remaining);
            return;
        }
        if (!activeRtpSearches.add(uuid)) {
            send(player, "rtp.already-searching");
            return;
        }

        String worldArgName = ctx.get("world");
        ModuleContext mc = requireContext();

        mc.runTask(player, () -> {
            if (!player.isOnline()) {
                activeRtpSearches.remove(uuid);
                return;
            }
            World targetWorld;
            if (worldArgName != null && !worldArgName.isBlank()) {
                targetWorld = Bukkit.getWorld(worldArgName);
                if (targetWorld == null) {
                    activeRtpSearches.remove(uuid);
                    send(player, "rtp.world-not-found", worldArgName);
                    return;
                }
            } else {
                targetWorld = player.getWorld();
            }

            if (!isRtpWorldAllowed(targetWorld.getName())) {
                activeRtpSearches.remove(uuid);
                send(player, "rtp.world-disabled", targetWorld.getName());
                return;
            }

            double centerX = moduleConfig().getDouble("rtp.center-x", 0.0);
            double centerZ = moduleConfig().getDouble("rtp.center-z", 0.0);
            if (moduleConfig().getBoolean("rtp.use-world-spawn-center", true)) {
                Location spawn = targetWorld.getSpawnLocation();
                centerX = spawn.getX();
                centerZ = spawn.getZ();
            }
            SafeRandomTeleportFinder.SearchOptions searchOpts = new SafeRandomTeleportFinder.SearchOptions(
                    moduleConfig().getInt("rtp.min-radius", 100),
                    moduleConfig().getInt("rtp.max-radius", 2500),
                    centerX,
                    centerZ,
                    moduleConfig().getBoolean("rtp.respect-world-border", true),
                    moduleConfig().getInt("rtp.max-attempts", 12),
                    moduleConfig().getInt("rtp.min-y", targetWorld.getMinHeight() + 2),
                    moduleConfig().getInt("rtp.max-y", targetWorld.getMaxHeight() - 4),
                    moduleConfig().getBoolean("rtp.avoid-leaves", true)
            );

            send(player, "rtp.searching", targetWorld.getName());
            SafeRandomTeleportFinder.findSafeLocationAsync(mc, targetWorld, searchOpts).whenComplete((optLoc, err) -> {
                activeRtpSearches.remove(uuid);
                if (err != null || optLoc == null || optLoc.isEmpty()) {
                    mc.runTask(player, () -> {
                        if (player.isOnline()) {
                            send(player, "rtp.failed");
                        }
                    });
                    return;
                }
                Location safe = optLoc.get();
                mc.runTask(player, () -> {
                    if (!player.isOnline()) {
                        return;
                    }
                    safe.setYaw(player.getLocation().getYaw());
                    safe.setPitch(player.getLocation().getPitch());
                    int warmup = moduleConfig().getInt("rtp.warmup-seconds", coreConfig().teleport().defaultWarmupSeconds());
                    boolean cancelMove = moduleConfig().getBoolean("rtp.cancel-on-move", coreConfig().teleport().cancelOnMove());
                    boolean cancelDamage = moduleConfig().getBoolean("rtp.cancel-on-damage", coreConfig().teleport().cancelOnDamage());
                    boolean bypassWarmup = hasPermission(player, PERM_RTP_BYPASS_WARMUP)
                            || hasPermission(player, CrossServerTeleportService.PERM_BYPASS_WARMUP);
                    TeleportOptions tpOpts = TeleportOptions.builder()
                            .warmupSeconds(Math.max(0, warmup))
                            .cancelOnMove(cancelMove)
                            .cancelOnDamage(cancelDamage)
                            .safeLocation(false)
                            .bypassWarmup(bypassWarmup)
                            .suppressSuccessMessage(true)
                            .reason("rtp")
                            .build();

                    teleportService().teleport(player, safe, tpOpts).whenComplete((res, tpErr) -> {
                        if (tpErr == null && res == CrossServerTeleportService.TeleportResult.SUCCESS) {
                            recordCooldown(player, rtpCooldowns, PERM_RTP_BYPASS_COOLDOWN, "rtp.cooldown-seconds");
                            notifySenderSafe(player, "rtp.success",
                                    targetWorld.getName(), safe.getBlockX(), safe.getBlockY(), safe.getBlockZ());
                        }
                    });
                });
            });
        });
    }

    // ==================== 跨服同步与远端传送执行 ====================

    private void handleRemoteTpLocation(CrossServerMessage msg) {
        UUID targetUuid = msg.getUuid("targetUuid");
        ServerLocation dest = msg.getLocation("destination");
        String actorName = msg.getString("actorName", "Console");
        String reason = msg.getString("reason", "tphere");
        if (targetUuid == null || dest == null) {
            return;
        }
        Player target = Bukkit.getPlayer(targetUuid);
        if (target == null || !target.isOnline()) {
            return;
        }
        requireContext().runTask(target, () -> {
            if (!target.isOnline()) {
                return;
            }
            boolean isTpHere = "tphere".equalsIgnoreCase(reason);
            teleportService().teleport(target, dest, TeleportOptions.instant(reason, isTpHere))
                    .whenComplete((res, err) -> {
                        if (isTpHere && err == null && (res == CrossServerTeleportService.TeleportResult.SUCCESS
                                || res == CrossServerTeleportService.TeleportResult.TRANSFERRED_CROSS_SERVER)) {
                            notifySenderSafe(target, "tphere.target-notified", actorName);
                        }
                    });
        });
    }

    private void handleRemoteTpPlayer(CrossServerMessage msg) {
        UUID targetUuid = msg.getUuid("targetUuid");
        UUID destUuid = msg.getUuid("destUuid");
        String reason = msg.getString("reason", "tp:others");
        if (targetUuid == null || destUuid == null) {
            return;
        }
        Player target = Bukkit.getPlayer(targetUuid);
        if (target == null || !target.isOnline()) {
            return;
        }
        teleportService().teleportToPlayer(target, destUuid, TeleportOptions.instant(reason));
    }

    private void handleRemoteBackSync(CrossServerMessage msg) {
        UUID playerUuid = msg.getUuid("playerUuid");
        ServerLocation loc = msg.getLocation("location");
        String reason = msg.getString("reason", BackLocationRecord.REASON_TELEPORT);
        long updatedAt = msg.getLong("updatedAt", System.currentTimeMillis());
        if (playerUuid == null || loc == null) {
            return;
        }
        BackLocationRecord incoming = new BackLocationRecord(playerUuid, loc, reason, updatedAt);
        backCache.compute(playerUuid, (id, existing) ->
                (existing == null || incoming.updatedAt() >= existing.updatedAt()) ? incoming : existing);
    }

    private void handleRemoteDeathBackSync(CrossServerMessage msg) {
        UUID playerUuid = msg.getUuid("playerUuid");
        ServerLocation loc = msg.getLocation("location");
        long updatedAt = msg.getLong("updatedAt", System.currentTimeMillis());
        if (playerUuid == null || loc == null) {
            return;
        }
        BackLocationRecord incoming = new BackLocationRecord(playerUuid, loc, BackLocationRecord.REASON_DEATH, updatedAt);
        deathBackCache.compute(playerUuid, (id, existing) ->
                (existing == null || incoming.updatedAt() >= existing.updatedAt()) ? incoming : existing);
    }

    // ==================== 辅助工具 ====================

    private Argument<String> coordArgument(@NotNull String name) {
        return Argument.custom(name, (sender, input) -> {
            if (input == null || input.isBlank()) {
                throw new CommandParseException("坐标不能为空");
            }
            String s = input.trim();
            if (s.equals("~")) {
                return s;
            }
            String num = s.startsWith("~") ? s.substring(1) : s;
            try {
                Double.parseDouble(num);
            } catch (NumberFormatException ex) {
                throw new CommandParseException("无效的坐标: " + input);
            }
            return s;
        }).suggests((sender, ctx, current) -> List.of("~"));
    }

    static double parseCoordinate(@NotNull String token, double baseValue) {
        String s = token.trim();
        if (s.equals("~")) {
            return baseValue;
        }
        if (s.startsWith("~")) {
            return baseValue + Double.parseDouble(s.substring(1));
        }
        return Double.parseDouble(s);
    }

    private List<String> suggestAllowedRtpWorlds(@Nullable String current) {
        String prefix = current == null ? "" : current.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (World w : Bukkit.getWorlds()) {
            if (isRtpWorldAllowed(w.getName()) && w.getName().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                out.add(w.getName());
            }
        }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    private long getRemainingCooldownSeconds(
            @NotNull Player player,
            @NotNull Map<UUID, Long> cooldownMap,
            @NotNull String bypassPerm,
            @NotNull String configKey
    ) {
        if (hasPermission(player, bypassPerm) || hasPermission(player, "yess.teleport.bypass.cooldown")) {
            return 0L;
        }
        int cd = Math.max(0, moduleConfig().getInt(configKey, 0));
        if (cd <= 0) {
            return 0L;
        }
        Long expires = cooldownMap.get(player.getUniqueId());
        if (expires == null) {
            return 0L;
        }
        long now = System.currentTimeMillis();
        if (expires <= now) {
            cooldownMap.remove(player.getUniqueId(), expires);
            return 0L;
        }
        return (expires - now + 999L) / 1000L;
    }

    private void recordCooldown(
            @NotNull Player player,
            @NotNull Map<UUID, Long> cooldownMap,
            @NotNull String bypassPerm,
            @NotNull String configKey
    ) {
        if (hasPermission(player, bypassPerm) || hasPermission(player, "yess.teleport.bypass.cooldown")) {
            return;
        }
        int cd = Math.max(0, moduleConfig().getInt(configKey, 0));
        if (cd > 0) {
            cooldownMap.put(player.getUniqueId(), System.currentTimeMillis() + cd * 1000L);
        }
    }

    private void notifySenderSafe(@NotNull CommandSender sender, @NotNull String key, @NotNull Object... args) {
        if (sender instanceof Player player) {
            requireContext().runTask(player, () -> {
                if (player.isOnline()) {
                    send(player, key, args);
                }
            });
        } else {
            send(sender, key, args);
        }
    }

    private void notifySenderCoreSafe(@NotNull CommandSender sender, @NotNull String key, @NotNull Object... args) {
        if (sender instanceof Player player) {
            requireContext().runTask(player, () -> {
                if (player.isOnline()) {
                    sendCore(player, key, args);
                }
            });
        } else {
            sendCore(sender, key, args);
        }
    }

    @Nullable
    private ResolvedOnlineTarget resolveOnlineTarget(@NotNull String name) {
        Player local = findLocalPlayer(name);
        if (local != null) {
            return new ResolvedOnlineTarget(local.getUniqueId(), local.getName(), serverId(), local);
        }
        Optional<NetworkPlayer> netOpt = networkPlayers().findPlayer(name);
        return netOpt.map(np -> new ResolvedOnlineTarget(np.uuid(), np.name(), np.server(), null)).orElse(null);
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

    private record ResolvedOnlineTarget(
            @NotNull UUID uuid,
            @NotNull String name,
            @NotNull String server,
            @Nullable Player localPlayer
    ) {
    }
}
