package cn.yvmou.yess.core;

import org.jetbrains.annotations.NotNull;

import java.util.List;

/**
 * YEss 全部 20 个官方模块的规范 ID 常量与有序注册清单。
 */
public final class ModuleIds {

    // ===== 传送组 (TeleportModuleGroup) =====
    public static final String SPAWN = "spawn";
    public static final String HOME = "home";
    public static final String WARP = "warp";
    public static final String TPA = "tpa";
    public static final String TELEPORT = "teleport";
    public static final String WORLD = "world";

    // ===== 实用工具组 (UtilityModuleGroup) =====
    public static final String WORKBENCH = "workbench";
    public static final String PLAYER_UTILITY = "player-utility";
    public static final String PLAYER_INFO = "player-info";
    public static final String KIT = "kit";
    public static final String AFK = "afk";
    public static final String FLIGHT = "flight";

    // ===== 社交通信组 (SocialModuleGroup) =====
    public static final String CHAT = "chat";
    public static final String PRIVATE_MESSAGE = "private-message";
    public static final String ANNOUNCEMENT = "announcement";
    public static final String TEAM = "team";

    // ===== 管理与扩展组 (AdminModuleGroup) =====
    public static final String NICK = "nick";
    public static final String SIGN_EXT = "sign-ext";
    public static final String PORTAL_REGION = "portal-region";
    public static final String MODERATION = "moderation";

    /**
     * 全部 20 个官方模块 ID（有序不可变列表）。
     */
    public static final List<String> ALL = List.of(
            SPAWN, HOME, WARP, TPA, TELEPORT, WORLD,
            WORKBENCH, PLAYER_UTILITY, PLAYER_INFO, KIT, AFK, FLIGHT,
            CHAT, PRIVATE_MESSAGE, ANNOUNCEMENT, TEAM,
            NICK, SIGN_EXT, PORTAL_REGION, MODERATION
    );

    private ModuleIds() {
    }

    public static boolean isKnown(@NotNull String id) {
        return ALL.contains(id);
    }
}
