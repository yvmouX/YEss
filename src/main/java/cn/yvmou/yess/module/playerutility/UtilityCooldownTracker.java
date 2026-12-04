package cn.yvmou.yess.module.playerutility;

import org.jetbrains.annotations.NotNull;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * 线程安全的按功能与玩家隔离冷却计时器。
 */
public final class UtilityCooldownTracker {

    private final LongSupplier clockMillis;
    private final Map<String, Map<UUID, Long>> expiryMap = new ConcurrentHashMap<>();

    public UtilityCooldownTracker() {
        this(System::currentTimeMillis);
    }

    public UtilityCooldownTracker(@NotNull LongSupplier clockMillis) {
        this.clockMillis = Objects.requireNonNull(clockMillis);
    }

    /**
     * 查询剩余冷却秒数（向上取整）；若未在冷却中返回 {@code 0}。
     */
    public long remainingSeconds(@NotNull String action, @NotNull UUID playerUuid) {
        Map<UUID, Long> perAction = expiryMap.get(action);
        if (perAction == null) {
            return 0L;
        }
        Long expiresAt = perAction.get(playerUuid);
        if (expiresAt == null) {
            return 0L;
        }
        long diff = expiresAt - clockMillis.getAsLong();
        if (diff <= 0L) {
            perAction.remove(playerUuid, expiresAt);
            return 0L;
        }
        return (diff + 999L) / 1000L;
    }

    /**
     * 记录一次功能使用冷却。
     */
    public void record(@NotNull String action, @NotNull UUID playerUuid, long cooldownSeconds) {
        if (cooldownSeconds <= 0L) {
            return;
        }
        long expiresAt = clockMillis.getAsLong() + cooldownSeconds * 1000L;
        expiryMap.computeIfAbsent(action, k -> new ConcurrentHashMap<>()).put(playerUuid, expiresAt);
    }

    public void clearPlayer(@NotNull UUID playerUuid) {
        for (Map<UUID, Long> perAction : expiryMap.values()) {
            perAction.remove(playerUuid);
        }
    }

    public void clearAll() {
        expiryMap.clear();
    }
}
