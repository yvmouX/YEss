package cn.yvmou.yess.module.spawn;

import cn.yvmou.yess.core.ServerLocation;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * 主城 / 重生点记录（不可变，线程安全）。
 *
 * @param spawnKey  主城标识键（全局主城默认 {@code "default"}，本服主城为 {@code serverId}）
 * @param location  目标跨服位置
 * @param updatedAt 最近更新时间戳（毫秒）
 */
public record SpawnRecord(
        @NotNull String spawnKey,
        @NotNull ServerLocation location,
        long updatedAt
) {
    public SpawnRecord {
        Objects.requireNonNull(spawnKey, "spawnKey must not be null");
        Objects.requireNonNull(location, "location must not be null");
        if (spawnKey.isBlank()) {
            throw new IllegalArgumentException("spawnKey must not be blank");
        }
    }
}
