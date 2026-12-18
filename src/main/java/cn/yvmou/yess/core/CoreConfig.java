package cn.yvmou.yess.core;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * YEss 核心配置的不可变快照，由 {@code config.yml} 解析生成。
 */
public record CoreConfig(
        int configVersion,
        boolean debug,
        @NotNull String serverId,
        @NotNull String language,
        boolean useClientLocale,
        @NotNull CrossServerSettings crossServer,
        int playtimeFlushIntervalSeconds,
        @NotNull TeleportSettings teleport,
        @NotNull Map<String, Boolean> modules
) {

    public record CrossServerSettings(
            boolean enabled,
            @NotNull String transport,
            @NotNull String redisHost,
            int redisPort,
            @NotNull String redisPassword,
            int redisDatabase,
            @NotNull String redisChannelPrefix,
            long mysqlPollIntervalMs,
            int mysqlRetentionSeconds,
            @NotNull String pluginMessageSubChannel,
            int heartbeatIntervalSeconds,
            int playerTimeoutSeconds,
            int teleportTicketTtlSeconds
    ) {
        @NotNull
        public String normalizedTransport() {
            if (!enabled) {
                return "none";
            }
            return transport.trim().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * 传送预热每秒倒计时的视觉展示模式。
     */
    public enum WarmupDisplayMode {
        ACTION_BAR,
        TITLE,
        SUBTITLE,
        CHAT,
        NONE;

        @NotNull
        public static WarmupDisplayMode parse(@Nullable String raw) {
            if (raw == null || raw.isBlank()) {
                return ACTION_BAR;
            }
            String normalized = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
            if ("ACTIONBAR".equals(normalized)) {
                return ACTION_BAR;
            }
            try {
                return WarmupDisplayMode.valueOf(normalized);
            } catch (IllegalArgumentException ignored) {
                return ACTION_BAR;
            }
        }
    }

    /**
     * 单条音效配置（支持点分资源键、旧式枚举名与留空静音）。
     */
    public record SoundSpec(
            @NotNull String sound,
            float volume,
            float pitch
    ) {
        public static final SoundSpec SILENT = new SoundSpec("", 0.0f, 1.0f);

        public boolean isPlayable() {
            return !sound.isBlank() && volume > 0.0f;
        }

        @NotNull
        public static SoundSpec fromConfig(
                @Nullable ConfigurationSection parent,
                @NotNull String key,
                @NotNull String defaultSound,
                float defaultVolume,
                float defaultPitch
        ) {
            if (parent == null || !parent.contains(key)) {
                return new SoundSpec(defaultSound, defaultVolume, defaultPitch);
            }
            if (parent.isString(key)) {
                String raw = parent.getString(key, "");
                return new SoundSpec(raw == null ? "" : raw.trim(), defaultVolume, defaultPitch);
            }
            ConfigurationSection sec = parent.getConfigurationSection(key);
            if (sec == null) {
                return new SoundSpec(defaultSound, defaultVolume, defaultPitch);
            }
            if (sec.contains("enabled") && !sec.getBoolean("enabled", true)) {
                return SILENT;
            }
            String rawSound;
            if (sec.contains("sound")) {
                rawSound = sec.getString("sound", "");
            } else if (sec.contains("name")) {
                rawSound = sec.getString("name", "");
            } else {
                rawSound = defaultSound;
            }
            float vol = (float) Math.max(0.0, sec.getDouble("volume", defaultVolume));
            float pitch = (float) Math.max(0.1, Math.min(2.0, sec.getDouble("pitch", defaultPitch)));
            return new SoundSpec(rawSound == null ? "" : rawSound.trim(), vol, pitch);
        }
    }

    /**
     * 核心传送管线与 TPA 互传请求共享音效组。
     */
    public record TeleportSounds(
            boolean enabled,
            @NotNull SoundSpec warmupTick,
            @NotNull SoundSpec complete,
            @NotNull SoundSpec cancelled,
            @NotNull SoundSpec tpaRequest
    ) {
        public static final TeleportSounds DEFAULTS = new TeleportSounds(
                true,
                new SoundSpec("block.note_block.banjo", 0.7f, 1.0f),
                new SoundSpec("entity.enderman.teleport", 0.8f, 1.0f),
                new SoundSpec("entity.item.break", 0.8f, 0.9f),
                new SoundSpec("entity.experience_orb.pickup", 0.8f, 1.2f)
        );

        @NotNull
        public static TeleportSounds fromSection(@Nullable ConfigurationSection soundsSec) {
            if (soundsSec == null) {
                return DEFAULTS;
            }
            boolean enabled = soundsSec.getBoolean("enabled", true);
            SoundSpec warmupTick = SoundSpec.fromConfig(soundsSec, "warmup-tick",
                    DEFAULTS.warmupTick.sound(), DEFAULTS.warmupTick.volume(), DEFAULTS.warmupTick.pitch());
            SoundSpec complete = SoundSpec.fromConfig(soundsSec, "complete",
                    DEFAULTS.complete.sound(), DEFAULTS.complete.volume(), DEFAULTS.complete.pitch());
            SoundSpec cancelled = SoundSpec.fromConfig(soundsSec, "cancelled",
                    DEFAULTS.cancelled.sound(), DEFAULTS.cancelled.volume(), DEFAULTS.cancelled.pitch());
            SoundSpec tpaRequest = SoundSpec.fromConfig(soundsSec, "tpa-request",
                    DEFAULTS.tpaRequest.sound(), DEFAULTS.tpaRequest.volume(), DEFAULTS.tpaRequest.pitch());
            return new TeleportSounds(enabled, warmupTick, complete, cancelled, tpaRequest);
        }
    }

    public record TeleportSettings(
            int defaultWarmupSeconds,
            boolean cancelOnMove,
            boolean cancelOnDamage,
            boolean safeLocationCheck,
            @NotNull WarmupDisplayMode warmupDisplay,
            @NotNull TeleportSounds sounds
    ) {
    }

    public boolean isModuleEnabled(@NotNull String moduleId) {
        return modules.getOrDefault(moduleId, false);
    }

    @NotNull
    public static CoreConfig from(@NotNull FileConfiguration cfg) {
        int version = cfg.getInt("config-version", 2);
        String serverId = cfg.getString("server-id", "survival-1");
        if (serverId == null || serverId.isBlank()) {
            serverId = "survival-1";
        }

        // 支持 language: "zh_CN" 简写与 language.default 结构化写法
        String lang = "zh_CN";
        boolean useClientLocale = false;
        if (cfg.isConfigurationSection("language")) {
            ConfigurationSection langSec = cfg.getConfigurationSection("language");
            if (langSec != null) {
                lang = langSec.getString("default", "zh_CN");
                useClientLocale = langSec.getBoolean("use-client-locale", false);
            }
        } else if (cfg.isString("language")) {
            lang = cfg.getString("language", "zh_CN");
        }
        if (lang == null || lang.isBlank()) {
            lang = "zh_CN";
        }

        ConfigurationSection cs = cfg.getConfigurationSection("cross-server");
        boolean csEnabled = cs != null && cs.getBoolean("enabled", false);
        String transport = cs == null ? "none" : cs.getString("transport", "none");
        if (transport == null || transport.isBlank()) {
            transport = "none";
        }
        ConfigurationSection redis = cs == null ? null : cs.getConfigurationSection("redis");
        String redisHost = redis == null ? "127.0.0.1" : redis.getString("host", "127.0.0.1");
        int redisPort = redis == null ? 6379 : redis.getInt("port", 6379);
        String redisPassword = redis == null ? "" : redis.getString("password", "");
        int redisDb = redis == null ? 0 : Math.max(0, redis.getInt("database", 0));
        String redisPrefix = redis == null ? "yess" : redis.getString("channel-prefix", "yess");

        ConfigurationSection mp = cs == null ? null : cs.getConfigurationSection("mysql-poll");
        long pollIntervalMs = mp == null ? 1000L : Math.max(200L, mp.getLong("poll-interval-ms", 1000L));
        int retentionSec = mp == null ? 60 : Math.max(10, mp.getInt("retention-seconds", 60));

        ConfigurationSection pm = cs == null ? null : cs.getConfigurationSection("plugin-message");
        String pmSubChannel = pm == null ? "YEssSync" : pm.getString("sub-channel", "YEssSync");

        int heartbeatSec = cs == null ? 10 : Math.max(3, cs.getInt("heartbeat-interval-seconds", 10));
        int timeoutSec = cs == null ? 30 : Math.max(heartbeatSec * 2, cs.getInt("player-timeout-seconds", 30));
        int ticketTtlSec = cs == null ? 30 : Math.max(5, cs.getInt("teleport-ticket-ttl-seconds", 30));

        CrossServerSettings csSettings = new CrossServerSettings(
                csEnabled,
                transport,
                redisHost == null ? "127.0.0.1" : redisHost,
                redisPort,
                redisPassword == null ? "" : redisPassword,
                redisDb,
                redisPrefix == null || redisPrefix.isBlank() ? "yess" : redisPrefix,
                pollIntervalMs,
                retentionSec,
                pmSubChannel == null || pmSubChannel.isBlank() ? "YEssSync" : pmSubChannel,
                heartbeatSec,
                timeoutSec,
                ticketTtlSec
        );

        int playtimeFlush = Math.max(10, cfg.getInt("profile.playtime-flush-interval-seconds", 60));

        ConfigurationSection tp = cfg.getConfigurationSection("teleport");
        WarmupDisplayMode warmupDisplay = tp == null
                ? WarmupDisplayMode.ACTION_BAR
                : WarmupDisplayMode.parse(tp.getString("warmup-display", "ACTION_BAR"));
        TeleportSounds tpSounds = TeleportSounds.fromSection(tp == null ? null : tp.getConfigurationSection("sounds"));
        TeleportSettings tpSettings = new TeleportSettings(
                tp == null ? 0 : Math.max(0, tp.getInt("default-warmup-seconds", 0)),
                tp == null || tp.getBoolean("cancel-on-move", true),
                tp == null || tp.getBoolean("cancel-on-damage", true),
                tp == null || tp.getBoolean("safe-location-check", true),
                warmupDisplay,
                tpSounds
        );

        Map<String, Boolean> moduleMap = new LinkedHashMap<>();
        for (String id : ModuleIds.ALL) {
            moduleMap.put(id, false);
        }
        ConfigurationSection modSec = cfg.getConfigurationSection("modules");
        if (modSec != null) {
            for (String key : modSec.getKeys(false)) {
                moduleMap.put(key, modSec.getBoolean(key, false));
            }
        }

        return new CoreConfig(
                version,
                cfg.getBoolean("debug", false),
                serverId,
                lang,
                useClientLocale,
                csSettings,
                playtimeFlush,
                tpSettings,
                Collections.unmodifiableMap(moduleMap)
        );
    }
}
