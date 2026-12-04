package cn.yvmou.yess.core;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * 跨服待落地传送票据（持久化于 {@code {prefix}pending_teleports}）。
 */
public record PendingTeleport(
        @NotNull UUID playerUuid,
        @NotNull ServerLocation destination,
        @Nullable String reason,
        long createdAt,
        long expiresAt
) {
    public PendingTeleport {
        Objects.requireNonNull(playerUuid, "playerUuid must not be null");
        Objects.requireNonNull(destination, "destination must not be null");
    }

    public boolean isExpired(long nowMillis) {
        return expiresAt > 0 && nowMillis > expiresAt;
    }
}
