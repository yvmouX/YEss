package cn.yvmou.yess.core;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.jetbrains.annotations.NotNull;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;

/**
 * YEss 核心配置的不可变快照，由 {@code config.yml} 解析生成。
 */
public record CoreConfig(
        int configVersion,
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

    public record TeleportSettings(
            int defaultWarmupSeconds,
            boolean cancelOnMove,
            boolean cancelOnDamage,
            boolean safeLocationCheck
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
        TeleportSettings tpSettings = new TeleportSettings(
                tp == null ? 0 : Math.max(0, tp.getInt("default-warmup-seconds", 0)),
                tp == null || tp.getBoolean("cancel-on-move", true),
                tp == null || tp.getBoolean("cancel-on-damage", true),
                tp == null || tp.getBoolean("safe-location-check", true)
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
