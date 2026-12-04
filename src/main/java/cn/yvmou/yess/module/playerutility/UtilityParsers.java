package cn.yvmou.yess.module.playerutility;

import org.bukkit.Material;
import org.bukkit.WeatherType;
import org.bukkit.potion.PotionEffectType;
import org.bukkit.potion.PotionEffectTypeCategory;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.Set;

/**
 * {@code player-utility} 模块纯逻辑解析与换算工具类（无副作用，便于单测）。
 */
public final class UtilityParsers {

    public static final float DEFAULT_WALK_SPEED = 0.2f;
    public static final float DEFAULT_FLY_SPEED = 0.1f;

    private static final Set<String> FALLBACK_HARMFUL_KEYS = Set.of(
            "slowness", "mining_fatigue", "instant_damage", "nausea", "blindness",
            "hunger", "weakness", "poison", "wither", "levitation", "unluck",
            "darkness", "bad_omen", "wind_charged", "weaving", "oozing", "infested"
    );

    private UtilityParsers() {
    }

    /**
     * 解析 {@code /speed} 的数值参数（允许 {@code 1.0 ~ 10.0}）。
     */
    @NotNull
    public static OptionalDouble parseSpeed(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return OptionalDouble.empty();
        }
        try {
            double value = Double.parseDouble(raw.trim());
            if (!Double.isFinite(value) || value < 1.0 || value > 10.0) {
                return OptionalDouble.empty();
            }
            return OptionalDouble.of(value);
        } catch (NumberFormatException ex) {
            return OptionalDouble.empty();
        }
    }

    /**
     * 将玩家直观速度档位 {@code 1..10} 映射为 Bukkit 速度值：
     * <ul>
     *     <li>行走速度：{@code 1 -> 0.2f}，线性递增至 {@code 10 -> 1.0f}</li>
     *     <li>飞行速度：{@code 1 -> 0.1f}，线性递增至 {@code 10 -> 1.0f}</li>
     * </ul>
     */
    public static float toBukkitSpeed(double userSpeed, boolean flying) {
        double clamped = Math.max(1.0, Math.min(10.0, userSpeed));
        float base = flying ? DEFAULT_FLY_SPEED : DEFAULT_WALK_SPEED;
        double ratio = (clamped - 1.0) / 9.0;
        float result = (float) (base + ratio * (1.0f - base));
        return Math.max(0.0f, Math.min(1.0f, result));
    }

    /**
     * 解析 {@code /ptime} 参数（支持预设别名与 {@code 0..24000} tick 值）。
     */
    @NotNull
    public static OptionalLong parsePlayerTime(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return OptionalLong.empty();
        }
        String normalized = raw.trim().toLowerCase(Locale.ROOT);
        return switch (normalized) {
            case "day", "morning" -> OptionalLong.of(1000L);
            case "noon", "midday" -> OptionalLong.of(6000L);
            case "sunset", "dusk" -> OptionalLong.of(12000L);
            case "night" -> OptionalLong.of(13000L);
            case "midnight" -> OptionalLong.of(18000L);
            default -> {
                try {
                    long ticks = Long.parseLong(normalized);
                    if (ticks < 0L || ticks > 24000L) {
                        yield OptionalLong.empty();
                    }
                    yield OptionalLong.of(ticks);
                } catch (NumberFormatException ex) {
                    yield OptionalLong.empty();
                }
            }
        };
    }

    /**
     * 解析 {@code /pweather} 参数（{@code clear/sun} 或 {@code rain/storm/downfall}）。
     */
    @NotNull
    public static Optional<WeatherType> parsePlayerWeather(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return Optional.empty();
        }
        return switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case "clear", "sun", "sunny" -> Optional.of(WeatherType.CLEAR);
            case "rain", "storm", "downfall" -> Optional.of(WeatherType.DOWNFALL);
            default -> Optional.empty();
        };
    }

    /**
     * 将配置中的材质名称列表解析为 {@link Material} 集合（自动忽略非法项）。
     */
    @NotNull
    public static Set<Material> parseMaterialBlacklist(@Nullable Collection<String> names) {
        Set<Material> result = EnumSet.noneOf(Material.class);
        if (names == null) {
            return result;
        }
        for (String name : names) {
            if (name == null || name.isBlank()) {
                continue;
            }
            Material mat = Material.matchMaterial(name.trim().toUpperCase(Locale.ROOT));
            if (mat != null) {
                result.add(mat);
            }
        }
        return result;
    }

    /**
     * 判断药水效果是否属于负面效果（优先使用 Paper 1.21 {@link PotionEffectTypeCategory#HARMFUL}）。
     */
    public static boolean isHarmfulEffect(@Nullable PotionEffectType type) {
        if (type == null) {
            return false;
        }
        try {
            PotionEffectTypeCategory category = type.getCategory();
            if (category != null) {
                return category == PotionEffectTypeCategory.HARMFUL;
            }
        } catch (Throwable ignored) {
        }
        return FALLBACK_HARMFUL_KEYS.contains(type.getKey().getKey().toLowerCase(Locale.ROOT));
    }
}
