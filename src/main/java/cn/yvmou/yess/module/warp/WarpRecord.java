package cn.yvmou.yess.module.warp;

import cn.yvmou.yess.core.ServerLocation;
import org.jetbrains.annotations.NotNull;

import java.util.Objects;

/**
 * 公共地标记录（不可变，线程安全）。
 *
 * @param warpName           地标名称（规范化小写）
 * @param location           跨服目标位置
 * @param description        地标简介（可为空串）
 * @param permissionRequired 是否强制校验独立地标权限 {@code yess.warp.use.<name>}
 * @param createdBy          创建者名称
 * @param updatedAt          最近更新时间戳（毫秒）
 */
public record WarpRecord(
        @NotNull String warpName,
        @NotNull ServerLocation location,
        @NotNull String description,
        boolean permissionRequired,
        @NotNull String createdBy,
        long updatedAt
) {
    public WarpRecord {
        Objects.requireNonNull(warpName, "warpName must not be null");
        Objects.requireNonNull(location, "location must not be null");
        description = description == null ? "" : description;
        createdBy = createdBy == null ? "" : createdBy;
        if (warpName.isBlank()) {
            throw new IllegalArgumentException("warpName must not be blank");
        }
    }
}
