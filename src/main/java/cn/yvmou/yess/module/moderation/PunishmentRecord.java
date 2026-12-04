package cn.yvmou.yess.module.moderation;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * 跨服处罚数据库记录模型（对应 {@code {prefix}punishments} 表）。
 *
 * @param id         自增主键
 * @param type       处罚类型（BAN/MUTE/WARN/KICK）
 * @param targetUuid 被处罚玩家 UUID（完整支持离线玩家）
 * @param targetName 被处罚玩家名称快照
 * @param actorUuid  执行者 UUID（控制台为 {@code null}）
 * @param actorName  执行者名称
 * @param reason     处罚原因
 * @param createdAt  创建时间戳（毫秒）
 * @param expiresAt  到期时间戳（毫秒，{@code -1} 表示永久或瞬时记录）
 * @param active     当前是否有效
 * @param revokedBy  撤销者（可为空）
 * @param revokedAt  撤销时间戳（可为空）
 */
public record PunishmentRecord(
        long id,
        @NotNull PunishmentType type,
        @NotNull UUID targetUuid,
        @NotNull String targetName,
        @Nullable UUID actorUuid,
        @NotNull String actorName,
        @NotNull String reason,
        long createdAt,
        long expiresAt,
        boolean active,
        @Nullable String revokedBy,
        @Nullable Long revokedAt
) {
    public PunishmentRecord {
        Objects.requireNonNull(type, "type must not be null");
        Objects.requireNonNull(targetUuid, "targetUuid must not be null");
        Objects.requireNonNull(targetName, "targetName must not be null");
        Objects.requireNonNull(actorName, "actorName must not be null");
        reason = reason == null ? "" : reason;
    }

    public boolean isPermanent() {
        return expiresAt < 0L;
    }

    public boolean isExpired(long nowMillis) {
        return expiresAt > 0L && nowMillis >= expiresAt;
    }

    public boolean isEffective(long nowMillis) {
        return active && !isExpired(nowMillis);
    }

    @NotNull
    public String statusLabel(long nowMillis) {
        if (type == PunishmentType.KICK) {
            return "已执行";
        }
        if (type == PunishmentType.WARN) {
            return active ? "已记录" : "已撤销";
        }
        if (!active) {
            return "EXPIRED".equals(revokedBy) ? "已过期" : "已撤销";
        }
        if (isExpired(nowMillis)) {
            return "已过期";
        }
        return "生效中";
    }
}
