package cn.yvmou.yess.module.kit;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * 跨服礼包定义（不可变值对象）。
 *
 * @param name            规范化小写礼包 ID
 * @param displayName     展示名称（支持 MiniMessage）
 * @param permission      可选自定义领取权限节点（可为空）
 * @param cooldownSeconds 领取冷却时间（秒，{@code 0} 表示无冷却）
 * @param maxClaims       每名玩家最大领取次数（{@code <= 0} 表示无限制）
 * @param firstJoin       是否首次入服自动发放
 * @param autoEquip       发放时是否自动穿戴可装备物品（盔甲 / 鞘翅 / 可选副手）
 * @param itemsBlob       Base64 编码的物品序列化数据
 * @param updatedAt       最近更新时间戳（毫秒）
 */
public record KitDefinition(
        @NotNull String name,
        @NotNull String displayName,
        @Nullable String permission,
        long cooldownSeconds,
        int maxClaims,
        boolean firstJoin,
        boolean autoEquip,
        @NotNull String itemsBlob,
        long updatedAt
) {

    private static final Pattern VALID_NAME_PATTERN = Pattern.compile("^[a-zA-Z0-9_-]{1,48}$");

    public KitDefinition {
        name = normalizeName(Objects.requireNonNull(name, "name must not be null"));
        displayName = (displayName == null || displayName.isBlank()) ? name : displayName;
        permission = (permission == null || permission.isBlank()) ? null : permission.trim();
        cooldownSeconds = Math.max(0L, cooldownSeconds);
        maxClaims = Math.max(0, maxClaims);
        itemsBlob = itemsBlob == null ? "" : itemsBlob;
    }

    @NotNull
    public static String normalizeName(@NotNull String raw) {
        return raw.trim().toLowerCase(Locale.ROOT);
    }

    public static boolean isValidName(@Nullable String raw) {
        return raw != null && VALID_NAME_PATTERN.matcher(raw.trim()).matches();
    }

    @NotNull
    public KitDefinition withItemsBlob(@NotNull String newBlob, long nowMillis) {
        return new KitDefinition(name, displayName, permission, cooldownSeconds, maxClaims, firstJoin, autoEquip, newBlob, nowMillis);
    }

    @NotNull
    public KitDefinition withCooldownSeconds(long newCooldownSeconds, long nowMillis) {
        return new KitDefinition(name, displayName, permission, newCooldownSeconds, maxClaims, firstJoin, autoEquip, itemsBlob, nowMillis);
    }

    @NotNull
    public KitDefinition withMaxClaims(int newMaxClaims, long nowMillis) {
        return new KitDefinition(name, displayName, permission, cooldownSeconds, newMaxClaims, firstJoin, autoEquip, itemsBlob, nowMillis);
    }

    @NotNull
    public KitDefinition withFirstJoin(boolean newFirstJoin, long nowMillis) {
        return new KitDefinition(name, displayName, permission, cooldownSeconds, maxClaims, newFirstJoin, autoEquip, itemsBlob, nowMillis);
    }

    @NotNull
    public KitDefinition withAutoEquip(boolean newAutoEquip, long nowMillis) {
        return new KitDefinition(name, displayName, permission, cooldownSeconds, maxClaims, firstJoin, newAutoEquip, itemsBlob, nowMillis);
    }
}
