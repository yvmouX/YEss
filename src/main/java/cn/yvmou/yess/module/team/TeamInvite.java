package cn.yvmou.yess.module.team;

import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * 待处理的跨服组队邀请。
 */
public record TeamInvite(
        @NotNull UUID teamId,
        @NotNull String teamName,
        @NotNull UUID inviterUuid,
        @NotNull String inviterName,
        @NotNull String inviterServer,
        @NotNull UUID targetUuid,
        long createdAt,
        long expiresAt
) {
    public boolean isExpired(long nowMillis) {
        return expiresAt > 0L && nowMillis > expiresAt;
    }
}
