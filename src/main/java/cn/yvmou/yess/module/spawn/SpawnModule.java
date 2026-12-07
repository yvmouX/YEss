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
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.EventExecutor;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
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

    private static final String ASYNC_SPAWN_EVENT_CLASS = "io.papermc.paper.event.player.AsyncPlayerSpawnLocationEvent";
    private static final String LEGACY_SPAWN_EVENT_CLASS = "org.spigotmc.event.player.PlayerSpawnLocationEvent";
    private static final long RESPAWN_SKIP_TTL_NANOS = TimeUnit.SECONDS.toNanos(10L);
    private static final long DIRECT_SPAWN_REDIRECT_TTL_NANOS = TimeUnit.SECONDS.toNanos(30L);

    private record DirectSpawnRedirect(@NotNull String reason, boolean markFirstJoinDone, long createdAtNanos) {
        boolean isExpired(long nowNanos) {
            return (nowNanos - createdAtNanos) >= DIRECT_SPAWN_REDIRECT_TTL_NANOS;
        }
    }

    private SpawnRepository repository;
    private final Map<String, SpawnRecord> spawnCache = new ConcurrentHashMap<>();
    private final Map<UUID, Long> cooldownExpiresAt = new ConcurrentHashMap<>();
    private final Map<UUID, Long> skippedCrossServerRespawn = new ConcurrentHashMap<>();
    private final Map<UUID, DirectSpawnRedirect> directSpawnRedirects = new ConcurrentHashMap<>();
    private final Set<CrossServerTeleportService.JoinRedirectHandle> activeJoinRedirects = ConcurrentHashMap.newKeySet();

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
        this.directSpawnRedirects.clear();
        this.activeJoinRedirects.clear();

        refreshCacheAsync();

        context.registerListener(this);
        registerSpawnLocationListener(context);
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
        for (CrossServerTeleportService.JoinRedirectHandle handle : activeJoinRedirects) {
            handle.finish(false);
        }
        activeJoinRedirects.clear();
        directSpawnRedirects.clear();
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

    // ==================== 事件监听（入服出生定位 / 首次入服 / 每次入服 / 死亡重生） ====================

    /**
     * 动态注册登录出生定位事件（零额外编译依赖，模块停用自动注销零泄漏）：
     * <ul>
     *     <li>Canvas 26.x / Paper 1.21.9+：优先注册 {@code AsyncPlayerSpawnLocationEvent}（不在启动时注册已废弃的 Spigot 事件，避免 Paper 告警或提前创建 Player）。</li>
     *     <li>Paper 1.21.4–1.21.8 / Spigot / MockBukkit：自动回退注册 {@link PlayerSpawnLocationEvent}。</li>
     * </ul>
     */
    @SuppressWarnings("unchecked")
    private void registerSpawnLocationListener(@NotNull ModuleContext context) {
        Listener spawnLocationListener = new Listener() {
        };
        context.addCleanup(() -> HandlerList.unregisterAll(spawnLocationListener));

        try {
            Class<?> rawAsync = Class.forName(ASYNC_SPAWN_EVENT_CLASS);
            if (Event.class.isAssignableFrom(rawAsync)) {
                Class<? extends Event> asyncEventClass = (Class<? extends Event>) rawAsync;
                Method getConnection = rawAsync.getMethod("getConnection");
                Method getProfile = getConnection.getReturnType().getMethod("getProfile");
                Method getId = getProfile.getReturnType().getMethod("getId");
                Method isNewPlayer = rawAsync.getMethod("isNewPlayer");
                Method setSpawnLocation = rawAsync.getMethod("setSpawnLocation", Location.class);

                EventExecutor executor = (ignoredListener, event) -> {
                    if (!isEnabled() || !rawAsync.isInstance(event)) {
                        return;
                    }
                    try {
                        Object conn = getConnection.invoke(event);
                        if (conn == null) {
                            return;
                        }
                        Object profile = getProfile.invoke(conn);
                        if (profile == null) {
                            return;
                        }
                        Object rawId = getId.invoke(profile);
                        if (!(rawId instanceof UUID uuid)) {
                            return;
                        }
                        boolean newPlayer = Boolean.TRUE.equals(isNewPlayer.invoke(event));
                        handleAsyncSpawnLocation(uuid, newPlayer, target -> {
                            try {
                                setSpawnLocation.invoke(event, target);
                            } catch (Throwable ex) {
                                plugin().getLogger().log(Level.WARNING,
                                        "[spawn] 反射设置 AsyncPlayerSpawnLocationEvent 出生点失败: " + uuid, ex);
                            }
                        });
                    } catch (Throwable ex) {
                        plugin().getLogger().log(Level.WARNING, "[spawn] 处理 AsyncPlayerSpawnLocationEvent 异常", ex);
                    }
                };
                Bukkit.getPluginManager().registerEvent(
                        asyncEventClass, spawnLocationListener, EventPriority.HIGH, executor, plugin(), false
                );
                return;
            }
        } catch (ClassNotFoundException ignored) {
            // 非 Paper 1.21.9+ / Canvas 26.x，回退至标准 PlayerSpawnLocationEvent
        } catch (Throwable ex) {
            plugin().getLogger().log(Level.WARNING, "[spawn] 动态注册 AsyncPlayerSpawnLocationEvent 失败，回退至 PlayerSpawnLocationEvent", ex);
        }

        try {
            Class<?> rawLegacy = Class.forName(LEGACY_SPAWN_EVENT_CLASS);
            if (Event.class.isAssignableFrom(rawLegacy)) {
                Class<? extends Event> legacyEventClass = (Class<? extends Event>) rawLegacy;
                Method getPlayer = rawLegacy.getMethod("getPlayer");
                Method setSpawnLocation = rawLegacy.getMethod("setSpawnLocation", Location.class);
                EventExecutor syncExecutor = (ignoredListener, event) -> {
                    if (!isEnabled() || !rawLegacy.isInstance(event)) {
                        return;
                    }
                    try {
                        Object rawPlayer = getPlayer.invoke(event);
                        if (!(rawPlayer instanceof Player player)) {
                            return;
                        }
                        handleSyncSpawnLocation(player, target -> {
                            try {
                                setSpawnLocation.invoke(event, target);
                            } catch (Throwable ex) {
                                plugin().getLogger().log(Level.WARNING,
                                        "[spawn] 反射设置 PlayerSpawnLocationEvent 出生点失败: " + player.getUniqueId(), ex);
                            }
                        });
                    } catch (Throwable ex) {
                        plugin().getLogger().log(Level.WARNING, "[spawn] 处理 PlayerSpawnLocationEvent 异常", ex);
                    }
                };
                Bukkit.getPluginManager().registerEvent(
                        legacyEventClass, spawnLocationListener, EventPriority.HIGH, syncExecutor, plugin(), false
                );
            }
        } catch (ClassNotFoundException ignored) {
            // 服务端既无 AsyncPlayerSpawnLocationEvent 也无 PlayerSpawnLocationEvent，仅走 PlayerJoinEvent 延迟回主城路径
        } catch (Throwable ex) {
            plugin().getLogger().log(Level.WARNING, "[spawn] 注册 PlayerSpawnLocationEvent 失败，将仅走 PlayerJoinEvent 延迟回主城路径", ex);
        }
    }

    /**
     * 异步出生定位事件处理（Canvas 26.x / Paper 1.21.9+ 的 {@code AsyncPlayerSpawnLocationEvent} 路径）。
     * <p>
     * 严禁在异步线程访问区块或方块（{@code world.getBlockAt}），同服主城直接写入管理员通过 {@code /setspawn} 设定的精确坐标；
     * 命中后登记至 {@code directSpawnRedirects}，随后 {@link #onPlayerJoin(PlayerJoinEvent)} 直接写入 {@code first_join_done} 并跳过二次传送。
     * </p>
     */
    public void handleAsyncSpawnLocation(
            @NotNull UUID uuid,
            boolean isNewPlayer,
            @NotNull Consumer<Location> applySpawnLocation
    ) {
        if (!isEnabled()) {
            return;
        }
        boolean firstJoinEnabled = moduleConfig().getBoolean("first-join.enabled", true);
        boolean everyJoinEnabled = moduleConfig().getBoolean("join.enabled", false);
        if (!firstJoinEnabled && !everyJoinEnabled) {
            return;
        }
        if (hasFreshDirectRedirect(uuid)) {
            return;
        }

        try {
            // 若玩家携带指向本服的跨服落地票据，绝不抢占跨服目标坐标
            if (storage().hasPendingTeleport(uuid, serverId(), System.currentTimeMillis())) {
                return;
            }
        } catch (Throwable ex) {
            plugin().getLogger().log(Level.WARNING, "[spawn] 异步出生定位检查跨服票据失败，交由入服事件兜底: " + uuid, ex);
            return;
        }

        String reason = null;
        boolean markFirstJoinDone = false;
        if (firstJoinEnabled && isNewPlayer) {
            try {
                boolean done = storage().getPlayerFlag(uuid, getId(), KV_FIRST_JOIN_DONE, false);
                if (!done) {
                    reason = "spawn:first-join";
                    markFirstJoinDone = true;
                } else if (everyJoinEnabled && !mayBypassJoinAsync(uuid)) {
                    reason = "spawn:join";
                }
            } catch (Throwable ex) {
                plugin().getLogger().log(Level.WARNING, "[spawn] 异步出生定位查询 first_join_done 失败，交由入服事件兜底: " + uuid, ex);
                return;
            }
        } else if (everyJoinEnabled && !mayBypassJoinAsync(uuid)) {
            reason = "spawn:join";
        }

        if (reason == null) {
            return;
        }

        String spawnKey = activeSpawnKey();
        SpawnRecord record = spawnCache.get(spawnKey);
        if (record == null && repository != null) {
            try {
                Optional<SpawnRecord> loaded = repository.findByKey(spawnKey);
                if (loaded.isPresent()) {
                    record = loaded.get();
                    spawnCache.put(record.spawnKey(), record);
                }
            } catch (Throwable ex) {
                plugin().getLogger().log(Level.WARNING, "[spawn] 异步出生定位查询主城失败，交由入服事件兜底: " + spawnKey, ex);
                return;
            }
        }
        if (record == null) {
            return;
        }
        ServerLocation dest = record.location();
        if (!dest.isSameServer(serverId())) {
            return;
        }
        Location bukkitLoc = dest.toBukkitLocation();
        if (bukkitLoc == null) {
            return;
        }

        applySpawnLocation.accept(bukkitLoc);
        recordDirectSpawnRedirect(uuid, reason, markFirstJoinDone);
    }

    /**
     * 同步出生定位事件处理（Paper 1.21.4–1.21.8 / Spigot / MockBukkit 的 {@code PlayerSpawnLocationEvent} 路径）。
     */
    private void handleSyncSpawnLocation(@NotNull Player player, @NotNull Consumer<Location> applySpawnLocation) {
        if (!isEnabled()) {
            return;
        }
        boolean firstJoinEnabled = moduleConfig().getBoolean("first-join.enabled", true);
        boolean everyJoinEnabled = moduleConfig().getBoolean("join.enabled", false);
        if (!firstJoinEnabled && !everyJoinEnabled) {
            return;
        }
        UUID uuid = player.getUniqueId();
        if (hasFreshDirectRedirect(uuid)) {
            return;
        }

        // 仅在内存主城缓存就绪且同服时同步改写，避免阻塞主线程查询未命中缓存
        String spawnKey = activeSpawnKey();
        SpawnRecord cached = spawnCache.get(spawnKey);
        if (cached == null || !cached.location().isSameServer(serverId())) {
            return;
        }
        Location target = cached.location().toBukkitLocation();
        if (target == null) {
            return;
        }

        try {
            if (crossServer().isEnabled()
                    && storage().hasPendingTeleport(uuid, serverId(), System.currentTimeMillis())) {
                return;
            }
        } catch (Throwable ex) {
            plugin().getLogger().log(Level.WARNING, "[spawn] 出生定位检查跨服票据失败，交由入服事件兜底: " + uuid, ex);
            return;
        }

        boolean bypassJoin = hasPermission(player, PERM_BYPASS_JOIN);
        boolean localFirstJoin = !player.hasPlayedBefore();
        String reason = null;
        boolean markFirstJoinDone = false;

        if (firstJoinEnabled && localFirstJoin) {
            try {
                boolean done = storage().getPlayerFlag(uuid, getId(), KV_FIRST_JOIN_DONE, false);
                if (!done) {
                    reason = "spawn:first-join";
                    markFirstJoinDone = true;
                } else if (everyJoinEnabled && !bypassJoin) {
                    reason = "spawn:join";
                }
            } catch (Throwable ex) {
                plugin().getLogger().log(Level.WARNING, "[spawn] 出生定位查询 first_join_done 失败，交由入服事件兜底: " + uuid, ex);
                return;
            }
        } else if (everyJoinEnabled && !bypassJoin) {
            reason = "spawn:join";
        }

        if (reason == null) {
            return;
        }

        // 非 Folia 且位于主线程时，若开启 safe-location 则先校验同区块安全落点；若不安全则回退至 PlayerJoinEvent 统一告警
        if (isSafeLocationEnabled() && !scheduler().isFolia() && Bukkit.isPrimaryThread()) {
            Location safe = CrossServerTeleportService.findSafeLocationInChunk(target);
            if (safe == null) {
                return;
            }
            target = safe;
        }

        applySpawnLocation.accept(target);
        recordDirectSpawnRedirect(uuid, reason, markFirstJoinDone);
    }

    /**
     * 在异步出生定位阶段保守判定玩家是否可能拥有 {@code yess.spawn.bypass-join}（或 {@code yess.admin}）。
     * 返回 {@code true} 时跳过异步改写，交由 {@link #onPlayerJoin(PlayerJoinEvent)} 精确鉴权（并由入服重定向窗口保护）。
     */
    private boolean mayBypassJoinAsync(@NotNull UUID uuid) {
        try {
            OfflinePlayer offline = Bukkit.getOfflinePlayer(uuid);
            if (offline.isOp()) {
                return true;
            }
            Boolean lpBypass = checkLuckPermsBypassJoin(uuid);
            if (lpBypass != null) {
                return lpBypass;
            }
            Boolean vaultBypass = checkVaultBypassJoin(offline);
            if (vaultBypass != null) {
                return vaultBypass;
            }
            return false;
        } catch (Throwable ex) {
            return true;
        }
    }

    @Nullable
    private Boolean checkLuckPermsBypassJoin(@NotNull UUID uuid) {
        try {
            Class<?> lpClass = Class.forName("net.luckperms.api.LuckPerms");
            RegisteredServiceProvider<?> rsp = Bukkit.getServicesManager().getRegistration(lpClass);
            if (rsp == null || rsp.getProvider() == null) {
                return null;
            }
            Object lp = rsp.getProvider();
            Object userManager = lpClass.getMethod("getUserManager").invoke(lp);
            Object user = userManager.getClass().getMethod("getUser", UUID.class).invoke(userManager, uuid);
            if (user == null) {
                // LuckPerms 已安装但当前用户尚未在缓存中，保守交由 PlayerJoinEvent 判定
                return Boolean.TRUE;
            }
            Object cachedData = user.getClass().getMethod("getCachedData").invoke(user);
            Object permData = cachedData.getClass().getMethod("getPermissionData").invoke(cachedData);
            Method checkPerm = permData.getClass().getMethod("checkPermission", String.class);
            Object resBypass = checkPerm.invoke(permData, PERM_BYPASS_JOIN);
            if (Boolean.TRUE.equals(resBypass.getClass().getMethod("asBoolean").invoke(resBypass))) {
                return Boolean.TRUE;
            }
            Object resAdmin = checkPerm.invoke(permData, "yess.admin");
            return Boolean.TRUE.equals(resAdmin.getClass().getMethod("asBoolean").invoke(resAdmin));
        } catch (ClassNotFoundException ignored) {
            return null;
        } catch (Throwable ex) {
            return Boolean.TRUE;
        }
    }

    @Nullable
    private Boolean checkVaultBypassJoin(@NotNull OfflinePlayer offline) {
        try {
            Class<?> permClass = Class.forName("net.milkbowl.vault.permission.Permission");
            RegisteredServiceProvider<?> rsp = Bukkit.getServicesManager().getRegistration(permClass);
            if (rsp == null || rsp.getProvider() == null) {
                return null;
            }
            Object provider = rsp.getProvider();
            Method playerHas = permClass.getMethod("playerHas", String.class, OfflinePlayer.class, String.class);
            boolean hasBypass = Boolean.TRUE.equals(playerHas.invoke(provider, null, offline, PERM_BYPASS_JOIN));
            if (hasBypass) {
                return Boolean.TRUE;
            }
            return Boolean.TRUE.equals(playerHas.invoke(provider, null, offline, "yess.admin"));
        } catch (ClassNotFoundException ignored) {
            return null;
        } catch (Throwable ex) {
            return Boolean.TRUE;
        }
    }

    private void recordDirectSpawnRedirect(@NotNull UUID uuid, @NotNull String reason, boolean markFirstJoinDone) {
        long now = System.nanoTime();
        if (directSpawnRedirects.size() > 64) {
            directSpawnRedirects.entrySet().removeIf(e -> e.getValue().isExpired(now));
        }
        directSpawnRedirects.put(uuid, new DirectSpawnRedirect(reason, markFirstJoinDone, now));
    }

    private boolean hasFreshDirectRedirect(@NotNull UUID uuid) {
        DirectSpawnRedirect existing = directSpawnRedirects.get(uuid);
        if (existing == null) {
            return false;
        }
        if (existing.isExpired(System.nanoTime())) {
            directSpawnRedirects.remove(uuid, existing);
            return false;
        }
        return true;
    }

    @Nullable
    private DirectSpawnRedirect consumeFreshDirectRedirect(@NotNull UUID uuid) {
        DirectSpawnRedirect redirect = directSpawnRedirects.remove(uuid);
        if (redirect == null || redirect.isExpired(System.nanoTime())) {
            return null;
        }
        return redirect;
    }

    /**
     * 使用 {@link EventPriority#HIGH} 早于 {@code WorldModule}（{@link EventPriority#MONITOR}）登记入服重定向保护窗口，
     * 确保延迟/跨服回主城路径绝不会把途经默认世界误判为首次进入或污染历史位置。
     */
    @EventHandler(priority = EventPriority.HIGH)
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();

        // 1. 已在登录出生定位事件中零途经直达同服主城：仅补写 first_join_done 标记并跳过二次传送
        DirectSpawnRedirect direct = consumeFreshDirectRedirect(uuid);
        if (direct != null) {
            if (direct.markFirstJoinDone()) {
                setPlayerFlag(uuid, KV_FIRST_JOIN_DONE, true).whenComplete((ignored, flagErr) -> {
                    if (flagErr != null) {
                        plugin().getLogger().log(Level.WARNING,
                                "[spawn] 写入首次入服主城标记失败: " + uuid, flagErr);
                    }
                });
            }
            return;
        }

        boolean firstJoinEnabled = moduleConfig().getBoolean("first-join.enabled", true);
        boolean everyJoinEnabled = moduleConfig().getBoolean("join.enabled", false);
        if (!firstJoinEnabled && !everyJoinEnabled) {
            return;
        }

        boolean bypassJoin = hasPermission(player, PERM_BYPASS_JOIN);
        boolean localFirstJoin = !player.hasPlayedBefore();
        boolean needFirstJoinCheck = firstJoinEnabled && localFirstJoin;
        boolean needEveryJoin = everyJoinEnabled && !bypassJoin;
        if (!needFirstJoinCheck && !needEveryJoin) {
            return;
        }

        long delayTicks = Math.max(1L, moduleConfig().getLong("first-join.delay-ticks", 3L));
        CrossServerTeleportService.JoinRedirectHandle redirectHandle = beginManagedJoinRedirect(uuid);

        // 先等待跨服票据查库结果：若玩家本身是跨服落地而来，则不抢占其落地目标
        teleportService().awaitCrossServerLandingCheck(uuid).whenComplete((claimedCrossServer, crossErr) -> {
            if (!isEnabled() || !player.isOnline() || Boolean.TRUE.equals(claimedCrossServer)) {
                finishManagedJoinRedirect(redirectHandle, false);
                return;
            }
            if (needFirstJoinCheck) {
                getPlayerFlag(uuid, KV_FIRST_JOIN_DONE, false).whenComplete((done, err) -> {
                    if (!isEnabled() || !player.isOnline()) {
                        finishManagedJoinRedirect(redirectHandle, false);
                        return;
                    }
                    if (err != null) {
                        plugin().getLogger().log(Level.WARNING, "检查首次入服主城标记失败: " + uuid, err);
                        finishManagedJoinRedirect(redirectHandle, false);
                        return;
                    }
                    if (!Boolean.TRUE.equals(done)) {
                        redirectHandle.markInProgress();
                        scheduleSpawnTeleport(player, delayTicks, "spawn:first-join", true, redirectHandle);
                    } else if (needEveryJoin) {
                        redirectHandle.markInProgress();
                        scheduleSpawnTeleport(player, delayTicks, "spawn:join", false, redirectHandle);
                    } else {
                        finishManagedJoinRedirect(redirectHandle, false);
                    }
                });
                return;
            }
            if (needEveryJoin) {
                redirectHandle.markInProgress();
                scheduleSpawnTeleport(player, delayTicks, "spawn:join", false, redirectHandle);
            } else {
                finishManagedJoinRedirect(redirectHandle, false);
            }
        });
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        directSpawnRedirects.remove(uuid);
        skippedCrossServerRespawn.remove(uuid);
        activeJoinRedirects.removeIf(handle -> {
            if (uuid.equals(handle.playerUuid())) {
                handle.finish(false);
                return true;
            }
            return false;
        });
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

    @NotNull
    private CrossServerTeleportService.JoinRedirectHandle beginManagedJoinRedirect(@NotNull UUID uuid) {
        CrossServerTeleportService.JoinRedirectHandle handle = teleportService().beginJoinRedirectCheck(uuid);
        activeJoinRedirects.add(handle);
        return handle;
    }

    private void finishManagedJoinRedirect(
            @Nullable CrossServerTeleportService.JoinRedirectHandle handle,
            boolean redirected
    ) {
        if (handle == null) {
            return;
        }
        activeJoinRedirects.remove(handle);
        handle.finish(redirected);
    }

    private void finishManagedCrossServerTransfer(@Nullable CrossServerTeleportService.JoinRedirectHandle handle) {
        if (handle == null) {
            return;
        }
        activeJoinRedirects.remove(handle);
        handle.finishCrossServerTransfer();
    }

    private void scheduleSpawnTeleport(
            @NotNull Player player,
            long delayTicks,
            @NotNull String reason,
            boolean markFirstJoinOnSuccess,
            @Nullable CrossServerTeleportService.JoinRedirectHandle redirectHandle
    ) {
        ModuleContext ctx = getContext();
        if (ctx == null || !isEnabled()) {
            finishManagedJoinRedirect(redirectHandle, false);
            return;
        }
        String spawnKey = activeSpawnKey();
        SpawnRecord cached = spawnCache.get(spawnKey);
        if (cached != null) {
            dispatchScheduledSpawnTeleport(ctx, player, spawnKey, cached.location(), delayTicks, reason, markFirstJoinOnSuccess, redirectHandle);
            return;
        }
        repository.findByKeyAsync(spawnKey).whenComplete((opt, err) -> {
            if (!isEnabled()) {
                finishManagedJoinRedirect(redirectHandle, false);
                return;
            }
            if (err != null) {
                plugin().getLogger().log(Level.WARNING,
                        "[spawn] 自动传送失败 (" + reason + ")：玩家 " + player.getName() + " (" + player.getUniqueId()
                                + ") 查询主城键 '" + spawnKey + "' 发生异常", err);
                finishManagedJoinRedirect(redirectHandle, false);
                return;
            }
            if (opt == null || opt.isEmpty()) {
                plugin().getLogger().warning(
                        "[spawn] 自动传送失败 (" + reason + ")：玩家 " + player.getName() + " (" + player.getUniqueId()
                                + ") 触发回主城，但主城键 '" + spawnKey + "' 尚未设置（请先使用 /setspawn 设置主城）");
                finishManagedJoinRedirect(redirectHandle, false);
                return;
            }
            SpawnRecord rec = opt.get();
            spawnCache.put(rec.spawnKey(), rec);
            ModuleContext currentCtx = getContext();
            if (currentCtx == null || !isEnabled()) {
                finishManagedJoinRedirect(redirectHandle, false);
                return;
            }
            dispatchScheduledSpawnTeleport(currentCtx, player, spawnKey, rec.location(), delayTicks, reason, markFirstJoinOnSuccess, redirectHandle);
        });
    }

    private void dispatchScheduledSpawnTeleport(
            @NotNull ModuleContext ctx,
            @NotNull Player player,
            @NotNull String spawnKey,
            @NotNull ServerLocation dest,
            long delayTicks,
            @NotNull String reason,
            boolean markFirstJoinOnSuccess,
            @Nullable CrossServerTeleportService.JoinRedirectHandle redirectHandle
    ) {
        try {
            ctx.runLater(player, () -> {
                if (!isEnabled() || !player.isOnline()) {
                    finishManagedJoinRedirect(redirectHandle, false);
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
                        finishManagedJoinRedirect(redirectHandle, false);
                        return;
                    }
                    if (result == CrossServerTeleportService.TeleportResult.SUCCESS) {
                        if (markFirstJoinOnSuccess) {
                            setPlayerFlag(player.getUniqueId(), KV_FIRST_JOIN_DONE, true).whenComplete((ignored, flagErr) -> {
                                if (flagErr != null) {
                                    plugin().getLogger().log(Level.WARNING,
                                            "[spawn] 写入首次入服主城标记失败: " + player.getUniqueId(), flagErr);
                                }
                            });
                        }
                        finishManagedJoinRedirect(redirectHandle, true);
                        return;
                    }
                    if (result == CrossServerTeleportService.TeleportResult.TRANSFERRED_CROSS_SERVER) {
                        if (markFirstJoinOnSuccess) {
                            setPlayerFlag(player.getUniqueId(), KV_FIRST_JOIN_DONE, true).whenComplete((ignored, flagErr) -> {
                                if (flagErr != null) {
                                    plugin().getLogger().log(Level.WARNING,
                                            "[spawn] 写入首次入服主城标记失败: " + player.getUniqueId(), flagErr);
                                }
                            });
                        }
                        finishManagedCrossServerTransfer(redirectHandle);
                        return;
                    }
                    if (result != CrossServerTeleportService.TeleportResult.CANCELLED_QUIT) {
                        plugin().getLogger().warning(
                                "[spawn] 自动传送失败 (" + reason + ")：玩家 " + player.getName() + " (" + player.getUniqueId()
                                        + ")，主城键 '" + spawnKey + "'，目标 " + dest.server() + ":" + dest.formatCoords()
                                        + "，原因=" + describeTeleportFailure(result));
                    }
                    finishManagedJoinRedirect(redirectHandle, false);
                });
            }, delayTicks);
        } catch (RuntimeException ex) {
            finishManagedJoinRedirect(redirectHandle, false);
        }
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
