package cn.yvmou.yess.module.signext;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Optional;

/**
 * 功能交互木牌类型枚举（零耦合，不硬依赖其他模块代码）。
 */
public enum SignActionType {

    WARP("warp", "[Warp]", "<dark_blue><bold>[Warp]</bold></dark_blue>"),
    KIT("kit", "[Kit]", "<dark_purple><bold>[Kit]</bold></dark_purple>"),
    SPAWN("spawn", "[Spawn]", "<dark_green><bold>[Spawn]</bold></dark_green>"),
    HEAL("heal", "[Heal]", "<red><bold>[Heal]</bold></red>"),
    FEED("feed", "[Feed]", "<gold><bold>[Feed]</bold></gold>"),
    TRASH("trash", "[Trash]", "<dark_gray><bold>[Trash]</bold></dark_gray>"),
    COMMAND("command", "[Command]", "<dark_aqua><bold>[Command]</bold></dark_aqua>"),
    SERVER("server", "[Server]", "<blue><bold>[Server]</bold></blue>");

    private final String configKey;
    private final String tag;
    private final String defaultHeader;

    SignActionType(@NotNull String configKey, @NotNull String tag, @NotNull String defaultHeader) {
        this.configKey = configKey;
        this.tag = tag;
        this.defaultHeader = defaultHeader;
    }

    @NotNull
    public String configKey() {
        return configKey;
    }

    @NotNull
    public String tag() {
        return tag;
    }

    @NotNull
    public String defaultHeader() {
        return defaultHeader;
    }

    @NotNull
    public String createPermission() {
        return "yess.sign.create." + configKey;
    }

    @NotNull
    public String usePermission() {
        return "yess.sign.use." + configKey;
    }

    /**
     * 按纯文本首行解析功能木牌类型（不区分大小写）。
     */
    @NotNull
    public static Optional<SignActionType> fromPlainHeader(@Nullable String plainLine0) {
        if (plainLine0 == null || plainLine0.isBlank()) {
            return Optional.empty();
        }
        String normalized = plainLine0.trim().toLowerCase(Locale.ROOT);
        for (SignActionType type : values()) {
            if (type.tag.toLowerCase(Locale.ROOT).equals(normalized)) {
                return Optional.of(type);
            }
        }
        return Optional.empty();
    }
}
