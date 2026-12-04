package cn.yvmou.yess.core;

import cn.yvmou.ylib.scheduler.UniversalTask;
import cn.yvmou.ylib.scheduler.UniversalScheduler;
import cn.yvmou.yess.storage.StorageManager;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.net.InetSocketAddress;
import java.sql.SQLException;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * 玩家核心档案服务：负责档案异步加载、内存缓存、上下线更新、定时游玩时长刷新以及按名/UUID 查询离线玩家。
 */
public final class PlayerProfileService implements Listener {

    private final StorageManager storage;
    private final UniversalScheduler scheduler;
    private final Supplier<CoreConfig> configSupplier;
    private final Logger logger;

    private final Map<UUID, PlayerProfile> cache = new ConcurrentHashMap<>();
    private final Map<String, UUID> nameIndex = new ConcurrentHashMap<>();
    private final Map<UUID, Long> sessionLastFlushMillis = new ConcurrentHashMap<>();

    private volatile UniversalTask flushTask;

    public PlayerProfileService(
            @NotNull StorageManager storage,
            @NotNull UniversalScheduler scheduler,
            @NotNull Supplier<CoreConfig> configSupplier,
            @NotNull Logger logger
    ) {
        this.storage = Objects.requireNonNull(storage, "storage must not be null");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler must not be null");
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier must not be null");
        this.logger = Objects.requireNonNull(logger, "logger must not be null");
    }

    public void start() {
        long now = System.currentTimeMillis();
        for (Player player : Bukkit.getOnlinePlayers()) {
            handleJoin(player.getUniqueId(), player.getName(), extractIp(player), now);
        }
        restartFlushTask();
    }

    public void restartFlushTask() {
        if (flushTask != null) {
            flushTask.cancel();
            flushTask = null;
        }
        long periodTicks = Math.max(200L, configSupplier.get().playtimeFlushIntervalSeconds() * 20L);
        flushTask = scheduler.runTimerAsync(this::flushAllOnlinePlaytime, periodTicks, periodTicks);
    }

    public void shutdown() {
        if (flushTask != null) {
            flushTask.cancel();
            flushTask = null;
        }
        flushAllOnlinePlaytimeSync();
        sessionLastFlushMillis.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        handleJoin(player.getUniqueId(), player.getName(), extractIp(player), System.currentTimeMillis());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        handleQuit(event.getPlayer().getUniqueId(), System.currentTimeMillis());
    }

    public void handleJoin(@NotNull UUID uuid, @NotNull String name, @Nullable String ip, long nowMillis) {
        String serverId = configSupplier.get().serverId();
        sessionLastFlushMillis.put(uuid, nowMillis);
        nameIndex.put(name.toLowerCase(Locale.ROOT), uuid);

        // 先放一份乐观内存缓存，保证后续立即查询（如 PAPI / 欢迎消息）有值可读
        cache.compute(uuid, (id, existing) -> existing == null
                ? new PlayerProfile(id, name, nowMillis, nowMillis, serverId, 0L, ip)
                : existing.withLogin(name, nowMillis, serverId, ip));

        scheduler.runAsync(() -> {
            try {
                Optional<PlayerProfile> dbProfile = storage.findPlayerProfile(uuid);
                PlayerProfile merged = dbProfile
                        .map(p -> p.withLogin(name, nowMillis, serverId, ip))
                        .orElseGet(() -> new PlayerProfile(uuid, name, nowMillis, nowMillis, serverId, 0L, ip));
                storage.upsertPlayerProfile(merged);
                cache.put(uuid, merged);
                nameIndex.put(merged.name().toLowerCase(Locale.ROOT), uuid);
            } catch (SQLException ex) {
                logger.log(Level.SEVERE, "异步加载/更新玩家档案失败: " + name + " (" + uuid + ")", ex);
            }
        });
    }

    public void handleQuit(@NotNull UUID uuid, long nowMillis) {
        Long lastFlush = sessionLastFlushMillis.remove(uuid);
        if (lastFlush == null) {
            return;
        }
        long deltaSec = Math.max(0L, (nowMillis - lastFlush) / 1000L);
        String serverId = configSupplier.get().serverId();
        cache.computeIfPresent(uuid, (id, profile) -> profile.withAddedPlaytime(deltaSec, nowMillis, serverId));

        scheduler.runAsync(() -> {
            try {
                storage.addPlaytime(uuid, deltaSec, nowMillis, serverId);
            } catch (SQLException ex) {
                logger.log(Level.SEVERE, "离线时持久化玩家游玩时长失败: " + uuid, ex);
            }
        });
    }

    /**
     * 定时将所有在线玩家增量游玩时长刷入数据库。
     */
    public void flushAllOnlinePlaytime() {
        flushAllOnlinePlaytimeSync();
    }

    private void flushAllOnlinePlaytimeSync() {
        if (sessionLastFlushMillis.isEmpty()) {
            return;
        }
        long now = System.currentTimeMillis();
        String serverId = configSupplier.get().serverId();
        for (Map.Entry<UUID, Long> entry : sessionLastFlushMillis.entrySet()) {
            UUID uuid = entry.getKey();
            long last = entry.getValue();
            long deltaSec = (now - last) / 1000L;
            if (deltaSec <= 0L) {
                continue;
            }
            if (!sessionLastFlushMillis.replace(uuid, last, now)) {
                continue;
            }
            cache.computeIfPresent(uuid, (id, profile) -> profile.withAddedPlaytime(deltaSec, now, serverId));
            try {
                storage.addPlaytime(uuid, deltaSec, now, serverId);
            } catch (SQLException ex) {
                logger.log(Level.WARNING, "定时刷新玩家游玩时长失败: " + uuid, ex);
            }
        }
    }

    // ==================== 查询接口 ====================

    /**
     * 从内存缓存即时读取档案（含当前未落库会话增量秒数）；未缓存则返回 {@link Optional#empty()}。
     */
    @NotNull
    public Optional<PlayerProfile> getCached(@NotNull UUID uuid) {
        PlayerProfile profile = cache.get(uuid);
        if (profile == null) {
            return Optional.empty();
        }
        return Optional.of(withLivePlaytime(profile));
    }

    /**
     * 获取玩家实时累计游玩时长（秒，含本次在线未落库增量）。
     */
    public long getLivePlaytimeSeconds(@NotNull UUID uuid) {
        return getCached(uuid).map(PlayerProfile::playtimeSeconds).orElse(0L);
    }

    /**
     * 按 UUID 异步查询玩家档案（优先命中内存缓存，未命中则查数据库）。
     */
    @NotNull
    public CompletableFuture<Optional<PlayerProfile>> findByUuid(@NotNull UUID uuid) {
        Optional<PlayerProfile> cached = getCached(uuid);
        if (cached.isPresent()) {
            return CompletableFuture.completedFuture(cached);
        }
        CompletableFuture<Optional<PlayerProfile>> future = new CompletableFuture<>();
        scheduler.runAsync(() -> {
            try {
                Optional<PlayerProfile> loaded = storage.findPlayerProfile(uuid);
                loaded.ifPresent(p -> {
                    cache.putIfAbsent(p.uuid(), p);
                    nameIndex.put(p.name().toLowerCase(Locale.ROOT), p.uuid());
                });
                future.complete(loaded.map(this::withLivePlaytime));
            } catch (Throwable ex) {
                logger.log(Level.WARNING, "按 UUID 查询玩家档案失败: " + uuid, ex);
                future.completeExceptionally(ex);
            }
        });
        return future;
    }

    /**
     * 按玩家名（不区分大小写）异步查询玩家档案（支持离线玩家）。
     */
    @NotNull
    public CompletableFuture<Optional<PlayerProfile>> findByName(@NotNull String name) {
        String lower = name.toLowerCase(Locale.ROOT);
        UUID indexed = nameIndex.get(lower);
        if (indexed != null) {
            Optional<PlayerProfile> cached = getCached(indexed);
            if (cached.isPresent() && cached.get().name().equalsIgnoreCase(name)) {
                return CompletableFuture.completedFuture(cached);
            }
        }
        CompletableFuture<Optional<PlayerProfile>> future = new CompletableFuture<>();
        scheduler.runAsync(() -> {
            try {
                Optional<PlayerProfile> loaded = storage.findPlayerProfileByName(name);
                loaded.ifPresent(p -> {
                    cache.putIfAbsent(p.uuid(), p);
                    nameIndex.put(p.name().toLowerCase(Locale.ROOT), p.uuid());
                });
                future.complete(loaded.map(this::withLivePlaytime));
            } catch (Throwable ex) {
                logger.log(Level.WARNING, "按名称查询玩家档案失败: " + name, ex);
                future.completeExceptionally(ex);
            }
        });
        return future;
    }

    /**
     * 按名称或 UUID 字符串异步解析玩家 UUID（依次查在线玩家、内存索引、数据库）。
     */
    @NotNull
    public CompletableFuture<Optional<UUID>> resolveUuid(@NotNull String nameOrUuid) {
        try {
            return CompletableFuture.completedFuture(Optional.of(UUID.fromString(nameOrUuid)));
        } catch (IllegalArgumentException ignored) {
        }
        Player online = Bukkit.getPlayerExact(nameOrUuid);
        if (online != null) {
            return CompletableFuture.completedFuture(Optional.of(online.getUniqueId()));
        }
        return findByName(nameOrUuid).thenApply(opt -> opt.map(PlayerProfile::uuid));
    }

    private PlayerProfile withLivePlaytime(PlayerProfile profile) {
        Long lastFlush = sessionLastFlushMillis.get(profile.uuid());
        if (lastFlush == null) {
            return profile;
        }
        long pendingSec = Math.max(0L, (System.currentTimeMillis() - lastFlush) / 1000L);
        if (pendingSec == 0L) {
            return profile;
        }
        return profile.withAddedPlaytime(pendingSec, System.currentTimeMillis(), configSupplier.get().serverId());
    }

    @Nullable
    private static String extractIp(@NotNull Player player) {
        InetSocketAddress addr = player.getAddress();
        if (addr == null || addr.getAddress() == null) {
            return null;
        }
        return addr.getAddress().getHostAddress();
    }
}
