package cn.yvmou.yess.module.portalregion;

import cn.yvmou.yess.core.ServerLocation;
import org.bukkit.Location;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 命名 AABB 区域传送门定义（不可变、自动规范化 min/max 边界，便于高频移动事件零分配判定）。
 */
public final class PortalRegion {

    private final String id;
    private final boolean enabled;
    private final String world;
    private final int minX;
    private final int minY;
    private final int minZ;
    private final int maxX;
    private final int maxY;
    private final int maxZ;
    private final PortalActionType actionType;
    private final String target;
    private final List<String> commands;
    @Nullable
    private final ServerLocation destination;
    private final int cooldownSeconds;
    @Nullable
    private final String permission;
    @Nullable
    private final String message;

    public PortalRegion(
            @NotNull String id,
            boolean enabled,
            @NotNull String world,
            int x1,
            int y1,
            int z1,
            int x2,
            int y2,
            int z2,
            @NotNull PortalActionType actionType,
            @Nullable String target,
            @Nullable List<String> commands,
            @Nullable ServerLocation destination,
            int cooldownSeconds,
            @Nullable String permission,
            @Nullable String message
    ) {
        this.id = Objects.requireNonNull(id, "id must not be null").trim();
        this.enabled = enabled;
        this.world = Objects.requireNonNull(world, "world must not be null").trim();
        this.minX = Math.min(x1, x2);
        this.minY = Math.min(y1, y2);
        this.minZ = Math.min(z1, z2);
        this.maxX = Math.max(x1, x2);
        this.maxY = Math.max(y1, y2);
        this.maxZ = Math.max(z1, z2);
        this.actionType = Objects.requireNonNull(actionType, "actionType must not be null");
        this.target = target == null ? "" : target.trim();
        this.commands = commands == null ? List.of() : Collections.unmodifiableList(List.copyOf(commands));
        this.destination = destination;
        this.cooldownSeconds = Math.max(0, cooldownSeconds);
        this.permission = (permission == null || permission.isBlank()) ? null : permission.trim();
        this.message = (message == null || message.isBlank()) ? null : message;
    }

    @NotNull
    public String id() {
        return id;
    }

    public boolean enabled() {
        return enabled;
    }

    @NotNull
    public String world() {
        return world;
    }

    public int minX() {
        return minX;
    }

    public int minY() {
        return minY;
    }

    public int minZ() {
        return minZ;
    }

    public int maxX() {
        return maxX;
    }

    public int maxY() {
        return maxY;
    }

    public int maxZ() {
        return maxZ;
    }

    @NotNull
    public PortalActionType actionType() {
        return actionType;
    }

    @NotNull
    public String target() {
        return target;
    }

    @NotNull
    public List<String> commands() {
        return commands;
    }

    @Nullable
    public ServerLocation destination() {
        return destination;
    }

    public int cooldownSeconds() {
        return cooldownSeconds;
    }

    @Nullable
    public String permission() {
        return permission;
    }

    @Nullable
    public String message() {
        return message;
    }

    /**
     * 在已按世界名索引的前提下执行 O(1) 整数 AABB 判定（零对象分配）。
     */
    public boolean containsBlock(int bx, int by, int bz) {
        return bx >= minX && bx <= maxX
                && by >= minY && by <= maxY
                && bz >= minZ && bz <= maxZ;
    }

    public boolean containsBlock(@Nullable String worldName, int bx, int by, int bz) {
        return worldName != null && world.equalsIgnoreCase(worldName) && containsBlock(bx, by, bz);
    }

    public boolean containsLocation(@Nullable Location location) {
        if (location == null || location.getWorld() == null) {
            return false;
        }
        return containsBlock(location.getWorld().getName(), location.getBlockX(), location.getBlockY(), location.getBlockZ());
    }
}
