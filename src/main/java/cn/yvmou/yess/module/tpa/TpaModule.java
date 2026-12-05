package cn.yvmou.yess.module.tpa;

import cn.yvmou.ylib.command.args.Argument;
import cn.yvmou.ylib.command.context.CommandContext;
import cn.yvmou.ylib.command.tree.CommandNode;
import cn.yvmou.ylib.module.ModuleContext;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.CoreConfig;
import cn.yvmou.yess.core.EssModule;
import cn.yvmou.yess.core.ModuleIds;
import cn.yvmou.yess.core.ServerLocation;
import cn.yvmou.yess.core.SoundEffects;
import cn.yvmou.yess.sync.CrossServerMessage;
import cn.yvmou.yess.sync.CrossServerTeleportService;
import cn.yvmou.yess.sync.NetworkPlayer;
import cn.yvmou.yess.sync.TeleportOptions;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * {@code tpa} 模块 — 跨服玩家互传请求系统（/tpa、/tpahere、/tpaccept、/tpdeny、/tptoggle）。
 */
public final class TpaModule extends EssModule implements Listener {

    public static final String PERM_USE = "yess.tpa.use";
    public static final String PERM_HERE = "yess.tpa.here";
    public static final String PERM_ACCEPT = "yess.tpa.accept";
    public static final String PERM_DENY = "yess.tpa.deny";
    public static final String PERM_TOGGLE = "yess.tpa.toggle";
    public static final String PERM_BYPASS_TOGGLE = "yess.tpa.bypass-toggle";
    public static final String PERM_BYPASS_WARMUP = "yess.tpa.bypass-warmup";
    public static final String PERM_BYPASS_COOLDOWN = "yess.tpa.bypass-cooldown";

    public static final String ACTION_REQUEST = "request";
    public static final String ACTION_REQUEST_FAILED = "request_failed";
    public static final String ACTION_ACCEPT_EXECUTE = "accept_execute";
    public static final String ACTION_NOTIFY_ACCEPTED = "notify_accepted";
    public static final String ACTION_DENY = "deny";
    public static final String ACTION_TOGGLE_SYNC = "toggle_sync";

    private static final String KV_BLOCKED = "blocked";

    private final TpaRequestManager requestManager = new TpaRequestManager();
    private final Map<UUID, Boolean> toggleCache = new ConcurrentHashMap<>();
    private final Map<UUID, Long> cooldownExpiresAt = new ConcurrentHashMap<>();

    public TpaModule(@NotNull YEssPlugin plugin) {
        super(plugin, ModuleIds.TPA, "传送请求", "跨服玩家互传请求系统（/tpa、/tpahere、/tpaccept、/tpdeny、/tptoggle）");
    }

    @Override
    protected void onModuleEnable(@NotNull ModuleContext context) {
        requestManager.clearAll();
        toggleCache.clear();
        cooldownExpiresAt.clear();

        for (Player online : Bukkit.getOnlinePlayers()) {
            loadToggleStateAsync(online.getUniqueId());
        }

        context.registerListener(this);
        context.registerCommand(buildTpaCommand());
        context.registerCommand(buildTpahereCommand());
        context.registerCommand(buildTpacceptCommand());
        context.registerCommand(buildTpdenyCommand());
        context.registerCommand(buildTptoggleCommand());

        // 注册 %yess_tptoggle% 占位符（模块停用时由 EssModule 自动注销）
        registerPlaceholder("tptoggle", this::resolveTogglePlaceholder);

        subscribeCrossServer(ACTION_REQUEST, this::handleRemoteRequest);
        subscribeCrossServer(ACTION_REQUEST_FAILED, this::handleRemoteRequestFailed);
        subscribeCrossServer(ACTION_ACCEPT_EXECUTE, this::handleRemoteAcceptExecute);
        subscribeCrossServer(ACTION_NOTIFY_ACCEPTED, this::handleRemoteNotifyAccepted);
        subscribeCrossServer(ACTION_DENY, this::handleRemoteDeny);
        subscribeCrossServer(ACTION_TOGGLE_SYNC, this::handleRemoteToggleSync);

        // 每 2 秒清理一次过期的传送请求
        context.runTimerAsync(this::sweepExpiredRequests, 40L, 40L);
    }

    @Override
    protected void onModuleDisable() {
        requestManager.clearAll();
        toggleCache.clear();
        cooldownExpiresAt.clear();
    }

    // ==================== 公开访问（供单测与扩展） ====================

    @NotNull
    public TpaRequestManager requestManager() {
        return requestManager;
    }

    public boolean isBlockingRequests(@NotNull UUID playerUuid) {
        return Boolean.TRUE.equals(toggleCache.get(playerUuid));
    }

    // ==================== 命令构建 ====================

    private CommandNode buildTpaCommand() {
        Argument<String> targetArg = Argument.string("player")
                .suggests((sender, ctx, current) -> suggestOnlineTargets(sender, current));

        return CommandNode.literal("tpa")
                .aliases("tpask")
                .description("请求传送到指定玩家身边")
                .permission(PERM_USE)
                .permissionDefault("true")
                .then(CommandNode.argument(targetArg)
                        .permission(PERM_USE)
                        .executes((s, c) -> handleSendRequest(s, c, TpaRequest.Type.TPA)));
    }

    private CommandNode buildTpahereCommand() {
        Argument<String> targetArg = Argument.string("player")
                .suggests((sender, ctx, current) -> suggestOnlineTargets(sender, current));

        return CommandNode.literal("tpahere")
                .description("请求指定玩家传送到你身边")
                .permission(PERM_HERE)
                .permissionDefault("true")
                .then(CommandNode.argument(targetArg)
                        .permission(PERM_HERE)
                        .executes((s, c) -> handleSendRequest(s, c, TpaRequest.Type.TPAHERE)));
    }

    private CommandNode buildTpacceptCommand() {
        Argument<String> requesterArg = Argument.string("player")
                .suggests(this::suggestPendingRequesters);

        return CommandNode.literal("tpaccept")
                .aliases("tpyes")
                .description("接受收到的传送请求")
                .permission(PERM_ACCEPT)
                .permissionDefault("true")
                .executes(this::handleAccept)
                .then(CommandNode.argument(requesterArg)
                        .permission(PERM_ACCEPT)
                        .executes(this::handleAccept));
    }

    private CommandNode buildTpdenyCommand() {
        Argument<String> requesterArg = Argument.string("player")
                .suggests(this::suggestPendingRequesters);

        return CommandNode.literal("tpdeny")
                .aliases("tpno")
                .description("拒绝收到的传送请求")
                .permission(PERM_DENY)
                .permissionDefault("true")
                .executes(this::handleDeny)
                .then(CommandNode.argument(requesterArg)
                        .permission(PERM_DENY)
                        .executes(this::handleDeny));
    }

    private CommandNode buildTptoggleCommand() {
        return CommandNode.literal("tptoggle")
                .description("切换是否拒收其他玩家的传送请求")
                .permission(PERM_TOGGLE)
                .permissionDefault("true")
                .executes(this::handleToggle);
    }

    // ==================== 命令处理 ====================

    private void handleSendRequest(CommandSender sender, CommandContext ctx, TpaRequest.Type type) {
        Player requester = requirePlayer(sender);
        if (requester == null) {
            return;
        }
        String targetInput = ctx.getRequired("player");
        long remainingCd = getRemainingCooldownSeconds(requester);
        if (remainingCd > 0) {
            send(requester, "cooldown", remainingCd);
            return;
        }

        // 优先查找本地在线玩家，其次查找全网跨服在线玩家
        Player localTarget = findLocalPlayer(targetInput);
        UUID targetUuid;
        String targetName;
        String targetServer;
        if (localTarget != null) {
            targetUuid = localTarget.getUniqueId();
            targetName = localTarget.getName();
            targetServer = serverId();
        } else {
            Optional<NetworkPlayer> netOpt = networkPlayers().findPlayer(targetInput);
            if (netOpt.isEmpty()) {
                sendCore(requester, "common.player-offline", targetInput);
                return;
            }
            NetworkPlayer np = netOpt.get();
            targetUuid = np.uuid();
            targetName = np.name();
            targetServer = np.server();
            if (!targetServer.equalsIgnoreCase(serverId()) && !crossServer().isEnabled()) {
                sendCore(requester, "teleport.cross-server-unavailable", targetServer);
                return;
            }
        }

        if (targetUuid.equals(requester.getUniqueId())) {
            send(requester, "cannot-self");
            return;
        }

        boolean bypassToggle = hasPermission(requester, PERM_BYPASS_TOGGLE);
        if (!bypassToggle && isBlockingRequests(targetUuid)) {
            send(requester, "target-toggled", targetName);
            return;
        }

        long now = System.currentTimeMillis();
        if (requestManager.hasActiveOutgoing(requester.getUniqueId(), targetUuid, now)) {
            send(requester, "already-pending", targetName);
            return;
        }

        int expireSeconds = Math.max(5, moduleConfig().getInt("request-timeout-seconds", 60));
        long expiresAt = now + expireSeconds * 1000L;
        TpaRequest req = new TpaRequest(
                UUID.randomUUID(),
                type,
                requester.getUniqueId(),
                requester.getName(),
                serverId(),
                targetUuid,
                targetName,
                targetServer,
                now,
                expiresAt
        );

        if (localTarget != null) {
            if (!requestManager.addIncoming(req, now)) {
                send(requester, "already-pending", targetName);
                return;
            }
            requestManager.recordOutgoing(requester.getUniqueId(), targetUuid, expiresAt);
            recordCooldown(requester);

            send(requester, type == TpaRequest.Type.TPA ? "sent-tpa" : "sent-tpahere", targetName, expireSeconds);
            notifyTargetIncoming(localTarget, req);
            return;
        }

        // 远端跨服目标
        requestManager.recordOutgoing(requester.getUniqueId(), targetUuid, expiresAt);
        recordCooldown(requester);
        publishCrossServerTo(targetServer, ACTION_REQUEST, b -> b
                .put("requestId", req.requestId())
                .put("type", req.type().name())
                .put("requesterUuid", req.requesterUuid())
                .put("requesterName", req.requesterName())
                .put("requesterServer", req.requesterServer())
                .put("targetUuid", req.targetUuid())
                .put("targetName", req.targetName())
                .put("bypassToggle", bypassToggle)
                .put("createdAt", req.createdAt())
                .put("expiresAt", req.expiresAt()));

        send(requester, type == TpaRequest.Type.TPA ? "sent-tpa-cross" : "sent-tpahere-cross",
                targetName, targetServer, expireSeconds);
    }

    private void handleAccept(CommandSender sender, CommandContext ctx) {
        Player target = requirePlayer(sender);
        if (target == null) {
            return;
        }
        String requesterFilter = ctx.get("player");
        long now = System.currentTimeMillis();
        Optional<TpaRequest> opt = requestManager.consumeIncoming(target.getUniqueId(), requesterFilter, now);
        if (opt.isEmpty()) {
            send(target, requesterFilter == null ? "no-pending" : "no-pending-from", requesterFilter == null ? "" : requesterFilter);
            return;
        }
        TpaRequest req = opt.get();
        ModuleContext mc = requireContext();

        if (req.type() == TpaRequest.Type.TPA) {
            // 发起者传送到当前玩家（target）身边
            mc.runTask(target, () -> {
                if (!target.isOnline()) {
                    return;
                }
                ServerLocation targetLoc = ServerLocation.fromBukkit(serverId(), target.getLocation());
                Player localRequester = Bukkit.getPlayer(req.requesterUuid());
                if (localRequester != null && localRequester.isOnline()) {
                    send(target, "accepted-target", req.requesterName());
                    mc.runTask(localRequester, () -> {
                        if (localRequester.isOnline()) {
                            send(localRequester, "accepted-requester", target.getName());
                            teleportService().teleport(localRequester, targetLoc, buildTpaTeleportOptions(localRequester, "tpa"));
                        }
                    });
                    return;
                }

                // 发起者在远端服务器：回传坐标通知发起者所在服执行跨服传送
                Optional<String> reqServerOpt = networkPlayers().getPlayerServer(req.requesterUuid());
                String destServer = reqServerOpt.orElse(req.requesterServer());
                if (!crossServer().isEnabled() || (!networkPlayers().isOnlineAnywhere(req.requesterUuid()) && reqServerOpt.isEmpty())) {
                    sendCore(target, "common.player-offline", req.requesterName());
                    return;
                }
                send(target, "accepted-target", req.requesterName());
                publishCrossServerTo(destServer, ACTION_ACCEPT_EXECUTE, b -> b
                        .put("requestId", req.requestId())
                        .put("requesterUuid", req.requesterUuid())
                        .put("targetUuid", target.getUniqueId())
                        .put("targetName", target.getName())
                        .put("destination", targetLoc));
            });
            return;
        }

        // TPAHERE：当前玩家（target）传送到发起者（requester）身边
        Player localRequester = Bukkit.getPlayer(req.requesterUuid());
        if (localRequester != null && localRequester.isOnline()) {
            send(target, "accepted-target", req.requesterName());
            mc.runTask(localRequester, () -> {
                if (localRequester.isOnline()) {
                    send(localRequester, "accepted-requester", target.getName());
                }
            });
            teleportService().teleportToPlayer(target, req.requesterUuid(), buildTpaTeleportOptions(target, "tpahere"));
            return;
        }

        Optional<String> reqServerOpt = networkPlayers().getPlayerServer(req.requesterUuid());
        if (!crossServer().isEnabled() || reqServerOpt.isEmpty()) {
            sendCore(target, "common.player-offline", req.requesterName());
            return;
        }
        send(target, "accepted-target", req.requesterName());
        publishCrossServerTo(reqServerOpt.get(), ACTION_NOTIFY_ACCEPTED, b -> b
                .put("requestId", req.requestId())
                .put("requesterUuid", req.requesterUuid())
                .put("targetUuid", target.getUniqueId())
                .put("targetName", target.getName()));
        teleportService().teleportToPlayer(target, req.requesterUuid(), buildTpaTeleportOptions(target, "tpahere"));
    }

    private void handleDeny(CommandSender sender, CommandContext ctx) {
        Player target = requirePlayer(sender);
        if (target == null) {
            return;
        }
        String requesterFilter = ctx.get("player");
        long now = System.currentTimeMillis();
        Optional<TpaRequest> opt = requestManager.consumeIncoming(target.getUniqueId(), requesterFilter, now);
        if (opt.isEmpty()) {
            send(target, requesterFilter == null ? "no-pending" : "no-pending-from", requesterFilter == null ? "" : requesterFilter);
            return;
        }
        TpaRequest req = opt.get();
        send(target, "denied-target", req.requesterName());

        Player localRequester = Bukkit.getPlayer(req.requesterUuid());
        if (localRequester != null && localRequester.isOnline()) {
            requireContext().runTask(localRequester, () -> {
                if (localRequester.isOnline()) {
                    send(localRequester, "denied-requester", target.getName());
                }
            });
            return;
        }
        if (crossServer().isEnabled()) {
            String reqServer = networkPlayers().getPlayerServer(req.requesterUuid()).orElse(req.requesterServer());
            publishCrossServerTo(reqServer, ACTION_DENY, b -> b
                    .put("requestId", req.requestId())
                    .put("requesterUuid", req.requesterUuid())
                    .put("targetUuid", target.getUniqueId())
                    .put("targetName", target.getName()));
        }
    }

    private void handleToggle(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        boolean nextState = !isBlockingRequests(uuid);
        toggleCache.put(uuid, nextState);

        setPlayerFlag(uuid, KV_BLOCKED, nextState).whenComplete((ignored, err) -> {
            if (err != null) {
                plugin().getLogger().log(Level.WARNING, "持久化 tptoggle 状态失败: " + player.getName(), err);
            }
        });
        publishCrossServer(ACTION_TOGGLE_SYNC, b -> b
                .put("playerUuid", uuid)
                .put("blocked", nextState));

        send(player, nextState ? "toggle-blocked" : "toggle-allowed");
    }

    // ==================== 事件监听与跨服消息处理 ====================

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        loadToggleStateAsync(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        requestManager.clearTarget(uuid);
        cooldownExpiresAt.remove(uuid);
    }

    private void handleRemoteRequest(CrossServerMessage msg) {
        UUID requestId = msg.getUuid("requestId");
        String typeRaw = msg.getString("type");
        UUID requesterUuid = msg.getUuid("requesterUuid");
        String requesterName = msg.getString("requesterName");
        String requesterServer = msg.getString("requesterServer", msg.sourceServer());
        UUID targetUuid = msg.getUuid("targetUuid");
        String targetName = msg.getString("targetName");
        boolean bypassToggle = msg.getBoolean("bypassToggle", false);
        long createdAt = msg.getLong("createdAt", System.currentTimeMillis());
        long expiresAt = msg.getLong("expiresAt", createdAt + 60_000L);

        if (requestId == null || typeRaw == null || requesterUuid == null || requesterName == null || targetUuid == null) {
            return;
        }
        TpaRequest.Type type;
        try {
            type = TpaRequest.Type.valueOf(typeRaw);
        } catch (IllegalArgumentException ex) {
            return;
        }

        Player localTarget = Bukkit.getPlayer(targetUuid);
        if (localTarget == null || !localTarget.isOnline()) {
            sendRemoteFailure(requesterServer, requesterUuid, targetUuid, targetName != null ? targetName : "", "offline");
            return;
        }
        if (!bypassToggle && isBlockingRequests(targetUuid)) {
            sendRemoteFailure(requesterServer, requesterUuid, targetUuid, localTarget.getName(), "toggled");
            return;
        }
        long now = System.currentTimeMillis();
        TpaRequest req = new TpaRequest(
                requestId,
                type,
                requesterUuid,
                requesterName,
                requesterServer,
                targetUuid,
                localTarget.getName(),
                serverId(),
                createdAt,
                expiresAt
        );
        if (!requestManager.addIncoming(req, now)) {
            sendRemoteFailure(requesterServer, requesterUuid, targetUuid, localTarget.getName(), "duplicate");
            return;
        }
        notifyTargetIncoming(localTarget, req);
    }

    private void handleRemoteRequestFailed(CrossServerMessage msg) {
        UUID requesterUuid = msg.getUuid("requesterUuid");
        UUID targetUuid = msg.getUuid("targetUuid");
        String targetName = msg.getString("targetName", "");
        String reason = msg.getString("reason", "offline");
        if (requesterUuid == null) {
            return;
        }
        if (targetUuid != null) {
            requestManager.clearOutgoing(requesterUuid, targetUuid);
        }
        Player requester = Bukkit.getPlayer(requesterUuid);
        if (requester == null || !requester.isOnline()) {
            return;
        }
        requireContext().runTask(requester, () -> {
            if (!requester.isOnline()) {
                return;
            }
            switch (reason) {
                case "toggled" -> send(requester, "target-toggled", targetName);
                case "duplicate" -> send(requester, "already-pending", targetName);
                default -> sendCore(requester, "common.player-offline", targetName);
            }
        });
    }

    private void handleRemoteAcceptExecute(CrossServerMessage msg) {
        UUID requesterUuid = msg.getUuid("requesterUuid");
        UUID targetUuid = msg.getUuid("targetUuid");
        String targetName = msg.getString("targetName", "");
        ServerLocation dest = msg.getLocation("destination");
        if (requesterUuid == null || dest == null) {
            return;
        }
        if (targetUuid != null) {
            requestManager.clearOutgoing(requesterUuid, targetUuid);
        }
        Player requester = Bukkit.getPlayer(requesterUuid);
        if (requester == null || !requester.isOnline()) {
            return;
        }
        requireContext().runTask(requester, () -> {
            if (!requester.isOnline()) {
                return;
            }
            send(requester, "accepted-requester", targetName);
            teleportService().teleport(requester, dest, buildTpaTeleportOptions(requester, "tpa"));
        });
    }

    private void handleRemoteNotifyAccepted(CrossServerMessage msg) {
        UUID requesterUuid = msg.getUuid("requesterUuid");
        UUID targetUuid = msg.getUuid("targetUuid");
        String targetName = msg.getString("targetName", "");
        if (requesterUuid == null) {
            return;
        }
        if (targetUuid != null) {
            requestManager.clearOutgoing(requesterUuid, targetUuid);
        }
        Player requester = Bukkit.getPlayer(requesterUuid);
        if (requester == null || !requester.isOnline()) {
            return;
        }
        requireContext().runTask(requester, () -> {
            if (requester.isOnline()) {
                send(requester, "accepted-requester", targetName);
            }
        });
    }

    private void handleRemoteDeny(CrossServerMessage msg) {
        UUID requesterUuid = msg.getUuid("requesterUuid");
        UUID targetUuid = msg.getUuid("targetUuid");
        String targetName = msg.getString("targetName", "");
        if (requesterUuid == null) {
            return;
        }
        if (targetUuid != null) {
            requestManager.clearOutgoing(requesterUuid, targetUuid);
        }
        Player requester = Bukkit.getPlayer(requesterUuid);
        if (requester == null || !requester.isOnline()) {
            return;
        }
        requireContext().runTask(requester, () -> {
            if (requester.isOnline()) {
                send(requester, "denied-requester", targetName);
            }
        });
    }

    private void handleRemoteToggleSync(CrossServerMessage msg) {
        UUID playerUuid = msg.getUuid("playerUuid");
        if (playerUuid == null) {
            return;
        }
        boolean blocked = msg.getBoolean("blocked", false);
        toggleCache.put(playerUuid, blocked);
    }

    // ==================== 内部工具方法 ====================

    private void notifyTargetIncoming(@NotNull Player target, @NotNull TpaRequest req) {
        long sec = req.remainingSeconds(System.currentTimeMillis());
        String key = req.type() == TpaRequest.Type.TPA ? "received-tpa" : "received-tpahere";
        requireContext().runTask(target, () -> {
            if (target.isOnline()) {
                send(target, key, req.requesterName(), req.requesterServer(), sec);
                playRequestSound(target);
            }
        });
    }

    @NotNull
    private String resolveTogglePlaceholder(@Nullable OfflinePlayer player) {
        if (player == null) {
            return allowedPlaceholderText();
        }
        return isBlockingRequests(player.getUniqueId()) ? blockedPlaceholderText() : allowedPlaceholderText();
    }

    @NotNull
    private String blockedPlaceholderText() {
        return moduleConfig().getString("papi.blocked", "true");
    }

    @NotNull
    private String allowedPlaceholderText() {
        return moduleConfig().getString("papi.allowed", "false");
    }

    @Nullable
    CoreConfig.SoundSpec resolveRequestSound() {
        ConfigurationSection sec = moduleConfig().getConfigurationSection("sound");
        if (sec != null && sec.getBoolean("override", false)) {
            if (!sec.getBoolean("enabled", true)) {
                return null;
            }
            CoreConfig.SoundSpec coreDefault = coreConfig().teleport().sounds().tpaRequest();
            CoreConfig.SoundSpec spec = CoreConfig.SoundSpec.fromConfig(
                    moduleConfig(), "sound",
                    coreDefault.sound(), coreDefault.volume(), coreDefault.pitch()
            );
            return spec.isPlayable() ? spec : null;
        }
        CoreConfig.TeleportSounds coreSounds = coreConfig().teleport().sounds();
        if (!coreSounds.enabled()) {
            return null;
        }
        CoreConfig.SoundSpec spec = coreSounds.tpaRequest();
        return spec.isPlayable() ? spec : null;
    }

    private void playRequestSound(@NotNull Player target) {
        CoreConfig.SoundSpec spec = resolveRequestSound();
        if (spec != null) {
            SoundEffects.play(target, spec);
        }
    }

    private void sendRemoteFailure(
            @NotNull String requesterServer,
            @NotNull UUID requesterUuid,
            @NotNull UUID targetUuid,
            @NotNull String targetName,
            @NotNull String reason
    ) {
        publishCrossServerTo(requesterServer, ACTION_REQUEST_FAILED, b -> b
                .put("requesterUuid", requesterUuid)
                .put("targetUuid", targetUuid)
                .put("targetName", targetName)
                .put("reason", reason));
    }

    private void sweepExpiredRequests() {
        List<TpaRequest> expired = requestManager.pruneExpired(System.currentTimeMillis());
        if (expired.isEmpty() || !moduleConfig().getBoolean("notify-on-expire", true)) {
            return;
        }
        for (TpaRequest req : expired) {
            Player target = Bukkit.getPlayer(req.targetUuid());
            if (target != null && target.isOnline()) {
                requireContext().runTask(target, () -> {
                    if (target.isOnline()) {
                        send(target, "expired-target", req.requesterName());
                    }
                });
            }
            Player requester = Bukkit.getPlayer(req.requesterUuid());
            if (requester != null && requester.isOnline()) {
                requireContext().runTask(requester, () -> {
                    if (requester.isOnline()) {
                        send(requester, "expired-requester", req.targetName());
                    }
                });
            }
        }
    }

    private void loadToggleStateAsync(@NotNull UUID playerUuid) {
        getPlayerFlag(playerUuid, KV_BLOCKED, false).whenComplete((blocked, err) -> {
            if (err == null && blocked != null) {
                toggleCache.put(playerUuid, blocked);
            }
        });
    }

    private List<String> suggestOnlineTargets(@NotNull CommandSender sender, @Nullable String current) {
        List<String> matched = networkPlayers().matchOnlinePlayerNames(current == null ? "" : current);
        if (sender instanceof Player player) {
            matched.removeIf(name -> name.equalsIgnoreCase(player.getName()));
        }
        return matched;
    }

    private List<String> suggestPendingRequesters(@NotNull CommandSender sender, CommandContext ctx, @Nullable String current) {
        if (!(sender instanceof Player player)) {
            return List.of();
        }
        return requestManager.matchPendingRequesterNames(player.getUniqueId(), current, System.currentTimeMillis());
    }

    private TeleportOptions buildTpaTeleportOptions(@NotNull Player player, @NotNull String reason) {
        int warmup = moduleConfig().getInt("teleport.warmup-seconds", coreConfig().teleport().defaultWarmupSeconds());
        boolean cancelMove = moduleConfig().getBoolean("teleport.cancel-on-move", coreConfig().teleport().cancelOnMove());
        boolean cancelDamage = moduleConfig().getBoolean("teleport.cancel-on-damage", coreConfig().teleport().cancelOnDamage());
        boolean safe = moduleConfig().getBoolean("teleport.safe-location", coreConfig().teleport().safeLocationCheck());
        boolean bypassWarmup = hasPermission(player, PERM_BYPASS_WARMUP)
                || hasPermission(player, CrossServerTeleportService.PERM_BYPASS_WARMUP);
        return TeleportOptions.builder()
                .warmupSeconds(Math.max(0, warmup))
                .cancelOnMove(cancelMove)
                .cancelOnDamage(cancelDamage)
                .safeLocation(safe)
                .bypassWarmup(bypassWarmup)
                .reason(reason)
                .build();
    }

    private long getRemainingCooldownSeconds(@NotNull Player player) {
        if (hasPermission(player, PERM_BYPASS_COOLDOWN) || hasPermission(player, "yess.teleport.bypass.cooldown")) {
            return 0L;
        }
        int cd = Math.max(0, moduleConfig().getInt("request-cooldown-seconds", 0));
        if (cd <= 0) {
            return 0L;
        }
        Long expires = cooldownExpiresAt.get(player.getUniqueId());
        if (expires == null) {
            return 0L;
        }
        long now = System.currentTimeMillis();
        if (expires <= now) {
            cooldownExpiresAt.remove(player.getUniqueId(), expires);
            return 0L;
        }
        return (expires - now + 999L) / 1000L;
    }

    private void recordCooldown(@NotNull Player player) {
        if (hasPermission(player, PERM_BYPASS_COOLDOWN) || hasPermission(player, "yess.teleport.bypass.cooldown")) {
            return;
        }
        int cd = Math.max(0, moduleConfig().getInt("request-cooldown-seconds", 0));
        if (cd > 0) {
            cooldownExpiresAt.put(player.getUniqueId(), System.currentTimeMillis() + cd * 1000L);
        }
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
