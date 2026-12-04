package cn.yvmou.yess.module.team;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * 小队成员职位枚举。
 */
public enum TeamRole {
    LEADER,
    MEMBER;

    @NotNull
    public static TeamRole parse(@Nullable String raw) {
        if (raw != null && raw.trim().equalsIgnoreCase("LEADER")) {
            return LEADER;
        }
        return MEMBER;
    }

    @NotNull
    public String dbValue() {
        return name().toUpperCase(Locale.ROOT);
    }
}
