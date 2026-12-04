package cn.yvmou.yess.sync;

import org.jetbrains.annotations.NotNull;

import java.util.Objects;
import java.util.UUID;

/**
 * 全网在线玩家快照（由 {@link NetworkPlayerTracker} 维护）。
 */
public record NetworkPlayer(
        @NotNull UUID uuid,
        @NotNull String name,
        @NotNull String server,
        long lastUpdated
) {
    public NetworkPlayer {
        Objects.requireNonNull(uuid, "uuid must not be null");
        Objects.requireNonNull(name, "name must not be null");
        Objects.requireNonNull(server, "server must not be null");
    }
}
