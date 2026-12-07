package cn.yvmou.yess.module.flight;

import cn.yvmou.ylib.scheduler.UniversalScheduler;
import cn.yvmou.yess.core.ComponentFormatter;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 飞行能量 BossBar / ActionBar 视觉反馈管理器（严格在玩家实体线程操作，支持停用安全清理）。
 */
public final class FlightDisplayManager {

    public record RenderSnapshot(
            double dailyEnergy,
            double extraEnergy,
            double dailyCapacity,
            boolean infinite,
            boolean freeZone,
            @Nullable String freeZoneName,
            @NotNull FlightConfig.DisplayMode barMode
    ) {
        public double totalEnergy() {
            return dailyEnergy + extraEnergy;
        }
    }

    private final Map<UUID, BossBar> activeBossBars = new ConcurrentHashMap<>();

    public boolean hasActiveBossBar(@NotNull UUID playerUuid) {
        return activeBossBars.containsKey(playerUuid);
    }

    @Nullable
    public BossBar getActiveBossBar(@NotNull UUID playerUuid) {
        return activeBossBars.get(playerUuid);
    }

    /**
     * 在玩家实体线程刷新能量条（BossBar 或 ActionBar；{@code NONE} 时自动隐藏 BossBar）。
     */
    public void renderOnEntityThread(
            @NotNull Player player,
            @NotNull RenderSnapshot snapshot,
            @NotNull FlightConfig.DisplaySettings settings
    ) {
        if (!player.isOnline()) {
            return;
        }
        FlightConfig.DisplayMode mode = snapshot.barMode();
        if (mode == FlightConfig.DisplayMode.NONE) {
            hideOnEntityThread(player);
            return;
        }

        int percent = FlightEngine.computePercent(snapshot.totalEnergy(), snapshot.dailyCapacity(), snapshot.infinite());
        String formatted = FlightEngine.formatDuration(snapshot.totalEnergy(), snapshot.infinite(), settings.infiniteText());
        String dailyStr = snapshot.infinite() ? settings.infiniteText() : String.valueOf(FlightEngine.toWholeEnergy(snapshot.dailyEnergy()));
        String extraStr = String.valueOf(FlightEngine.toWholeEnergy(snapshot.extraEnergy()));
        String totalStr = snapshot.infinite() ? settings.infiniteText() : String.valueOf(FlightEngine.toWholeEnergy(snapshot.totalEnergy()));
        String maxStr = snapshot.infinite() ? settings.infiniteText() : String.valueOf(FlightEngine.toWholeEnergy(snapshot.dailyCapacity()));
        String zoneStr = (snapshot.freeZoneName() == null || snapshot.freeZoneName().isBlank()) ? "免费区" : snapshot.freeZoneName();

        if (mode == FlightConfig.DisplayMode.ACTION_BAR) {
            hideOnEntityThread(player);
            String template = snapshot.infinite()
                    ? settings.actionBarInfiniteFormat()
                    : (snapshot.freeZone() ? settings.actionBarFreeFormat() : settings.actionBarFormat());
            if (!template.isBlank()) {
                Component text = renderTemplate(template, formatted, dailyStr, extraStr, totalStr, maxStr, percent, zoneStr);
                player.sendActionBar(text);
            }
            return;
        }

        // BOSS_BAR 模式：原地更新标题、进度与颜色，避免闪屏
        String template = snapshot.infinite()
                ? settings.bossBarInfiniteFormat()
                : (snapshot.freeZone() ? settings.bossBarFreeFormat() : settings.bossBarFormat());
        Component title = renderTemplate(template, formatted, dailyStr, extraStr, totalStr, maxStr, percent, zoneStr);
        float progress = computeProgress(snapshot);
        BossBar.Color color = resolveColor(snapshot, percent, settings);

        UUID uuid = player.getUniqueId();
        BossBar existing = activeBossBars.get(uuid);
        if (existing == null) {
            BossBar created = BossBar.bossBar(title, progress, color, settings.bossBarOverlay());
            activeBossBars.put(uuid, created);
            player.showBossBar(created);
        } else {
            existing.name(title);
            existing.progress(progress);
            existing.color(color);
            existing.overlay(settings.bossBarOverlay());
        }
    }

    /**
     * 在玩家实体线程隐藏并注销其 BossBar。
     */
    public void hideOnEntityThread(@NotNull Player player) {
        BossBar bar = activeBossBars.remove(player.getUniqueId());
        if (bar != null) {
            try {
                player.hideBossBar(bar);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 玩家离线时仅移除内存引用。
     */
    public void forget(@NotNull UUID playerUuid) {
        activeBossBars.remove(playerUuid);
    }

    /**
     * 模块停用时通过插件级 {@link UniversalScheduler} 安全清理全部在线玩家 BossBar
     * （不依赖 {@code ModuleContext}，避免停用回收中途被取消）。
     */
    public void clearAllOnDisable(@NotNull Plugin plugin, @NotNull UniversalScheduler scheduler) {
        Map<UUID, BossBar> snapshot = Map.copyOf(activeBossBars);
        activeBossBars.clear();
        for (Map.Entry<UUID, BossBar> entry : snapshot.entrySet()) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player == null || !player.isOnline()) {
                continue;
            }
            BossBar bar = entry.getValue();
            Runnable hideTask = () -> {
                if (player.isOnline()) {
                    try {
                        player.hideBossBar(bar);
                    } catch (Throwable ignored) {
                    }
                }
            };
            if (plugin.isEnabled()) {
                try {
                    scheduler.runTask(player, hideTask);
                    continue;
                } catch (IllegalStateException ignored) {
                }
            }
            if (!scheduler.isFolia()) {
                hideTask.run();
            }
        }
    }

    private static float computeProgress(@NotNull RenderSnapshot snapshot) {
        if (snapshot.infinite() || snapshot.freeZone()) {
            return 1.0f;
        }
        double total = Math.max(0.0, snapshot.totalEnergy());
        if (total <= 1e-9) {
            return 0.0f;
        }
        if (snapshot.dailyCapacity() <= 1e-9) {
            return 1.0f;
        }
        return (float) Math.max(0.0, Math.min(1.0, total / snapshot.dailyCapacity()));
    }

    @NotNull
    private static BossBar.Color resolveColor(
            @NotNull RenderSnapshot snapshot,
            int percent,
            @NotNull FlightConfig.DisplaySettings settings
    ) {
        if (snapshot.infinite()) {
            return settings.infiniteColor();
        }
        if (snapshot.freeZone()) {
            return settings.freeColor();
        }
        if (percent <= settings.criticalThresholdPercent()) {
            return settings.criticalColor();
        }
        if (percent <= settings.lowThresholdPercent()) {
            return settings.lowColor();
        }
        return settings.normalColor();
    }

    @NotNull
    private static Component renderTemplate(
            @NotNull String template,
            @NotNull String formatted,
            @NotNull String daily,
            @NotNull String extra,
            @NotNull String total,
            @NotNull String max,
            int percent,
            @NotNull String zone
    ) {
        String replaced = template
                .replace("{formatted}", "{0}")
                .replace("{daily}", "{1}")
                .replace("{extra}", "{2}")
                .replace("{energy}", "{3}")
                .replace("{max}", "{4}")
                .replace("{percent}", "{5}")
                .replace("{zone}", "{6}");
        return ComponentFormatter.format(replaced, formatted, daily, extra, total, max, percent, zone);
    }
}
