package cn.yvmou.yess.module.portalregion;

import org.bukkit.PortalType;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * 原版维度传送门分世界禁用规则（支持下界门、末地门、末地折跃门独立配置与 {@code "*"} 全世界通配）。
 */
public final class VanillaPortalRules {

    public enum VanillaPortalType {
        NETHER("nether", "yess.portal.bypass.nether", "vanilla-blocked-nether"),
        END("end", "yess.portal.bypass.end", "vanilla-blocked-end"),
        END_GATEWAY("end-gateway", "yess.portal.bypass.end-gateway", "vanilla-blocked-end-gateway");

        private final String configKey;
        private final String bypassPermission;
        private final String blockedMessageKey;

        VanillaPortalType(String configKey, String bypassPermission, String blockedMessageKey) {
            this.configKey = configKey;
            this.bypassPermission = bypassPermission;
            this.blockedMessageKey = blockedMessageKey;
        }

        @NotNull
        public String configKey() {
            return configKey;
        }

        @NotNull
        public String bypassPermission() {
            return bypassPermission;
        }

        @NotNull
        public String blockedMessageKey() {
            return blockedMessageKey;
        }

        @NotNull
        public static Optional<VanillaPortalType> fromTeleportCause(@Nullable PlayerTeleportEvent.TeleportCause cause) {
            if (cause == null) {
                return Optional.empty();
            }
            return switch (cause) {
                case NETHER_PORTAL -> Optional.of(NETHER);
                case END_PORTAL -> Optional.of(END);
                case END_GATEWAY -> Optional.of(END_GATEWAY);
                default -> Optional.empty();
            };
        }

        @NotNull
        public static Optional<VanillaPortalType> fromPortalType(@Nullable PortalType type) {
            if (type == null) {
                return Optional.empty();
            }
            return switch (type) {
                case NETHER -> Optional.of(NETHER);
                case ENDER -> Optional.of(END);
                case END_GATEWAY -> Optional.of(END_GATEWAY);
                default -> Optional.empty();
            };
        }
    }

    private final boolean enabled;
    private final int notifyCooldownSeconds;
    private final boolean blockNonPlayerEntities;
    private final Map<VanillaPortalType, Set<String>> disabledWorlds;

    public VanillaPortalRules(
            boolean enabled,
            int notifyCooldownSeconds,
            boolean blockNonPlayerEntities,
            @NotNull Map<VanillaPortalType, List<String>> rawDisabledWorlds
    ) {
        this.enabled = enabled;
        this.notifyCooldownSeconds = Math.max(0, notifyCooldownSeconds);
        this.blockNonPlayerEntities = blockNonPlayerEntities;

        Map<VanillaPortalType, Set<String>> map = new EnumMap<>(VanillaPortalType.class);
        for (VanillaPortalType type : VanillaPortalType.values()) {
            List<String> list = rawDisabledWorlds.getOrDefault(type, List.of());
            Set<String> normalized = new HashSet<>();
            for (String w : list) {
                if (w != null && !w.isBlank()) {
                    normalized.add(w.trim().toLowerCase(Locale.ROOT));
                }
            }
            map.put(type, Collections.unmodifiableSet(normalized));
        }
        this.disabledWorlds = Collections.unmodifiableMap(map);
    }

    @NotNull
    public static VanillaPortalRules empty() {
        return new VanillaPortalRules(true, 3, false, Map.of());
    }

    public boolean enabled() {
        return enabled;
    }

    public int notifyCooldownSeconds() {
        return notifyCooldownSeconds;
    }

    public boolean blockNonPlayerEntities() {
        return blockNonPlayerEntities;
    }

    public boolean isDisabled(@NotNull VanillaPortalType type, @Nullable String worldName) {
        if (!enabled || worldName == null || worldName.isBlank()) {
            return false;
        }
        Set<String> set = disabledWorlds.get(type);
        if (set == null || set.isEmpty()) {
            return false;
        }
        return set.contains("*") || set.contains(worldName.toLowerCase(Locale.ROOT));
    }

    @NotNull
    public Set<String> disabledWorlds(@NotNull VanillaPortalType type) {
        return disabledWorlds.getOrDefault(type, Set.of());
    }
}
