package cn.yvmou.yess.module.afk;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * 线程安全的挂机状态机（支持注入时钟以便单元测试与异步定时扫描）。
 */
public final class AfkStateTracker {

    public record AfkRecord(long sinceMillis, @Nullable String reason, @NotNull String server) {
    }

    public record TimeoutScanResult(@NotNull List<UUID> toEnterAfk, @NotNull List<UUID> toKick) {
    }

    private final LongSupplier clockMillis;
    private final Map<UUID, Long> lastActivityMillis = new ConcurrentHashMap<>();
    private final Map<UUID, AfkRecord> localAfk = new ConcurrentHashMap<>();
    private final Map<UUID, AfkRecord> remoteAfk = new ConcurrentHashMap<>();

    public AfkStateTracker() {
        this(System::currentTimeMillis);
    }

    public AfkStateTracker(@NotNull LongSupplier clockMillis) {
        this.clockMillis = Objects.requireNonNull(clockMillis, "clockMillis must not be null");
    }

    public void recordJoin(@NotNull UUID playerUuid) {
        lastActivityMillis.put(playerUuid, clockMillis.getAsLong());
        localAfk.remove(playerUuid);
        remoteAfk.remove(playerUuid);
    }

    /**
     * 记录本地玩家退出，返回退出前是否处于本服挂机状态。
     */
    public boolean recordQuit(@NotNull UUID playerUuid) {
        lastActivityMillis.remove(playerUuid);
        return localAfk.remove(playerUuid) != null;
    }

    /**
     * 刷新本地玩家活跃时间；若玩家原先处于本服 AFK，则退出 AFK 并返回 {@code true}。
     */
    public boolean touchActivity(@NotNull UUID playerUuid) {
        lastActivityMillis.put(playerUuid, clockMillis.getAsLong());
        return localAfk.remove(playerUuid) != null;
    }

    /**
     * 将本地玩家标记为挂机状态；若原先已挂机则返回 {@code false}。
     */
    public boolean enterLocalAfk(@NotNull UUID playerUuid, @NotNull String serverId, @Nullable String reason) {
        long now = clockMillis.getAsLong();
        lastActivityMillis.putIfAbsent(playerUuid, now);
        String cleanedReason = (reason == null || reason.isBlank()) ? null : reason.trim();
        return localAfk.putIfAbsent(playerUuid, new AfkRecord(now, cleanedReason, serverId)) == null;
    }

    /**
     * 退出本地挂机状态；若原先未挂机则返回 {@code false}。
     */
    public boolean exitLocalAfk(@NotNull UUID playerUuid) {
        lastActivityMillis.put(playerUuid, clockMillis.getAsLong());
        return localAfk.remove(playerUuid) != null;
    }

    /**
     * 同步远端节点广播的玩家挂机状态。
     */
    public void setRemoteAfk(@NotNull UUID playerUuid, @NotNull String remoteServer, boolean afk, @Nullable String reason) {
        if (afk) {
            String cleaned = (reason == null || reason.isBlank()) ? null : reason.trim();
            remoteAfk.put(playerUuid, new AfkRecord(clockMillis.getAsLong(), cleaned, remoteServer));
        } else {
            remoteAfk.computeIfPresent(playerUuid, (id, existing) ->
                    existing.server().equalsIgnoreCase(remoteServer) ? null : existing);
        }
    }

    public boolean isLocalAfk(@NotNull UUID playerUuid) {
        return localAfk.containsKey(playerUuid);
    }

    public boolean isAfkAnywhere(@NotNull UUID playerUuid) {
        return localAfk.containsKey(playerUuid) || remoteAfk.containsKey(playerUuid);
    }

    @NotNull
    public Optional<AfkRecord> getAfkRecord(@NotNull UUID playerUuid) {
        AfkRecord local = localAfk.get(playerUuid);
        return Optional.ofNullable(local != null ? local : remoteAfk.get(playerUuid));
    }

    public long getLastActivityMillis(@NotNull UUID playerUuid) {
        return lastActivityMillis.getOrDefault(playerUuid, 0L);
    }

    /**
     * 扫描全部本地追踪玩家的活跃时间戳，判定应自动进入挂机与应自动踢出的玩家清单。
     */
    @NotNull
    public TimeoutScanResult evaluateTimeouts(long afkTimeoutSeconds, boolean kickEnabled, long kickTimeoutSeconds) {
        long now = clockMillis.getAsLong();
        long afkThresholdMs = afkTimeoutSeconds > 0L ? afkTimeoutSeconds * 1000L : Long.MAX_VALUE;
        long kickThresholdMs = (kickEnabled && kickTimeoutSeconds > 0L) ? kickTimeoutSeconds * 1000L : Long.MAX_VALUE;

        List<UUID> toEnterAfk = new ArrayList<>();
        List<UUID> toKick = new ArrayList<>();

        for (Map.Entry<UUID, Long> entry : lastActivityMillis.entrySet()) {
            UUID uuid = entry.getKey();
            long idleMs = Math.max(0L, now - entry.getValue());
            if (idleMs >= kickThresholdMs) {
                toKick.add(uuid);
            } else if (idleMs >= afkThresholdMs && !localAfk.containsKey(uuid)) {
                toEnterAfk.add(uuid);
            }
        }
        return new TimeoutScanResult(toEnterAfk, toKick);
    }

    public void clear() {
        lastActivityMillis.clear();
        localAfk.clear();
        remoteAfk.clear();
    }
}
