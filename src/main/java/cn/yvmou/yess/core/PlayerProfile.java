package cn.yvmou.yess.core;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * 玩家核心持久化档案（不可变值对象）。
 *
 * @param uuid            玩家 UUID
 * @param name            玩家最近一次已知名称
 * @param firstJoin       首次入服时间戳（毫秒）
 * @param lastSeen        最近活跃/离线时间戳（毫秒）
 * @param lastServer      最近所在服务器 ID
 * @param playtimeSeconds 累计在线游玩时长（秒）
 * @param lastIp          最近一次登录 IP（可为空）
 */
public record PlayerProfile(
        @NotNull UUID uuid,
        @NotNull String name,
        long firstJoin,
        long lastSeen,
        @NotNull String lastServer,
        long playtimeSeconds,
        @Nullable String lastIp
) {
    public PlayerProfile {
        Objects.requireNonNull(uuid, "uuid must not be null");
        Objects.requireNonNull(name, "name must not be null");
        Objects.requireNonNull(lastServer, "lastServer must not be null");
        if (playtimeSeconds < 0) {
            playtimeSeconds = 0;
        }
    }

    @NotNull
    public PlayerProfile withLogin(@NotNull String newName, long nowMillis, @NotNull String serverId, @Nullable String ip) {
        return new PlayerProfile(
                uuid,
                newName,
                firstJoin > 0 ? firstJoin : nowMillis,
                nowMillis,
                serverId,
                playtimeSeconds,
                ip != null ? ip : lastIp
        );
    }

    @NotNull
    public PlayerProfile withAddedPlaytime(long deltaSeconds, long nowMillis, @NotNull String serverId) {
        long safeDelta = Math.max(0L, deltaSeconds);
        return new PlayerProfile(
                uuid,
                name,
                firstJoin,
                Math.max(lastSeen, nowMillis),
                serverId,
                playtimeSeconds + safeDelta,
                lastIp
        );
    }

    /**
     * 将累计游玩时长格式化为易读字符串（例如 {@code 12h 34m} 或 {@code 3d 4h 15m}）。
     */
    @NotNull
    public static String formatPlaytime(long totalSeconds) {
        long sec = Math.max(0L, totalSeconds);
        long days = sec / 86400;
        long hours = (sec % 86400) / 3600;
        long minutes = (sec % 3600) / 60;
        long seconds = sec % 60;
        StringBuilder sb = new StringBuilder();
        if (days > 0) sb.append(days).append("d ");
        if (hours > 0 || days > 0) sb.append(hours).append("h ");
        if (minutes > 0 || hours > 0 || days > 0) sb.append(minutes).append("m");
        else sb.append(seconds).append("s");
        return sb.toString().trim();
    }

    @NotNull
    public String formattedPlaytime() {
        return formatPlaytime(playtimeSeconds);
    }
}
