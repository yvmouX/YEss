package cn.yvmou.yess.module.team;

import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import java.util.UUID;

/**
 * 小队成员不可变记录（以玩家 UUID 为唯一标识）。
 */
public record TeamMember(
        @NotNull UUID playerUuid,
        @NotNull TeamRole role,
        long joinedAt
) {
    public TeamMember {
        Objects.requireNonNull(playerUuid, "playerUuid must not be null");
        Objects.requireNonNull(role, "role must not be null");
    }
}
