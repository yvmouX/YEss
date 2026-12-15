package cn.yvmou.yess.module.flight;

import cn.yvmou.yess.core.CoreConfig;
import net.kyori.adventure.bossbar.BossBar;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.LocalTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.logging.Logger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * {@code flight} 模块的不可变配置快照，由 {@code modules/flight.yml} 解析生成。
 */
public record FlightConfig(
        @NotNull Features features,
        @NotNull List<GroupProfile> groups,
        @NotNull GroupProfile defaultGroup,
        @NotNull RecoverySettings recovery,
        @NotNull ConsumptionSettings consumption,
        @NotNull WorldSettings worlds,
        @NotNull DominionSettings dominion,
        @NotNull CombatSettings combat,
        @NotNull FallProtectionSettings fallProtection,
        @NotNull DisplaySettings display,
        @NotNull EffectsSettings effects,
        @NotNull ItemChargeSettings itemCharge,
        @NotNull VaultBuySettings vaultBuy,
        long flushIntervalSeconds
) {

    private static final Pattern DURATION_TOKEN = Pattern.compile("(\\d+(?:\\.\\d+)?)([smhdSMHD])");
    private static final Set<String> INFINITE_KEYWORDS = Set.of("infinite", "unlimited", "inf", "forever", "perm", "permanent", "-1");
    private static final DateTimeFormatter HH_MM = DateTimeFormatter.ofPattern("H:mm");

    public enum RecoveryMode {
        DAILY_RESET,
        PASSIVE_REGEN,
        BOTH;

        @NotNull
        public static RecoveryMode parse(@Nullable String raw) {
            if (raw == null || raw.isBlank()) {
                return DAILY_RESET;
            }
            String norm = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
            return switch (norm) {
                case "PASSIVE", "PASSIVE_REGEN", "REGEN" -> PASSIVE_REGEN;
                case "BOTH", "ALL" -> BOTH;
                default -> DAILY_RESET;
            };
        }

        public boolean supportsDailyReset() {
            return this == DAILY_RESET || this == BOTH;
        }

        public boolean supportsPassiveRegen() {
            return this == PASSIVE_REGEN || this == BOTH;
        }
    }

    public enum ConsumeOrder {
        DAILY_FIRST,
        EXTRA_FIRST;

        @NotNull
        public static ConsumeOrder parse(@Nullable String raw) {
            if (raw == null || raw.isBlank()) {
                return DAILY_FIRST;
            }
            String norm = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
            return "EXTRA_FIRST".equals(norm) ? EXTRA_FIRST : DAILY_FIRST;
        }
    }

    public enum WorldMode {
        HANDLE_ALL,
        NOT_HANDLE;

        @NotNull
        public static WorldMode parse(@Nullable String raw) {
            if (raw == null || raw.isBlank()) {
                return HANDLE_ALL;
            }
            String norm = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
            return "NOT_HANDLE".equals(norm) ? NOT_HANDLE : HANDLE_ALL;
        }
    }

    public enum DisplayMode {
        BOSS_BAR("bossbar"),
        ACTION_BAR("actionbar"),
        NONE("none");

        private final String cliName;

        DisplayMode(String cliName) {
            this.cliName = cliName;
        }

        @NotNull
        public String cliName() {
            return cliName;
        }

        @NotNull
        public DisplayMode next() {
            return switch (this) {
                case BOSS_BAR -> ACTION_BAR;
                case ACTION_BAR -> NONE;
                case NONE -> BOSS_BAR;
            };
        }

        @Nullable
        public static DisplayMode parseStrict(@Nullable String raw) {
            if (raw == null || raw.isBlank()) {
                return null;
            }
            String norm = raw.trim().toUpperCase(Locale.ROOT).replace('-', '_').replace(' ', '_');
            return switch (norm) {
                case "BOSS_BAR", "BOSSBAR", "BOSS" -> BOSS_BAR;
                case "ACTION_BAR", "ACTIONBAR", "ACTION" -> ACTION_BAR;
                case "NONE", "OFF", "HIDE" -> NONE;
                default -> null;
            };
        }

        @NotNull
        public static DisplayMode parse(@Nullable String raw, @NotNull DisplayMode fallback) {
            DisplayMode parsed = parseStrict(raw);
            return parsed != null ? parsed : fallback;
        }
    }

    public record Features(
            boolean flyShortcut,
            boolean barToggle,
            boolean itemCharge,
            boolean vaultBuy
    ) {
    }

    public record GroupProfile(
            @NotNull String id,
            @NotNull String permission,
            int priority,
            double dailyCapacity,
            double maxExtraCapacity,
            @Nullable Double regenPerSecond
    ) {
        public boolean isInfinite() {
            return dailyCapacity < 0.0;
        }

        public boolean isExtraUnlimited() {
            return maxExtraCapacity < 0.0;
        }

        public double effectiveRegenPerSecond(double globalDefault) {
            return regenPerSecond != null ? Math.max(0.0, regenPerSecond) : Math.max(0.0, globalDefault);
        }
    }

    public record RecoverySettings(
            @NotNull RecoveryMode mode,
            @NotNull LocalTime dailyResetTime,
            @NotNull ZoneId timezone,
            double passiveRatePerSecond,
            boolean passiveRequireOnGround,
            long passiveDelayAfterFlightSeconds
    ) {
    }

    public record ConsumptionSettings(
            double basePerSecond,
            boolean consumeWhileHoveringOnly,
            double sprintMultiplier,
            @NotNull ConsumeOrder consumeOrder,
            long tickIntervalTicks
    ) {
    }

    public record WorldSettings(
            @NotNull WorldMode mode,
            @NotNull Set<String> whitelist,
            @NotNull Set<String> blacklist,
            @NotNull Map<String, Double> multipliers
    ) {
        public boolean isWorldAllowed(@Nullable String worldName) {
            if (worldName == null || worldName.isBlank()) {
                return false;
            }
            String lower = worldName.trim().toLowerCase(Locale.ROOT);
            if (mode == WorldMode.NOT_HANDLE) {
                return whitelist.contains(lower);
            }
            return !blacklist.contains(lower);
        }

        public double multiplierForWorld(@Nullable String worldName) {
            if (worldName == null || worldName.isBlank()) {
                return 1.0;
            }
            Double mult = multipliers.get(worldName.trim().toLowerCase(Locale.ROOT));
            if (mult == null || !Double.isFinite(mult)) {
                return 1.0;
            }
            return Math.max(0.0, mult);
        }
    }

    public record DominionSettings(
            boolean enabled,
            boolean requirePermission,
            boolean allowMembers
    ) {
    }

    public record CombatSettings(
            boolean cancelOnPvp,
            boolean cancelOnPve,
            long cooldownSeconds,
            boolean grantFallProtection,
            boolean includeTamedPets
    ) {
    }

    public record FallProtectionSettings(
            boolean enabled,
            long durationSeconds,
            long groundGraceTicks,
            int slowFallingSeconds
    ) {
    }

    public record DisplaySettings(
            @NotNull DisplayMode defaultMode,
            boolean showOnlyWhenFlying,
            @NotNull BossBar.Overlay bossBarOverlay,
            @NotNull BossBar.Color normalColor,
            @NotNull BossBar.Color lowColor,
            @NotNull BossBar.Color criticalColor,
            @NotNull BossBar.Color freeColor,
            @NotNull BossBar.Color infiniteColor,
            int lowThresholdPercent,
            int criticalThresholdPercent,
            @NotNull List<Integer> lowWarningThresholds,
            @NotNull String bossBarFormat,
            @NotNull String bossBarFreeFormat,
            @NotNull String bossBarInfiniteFormat,
            @NotNull String actionBarFormat,
            @NotNull String actionBarFreeFormat,
            @NotNull String actionBarInfiniteFormat,
            @NotNull String infiniteText
    ) {
    }

    public record EffectsSettings(
            boolean soundsEnabled,
            boolean particlesEnabled,
            @NotNull CoreConfig.SoundSpec takeoffSound,
            @NotNull CoreConfig.SoundSpec landSound,
            @NotNull CoreConfig.SoundSpec lowWarningSound,
            @NotNull CoreConfig.SoundSpec depletedSound,
            @NotNull CoreConfig.SoundSpec chargeSound,
            @NotNull CoreConfig.SoundSpec buySound,
            @NotNull CoreConfig.SoundSpec combatCancelSound,
            @Nullable Particle takeoffParticle,
            @Nullable Particle chargeParticle
    ) {
    }

    public record ChargeItemRule(
            @NotNull String id,
            @Nullable String craftEngineId,
            @Nullable Material material,
            @Nullable Integer customModelData,
            double energy,
            @NotNull String displayName
    ) {
        public boolean isCustomItemRule() {
            return craftEngineId != null || customModelData != null;
        }

        /**
         * 匹配优先级（越大越优先）：CraftEngine ID (30) > 原版材质+CMD (20) > 纯原版材质 (10)。
         */
        public int specificity() {
            if (craftEngineId != null) {
                return 30;
            }
            if (customModelData != null) {
                return 20;
            }
            return 10;
        }
    }

    public record ItemChargeSettings(
            boolean allowRightClick,
            boolean rightClickOnlyCustomOrSneak,
            @NotNull List<ChargeItemRule> items
    ) {
    }

    public record VaultBuySettings(
            double pricePerEnergy,
            int minAmount,
            int maxAmount,
            @NotNull String currencySymbol
    ) {
    }

    /**
     * 解析玩家当前生效的权限组（多组匹配按 {@code priority} 数值最小优先）。
     * <p>
     * OP 仅在显式授予对应权限节点时才匹配非 default 组，避免管理员测试时被默认 OP 通配误判为最高组。
     * </p>
     */
    @NotNull
    public GroupProfile resolveGroup(@Nullable Player player) {
        if (player == null) {
            return defaultGroup;
        }
        for (GroupProfile group : groups) {
            if ("default".equalsIgnoreCase(group.id())) {
                continue;
            }
            String perm = group.permission();
            if (perm.isBlank()) {
                continue;
            }
            if (hasExplicitOrNonOpPermission(player, perm)) {
                return group;
            }
        }
        return defaultGroup;
    }

    /**
     * 判断玩家是否拥有无限飞行权限或处于无限飞行权限组。
     */
    public boolean isInfiniteFor(@Nullable Player player, @NotNull GroupProfile resolvedGroup) {
        if (resolvedGroup.isInfinite()) {
            return true;
        }
        return player != null && hasExplicitOrNonOpPermission(player, FlightModule.PERM_INFINITE);
    }

    /**
     * 安全权限判定：非 OP 走常规 {@link Player#hasPermission(String)}；OP 仅当权限被显式配置且为 true 时生效。
     */
    public static boolean hasExplicitOrNonOpPermission(@NotNull Player player, @NotNull String permission) {
        if (player.isPermissionSet(permission)) {
            return player.hasPermission(permission);
        }
        return !player.isOp() && player.hasPermission(permission);
    }

    /**
     * 解析能量容量/时长值：支持纯数字（如 {@code 300}）、时长表达式（如 {@code 5m} / {@code 2h} / {@code 1h30m}）
     * 以及无限关键字（{@code infinite} / {@code unlimited} / {@code -1}，返回 {@code -1.0}）。
     */
    @NotNull
    public static OptionalDouble parseCapacity(@Nullable Object raw) {
        if (raw == null) {
            return OptionalDouble.empty();
        }
        if (raw instanceof Number num) {
            double v = num.doubleValue();
            if (!Double.isFinite(v)) {
                return OptionalDouble.empty();
            }
            return OptionalDouble.of(v < 0.0 ? -1.0 : v);
        }
        String text = String.valueOf(raw).trim();
        if (text.isEmpty()) {
            return OptionalDouble.empty();
        }
        String lower = text.toLowerCase(Locale.ROOT);
        if (INFINITE_KEYWORDS.contains(lower)) {
            return OptionalDouble.of(-1.0);
        }
        try {
            double numeric = Double.parseDouble(text);
            if (!Double.isFinite(numeric)) {
                return OptionalDouble.empty();
            }
            return OptionalDouble.of(numeric < 0.0 ? -1.0 : numeric);
        } catch (NumberFormatException ignored) {
        }

        Matcher matcher = DURATION_TOKEN.matcher(text.replace(" ", ""));
        double total = 0.0;
        int matchedEnd = 0;
        boolean found = false;
        while (matcher.find()) {
            if (matcher.start() != matchedEnd) {
                return OptionalDouble.empty();
            }
            matchedEnd = matcher.end();
            found = true;
            double value;
            try {
                value = Double.parseDouble(matcher.group(1));
            } catch (NumberFormatException ex) {
                return OptionalDouble.empty();
            }
            if (!Double.isFinite(value) || value < 0.0) {
                return OptionalDouble.empty();
            }
            double factor = switch (Character.toLowerCase(matcher.group(2).charAt(0))) {
                case 's' -> 1.0;
                case 'm' -> 60.0;
                case 'h' -> 3600.0;
                case 'd' -> 86400.0;
                default -> 0.0;
            };
            total += value * factor;
        }
        if (!found || matchedEnd != text.replace(" ", "").length()) {
            return OptionalDouble.empty();
        }
        return OptionalDouble.of(total);
    }

    @NotNull
    public static FlightConfig load(@NotNull FileConfiguration cfg, @Nullable Logger logger) {
        Features features = new Features(
                cfg.getBoolean("features.fly-shortcut", false),
                cfg.getBoolean("features.bar-toggle", true),
                cfg.getBoolean("features.item-charge", true),
                cfg.getBoolean("features.vault-buy", true)
        );

        // 1. 权限分组
        double globalExtraCap = parseCapacity(cfg.get("extra-max-capacity")).orElse(-1.0);
        List<GroupProfile> parsedGroups = new ArrayList<>();
        GroupProfile foundDefault = null;
        ConfigurationSection groupsSec = cfg.getConfigurationSection("groups");
        if (groupsSec != null) {
            for (String key : groupsSec.getKeys(false)) {
                ConfigurationSection gs = groupsSec.getConfigurationSection(key);
                if (gs == null) {
                    continue;
                }
                String id = key.trim().toLowerCase(Locale.ROOT);
                if (id.isEmpty()) {
                    continue;
                }
                int priority = gs.getInt("priority", "default".equals(id) ? 1000 : 100);
                double dailyCap = parseCapacity(gs.get("daily-capacity")).orElse(300.0);
                double maxExtra = gs.contains("max-extra-capacity")
                        ? parseCapacity(gs.get("max-extra-capacity")).orElse(globalExtraCap)
                        : globalExtraCap;
                Double regenOverride = gs.contains("regen-per-second")
                        ? finiteNonNegative(gs.getDouble("regen-per-second", 0.0), 0.0)
                        : null;
                String perm = "default".equals(id) ? "" : FlightModule.PERM_GROUP_PREFIX + id;
                GroupProfile profile = new GroupProfile(id, perm, priority, dailyCap, maxExtra, regenOverride);
                parsedGroups.add(profile);
                if ("default".equals(id)) {
                    foundDefault = profile;
                }
            }
        }
        if (foundDefault == null) {
            foundDefault = new GroupProfile("default", "", 1000, 300.0, globalExtraCap, null);
            parsedGroups.add(foundDefault);
        }
        parsedGroups.sort(Comparator.comparingInt(GroupProfile::priority).thenComparing(GroupProfile::id));

        // 2. 补充与恢复模式
        RecoveryMode recoveryMode = RecoveryMode.parse(cfg.getString("recovery.mode", "DAILY_RESET"));
        LocalTime resetTime = parseLocalTime(cfg.getString("recovery.daily-reset-time", "04:00"), LocalTime.of(4, 0));
        ZoneId zoneId = parseZoneId(cfg.getString("recovery.timezone", "Asia/Shanghai"), logger);
        double passiveRate = finiteNonNegative(cfg.getDouble("recovery.passive.rate-per-second", 0.5), 0.5);
        boolean passiveRequireGround = cfg.getBoolean("recovery.passive.require-on-ground", true);
        long passiveDelay = Math.max(0L, cfg.getLong("recovery.passive.delay-after-flight-seconds", 5L));
        RecoverySettings recovery = new RecoverySettings(
                recoveryMode, resetTime, zoneId, passiveRate, passiveRequireGround, passiveDelay
        );

        // 3. 消耗规则
        double basePerSecond = finiteNonNegative(cfg.getDouble("consumption.base-per-second", 1.0), 1.0);
        boolean hoverOnly = cfg.getBoolean("consumption.consume-while-hovering-only", true);
        double sprintMult = finiteNonNegative(cfg.getDouble("consumption.sprint-multiplier", 1.5), 1.5);
        ConsumeOrder consumeOrder = ConsumeOrder.parse(cfg.getString("consume-order",
                cfg.getString("consumption.consume-order", "DAILY_FIRST")));
        long tickInterval = Math.max(5L, cfg.getLong("consumption.tick-interval-ticks", 20L));
        ConsumptionSettings consumption = new ConsumptionSettings(
                basePerSecond, hoverOnly, sprintMult, consumeOrder, tickInterval
        );

        // 4. 世界控制
        WorldMode worldMode = WorldMode.parse(cfg.getString("worlds.mode", "HANDLE_ALL"));
        Set<String> whitelist = toLowerSet(cfg.getStringList("worlds.whitelist"));
        Set<String> blacklist = toLowerSet(cfg.getStringList("worlds.blacklist"));
        Map<String, Double> multipliers = new HashMap<>();
        ConfigurationSection multSec = cfg.getConfigurationSection("worlds.multipliers");
        if (multSec != null) {
            for (String w : multSec.getKeys(false)) {
                double m = multSec.getDouble(w, 1.0);
                if (Double.isFinite(m) && m >= 0.0) {
                    multipliers.put(w.trim().toLowerCase(Locale.ROOT), m);
                }
            }
        }
        WorldSettings worlds = new WorldSettings(
                worldMode,
                Collections.unmodifiableSet(whitelist),
                Collections.unmodifiableSet(blacklist),
                Collections.unmodifiableMap(multipliers)
        );

        // 5. Dominion 软挂钩
        DominionSettings dominion = new DominionSettings(
                cfg.getBoolean("hooks.dominion.enabled", true),
                cfg.getBoolean("hooks.dominion.require-permission", true),
                cfg.getBoolean("hooks.dominion.allow-members", true)
        );

        // 6. 战斗中断
        CombatSettings combat = new CombatSettings(
                cfg.getBoolean("combat.cancel-on-pvp", true),
                cfg.getBoolean("combat.cancel-on-pve", false),
                Math.max(0L, cfg.getLong("combat.cooldown-seconds", 10L)),
                cfg.getBoolean("combat.grant-fall-protection", true),
                cfg.getBoolean("combat.include-tamed-pets", true)
        );

        // 7. 高空防摔保护
        FallProtectionSettings fallProtection = new FallProtectionSettings(
                cfg.getBoolean("fall-protection.enabled", true),
                Math.max(1L, cfg.getLong("fall-protection.duration-seconds", 15L)),
                Math.max(1L, cfg.getLong("fall-protection.ground-grace-ticks", 6L)),
                Math.max(0, cfg.getInt("fall-protection.slow-falling-seconds", 3))
        );

        // 8. 能量展示与低能量预警
        DisplayMode defaultBarMode = DisplayMode.parse(cfg.getString("display.default-mode", "BOSS_BAR"), DisplayMode.BOSS_BAR);
        boolean showOnlyWhenFlying = cfg.getBoolean("display.show-only-when-flying", false);
        BossBar.Overlay overlay = parseBossOverlay(cfg.getString("display.boss-bar.overlay", "PROGRESS"));
        BossBar.Color normalColor = parseBossColor(cfg.getString("display.boss-bar.colors.normal", "BLUE"), BossBar.Color.BLUE);
        BossBar.Color lowColor = parseBossColor(cfg.getString("display.boss-bar.colors.low", "YELLOW"), BossBar.Color.YELLOW);
        BossBar.Color criticalColor = parseBossColor(cfg.getString("display.boss-bar.colors.critical", "RED"), BossBar.Color.RED);
        BossBar.Color freeColor = parseBossColor(cfg.getString("display.boss-bar.colors.free", "GREEN"), BossBar.Color.GREEN);
        BossBar.Color infiniteColor = parseBossColor(cfg.getString("display.boss-bar.colors.infinite", "PURPLE"), BossBar.Color.PURPLE);
        int lowPercent = Math.max(0, Math.min(100, cfg.getInt("display.low-threshold-percent", 20)));
        int criticalPercent = Math.max(0, Math.min(lowPercent, cfg.getInt("display.critical-threshold-percent", 10)));
        List<Integer> warningThresholds = new ArrayList<>();
        for (int t : cfg.getIntegerList("display.low-warning-thresholds")) {
            if (t > 0 && !warningThresholds.contains(t)) {
                warningThresholds.add(t);
            }
        }
        if (warningThresholds.isEmpty() && !cfg.contains("display.low-warning-thresholds")) {
            warningThresholds.addAll(List.of(30, 10, 5));
        }
        warningThresholds.sort(Comparator.reverseOrder());

        String bossBarFmt = cfg.getString("display.boss-bar.format",
                "<aqua>✈ 飞行能量 <white>{formatted}</white> <dark_gray>(<gray>日:{daily}</gray> <gold>+{extra}</gold><dark_gray>)");
        String bossBarFreeFmt = cfg.getString("display.boss-bar.free-format",
                "<green>✦ 免费领地飞行 <dark_gray>| <gray>{zone} <dark_gray>| <white>{formatted}</white>");
        String bossBarInfFmt = cfg.getString("display.boss-bar.infinite-format",
                "<light_purple>∞ 无限飞行能量");
        String actionBarFmt = cfg.getString("display.action-bar.format",
                "<aqua>✈ 飞行能量 <white>{formatted}</white> <dark_gray>(<gray>{percent}%</gray><dark_gray>)");
        String actionBarFreeFmt = cfg.getString("display.action-bar.free-format",
                "<green>✦ 免费领地飞行 <dark_gray>| <gray>{zone}");
        String actionBarInfFmt = cfg.getString("display.action-bar.infinite-format",
                "<light_purple>∞ 无限飞行能量");
        String infiniteText = cfg.getString("display.infinite-text", "无限");

        DisplaySettings display = new DisplaySettings(
                defaultBarMode,
                showOnlyWhenFlying,
                overlay,
                normalColor,
                lowColor,
                criticalColor,
                freeColor,
                infiniteColor,
                lowPercent,
                criticalPercent,
                Collections.unmodifiableList(warningThresholds),
                bossBarFmt == null ? "" : bossBarFmt,
                bossBarFreeFmt == null ? "" : bossBarFreeFmt,
                bossBarInfFmt == null ? "" : bossBarInfFmt,
                actionBarFmt == null ? "" : actionBarFmt,
                actionBarFreeFmt == null ? "" : actionBarFreeFmt,
                actionBarInfFmt == null ? "" : actionBarInfFmt,
                (infiniteText == null || infiniteText.isBlank()) ? "无限" : infiniteText
        );

        // 9. 音效与粒子
        ConfigurationSection soundsSec = cfg.getConfigurationSection("effects.sounds");
        boolean soundsEnabled = soundsSec == null || soundsSec.getBoolean("enabled", true);
        boolean particlesEnabled = cfg.getBoolean("effects.particles.enabled", true);
        EffectsSettings effects = new EffectsSettings(
                soundsEnabled,
                particlesEnabled,
                CoreConfig.SoundSpec.fromConfig(soundsSec, "takeoff", "entity.ender_dragon.flap", 0.5f, 1.4f),
                CoreConfig.SoundSpec.fromConfig(soundsSec, "land", "entity.phantom.flap", 0.5f, 1.0f),
                CoreConfig.SoundSpec.fromConfig(soundsSec, "low-warning", "block.note_block.pling", 0.8f, 0.7f),
                CoreConfig.SoundSpec.fromConfig(soundsSec, "depleted", "entity.item.break", 0.9f, 0.8f),
                CoreConfig.SoundSpec.fromConfig(soundsSec, "charge", "entity.player.levelup", 0.7f, 1.4f),
                CoreConfig.SoundSpec.fromConfig(soundsSec, "buy", "entity.experience_orb.pickup", 0.8f, 1.2f),
                CoreConfig.SoundSpec.fromConfig(soundsSec, "combat-cancel", "entity.shield.break", 0.9f, 0.9f),
                parseParticle(cfg.getString("effects.particles.takeoff", "CLOUD")),
                parseParticle(cfg.getString("effects.particles.charge", "END_ROD"))
        );

        // 10. 物品充能规则
        boolean allowRightClick = cfg.getBoolean("item-charge.allow-right-click", true);
        boolean rightClickCustomOrSneak = cfg.getBoolean("item-charge.right-click-only-custom-or-sneak", true);
        List<ChargeItemRule> chargeItems = new ArrayList<>();
        ConfigurationSection itemsSec = cfg.getConfigurationSection("item-charge.items");
        if (itemsSec != null) {
            for (String key : itemsSec.getKeys(false)) {
                ConfigurationSection is = itemsSec.getConfigurationSection(key);
                if (is == null) {
                    continue;
                }
                double energy = is.getDouble("energy", 0.0);
                if (!Double.isFinite(energy) || energy <= 0.0) {
                    continue;
                }
                String rawCeId = is.getString("craftengine-id", "");
                String ceId = (rawCeId == null || rawCeId.isBlank()) ? null : rawCeId.trim().toLowerCase(Locale.ROOT);
                Material mat = null;
                String rawMat = is.getString("material", "");
                if (rawMat != null && !rawMat.isBlank()) {
                    mat = Material.matchMaterial(rawMat.trim().toUpperCase(Locale.ROOT));
                    if (mat == null && logger != null) {
                        logger.warning("[flight] 未知的充能物品材质已忽略: " + key + " -> " + rawMat);
                    }
                }
                Integer cmd = is.contains("custom-model-data") ? is.getInt("custom-model-data") : null;
                if (ceId == null && mat == null) {
                    continue;
                }
                String name = is.getString("name", key);
                chargeItems.add(new ChargeItemRule(key, ceId, mat, cmd, energy, name == null ? key : name));
            }
        }
        // 按匹配精准度降序排序（CraftEngine > Material+CMD > Material），杜绝低优先级规则遮蔽高优先级规则
        chargeItems.sort(Comparator.comparingInt(ChargeItemRule::specificity).reversed().thenComparing(ChargeItemRule::id));
        ItemChargeSettings itemCharge = new ItemChargeSettings(
                allowRightClick,
                rightClickCustomOrSneak,
                Collections.unmodifiableList(chargeItems)
        );

        // 11. Vault 经济购能
        double rawPrice = cfg.getDouble("vault-buy.price-per-energy", 10.0);
        double pricePerEnergy = (Double.isFinite(rawPrice) && rawPrice >= 0.01) ? rawPrice : 10.0;
        int minAmount = Math.max(1, cfg.getInt("vault-buy.min-amount", 10));
        int maxAmount = Math.max(minAmount, cfg.getInt("vault-buy.max-amount", 3600));
        String currencySymbol = cfg.getString("vault-buy.currency-symbol", "");
        VaultBuySettings vaultBuy = new VaultBuySettings(
                pricePerEnergy,
                minAmount,
                maxAmount,
                currencySymbol == null ? "" : currencySymbol.trim()
        );

        long flushInterval = Math.max(5L, cfg.getLong("persistence.flush-interval-seconds", 30L));

        return new FlightConfig(
                features,
                Collections.unmodifiableList(parsedGroups),
                foundDefault,
                recovery,
                consumption,
                worlds,
                dominion,
                combat,
                fallProtection,
                display,
                effects,
                itemCharge,
                vaultBuy,
                flushInterval
        );
    }

    @NotNull
    public static FlightConfig empty() {
        return load(new org.bukkit.configuration.file.YamlConfiguration(), null);
    }

    private static Set<String> toLowerSet(@NotNull List<String> list) {
        Set<String> set = new HashSet<>(list.size());
        for (String item : list) {
            if (item != null && !item.isBlank()) {
                set.add(item.trim().toLowerCase(Locale.ROOT));
            }
        }
        return set;
    }

    private static LocalTime parseLocalTime(@Nullable String raw, @NotNull LocalTime fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return LocalTime.parse(raw.trim(), HH_MM);
        } catch (Exception ignored) {
            try {
                return LocalTime.parse(raw.trim());
            } catch (Exception ignored2) {
                return fallback;
            }
        }
    }

    private static ZoneId parseZoneId(@Nullable String raw, @Nullable Logger logger) {
        if (raw == null || raw.isBlank() || "system".equalsIgnoreCase(raw.trim())) {
            return ZoneId.systemDefault();
        }
        try {
            return ZoneId.of(raw.trim());
        } catch (Exception ex) {
            if (logger != null) {
                logger.warning("[flight] 无效的时区配置 '" + raw + "'，回退至系统默认时区");
            }
            return ZoneId.systemDefault();
        }
    }

    private static BossBar.Color parseBossColor(@Nullable String raw, @NotNull BossBar.Color fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return BossBar.Color.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return fallback;
        }
    }

    private static BossBar.Overlay parseBossOverlay(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return BossBar.Overlay.PROGRESS;
        }
        try {
            return BossBar.Overlay.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return BossBar.Overlay.PROGRESS;
        }
    }

    @Nullable
    private static Particle parseParticle(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Particle.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static double finiteNonNegative(double raw, double fallback) {
        if (!Double.isFinite(raw) || raw < 0.0) {
            return fallback;
        }
        return raw;
    }
}
