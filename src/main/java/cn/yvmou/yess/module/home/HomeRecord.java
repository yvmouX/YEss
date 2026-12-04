package cn.yvmou.yess.module.home;

import cn.yvmou.yess.core.ServerLocation;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import java.util.UUID;

/**
 * 玩家之家记录（不可变，线程安全）。
 *
 * @param playerUuid 所属玩家 UUID
 * @param homeName   家名称（规范化小写）
 * @param location   跨服位置
 * @param createdAt  创建时间戳（毫秒）
 * @param updatedAt  最近更新时间戳（毫秒）
 */
public record HomeRecord(
        @NotNull UUID playerUuid,
        @NotNull String homeName,
        @NotNull ServerLocation location,
        long createdAt,
        long updatedAt
) {
    public HomeRecord {
        Objects.requireNonNull(playerUuid, "playerUuid must not be null");
        Objects.requireNonNull(homeName, "homeName must not be null");
        Objects.requireNonNull(location, "location must not be null");
        if (homeName.isBlank()) {
            throw new IllegalArgumentException("homeName must not be blank");
        }
    }
}
