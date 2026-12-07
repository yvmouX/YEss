package cn.yvmou.yess.module.warp;

import cn.yvmou.ylib.command.args.Argument;
import cn.yvmou.ylib.command.context.CommandContext;
import cn.yvmou.ylib.command.tree.CommandNode;
import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.module.ModuleContext;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.EssModule;
import cn.yvmou.yess.core.ModuleIds;
import cn.yvmou.yess.core.ServerLocation;
import cn.yvmou.yess.sync.CrossServerMessage;
import cn.yvmou.yess.sync.CrossServerTeleportService;
import cn.yvmou.yess.sync.NetworkPlayer;
import cn.yvmou.yess.sync.TeleportOptions;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Level;
import java.util.regex.Pattern;

/**
 * {@code warp} 模块 — 跨服公共地标系统（独立权限、描述、点击直传与跨服缓存同步）。
 */
public final class WarpModule extends EssModule {

    public static final String PERM_SET = "yess.warp.set";
    public static final String PERM_USE = "yess.warp.use";
    public static final String PERM_USE_PREFIX = "yess.warp.use.";
    public static final String PERM_USE_ALL = "yess.warp.use.*";
    public static final String PERM_DELETE = "yess.warp.delete";
    public static final String PERM_LIST = "yess.warp.list";
    public static final String PERM_OTHERS = "yess.warp.others";
    public static final String PERM_BYPASS_WARMUP = "yess.warp.bypass-warmup";
    public static final String PERM_BYPASS_COOLDOWN = "yess.warp.bypass-cooldown";

    public static final String ACTION_SYNC_WARP = "sync_warp";
    public static final String ACTION_DELETE_WARP = "delete_warp";
    public static final String ACTION_FORCE_WARP = "force_warp";

    private static final Pattern VALID_WARP_NAME = Pattern.compile("^[a-zA-Z0-9_\\-\\u4e00-\\u9fa5]{1,32}$");

    private WarpRepository repository;
    private final Map<String, WarpRecord> warpCache = new ConcurrentHashMap<>();
    private final Map<UUID, Long> cooldownExpiresAt = new ConcurrentHashMap<>();

    public WarpModule(@NotNull YEssPlugin plugin) {
        super(plugin, ModuleIds.WARP, "公共地标", "跨服公共传送地标（/setwarp、/warp、/delwarp、/warps、独立地标权限）");
    }

    @Override
    protected void initSchema(@NotNull Database database) throws Exception {
        WarpRepository.migrate(migration(), database);
    }

    @Override
    protected void onModuleEnable(@NotNull ModuleContext context) {
        this.repository = new WarpRepository(storage());
        this.warpCache.clear();
        this.cooldownExpiresAt.clear();

        refreshCacheAsync();

        context.registerCommand(buildSetWarpCommand());
        context.registerCommand(buildWarpCommand());
        context.registerCommand(buildDelWarpCommand());
        context.registerCommand(buildWarpsCommand());

        subscribeCrossServer(ACTION_SYNC_WARP, this::handleRemoteSyncWarp);
        subscribeCrossServer(ACTION_DELETE_WARP, this::handleRemoteDeleteWarp);
        subscribeCrossServer(ACTION_FORCE_WARP, this::handleRemoteForceWarp);
    }

    @Override
    protected void onModuleReload() {
        refreshCacheAsync();
    }

    @Override
    protected void onModuleDisable() {
        warpCache.clear();
        cooldownExpiresAt.clear();
    }

    // ==================== 公开查询与权限校验 ====================

    @NotNull
    public WarpRepository repository() {
        return repository;
    }

    @NotNull
    public Map<String, WarpRecord> getCachedWarps() {
        return Collections.unmodifiableMap(warpCache);
    }

    @NotNull
    public Optional<WarpRecord> getCachedWarp(@NotNull String warpName) {
        return Optional.ofNullable(warpCache.get(WarpRepository.normalizeName(warpName)));
    }

    public boolean isValidWarpName(@Nullable String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        int maxLen = Math.max(1, Math.min(64, moduleConfig().getInt("max-name-length", 32)));
        String trimmed = name.trim();
        return trimmed.length() <= maxLen && VALID_WARP_NAME.matcher(trimmed).matches();
    }

    /**
     * 检查发送者是否有权使用指定地标。
     */
    public boolean canUseWarp(@NotNull CommandSender sender, @NotNull WarpRecord warp) {
        boolean globalPerWarp = moduleConfig().getBoolean("per-warp-permission", false);
        return checkWarpPermission(sender, warp, globalPerWarp);
    }

    public static boolean checkWarpPermission(
            @NotNull CommandSender sender,
            @NotNull WarpRecord warp,
            boolean globalPerWarpPermission
    ) {
        if (sender.hasPermission("yess.admin") || sender.hasPermission(PERM_USE_ALL)) {
            return true;
        }
        if (globalPerWarpPermission || warp.permissionRequired()) {
            return sender.hasPermission(PERM_USE_PREFIX + WarpRepository.normalizeName(warp.warpName()));
        }
        return sender.hasPermission(PERM_USE);
    }

    public void refreshCacheAsync() {
        if (repository == null) {
            return;
        }
        repository.findAllAsync().whenComplete((all, err) -> {
            if (err != null) {
                plugin().getLogger().log(Level.WARNING, "异步加载公共地标缓存失败", err);
                return;
            }
            warpCache.clear();
            if (all != null) {
                warpCache.putAll(all);
            }
        });
    }

    // ==================== 命令构建 ====================

    private CommandNode buildSetWarpCommand() {
        Argument<String> nameArg = Argument.string("name");
        Argument<String> descArg = Argument.greedyString("description");

        return CommandNode.literal("setwarp")
                .description("创建或更新公共地标")
                .permission(PERM_SET)
                .permissionDefault("op")
                .then(CommandNode.argument(nameArg)
                        .permission(PERM_SET)
                        .executes(this::handleSetWarp)
                        .then(CommandNode.argument(descArg)
                                .permission(PERM_SET)
                                .executes(this::handleSetWarp)));
    }

    private CommandNode buildWarpCommand() {
        Argument<String> nameArg = Argument.string("name")
                .suggests((sender, ctx, current) -> suggestAllowedWarps(sender, current));
        Argument<String> playerArg = Argument.string("player")
                .suggests((sender, ctx, current) -> networkPlayers().matchOnlinePlayerNames(current));

        return CommandNode.literal("warp")
                .description("传送至指定公共地标")
                .permission(PERM_USE)
                .permissionDefault("true")
                .executes(this::handleWarpsList)
                .then(CommandNode.argument(nameArg)
                        .permission(PERM_USE)
                        .executes(this::handleWarpSelf)
                        .then(CommandNode.argument(playerArg)
                                .permission(PERM_OTHERS)
                                .permissionDefault("op")
                                .executes(this::handleWarpOther)));
    }

    private CommandNode buildDelWarpCommand() {
        Argument<String> nameArg = Argument.string("name")
                .suggests((sender, ctx, current) -> suggestAllWarps(current));

        return CommandNode.literal("delwarp")
                .aliases("rmwarp")
                .description("删除指定公共地标")
                .permission(PERM_DELETE)
                .permissionDefault("op")
                .then(CommandNode.argument(nameArg)
                        .permission(PERM_DELETE)
                        .executes(this::handleDelWarp));
    }

    private CommandNode buildWarpsCommand() {
        return CommandNode.literal("warps")
                .description("查看可用的公共地标列表")
                .permission(PERM_LIST)
                .permissionDefault("true")
                .executes(this::handleWarpsList);
    }

    // ==================== 命令处理 ====================

    private void handleSetWarp(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        String rawName = ctx.getRequired("name");
        if (!isValidWarpName(rawName)) {
            send(player, "invalid-name", rawName);
            return;
        }
        String normalized = WarpRepository.normalizeName(rawName);
        String rawDesc = ctx.get("description");
        String desc = rawDesc == null ? "" : rawDesc.trim();
        if (desc.length() > 255) {
            desc = desc.substring(0, 255);
        }
        final String finalDesc = desc;
        ModuleContext mc = requireContext();

        mc.runTask(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            ServerLocation loc = ServerLocation.fromBukkit(serverId(), player.getLocation());
            boolean permReq = moduleConfig().getBoolean("default-permission-required", false);
            long now = System.currentTimeMillis();
            boolean existed = warpCache.containsKey(normalized);
            WarpRecord record = new WarpRecord(normalized, loc, finalDesc, permReq, player.getName(), now);

            repository.upsertAsync(record).whenComplete((ignored, err) -> {
                if (err != null) {
                    plugin().getLogger().log(Level.SEVERE, "保存公共地标失败: " + normalized, err);
                    mc.runTask(player, () -> sendCore(player, "common.internal-error"));
                    return;
                }
                warpCache.put(normalized, record);
                publishCrossServer(ACTION_SYNC_WARP, b -> b
                        .put("warpName", normalized)
                        .put("location", loc)
                        .put("description", finalDesc)
                        .put("permissionRequired", permReq)
                        .put("createdBy", record.createdBy())
                        .put("updatedAt", now));

                mc.runTask(player, () -> {
                    if (player.isOnline()) {
                        send(player, existed ? "updated" : "created", normalized, loc.formatCoords());
                    }
                });
            });
        });
    }

    private void handleWarpSelf(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        String rawName = ctx.getRequired("name");
        String normalized = WarpRepository.normalizeName(rawName);
        WarpRecord warp = warpCache.get(normalized);
        if (warp == null) {
            send(player, "not-found", normalized);
            return;
        }
        if (!canUseWarp(player, warp)) {
            send(player, "no-warp-permission", warp.warpName());
            return;
        }
        long remaining = getRemainingCooldownSeconds(player);
        if (remaining > 0) {
            send(player, "cooldown", remaining);
            return;
        }
        TeleportOptions opts = buildTeleportOptions(player, "warp:" + warp.warpName());
        teleportService().teleport(player, warp.location(), opts).whenComplete((res, err) -> {
            if (err == null && (res == CrossServerTeleportService.TeleportResult.SUCCESS
                    || res == CrossServerTeleportService.TeleportResult.TRANSFERRED_CROSS_SERVER)) {
                recordCooldown(player);
            }
        });
    }

    private void handleWarpOther(CommandSender sender, CommandContext ctx) {
        if (!requirePermission(sender, PERM_OTHERS)) {
            return;
        }
        String normalized = WarpRepository.normalizeName(ctx.getRequired("name"));
        String targetName = ctx.getRequired("player");
        WarpRecord warp = warpCache.get(normalized);
        if (warp == null) {
            send(sender, "not-found", normalized);
            return;
        }

        Player localTarget = findLocalPlayer(targetName);
        if (localTarget != null) {
            teleportService().teleport(localTarget, warp.location(), TeleportOptions.instant("warp:" + warp.warpName(), true))
                    .whenComplete((res, err) -> {
                        if (err == null && (res == CrossServerTeleportService.TeleportResult.SUCCESS
                                || res == CrossServerTeleportService.TeleportResult.TRANSFERRED_CROSS_SERVER)) {
                            notifySenderSafe(sender, "teleported-other-sender", localTarget.getName(), warp.warpName());
                            if (!localTarget.equals(sender)) {
                                requireContext().runTask(localTarget, () -> {
                                    if (localTarget.isOnline()) {
                                        send(localTarget, "teleported-other-target", sender.getName(), warp.warpName());
                                    }
                                });
                            }
                        }
                    });
            return;
        }

        Optional<NetworkPlayer> remoteOpt = networkPlayers().findPlayer(targetName);
        if (remoteOpt.isPresent() && crossServer().isEnabled()) {
            NetworkPlayer remote = remoteOpt.get();
            publishCrossServerTo(remote.server(), ACTION_FORCE_WARP, b -> b
                    .put("targetUuid", remote.uuid())
                    .put("warpName", warp.warpName())
                    .put("destination", warp.location())
                    .put("actorName", sender.getName()));
            send(sender, "teleported-other-sender", remote.name(), warp.warpName());
            return;
        }

        sendCore(sender, "common.player-offline", targetName);
    }

    private void handleDelWarp(CommandSender sender, CommandContext ctx) {
        if (!requirePermission(sender, PERM_DELETE)) {
            return;
        }
        String normalized = WarpRepository.normalizeName(ctx.getRequired("name"));
        repository.deleteAsync(normalized).whenComplete((deleted, err) -> {
            if (err != null) {
                plugin().getLogger().log(Level.SEVERE, "删除公共地标失败: " + normalized, err);
                notifySenderCoreSafe(sender, "common.internal-error");
                return;
            }
            if (!Boolean.TRUE.equals(deleted)) {
                notifySenderSafe(sender, "not-found", normalized);
                return;
            }
            warpCache.remove(normalized);
            publishCrossServer(ACTION_DELETE_WARP, b -> b.put("warpName", normalized));
            notifySenderSafe(sender, "deleted", normalized);
        });
    }

    private void handleWarpsList(CommandSender sender, CommandContext ctx) {
        List<WarpRecord> allowed = new ArrayList<>();
        for (WarpRecord warp : warpCache.values()) {
            if (canUseWarp(sender, warp)) {
                allowed.add(warp);
            }
        }
        if (allowed.isEmpty()) {
            send(sender, "no-warps");
            return;
        }
        allowed.sort((a, b) -> a.warpName().compareToIgnoreCase(b.warpName()));

        sendPlain(sender, "list-header", allowed.size());
        for (WarpRecord warp : allowed) {
            ServerLocation loc = warp.location();
            String descText = warp.description().isBlank()
                    ? moduleConfig().getString("default-description", "公共地标")
                    : warp.description();
            sendPlain(
                    sender,
                    "list-entry",
                    warp.warpName(),
                    descText,
                    loc.server(),
                    loc.world(),
                    "/warp " + warp.warpName()
            );
        }
        sendPlain(sender, "list-footer");
    }

    // ==================== 跨服同步回调 ====================

    private void handleRemoteSyncWarp(CrossServerMessage msg) {
        String warpName = msg.getString("warpName");
        ServerLocation loc = msg.getLocation("location");
        if (warpName == null || warpName.isBlank() || loc == null) {
            refreshCacheAsync();
            return;
        }
        String normalized = WarpRepository.normalizeName(warpName);
        WarpRecord record = new WarpRecord(
                normalized,
                loc,
                msg.getString("description", ""),
                msg.getBoolean("permissionRequired", false),
                msg.getString("createdBy", ""),
                msg.getLong("updatedAt", System.currentTimeMillis())
        );
        warpCache.put(normalized, record);
    }

    private void handleRemoteDeleteWarp(CrossServerMessage msg) {
        String warpName = msg.getString("warpName");
        if (warpName != null && !warpName.isBlank()) {
            warpCache.remove(WarpRepository.normalizeName(warpName));
        }
    }

    private void handleRemoteForceWarp(CrossServerMessage msg) {
        UUID targetUuid = msg.getUuid("targetUuid");
        String warpName = msg.getString("warpName", "warp");
        ServerLocation dest = msg.getLocation("destination");
        String actorName = msg.getString("actorName", "Console");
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
            teleportService().teleport(target, dest, TeleportOptions.instant("warp:" + warpName, true))
                    .whenComplete((res, err) -> {
                        if (err == null && (res == CrossServerTeleportService.TeleportResult.SUCCESS
                                || res == CrossServerTeleportService.TeleportResult.TRANSFERRED_CROSS_SERVER)) {
                            notifySenderSafe(target, "teleported-other-target", actorName, warpName);
                        }
                    });
        });
    }

    // ==================== 内部辅助 ====================

    private List<String> suggestAllowedWarps(@NotNull CommandSender sender, @Nullable String current) {
        String prefix = current == null ? "" : current.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (WarpRecord warp : warpCache.values()) {
            if (warp.warpName().startsWith(prefix) && canUseWarp(sender, warp)) {
                out.add(warp.warpName());
            }
        }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    private List<String> suggestAllWarps(@Nullable String current) {
        String prefix = current == null ? "" : current.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String name : warpCache.keySet()) {
            if (name.startsWith(prefix)) {
                out.add(name);
            }
        }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    private TeleportOptions buildTeleportOptions(@NotNull Player player, @NotNull String reason) {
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
        int cd = Math.max(0, moduleConfig().getInt("teleport.cooldown-seconds", 0));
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
        int cd = Math.max(0, moduleConfig().getInt("teleport.cooldown-seconds", 0));
        if (cd > 0) {
            cooldownExpiresAt.put(player.getUniqueId(), System.currentTimeMillis() + cd * 1000L);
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
