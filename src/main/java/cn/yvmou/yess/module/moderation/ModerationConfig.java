package cn.yvmou.yess.module.moderation;

import org.bukkit.configuration.file.FileConfiguration;
import org.jetbrains.annotations.NotNull;

import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * {@code moderation} 模块配置快照（每个子功能均独立可控）。
 */
public record ModerationConfig(
        boolean punishmentsEnabled,
        boolean muteEnabled,
        boolean freezeEnabled,
        boolean gamemodeEnabled,
        boolean vanishEnabled,
        boolean inventoryInspectEnabled,
        boolean staffChatEnabled,
        boolean sudoEnabled,
        @NotNull String defaultKickReason,
        @NotNull String defaultBanReason,
        @NotNull String defaultMuteReason,
        int historyLimit,
        @NotNull Set<String> muteBlockedCommands,
        @NotNull Set<String> freezeAllowedCommands,
        boolean vanishPreventPickup,
        boolean vanishPreventDamage,
        boolean vanishPreventMobTarget,
        boolean staffChatLogConsole
) {

    public static final String FEATURE_PUNISHMENTS = "punishments";
    public static final String FEATURE_MUTE = "mute";
    public static final String FEATURE_FREEZE = "freeze";
    public static final String FEATURE_GAMEMODE = "gamemode";
    public static final String FEATURE_VANISH = "vanish";
    public static final String FEATURE_INVENTORY_INSPECT = "inventory-inspect";
    public static final String FEATURE_STAFF_CHAT = "staff-chat";
    public static final String FEATURE_SUDO = "sudo";

    private static final List<String> DEFAULT_MUTE_BLOCKED = List.of(
            "msg", "w", "r", "tell", "whisper", "reply", "m", "pm", "t", "me", "emsg", "etell"
    );

    private static final List<String> DEFAULT_FREEZE_ALLOWED = List.of(
            "msg", "w", "r", "tell", "helpop"
    );

    @NotNull
    public static ModerationConfig defaults() {
        return new ModerationConfig(
                true, true, true, true, true,
                false, // 默认关闭背包/末影箱查看以避让 OpenInv
                true, true,
                "违反服务器规则",
                "违反服务器规则",
                "违反聊天规范",
                20,
                normalizeCommandSet(DEFAULT_MUTE_BLOCKED),
                normalizeCommandSet(DEFAULT_FREEZE_ALLOWED),
                true, true, true, true
        );
    }

    @NotNull
    public static ModerationConfig from(@NotNull FileConfiguration cfg) {
        boolean punishments = cfg.getBoolean("features.punishments", true);
        boolean mute = cfg.getBoolean("features.mute", true);
        boolean freeze = cfg.getBoolean("features.freeze", true);
        boolean gamemode = cfg.getBoolean("features.gamemode", true);
        boolean vanish = cfg.getBoolean("features.vanish", true);
        // 默认关闭以避让 OpenInv 等专用背包查看插件
        boolean invInspect = cfg.getBoolean("features.inventory-inspect", false);
        boolean staffChat = cfg.getBoolean("features.staff-chat", true);
        boolean sudo = cfg.getBoolean("features.sudo", true);

        String kickReason = cfg.getString("defaults.kick-reason", "违反服务器规则");
        String banReason = cfg.getString("defaults.ban-reason", "违反服务器规则");
        String muteReason = cfg.getString("defaults.mute-reason", "违反聊天规范");
        int historyLimit = Math.max(1, Math.min(100, cfg.getInt("defaults.history-limit", 20)));

        List<String> muteBlocked = cfg.contains("mute.blocked-commands")
                ? cfg.getStringList("mute.blocked-commands")
                : DEFAULT_MUTE_BLOCKED;
        List<String> freezeAllowed = cfg.contains("freeze.allowed-commands")
                ? cfg.getStringList("freeze.allowed-commands")
                : DEFAULT_FREEZE_ALLOWED;

        boolean vanishPickup = cfg.getBoolean("vanish.prevent-pickup", true);
        boolean vanishDamage = cfg.getBoolean("vanish.prevent-damage", true);
        boolean vanishMobTarget = cfg.getBoolean("vanish.prevent-mob-target", true);
        boolean scConsole = cfg.getBoolean("staff-chat.log-to-console", true);

        return new ModerationConfig(
                punishments, mute, freeze, gamemode, vanish, invInspect, staffChat, sudo,
                kickReason == null || kickReason.isBlank() ? "违反服务器规则" : kickReason,
                banReason == null || banReason.isBlank() ? "违反服务器规则" : banReason,
                muteReason == null || muteReason.isBlank() ? "违反聊天规范" : muteReason,
                historyLimit,
                normalizeCommandSet(muteBlocked),
                normalizeCommandSet(freezeAllowed),
                vanishPickup, vanishDamage, vanishMobTarget, scConsole
        );
    }

    public boolean isFeatureEnabled(@NotNull String featureKey) {
        return switch (featureKey) {
            case FEATURE_PUNISHMENTS -> punishmentsEnabled;
            case FEATURE_MUTE -> muteEnabled;
            case FEATURE_FREEZE -> freezeEnabled;
            case FEATURE_GAMEMODE -> gamemodeEnabled;
            case FEATURE_VANISH -> vanishEnabled;
            case FEATURE_INVENTORY_INSPECT -> inventoryInspectEnabled;
            case FEATURE_STAFF_CHAT -> staffChatEnabled;
            case FEATURE_SUDO -> sudoEnabled;
            default -> false;
        };
    }

    @NotNull
    public static Set<String> normalizeCommandSet(@NotNull List<String> commands) {
        Set<String> set = new HashSet<>();
        for (String raw : commands) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String cmd = raw.trim().toLowerCase(Locale.ROOT);
            if (cmd.startsWith("/")) {
                cmd = cmd.substring(1);
            }
            int colon = cmd.indexOf(':');
            if (colon >= 0 && colon + 1 < cmd.length()) {
                cmd = cmd.substring(colon + 1);
            }
            if (!cmd.isEmpty()) {
                set.add(cmd);
            }
        }
        return Collections.unmodifiableSet(set);
    }

    /**
     * 从 {@code PlayerCommandPreprocessEvent#getMessage()} 提取归一化后的基础指令名（不含斜杠与命名空间前缀）。
     */
    @NotNull
    public static String extractBaseCommand(@NotNull String rawMessage) {
        String trimmed = rawMessage.trim();
        if (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1);
        }
        int space = trimmed.indexOf(' ');
        String token = space >= 0 ? trimmed.substring(0, space) : trimmed;
        int colon = token.indexOf(':');
        if (colon >= 0 && colon + 1 < token.length()) {
            token = token.substring(colon + 1);
        }
        return token.toLowerCase(Locale.ROOT);
    }
}
