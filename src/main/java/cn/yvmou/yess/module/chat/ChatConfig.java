package cn.yvmou.yess.module.chat;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@code chat} 模块不可变配置快照（由 {@code modules/chat.yml} 解析）。
 */
public record ChatConfig(
        @NotNull Map<String, String> serverDisplayNames,
        boolean formatEnabled,
        @NotNull String defaultFormat,
        @NotNull List<GroupFormat> groupFormats,
        @NotNull FilterSettings filter,
        @NotNull CooldownSettings cooldown,
        @NotNull MentionSettings mention,
        @NotNull CrossServerChatSettings crossServerChat,
        int clearChatLines
) {

    public enum FilterMode {
        REPLACE,
        BLOCK;

        @NotNull
        public static FilterMode parse(String raw) {
            if (raw != null && raw.trim().equalsIgnoreCase("BLOCK")) {
                return BLOCK;
            }
            return REPLACE;
        }
    }

    public record GroupFormat(
            @NotNull String name,
            int priority,
            @NotNull String permission,
            @NotNull String format
    ) {
    }

    public record FilterSettings(
            boolean enabled,
            @NotNull FilterMode mode,
            @NotNull String replacement,
            boolean maskLength,
            boolean caseInsensitive,
            @NotNull List<String> words
    ) {
    }

    public record CooldownSettings(
            boolean enabled,
            double seconds
    ) {
        public long millis() {
            return Math.max(0L, Math.round(seconds * 1000.0));
        }
    }

    public record MentionSettings(
            boolean enabled,
            @NotNull String prefix,
            @NotNull String format,
            @NotNull String sound,
            float soundVolume,
            float soundPitch,
            boolean crossServer,
            boolean allowSelf,
            boolean notifyActionBar
    ) {
    }

    public record CrossServerChatSettings(
            boolean enabled,
            @NotNull String format,
            boolean logToConsole
    ) {
    }

    @NotNull
    public String displayNameForServer(@NotNull String serverId) {
        String direct = serverDisplayNames.get(serverId);
        if (direct != null && !direct.isBlank()) {
            return direct;
        }
        String lower = serverDisplayNames.get(serverId.toLowerCase(Locale.ROOT));
        if (lower != null && !lower.isBlank()) {
            return lower;
        }
        return serverId;
    }

    @NotNull
    public static ChatConfig from(@NotNull FileConfiguration cfg) {
        Map<String, String> serverDisplays = new LinkedHashMap<>();
        ConfigurationSection sdSec = cfg.getConfigurationSection("server-display-names");
        if (sdSec != null) {
            for (String key : sdSec.getKeys(false)) {
                String val = sdSec.getString(key);
                if (val != null && !val.isBlank()) {
                    serverDisplays.put(key, val);
                    serverDisplays.put(key.toLowerCase(Locale.ROOT), val);
                }
            }
        }

        boolean formatEnabled = cfg.getBoolean("format.enabled", true);
        String defaultFormat = cfg.getString(
                "format.default",
                "<dark_gray>[<aqua>{server_display}</aqua>] <white>{displayname}</white><dark_gray>: <reset>{message}"
        );
        if (defaultFormat == null || defaultFormat.isBlank()) {
            defaultFormat = "<white>{displayname}</white><dark_gray>: <reset>{message}";
        }

        List<GroupFormat> groups = new ArrayList<>();
        ConfigurationSection groupsSec = cfg.getConfigurationSection("format.groups");
        if (groupsSec != null) {
            for (String groupKey : groupsSec.getKeys(false)) {
                ConfigurationSection g = groupsSec.getConfigurationSection(groupKey);
                if (g == null) {
                    continue;
                }
                int priority = g.getInt("priority", 0);
                String perm = g.getString("permission", "yess.chat.group." + groupKey.toLowerCase(Locale.ROOT));
                String fmt = g.getString("format", "");
                if (fmt != null && !fmt.isBlank()) {
                    groups.add(new GroupFormat(groupKey, priority, perm == null ? "" : perm, fmt));
                }
            }
        }
        groups.sort(Comparator.comparingInt(GroupFormat::priority).reversed());

        FilterSettings filter = new FilterSettings(
                cfg.getBoolean("filter.enabled", true),
                FilterMode.parse(cfg.getString("filter.mode", "REPLACE")),
                nonNull(cfg.getString("filter.replacement", "*"), "*"),
                cfg.getBoolean("filter.mask-length", true),
                cfg.getBoolean("filter.case-insensitive", true),
                List.copyOf(cfg.getStringList("filter.words"))
        );

        CooldownSettings cooldown = new CooldownSettings(
                cfg.getBoolean("cooldown.enabled", true),
                Math.max(0.0, cfg.getDouble("cooldown.seconds", 1.5))
        );

        String mentionPrefix = nonNull(cfg.getString("mention.prefix", "@"), "@");
        if (mentionPrefix.isEmpty()) {
            mentionPrefix = "@";
        }
        MentionSettings mention = new MentionSettings(
                cfg.getBoolean("mention.enabled", true),
                mentionPrefix,
                nonNull(cfg.getString("mention.format", "<yellow><bold>@{name}</bold></yellow>"), "<yellow>@{name}</yellow>"),
                nonNull(cfg.getString("mention.sound", "entity.experience_orb.pickup"), ""),
                (float) Math.max(0.0, cfg.getDouble("mention.sound-volume", 1.0)),
                (float) Math.max(0.1, cfg.getDouble("mention.sound-pitch", 1.2)),
                cfg.getBoolean("mention.cross-server", true),
                cfg.getBoolean("mention.allow-self", false),
                cfg.getBoolean("mention.notify-actionbar", true)
        );

        CrossServerChatSettings cross = new CrossServerChatSettings(
                cfg.getBoolean("cross-server-chat.enabled", true),
                nonNull(cfg.getString("cross-server-chat.format", "<dark_gray>[<aqua>{server_display}</aqua>] {rendered}"), "{rendered}"),
                cfg.getBoolean("cross-server-chat.log-to-console", true)
        );

        int clearLines = Math.max(1, Math.min(300, cfg.getInt("clear-chat.lines", 100)));

        return new ChatConfig(
                Collections.unmodifiableMap(serverDisplays),
                formatEnabled,
                defaultFormat,
                Collections.unmodifiableList(groups),
                filter,
                cooldown,
                mention,
                cross,
                clearLines
        );
    }

    private static String nonNull(String value, String fallback) {
        return value != null ? value : fallback;
    }
}
