package cn.yvmou.yess.module.moderation;

import org.jetbrains.annotations.NotNull;

/**
 * 处罚记录类型。
 */
public enum PunishmentType {
    BAN("封禁"),
    MUTE("禁言"),
    WARN("警告"),
    KICK("踢出");

    private final String displayName;

    PunishmentType(@NotNull String displayName) {
        this.displayName = displayName;
    }

    @NotNull
    public String displayName() {
        return displayName;
    }
}
