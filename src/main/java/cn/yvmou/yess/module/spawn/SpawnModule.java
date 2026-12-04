package cn.yvmou.yess.module.spawn;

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
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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

    private static final String KV_FIRST_JOIN_DONE = "first_join_done";

    private SpawnRepository repository;
    private final Map<String, SpawnRecord> spawnCache = new ConcurrentHashMap<>();
    private final Map<UUID, Long> cooldownExpiresAt = new ConcurrentHashMap<>();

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

        refreshCacheAsync();

        context.registerListener(this);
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
                teleportService().teleport(localTarget, record.location(), TeleportOptions.instant("spawn:others"))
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

        boolean localFirstJoin = !player.hasPlayedBefore();
        if (firstJoinEnabled && localFirstJoin) {
            getPlayerFlag(uuid, KV_FIRST_JOIN_DONE, false).whenComplete((done, err) -> {
                if (err != null) {
                    plugin().getLogger().log(Level.WARNING, "检查首次入服主城标记失败: " + uuid, err);
                    return;
                }
                if (!Boolean.TRUE.equals(done)) {
                    setPlayerFlag(uuid, KV_FIRST_JOIN_DONE, true);
                    scheduleSpawnTeleport(player, delayTicks, "spawn:first-join");
                } else if (everyJoinEnabled && !hasPermission(player, PERM_BYPASS_JOIN)) {
                    scheduleSpawnTeleport(player, delayTicks, "spawn:join");
                }
            });
            return;
        }

        if (everyJoinEnabled && !hasPermission(player, PERM_BYPASS_JOIN)) {
            scheduleSpawnTeleport(player, delayTicks, "spawn:join");
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPlayerRespawn(PlayerRespawnEvent event) {
        if (!moduleConfig().getBoolean("respawn.enabled", true)) {
            return;
        }
        if (moduleConfig().getBoolean("respawn.respect-bed-spawn", true)
                && (event.isBedSpawn() || event.isAnchorSpawn())) {
            return;
        }
        Optional<SpawnRecord> opt = getCachedActiveSpawn();
        if (opt.isEmpty()) {
            return;
        }
        ServerLocation dest = opt.get().location();
        if (dest.isSameServer(serverId())) {
            Location bukkitLoc = dest.toBukkitLocation();
            if (bukkitLoc != null) {
                event.setRespawnLocation(bukkitLoc);
            }
        } else if (crossServer().isEnabled()) {
            Player player = event.getPlayer();
            requireContext().runLater(player, () -> {
                if (player.isOnline()) {
                    teleportService().teleport(player, dest, TeleportOptions.instant("spawn:respawn"));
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
            send(target, "teleported-other-target", actorName);
            teleportService().teleport(target, dest, TeleportOptions.instant("spawn:others"));
        });
    }

    // ==================== 内部工具方法 ====================

    private void scheduleSpawnTeleport(@NotNull Player player, long delayTicks, @NotNull String reason) {
        Optional<SpawnRecord> cached = getCachedActiveSpawn();
        if (cached.isPresent()) {
            ServerLocation dest = cached.get().location();
            requireContext().runLater(player, () -> {
                if (player.isOnline()) {
                    teleportService().teleport(player, dest, TeleportOptions.builder()
                            .warmupSeconds(0)
                            .bypassWarmup(true)
                            .silent(true)
                            .reason(reason)
                            .build());
                }
            }, delayTicks);
            return;
        }
        repository.findByKeyAsync(activeSpawnKey()).whenComplete((opt, err) -> {
            if (err != null || opt == null || opt.isEmpty()) {
                return;
            }
            SpawnRecord rec = opt.get();
            spawnCache.put(rec.spawnKey(), rec);
            requireContext().runLater(player, () -> {
                if (player.isOnline()) {
                    teleportService().teleport(player, rec.location(), TeleportOptions.builder()
                            .warmupSeconds(0)
                            .bypassWarmup(true)
                            .silent(true)
                            .reason(reason)
                            .build());
                }
            }, delayTicks);
        });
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
