package cn.yvmou.yess.module.world;

import org.bukkit.GameMode;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.logging.Logger;
import java.util.regex.Pattern;

/**
 * {@code world} 模块不可变配置快照（由 {@code modules/world.yml} 解析生成）。
 */
public final class WorldConfig {

    private static final Pattern MULTI_WHITESPACE = Pattern.compile("\\s+");

    public record TeleportSettings(
            @Nullable Integer warmupSeconds,
            @Nullable Integer cooldownSeconds,
            @Nullable Boolean cancelOnMove,
            @Nullable Boolean cancelOnDamage,
            @Nullable Boolean safeLocation
    ) {
        public static final TeleportSettings EMPTY = new TeleportSettings(null, null, null, null, null);

        @NotNull
        public TeleportSettings mergeOver(@NotNull TeleportSettings base) {
            return new TeleportSettings(
                    warmupSeconds != null ? warmupSeconds : base.warmupSeconds,
                    cooldownSeconds != null ? cooldownSeconds : base.cooldownSeconds,
                    cancelOnMove != null ? cancelOnMove : base.cancelOnMove,
                    cancelOnDamage != null ? cancelOnDamage : base.cancelOnDamage,
                    safeLocation != null ? safeLocation : base.safeLocation
            );
        }

        @NotNull
        public static TeleportSettings fromSection(@Nullable ConfigurationSection sec) {
            return fromSection(sec, false);
        }

        @NotNull
        public static TeleportSettings fromSection(@Nullable ConfigurationSection sec, boolean explicitOnly) {
            if (sec == null) {
                return EMPTY;
            }
            Integer warmup = hasKey(sec, "warmup-seconds", explicitOnly) ? Math.max(0, sec.getInt("warmup-seconds")) : null;
            Integer cooldown = hasKey(sec, "cooldown-seconds", explicitOnly) ? Math.max(0, sec.getInt("cooldown-seconds")) : null;
            Boolean cancelMove = hasKey(sec, "cancel-on-move", explicitOnly) ? sec.getBoolean("cancel-on-move") : null;
            Boolean cancelDamage = hasKey(sec, "cancel-on-damage", explicitOnly) ? sec.getBoolean("cancel-on-damage") : null;
            Boolean safe = hasKey(sec, "safe-location", explicitOnly) ? sec.getBoolean("safe-location") : null;
            return new TeleportSettings(warmup, cooldown, cancelMove, cancelDamage, safe);
        }
    }

    public record WorldDefaults(
            boolean rememberLastLocation,
            boolean clearLastLocationOnDeath,
            boolean requirePermission,
            @Nullable GameMode forcedGameMode,
            @Nullable Boolean allowFly,
            @Nullable Boolean allowElytra,
            @Nullable Boolean pvp,
            boolean disableHunger,
            boolean disableDamage,
            @NotNull List<String> blockedCommands,
            @NotNull List<String> onEnter,
            @NotNull List<String> onFirstEnter,
            @NotNull List<String> onEnterWithoutLastpos,
            @NotNull List<String> onLeave,
            @NotNull TeleportSettings teleport
    ) {
        public static final WorldDefaults EMPTY = new WorldDefaults(
                true, true, false, null, null, null, null, false, false,
                List.of(), List.of(), List.of(), List.of(), List.of(), TeleportSettings.EMPTY
        );
    }

    public record WorldProfile(
            @NotNull String configKey,
            @Nullable String server,
            @NotNull String world,
            @Nullable String alias,
            @NotNull List<String> aliases,
            @Nullable String displayName,
            @NotNull String description,
            @Nullable String iconName,
            boolean hidden,
            boolean enabled,
            @Nullable Boolean rememberLastLocation,
            @Nullable Boolean clearLastLocationOnDeath,
            @Nullable Boolean requirePermission,
            boolean forcedGameModeSet,
            @Nullable GameMode forcedGameMode,
            @Nullable Boolean allowFly,
            @Nullable Boolean allowElytra,
            @Nullable Boolean pvp,
            @Nullable Boolean disableHunger,
            @Nullable Boolean disableDamage,
            @Nullable List<String> blockedCommands,
            @Nullable List<String> onEnter,
            @Nullable List<String> onFirstEnter,
            @Nullable List<String> onEnterWithoutLastpos,
            @Nullable List<String> onLeave,
            @Nullable TeleportSettings teleport
    ) {
        public boolean isLocal(@NotNull String localServerId) {
            return server == null || server.isBlank() || server.equalsIgnoreCase(localServerId);
        }

        @NotNull
        public String effectiveServer(@NotNull String localServerId) {
            return (server == null || server.isBlank()) ? localServerId : server;
        }
    }

    public record EffectiveWorldRules(
            @NotNull String worldName,
            @Nullable String alias,
            @NotNull String displayName,
            @NotNull String description,
            @Nullable String iconName,
            boolean hidden,
            boolean enabled,
            boolean rememberLastLocation,
            boolean clearLastLocationOnDeath,
            boolean requirePermission,
            @Nullable GameMode forcedGameMode,
            @Nullable Boolean allowFly,
            @Nullable Boolean allowElytra,
            @Nullable Boolean pvp,
            boolean disableHunger,
            boolean disableDamage,
            @NotNull List<String> blockedCommands,
            @NotNull List<String> onEnter,
            @NotNull List<String> onFirstEnter,
            @NotNull List<String> onEnterWithoutLastpos,
            @NotNull List<String> onLeave,
            @NotNull TeleportSettings teleport
    ) {
        /**
         * 判断原始命令文本（如 {@code "/essentials:sethome base"}）是否命中本世界禁用命令列表。
         */
        public boolean isCommandBlocked(@Nullable String rawCommandMessage) {
            if (blockedCommands.isEmpty() || rawCommandMessage == null || rawCommandMessage.isBlank()) {
                return false;
            }
            String trimmed = rawCommandMessage.trim();
            if (trimmed.startsWith("/")) {
                trimmed = trimmed.substring(1).trim();
            }
            if (trimmed.isEmpty()) {
                return false;
            }
            // 折叠连续空白（空格/制表符），彻底杜绝 "/warp  shop" 绕过多词禁用命令
            String lowerFull = MULTI_WHITESPACE.matcher(trimmed).replaceAll(" ").toLowerCase(Locale.ROOT);
            int spaceIdx = lowerFull.indexOf(' ');
            String firstToken = spaceIdx >= 0 ? lowerFull.substring(0, spaceIdx) : lowerFull;
            String rest = spaceIdx >= 0 ? lowerFull.substring(spaceIdx) : "";
            int colonIdx = firstToken.indexOf(':');
            String bareLabel = colonIdx >= 0 ? firstToken.substring(colonIdx + 1) : firstToken;
            String bareFull = bareLabel + rest;

            for (String blocked : blockedCommands) {
                if (blocked.isEmpty()) {
                    continue;
                }
                if (blocked.indexOf(' ') >= 0) {
                    if (lowerFull.equals(blocked) || lowerFull.startsWith(blocked + " ")
                            || bareFull.equals(blocked) || bareFull.startsWith(blocked + " ")) {
                        return true;
                    }
                } else {
                    if (firstToken.equals(blocked) || bareLabel.equals(blocked)) {
                        return true;
                    }
                }
            }
            return false;
        }
    }

    public record GuiSettings(
            @NotNull String title,
            int rows,
            @NotNull String fillerMaterial,
            @NotNull String prevPageMaterial,
            @NotNull String nextPageMaterial,
            @NotNull String closeMaterial,
            boolean openOnWorldsCommand
    ) {
        public static final GuiSettings DEFAULTS = new GuiSettings(
                "<dark_gray>✦ <gradient:#38BDF8:#818CF8><bold>跨服世界导航</bold></gradient> <gray>({0}/{1})",
                4,
                "GRAY_STAINED_GLASS_PANE",
                "ARROW",
                "ARROW",
                "BARRIER",
                false
        );
    }

    public record PapiSettings(
            @NotNull String hasLastPosTrue,
            @NotNull String hasLastPosFalse
    ) {
        public static final PapiSettings DEFAULTS = new PapiSettings("true", "false");
    }

    private final WorldDefaults defaults;
    private final List<WorldProfile> profiles;
    private final Map<String, WorldProfile> localProfilesByWorldLower;
    private final Map<String, WorldProfile> profilesByAliasLower;
    private final Map<String, WorldProfile> remoteProfilesByKeyLower;
    private final Set<String> lastLocationBlacklistLower;
    private final boolean allowFlyBypassCreative;
    private final boolean allowElytraBypassCreative;
    private final boolean syncVanillaWorldSpawn;
    private final boolean crossServerCatalogEnabled;
    private final int catalogSyncIntervalSeconds;
    private final int catalogTimeoutSeconds;
    private final int crossServerResolveTimeoutMs;
    private final boolean triggerEnterOnJoin;
    private final boolean triggerLeaveOnQuit;
    private final boolean protectPetsInNoPvp;
    private final int notifyCooldownSeconds;
    private final GuiSettings gui;
    private final PapiSettings papi;

    private WorldConfig(
            WorldDefaults defaults,
            List<WorldProfile> profiles,
            Map<String, WorldProfile> localProfilesByWorldLower,
            Map<String, WorldProfile> profilesByAliasLower,
            Map<String, WorldProfile> remoteProfilesByKeyLower,
            Set<String> lastLocationBlacklistLower,
            boolean allowFlyBypassCreative,
            boolean allowElytraBypassCreative,
            boolean syncVanillaWorldSpawn,
            boolean crossServerCatalogEnabled,
            int catalogSyncIntervalSeconds,
            int catalogTimeoutSeconds,
            int crossServerResolveTimeoutMs,
            boolean triggerEnterOnJoin,
            boolean triggerLeaveOnQuit,
            boolean protectPetsInNoPvp,
            int notifyCooldownSeconds,
            GuiSettings gui,
            PapiSettings papi
    ) {
        this.defaults = defaults;
        this.profiles = profiles;
        this.localProfilesByWorldLower = localProfilesByWorldLower;
        this.profilesByAliasLower = profilesByAliasLower;
        this.remoteProfilesByKeyLower = remoteProfilesByKeyLower;
        this.lastLocationBlacklistLower = lastLocationBlacklistLower;
        this.allowFlyBypassCreative = allowFlyBypassCreative;
        this.allowElytraBypassCreative = allowElytraBypassCreative;
        this.syncVanillaWorldSpawn = syncVanillaWorldSpawn;
        this.crossServerCatalogEnabled = crossServerCatalogEnabled;
        this.catalogSyncIntervalSeconds = catalogSyncIntervalSeconds;
        this.catalogTimeoutSeconds = catalogTimeoutSeconds;
        this.crossServerResolveTimeoutMs = crossServerResolveTimeoutMs;
        this.triggerEnterOnJoin = triggerEnterOnJoin;
        this.triggerLeaveOnQuit = triggerLeaveOnQuit;
        this.protectPetsInNoPvp = protectPetsInNoPvp;
        this.notifyCooldownSeconds = notifyCooldownSeconds;
        this.gui = gui;
        this.papi = papi;
    }

    @NotNull
    public static WorldConfig empty() {
        return new WorldConfig(
                WorldDefaults.EMPTY,
                List.of(),
                Map.of(),
                Map.of(),
                Map.of(),
                Set.of(),
                true,
                true,
                false,
                true,
                30,
                90,
                3000,
                true,
                false,
                true,
                2,
                GuiSettings.DEFAULTS,
                PapiSettings.DEFAULTS
        );
    }

    @NotNull
    public static WorldConfig load(@NotNull FileConfiguration cfg, @NotNull String localServerId, @Nullable Logger logger) {
        ConfigurationSection defSec = cfg.getConfigurationSection("defaults");
        WorldDefaults defaults = parseDefaults(defSec, logger);

        Set<String> blacklist = new LinkedHashSet<>();
        for (String w : cfg.getStringList("last-location-blacklist")) {
            if (w != null && !w.isBlank()) {
                blacklist.add(w.trim().toLowerCase(Locale.ROOT));
            }
        }

        List<WorldProfile> profiles = new ArrayList<>();
        Map<String, WorldProfile> localByWorld = new LinkedHashMap<>();
        Map<String, WorldProfile> byAlias = new LinkedHashMap<>();
        Map<String, WorldProfile> remoteByKey = new LinkedHashMap<>();

        ConfigurationSection worldsSec = cfg.getConfigurationSection("worlds");
        if (worldsSec != null) {
            for (String key : worldsSec.getKeys(false)) {
                if (!worldsSec.isSet(key)) {
                    continue;
                }
                ConfigurationSection item = worldsSec.getConfigurationSection(key);
                if (item == null) {
                    continue;
                }
                WorldProfile profile = parseProfile(key, item, logger);
                profiles.add(profile);
                if (!profile.enabled()) {
                    continue;
                }
                if (profile.isLocal(localServerId)) {
                    localByWorld.put(profile.world().toLowerCase(Locale.ROOT), profile);
                } else {
                    String rk = WorldCatalog.compositeKey(profile.effectiveServer(localServerId), profile.world());
                    remoteByKey.put(rk, profile);
                }
                for (String alias : profile.aliases()) {
                    byAlias.putIfAbsent(alias.toLowerCase(Locale.ROOT), profile);
                }
            }
        }

        boolean allowFlyBypassCreative = cfg.getBoolean("rules.allow-fly-bypass-creative", true);
        boolean allowElytraBypassCreative = cfg.getBoolean("rules.allow-elytra-bypass-creative", true);
        boolean syncVanillaWorldSpawn = cfg.getBoolean("sync-vanilla-world-spawn", false);
        boolean catalogEnabled = cfg.getBoolean("cross-server.catalog-sync-enabled", true);
        int syncInterval = Math.max(5, cfg.getInt("cross-server.catalog-sync-interval-seconds", 30));
        int catalogTimeout = Math.max(syncInterval * 2, cfg.getInt("cross-server.catalog-timeout-seconds", 90));
        int resolveTimeoutMs = Math.max(500, cfg.getInt("cross-server.resolve-timeout-ms", 3000));
        boolean triggerEnterOnJoin = cfg.getBoolean("rules.trigger-enter-on-join", true);
        boolean triggerLeaveOnQuit = cfg.getBoolean("rules.trigger-leave-on-quit", false);
        boolean protectPetsInNoPvp = cfg.getBoolean("rules.protect-pets-in-no-pvp", true);
        int notifyCooldown = Math.max(0, cfg.getInt("rules.notify-cooldown-seconds", 2));

        ConfigurationSection guiSec = cfg.getConfigurationSection("gui");
        GuiSettings gui = new GuiSettings(
                guiSec == null ? GuiSettings.DEFAULTS.title()
                        : nonBlankOr(guiSec.getString("title"), GuiSettings.DEFAULTS.title()),
                guiSec == null ? GuiSettings.DEFAULTS.rows()
                        : Math.max(1, Math.min(6, guiSec.getInt("rows", GuiSettings.DEFAULTS.rows()))),
                guiSec == null ? GuiSettings.DEFAULTS.fillerMaterial()
                        : nonBlankOr(guiSec.getString("filler-material"), GuiSettings.DEFAULTS.fillerMaterial()),
                guiSec == null ? GuiSettings.DEFAULTS.prevPageMaterial()
                        : nonBlankOr(guiSec.getString("prev-page-material"), GuiSettings.DEFAULTS.prevPageMaterial()),
                guiSec == null ? GuiSettings.DEFAULTS.nextPageMaterial()
                        : nonBlankOr(guiSec.getString("next-page-material"), GuiSettings.DEFAULTS.nextPageMaterial()),
                guiSec == null ? GuiSettings.DEFAULTS.closeMaterial()
                        : nonBlankOr(guiSec.getString("close-material"), GuiSettings.DEFAULTS.closeMaterial()),
                guiSec != null && guiSec.getBoolean("open-on-worlds-command", false)
        );

        ConfigurationSection papiSec = cfg.getConfigurationSection("papi");
        PapiSettings papi = new PapiSettings(
                papiSec == null ? "true" : nonNullOr(papiSec.getString("has-lastpos-true"), "true"),
                papiSec == null ? "false" : nonNullOr(papiSec.getString("has-lastpos-false"), "false")
        );

        return new WorldConfig(
                defaults,
                Collections.unmodifiableList(profiles),
                Collections.unmodifiableMap(localByWorld),
                Collections.unmodifiableMap(byAlias),
                Collections.unmodifiableMap(remoteByKey),
                Collections.unmodifiableSet(blacklist),
                allowFlyBypassCreative,
                allowElytraBypassCreative,
                syncVanillaWorldSpawn,
                catalogEnabled,
                syncInterval,
                catalogTimeout,
                resolveTimeoutMs,
                triggerEnterOnJoin,
                triggerLeaveOnQuit,
                protectPetsInNoPvp,
                notifyCooldown,
                gui,
                papi
        );
    }

    @NotNull
    public WorldDefaults defaults() {
        return defaults;
    }

    @NotNull
    public List<WorldProfile> allProfiles() {
        return profiles;
    }

    @NotNull
    public Map<String, WorldProfile> remoteProfilesByKey() {
        return remoteProfilesByKeyLower;
    }

    public boolean isLastLocationBlacklisted(@NotNull String worldName) {
        return lastLocationBlacklistLower.contains(worldName.toLowerCase(Locale.ROOT));
    }

    @Nullable
    public WorldProfile findLocalProfileByWorld(@NotNull String worldName) {
        return localProfilesByWorldLower.get(worldName.toLowerCase(Locale.ROOT));
    }

    @Nullable
    public WorldProfile findProfileByAlias(@NotNull String alias) {
        return profilesByAliasLower.get(alias.trim().toLowerCase(Locale.ROOT));
    }

    @Nullable
    public WorldProfile findRemoteProfile(@NotNull String server, @NotNull String worldOrAlias) {
        WorldProfile direct = remoteProfilesByKeyLower.get(WorldCatalog.compositeKey(server, worldOrAlias));
        if (direct != null) {
            return direct;
        }
        String lower = worldOrAlias.trim().toLowerCase(Locale.ROOT);
        for (WorldProfile p : remoteProfilesByKeyLower.values()) {
            if (p.server() != null && p.server().equalsIgnoreCase(server)) {
                for (String a : p.aliases()) {
                    if (a.equalsIgnoreCase(lower)) {
                        return p;
                    }
                }
            }
        }
        return null;
    }

    /**
     * 解析某个本地世界的最终生效规则（合并 {@code defaults} + {@code worlds.<worldName>} + 全局黑名单）。
     */
    @NotNull
    public EffectiveWorldRules rulesForWorld(@NotNull String worldName) {
        WorldProfile profile = findLocalProfileByWorld(worldName);
        boolean blacklisted = isLastLocationBlacklisted(worldName);
        if (profile == null) {
            return new EffectiveWorldRules(
                    worldName,
                    null,
                    worldName,
                    "",
                    null,
                    false,
                    true,
                    !blacklisted && defaults.rememberLastLocation(),
                    defaults.clearLastLocationOnDeath(),
                    defaults.requirePermission(),
                    defaults.forcedGameMode(),
                    defaults.allowFly(),
                    defaults.allowElytra(),
                    defaults.pvp(),
                    defaults.disableHunger(),
                    defaults.disableDamage(),
                    defaults.blockedCommands(),
                    defaults.onEnter(),
                    defaults.onFirstEnter(),
                    defaults.onEnterWithoutLastpos(),
                    defaults.onLeave(),
                    defaults.teleport()
            );
        }

        boolean remember = !blacklisted && (profile.rememberLastLocation() != null
                ? profile.rememberLastLocation()
                : defaults.rememberLastLocation());
        boolean clearLastOnDeath = profile.clearLastLocationOnDeath() != null
                ? profile.clearLastLocationOnDeath()
                : defaults.clearLastLocationOnDeath();
        boolean requirePerm = profile.requirePermission() != null
                ? profile.requirePermission()
                : defaults.requirePermission();
        GameMode gm = profile.forcedGameModeSet() ? profile.forcedGameMode() : defaults.forcedGameMode();
        Boolean allowFly = profile.allowFly() != null ? profile.allowFly() : defaults.allowFly();
        Boolean allowElytra = profile.allowElytra() != null ? profile.allowElytra() : defaults.allowElytra();
        Boolean pvp = profile.pvp() != null ? profile.pvp() : defaults.pvp();
        boolean disableHunger = profile.disableHunger() != null ? profile.disableHunger() : defaults.disableHunger();
        boolean disableDamage = profile.disableDamage() != null ? profile.disableDamage() : defaults.disableDamage();
        List<String> blockedCmds = profile.blockedCommands() != null ? profile.blockedCommands() : defaults.blockedCommands();
        List<String> onEnter = profile.onEnter() != null ? profile.onEnter() : defaults.onEnter();
        List<String> onFirstEnter = profile.onFirstEnter() != null ? profile.onFirstEnter() : defaults.onFirstEnter();
        List<String> onEnterWithoutLastpos = profile.onEnterWithoutLastpos() != null
                ? profile.onEnterWithoutLastpos()
                : defaults.onEnterWithoutLastpos();
        List<String> onLeave = profile.onLeave() != null ? profile.onLeave() : defaults.onLeave();
        TeleportSettings tp = profile.teleport() != null
                ? profile.teleport().mergeOver(defaults.teleport())
                : defaults.teleport();

        String displayName = (profile.displayName() != null && !profile.displayName().isBlank())
                ? profile.displayName()
                : (profile.alias() != null && !profile.alias().isBlank() ? profile.alias() : worldName);

        return new EffectiveWorldRules(
                worldName,
                profile.alias(),
                displayName,
                profile.description(),
                profile.iconName(),
                profile.hidden(),
                profile.enabled(),
                remember,
                clearLastOnDeath,
                requirePerm,
                gm,
                allowFly,
                allowElytra,
                pvp,
                disableHunger,
                disableDamage,
                blockedCmds,
                onEnter,
                onFirstEnter,
                onEnterWithoutLastpos,
                onLeave,
                tp
        );
    }

    /**
     * 解析远端或本地世界配置对应的传送参数（用于远端目标也能覆盖预热/冷却/安全检查）。
     */
    @NotNull
    public TeleportSettings teleportSettingsFor(@NotNull String server, @NotNull String world, @NotNull String localServerId) {
        if (server.equalsIgnoreCase(localServerId)) {
            return rulesForWorld(world).teleport();
        }
        WorldProfile remote = findRemoteProfile(server, world);
        if (remote != null && remote.teleport() != null) {
            return remote.teleport().mergeOver(defaults.teleport());
        }
        return defaults.teleport();
    }

    public boolean allowFlyBypassCreative() {
        return allowFlyBypassCreative;
    }

    public boolean allowElytraBypassCreative() {
        return allowElytraBypassCreative;
    }

    public boolean syncVanillaWorldSpawn() {
        return syncVanillaWorldSpawn;
    }

    public boolean crossServerCatalogEnabled() {
        return crossServerCatalogEnabled;
    }

    public int catalogSyncIntervalSeconds() {
        return catalogSyncIntervalSeconds;
    }

    public int catalogTimeoutSeconds() {
        return catalogTimeoutSeconds;
    }

    public int crossServerResolveTimeoutMs() {
        return crossServerResolveTimeoutMs;
    }

    public boolean triggerEnterOnJoin() {
        return triggerEnterOnJoin;
    }

    public boolean triggerLeaveOnQuit() {
        return triggerLeaveOnQuit;
    }

    public boolean protectPetsInNoPvp() {
        return protectPetsInNoPvp;
    }

    public int notifyCooldownSeconds() {
        return notifyCooldownSeconds;
    }

    @NotNull
    public GuiSettings gui() {
        return gui;
    }

    @NotNull
    public PapiSettings papi() {
        return papi;
    }

    @NotNull
    public static Material resolveIconMaterial(@Nullable String configuredIcon, @Nullable String environment) {
        if (configuredIcon != null && !configuredIcon.isBlank()) {
            Material matched = Material.matchMaterial(configuredIcon.trim());
            if (matched != null && !matched.isAir() && matched.isItem()) {
                return matched;
            }
        }
        if (environment != null) {
            switch (environment.toUpperCase(Locale.ROOT)) {
                case "NORMAL" -> {
                    return Material.GRASS_BLOCK;
                }
                case "NETHER" -> {
                    return Material.NETHERRACK;
                }
                case "THE_END" -> {
                    return Material.END_STONE;
                }
                default -> {
                }
            }
        }
        return Material.COMPASS;
    }

    @NotNull
    public static String environmentName(@Nullable World world) {
        if (world == null || world.getEnvironment() == null) {
            return "UNKNOWN";
        }
        return world.getEnvironment().name();
    }

    // ==================== 内部解析辅助 ====================

    private static WorldDefaults parseDefaults(@Nullable ConfigurationSection sec, @Nullable Logger logger) {
        if (sec == null) {
            return WorldDefaults.EMPTY;
        }
        boolean remember = sec.getBoolean("remember-last-location", true);
        boolean clearLastOnDeath = sec.getBoolean("clear-last-location-on-death", true);
        boolean requirePerm = sec.getBoolean("require-permission", false);
        GameMode forcedGm = parseGameMode(sec.getString("forced-gamemode"), "defaults", logger);
        Boolean allowFly = parseNullableBoolean(sec, "allow-fly", false);
        Boolean allowElytra = parseNullableBoolean(sec, "allow-elytra", false);
        Boolean pvp = parseNullableBoolean(sec, "pvp", false);
        boolean disableHunger = sec.getBoolean("disable-hunger", false);
        boolean disableDamage = sec.getBoolean("disable-damage", false);
        List<String> blockedCmds = normalizeBlockedCommands(sec.getStringList("blocked-commands"));
        List<String> onEnter = immutableStringList(sec.getStringList("on-enter"));
        List<String> onFirstEnter = immutableStringList(sec.getStringList("on-first-enter"));
        List<String> onEnterWithoutLastpos = immutableStringList(sec.getStringList("on-enter-without-lastpos"));
        List<String> onLeave = immutableStringList(sec.getStringList("on-leave"));
        TeleportSettings tp = TeleportSettings.fromSection(sec.getConfigurationSection("teleport"), false);
        return new WorldDefaults(
                remember, clearLastOnDeath, requirePerm, forcedGm, allowFly, allowElytra, pvp,
                disableHunger, disableDamage, blockedCmds,
                onEnter, onFirstEnter, onEnterWithoutLastpos, onLeave, tp
        );
    }

    private static WorldProfile parseProfile(@NotNull String key, @NotNull ConfigurationSection sec, @Nullable Logger logger) {
        // 单世界覆写统一使用 isSet(...) 检查，防止 EssModule#setDefaults 注入的 JAR 内置键遮蔽用户删除后的 defaults 继承
        String rawServer = sec.isSet("server") ? trimToNull(sec.getString("server")) : null;
        String worldName = sec.isSet("world") ? trimToNull(sec.getString("world")) : null;
        if (worldName == null) {
            worldName = key;
        }
        String primaryAlias = sec.isSet("alias") ? trimToNull(sec.getString("alias")) : null;
        Set<String> aliasSet = new LinkedHashSet<>();
        if (primaryAlias != null) {
            aliasSet.add(primaryAlias);
        }
        if (sec.isSet("aliases")) {
            for (String extra : sec.getStringList("aliases")) {
                String trimmed = trimToNull(extra);
                if (trimmed != null) {
                    aliasSet.add(trimmed);
                    if (primaryAlias == null) {
                        primaryAlias = trimmed;
                    }
                }
            }
        }
        // 若配置键名本身与目标 world 不同且属于别名映射（如 worlds.resource_hub: { server: "s2", world: "world" }），也将 key 作为便捷别名
        if (!key.equalsIgnoreCase(worldName)) {
            aliasSet.add(key);
            if (primaryAlias == null) {
                primaryAlias = key;
            }
        }

        String displayName = sec.isSet("display-name") ? trimToNull(sec.getString("display-name")) : null;
        String description = sec.isSet("description") ? nonNullOr(sec.getString("description"), "").trim() : "";
        String icon = sec.isSet("icon") ? trimToNull(sec.getString("icon")) : null;
        boolean hidden = sec.isSet("hidden") && sec.getBoolean("hidden", false);
        boolean enabled = !sec.isSet("enabled") || sec.getBoolean("enabled", true);

        Boolean remember = parseNullableBoolean(sec, "remember-last-location", true);
        Boolean clearLastOnDeath = parseNullableBoolean(sec, "clear-last-location-on-death", true);
        Boolean requirePerm = parseNullableBoolean(sec, "require-permission", true);
        boolean gmSet = sec.isSet("forced-gamemode");
        GameMode forcedGm = gmSet ? parseGameMode(sec.getString("forced-gamemode"), "worlds." + key, logger) : null;
        Boolean allowFly = parseNullableBoolean(sec, "allow-fly", true);
        Boolean allowElytra = parseNullableBoolean(sec, "allow-elytra", true);
        Boolean pvp = parseNullableBoolean(sec, "pvp", true);
        Boolean disableHunger = parseNullableBoolean(sec, "disable-hunger", true);
        Boolean disableDamage = parseNullableBoolean(sec, "disable-damage", true);

        List<String> blockedCmds = sec.isSet("blocked-commands")
                ? normalizeBlockedCommands(sec.getStringList("blocked-commands"))
                : null;
        List<String> onEnter = sec.isSet("on-enter") ? immutableStringList(sec.getStringList("on-enter")) : null;
        List<String> onFirstEnter = sec.isSet("on-first-enter") ? immutableStringList(sec.getStringList("on-first-enter")) : null;
        List<String> onEnterWithoutLastpos = sec.isSet("on-enter-without-lastpos")
                ? immutableStringList(sec.getStringList("on-enter-without-lastpos"))
                : null;
        List<String> onLeave = sec.isSet("on-leave") ? immutableStringList(sec.getStringList("on-leave")) : null;
        TeleportSettings tp = (sec.isSet("teleport") && sec.isConfigurationSection("teleport"))
                ? TeleportSettings.fromSection(sec.getConfigurationSection("teleport"), true)
                : null;

        return new WorldProfile(
                key,
                rawServer,
                worldName,
                primaryAlias,
                List.copyOf(aliasSet),
                displayName,
                description,
                icon,
                hidden,
                enabled,
                remember,
                clearLastOnDeath,
                requirePerm,
                gmSet,
                forcedGm,
                allowFly,
                allowElytra,
                pvp,
                disableHunger,
                disableDamage,
                blockedCmds,
                onEnter,
                onFirstEnter,
                onEnterWithoutLastpos,
                onLeave,
                tp
        );
    }

    private static boolean hasKey(@NotNull ConfigurationSection sec, @NotNull String path, boolean explicitOnly) {
        return explicitOnly ? sec.isSet(path) : sec.contains(path);
    }

    @Nullable
    private static Boolean parseNullableBoolean(@NotNull ConfigurationSection sec, @NotNull String path, boolean explicitOnly) {
        if (!hasKey(sec, path, explicitOnly)) {
            return null;
        }
        Object raw = sec.get(path);
        if (raw == null) {
            return null;
        }
        if (raw instanceof Boolean b) {
            return b;
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty() || text.equalsIgnoreCase("none") || text.equalsIgnoreCase("default") || text.equalsIgnoreCase("inherit")) {
            return null;
        }
        if (text.equalsIgnoreCase("true") || text.equalsIgnoreCase("yes") || text.equalsIgnoreCase("on")) {
            return Boolean.TRUE;
        }
        if (text.equalsIgnoreCase("false") || text.equalsIgnoreCase("no") || text.equalsIgnoreCase("off")) {
            return Boolean.FALSE;
        }
        return null;
    }

    @Nullable
    public static GameMode parseGameMode(@Nullable String raw, @NotNull String pathLabel, @Nullable Logger logger) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        if ("NONE".equals(normalized) || "DEFAULT".equals(normalized) || "OFF".equals(normalized)) {
            return null;
        }
        return switch (normalized) {
            case "0", "S", "SURVIVAL" -> GameMode.SURVIVAL;
            case "1", "C", "CREATIVE" -> GameMode.CREATIVE;
            case "2", "A", "ADVENTURE" -> GameMode.ADVENTURE;
            case "3", "SP", "SPECTATOR" -> GameMode.SPECTATOR;
            default -> {
                if (logger != null) {
                    logger.warning("[world] 忽略无效的 forced-gamemode（" + pathLabel + "）: " + raw);
                }
                yield null;
            }
        };
    }

    @NotNull
    private static List<String> normalizeBlockedCommands(@Nullable List<String> rawList) {
        if (rawList == null || rawList.isEmpty()) {
            return List.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (String item : rawList) {
            if (item == null) continue;
            String s = item.trim();
            if (s.startsWith("/")) {
                s = s.substring(1).trim();
            }
            if (!s.isEmpty()) {
                out.add(MULTI_WHITESPACE.matcher(s).replaceAll(" ").toLowerCase(Locale.ROOT));
            }
        }
        return List.copyOf(out);
    }

    @NotNull
    private static List<String> immutableStringList(@Nullable List<String> rawList) {
        if (rawList == null || rawList.isEmpty()) {
            return List.of();
        }
        List<String> out = new ArrayList<>(rawList.size());
        for (String item : rawList) {
            if (item != null && !item.isBlank()) {
                out.add(item);
            }
        }
        return List.copyOf(out);
    }

    @Nullable
    private static String trimToNull(@Nullable String raw) {
        if (raw == null) {
            return null;
        }
        String trimmed = raw.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    @NotNull
    private static String nonNullOr(@Nullable String raw, @NotNull String fallback) {
        return raw == null ? fallback : raw;
    }

    @NotNull
    private static String nonBlankOr(@Nullable String raw, @NotNull String fallback) {
        return (raw == null || raw.isBlank()) ? fallback : raw;
    }
}
