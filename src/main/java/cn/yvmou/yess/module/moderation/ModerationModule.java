package cn.yvmou.yess.module.moderation;

import cn.yvmou.ylib.command.args.Argument;
import cn.yvmou.ylib.command.context.CommandContext;
import cn.yvmou.ylib.command.tree.CommandNode;
import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.messaging.BusSubscription;
import cn.yvmou.ylib.module.ModuleContext;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.EssModule;
import cn.yvmou.yess.core.ModuleIds;
import cn.yvmou.yess.core.PlayerProfile;
import cn.yvmou.yess.sync.CrossServerMessage;
import cn.yvmou.yess.sync.NetworkPlayer;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.player.AsyncPlayerPreLoginEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * 轻量跨服管理与巡查工具模块（{@code moderation}）。
 * <p>
 * 严格按子开关按需注册：未启用的子功能绝不注册对应命令、事件监听、跨服订阅与 PAPI 变量，
 * 支持运行时修改 {@code modules/moderation.yml} 后热重载动态生效。
 * </p>
 */
public final class ModerationModule extends EssModule {

    // ===== 权限节点常量 =====
    public static final String PERM_KICK = "yess.mod.kick";
    public static final String PERM_BAN = "yess.mod.ban";
    public static final String PERM_TEMPBAN = "yess.mod.tempban";
    public static final String PERM_UNBAN = "yess.mod.unban";
    public static final String PERM_MUTE = "yess.mod.mute";
    public static final String PERM_UNMUTE = "yess.mod.unmute";
    public static final String PERM_WARN = "yess.mod.warn";
    public static final String PERM_HISTORY = "yess.mod.history";
    public static final String PERM_FREEZE = "yess.mod.freeze";
    public static final String PERM_GAMEMODE = "yess.mod.gamemode";
    public static final String PERM_GAMEMODE_OTHERS = "yess.mod.gamemode.others";
    public static final String PERM_VANISH = "yess.mod.vanish";
    public static final String PERM_VANISH_OTHERS = "yess.mod.vanish.others";
    public static final String PERM_VANISH_SEE = "yess.mod.vanish.see";
    public static final String PERM_INVSEE = "yess.mod.invsee";
    public static final String PERM_ECSEE = "yess.mod.ecsee";
    public static final String PERM_STAFFCHAT = "yess.mod.staffchat";
    public static final String PERM_SUDO = "yess.mod.sudo";
    public static final String PERM_SUDO_EXEMPT = "yess.mod.sudo.exempt";

    // ===== player_kv 键 =====
    public static final String KV_KEY_VANISHED = "vanished";
    public static final String KV_KEY_FROZEN = "frozen";

    // ===== 跨服动作名 =====
    public static final String ACTION_KICK = "kick";
    public static final String ACTION_BAN = "ban";
    public static final String ACTION_MUTE = "mute";
    public static final String ACTION_UNMUTE = "unmute";
    public static final String ACTION_WARN = "warn";
    public static final String ACTION_FREEZE = "freeze";
    public static final String ACTION_FREEZE_QUIT = "freeze_quit";
    public static final String ACTION_VANISH = "vanish";
    public static final String ACTION_STAFF_CHAT = "staff_chat";
    public static final String ACTION_SUDO = "sudo";

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private static final List<String> DURATION_SUGGESTIONS = List.of("30s", "10m", "30m", "1h", "6h", "1d", "7d", "30d", "1w");
    private static final List<String> GAMEMODE_SUGGESTIONS = List.of("0", "1", "2", "3", "survival", "creative", "adventure", "spectator");

    private volatile ModerationConfig config = ModerationConfig.defaults();
    private volatile PunishmentRepository repository;

    private final Map<String, FeatureBinding> activeFeatures = new ConcurrentHashMap<>();
    private final Map<UUID, PunishmentRecord> activeMuteCache = new ConcurrentHashMap<>();
    private final Set<UUID> frozenPlayers = ConcurrentHashMap.newKeySet();
    private final Set<UUID> vanishedPlayers = ConcurrentHashMap.newKeySet();
    private final Set<UUID> staffChatLocked = ConcurrentHashMap.newKeySet();

    public ModerationModule(@NotNull YEssPlugin plugin) {
        super(plugin, ModuleIds.MODERATION, "轻量管理与巡查", "跨服处罚（踢出/封禁/禁言/警告/历史/冻结）与轻量管理员巡查工具");
    }

    @Override
    protected void initSchema(@NotNull Database database) throws Exception {
        this.repository = new PunishmentRepository(database);
        this.repository.initSchema(migration());
    }

    @Override
    protected void onModuleEnable(@NotNull ModuleContext context) {
        if (this.repository == null) {
            this.repository = new PunishmentRepository(storage().database());
        }
        this.config = ModerationConfig.from(moduleConfig());
        reconcileSubFeatures(context);
    }

    @Override
    protected void onModuleReload() {
        this.config = ModerationConfig.from(moduleConfig());
        ModuleContext ctx = getContext();
        if (ctx != null) {
            reconcileSubFeatures(ctx);
        }
    }

    @Override
    protected void onModuleDisable() {
        revealAllVanishedPlayers();
        activeFeatures.clear();
        activeMuteCache.clear();
        frozenPlayers.clear();
        vanishedPlayers.clear();
        staffChatLocked.clear();
    }

    @Nullable
    public PunishmentRepository repository() {
        return repository;
    }

    public boolean isVanished(@NotNull UUID uuid) {
        return vanishedPlayers.contains(uuid);
    }

    public boolean isFrozen(@NotNull UUID uuid) {
        return frozenPlayers.contains(uuid);
    }

    // =========================================================================
    // 子功能按需注册与热切换协调器
    // =========================================================================

    private void reconcileSubFeatures(@NotNull ModuleContext ctx) {
        syncFeature(ctx, ModerationConfig.FEATURE_PUNISHMENTS, config.punishmentsEnabled(), this::enablePunishmentsFeature);
        syncFeature(ctx, ModerationConfig.FEATURE_MUTE, config.muteEnabled(), this::enableMuteFeature);
        syncFeature(ctx, ModerationConfig.FEATURE_FREEZE, config.freezeEnabled(), this::enableFreezeFeature);
        syncFeature(ctx, ModerationConfig.FEATURE_GAMEMODE, config.gamemodeEnabled(), this::enableGamemodeFeature);
        syncFeature(ctx, ModerationConfig.FEATURE_VANISH, config.vanishEnabled(), this::enableVanishFeature);
        syncFeature(ctx, ModerationConfig.FEATURE_INVENTORY_INSPECT, config.inventoryInspectEnabled(), this::enableInventoryInspectFeature);
        syncFeature(ctx, ModerationConfig.FEATURE_STAFF_CHAT, config.staffChatEnabled(), this::enableStaffChatFeature);
        syncFeature(ctx, ModerationConfig.FEATURE_SUDO, config.sudoEnabled(), this::enableSudoFeature);
    }

    @FunctionalInterface
    private interface FeatureEnabler {
        void enable(@NotNull ModuleContext ctx, @NotNull FeatureBinding binding);
    }

    private void syncFeature(
            @NotNull ModuleContext ctx,
            @NotNull String featureKey,
            boolean shouldBeEnabled,
            @NotNull FeatureEnabler enabler
    ) {
        FeatureBinding existing = activeFeatures.get(featureKey);
        if (shouldBeEnabled && existing == null) {
            FeatureBinding binding = new FeatureBinding();
            enabler.enable(ctx, binding);
            activeFeatures.put(featureKey, binding);
        } else if (!shouldBeEnabled && existing != null) {
            activeFeatures.remove(featureKey);
            existing.teardown(ctx);
        }
    }

    private void enablePunishmentsFeature(@NotNull ModuleContext ctx, @NotNull FeatureBinding b) {
        b.registerCommand(ctx, buildKickCommand());
        b.registerCommand(ctx, buildBanCommand());
        b.registerCommand(ctx, buildTempBanCommand());
        b.registerCommand(ctx, buildUnbanCommand());
        b.registerCommand(ctx, buildWarnCommand());
        b.registerCommand(ctx, buildHistoryCommand());
        b.registerListener(ctx, new BanPreLoginListener());
        b.trackSubscription(subscribeCrossServer(ACTION_KICK, this::onRemoteKick));
        b.trackSubscription(subscribeCrossServer(ACTION_BAN, this::onRemoteBan));
        b.trackSubscription(subscribeCrossServer(ACTION_WARN, this::onRemoteWarn));
    }

    private void enableMuteFeature(@NotNull ModuleContext ctx, @NotNull FeatureBinding b) {
        b.registerCommand(ctx, buildMuteCommand());
        b.registerCommand(ctx, buildUnmuteCommand());
        b.registerListener(ctx, new MuteListener());
        b.trackSubscription(subscribeCrossServer(ACTION_MUTE, this::onRemoteMute));
        b.trackSubscription(subscribeCrossServer(ACTION_UNMUTE, this::onRemoteUnmute));
        b.onDisable(activeMuteCache::clear);

        // 为当前已在线本地玩家异步加载禁言缓存
        for (Player online : Bukkit.getOnlinePlayers()) {
            loadMuteStateAsync(online.getUniqueId());
        }
    }

    private void enableFreezeFeature(@NotNull ModuleContext ctx, @NotNull FeatureBinding b) {
        b.registerCommand(ctx, buildFreezeCommand());
        b.registerListener(ctx, new FreezeListener());
        b.trackSubscription(subscribeCrossServer(ACTION_FREEZE, this::onRemoteFreeze));
        b.trackSubscription(subscribeCrossServer(ACTION_FREEZE_QUIT, this::onRemoteFreezeQuit));
        b.onDisable(frozenPlayers::clear);

        for (Player online : Bukkit.getOnlinePlayers()) {
            loadFreezeStateAsync(online.getUniqueId());
        }
    }

    private void enableGamemodeFeature(@NotNull ModuleContext ctx, @NotNull FeatureBinding b) {
        b.registerCommand(ctx, buildGamemodeCommand());
    }

    private void enableVanishFeature(@NotNull ModuleContext ctx, @NotNull FeatureBinding b) {
        b.registerCommand(ctx, buildVanishCommand());
        b.registerListener(ctx, new VanishListener());
        b.trackSubscription(subscribeCrossServer(ACTION_VANISH, this::onRemoteVanish));
        registerPlaceholder("vanish", this::resolveVanishPlaceholder);
        b.onDisable(() -> {
            placeholders().unregisterExact("vanish");
            revealAllVanishedPlayers();
            vanishedPlayers.clear();
        });

        for (Player online : Bukkit.getOnlinePlayers()) {
            loadVanishStateAsync(online);
        }
    }

    private void enableInventoryInspectFeature(@NotNull ModuleContext ctx, @NotNull FeatureBinding b) {
        b.registerCommand(ctx, buildInvseeCommand());
        b.registerCommand(ctx, buildEcseeCommand());
    }

    private void enableStaffChatFeature(@NotNull ModuleContext ctx, @NotNull FeatureBinding b) {
        b.registerCommand(ctx, buildStaffChatCommand());
        b.registerListener(ctx, new StaffChatListener());
        b.trackSubscription(subscribeCrossServer(ACTION_STAFF_CHAT, this::onRemoteStaffChat));
        b.onDisable(staffChatLocked::clear);
    }

    private void enableSudoFeature(@NotNull ModuleContext ctx, @NotNull FeatureBinding b) {
        b.registerCommand(ctx, buildSudoCommand());
        b.trackSubscription(subscribeCrossServer(ACTION_SUDO, this::onRemoteSudo));
    }

    // =========================================================================
    // 命令树定义
    // =========================================================================

    private Argument<String> onlinePlayerArg(@NotNull String name) {
        return Argument.string(name)
                .suggests((sender, ctx, current) -> networkPlayers().matchOnlinePlayerNames(current));
    }

    private CommandNode buildKickCommand() {
        return CommandNode.literal("kick")
                .description("跨服踢出在线玩家并记录审计日志")
                .permission(PERM_KICK)
                .executes((s, c) -> send(s, "usage-kick"))
                .then(CommandNode.argument(onlinePlayerArg("player"))
                        .executes(this::handleKick)
                        .then(CommandNode.argument(Argument.greedyString("reason"))
                                .executes(this::handleKick)));
    }

    private CommandNode buildBanCommand() {
        return CommandNode.literal("ban")
                .description("跨服永久封禁玩家（支持离线玩家）")
                .permission(PERM_BAN)
                .executes((s, c) -> send(s, "usage-ban"))
                .then(CommandNode.argument(onlinePlayerArg("player"))
                        .executes(this::handleBan)
                        .then(CommandNode.argument(Argument.greedyString("reason"))
                                .executes(this::handleBan)));
    }

    private CommandNode buildTempBanCommand() {
        Argument<String> durationArg = Argument.string("duration")
                .suggests((s, c, cur) -> filterPrefix(DURATION_SUGGESTIONS, cur));
        return CommandNode.literal("tempban")
                .description("跨服临时封禁玩家（如 30s/10m/2h/7d/1w）")
                .permission(PERM_TEMPBAN)
                .executes((s, c) -> send(s, "usage-tempban"))
                .then(CommandNode.argument(onlinePlayerArg("player"))
                        .executes((s, c) -> send(s, "usage-tempban"))
                        .then(CommandNode.argument(durationArg)
                                .executes(this::handleTempBan)
                                .then(CommandNode.argument(Argument.greedyString("reason"))
                                        .executes(this::handleTempBan))));
    }

    private CommandNode buildUnbanCommand() {
        return CommandNode.literal("unban")
                .description("解除玩家封禁（支持离线玩家）")
                .permission(PERM_UNBAN)
                .executes((s, c) -> send(s, "usage-unban"))
                .then(CommandNode.argument(onlinePlayerArg("player"))
                        .executes(this::handleUnban));
    }

    private CommandNode buildMuteCommand() {
        Argument<String> tailArg = Argument.greedyString("args")
                .suggests((s, c, cur) -> filterPrefix(DURATION_SUGGESTIONS, cur));
        return CommandNode.literal("mute")
                .description("跨服禁言玩家（可选时长与原因）")
                .permission(PERM_MUTE)
                .executes((s, c) -> send(s, "usage-mute"))
                .then(CommandNode.argument(onlinePlayerArg("player"))
                        .executes(this::handleMute)
                        .then(CommandNode.argument(tailArg)
                                .executes(this::handleMute)));
    }

    private CommandNode buildUnmuteCommand() {
        return CommandNode.literal("unmute")
                .description("解除玩家跨服禁言")
                .permission(PERM_UNMUTE)
                .executes((s, c) -> send(s, "usage-unmute"))
                .then(CommandNode.argument(onlinePlayerArg("player"))
                        .executes(this::handleUnmute));
    }

    private CommandNode buildWarnCommand() {
        return CommandNode.literal("warn")
                .description("向玩家发送跨服警告并写入处罚记录")
                .permission(PERM_WARN)
                .executes((s, c) -> send(s, "usage-warn"))
                .then(CommandNode.argument(onlinePlayerArg("player"))
                        .executes((s, c) -> send(s, "usage-warn"))
                        .then(CommandNode.argument(Argument.greedyString("reason"))
                                .executes(this::handleWarn)));
    }

    private CommandNode buildHistoryCommand() {
        return CommandNode.literal("history")
                .description("查询玩家全部跨服处罚历史记录")
                .permission(PERM_HISTORY)
                .executes((s, c) -> send(s, "usage-history"))
                .then(CommandNode.argument(onlinePlayerArg("player"))
                        .executes(this::handleHistory));
    }

    private CommandNode buildFreezeCommand() {
        return CommandNode.literal("freeze")
                .description("冻结或解冻玩家（支持跨服状态同步）")
                .permission(PERM_FREEZE)
                .executes((s, c) -> send(s, "usage-freeze"))
                .then(CommandNode.argument(onlinePlayerArg("player"))
                        .executes(this::handleFreeze));
    }

    private CommandNode buildGamemodeCommand() {
        Argument<String> modeArg = Argument.string("mode")
                .suggests((s, c, cur) -> filterPrefix(GAMEMODE_SUGGESTIONS, cur));
        Argument<String> playerArg = Argument.string("player")
                .optional()
                .suggests((s, c, cur) -> matchLocalOnlinePlayerNames(cur));

        return CommandNode.literal("gm")
                .aliases("gamemode")
                .description("切换自己或他人的游戏模式")
                .permission(PERM_GAMEMODE)
                .executes((s, c) -> send(s, "usage-gm"))
                .then(CommandNode.argument(modeArg)
                        .executes(this::handleGamemode)
                        .then(CommandNode.argument(playerArg)
                                .executes(this::handleGamemode)));
    }

    private CommandNode buildVanishCommand() {
        Argument<String> playerArg = Argument.string("player")
                .optional()
                .suggests((s, c, cur) -> matchLocalOnlinePlayerNames(cur));

        return CommandNode.literal("vanish")
                .aliases("v")
                .description("切换管理员隐身状态（持久化并跨服同步）")
                .permission(PERM_VANISH)
                .executes(this::handleVanish)
                .then(CommandNode.argument(playerArg)
                        .executes(this::handleVanish));
    }

    private CommandNode buildInvseeCommand() {
        Argument<String> playerArg = Argument.string("player")
                .suggests((s, c, cur) -> matchLocalOnlinePlayerNames(cur));
        return CommandNode.literal("invsee")
                .description("查看并编辑在线玩家背包")
                .permission(PERM_INVSEE)
                .executes((s, c) -> send(s, "usage-invsee"))
                .then(CommandNode.argument(playerArg)
                        .executes(this::handleInvsee));
    }

    private CommandNode buildEcseeCommand() {
        Argument<String> playerArg = Argument.string("player")
                .suggests((s, c, cur) -> matchLocalOnlinePlayerNames(cur));
        return CommandNode.literal("ecsee")
                .description("查看并编辑在线玩家末影箱")
                .permission(PERM_ECSEE)
                .executes((s, c) -> send(s, "usage-ecsee"))
                .then(CommandNode.argument(playerArg)
                        .executes(this::handleEcsee));
    }

    private CommandNode buildStaffChatCommand() {
        return CommandNode.literal("staffchat")
                .aliases("sc")
                .description("跨服管理员专属聊天频道（无参数切换锁定模式）")
                .permission(PERM_STAFFCHAT)
                .executes(this::handleStaffChatToggle)
                .then(CommandNode.argument(Argument.greedyString("message"))
                        .executes(this::handleStaffChatSend));
    }

    private CommandNode buildSudoCommand() {
        return CommandNode.literal("sudo")
                .description("强制目标在线玩家执行命令或发言（c:前缀表示发言）")
                .permission(PERM_SUDO)
                .executes((s, c) -> send(s, "usage-sudo"))
                .then(CommandNode.argument(onlinePlayerArg("player"))
                        .executes((s, c) -> send(s, "usage-sudo"))
                        .then(CommandNode.argument(Argument.greedyString("action"))
                                .executes(this::handleSudo)));
    }

    // =========================================================================
    // 处罚命令实现：kick / ban / tempban / unban / mute / unmute / warn / history / freeze
    // =========================================================================

    private void handleKick(CommandSender sender, CommandContext ctx) {
        String targetInput = ctx.getRequired("player");
        String reason = orDefaultReason(ctx.get("reason"), config.defaultKickReason());
        UUID actorUuid = actorUuidOf(sender);
        String actorName = sender.getName();
        long now = System.currentTimeMillis();

        resolveTarget(targetInput, true).thenAccept(optTarget -> {
            if (optTarget.isEmpty()) {
                sendCore(sender, "common.player-offline", targetInput);
                return;
            }
            TargetIdentity target = optTarget.get();

            // 异步写入踢出审计记录
            supplyDbAsync(() -> repository.insert(
                    PunishmentType.KICK, target.uuid(), target.name(),
                    actorUuid, actorName, reason, now, -1L, false
            )).whenComplete((record, err) -> {
                if (err != null) {
                    plugin().getLogger().log(Level.SEVERE, "写入踢出审计记录失败: " + target.name(), err);
                }
            });

            Player local = Bukkit.getPlayer(target.uuid());
            if (local != null && local.isOnline()) {
                kickLocalPlayer(local, component(local, "kick-screen", actorName, reason));
            } else if (target.remoteServer() != null) {
                publishCrossServerTo(target.remoteServer(), ACTION_KICK, b -> b
                        .put("targetUuid", target.uuid())
                        .put("actorName", actorName)
                        .put("reason", reason));
            }
            send(sender, "kick-success", target.name(), reason);
        });
    }

    private void handleBan(CommandSender sender, CommandContext ctx) {
        String targetInput = ctx.getRequired("player");
        String reason = orDefaultReason(ctx.get("reason"), config.defaultBanReason());
        issueBan(sender, targetInput, -1L, reason);
    }

    private void handleTempBan(CommandSender sender, CommandContext ctx) {
        String targetInput = ctx.getRequired("player");
        String durationRaw = ctx.getRequired("duration");
        OptionalLong durationMs = DurationParser.parseMillis(durationRaw);
        if (durationMs.isEmpty()) {
            send(sender, "invalid-duration", durationRaw);
            return;
        }
        String reason = orDefaultReason(ctx.get("reason"), config.defaultBanReason());
        long expiresAt = System.currentTimeMillis() + durationMs.getAsLong();
        issueBan(sender, targetInput, expiresAt, reason);
    }

    private void issueBan(CommandSender sender, String targetInput, long expiresAt, String reason) {
        UUID actorUuid = actorUuidOf(sender);
        String actorName = sender.getName();
        long now = System.currentTimeMillis();

        resolveTarget(targetInput, false).thenAccept(optTarget -> {
            if (optTarget.isEmpty()) {
                sendCore(sender, "common.player-not-found", targetInput);
                return;
            }
            TargetIdentity target = optTarget.get();

            supplyDbAsync(() -> repository.issueExclusive(
                    PunishmentType.BAN, target.uuid(), target.name(),
                    actorUuid, actorName, reason, now, expiresAt
            )).whenComplete((record, err) -> {
                if (err != null || record == null) {
                    plugin().getLogger().log(Level.SEVERE, "写入封禁记录失败: " + target.name(), err);
                    sendCore(sender, "common.internal-error");
                    return;
                }

                // 若目标在本服在线立即踢出；否则全网广播踢出（防止跨服登录竞争）
                Player local = Bukkit.getPlayer(target.uuid());
                if (local != null && local.isOnline()) {
                    kickLocalPlayer(local, formatBanScreen(record));
                }
                publishCrossServer(ACTION_BAN, b -> b
                        .put("targetUuid", target.uuid())
                        .put("actorName", actorName)
                        .put("reason", reason)
                        .put("expiresAt", expiresAt));

                String durationText = expiresAt < 0L ? "永久" : DurationParser.formatDuration(expiresAt - now);
                send(sender, "ban-success", target.name(), durationText, reason);
            });
        });
    }

    private void handleUnban(CommandSender sender, CommandContext ctx) {
        String targetInput = ctx.getRequired("player");
        String actorName = sender.getName();
        long now = System.currentTimeMillis();

        resolveTarget(targetInput, false).thenAccept(optTarget -> {
            if (optTarget.isEmpty()) {
                sendCore(sender, "common.player-not-found", targetInput);
                return;
            }
            TargetIdentity target = optTarget.get();

            supplyDbAsync(() -> repository.revokeActive(
                    target.uuid(), PunishmentType.BAN, actorName, now
            )).whenComplete((revoked, err) -> {
                if (err != null) {
                    plugin().getLogger().log(Level.SEVERE, "解封玩家失败: " + target.name(), err);
                    sendCore(sender, "common.internal-error");
                    return;
                }
                if (revoked == null || revoked <= 0) {
                    send(sender, "unban-not-banned", target.name());
                } else {
                    send(sender, "unban-success", target.name());
                }
            });
        });
    }

    private void handleMute(CommandSender sender, CommandContext ctx) {
        String targetInput = ctx.getRequired("player");
        String tail = ctx.get("args");
        long now = System.currentTimeMillis();

        long expiresAt = -1L;
        String reason = config.defaultMuteReason();
        if (tail != null && !tail.isBlank()) {
            String[] parts = tail.trim().split("\\s+", 2);
            if (DurationParser.isPermanentKeyword(parts[0])) {
                expiresAt = -1L;
                reason = parts.length > 1 && !parts[1].isBlank() ? parts[1].trim() : config.defaultMuteReason();
            } else {
                OptionalLong parsed = DurationParser.parseMillis(parts[0]);
                if (parsed.isPresent()) {
                    expiresAt = now + parsed.getAsLong();
                    reason = parts.length > 1 && !parts[1].isBlank() ? parts[1].trim() : config.defaultMuteReason();
                } else {
                    reason = tail.trim();
                }
            }
        }

        final long finalExpiresAt = expiresAt;
        final String finalReason = reason;
        UUID actorUuid = actorUuidOf(sender);
        String actorName = sender.getName();

        resolveTarget(targetInput, false).thenAccept(optTarget -> {
            if (optTarget.isEmpty()) {
                sendCore(sender, "common.player-not-found", targetInput);
                return;
            }
            TargetIdentity target = optTarget.get();

            supplyDbAsync(() -> repository.issueExclusive(
                    PunishmentType.MUTE, target.uuid(), target.name(),
                    actorUuid, actorName, finalReason, now, finalExpiresAt
            )).whenComplete((record, err) -> {
                if (err != null || record == null) {
                    plugin().getLogger().log(Level.SEVERE, "写入禁言记录失败: " + target.name(), err);
                    sendCore(sender, "common.internal-error");
                    return;
                }

                activeMuteCache.put(target.uuid(), record);
                String durationText = finalExpiresAt < 0L ? "永久" : DurationParser.formatDuration(finalExpiresAt - now);

                Player local = Bukkit.getPlayer(target.uuid());
                if (local != null && local.isOnline()) {
                    send(local, "mute-notify-target", durationText, actorName, finalReason);
                }

                publishCrossServer(ACTION_MUTE, b -> b
                        .put("id", record.id())
                        .put("targetUuid", target.uuid())
                        .put("targetName", target.name())
                        .put("actorName", actorName)
                        .put("reason", finalReason)
                        .put("createdAt", now)
                        .put("expiresAt", finalExpiresAt));

                send(sender, "mute-success", target.name(), durationText, finalReason);
            });
        });
    }

    private void handleUnmute(CommandSender sender, CommandContext ctx) {
        String targetInput = ctx.getRequired("player");
        String actorName = sender.getName();
        long now = System.currentTimeMillis();

        resolveTarget(targetInput, false).thenAccept(optTarget -> {
            if (optTarget.isEmpty()) {
                sendCore(sender, "common.player-not-found", targetInput);
                return;
            }
            TargetIdentity target = optTarget.get();

            supplyDbAsync(() -> repository.revokeActive(
                    target.uuid(), PunishmentType.MUTE, actorName, now
            )).whenComplete((revoked, err) -> {
                if (err != null) {
                    plugin().getLogger().log(Level.SEVERE, "解除禁言失败: " + target.name(), err);
                    sendCore(sender, "common.internal-error");
                    return;
                }
                activeMuteCache.remove(target.uuid());

                if (revoked == null || revoked <= 0) {
                    send(sender, "unmute-not-muted", target.name());
                    return;
                }

                Player local = Bukkit.getPlayer(target.uuid());
                if (local != null && local.isOnline()) {
                    send(local, "unmute-notify-target", actorName);
                }
                publishCrossServer(ACTION_UNMUTE, b -> b
                        .put("targetUuid", target.uuid())
                        .put("actorName", actorName));

                send(sender, "unmute-success", target.name());
            });
        });
    }

    private void handleWarn(CommandSender sender, CommandContext ctx) {
        String targetInput = ctx.getRequired("player");
        String reason = ctx.<String>getRequired("reason").trim();
        UUID actorUuid = actorUuidOf(sender);
        String actorName = sender.getName();
        long now = System.currentTimeMillis();

        resolveTarget(targetInput, false).thenAccept(optTarget -> {
            if (optTarget.isEmpty()) {
                sendCore(sender, "common.player-not-found", targetInput);
                return;
            }
            TargetIdentity target = optTarget.get();

            supplyDbAsync(() -> repository.insert(
                    PunishmentType.WARN, target.uuid(), target.name(),
                    actorUuid, actorName, reason, now, -1L, true
            )).whenComplete((record, err) -> {
                if (err != null || record == null) {
                    plugin().getLogger().log(Level.SEVERE, "写入警告记录失败: " + target.name(), err);
                    sendCore(sender, "common.internal-error");
                    return;
                }

                Player local = Bukkit.getPlayer(target.uuid());
                if (local != null && local.isOnline()) {
                    send(local, "warn-notify-target", actorName, reason);
                } else if (target.remoteServer() != null) {
                    publishCrossServerTo(target.remoteServer(), ACTION_WARN, b -> b
                            .put("targetUuid", target.uuid())
                            .put("actorName", actorName)
                            .put("reason", reason));
                }

                send(sender, "warn-success", target.name(), reason);
            });
        });
    }

    private void handleHistory(CommandSender sender, CommandContext ctx) {
        String targetInput = ctx.getRequired("player");
        int limit = config.historyLimit();

        resolveTarget(targetInput, false).thenAccept(optTarget -> {
            if (optTarget.isEmpty()) {
                sendCore(sender, "common.player-not-found", targetInput);
                return;
            }
            TargetIdentity target = optTarget.get();

            supplyDbAsync(() -> repository.findHistory(target.uuid(), limit))
                    .whenComplete((records, err) -> {
                        if (err != null) {
                            plugin().getLogger().log(Level.SEVERE, "查询处罚历史失败: " + target.name(), err);
                            sendCore(sender, "common.internal-error");
                            return;
                        }
                        if (records == null || records.isEmpty()) {
                            send(sender, "history-empty", target.name());
                            return;
                        }
                        long now = System.currentTimeMillis();
                        sendPlain(sender, "history-header", target.name(), records.size());
                        for (PunishmentRecord r : records) {
                            String timeStr = DurationParser.formatTimestamp(r.createdAt());
                            String durationStr = (r.type() == PunishmentType.KICK || r.type() == PunishmentType.WARN)
                                    ? "-"
                                    : (r.isPermanent() ? "永久" : DurationParser.formatDuration(Math.max(1000L, r.expiresAt() - r.createdAt())));
                            sendPlain(sender, "history-entry",
                                    r.id(),
                                    r.type().displayName(),
                                    r.statusLabel(now),
                                    r.actorName(),
                                    timeStr,
                                    durationStr,
                                    r.reason());
                        }
                    });
        });
    }

    private void handleFreeze(CommandSender sender, CommandContext ctx) {
        String targetInput = ctx.getRequired("player");
        String actorName = sender.getName();

        resolveTarget(targetInput, false).thenAccept(optTarget -> {
            if (optTarget.isEmpty()) {
                sendCore(sender, "common.player-not-found", targetInput);
                return;
            }
            TargetIdentity target = optTarget.get();
            boolean nowFrozen = !frozenPlayers.contains(target.uuid());
            if (nowFrozen) {
                frozenPlayers.add(target.uuid());
            } else {
                frozenPlayers.remove(target.uuid());
            }

            setPlayerFlag(target.uuid(), KV_KEY_FROZEN, nowFrozen);

            Player local = Bukkit.getPlayer(target.uuid());
            if (local != null && local.isOnline()) {
                send(local, nowFrozen ? "freeze-notify-frozen" : "freeze-notify-unfrozen", actorName);
            }

            publishCrossServer(ACTION_FREEZE, b -> b
                    .put("targetUuid", target.uuid())
                    .put("frozen", nowFrozen)
                    .put("actorName", actorName));

            send(sender, nowFrozen ? "freeze-success" : "unfreeze-success", target.name());
        });
    }

    // =========================================================================
    // 巡查与工具命令：gm / vanish / invsee / ecsee / staffchat / sudo
    // =========================================================================

    private void handleGamemode(CommandSender sender, CommandContext ctx) {
        String modeRaw = ctx.getRequired("mode");
        GameMode mode = parseGameMode(modeRaw);
        if (mode == null) {
            send(sender, "gm-invalid", modeRaw);
            return;
        }

        String targetName = ctx.get("player");
        Player target;
        boolean other = false;
        if (targetName != null && !targetName.isBlank()) {
            other = !(sender instanceof Player p && p.getName().equalsIgnoreCase(targetName));
            if (other && !requirePermission(sender, PERM_GAMEMODE_OTHERS)) {
                return;
            }
            target = Bukkit.getPlayerExact(targetName);
            if (target == null) {
                sendCore(sender, "common.player-offline", targetName);
                return;
            }
        } else {
            target = requirePlayer(sender);
            if (target == null) {
                return;
            }
        }

        final boolean notifyOther = other;
        runOnPlayer(target, () -> {
            if (!target.isOnline()) {
                return;
            }
            target.setGameMode(mode);
            String modeName = formatGameModeName(mode);
            if (notifyOther) {
                send(sender, "gm-set-other", target.getName(), modeName);
                send(target, "gm-set-by-other", sender.getName(), modeName);
            } else {
                send(sender, "gm-set-self", modeName);
            }
        });
    }

    private void handleVanish(CommandSender sender, CommandContext ctx) {
        String targetName = ctx.get("player");
        Player target;
        boolean other = false;
        if (targetName != null && !targetName.isBlank()) {
            other = !(sender instanceof Player p && p.getName().equalsIgnoreCase(targetName));
            if (other && !requirePermission(sender, PERM_VANISH_OTHERS)) {
                return;
            }
            target = Bukkit.getPlayerExact(targetName);
            if (target == null) {
                sendCore(sender, "common.player-offline", targetName);
                return;
            }
        } else {
            target = requirePlayer(sender);
            if (target == null) {
                return;
            }
        }

        UUID uuid = target.getUniqueId();
        boolean newState = !vanishedPlayers.contains(uuid);
        setVanishStateLocal(target, newState);
        setPlayerFlag(uuid, KV_KEY_VANISHED, newState);
        publishCrossServer(ACTION_VANISH, b -> b
                .put("targetUuid", uuid)
                .put("vanished", newState));

        if (other) {
            send(sender, newState ? "vanish-enable-other" : "vanish-disable-other", target.getName());
            send(target, newState ? "vanish-enabled" : "vanish-disabled");
        } else {
            send(sender, newState ? "vanish-enabled" : "vanish-disabled");
        }
    }

    private void handleInvsee(CommandSender sender, CommandContext ctx) {
        Player viewer = requirePlayer(sender);
        if (viewer == null) {
            return;
        }
        String targetName = ctx.getRequired("player");
        Player target = Bukkit.getPlayerExact(targetName);
        if (target == null || !target.isOnline()) {
            sendCore(sender, "common.player-offline", targetName);
            return;
        }
        if (target.getUniqueId().equals(viewer.getUniqueId())) {
            send(viewer, "invsee-self");
            return;
        }
        runOnPlayer(viewer, () -> {
            if (viewer.isOnline() && target.isOnline()) {
                viewer.openInventory(target.getInventory());
                send(viewer, "invsee-opened", target.getName());
            }
        });
    }

    private void handleEcsee(CommandSender sender, CommandContext ctx) {
        Player viewer = requirePlayer(sender);
        if (viewer == null) {
            return;
        }
        String targetName = ctx.getRequired("player");
        Player target = Bukkit.getPlayerExact(targetName);
        if (target == null || !target.isOnline()) {
            sendCore(sender, "common.player-offline", targetName);
            return;
        }
        runOnPlayer(viewer, () -> {
            if (viewer.isOnline() && target.isOnline()) {
                viewer.openInventory(target.getEnderChest());
                send(viewer, "ecsee-opened", target.getName());
            }
        });
    }

    private void handleStaffChatToggle(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        boolean locked;
        if (staffChatLocked.contains(uuid)) {
            staffChatLocked.remove(uuid);
            locked = false;
        } else {
            staffChatLocked.add(uuid);
            locked = true;
        }
        send(player, locked ? "staffchat-toggle-on" : "staffchat-toggle-off");
    }

    private void handleStaffChatSend(CommandSender sender, CommandContext ctx) {
        String message = ctx.<String>getRequired("message").trim();
        if (message.isEmpty()) {
            handleStaffChatToggle(sender, ctx);
            return;
        }
        broadcastStaffChat(sender.getName(), serverId(), message, true);
    }

    private void handleSudo(CommandSender sender, CommandContext ctx) {
        String targetName = ctx.getRequired("player");
        String action = ctx.<String>getRequired("action").trim();
        if (action.isEmpty()) {
            send(sender, "usage-sudo");
            return;
        }

        Player local = Bukkit.getPlayerExact(targetName);
        if (local != null && local.isOnline()) {
            if (local.hasPermission(PERM_SUDO_EXEMPT)) {
                send(sender, "sudo-exempt", local.getName());
                return;
            }
            executeSudoOnPlayer(local, action);
            send(sender, "sudo-success", local.getName(), action);
            return;
        }

        Optional<NetworkPlayer> remote = networkPlayers().findPlayer(targetName);
        if (remote.isPresent()) {
            NetworkPlayer np = remote.get();
            publishCrossServerTo(np.server(), ACTION_SUDO, b -> b
                    .put("targetUuid", np.uuid())
                    .put("actorName", sender.getName())
                    .put("action", action));
            send(sender, "sudo-success-remote", np.name(), np.server(), action);
            return;
        }

        sendCore(sender, "common.player-offline", targetName);
    }

    private void executeSudoOnPlayer(@NotNull Player target, @NotNull String action) {
        runOnPlayer(target, () -> {
            if (!target.isOnline() || target.hasPermission(PERM_SUDO_EXEMPT)) {
                return;
            }
            String trimmed = action.trim();
            if (trimmed.toLowerCase(Locale.ROOT).startsWith("c:")) {
                String chatMsg = trimmed.substring(2).trim();
                if (!chatMsg.isEmpty()) {
                    target.chat(chatMsg);
                }
            } else {
                String cmd = trimmed.startsWith("/") ? trimmed.substring(1).trim() : trimmed;
                if (!cmd.isEmpty()) {
                    target.performCommand(cmd);
                }
            }
        });
    }

    // =========================================================================
    // 跨服回调处理
    // =========================================================================

    private void onRemoteKick(@NotNull CrossServerMessage msg) {
        UUID targetUuid = msg.getUuid("targetUuid");
        if (targetUuid == null) return;
        String actor = msg.getString("actorName", "Console");
        String reason = msg.getString("reason", config.defaultKickReason());
        Player local = Bukkit.getPlayer(targetUuid);
        if (local != null && local.isOnline()) {
            kickLocalPlayer(local, component(local, "kick-screen", actor, reason));
        }
    }

    private void onRemoteBan(@NotNull CrossServerMessage msg) {
        UUID targetUuid = msg.getUuid("targetUuid");
        if (targetUuid == null) return;
        String actor = msg.getString("actorName", "Console");
        String reason = msg.getString("reason", config.defaultBanReason());
        long expiresAt = msg.getLong("expiresAt", -1L);
        Player local = Bukkit.getPlayer(targetUuid);
        if (local != null && local.isOnline()) {
            String remaining = DurationParser.formatRemaining(expiresAt, System.currentTimeMillis());
            kickLocalPlayer(local, component(local, "ban-screen", actor, remaining, reason));
        }
    }

    private void onRemoteMute(@NotNull CrossServerMessage msg) {
        UUID targetUuid = msg.getUuid("targetUuid");
        if (targetUuid == null) return;
        long id = msg.getLong("id", -1L);
        String targetName = msg.getString("targetName", "Unknown");
        String actor = msg.getString("actorName", "Console");
        String reason = msg.getString("reason", config.defaultMuteReason());
        long createdAt = msg.getLong("createdAt", System.currentTimeMillis());
        long expiresAt = msg.getLong("expiresAt", -1L);

        PunishmentRecord record = new PunishmentRecord(
                id, PunishmentType.MUTE, targetUuid, targetName,
                null, actor, reason, createdAt, expiresAt, true, null, null
        );
        activeMuteCache.put(targetUuid, record);

        Player local = Bukkit.getPlayer(targetUuid);
        if (local != null && local.isOnline()) {
            String remaining = DurationParser.formatRemaining(expiresAt, System.currentTimeMillis());
            send(local, "mute-notify-target", remaining, actor, reason);
        }
    }

    private void onRemoteUnmute(@NotNull CrossServerMessage msg) {
        UUID targetUuid = msg.getUuid("targetUuid");
        if (targetUuid == null) return;
        String actor = msg.getString("actorName", "Console");
        activeMuteCache.remove(targetUuid);
        Player local = Bukkit.getPlayer(targetUuid);
        if (local != null && local.isOnline()) {
            send(local, "unmute-notify-target", actor);
        }
    }

    private void onRemoteWarn(@NotNull CrossServerMessage msg) {
        UUID targetUuid = msg.getUuid("targetUuid");
        if (targetUuid == null) return;
        String actor = msg.getString("actorName", "Console");
        String reason = msg.getString("reason", "");
        Player local = Bukkit.getPlayer(targetUuid);
        if (local != null && local.isOnline()) {
            send(local, "warn-notify-target", actor, reason);
        }
    }

    private void onRemoteFreeze(@NotNull CrossServerMessage msg) {
        UUID targetUuid = msg.getUuid("targetUuid");
        if (targetUuid == null) return;
        boolean frozen = msg.getBoolean("frozen", false);
        String actor = msg.getString("actorName", "Console");
        if (frozen) {
            frozenPlayers.add(targetUuid);
        } else {
            frozenPlayers.remove(targetUuid);
        }
        Player local = Bukkit.getPlayer(targetUuid);
        if (local != null && local.isOnline()) {
            send(local, frozen ? "freeze-notify-frozen" : "freeze-notify-unfrozen", actor);
        }
    }

    private void onRemoteFreezeQuit(@NotNull CrossServerMessage msg) {
        String playerName = msg.getString("playerName", "Unknown");
        String remoteServer = msg.getString("server", msg.sourceServer());
        notifyLocalFreezeStaff(playerName, remoteServer);
    }

    private void onRemoteVanish(@NotNull CrossServerMessage msg) {
        UUID targetUuid = msg.getUuid("targetUuid");
        if (targetUuid == null) return;
        boolean vanished = msg.getBoolean("vanished", false);
        if (vanished) {
            vanishedPlayers.add(targetUuid);
        } else {
            vanishedPlayers.remove(targetUuid);
        }
        Player local = Bukkit.getPlayer(targetUuid);
        if (local != null && local.isOnline()) {
            setVanishStateLocal(local, vanished);
        }
    }

    private void onRemoteStaffChat(@NotNull CrossServerMessage msg) {
        String senderName = msg.getString("senderName", "Unknown");
        String originServer = msg.getString("server", msg.sourceServer());
        String content = msg.getString("message", "");
        if (!content.isBlank()) {
            broadcastStaffChat(senderName, originServer, content, false);
        }
    }

    private void onRemoteSudo(@NotNull CrossServerMessage msg) {
        UUID targetUuid = msg.getUuid("targetUuid");
        String action = msg.getString("action");
        if (targetUuid == null || action == null || action.isBlank()) return;
        Player local = Bukkit.getPlayer(targetUuid);
        if (local != null && local.isOnline()) {
            executeSudoOnPlayer(local, action);
        }
    }

    // =========================================================================
    // 独立监听器（仅在对应子开关开启时注册）
    // =========================================================================

    private final class BanPreLoginListener implements Listener {
        @EventHandler(priority = EventPriority.HIGH)
        public void onAsyncPreLogin(AsyncPlayerPreLoginEvent event) {
            if (event.getLoginResult() != AsyncPlayerPreLoginEvent.Result.ALLOWED) {
                return;
            }
            try {
                Optional<PunishmentRecord> activeBan = repository.findActive(
                        event.getUniqueId(), PunishmentType.BAN, System.currentTimeMillis());
                if (activeBan.isPresent()) {
                    event.disallow(AsyncPlayerPreLoginEvent.Result.KICK_BANNED, formatBanScreen(activeBan.get()));
                }
            } catch (SQLException ex) {
                plugin().getLogger().log(Level.SEVERE, "预登录检查封禁状态失败: " + event.getName(), ex);
            }
        }
    }

    private final class MuteListener implements Listener {
        @EventHandler(priority = EventPriority.MONITOR)
        public void onPlayerJoin(PlayerJoinEvent event) {
            loadMuteStateAsync(event.getPlayer().getUniqueId());
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onPlayerQuit(PlayerQuitEvent event) {
            activeMuteCache.remove(event.getPlayer().getUniqueId());
        }

        @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
        public void onAsyncChat(AsyncChatEvent event) {
            Player player = event.getPlayer();
            Optional<PunishmentRecord> mute = getEffectiveMute(player.getUniqueId());
            if (mute.isEmpty()) {
                return;
            }
            event.setCancelled(true);
            notifyMutedPlayer(player, mute.get());
        }

        @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
        public void onCommandPreprocess(PlayerCommandPreprocessEvent event) {
            Player player = event.getPlayer();
            String baseCmd = ModerationConfig.extractBaseCommand(event.getMessage());
            if (!config.muteBlockedCommands().contains(baseCmd)) {
                return;
            }
            Optional<PunishmentRecord> mute = getEffectiveMute(player.getUniqueId());
            if (mute.isEmpty()) {
                return;
            }
            event.setCancelled(true);
            notifyMutedPlayer(player, mute.get());
        }
    }

    private final class FreezeListener implements Listener {
        @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
        public void onPlayerMove(PlayerMoveEvent event) {
            if (!frozenPlayers.contains(event.getPlayer().getUniqueId())) {
                return;
            }
            Location from = event.getFrom();
            Location to = event.getTo();
            if (to == null) {
                return;
            }
            if (from.getX() != to.getX() || from.getY() != to.getY() || from.getZ() != to.getZ()) {
                Location lock = from.clone();
                lock.setYaw(to.getYaw());
                lock.setPitch(to.getPitch());
                event.setTo(lock);
            }
        }

        @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
        public void onBlockBreak(BlockBreakEvent event) {
            if (frozenPlayers.contains(event.getPlayer().getUniqueId())) {
                event.setCancelled(true);
                send(event.getPlayer(), "freeze-action-blocked");
            }
        }

        @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
        public void onBlockPlace(BlockPlaceEvent event) {
            if (frozenPlayers.contains(event.getPlayer().getUniqueId())) {
                event.setCancelled(true);
                send(event.getPlayer(), "freeze-action-blocked");
            }
        }

        @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
        public void onEntityDamage(EntityDamageEvent event) {
            if (event.getEntity() instanceof Player victim && frozenPlayers.contains(victim.getUniqueId())) {
                event.setCancelled(true);
            }
        }

        @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
        public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
            if (event.getDamager() instanceof Player attacker && frozenPlayers.contains(attacker.getUniqueId())) {
                event.setCancelled(true);
                send(attacker, "freeze-action-blocked");
            }
        }

        @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
        public void onDropItem(PlayerDropItemEvent event) {
            if (frozenPlayers.contains(event.getPlayer().getUniqueId())) {
                event.setCancelled(true);
            }
        }

        @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
        public void onInteract(PlayerInteractEvent event) {
            if (frozenPlayers.contains(event.getPlayer().getUniqueId())) {
                event.setCancelled(true);
            }
        }

        @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
        public void onCommand(PlayerCommandPreprocessEvent event) {
            if (!frozenPlayers.contains(event.getPlayer().getUniqueId())) {
                return;
            }
            String baseCmd = ModerationConfig.extractBaseCommand(event.getMessage());
            if (!config.freezeAllowedCommands().contains(baseCmd)) {
                event.setCancelled(true);
                send(event.getPlayer(), "freeze-action-blocked");
            }
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onJoin(PlayerJoinEvent event) {
            loadFreezeStateAsync(event.getPlayer().getUniqueId());
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onQuit(PlayerQuitEvent event) {
            Player player = event.getPlayer();
            if (!frozenPlayers.contains(player.getUniqueId())) {
                return;
            }
            notifyLocalFreezeStaff(player.getName(), serverId());
            publishCrossServer(ACTION_FREEZE_QUIT, b -> b
                    .put("playerUuid", player.getUniqueId())
                    .put("playerName", player.getName())
                    .put("server", serverId()));
        }
    }

    private final class VanishListener implements Listener {
        @EventHandler(priority = EventPriority.MONITOR)
        public void onJoin(PlayerJoinEvent event) {
            Player joining = event.getPlayer();
            // 1. 对新进玩家隐藏当前本服所有已隐身管理员
            if (!canSeeVanished(joining)) {
                runOnPlayer(joining, () -> {
                    if (!joining.isOnline()) return;
                    for (UUID vanishedId : vanishedPlayers) {
                        if (vanishedId.equals(joining.getUniqueId())) continue;
                        Player hidden = Bukkit.getPlayer(vanishedId);
                        if (hidden != null && hidden.isOnline()) {
                            joining.hidePlayer(plugin(), hidden);
                        }
                    }
                });
            }
            // 2. 异步加载新进玩家自身是否处于隐身状态
            loadVanishStateAsync(joining);
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onQuit(PlayerQuitEvent event) {
            // 保持数据库持久化，移除纯本地临时缓存（若远端切服会通过数据库重新加载）
            vanishedPlayers.remove(event.getPlayer().getUniqueId());
        }

        @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
        public void onPickupItem(EntityPickupItemEvent event) {
            if (config.vanishPreventPickup()
                    && event.getEntity() instanceof Player p
                    && vanishedPlayers.contains(p.getUniqueId())) {
                event.setCancelled(true);
            }
        }

        @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
        public void onDamage(EntityDamageEvent event) {
            if (config.vanishPreventDamage()
                    && event.getEntity() instanceof Player p
                    && vanishedPlayers.contains(p.getUniqueId())) {
                event.setCancelled(true);
            }
        }

        @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
        public void onMobTarget(EntityTargetLivingEntityEvent event) {
            if (config.vanishPreventMobTarget()
                    && event.getTarget() instanceof Player p
                    && vanishedPlayers.contains(p.getUniqueId())) {
                event.setCancelled(true);
            }
        }
    }

    private final class StaffChatListener implements Listener {
        @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
        public void onAsyncChat(AsyncChatEvent event) {
            Player player = event.getPlayer();
            if (!staffChatLocked.contains(player.getUniqueId())) {
                return;
            }
            if (!hasPermission(player, PERM_STAFFCHAT)) {
                staffChatLocked.remove(player.getUniqueId());
                return;
            }
            event.setCancelled(true);
            String plainText = PLAIN.serialize(event.message()).trim();
            if (!plainText.isEmpty()) {
                broadcastStaffChat(player.getName(), serverId(), plainText, true);
            }
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onQuit(PlayerQuitEvent event) {
            staffChatLocked.remove(event.getPlayer().getUniqueId());
        }
    }

    // =========================================================================
    // 内部状态加载、可见性、广播与辅助函数
    // =========================================================================

    private void loadMuteStateAsync(@NotNull UUID uuid) {
        supplyDbAsync(() -> repository.findActive(uuid, PunishmentType.MUTE, System.currentTimeMillis()))
                .whenComplete((optMute, err) -> {
                    if (err != null) {
                        plugin().getLogger().log(Level.WARNING, "加载玩家禁言状态失败: " + uuid, err);
                        return;
                    }
                    if (optMute != null && optMute.isPresent()) {
                        activeMuteCache.put(uuid, optMute.get());
                    } else {
                        activeMuteCache.remove(uuid);
                    }
                });
    }

    private void loadFreezeStateAsync(@NotNull UUID uuid) {
        getPlayerFlag(uuid, KV_KEY_FROZEN, false).whenComplete((frozen, err) -> {
            if (err != null) return;
            if (Boolean.TRUE.equals(frozen)) {
                frozenPlayers.add(uuid);
                Player local = Bukkit.getPlayer(uuid);
                if (local != null && local.isOnline()) {
                    send(local, "freeze-rejoin-reminder");
                }
            } else {
                frozenPlayers.remove(uuid);
            }
        });
    }

    private void loadVanishStateAsync(@NotNull Player player) {
        UUID uuid = player.getUniqueId();
        getPlayerFlag(uuid, KV_KEY_VANISHED, false).whenComplete((vanished, err) -> {
            if (err != null) return;
            if (Boolean.TRUE.equals(vanished)) {
                setVanishStateLocal(player, true);
                if (player.isOnline()) {
                    send(player, "vanish-rejoin-reminder");
                }
            }
        });
    }

    @NotNull
    private Optional<PunishmentRecord> getEffectiveMute(@NotNull UUID uuid) {
        PunishmentRecord cached = activeMuteCache.get(uuid);
        if (cached == null) {
            return Optional.empty();
        }
        long now = System.currentTimeMillis();
        if (!cached.isEffective(now)) {
            activeMuteCache.remove(uuid, cached);
            if (cached.id() > 0L) {
                runDbAsync(() -> repository.markExpired(cached.id(), now));
            }
            return Optional.empty();
        }
        return Optional.of(cached);
    }

    private void notifyMutedPlayer(@NotNull Player player, @NotNull PunishmentRecord mute) {
        String remaining = DurationParser.formatRemaining(mute.expiresAt(), System.currentTimeMillis());
        send(player, "mute-blocked", remaining, mute.reason());
    }

    private void setVanishStateLocal(@NotNull Player target, boolean vanished) {
        UUID uuid = target.getUniqueId();
        if (vanished) {
            vanishedPlayers.add(uuid);
        } else {
            vanishedPlayers.remove(uuid);
        }
        for (Player viewer : Bukkit.getOnlinePlayers()) {
            if (viewer.getUniqueId().equals(uuid)) {
                continue;
            }
            boolean hide = vanished && !canSeeVanished(viewer);
            runOnPlayer(viewer, () -> {
                if (!viewer.isOnline() || !target.isOnline()) {
                    return;
                }
                if (hide) {
                    viewer.hidePlayer(plugin(), target);
                } else {
                    viewer.showPlayer(plugin(), target);
                }
            });
        }
    }

    private void revealAllVanishedPlayers() {
        for (UUID uuid : new ArrayList<>(vanishedPlayers)) {
            Player target = Bukkit.getPlayer(uuid);
            if (target == null || !target.isOnline()) {
                continue;
            }
            for (Player viewer : Bukkit.getOnlinePlayers()) {
                if (viewer.getUniqueId().equals(uuid)) continue;
                // 直接通过 scheduler() 派发而非 ModuleContext，避免 onModuleDisable 返回后被 context.cleanup() 取消
                scheduler().runTask(viewer, () -> {
                    if (viewer.isOnline() && target.isOnline()) {
                        viewer.showPlayer(plugin(), target);
                    }
                });
            }
        }
    }

    private boolean canSeeVanished(@NotNull Player viewer) {
        return hasPermission(viewer, PERM_VANISH_SEE);
    }

    @NotNull
    private String resolveVanishPlaceholder(@Nullable OfflinePlayer player) {
        if (player == null) {
            return "false";
        }
        return Boolean.toString(vanishedPlayers.contains(player.getUniqueId()));
    }

    private void notifyLocalFreezeStaff(@NotNull String playerName, @NotNull String originServer) {
        for (Player staff : Bukkit.getOnlinePlayers()) {
            if (hasPermission(staff, PERM_FREEZE)) {
                send(staff, "freeze-quit-alert", playerName, originServer);
            }
        }
        plugin().getLogger().warning("[Moderation] 被冻结玩家 " + playerName + " 已从服务器 " + originServer + " 退出登录！");
    }

    private void broadcastStaffChat(
            @NotNull String senderName,
            @NotNull String originServer,
            @NotNull String message,
            boolean publishCrossServer
    ) {
        if (!isMessageSilenced(null, "staffchat-format")) {
            Component formatted = component("staffchat-format", originServer, senderName, message);
            for (Player online : Bukkit.getOnlinePlayers()) {
                if (hasPermission(online, PERM_STAFFCHAT)) {
                    coreMessages().sendComponent(online, formatted);
                }
            }
            if (config.staffChatLogConsole()) {
                coreMessages().sendComponent(Bukkit.getConsoleSender(), formatted);
            }
        }
        if (publishCrossServer) {
            publishCrossServer(ACTION_STAFF_CHAT, b -> b
                    .put("senderName", senderName)
                    .put("server", originServer)
                    .put("message", message));
        }
    }

    @NotNull
    private Component formatBanScreen(@NotNull PunishmentRecord record) {
        String remaining = DurationParser.formatRemaining(record.expiresAt(), System.currentTimeMillis());
        return component("ban-screen", record.actorName(), remaining, record.reason());
    }

    private void kickLocalPlayer(@NotNull Player player, @NotNull Component reason) {
        runOnPlayer(player, () -> {
            if (player.isOnline()) {
                player.kick(reason);
            }
        });
    }

    private void runOnPlayer(@NotNull Player player, @NotNull Runnable action) {
        ModuleContext ctx = getContext();
        if (ctx != null) {
            ctx.runTask(player, action);
        } else {
            scheduler().runTask(player, action);
        }
    }

    @FunctionalInterface
    private interface DbSupplier<T> {
        T get() throws Exception;
    }

    @FunctionalInterface
    private interface DbRunnable {
        void run() throws Exception;
    }

    private <T> CompletableFuture<T> supplyDbAsync(@NotNull DbSupplier<T> work) {
        CompletableFuture<T> future = new CompletableFuture<>();
        Runnable task = () -> {
            try {
                future.complete(work.get());
            } catch (Throwable ex) {
                future.completeExceptionally(ex);
            }
        };
        ModuleContext ctx = getContext();
        if (ctx != null) {
            ctx.runAsync(task);
        } else {
            scheduler().runAsync(task);
        }
        return future;
    }

    private void runDbAsync(@NotNull DbRunnable work) {
        Runnable task = () -> {
            try {
                work.run();
            } catch (Throwable ex) {
                plugin().getLogger().log(Level.WARNING, "异步数据库操作失败", ex);
            }
        };
        ModuleContext ctx = getContext();
        if (ctx != null) {
            ctx.runAsync(task);
        } else {
            scheduler().runAsync(task);
        }
    }

    private CompletableFuture<Optional<TargetIdentity>> resolveTarget(@NotNull String input, boolean onlineOnly) {
        Player local = Bukkit.getPlayerExact(input);
        if (local != null) {
            return CompletableFuture.completedFuture(Optional.of(
                    new TargetIdentity(local.getUniqueId(), local.getName(), serverId(), true)));
        }
        Optional<NetworkPlayer> remote = networkPlayers().findPlayer(input);
        if (remote.isPresent()) {
            NetworkPlayer np = remote.get();
            return CompletableFuture.completedFuture(Optional.of(
                    new TargetIdentity(np.uuid(), np.name(), np.server(), true)));
        }
        if (onlineOnly) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        try {
            UUID parsedUuid = UUID.fromString(input);
            return profiles().findByUuid(parsedUuid).thenApply(opt -> {
                String name = opt.map(PlayerProfile::name).orElse(parsedUuid.toString().substring(0, 8));
                return Optional.of(new TargetIdentity(parsedUuid, name, null, false));
            });
        } catch (IllegalArgumentException ignored) {
        }
        return profiles().findByName(input).thenApply(opt -> {
            if (opt.isPresent()) {
                PlayerProfile p = opt.get();
                return Optional.of(new TargetIdentity(p.uuid(), p.name(), null, false));
            }
            try {
                OfflinePlayer cached = Bukkit.getOfflinePlayerIfCached(input);
                if (cached != null) {
                    String name = cached.getName() != null ? cached.getName() : input;
                    return Optional.of(new TargetIdentity(cached.getUniqueId(), name, null, false));
                }
            } catch (Throwable ignored) {
            }
            return Optional.empty();
        });
    }

    @Nullable
    public static GameMode parseGameMode(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "0", "s", "survival" -> GameMode.SURVIVAL;
            case "1", "c", "creative" -> GameMode.CREATIVE;
            case "2", "a", "adventure" -> GameMode.ADVENTURE;
            case "3", "sp", "spec", "spectator" -> GameMode.SPECTATOR;
            default -> null;
        };
    }

    @NotNull
    private static String formatGameModeName(@NotNull GameMode mode) {
        return switch (mode) {
            case SURVIVAL -> "生存模式 (Survival)";
            case CREATIVE -> "创造模式 (Creative)";
            case ADVENTURE -> "冒险模式 (Adventure)";
            case SPECTATOR -> "旁观模式 (Spectator)";
        };
    }

    @Nullable
    private static UUID actorUuidOf(@NotNull CommandSender sender) {
        return sender instanceof Player p ? p.getUniqueId() : null;
    }

    @NotNull
    private static String orDefaultReason(@Nullable String raw, @NotNull String fallback) {
        return (raw == null || raw.isBlank()) ? fallback : raw.trim();
    }

    @NotNull
    private static List<String> matchLocalOnlinePlayerNames(@Nullable String prefix) {
        String lower = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getName().toLowerCase(Locale.ROOT).startsWith(lower)) {
                out.add(p.getName());
            }
        }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    @NotNull
    private static List<String> filterPrefix(@NotNull List<String> candidates, @Nullable String prefix) {
        String lower = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String item : candidates) {
            if (item.toLowerCase(Locale.ROOT).startsWith(lower)) {
                out.add(item);
            }
        }
        return out;
    }

    private record TargetIdentity(
            @NotNull UUID uuid,
            @NotNull String name,
            @Nullable String remoteServer,
            boolean online
    ) {
    }

    /**
     * 单个子功能的动态资源绑定（支持在模块热重载时零泄漏精确启停子功能）。
     */
    private static final class FeatureBinding {
        private final List<String> commands = new ArrayList<>();
        private final List<Listener> listeners = new ArrayList<>();
        private final List<BusSubscription> subscriptions = new ArrayList<>();
        private final List<Runnable> disableHooks = new ArrayList<>();

        void registerCommand(@NotNull ModuleContext ctx, @NotNull CommandNode root) {
            ctx.registerCommand(root);
            if (root.getLiteral() != null) {
                commands.add(root.getLiteral());
            }
        }

        void registerListener(@NotNull ModuleContext ctx, @NotNull Listener listener) {
            ctx.registerListener(listener);
            listeners.add(listener);
        }

        void trackSubscription(@NotNull BusSubscription subscription) {
            subscriptions.add(subscription);
        }

        void onDisable(@NotNull Runnable hook) {
            disableHooks.add(hook);
        }

        void teardown(@NotNull ModuleContext ctx) {
            for (Runnable hook : disableHooks) {
                try {
                    hook.run();
                } catch (Throwable ignored) {
                }
            }
            for (BusSubscription sub : subscriptions) {
                try {
                    sub.unsubscribe();
                } catch (Throwable ignored) {
                }
            }
            for (Listener listener : listeners) {
                ctx.unregisterListener(listener);
            }
            for (String cmd : commands) {
                ctx.unregisterCommand(cmd);
            }
            disableHooks.clear();
            subscriptions.clear();
            listeners.clear();
            commands.clear();
        }
    }
}
