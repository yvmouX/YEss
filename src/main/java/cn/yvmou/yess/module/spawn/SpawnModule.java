package cn.yvmou.yess.module.spawn;

import cn.yvmou.ylib.command.args.Argument;
import cn.yvmou.ylib.command.context.CommandContext;
import cn.yvmou.ylib.command.tree.CommandNode;
import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.event.RespawnContext;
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
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;

/**
 * {@code spawn} 模块 — 全局跨服主城与本服独立重生点。
 */
public final class SpawnModule extends EssModule implements Listener {

    public static final String PERM_SET = "yess.spawn.set";
    public static final String PERM_USE = "yess.spawn.use";
    public static final String PERM_OTHERS = "yess.spawn.others";
    public static final String PERM_BYPASS_WARMUP = "yess.spawn.bypass-warmup";
    public static final String PERM_BYPASS_COOLDOWN = "yess.spawn.bypass-cooldown";
    public static final String PERM_BYPASS_JOIN = "yess.spawn.bypass-join";

    public static final String ACTION_SYNC_SPAWN = "sync_spawn";
    public static final String ACTION_FORCE_SPAWN = "force_spawn";

    public static final String KV_FIRST_JOIN_DONE = "first_join_done";

    private static final long RESPAWN_SKIP_TTL_NANOS = TimeUnit.SECONDS.toNanos(10L);

    private SpawnRepository repository;
    private final Map<String, SpawnRecord> spawnCache = new ConcurrentHashMap<>();
    private final Map<UUID, Long> cooldownExpiresAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> skippedCrossServerRespawn = new ConcurrentHashMap<>();

    public SpawnModule(@NotNull YEssPlugin plugin) {
        super(plugin, ModuleIds.SPAWN, "主城与重生点", "全局跨服主城或本服独立出生点（/setspawn、/spawn、首登/重生回城）");
    }

    @Override
    protected void initSchema(@NotNull Database database) throws Exception {
        SpawnRepository.migrate(migration(), database);
    }

    @Override
    protected void onModuleEnable(@NotNull ModuleContext context) {
        this.repository = new SpawnRepository(storage());
        this.spawnCache.clear();
        this.cooldownExpiresAt.clear();
        this.skippedCrossServerRespawn.clear();

        refreshCacheAsync();

        context.registerListener(this);
        onRespawn(EventPriority.HIGH, this::handlePlayerRespawn);
        onPostRespawn(EventPriority.NORMAL, this::handlePlayerPostRespawn);
        context.registerCommand(buildSetSpawnCommand());
        context.registerCommand(buildSpawnCommand());

        subscribeCrossServer(ACTION_SYNC_SPAWN, this::handleRemoteSync);
        subscribeCrossServer(ACTION_FORCE_SPAWN, this::handleRemoteForceSpawn);
    }

    @Override
    protected void onModuleReload() {
        refreshCacheAsync();
    }

    @Override
    protected void onModuleDisable() {
        spawnCache.clear();
        cooldownExpiresAt.clear();
        skippedCrossServerRespawn.clear();
    }

    // ==================== 公开查询辅助（供测试与内部调用） ====================

    @NotNull
    public SpawnRepository repository() {
        return repository;
    }

    @NotNull
    public String activeSpawnKey() {
        if (moduleConfig().getBoolean("global-spawn", true)) {
            String key = moduleConfig().getString("spawn-key", "default");
            return SpawnRepository.normalizeKey(key == null || key.isBlank() ? "default" : key);
        }
        return SpawnRepository.normalizeKey(serverId());
    }

    @NotNull
    public Optional<SpawnRecord> getCachedActiveSpawn() {
        return Optional.ofNullable(spawnCache.get(activeSpawnKey()));
    }

    public void refreshCacheAsync() {
        if (repository == null) {
            return;
        }
        repository.findAllAsync().whenComplete((all, err) -> {
            if (err != null) {
                plugin().getLogger().log(Level.WARNING, "异步加载主城缓存失败", err);
                return;
            }
            spawnCache.clear();
            if (all != null) {
                spawnCache.putAll(all);
            }
        });
    }

    // ==================== 命令注册 ====================

    private CommandNode buildSetSpawnCommand() {
        return CommandNode.literal("setspawn")
                .description("设置主城出生点位置")
                .permission(PERM_SET)
                .permissionDefault("op")
                .executes(this::handleSetSpawn);
    }

    private CommandNode buildSpawnCommand() {
        Argument<String> targetArg = Argument.string("player")
                .suggests((sender, ctx, current) -> networkPlayers().matchOnlinePlayerNames(current));

        return CommandNode.literal("spawn")
                .description("传送至主城出生点")
                .permission(PERM_USE)
                .permissionDefault("true")
                .executes(this::handleSpawnSelf)
                .then(CommandNode.argument(targetArg)
                        .permission(PERM_OTHERS)
                        .permissionDefault("op")
                        .executes(this::handleSpawnOther));
    }

    private void handleSetSpawn(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        ModuleContext mc = requireContext();
        mc.runTask(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            String key = activeSpawnKey();
            boolean global = moduleConfig().getBoolean("global-spawn", true);
            ServerLocation loc = ServerLocation.fromBukkit(serverId(), player.getLocation());
            long now = System.currentTimeMillis();
            SpawnRecord record = new SpawnRecord(key, loc, now);

            repository.upsertAsync(record).whenComplete((ignored, err) -> {
                if (err != null) {
                    plugin().getLogger().log(Level.SEVERE, "保存主城位置失败", err);
                    mc.runTask(player, () -> sendCore(player, "common.internal-error"));
                    return;
                }
                spawnCache.put(key, record);
                publishCrossServer(ACTION_SYNC_SPAWN, b -> b
                        .put("spawnKey", key)
                        .put("location", loc)
                        .put("updatedAt", now));

                mc.runTask(player, () -> {
                    if (player.isOnline()) {
                        send(player, global ? "set-success-global" : "set-success-local", loc.formatCoords());
                    }
                });
            });
        });
    }

    private void handleSpawnSelf(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        long remainingSec = getRemainingCooldownSeconds(player);
        if (remainingSec > 0) {
            send(player, "cooldown", remainingSec);
            return;
        }
        resolveActiveSpawn(player, record -> {
            if (record == null) {
                send(player, "not-set");
                return;
            }
            TeleportOptions opts = buildTeleportOptions(player, "spawn");
            teleportService().teleport(player, record.location(), opts).whenComplete((result, err) -> {
                if (err == null && (result == CrossServerTeleportService.TeleportResult.SUCCESS
                        || result == CrossServerTeleportService.TeleportResult.TRANSFERRED_CROSS_SERVER)) {
                    recordCooldown(player);
                }
            });
        });
    }

    private void handleSpawnOther(CommandSender sender, CommandContext ctx) {
        if (!requirePermission(sender, PERM_OTHERS)) {
            return;
        }
        String targetName = ctx.getRequired("player");
        resolveActiveSpawn(sender, record -> {
            if (record == null) {
                send(sender, "not-set");
                return;
            }
            Player localTarget = findLocalPlayer(targetName);
            if (localTarget != null) {
                teleportService().teleport(localTarget, record.location(), TeleportOptions.instant("spawn:others", true))
                        .whenComplete((res, err) -> {
                            if (err == null && (res == CrossServerTeleportService.TeleportResult.SUCCESS
                                    || res == CrossServerTeleportService.TeleportResult.TRANSFERRED_CROSS_SERVER)) {
                                notifySenderSafe(sender, "teleported-other-sender", localTarget.getName());
                                if (!localTarget.equals(sender)) {
                                    requireContext().runTask(localTarget, () -> {
                                        if (localTarget.isOnline()) {
                                            send(localTarget, "teleported-other-target", sender.getName());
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
                publishCrossServerTo(remote.server(), ACTION_FORCE_SPAWN, b -> b
                        .put("targetUuid", remote.uuid())
                        .put("destination", record.location())
                        .put("actorName", sender.getName()));
                send(sender, "teleported-other-sender", remote.name());
                return;
            }

            sendCore(sender, "common.player-offline", targetName);
        });
    }

    // ==================== 事件监听（首次入服 / 每次入服 / 死亡重生） ====================

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        boolean firstJoinEnabled = moduleConfig().getBoolean("first-join.enabled", true);
        boolean everyJoinEnabled = moduleConfig().getBoolean("join.enabled", false);
        long delayTicks = Math.max(1L, moduleConfig().getLong("first-join.delay-ticks", 3L));

        if (!firstJoinEnabled && !everyJoinEnabled) {
            return;
        }

        boolean bypassJoin = hasPermission(player, PERM_BYPASS_JOIN);
        boolean localFirstJoin = !player.hasPlayedBefore();
        if (firstJoinEnabled && localFirstJoin) {
            getPlayerFlag(uuid, KV_FIRST_JOIN_DONE, false).whenComplete((done, err) -> {
                if (err != null) {
                    plugin().getLogger().log(Level.WARNING, "检查首次入服主城标记失败: " + uuid, err);
                    return;
                }
                if (!Boolean.TRUE.equals(done)) {
                    scheduleSpawnTeleport(player, delayTicks, "spawn:first-join", true);
                } else if (everyJoinEnabled && !bypassJoin) {
                    scheduleSpawnTeleport(player, delayTicks, "spawn:join", false);
                }
            });
            return;
        }

        if (everyJoinEnabled && !bypassJoin) {
            scheduleSpawnTeleport(player, delayTicks, "spawn:join", false);
        }
    }

    private void handlePlayerRespawn(@NotNull RespawnContext ctx) {
        if (!isEnabled() || !moduleConfig().getBoolean("respawn.enabled", true)) {
            return;
        }
        Player player = ctx.getPlayer();
        UUID uuid = player.getUniqueId();
        if (moduleConfig().getBoolean("respawn.respect-bed-spawn", true)
                && (ctx.isBedSpawn() || ctx.isAnchorSpawn())) {
            skippedCrossServerRespawn.put(uuid, System.nanoTime());
            return;
        }
        skippedCrossServerRespawn.remove(uuid);
        Optional<SpawnRecord> opt = getCachedActiveSpawn();
        if (opt.isEmpty()) {
            return;
        }
        ServerLocation dest = opt.get().location();
        if (dest.isSameServer(serverId())) {
            Location bukkitLoc = dest.toBukkitLocation();
            if (bukkitLoc != null) {
                ctx.setRespawnLocation(bukkitLoc);
            } else {
                plugin().getLogger().warning(
                        "[spawn] 死亡重生回主城失败：玩家 " + player.getName() + " (" + uuid
                                + ") 的主城世界 '" + dest.world() + "' 尚未加载");
            }
        }
    }

    private void handlePlayerPostRespawn(@NotNull RespawnContext ctx) {
        Player player = ctx.getPlayer();
        UUID uuid = player.getUniqueId();
        Long skippedAt = skippedCrossServerRespawn.remove(uuid);
        if (!isEnabled() || !moduleConfig().getBoolean("respawn.enabled", true)) {
            return;
        }
        if (moduleConfig().getBoolean("respawn.respect-bed-spawn", true)) {
            if (ctx.isBedSpawn() || ctx.isAnchorSpawn()) {
                return;
            }
            if (skippedAt != null && (System.nanoTime() - skippedAt) < RESPAWN_SKIP_TTL_NANOS) {
                return;
            }
        }
        Optional<SpawnRecord> opt = getCachedActiveSpawn();
        if (opt.isEmpty()) {
            return;
        }
        ServerLocation dest = opt.get().location();
        if (!dest.isSameServer(serverId()) && crossServer().isEnabled()) {
            ModuleContext mc = getContext();
            if (mc == null) {
                return;
            }
            mc.runLater(player, () -> {
                if (isEnabled() && player.isOnline()) {
                    teleportService().teleport(player, dest, TeleportOptions.builder()
                            .warmupSeconds(0)
                            .bypassWarmup(true)
                            .safeLocation(isSafeLocationEnabled())
                            .reason("spawn:respawn")
                            .build());
                }
            }, 2L);
        }
    }

    // ==================== 跨服同步回调 ====================

    private void handleRemoteSync(CrossServerMessage msg) {
        String key = msg.getString("spawnKey");
        ServerLocation loc = msg.getLocation("location");
        long updatedAt = msg.getLong("updatedAt", System.currentTimeMillis());
        if (key == null || key.isBlank() || loc == null) {
            refreshCacheAsync();
            return;
        }
        String normalized = SpawnRepository.normalizeKey(key);
        spawnCache.put(normalized, new SpawnRecord(normalized, loc, updatedAt));
    }

    private void handleRemoteForceSpawn(CrossServerMessage msg) {
        UUID targetUuid = msg.getUuid("targetUuid");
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
            teleportService().teleport(target, dest, TeleportOptions.instant("spawn:others", true))
                    .whenComplete((res, err) -> {
                        if (err == null && (res == CrossServerTeleportService.TeleportResult.SUCCESS
                                || res == CrossServerTeleportService.TeleportResult.TRANSFERRED_CROSS_SERVER)) {
                            notifySenderSafe(target, "teleported-other-target", actorName);
                        }
                    });
        });
    }

    // ==================== 内部工具方法 ====================

    private void scheduleSpawnTeleport(
            @NotNull Player player,
            long delayTicks,
            @NotNull String reason,
            boolean markFirstJoinOnSuccess
    ) {
        ModuleContext ctx = getContext();
        if (ctx == null || !isEnabled()) {
            return;
        }
        String spawnKey = activeSpawnKey();
        SpawnRecord cached = spawnCache.get(spawnKey);
        if (cached != null) {
            dispatchScheduledSpawnTeleport(ctx, player, spawnKey, cached.location(), delayTicks, reason, markFirstJoinOnSuccess);
            return;
        }
        repository.findByKeyAsync(spawnKey).whenComplete((opt, err) -> {
            if (!isEnabled()) {
                return;
            }
            if (err != null) {
                plugin().getLogger().log(Level.WARNING,
                        "[spawn] 自动传送失败 (" + reason + ")：玩家 " + player.getName() + " (" + player.getUniqueId()
                                + ") 查询主城键 '" + spawnKey + "' 发生异常", err);
                return;
            }
            if (opt == null || opt.isEmpty()) {
                plugin().getLogger().warning(
                        "[spawn] 自动传送失败 (" + reason + ")：玩家 " + player.getName() + " (" + player.getUniqueId()
                                + ") 触发回主城，但主城键 '" + spawnKey + "' 尚未设置（请先使用 /setspawn 设置主城）");
                return;
            }
            SpawnRecord rec = opt.get();
            spawnCache.put(rec.spawnKey(), rec);
            ModuleContext currentCtx = getContext();
            if (currentCtx == null || !isEnabled()) {
                return;
            }
            dispatchScheduledSpawnTeleport(currentCtx, player, spawnKey, rec.location(), delayTicks, reason, markFirstJoinOnSuccess);
        });
    }

    private void dispatchScheduledSpawnTeleport(
            @NotNull ModuleContext ctx,
            @NotNull Player player,
            @NotNull String spawnKey,
            @NotNull ServerLocation dest,
            long delayTicks,
            @NotNull String reason,
            boolean markFirstJoinOnSuccess
    ) {
        ctx.runLater(player, () -> {
            if (!isEnabled() || !player.isOnline()) {
                return;
            }
            teleportService().teleport(player, dest, TeleportOptions.builder()
                    .warmupSeconds(0)
                    .bypassWarmup(true)
                    .safeLocation(isSafeLocationEnabled())
                    .silent(true)
                    .reason(reason)
                    .build()).whenComplete((result, err) -> {
                if (err != null) {
                    plugin().getLogger().log(Level.WARNING,
                            "[spawn] 自动传送异常 (" + reason + ")：玩家 " + player.getName() + " (" + player.getUniqueId()
                                    + ")，主城键 '" + spawnKey + "'，目标 " + dest.server() + ":" + dest.formatCoords(), err);
                    return;
                }
                if (result == CrossServerTeleportService.TeleportResult.SUCCESS
                        || result == CrossServerTeleportService.TeleportResult.TRANSFERRED_CROSS_SERVER) {
                    if (markFirstJoinOnSuccess) {
                        setPlayerFlag(player.getUniqueId(), KV_FIRST_JOIN_DONE, true).whenComplete((ignored, flagErr) -> {
                            if (flagErr != null) {
                                plugin().getLogger().log(Level.WARNING,
                                        "[spawn] 写入首次入服主城标记失败: " + player.getUniqueId(), flagErr);
                            }
                        });
                    }
                    return;
                }
                if (result != CrossServerTeleportService.TeleportResult.CANCELLED_QUIT) {
                    plugin().getLogger().warning(
                            "[spawn] 自动传送失败 (" + reason + ")：玩家 " + player.getName() + " (" + player.getUniqueId()
                                    + ")，主城键 '" + spawnKey + "'，目标 " + dest.server() + ":" + dest.formatCoords()
                                    + "，原因=" + describeTeleportFailure(result));
                }
            });
        }, delayTicks);
    }

    private boolean isSafeLocationEnabled() {
        return moduleConfig().getBoolean("teleport.safe-location", coreConfig().teleport().safeLocationCheck());
    }

    @NotNull
    private static String describeTeleportFailure(@Nullable CrossServerTeleportService.TeleportResult result) {
        if (result == null) {
            return "UNKNOWN";
        }
        return switch (result) {
            case WORLD_NOT_FOUND -> "WORLD_NOT_FOUND（目标世界未加载或不存在）";
            case UNSAFE_LOCATION -> "UNSAFE_LOCATION（落点不安全，请检查主城方块或 modules/spawn.yml 的 teleport.safe-location）";
            case CROSS_SERVER_UNAVAILABLE -> "CROSS_SERVER_UNAVAILABLE（主城位于其他子服，但 config.yml 未启用跨服）";
            case ALREADY_WARMING_UP -> "ALREADY_WARMING_UP（玩家正在进行其他传送读条）";
            case FAILED -> "FAILED（异步传送执行失败）";
            default -> result.name();
        };
    }

    private void resolveActiveSpawn(@NotNull CommandSender sender, @NotNull java.util.function.Consumer<@Nullable SpawnRecord> callback) {
        Optional<SpawnRecord> cached = getCachedActiveSpawn();
        if (cached.isPresent()) {
            callback.accept(cached.get());
            return;
        }
        String key = activeSpawnKey();
        repository.findByKeyAsync(key).whenComplete((opt, err) -> {
            SpawnRecord found = (err == null && opt != null) ? opt.orElse(null) : null;
            if (found != null) {
                spawnCache.put(found.spawnKey(), found);
            }
            if (sender instanceof Player player) {
                requireContext().runTask(player, () -> {
                    if (player.isOnline()) {
                        callback.accept(found);
                    }
                });
            } else {
                requireContext().runTask(() -> callback.accept(found));
            }
        });
    }

    private TeleportOptions buildTeleportOptions(@NotNull Player player, @NotNull String reason) {
        int warmup = moduleConfig().getInt("teleport.warmup-seconds", coreConfig().teleport().defaultWarmupSeconds());
        boolean cancelMove = moduleConfig().getBoolean("teleport.cancel-on-move", coreConfig().teleport().cancelOnMove());
        boolean cancelDamage = moduleConfig().getBoolean("teleport.cancel-on-damage", coreConfig().teleport().cancelOnDamage());
        boolean safe = isSafeLocationEnabled();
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
