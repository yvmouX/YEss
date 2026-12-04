package cn.yvmou.yess.module.tpa;

import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import java.util.UUID;

/**
 * 玩家互传请求值对象（不可变，线程安全，支持跨服序列化传递）。
 */
public record TpaRequest(
        @NotNull UUID requestId,
        @NotNull Type type,
        @NotNull UUID requesterUuid,
        @NotNull String requesterName,
        @NotNull String requesterServer,
        @NotNull UUID targetUuid,
        @NotNull String targetName,
        @NotNull String targetServer,
        long createdAt,
        long expiresAt
) {

    public enum Type {
        /** 请求传送到目标身边（/tpa） */
        TPA,
        /** 请求目标传送到自己身边（/tpahere） */
        TPAHERE
    }

    public TpaRequest {
        Objects.requireNonNull(requestId, "requestId must not be null");
        Objects.requireNonNull(type, "type must not be null");
        Objects.requireNonNull(requesterUuid, "requesterUuid must not be null");
        Objects.requireNonNull(requesterName, "requesterName must not be null");
        Objects.requireNonNull(requesterServer, "requesterServer must not be null");
        Objects.requireNonNull(targetUuid, "targetUuid must not be null");
        Objects.requireNonNull(targetName, "targetName must not be null");
        Objects.requireNonNull(targetServer, "targetServer must not be null");
    }

    public boolean isExpired(long nowMillis) {
        return nowMillis >= expiresAt;
    }

    public long remainingSeconds(long nowMillis) {
        long rem = expiresAt - nowMillis;
        return rem <= 0L ? 0L : (rem + 999L) / 1000L;
    }
}
