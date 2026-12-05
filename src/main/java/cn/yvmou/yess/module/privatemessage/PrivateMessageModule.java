package cn.yvmou.yess.module.privatemessage;

import cn.yvmou.ylib.command.args.Argument;
import cn.yvmou.ylib.command.context.CommandContext;
import cn.yvmou.ylib.command.tree.CommandNode;
import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.module.ModuleContext;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.EssModule;
import cn.yvmou.yess.core.ModuleIds;
import cn.yvmou.yess.core.PlayerProfile;
import cn.yvmou.yess.sync.CrossServerMessage;
import cn.yvmou.yess.sync.NetworkPlayer;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;

/**
 * YEss {@code private-message} 模块：全网跨服私聊（{@code /msg}、{@code /r}）、
 * 屏蔽列表（{@code /ignore}、{@code /ignorelist}）、拒收开关（{@code /msgtoggle} + {@code %yess_msg_toggle%}）
 * 与跨服私聊实时监控（{@code /socialspy}）。
 */
public final class PrivateMessageModule extends EssModule implements Listener {

    public static final String PERM_USE = "yess.msg.use";
    public static final String PERM_COLOR = "yess.msg.color";
    public static final String PERM_IGNORE = "yess.msg.ignore";
    public static final String PERM_BYPASS_IGNORE = "yess.msg.bypass-ignore";
    public static final String PERM_TOGGLE = "yess.msg.toggle";
    public static final String PERM_SOCIALSPY = "yess.msg.socialspy";

    public static final String KV_MSG_TOGGLE = "msgtoggle";
    public static final String KV_SOCIAL_SPY = "socialspy";

    public static final String ACTION_PM_SEND = "pm_send";
    public static final String ACTION_PM_RESULT = "pm_result";
    public static final String ACTION_PM_SPY = "pm_spy";
    public static final String ACTION_SYNC_STATE = "sync_state";

    private static final UUID CONSOLE_UUID = new UUID(0L, 0L);

    private static final LegacyComponentSerializer AMPERSAND_LEGACY = LegacyComponentSerializer.builder()
            .character('&')
            .hexColors()
            .build();

    public record ReplyTarget(@NotNull UUID uuid, @NotNull String name, @NotNull String server) {
    }

    private PrivateMessageRepository repository;

    private final Map<UUID, Set<UUID>> ignoreCache = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> msgToggleCache = new ConcurrentHashMap<>();
    private final Map<UUID, Boolean> socialSpyCache = new ConcurrentHashMap<>();
    private final Map<UUID, ReplyTarget> replyTargets = new ConcurrentHashMap<>();

    public PrivateMessageModule(@NotNull YEssPlugin plugin) {
        super(plugin, ModuleIds.PRIVATE_MESSAGE, "跨服私聊与屏蔽", "跨服私聊 /msg /r、屏蔽 /ignore、拒收开关 /msgtoggle 与 /socialspy");
    }

    @Override
    protected void initSchema(@NotNull Database database) throws Exception {
        PrivateMessageRepository.migrate(migration(), database);
    }

    @Override
    protected void onModuleEnable(@NotNull ModuleContext context) {
        this.repository = new PrivateMessageRepository(storage());

        context.registerListener(this);
        context.registerCommand(buildMsgCommand());
        context.registerCommand(buildReplyCommand());
        context.registerCommand(buildIgnoreCommand());
        context.registerCommand(buildIgnoreListCommand());
        context.registerCommand(buildMsgToggleCommand());
        context.registerCommand(buildSocialSpyCommand());

        registerPlaceholder("msg_toggle", player -> {
            if (player == null) {
                return toggleOffText();
            }
            boolean blocked = msgToggleCache.getOrDefault(player.getUniqueId(), false);
            return blocked ? toggleOnText() : toggleOffText();
        });

        subscribeCrossServer(ACTION_PM_SEND, this::onRemotePmSend);
        subscribeCrossServer(ACTION_PM_RESULT, this::onRemotePmResult);
        subscribeCrossServer(ACTION_PM_SPY, this::onRemotePmSpy);
        subscribeCrossServer(ACTION_SYNC_STATE, this::onRemoteStateSync);

        // 预热当前已在线玩家的屏蔽列表与偏好状态
        for (Player player : Bukkit.getOnlinePlayers()) {
            loadPlayerStateAsync(player.getUniqueId());
        }
    }

    @Override
    protected void onModuleDisable() {
        ignoreCache.clear();
        msgToggleCache.clear();
        socialSpyCache.clear();
        replyTargets.clear();
    }

    @NotNull
    public PrivateMessageRepository repository() {
        return repository;
    }

    public boolean isMsgToggled(@NotNull UUID playerUuid) {
        return msgToggleCache.getOrDefault(playerUuid, false);
    }

    public boolean isSocialSpyEnabled(@NotNull UUID playerUuid) {
        return socialSpyCache.getOrDefault(playerUuid, false);
    }

    @Nullable
    public ReplyTarget getLastReplyTarget(@NotNull UUID playerUuid) {
        return replyTargets.get(playerUuid);
    }

    // =========================================================================
    // 玩家上下线状态同步
    // =========================================================================

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        loadPlayerStateAsync(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        ignoreCache.remove(uuid);
        msgToggleCache.remove(uuid);
        socialSpyCache.remove(uuid);
    }

    private void loadPlayerStateAsync(@NotNull UUID uuid) {
        repository.listIgnoredAsync(uuid).thenAccept(set -> {
            Set<UUID> concurrent = ConcurrentHashMap.newKeySet();
            concurrent.addAll(set);
            ignoreCache.put(uuid, concurrent);
        }).exceptionally(ex -> {
            plugin().getLogger().log(Level.WARNING, "加载玩家屏蔽列表失败: " + uuid, ex);
            return null;
        });

        getPlayerFlag(uuid, KV_MSG_TOGGLE, false).thenAccept(val -> msgToggleCache.put(uuid, val));
        getPlayerFlag(uuid, KV_SOCIAL_SPY, false).thenAccept(val -> socialSpyCache.put(uuid, val));
    }

    // =========================================================================
    // 命令构建
    // =========================================================================

    @NotNull
    private CommandNode buildMsgCommand() {
        Argument<String> targetArg = Argument.string("player")
                .suggests((sender, ctx, current) -> suggestNetworkPlayers(sender, current));
        Argument<String> msgArg = Argument.greedyString("message");

        return CommandNode.literal("msg")
                .aliases("tell", "w", "m", "whisper")
                .description("向指定玩家发送跨服私聊")
                .permission(PERM_USE)
                .permissionDefault("true")
                .then(CommandNode.argument(targetArg)
                        .permission(PERM_USE)
                        .then(CommandNode.argument(msgArg)
                                .permission(PERM_USE)
                                .executes(this::handleMsg)));
    }

    @NotNull
    private CommandNode buildReplyCommand() {
        Argument<String> msgArg = Argument.greedyString("message");

        return CommandNode.literal("r")
                .aliases("reply")
                .description("快速回复最近一次私聊对象（支持跨服）")
                .permission(PERM_USE)
                .permissionDefault("true")
                .then(CommandNode.argument(msgArg)
                        .permission(PERM_USE)
                        .executes(this::handleReply));
    }

    @NotNull
    private CommandNode buildIgnoreCommand() {
        Argument<String> targetArg = Argument.string("player")
                .suggests((sender, ctx, current) -> suggestNetworkPlayers(sender, current));

        return CommandNode.literal("ignore")
                .description("屏蔽或取消屏蔽指定玩家的私聊")
                .permission(PERM_IGNORE)
                .permissionDefault("true")
                .then(CommandNode.argument(targetArg)
                        .permission(PERM_IGNORE)
                        .executes(this::handleIgnore));
    }

    @NotNull
    private CommandNode buildIgnoreListCommand() {
        return CommandNode.literal("ignorelist")
                .aliases("ignores")
                .description("查看已屏蔽的玩家列表")
                .permission(PERM_IGNORE)
                .permissionDefault("true")
                .executes(this::handleIgnoreList);
    }

    @NotNull
    private CommandNode buildMsgToggleCommand() {
        return CommandNode.literal("msgtoggle")
                .description("切换是否拒收他人私聊")
                .permission(PERM_TOGGLE)
                .permissionDefault("true")
                .executes(this::handleMsgToggle);
    }

    @NotNull
    private CommandNode buildSocialSpyCommand() {
        return CommandNode.literal("socialspy")
                .aliases("spy")
                .description("开启或关闭跨服私聊监控")
                .permission(PERM_SOCIALSPY)
                .permissionDefault("op")
                .executes(this::handleSocialSpy);
    }

    // =========================================================================
    // 命令执行逻辑
    // =========================================================================

    private void handleMsg(@NotNull CommandSender sender, @NotNull CommandContext ctx) {
        String targetInput = ctx.getRequired("player");
        String rawMessage = ctx.getRequired("message");
        if (rawMessage.isBlank()) {
            sendCore(sender, "common.invalid-args", "/msg <player> <message>");
            return;
        }

        UUID senderUuid = (sender instanceof Player p) ? p.getUniqueId() : CONSOLE_UUID;
        String senderName = sender.getName();
        boolean bypassIgnore = hasPermission(sender, PERM_BYPASS_IGNORE);
        boolean allowColor = hasPermission(sender, PERM_COLOR);

        // 1. 优先检查本地在线玩家
        Player localTarget = Bukkit.getPlayerExact(targetInput);
        if (localTarget != null && localTarget.isOnline()) {
            if (!moduleConfig().getBoolean("allow-self-message", false)
                    && senderUuid.equals(localTarget.getUniqueId())) {
                send(sender, "cannot-message-self");
                return;
            }
            deliverLocalPm(sender, senderUuid, senderName, localTarget, rawMessage, allowColor, bypassIgnore);
            return;
        }

        // 2. 通过 NetworkPlayerTracker 路由全网在线玩家
        Optional<NetworkPlayer> netOpt = networkPlayers().findPlayer(targetInput);
        if (netOpt.isEmpty()) {
            sendCore(sender, "common.player-offline", targetInput);
            return;
        }
        NetworkPlayer target = netOpt.get();
        if (!moduleConfig().getBoolean("allow-self-message", false)
                && senderUuid.equals(target.uuid())) {
            send(sender, "cannot-message-self");
            return;
        }
        if (target.server().equalsIgnoreCase(serverId())) {
            Player again = Bukkit.getPlayer(target.uuid());
            if (again == null || !again.isOnline()) {
                sendCore(sender, "common.player-offline", target.name());
                return;
            }
            deliverLocalPm(sender, senderUuid, senderName, again, rawMessage, allowColor, bypassIgnore);
            return;
        }

        sendCrossServerPm(sender, senderUuid, senderName, target, rawMessage, allowColor, bypassIgnore);
    }

    private void handleReply(@NotNull CommandSender sender, @NotNull CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        String rawMessage = ctx.getRequired("message");
        if (rawMessage.isBlank()) {
            sendCore(sender, "common.invalid-args", "/r <message>");
            return;
        }

        ReplyTarget last = replyTargets.get(player.getUniqueId());
        if (last == null) {
            send(player, "no-reply-target");
            return;
        }

        boolean bypassIgnore = hasPermission(player, PERM_BYPASS_IGNORE);
        boolean allowColor = hasPermission(player, PERM_COLOR);

        // 先查本地，再查全网（即便对方已切服，依然能够自动追踪到其当前所在节点）
        Player localTarget = Bukkit.getPlayer(last.uuid());
        if (localTarget != null && localTarget.isOnline()) {
            deliverLocalPm(player, player.getUniqueId(), player.getName(), localTarget, rawMessage, allowColor, bypassIgnore);
            return;
        }

        Optional<NetworkPlayer> netOpt = networkPlayers().findPlayer(last.uuid());
        if (netOpt.isEmpty()) {
            sendCore(player, "common.player-offline", last.name());
            return;
        }
        NetworkPlayer target = netOpt.get();
        if (target.server().equalsIgnoreCase(serverId())) {
            sendCore(player, "common.player-offline", target.name());
            return;
        }
        sendCrossServerPm(player, player.getUniqueId(), player.getName(), target, rawMessage, allowColor, bypassIgnore);
    }

    private void handleIgnore(@NotNull CommandSender sender, @NotNull CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        String targetName = ctx.getRequired("player");

        // 解析目标 UUID（优先在线/全网在线，再回退离线档案）
        Optional<NetworkPlayer> netOpt = networkPlayers().findPlayer(targetName);
        CompletableFuture<Optional<ResolvedPlayer>> resolvedFuture;
        if (netOpt.isPresent()) {
            NetworkPlayer np = netOpt.get();
            resolvedFuture = CompletableFuture.completedFuture(Optional.of(new ResolvedPlayer(np.uuid(), np.name())));
        } else {
            resolvedFuture = profiles().findByName(targetName)
                    .thenApply(opt -> opt.map(p -> new ResolvedPlayer(p.uuid(), p.name())));
        }

        UUID selfUuid = player.getUniqueId();
        resolvedFuture.thenAccept(opt -> {
            if (opt.isEmpty()) {
                sendCore(player, "common.player-not-found", targetName);
                return;
            }
            ResolvedPlayer target = opt.get();
            if (selfUuid.equals(target.uuid())) {
                send(player, "cannot-ignore-self");
                return;
            }
            repository.toggleIgnoreAsync(selfUuid, target.uuid()).thenAccept(added -> {
                Set<UUID> set = ignoreCache.computeIfAbsent(selfUuid, k -> ConcurrentHashMap.newKeySet());
                if (added) {
                    set.add(target.uuid());
                    send(player, "ignore-added", target.name());
                } else {
                    set.remove(target.uuid());
                    send(player, "ignore-removed", target.name());
                }
                publishCrossServer(ACTION_SYNC_STATE, b -> b
                        .put("type", added ? "ignore_add" : "ignore_remove")
                        .put("playerUuid", selfUuid)
                        .put("targetUuid", target.uuid()));
            }).exceptionally(ex -> {
                sendCore(player, "common.internal-error");
                return null;
            });
        });
    }

    private void handleIgnoreList(@NotNull CommandSender sender, @NotNull CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        UUID selfUuid = player.getUniqueId();
        repository.listIgnoredAsync(selfUuid).thenCompose(uuids -> {
            if (uuids.isEmpty()) {
                return CompletableFuture.completedFuture(Collections.<String>emptyList());
            }
            List<CompletableFuture<String>> lookups = new ArrayList<>(uuids.size());
            for (UUID targetUuid : uuids) {
                Optional<NetworkPlayer> online = networkPlayers().findPlayer(targetUuid);
                if (online.isPresent()) {
                    lookups.add(CompletableFuture.completedFuture(online.get().name()));
                } else {
                    lookups.add(profiles().findByUuid(targetUuid)
                            .thenApply(opt -> opt.map(PlayerProfile::name).orElse(targetUuid.toString())));
                }
            }
            return CompletableFuture.allOf(lookups.toArray(new CompletableFuture[0]))
                    .thenApply(v -> lookups.stream().map(CompletableFuture::join).toList());
        }).thenAccept(names -> {
            if (names.isEmpty()) {
                send(player, "ignore-list-empty");
                return;
            }
            sendPlain(player, "ignore-list-header", names.size());
            for (String name : names) {
                sendPlain(player, "ignore-list-entry", name);
            }
        }).exceptionally(ex -> {
            sendCore(player, "common.internal-error");
            return null;
        });
    }

    private void handleMsgToggle(@NotNull CommandSender sender, @NotNull CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        boolean next = !msgToggleCache.getOrDefault(uuid, false);
        msgToggleCache.put(uuid, next);
        setPlayerFlag(uuid, KV_MSG_TOGGLE, next).thenRun(() -> {
            send(player, next ? "toggle-on" : "toggle-off");
            publishCrossServer(ACTION_SYNC_STATE, b -> b
                    .put("type", "msgtoggle")
                    .put("playerUuid", uuid)
                    .put("value", next));
        });
    }

    private void handleSocialSpy(@NotNull CommandSender sender, @NotNull CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        boolean next = !socialSpyCache.getOrDefault(uuid, false);
        socialSpyCache.put(uuid, next);
        setPlayerFlag(uuid, KV_SOCIAL_SPY, next).thenRun(() -> {
            send(player, next ? "socialspy-on" : "socialspy-off");
            publishCrossServer(ACTION_SYNC_STATE, b -> b
                    .put("type", "socialspy")
                    .put("playerUuid", uuid)
                    .put("value", next));
        });
    }

    // =========================================================================
    // 本地与跨服私聊投递核心
    // =========================================================================

    private void deliverLocalPm(
            @NotNull CommandSender sender,
            @NotNull UUID senderUuid,
            @NotNull String senderName,
            @NotNull Player target,
            @NotNull String rawMessage,
            boolean allowColor,
            boolean bypassIgnore
    ) {
        UUID targetUuid = target.getUniqueId();
        if (!bypassIgnore) {
            if (msgToggleCache.getOrDefault(targetUuid, false)) {
                send(sender, "target-toggled", target.getName());
                return;
            }
            if (isCachedIgnoring(targetUuid, senderUuid)) {
                send(sender, "target-ignored", target.getName());
                return;
            }
        }

        Component msgComp = formatPmContent(rawMessage, allowColor);
        String localServer = serverId();

        sendPlain(sender, "format-sent", target.getName(), msgComp, localServer);
        sendPlain(target, "format-received", senderName, msgComp, localServer);
        playPmSound(target);

        if (!CONSOLE_UUID.equals(senderUuid)) {
            replyTargets.put(senderUuid, new ReplyTarget(targetUuid, target.getName(), localServer));
            replyTargets.put(targetUuid, new ReplyTarget(senderUuid, senderName, localServer));
        }

        broadcastSocialSpy(senderUuid, senderName, localServer, targetUuid, target.getName(), localServer, msgComp, true);
    }

    private void sendCrossServerPm(
            @NotNull CommandSender sender,
            @NotNull UUID senderUuid,
            @NotNull String senderName,
            @NotNull NetworkPlayer target,
            @NotNull String rawMessage,
            boolean allowColor,
            boolean bypassIgnore
    ) {
        if (!crossServer().isEnabled()) {
            send(sender, "cross-server-unavailable");
            return;
        }
        publishCrossServerTo(target.server(), ACTION_PM_SEND, b -> b
                .put("senderUuid", senderUuid)
                .put("senderName", senderName)
                .put("targetUuid", target.uuid())
                .put("targetName", target.name())
                .put("message", rawMessage)
                .put("allowColor", allowColor)
                .put("bypassIgnore", bypassIgnore));
    }

    private void onRemotePmSend(@NotNull CrossServerMessage msg) {
        UUID senderUuid = msg.getUuid("senderUuid");
        String senderName = msg.getString("senderName", "Unknown");
        UUID targetUuid = msg.getUuid("targetUuid");
        String targetName = msg.getString("targetName", "Unknown");
        String rawMessage = msg.getString("message", "");
        boolean allowColor = msg.getBoolean("allowColor", false);
        boolean bypassIgnore = msg.getBoolean("bypassIgnore", false);
        String sourceServer = msg.sourceServer();

        if (senderUuid == null || targetUuid == null) {
            return;
        }

        Player target = Bukkit.getPlayer(targetUuid);
        if (target == null || !target.isOnline()) {
            sendPmResult(sourceServer, "OFFLINE", senderUuid, targetUuid, targetName, rawMessage, allowColor);
            return;
        }

        if (!bypassIgnore) {
            if (msgToggleCache.getOrDefault(targetUuid, false)) {
                sendPmResult(sourceServer, "TOGGLED", senderUuid, targetUuid, target.getName(), rawMessage, allowColor);
                return;
            }
            if (isCachedIgnoring(targetUuid, senderUuid)) {
                sendPmResult(sourceServer, "IGNORED", senderUuid, targetUuid, target.getName(), rawMessage, allowColor);
                return;
            }
        }

        Component msgComp = formatPmContent(rawMessage, allowColor);
        sendPlain(target, "format-received-cross", senderName, msgComp, sourceServer);
        playPmSound(target);

        // 同步接收方的快捷回复目标
        if (!CONSOLE_UUID.equals(senderUuid)) {
            replyTargets.put(targetUuid, new ReplyTarget(senderUuid, senderName, sourceServer));
        }

        // 回执发送方服务器（触发发送方展示并同步其快捷回复对象）
        sendPmResult(sourceServer, "OK", senderUuid, targetUuid, target.getName(), rawMessage, allowColor);

        // 向本服及其他所有子服的 SocialSpy 管理员广播
        broadcastSocialSpy(senderUuid, senderName, sourceServer, targetUuid, target.getName(), serverId(), msgComp, true);
    }

    private void sendPmResult(
            @NotNull String sourceServer,
            @NotNull String status,
            @NotNull UUID senderUuid,
            @NotNull UUID targetUuid,
            @NotNull String targetName,
            @NotNull String rawMessage,
            boolean allowColor
    ) {
        publishCrossServerTo(sourceServer, ACTION_PM_RESULT, b -> b
                .put("status", status)
                .put("senderUuid", senderUuid)
                .put("targetUuid", targetUuid)
                .put("targetName", targetName)
                .put("targetServer", serverId())
                .put("message", rawMessage)
                .put("allowColor", allowColor));
    }

    private void onRemotePmResult(@NotNull CrossServerMessage msg) {
        String status = msg.getString("status", "OFFLINE");
        UUID senderUuid = msg.getUuid("senderUuid");
        UUID targetUuid = msg.getUuid("targetUuid");
        String targetName = msg.getString("targetName", "Unknown");
        String targetServer = msg.getString("targetServer", msg.sourceServer());
        String rawMessage = msg.getString("message", "");
        boolean allowColor = msg.getBoolean("allowColor", false);

        if (senderUuid == null) {
            return;
        }
        CommandSender sender = CONSOLE_UUID.equals(senderUuid)
                ? Bukkit.getConsoleSender()
                : Bukkit.getPlayer(senderUuid);
        if (sender == null) {
            return;
        }

        switch (status) {
            case "OK" -> {
                Component msgComp = formatPmContent(rawMessage, allowColor);
                sendPlain(sender, "format-sent-cross", targetName, msgComp, targetServer);
                if (targetUuid != null && !CONSOLE_UUID.equals(senderUuid)) {
                    replyTargets.put(senderUuid, new ReplyTarget(targetUuid, targetName, targetServer));
                }
            }
            case "TOGGLED" -> send(sender, "target-toggled", targetName);
            case "IGNORED" -> send(sender, "target-ignored", targetName);
            default -> sendCore(sender, "common.player-offline", targetName);
        }
    }

    private void onRemotePmSpy(@NotNull CrossServerMessage msg) {
        UUID senderUuid = msg.getUuid("senderUuid");
        UUID targetUuid = msg.getUuid("targetUuid");
        String senderName = msg.getString("senderName", "Unknown");
        String targetName = msg.getString("targetName", "Unknown");
        String sourceServer = msg.getString("sourceServer", msg.sourceServer());
        String targetServer = msg.getString("targetServer", msg.sourceServer());
        String rawMessage = msg.getString("message", "");

        deliverLocalSocialSpy(senderUuid, senderName, sourceServer, targetUuid, targetName, targetServer, Component.text(rawMessage));
    }

    private void onRemoteStateSync(@NotNull CrossServerMessage msg) {
        String type = msg.getString("type", "");
        UUID playerUuid = msg.getUuid("playerUuid");
        if (playerUuid == null) {
            return;
        }
        switch (type) {
            case "msgtoggle" -> msgToggleCache.put(playerUuid, msg.getBoolean("value", false));
            case "socialspy" -> socialSpyCache.put(playerUuid, msg.getBoolean("value", false));
            case "ignore_add" -> {
                UUID targetUuid = msg.getUuid("targetUuid");
                if (targetUuid != null) {
                    ignoreCache.computeIfAbsent(playerUuid, k -> ConcurrentHashMap.newKeySet()).add(targetUuid);
                }
            }
            case "ignore_remove" -> {
                UUID targetUuid = msg.getUuid("targetUuid");
                if (targetUuid != null) {
                    Set<UUID> set = ignoreCache.get(playerUuid);
                    if (set != null) {
                        set.remove(targetUuid);
                    }
                }
            }
            default -> {
            }
        }
    }

    private void broadcastSocialSpy(
            @NotNull UUID senderUuid,
            @NotNull String senderName,
            @NotNull String sourceServer,
            @NotNull UUID targetUuid,
            @NotNull String targetName,
            @NotNull String targetServer,
            @NotNull Component msgComp,
            boolean publishRemote
    ) {
        deliverLocalSocialSpy(senderUuid, senderName, sourceServer, targetUuid, targetName, targetServer, msgComp);
        if (publishRemote && crossServer().isEnabled()) {
            String plain = net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(msgComp);
            publishCrossServer(ACTION_PM_SPY, b -> b
                    .put("senderUuid", senderUuid)
                    .put("senderName", senderName)
                    .put("sourceServer", sourceServer)
                    .put("targetUuid", targetUuid)
                    .put("targetName", targetName)
                    .put("targetServer", targetServer)
                    .put("message", plain));
        }
    }

    private void deliverLocalSocialSpy(
            @Nullable UUID senderUuid,
            @NotNull String senderName,
            @NotNull String sourceServer,
            @Nullable UUID targetUuid,
            @NotNull String targetName,
            @NotNull String targetServer,
            @NotNull Component msgComp
    ) {
        if (isMessageSilenced(null, "socialspy-format")) {
            return;
        }
        Component line = component("socialspy-format", senderName, targetName, msgComp, sourceServer, targetServer);
        for (Player player : Bukkit.getOnlinePlayers()) {
            UUID uid = player.getUniqueId();
            if (uid.equals(senderUuid) || uid.equals(targetUuid)) {
                continue;
            }
            if (socialSpyCache.getOrDefault(uid, false) && hasPermission(player, PERM_SOCIALSPY)) {
                coreMessages().sendComponent(player, line);
            }
        }
        if (moduleConfig().getBoolean("socialspy-log-console", false)) {
            coreMessages().sendComponent(Bukkit.getConsoleSender(), line);
        }
    }

    // =========================================================================
    // 辅助工具
    // =========================================================================

    private boolean isCachedIgnoring(@NotNull UUID playerUuid, @NotNull UUID senderUuid) {
        Set<UUID> ignored = ignoreCache.get(playerUuid);
        return ignored != null && ignored.contains(senderUuid);
    }

    @NotNull
    private Component formatPmContent(@NotNull String raw, boolean allowColor) {
        if (allowColor) {
            return AMPERSAND_LEGACY.deserialize(raw);
        }
        return Component.text(raw);
    }

    private void playPmSound(@NotNull Player target) {
        if (!moduleConfig().getBoolean("sound.enabled", true)) {
            return;
        }
        String soundName = moduleConfig().getString("sound.name", "entity.experience_orb.pickup");
        if (soundName == null || soundName.isBlank()) {
            return;
        }
        float volume = (float) moduleConfig().getDouble("sound.volume", 0.8);
        float pitch = (float) moduleConfig().getDouble("sound.pitch", 1.4);
        ModuleContext ctx = getContext();
        if (ctx == null) {
            return;
        }
        ctx.runTask(target, () -> {
            if (!target.isOnline()) {
                return;
            }
            try {
                String normalized = (soundName.contains(":") || soundName.contains("."))
                        ? soundName.trim().toLowerCase(Locale.ROOT)
                        : "minecraft:" + soundName.trim().toLowerCase(Locale.ROOT).replace('_', '.');
                target.playSound(Sound.sound(Key.key(normalized), Sound.Source.MASTER, volume, pitch));
            } catch (Throwable ignored) {
            }
        });
    }

    @NotNull
    private List<String> suggestNetworkPlayers(@NotNull CommandSender sender, @NotNull String current) {
        List<String> matched = new ArrayList<>(networkPlayers().matchOnlinePlayerNames(current));
        if (sender instanceof Player p) {
            matched.removeIf(name -> name.equalsIgnoreCase(p.getName()));
        }
        return matched;
    }

    @NotNull
    private String toggleOnText() {
        return moduleConfig().getString("papi.toggle-on", "on");
    }

    @NotNull
    private String toggleOffText() {
        return moduleConfig().getString("papi.toggle-off", "off");
    }

    private record ResolvedPlayer(@NotNull UUID uuid, @NotNull String name) {
    }
}
