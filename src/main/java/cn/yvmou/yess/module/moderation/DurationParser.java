package cn.yvmou.yess.module.moderation;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 处罚时长解析与格式化工具（支持 {@code 30s}/{@code 10m}/{@code 2h}/{@code 7d}/{@code 1w} 及复合写法如 {@code 1d12h30m}）。
 */
public final class DurationParser {

    private static final Pattern TOKEN_PATTERN = Pattern.compile("(\\d+)([smhdwSMHDW])");
    private static final Set<String> PERMANENT_KEYWORDS = Set.of("perm", "permanent", "forever", "-1");
    private static final DateTimeFormatter TIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss").withZone(ZoneId.systemDefault());

    private static final long SECOND_MS = 1_000L;
    private static final long MINUTE_MS = 60L * SECOND_MS;
    private static final long HOUR_MS = 60L * MINUTE_MS;
    private static final long DAY_MS = 24L * HOUR_MS;
    private static final long WEEK_MS = 7L * DAY_MS;

    private DurationParser() {
    }

    public static boolean isPermanentKeyword(@Nullable String raw) {
        return raw != null && PERMANENT_KEYWORDS.contains(raw.trim().toLowerCase(Locale.ROOT));
    }

    /**
     * 解析正时长字符串为毫秒数；格式非法、为 0 或溢出时返回 {@link OptionalLong#empty()}。
     */
    @NotNull
    public static OptionalLong parseMillis(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return OptionalLong.empty();
        }
        String input = raw.trim();
        Matcher matcher = TOKEN_PATTERN.matcher(input);
        long total = 0L;
        int matchedEnd = 0;
        boolean foundAny = false;

        while (matcher.find()) {
            if (matcher.start() != matchedEnd) {
                return OptionalLong.empty();
            }
            matchedEnd = matcher.end();
            foundAny = true;

            long amount;
            try {
                amount = Long.parseLong(matcher.group(1));
            } catch (NumberFormatException ex) {
                return OptionalLong.empty();
            }
            if (amount <= 0L) {
                return OptionalLong.empty();
            }
            long unitMs = switch (Character.toLowerCase(matcher.group(2).charAt(0))) {
                case 's' -> SECOND_MS;
                case 'm' -> MINUTE_MS;
                case 'h' -> HOUR_MS;
                case 'd' -> DAY_MS;
                case 'w' -> WEEK_MS;
                default -> 0L;
            };
            if (unitMs <= 0L) {
                return OptionalLong.empty();
            }
            try {
                total = Math.addExact(total, Math.multiplyExact(amount, unitMs));
            } catch (ArithmeticException ex) {
                return OptionalLong.empty();
            }
        }

        if (!foundAny || matchedEnd != input.length() || total <= 0L) {
            return OptionalLong.empty();
        }
        return OptionalLong.of(total);
    }

    /**
     * 将毫秒时长格式化为中文易读字符串（例如 {@code 7天 2小时}、{@code 10分钟 30秒}）。
     */
    @NotNull
    public static String formatDuration(long durationMillis) {
        if (durationMillis < 0L) {
            return "永久";
        }
        long totalSeconds = Math.max(1L, (durationMillis + 999L) / 1000L);
        long days = totalSeconds / 86_400L;
        long hours = (totalSeconds % 86_400L) / 3_600L;
        long minutes = (totalSeconds % 3_600L) / 60L;
        long seconds = totalSeconds % 60L;

        StringBuilder sb = new StringBuilder();
        if (days > 0) sb.append(days).append("天 ");
        if (hours > 0) sb.append(hours).append("小时 ");
        if (minutes > 0) sb.append(minutes).append("分钟 ");
        if (seconds > 0 || sb.isEmpty()) sb.append(seconds).append("秒");
        return sb.toString().trim();
    }

    /**
     * 格式化到期时间对应的剩余时长（{@code expiresAt < 0} 返回 {@code "永久"}）。
     */
    @NotNull
    public static String formatRemaining(long expiresAtMillis, long nowMillis) {
        if (expiresAtMillis < 0L) {
            return "永久";
        }
        long remaining = expiresAtMillis - nowMillis;
        if (remaining <= 0L) {
            return "已过期";
        }
        return formatDuration(remaining);
    }

    @NotNull
    public static String formatTimestamp(long epochMillis) {
        return TIME_FORMATTER.format(Instant.ofEpochMilli(epochMillis));
    }
}
