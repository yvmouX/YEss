package cn.yvmou.yess.module.world;

import cn.yvmou.yess.core.ServerLocation;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * 全网世界目录单条世界信息（本地或远端子服世界）。
 */
public record WorldCatalogEntry(
        @NotNull String server,
        @NotNull String world,
        @Nullable String alias,
        @NotNull String displayName,
        @NotNull String description,
        @Nullable String iconName,
        @NotNull String environment,
        @Nullable ServerLocation defaultSpawn,
        int playerCount,
        boolean requirePermission,
        boolean hidden,
        boolean local,
        long updatedAt
) {
    public WorldCatalogEntry {
        Objects.requireNonNull(server, "server must not be null");
        Objects.requireNonNull(world, "world must not be null");
        displayName = (displayName == null || displayName.isBlank())
                ? ((alias != null && !alias.isBlank()) ? alias : world)
                : displayName;
        description = description == null ? "" : description;
        environment = (environment == null || environment.isBlank()) ? "UNKNOWN" : environment;
        playerCount = Math.max(0, playerCount);
    }

    @NotNull
    public String serverWorldKey() {
        return server + ":" + world;
    }

    /**
     * 用于命令跳转的目标字符串：优先返回便捷别名，否则本地返回 world 名、跨服返回 {@code server:world}。
     */
    @NotNull
    public String commandTarget() {
        if (alias != null && !alias.isBlank()) {
            return alias;
        }
        return local ? world : serverWorldKey();
    }

    @NotNull
    public WorldCatalogEntry withDefaultSpawn(@Nullable ServerLocation newSpawn, long newUpdatedAt) {
        return new WorldCatalogEntry(
                server, world, alias, displayName, description, iconName, environment,
                newSpawn, playerCount, requirePermission, hidden, local, newUpdatedAt
        );
    }

    @NotNull
    public JsonObject toJsonObject() {
        JsonObject obj = new JsonObject();
        obj.addProperty("server", server);
        obj.addProperty("world", world);
        if (alias != null && !alias.isBlank()) {
            obj.addProperty("alias", alias);
        }
        obj.addProperty("displayName", displayName);
        if (!description.isEmpty()) {
            obj.addProperty("description", description);
        }
        if (iconName != null && !iconName.isBlank()) {
            obj.addProperty("icon", iconName);
        }
        obj.addProperty("environment", environment);
        if (defaultSpawn != null) {
            obj.add("spawn", defaultSpawn.toJsonObject());
        }
        obj.addProperty("playerCount", playerCount);
        obj.addProperty("requirePermission", requirePermission);
        obj.addProperty("hidden", hidden);
        return obj;
    }

    @Nullable
    public static WorldCatalogEntry fromJsonObject(@NotNull JsonObject obj, @NotNull String fallbackServer, long nowMillis) {
        String server = readString(obj, "server", fallbackServer);
        String world = readString(obj, "world", "");
        if (server.isBlank() || world.isBlank()) {
            return null;
        }
        String alias = trimToNull(readString(obj, "alias", null));
        String displayName = readString(obj, "displayName", alias != null ? alias : world);
        String description = readString(obj, "description", "");
        String icon = trimToNull(readString(obj, "icon", null));
        String env = readString(obj, "environment", "UNKNOWN");
        ServerLocation spawn = null;
        JsonElement spawnEl = obj.get("spawn");
        if (spawnEl != null && spawnEl.isJsonObject()) {
            try {
                spawn = ServerLocation.fromJsonObject(spawnEl.getAsJsonObject());
            } catch (Exception ignored) {
            }
        }
        int players = obj.has("playerCount") && !obj.get("playerCount").isJsonNull()
                ? Math.max(0, obj.get("playerCount").getAsInt())
                : 0;
        boolean reqPerm = obj.has("requirePermission") && !obj.get("requirePermission").isJsonNull()
                && obj.get("requirePermission").getAsBoolean();
        boolean hidden = obj.has("hidden") && !obj.get("hidden").isJsonNull()
                && obj.get("hidden").getAsBoolean();

        return new WorldCatalogEntry(
                server, world, alias, displayName, description, icon, env,
                spawn, players, reqPerm, hidden, false, nowMillis
        );
    }

    @Nullable
    private static String readString(JsonObject obj, String key, @Nullable String fallback) {
        if (!obj.has(key) || obj.get(key).isJsonNull()) {
            return fallback;
        }
        return obj.get(key).getAsString();
    }

    @Nullable
    private static String trimToNull(@Nullable String s) {
        if (s == null) return null;
        String t = s.trim();
        return t.isEmpty() ? null : t;
    }
}
