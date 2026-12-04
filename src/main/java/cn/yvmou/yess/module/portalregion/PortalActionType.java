package cn.yvmou.yess.module.portalregion;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Optional;

/**
 * 区域传送门触发动作类型。
 */
public enum PortalActionType {
    /** 代理端跨服切服（ProxyBridge / CrossServerService#connectPlayer）。 */
    SERVER,
    /** 以控制台身份在全局区域线程执行命令。 */
    COMMAND_CONSOLE,
    /** 以玩家自身身份在实体线程执行命令。 */
    COMMAND_PLAYER,
    /** 通过统一安全传送管线传送至指定坐标（支持同服与跨服）。 */
    TELEPORT;

    @NotNull
    public static Optional<PortalActionType> parse(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        try {
            return Optional.of(valueOf(normalized));
        } catch (IllegalArgumentException ex) {
            return Optional.empty();
        }
    }
}
