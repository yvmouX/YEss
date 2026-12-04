package cn.yvmou.yess.core;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Objects;

/**
 * 跨服位置值对象（不可变，线程安全）。
 *
 * @param server 所属服务器 ID（与 config.yml 的 server-id 及代理端 server 名一致）
 * @param world  世界名称
 * @param x      X 坐标
 * @param y      Y 坐标
 * @param z      Z 坐标
 * @param yaw    水平偏航角
 * @param pitch  垂直俯仰角
 */
public record ServerLocation(
        @NotNull String server,
        @NotNull String world,
        double x,
        double y,
        double z,
        float yaw,
        float pitch
) {
    private static final Gson GSON = new Gson();

    public ServerLocation {
        Objects.requireNonNull(server, "server must not be null");
        Objects.requireNonNull(world, "world must not be null");
        if (server.isBlank()) {
            throw new IllegalArgumentException("server must not be blank");
        }
        if (world.isBlank()) {
            throw new IllegalArgumentException("world must not be blank");
        }
    }

    @NotNull
    public static ServerLocation fromBukkit(@NotNull String server, @NotNull Location loc) {
        Objects.requireNonNull(loc, "location must not be null");
        World w = loc.getWorld();
        if (w == null) {
            throw new IllegalArgumentException("Location world must not be null");
        }
        return new ServerLocation(server, w.getName(), loc.getX(), loc.getY(), loc.getZ(), loc.getYaw(), loc.getPitch());
    }

    /**
     * 将坐标转换为当前服务器的 Bukkit {@link Location}；若目标世界未加载则返回 {@code null}。
     */
    @Nullable
    public Location toBukkitLocation() {
        World w = Bukkit.getWorld(world);
        if (w == null) {
            return null;
        }
        return new Location(w, x, y, z, yaw, pitch);
    }

    public boolean isSameServer(@NotNull String currentServerId) {
        return server.equalsIgnoreCase(currentServerId);
    }

    public boolean isSameWorld(@NotNull ServerLocation other) {
        return server.equalsIgnoreCase(other.server) && world.equals(other.world);
    }

    public double distanceSquared(@NotNull ServerLocation other) {
        if (!isSameWorld(other)) {
            return Double.POSITIVE_INFINITY;
        }
        double dx = this.x - other.x;
        double dy = this.y - other.y;
        double dz = this.z - other.z;
        return dx * dx + dy * dy + dz * dz;
    }

    @NotNull
    public ServerLocation withServer(@NotNull String newServer) {
        return new ServerLocation(newServer, world, x, y, z, yaw, pitch);
    }

    @NotNull
    public ServerLocation centeredBlock() {
        return new ServerLocation(server, world, Math.floor(x) + 0.5, y, Math.floor(z) + 0.5, yaw, pitch);
    }

    @NotNull
    public String formatCoords() {
        return String.format(Locale.ROOT, "%s:%s (%.1f, %.1f, %.1f)", server, world, x, y, z);
    }

    @NotNull
    public JsonObject toJsonObject() {
        JsonObject obj = new JsonObject();
        obj.addProperty("server", server);
        obj.addProperty("world", world);
        obj.addProperty("x", x);
        obj.addProperty("y", y);
        obj.addProperty("z", z);
        obj.addProperty("yaw", yaw);
        obj.addProperty("pitch", pitch);
        return obj;
    }

    @NotNull
    public static ServerLocation fromJsonObject(@NotNull JsonObject obj) {
        return new ServerLocation(
                obj.get("server").getAsString(),
                obj.get("world").getAsString(),
                obj.get("x").getAsDouble(),
                obj.get("y").getAsDouble(),
                obj.get("z").getAsDouble(),
                obj.has("yaw") ? obj.get("yaw").getAsFloat() : 0f,
                obj.has("pitch") ? obj.get("pitch").getAsFloat() : 0f
        );
    }

    @NotNull
    public String toJson() {
        return GSON.toJson(toJsonObject());
    }

    @NotNull
    public static ServerLocation fromJson(@NotNull String json) {
        JsonObject obj = GSON.fromJson(json, JsonObject.class);
        if (obj == null) {
            throw new IllegalArgumentException("Invalid ServerLocation JSON");
        }
        return fromJsonObject(obj);
    }
}
