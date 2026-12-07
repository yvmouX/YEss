package cn.yvmou.yess.module.flight;

import org.jetbrains.annotations.NotNull;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;

/**
 * 飞行能量纯计算引擎（无 Bukkit 依赖，确定性可单测）。
 * <p>
 * 负责逻辑重置日计算、双池扣能顺序（{@code DAILY_FIRST} / {@code EXTRA_FIRST}）、
 * 落地自然恢复、额外能量上限裁切、物品充能防溢出件数核算及友好时长格式化。
 * </p>
 */
public final class FlightEngine {

    private static final double EPSILON = 1e-9;

    public record ConsumeResult(
            double dailyAfter,
            double extraAfter,
            double consumed,
            boolean depleted
    ) {
        public double totalAfter() {
            return dailyAfter + extraAfter;
        }
    }

    public record AddExtraResult(
            double extraAfter,
            double added,
            boolean capped
    ) {
    }

    public record ItemChargePlan(
            int itemsToConsume,
            double energyToAdd,
            boolean alreadyFull,
            boolean insufficientRoomForOne
    ) {
        public boolean canProceed() {
            return itemsToConsume > 0 && energyToAdd > 0.0;
        }
    }

    private FlightEngine() {
    }

    /**
     * 计算指定时刻在目标时区与每日重置时刻下对应的逻辑日期键（格式 {@code yyyy-MM-dd}）。
     * <p>
     * 例如重置时刻为 {@code 04:00}：当天 {@code 03:59} 仍归属于前一个逻辑日，到达 {@code 04:00} 后切换至当日。
     * </p>
     */
    @NotNull
    public static String logicalResetDay(@NotNull Instant now, @NotNull LocalTime resetTime, @NotNull ZoneId zone) {
        ZonedDateTime zdt = now.atZone(zone);
        LocalDate date = zdt.toLocalDate();
        if (zdt.toLocalTime().isBefore(resetTime)) {
            date = date.minusDays(1);
        }
        return date.format(DateTimeFormatter.ISO_LOCAL_DATE);
    }

    /**
     * 按配置顺序从双池扣除指定飞行能量。
     */
    @NotNull
    public static ConsumeResult consume(
            double currentDaily,
            double currentExtra,
            double amount,
            @NotNull FlightConfig.ConsumeOrder order
    ) {
        double daily = Math.max(0.0, currentDaily);
        double extra = Math.max(0.0, currentExtra);
        double need = Math.max(0.0, amount);
        if (need <= EPSILON) {
            return new ConsumeResult(daily, extra, 0.0, (daily + extra) <= EPSILON);
        }

        double consumed = 0.0;
        if (order == FlightConfig.ConsumeOrder.EXTRA_FIRST) {
            double takeExtra = Math.min(extra, need);
            extra -= takeExtra;
            need -= takeExtra;
            consumed += takeExtra;

            double takeDaily = Math.min(daily, need);
            daily -= takeDaily;
            consumed += takeDaily;
        } else {
            double takeDaily = Math.min(daily, need);
            daily -= takeDaily;
            need -= takeDaily;
            consumed += takeDaily;

            double takeExtra = Math.min(extra, need);
            extra -= takeExtra;
            consumed += takeExtra;
        }

        if (daily < EPSILON) {
            daily = 0.0;
        }
        if (extra < EPSILON) {
            extra = 0.0;
        }
        boolean depleted = (daily + extra) <= EPSILON;
        return new ConsumeResult(daily, extra, consumed, depleted);
    }

    /**
     * 计算自然恢复后的基础池能量值（不超过当前组基础池上限）。
     */
    public static double applyPassiveRegen(
            double currentDaily,
            double dailyCapacity,
            double ratePerSecond,
            double deltaSeconds
    ) {
        double safeDaily = Math.max(0.0, currentDaily);
        if (dailyCapacity <= 0.0 || ratePerSecond <= 0.0 || deltaSeconds <= 0.0) {
            return safeDaily;
        }
        if (safeDaily >= dailyCapacity) {
            return safeDaily;
        }
        return Math.min(dailyCapacity, safeDaily + ratePerSecond * deltaSeconds);
    }

    /**
     * 向额外能量池增加能量并遵守上限约束（{@code maxExtraCapacity < 0} 表示无上限）。
     */
    @NotNull
    public static AddExtraResult addExtra(double currentExtra, double amount, double maxExtraCapacity) {
        double safeExtra = Math.max(0.0, currentExtra);
        double safeAmount = Math.max(0.0, amount);
        if (safeAmount <= EPSILON) {
            return new AddExtraResult(safeExtra, 0.0, false);
        }
        if (maxExtraCapacity < 0.0) {
            return new AddExtraResult(safeExtra + safeAmount, safeAmount, false);
        }
        double room = Math.max(0.0, maxExtraCapacity - safeExtra);
        if (room <= EPSILON) {
            return new AddExtraResult(safeExtra, 0.0, true);
        }
        double added = Math.min(room, safeAmount);
        boolean capped = added + EPSILON < safeAmount;
        return new AddExtraResult(safeExtra + added, added, capped);
    }

    /**
     * 计算物品充能方案（防溢出、零浪费、精确扣件）。
     */
    @NotNull
    public static ItemChargePlan planItemCharge(
            int availableItems,
            double energyPerItem,
            double currentExtra,
            double maxExtraCapacity,
            boolean consumeAll
    ) {
        if (availableItems <= 0 || energyPerItem <= EPSILON) {
            return new ItemChargePlan(0, 0.0, false, false);
        }
        if (maxExtraCapacity < 0.0) {
            int count = consumeAll ? availableItems : 1;
            return new ItemChargePlan(count, count * energyPerItem, false, false);
        }
        double remainingRoom = maxExtraCapacity - Math.max(0.0, currentExtra);
        if (remainingRoom <= EPSILON) {
            return new ItemChargePlan(0, 0.0, true, false);
        }
        int maxFit = (int) Math.floor((remainingRoom + EPSILON) / energyPerItem);
        if (maxFit <= 0) {
            return new ItemChargePlan(0, 0.0, false, true);
        }
        int toConsume = consumeAll ? Math.min(availableItems, maxFit) : 1;
        return new ItemChargePlan(toConsume, toConsume * energyPerItem, false, false);
    }

    /**
     * 将能量秒数取整为展示整数（修正浮点微小舍入误差）。
     */
    public static long toWholeEnergy(double value) {
        if (!Double.isFinite(value) || value <= 0.0) {
            return 0L;
        }
        return (long) Math.floor(value + 1e-6);
    }

    /**
     * 计算展示用能量百分比（0-100）。
     */
    public static int computePercent(double totalEnergy, double dailyCapacity, boolean infinite) {
        if (infinite) {
            return 100;
        }
        double safeTotal = Math.max(0.0, totalEnergy);
        if (dailyCapacity <= EPSILON) {
            return safeTotal > EPSILON ? 100 : 0;
        }
        int pct = (int) Math.round((safeTotal / dailyCapacity) * 100.0);
        return Math.max(0, Math.min(100, pct));
    }

    /**
     * 将能量秒数格式化为中文友好时长（如 {@code 29分45秒}、{@code 1小时5分}、{@code 无限}）。
     */
    @NotNull
    public static String formatDuration(double seconds, boolean infinite, @NotNull String infiniteText) {
        if (infinite) {
            return infiniteText;
        }
        long total = toWholeEnergy(seconds);
        if (total <= 0L) {
            return "0秒";
        }
        long hours = total / 3600L;
        long minutes = (total % 3600L) / 60L;
        long secs = total % 60L;

        StringBuilder sb = new StringBuilder();
        if (hours > 0L) {
            sb.append(hours).append("小时");
        }
        if (minutes > 0L) {
            sb.append(minutes).append("分");
        }
        if (secs > 0L || sb.isEmpty()) {
            sb.append(secs).append("秒");
        }
        return sb.toString();
    }
}
