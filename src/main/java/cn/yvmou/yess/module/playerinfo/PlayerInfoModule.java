package cn.yvmou.yess.module.playerinfo;

import cn.yvmou.ylib.command.args.Argument;
import cn.yvmou.ylib.command.context.CommandContext;
import cn.yvmou.ylib.command.tree.CommandNode;
import cn.yvmou.ylib.module.ModuleContext;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.EssModule;
import cn.yvmou.yess.core.ModuleIds;
import cn.yvmou.yess.core.PlayerProfile;
import cn.yvmou.yess.sync.CrossServerMessage;
import cn.yvmou.yess.sync.NetworkPlayer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.text.DecimalFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 玩家档案、全网在线列表与游玩时长模块（{@code player-info}）。
 * <p>
 * 提供 {@code /seen}、{@code /whois}（含跨服远端实时快照查询）、{@code /list}（按子服分组展示全网在线玩家）
 * 以及 {@code /playtime [player|top [page]]}。
 * </p>
 */
public final class PlayerInfoModule extends EssModule {

    public static final String PERM_SEEN = "yess.info.seen";
    public static final String PERM_SEEN_IP = "yess.info.seen.ip";
    public static final String PERM_WHOIS = "yess.info.whois";
    public static final String PERM_WHOIS_IP = "yess.info.whois.ip";
    public static final String PERM_LIST = "yess.info.list";
    public static final String PERM_LIST_VANISHED = "yess.info.list.vanished";
    public static final String PERM_PLAYTIME = "yess.info.playtime";
    public static final String PERM_PLAYTIME_OTHERS = "yess.info.playtime.others";

    public static final String ACTION_WHOIS_REQUEST = "whois_request";
    public static final String ACTION_WHOIS_RESPONSE = "whois_response";

    private static final DecimalFormat ONE_DECIMAL = new DecimalFormat("0.#");

    private final Map<String, CompletableFuture<Optional<LiveWhoisSnapshot>>> pendingWhois = new ConcurrentHashMap<>();
    private PlaytimeLeaderboardRepository leaderboardRepo;

    public record LiveWhoisSnapshot(
            @NotNull String server,
            @NotNull String world,
            int x,
            int y,
            int z,
            double health,
            double maxHealth,
            int foodLevel,
            @NotNull String gameMode,
            boolean allowFlight,
            boolean flying,
            boolean godMode,
            int ping
    ) {
    }

    public PlayerInfoModule(@NotNull YEssPlugin plugin) {
        super(plugin, ModuleIds.PLAYER_INFO, "玩家档案与在线列表", "跨服玩家档案查询（/seen、/whois）、全网在线列表（/list）与游玩时长排行（/playtime）");
    }

    @Override
    protected void onModuleEnable(@NotNull ModuleContext context) {
        this.leaderboardRepo = new PlaytimeLeaderboardRepository(storage());

        subscribeCrossServer(ACTION_WHOIS_REQUEST, this::handleRemoteWhoisRequest);
        subscribeCrossServer(ACTION_WHOIS_RESPONSE, this::handleRemoteWhoisResponse);

        context.registerCommand(buildSeenCommand());
        context.registerCommand(buildWhoisCommand());
        context.registerCommand(buildListCommand());
        context.registerCommand(buildPlaytimeCommand());
    }

    @Override
    protected void onModuleDisable() {
        for (CompletableFuture<Optional<LiveWhoisSnapshot>> future : pendingWhois.values()) {
            future.complete(Optional.empty());
        }
        pendingWhois.clear();
    }

    @NotNull
    public PlaytimeLeaderboardRepository leaderboardRepository() {
        return leaderboardRepo;
    }

    // ==================== 命令构造 ====================

    private CommandNode buildSeenCommand() {
        return CommandNode.literal("seen")
                .description("查询玩家在线状态、入服与离线时长")
                .permission(PERM_SEEN)
                .then(CommandNode.argument(networkPlayerNameArg("player"))
                        .permission(PERM_SEEN)
                        .executes(this::handleSeen));
    }

    private CommandNode buildWhoisCommand() {
        return CommandNode.literal("whois")
                .description("查看玩家完整跨服档案与实时状态")
                .permission(PERM_WHOIS)
                .then(CommandNode.argument(networkPlayerNameArg("player"))
                        .permission(PERM_WHOIS)
                        .executes(this::handleWhois));
    }

    private CommandNode buildListCommand() {
        return CommandNode.literal("list")
                .aliases("online", "who")
                .description("查看全网跨服在线玩家列表")
                .permission(PERM_LIST)
                .executes(this::handleList);
    }

    private CommandNode buildPlaytimeCommand() {
        return CommandNode.literal("playtime")
                .aliases("pt")
                .description("查询累计游玩时长与全服排行")
                .permission(PERM_PLAYTIME)
                .executes(this::handlePlaytimeSelf)
                .then(CommandNode.literal("top")
                        .permission(PERM_PLAYTIME)
                        .executes((s, c) -> handlePlaytimeTop(s, 1))
                        .then(CommandNode.argument(Argument.integer("page"))
                                .permission(PERM_PLAYTIME)
                                .executes((s, c) -> handlePlaytimeTop(s, c.getRequired("page")))))
                .then(CommandNode.argument(networkPlayerNameArg("player"))
                        .permission(PERM_PLAYTIME_OTHERS)
                        .executes(this::handlePlaytimeOther));
    }

    private Argument<String> networkPlayerNameArg(@NotNull String name) {
        return Argument.string(name).suggests((sender, ctx, current) ->
                networkPlayers().matchOnlinePlayerNames(current == null ? "" : current));
    }

    // ==================== /seen ====================

    private void handleSeen(CommandSender sender, CommandContext ctx) {
        String targetName = ctx.getRequired("player");
        boolean showIp = hasPermission(sender, PERM_SEEN_IP);

        profiles().findByName(targetName).whenComplete((optProfile, err) -> {
            if (err != null) {
                sendCore(sender, "common.internal-error");
                return;
            }
            if (optProfile.isEmpty()) {
                sendCore(sender, "common.player-not-found", targetName);
                return;
            }
            PlayerProfile profile = optProfile.get();
            Optional<NetworkPlayer> online = networkPlayers().findPlayer(profile.uuid());

            dispatchToSender(sender, () -> {
                sendPlain(sender, "seen-header", profile.name());
                if (online.isPresent()) {
                    sendPlain(sender, "seen-status-online", online.get().server());
                } else {
                    long offlineSec = Math.max(0L, (System.currentTimeMillis() - profile.lastSeen()) / 1000L);
                    sendPlain(sender, "seen-status-offline", PlayerProfile.formatPlaytime(offlineSec), profile.lastServer());
                }
                sendPlain(sender, "seen-first-join", formatTimestamp(profile.firstJoin()));
                sendPlain(sender, "seen-last-seen", formatTimestamp(profile.lastSeen()));
                sendPlain(sender, "seen-playtime", profile.formattedPlaytime());
                if (showIp && profile.lastIp() != null && !profile.lastIp().isBlank()) {
                    sendPlain(sender, "seen-ip", profile.lastIp());
                }
                sendPlain(sender, "seen-footer");
            });
        });
    }

    // ==================== /whois ====================

    private void handleWhois(CommandSender sender, CommandContext ctx) {
        String targetName = ctx.getRequired("player");
        boolean showIp = hasPermission(sender, PERM_SEEN_IP) || hasPermission(sender, PERM_WHOIS_IP);

        profiles().findByName(targetName).whenComplete((optProfile, err) -> {
            if (err != null) {
                sendCore(sender, "common.internal-error");
                return;
            }
            Player localPlayer = Bukkit.getPlayerExact(targetName);
            if (optProfile.isEmpty() && localPlayer == null) {
                sendCore(sender, "common.player-not-found", targetName);
                return;
            }

            PlayerProfile profile = optProfile.orElseGet(() -> new PlayerProfile(
                    localPlayer.getUniqueId(),
                    localPlayer.getName(),
                    System.currentTimeMillis(),
                    System.currentTimeMillis(),
                    serverId(),
                    0L,
                    null
            ));

            // 1. 本地在线：直接切到目标实体线程采集完整实时数据
            Player onlineLocal = Bukkit.getPlayer(profile.uuid());
            if (onlineLocal != null && onlineLocal.isOnline()) {
                collectLocalWhoisSnapshot(onlineLocal).whenComplete((snapshot, snapErr) ->
                        renderWhois(sender, profile, onlineLocal.isOnline() ? serverId() : null,
                                snapErr == null ? snapshot : null, false, showIp));
                return;
            }

            // 2. 远端节点在线：通过跨服总线尝试拉取实时快照，超时或跨服关闭时优雅降级基础档案
            Optional<NetworkPlayer> remoteOnline = networkPlayers().findPlayer(profile.uuid());
            if (remoteOnline.isPresent()) {
                String remoteServer = remoteOnline.get().server();
                queryRemoteWhois(remoteServer, profile.uuid()).whenComplete((snapOpt, snapErr) -> {
                    LiveWhoisSnapshot snap = (snapErr == null && snapOpt != null) ? snapOpt.orElse(null) : null;
                    renderWhois(sender, profile, remoteServer, snap, snap == null, showIp);
                });
                return;
            }

            // 3. 离线玩家：展示持久化的基础档案
            renderWhois(sender, profile, null, null, false, showIp);
        });
    }

    private void renderWhois(
            @NotNull CommandSender sender,
            @NotNull PlayerProfile profile,
            @Nullable String onlineServer,
            @Nullable LiveWhoisSnapshot live,
            boolean remoteFallbackNote,
            boolean showIp
    ) {
        dispatchToSender(sender, () -> {
            sendPlain(sender, "whois-header", profile.name());
            sendPlain(sender, "whois-uuid", profile.uuid().toString());
            if (onlineServer != null) {
                sendPlain(sender, "whois-server-online", onlineServer);
            } else {
                sendPlain(sender, "whois-server-offline", profile.lastServer());
            }
            if (live != null) {
                sendPlain(sender, "whois-location", live.world(), live.x(), live.y(), live.z());
                sendPlain(sender, "whois-vitals",
                        ONE_DECIMAL.format(live.health()),
                        ONE_DECIMAL.format(live.maxHealth()),
                        live.foodLevel());
                String flyText = live.flying() ? "飞行中" : (live.allowFlight() ? "允许" : "关闭");
                String godText = live.godMode() ? "开启" : "关闭";
                sendPlain(sender, "whois-mode", live.gameMode(), flyText, godText, live.ping());
            } else if (remoteFallbackNote) {
                sendPlain(sender, "whois-remote-fallback");
            }
            sendPlain(sender, "whois-playtime", profile.formattedPlaytime(), formatTimestamp(profile.firstJoin()));
            if (showIp && profile.lastIp() != null && !profile.lastIp().isBlank()) {
                sendPlain(sender, "whois-ip", profile.lastIp());
            }
            sendPlain(sender, "whois-footer");
        });
    }

    private CompletableFuture<LiveWhoisSnapshot> collectLocalWhoisSnapshot(@NotNull Player target) {
        CompletableFuture<Boolean> godFuture = storage()
                .getPlayerFlagAsync(target.getUniqueId(), ModuleIds.PLAYER_UTILITY, "god", false)
                .exceptionally(ex -> false);
        CompletableFuture<LiveWhoisSnapshot> result = new CompletableFuture<>();
        godFuture.whenComplete((godKv, ignored) -> {
            ModuleContext ctx = getContext();
            if (ctx == null) {
                result.complete(null);
                return;
            }
            ctx.runTask(target, () -> {
                if (!target.isOnline()) {
                    result.complete(null);
                    return;
                }
                Location loc = target.getLocation();
                String worldName = loc.getWorld() == null ? "unknown" : loc.getWorld().getName();
                AttributeInstance maxHpAttr = target.getAttribute(Attribute.MAX_HEALTH);
                double maxHp = maxHpAttr != null ? maxHpAttr.getValue() : 20.0;
                boolean godMode = Boolean.TRUE.equals(godKv) || target.isInvulnerable();
                result.complete(new LiveWhoisSnapshot(
                        serverId(),
                        worldName,
                        loc.getBlockX(),
                        loc.getBlockY(),
                        loc.getBlockZ(),
                        target.getHealth(),
                        maxHp,
                        target.getFoodLevel(),
                        target.getGameMode().name(),
                        target.getAllowFlight(),
                        target.isFlying(),
                        godMode,
                        target.getPing()
                ));
            });
        });
        return result;
    }

    private CompletableFuture<Optional<LiveWhoisSnapshot>> queryRemoteWhois(@NotNull String targetServer, @NotNull UUID targetUuid) {
        if (!crossServer().isEnabled()) {
            return CompletableFuture.completedFuture(Optional.empty());
        }
        String reqId = UUID.randomUUID().toString();
        long timeoutMs = Math.max(200L, moduleConfig().getLong("whois.remote-query-timeout-ms", 1500L));
        CompletableFuture<Optional<LiveWhoisSnapshot>> future = new CompletableFuture<>();
        pendingWhois.put(reqId, future);

        publishCrossServerTo(targetServer, ACTION_WHOIS_REQUEST, b -> b
                .put("requestId", reqId)
                .put("targetUuid", targetUuid));

        return future.completeOnTimeout(Optional.empty(), timeoutMs, TimeUnit.MILLISECONDS)
                .whenComplete((res, ex) -> pendingWhois.remove(reqId));
    }

    private void handleRemoteWhoisRequest(@NotNull CrossServerMessage msg) {
        String reqId = msg.getString("requestId");
        UUID targetUuid = msg.getUuid("targetUuid");
        if (reqId == null || targetUuid == null) {
            return;
        }
        Player target = Bukkit.getPlayer(targetUuid);
        if (target == null || !target.isOnline()) {
            return;
        }
        collectLocalWhoisSnapshot(target).whenComplete((snap, err) -> {
            if (err != null || snap == null) {
                return;
            }
            publishCrossServerTo(msg.sourceServer(), ACTION_WHOIS_RESPONSE, b -> b
                    .put("requestId", reqId)
                    .put("server", snap.server())
                    .put("world", snap.world())
                    .put("x", snap.x())
                    .put("y", snap.y())
                    .put("z", snap.z())
                    .put("health", snap.health())
                    .put("maxHealth", snap.maxHealth())
                    .put("food", snap.foodLevel())
                    .put("gameMode", snap.gameMode())
                    .put("allowFlight", snap.allowFlight())
                    .put("flying", snap.flying())
                    .put("godMode", snap.godMode())
                    .put("ping", snap.ping()));
        });
    }

    private void handleRemoteWhoisResponse(@NotNull CrossServerMessage msg) {
        String reqId = msg.getString("requestId");
        if (reqId == null) {
            return;
        }
        CompletableFuture<Optional<LiveWhoisSnapshot>> future = pendingWhois.remove(reqId);
        if (future == null) {
            return;
        }
        LiveWhoisSnapshot snap = new LiveWhoisSnapshot(
                msg.getString("server", msg.sourceServer()),
                msg.getString("world", "unknown"),
                msg.getInt("x", 0),
                msg.getInt("y", 0),
                msg.getInt("z", 0),
                msg.getDouble("health", 20.0),
                msg.getDouble("maxHealth", 20.0),
                msg.getInt("food", 20),
                msg.getString("gameMode", "SURVIVAL"),
                msg.getBoolean("allowFlight", false),
                msg.getBoolean("flying", false),
                msg.getBoolean("godMode", false),
                msg.getInt("ping", 0)
        );
        future.complete(Optional.of(snap));
    }

    // ==================== /list ====================

    private void handleList(CommandSender sender, CommandContext ctx) {
        boolean respectVanish = moduleConfig().getBoolean("list.respect-vanish", true)
                && sender instanceof Player
                && !hasPermission(sender, PERM_LIST_VANISHED);
        String separator = moduleConfig().getString("list.player-separator", ", ");
        String localServer = serverId();

        Collection<NetworkPlayer> all = networkPlayers().getOnlinePlayers();
        Map<String, List<String>> grouped = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        int totalVisible = 0;

        for (NetworkPlayer np : all) {
            if (respectVanish && np.server().equalsIgnoreCase(localServer)) {
                Player localTarget = Bukkit.getPlayer(np.uuid());
                if (localTarget != null && !((Player) sender).canSee(localTarget)) {
                    continue;
                }
            }
            grouped.computeIfAbsent(np.server(), k -> new ArrayList<>()).add(np.name());
            totalVisible++;
        }

        // 本服置顶显示，其余节点按字母序排列
        Map<String, List<String>> ordered = new LinkedHashMap<>();
        for (Map.Entry<String, List<String>> entry : grouped.entrySet()) {
            entry.getValue().sort(String.CASE_INSENSITIVE_ORDER);
            if (entry.getKey().equalsIgnoreCase(localServer)) {
                ordered.put(entry.getKey(), entry.getValue());
            }
        }
        for (Map.Entry<String, List<String>> entry : grouped.entrySet()) {
            if (!entry.getKey().equalsIgnoreCase(localServer)) {
                ordered.put(entry.getKey(), entry.getValue());
            }
        }

        sendPlain(sender, "list-header", totalVisible);
        if (ordered.isEmpty()) {
            sendPlain(sender, "list-empty");
        } else {
            for (Map.Entry<String, List<String>> entry : ordered.entrySet()) {
                List<String> names = entry.getValue();
                sendPlain(sender, "list-server-line", entry.getKey(), names.size(), String.join(separator, names));
            }
        }
        sendPlain(sender, "list-footer");
    }

    // ==================== /playtime ====================

    private void handlePlaytimeSelf(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        long liveSeconds = profiles().getLivePlaytimeSeconds(player.getUniqueId());
        send(player, "playtime-self", PlayerProfile.formatPlaytime(liveSeconds));
    }

    private void handlePlaytimeOther(CommandSender sender, CommandContext ctx) {
        String targetName = ctx.getRequired("player");
        if (sender instanceof Player p && p.getName().equalsIgnoreCase(targetName)) {
            handlePlaytimeSelf(sender, ctx);
            return;
        }
        if (!requirePermission(sender, PERM_PLAYTIME_OTHERS)) {
            return;
        }
        profiles().findByName(targetName).whenComplete((optProfile, err) -> {
            if (err != null) {
                sendCore(sender, "common.internal-error");
                return;
            }
            if (optProfile.isEmpty()) {
                sendCore(sender, "common.player-not-found", targetName);
                return;
            }
            PlayerProfile profile = optProfile.get();
            dispatchToSender(sender, () ->
                    send(sender, "playtime-other", profile.name(), profile.formattedPlaytime()));
        });
    }

    private void handlePlaytimeTop(CommandSender sender, int requestedPage) {
        int pageSize = Math.max(1, moduleConfig().getInt("playtime.top-page-size", 10));
        int maxEntries = Math.max(pageSize, moduleConfig().getInt("playtime.top-max-entries", 100));

        leaderboardRepo.queryPageAsync(requestedPage, pageSize, maxEntries).whenComplete((page, err) -> {
            if (err != null) {
                sendCore(sender, "common.internal-error");
                return;
            }
            dispatchToSender(sender, () -> {
                if (page.entries().isEmpty()) {
                    send(sender, "playtime-top-empty");
                    return;
                }
                sendPlain(sender, "playtime-top-header", page.page(), page.totalPages());
                for (PlaytimeLeaderboardRepository.PlaytimeEntry entry : page.entries()) {
                    long seconds = Math.max(entry.playtimeSeconds(), profiles().getLivePlaytimeSeconds(entry.uuid()));
                    sendPlain(sender, "playtime-top-entry",
                            entry.rank(),
                            entry.name(),
                            PlayerProfile.formatPlaytime(seconds),
                            entry.lastServer());
                }
                sendPlain(sender, "playtime-top-footer");
            });
        });
    }

    // ==================== 辅助工具 ====================

    private void dispatchToSender(@NotNull CommandSender sender, @NotNull Runnable task) {
        ModuleContext ctx = getContext();
        if (ctx == null) {
            return;
        }
        if (sender instanceof Player player) {
            ctx.runTask(player, () -> {
                if (player.isOnline()) {
                    task.run();
                }
            });
        } else {
            task.run();
        }
    }

    @NotNull
    private String formatTimestamp(long epochMillis) {
        if (epochMillis <= 0L) {
            return "-";
        }
        String pattern = moduleConfig().getString("date-format", "yyyy-MM-dd HH:mm:ss");
        String tz = moduleConfig().getString("timezone", "");
        ZoneId zone;
        try {
            zone = (tz == null || tz.isBlank()) ? ZoneId.systemDefault() : ZoneId.of(tz.trim());
        } catch (Exception ignored) {
            zone = ZoneId.systemDefault();
        }
        DateTimeFormatter fmt;
        try {
            fmt = DateTimeFormatter.ofPattern(pattern).withZone(zone);
        } catch (Exception ignored) {
            fmt = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(zone);
        }
        return fmt.format(Instant.ofEpochMilli(epochMillis));
    }
}
