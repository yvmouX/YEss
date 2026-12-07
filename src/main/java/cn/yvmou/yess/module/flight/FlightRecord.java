package cn.yvmou.yess.module.flight;

import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import java.util.UUID;

/**
 * 玩家飞行能量持久化记录（映射 {@code {prefix}flight_energy} 表）。
 */
public record FlightRecord(
        @NotNull UUID playerUuid,
        double dailyEnergy,
        double extraEnergy,
        @NotNull String lastResetDay,
        boolean flyEnabled,
        @NotNull FlightConfig.DisplayMode barMode,
        long totalFlownSeconds,
        long updatedAt
) {

    public FlightRecord {
        Objects.requireNonNull(playerUuid, "playerUuid must not be null");
        Objects.requireNonNull(lastResetDay, "lastResetDay must not be null");
        Objects.requireNonNull(barMode, "barMode must not be null");
        dailyEnergy = sanitizeNonNegative(dailyEnergy);
        extraEnergy = sanitizeNonNegative(extraEnergy);
        totalFlownSeconds = Math.max(0L, totalFlownSeconds);
    }

    public double totalEnergy() {
        return dailyEnergy + extraEnergy;
    }

    private static double sanitizeNonNegative(double val) {
        if (!Double.isFinite(val) || val < 0.0) {
            return 0.0;
        }
        return val;
    }
}
