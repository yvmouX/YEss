package cn.yvmou.yess.sync;

import cn.yvmou.yess.core.ServerLocation;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;
import java.util.UUID;

/**
 * 跨服通用 JSON 消息信封。
 * <p>
 * 按 {@code module} + {@code action} 双级路由，支持全网广播（{@code targetServer == null}）
 * 或单节点定向投递（{@code targetServer != null}）。使用服务端内置 Gson 序列化，无额外依赖。
 * </p>
 */
public final class CrossServerMessage {

    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final String id;
    private final String sourceServer;
    private final String targetServer;
    private final String module;
    private final String action;
    private final JsonObject payload;
    private final long timestamp;

    private CrossServerMessage(
            @NotNull String id,
            @NotNull String sourceServer,
            @Nullable String targetServer,
            @NotNull String module,
            @NotNull String action,
            @NotNull JsonObject payload,
            long timestamp
    ) {
        this.id = Objects.requireNonNull(id, "id must not be null");
        this.sourceServer = Objects.requireNonNull(sourceServer, "sourceServer must not be null");
        this.targetServer = (targetServer == null || targetServer.isBlank()) ? null : targetServer;
        this.module = Objects.requireNonNull(module, "module must not be null");
        this.action = Objects.requireNonNull(action, "action must not be null");
        this.payload = payload.deepCopy();
        this.timestamp = timestamp;
    }

    @NotNull
    public static Builder builder(@NotNull String sourceServer, @NotNull String module, @NotNull String action) {
        return new Builder(sourceServer, module, action);
    }

    @NotNull
    public String id() {
        return id;
    }

    @NotNull
    public String sourceServer() {
        return sourceServer;
    }

    @Nullable
    public String targetServer() {
        return targetServer;
    }

    public boolean isBroadcast() {
        return targetServer == null;
    }

    public boolean isAddressedTo(@NotNull String serverId) {
        return targetServer == null || targetServer.equalsIgnoreCase(serverId);
    }

    @NotNull
    public String module() {
        return module;
    }

    @NotNull
    public String action() {
        return action;
    }

    /**
     * 返回 payload 的防御性拷贝，避免多订阅者互相修改。
     */
    @NotNull
    public JsonObject payload() {
        return payload.deepCopy();
    }

    public long timestamp() {
        return timestamp;
    }

    // ==================== 便捷读取方法 ====================

    public boolean has(@NotNull String key) {
        return payload.has(key) && !payload.get(key).isJsonNull();
    }

    @Nullable
    public String getString(@NotNull String key) {
        return has(key) ? payload.get(key).getAsString() : null;
    }

    @NotNull
    public String getString(@NotNull String key, @NotNull String defaultValue) {
        String val = getString(key);
        return val != null ? val : defaultValue;
    }

    public int getInt(@NotNull String key, int defaultValue) {
        return has(key) ? payload.get(key).getAsInt() : defaultValue;
    }

    public long getLong(@NotNull String key, long defaultValue) {
        return has(key) ? payload.get(key).getAsLong() : defaultValue;
    }

    public double getDouble(@NotNull String key, double defaultValue) {
        return has(key) ? payload.get(key).getAsDouble() : defaultValue;
    }

    public boolean getBoolean(@NotNull String key, boolean defaultValue) {
        return has(key) ? payload.get(key).getAsBoolean() : defaultValue;
    }

    @Nullable
    public UUID getUuid(@NotNull String key) {
        String raw = getString(key);
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    @Nullable
    public ServerLocation getLocation(@NotNull String key) {
        if (!has(key)) {
            return null;
        }
        JsonElement el = payload.get(key);
        if (!el.isJsonObject()) {
            return null;
        }
        return ServerLocation.fromJsonObject(el.getAsJsonObject());
    }

    @Nullable
    public JsonObject getObject(@NotNull String key) {
        if (!has(key)) {
            return null;
        }
        JsonElement el = payload.get(key);
        return el.isJsonObject() ? el.getAsJsonObject().deepCopy() : null;
    }

    // ==================== JSON 序列化 / 反序列化 ====================

    @NotNull
    public String toJson() {
        JsonObject root = new JsonObject();
        root.addProperty("id", id);
        root.addProperty("sourceServer", sourceServer);
        if (targetServer != null) {
            root.addProperty("targetServer", targetServer);
        }
        root.addProperty("module", module);
        root.addProperty("action", action);
        root.add("payload", payload);
        root.addProperty("timestamp", timestamp);
        return GSON.toJson(root);
    }

    @NotNull
    public static CrossServerMessage fromJson(@NotNull String json) {
        JsonElement parsed = JsonParser.parseString(json);
        if (!parsed.isJsonObject()) {
            throw new IllegalArgumentException("CrossServerMessage JSON must be an object");
        }
        JsonObject root = parsed.getAsJsonObject();
        String id = root.has("id") && !root.get("id").isJsonNull()
                ? root.get("id").getAsString()
                : UUID.randomUUID().toString();
        String sourceServer = requireNonEmptyString(root, "sourceServer");
        String targetServer = root.has("targetServer") && !root.get("targetServer").isJsonNull()
                ? root.get("targetServer").getAsString()
                : null;
        String module = requireNonEmptyString(root, "module");
        String action = requireNonEmptyString(root, "action");
        JsonObject payload = root.has("payload") && root.get("payload").isJsonObject()
                ? root.getAsJsonObject("payload")
                : new JsonObject();
        long timestamp = root.has("timestamp") && !root.get("timestamp").isJsonNull()
                ? root.get("timestamp").getAsLong()
                : System.currentTimeMillis();
        return new CrossServerMessage(id, sourceServer, targetServer, module, action, payload, timestamp);
    }

    private static String requireNonEmptyString(JsonObject obj, String field) {
        if (!obj.has(field) || obj.get(field).isJsonNull()) {
            throw new IllegalArgumentException("Missing required field: " + field);
        }
        String value = obj.get(field).getAsString();
        if (value.isBlank()) {
            throw new IllegalArgumentException("Blank required field: " + field);
        }
        return value;
    }

    @Override
    public String toString() {
        return "CrossServerMessage{id='" + id + "', source='" + sourceServer + "', target='" + targetServer
                + "', module='" + module + "', action='" + action + "', ts=" + timestamp + "}";
    }

    public static final class Builder {
        private String id = UUID.randomUUID().toString();
        private final String sourceServer;
        private String targetServer;
        private final String module;
        private final String action;
        private final JsonObject payload = new JsonObject();
        private long timestamp = System.currentTimeMillis();

        private Builder(@NotNull String sourceServer, @NotNull String module, @NotNull String action) {
            this.sourceServer = Objects.requireNonNull(sourceServer, "sourceServer must not be null");
            this.module = Objects.requireNonNull(module, "module must not be null");
            this.action = Objects.requireNonNull(action, "action must not be null");
        }

        @NotNull
        public Builder id(@NotNull String id) {
            this.id = Objects.requireNonNull(id);
            return this;
        }

        @NotNull
        public Builder targetServer(@Nullable String targetServer) {
            this.targetServer = targetServer;
            return this;
        }

        @NotNull
        public Builder timestamp(long timestamp) {
            this.timestamp = timestamp;
            return this;
        }

        @NotNull
        public Builder put(@NotNull String key, @Nullable String value) {
            if (value == null) {
                payload.remove(key);
            } else {
                payload.addProperty(key, value);
            }
            return this;
        }

        @NotNull
        public Builder put(@NotNull String key, @Nullable Number value) {
            if (value == null) {
                payload.remove(key);
            } else {
                payload.addProperty(key, value);
            }
            return this;
        }

        @NotNull
        public Builder put(@NotNull String key, boolean value) {
            payload.addProperty(key, value);
            return this;
        }

        @NotNull
        public Builder put(@NotNull String key, @Nullable UUID value) {
            return put(key, value == null ? null : value.toString());
        }

        @NotNull
        public Builder put(@NotNull String key, @Nullable ServerLocation value) {
            if (value == null) {
                payload.remove(key);
            } else {
                payload.add(key, value.toJsonObject());
            }
            return this;
        }

        @NotNull
        public Builder put(@NotNull String key, @Nullable JsonElement value) {
            if (value == null) {
                payload.remove(key);
            } else {
                payload.add(key, value.deepCopy());
            }
            return this;
        }

        @NotNull
        public Builder payload(@Nullable JsonObject source) {
            if (source != null) {
                for (String key : source.keySet()) {
                    payload.add(key, source.get(key).deepCopy());
                }
            }
            return this;
        }

        @NotNull
        public CrossServerMessage build() {
            return new CrossServerMessage(id, sourceServer, targetServer, module, action, payload, timestamp);
        }
    }
}
