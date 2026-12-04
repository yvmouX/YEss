package cn.yvmou.yess.module.announcement;

import net.kyori.adventure.bossbar.BossBar;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * {@code announcement} 模块不可变配置快照（包含 4 个独立子功能配置）。
 */
public record AnnouncementConfig(
        @NotNull SchedulerSettings scheduler,
        @NotNull BroadcastSettings broadcast,
        @NotNull WelcomeSettings welcome,
        @NotNull EventMessagesSettings eventMessages
) {

    public enum DisplayType {
        CHAT,
        ACTION_BAR,
        TITLE,
        BOSS_BAR;

        @NotNull
        public static DisplayType parse(@Nullable String raw) {
            if (raw == null || raw.isBlank()) {
                return CHAT;
            }
            try {
                return DisplayType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ignored) {
                return CHAT;
            }
        }
    }

    public enum RotationMode {
        SEQUENTIAL,
        RANDOM;

        @NotNull
        public static RotationMode parse(@Nullable String raw) {
            if (raw != null && raw.trim().equalsIgnoreCase("RANDOM")) {
                return RANDOM;
            }
            return SEQUENTIAL;
        }
    }

    public record AnnouncementEntry(
            @NotNull DisplayType type,
            @NotNull List<String> lines,
            @NotNull String message,
            @NotNull String title,
            @NotNull String subtitle,
            int fadeInTicks,
            int stayTicks,
            int fadeOutTicks,
            @NotNull BossBar.Color bossBarColor,
            @NotNull BossBar.Overlay bossBarOverlay,
            int bossBarDurationSeconds,
            @NotNull String sound,
            float soundVolume,
            float soundPitch,
            @NotNull String permission
    ) {
        @NotNull
        public String previewText() {
            return switch (type) {
                case CHAT -> lines.isEmpty() ? message : lines.get(0);
                case TITLE -> title.isEmpty() ? subtitle : title;
                case ACTION_BAR, BOSS_BAR -> message;
            };
        }
    }

    public record SchedulerSettings(
            boolean enabled,
            int intervalSeconds,
            @NotNull RotationMode mode,
            int minPlayers,
            @NotNull List<AnnouncementEntry> entries
    ) {
    }

    public record BroadcastSettings(
            boolean enabled,
            boolean crossServer,
            @NotNull String format,
            @NotNull String localFormat,
            @NotNull String sound,
            float soundVolume,
            float soundPitch,
            boolean logToConsole
    ) {
    }

    public record WelcomeProfile(
            @NotNull List<String> lines,
            @NotNull String title,
            @NotNull String subtitle,
            int fadeInTicks,
            int stayTicks,
            int fadeOutTicks,
            @NotNull String sound,
            float soundVolume,
            float soundPitch,
            @NotNull String broadcast
    ) {
    }

    public record WelcomeSettings(
            boolean enabled,
            int delayTicks,
            @NotNull WelcomeProfile join,
            @NotNull WelcomeProfile firstJoin,
            @NotNull List<String> motd,
            @NotNull List<String> rules
    ) {
    }

    public record EventMessagesSettings(
            boolean enabled,
            boolean suppressWhenEmpty,
            @NotNull String join,
            @NotNull String firstJoin,
            @NotNull String quit
    ) {
    }

    @NotNull
    public static AnnouncementConfig from(@NotNull FileConfiguration cfg) {
        // 1. scheduler
        boolean schedEnabled = cfg.getBoolean("scheduler.enabled", true);
        int interval = Math.max(5, cfg.getInt("scheduler.interval-seconds", 300));
        RotationMode mode = RotationMode.parse(cfg.getString("scheduler.mode", "SEQUENTIAL"));
        int minPlayers = Math.max(0, cfg.getInt("scheduler.min-players", 1));
        List<AnnouncementEntry> entries = parseEntries(cfg.getMapList("scheduler.entries"));
        SchedulerSettings scheduler = new SchedulerSettings(schedEnabled, interval, mode, minPlayers, List.copyOf(entries));

        // 2. broadcast
        BroadcastSettings broadcast = new BroadcastSettings(
                cfg.getBoolean("broadcast.enabled", true),
                cfg.getBoolean("broadcast.cross-server", true),
                nonNull(cfg.getString("broadcast.format"), "<dark_gray>[<gold><bold>全服广播</bold></gold><dark_gray>] <white>{message}"),
                nonNull(cfg.getString("broadcast.local-format"), "<dark_gray>[<gold><bold>公告</bold></gold><dark_gray>] <white>{message}"),
                nonNull(cfg.getString("broadcast.sound"), ""),
                (float) Math.max(0.0, cfg.getDouble("broadcast.sound-volume", 0.8)),
                (float) Math.max(0.1, cfg.getDouble("broadcast.sound-pitch", 1.2)),
                cfg.getBoolean("broadcast.log-to-console", true)
        );

        // 3. welcome
        WelcomeProfile joinProfile = parseWelcomeProfile(cfg.getConfigurationSection("welcome.join"));
        WelcomeProfile firstJoinProfile = parseWelcomeProfile(cfg.getConfigurationSection("welcome.first-join"));
        WelcomeSettings welcome = new WelcomeSettings(
                cfg.getBoolean("welcome.enabled", true),
                Math.max(0, cfg.getInt("welcome.delay-ticks", 2)),
                joinProfile,
                firstJoinProfile,
                List.copyOf(cfg.getStringList("welcome.motd")),
                List.copyOf(cfg.getStringList("welcome.rules"))
        );

        // 4. event-messages (严格默认 false)
        EventMessagesSettings eventMessages = new EventMessagesSettings(
                cfg.getBoolean("event-messages.enabled", false),
                cfg.getBoolean("event-messages.suppress-when-empty", true),
                nonNull(cfg.getString("event-messages.join"), ""),
                nonNull(cfg.getString("event-messages.first-join"), ""),
                nonNull(cfg.getString("event-messages.quit"), "")
        );

        return new AnnouncementConfig(scheduler, broadcast, welcome, eventMessages);
    }

    private static List<AnnouncementEntry> parseEntries(List<Map<?, ?>> rawList) {
        List<AnnouncementEntry> entries = new ArrayList<>();
        if (rawList == null) {
            return entries;
        }
        for (Map<?, ?> map : rawList) {
            if (map == null) {
                continue;
            }
            DisplayType type = DisplayType.parse(str(map.get("type"), "CHAT"));
            List<String> lines = parseStringList(map.get("lines"));
            String message = str(map.get("message"), "");
            if (type == DisplayType.CHAT && lines.isEmpty() && !message.isEmpty()) {
                lines = List.of(message);
            }
            String title = str(map.get("title"), "");
            String subtitle = str(map.get("subtitle"), "");
            int fadeIn = Math.max(0, intVal(map.get("fade-in"), 10));
            int stay = Math.max(1, intVal(map.get("stay"), 50));
            int fadeOut = Math.max(0, intVal(map.get("fade-out"), 10));
            BossBar.Color color = parseBossColor(str(map.get("color"), "YELLOW"));
            BossBar.Overlay overlay = parseBossOverlay(str(map.get("overlay"), "PROGRESS"));
            int duration = Math.max(1, intVal(map.get("duration-seconds"), 8));
            String sound = str(map.get("sound"), "");
            float volume = (float) Math.max(0.0, doubleVal(map.get("sound-volume"), 1.0));
            float pitch = (float) Math.max(0.1, doubleVal(map.get("sound-pitch"), 1.0));
            String perm = str(map.get("permission"), "");

            entries.add(new AnnouncementEntry(
                    type, List.copyOf(lines), message, title, subtitle,
                    fadeIn, stay, fadeOut, color, overlay, duration,
                    sound, volume, pitch, perm
            ));
        }
        return entries;
    }

    private static WelcomeProfile parseWelcomeProfile(@Nullable ConfigurationSection sec) {
        if (sec == null) {
            return new WelcomeProfile(List.of(), "", "", 10, 40, 10, "", 1.0f, 1.0f, "");
        }
        return new WelcomeProfile(
                List.copyOf(sec.getStringList("lines")),
                nonNull(sec.getString("title"), ""),
                nonNull(sec.getString("subtitle"), ""),
                Math.max(0, sec.getInt("fade-in", 10)),
                Math.max(1, sec.getInt("stay", 40)),
                Math.max(0, sec.getInt("fade-out", 10)),
                nonNull(sec.getString("sound"), ""),
                (float) Math.max(0.0, sec.getDouble("sound-volume", 0.8)),
                (float) Math.max(0.1, sec.getDouble("sound-pitch", 1.0)),
                nonNull(sec.getString("broadcast"), "")
        );
    }

    private static List<String> parseStringList(@Nullable Object raw) {
        if (!(raw instanceof List<?> list)) {
            return List.of();
        }
        List<String> out = new ArrayList<>(list.size());
        for (Object item : list) {
            if (item != null) {
                out.add(String.valueOf(item));
            }
        }
        return out;
    }

    private static BossBar.Color parseBossColor(String raw) {
        try {
            return BossBar.Color.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return BossBar.Color.YELLOW;
        }
    }

    private static BossBar.Overlay parseBossOverlay(String raw) {
        try {
            return BossBar.Overlay.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return BossBar.Overlay.PROGRESS;
        }
    }

    private static String nonNull(@Nullable String val, @NotNull String fallback) {
        return val != null ? val : fallback;
    }

    private static String str(@Nullable Object raw, @NotNull String fallback) {
        return raw == null ? fallback : String.valueOf(raw);
    }

    private static int intVal(@Nullable Object raw, int fallback) {
        if (raw instanceof Number n) {
            return n.intValue();
        }
        if (raw != null) {
            try {
                return Integer.parseInt(String.valueOf(raw).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }

    private static double doubleVal(@Nullable Object raw, double fallback) {
        if (raw instanceof Number n) {
            return n.doubleValue();
        }
        if (raw != null) {
            try {
                return Double.parseDouble(String.valueOf(raw).trim());
            } catch (NumberFormatException ignored) {
            }
        }
        return fallback;
    }
}
