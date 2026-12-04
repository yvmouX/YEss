package cn.yvmou.yess.module.teleport;

import cn.yvmou.yess.core.ServerLocation;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import java.util.UUID;

/**
 * 玩家上一次传送或死亡位置记录（供 {@code /back} 跨服返回使用）。
 */
public record BackLocationRecord(
        @NotNull UUID playerUuid,
        @NotNull ServerLocation location,
        @NotNull String reason,
        long updatedAt
) {
    public static final String REASON_DEATH = "death";
    public static final String REASON_TELEPORT = "teleport";

    public BackLocationRecord {
        Objects.requireNonNull(playerUuid, "playerUuid must not be null");
        Objects.requireNonNull(location, "location must not be null");
        reason = (reason == null || reason.isBlank()) ? REASON_TELEPORT : reason;
    }

    public boolean isDeathLocation() {
        return REASON_DEATH.equalsIgnoreCase(reason);
    }
}
