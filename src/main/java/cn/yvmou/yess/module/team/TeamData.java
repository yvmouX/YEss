package cn.yvmou.yess.module.team;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 基于独立 {@code team_id} UUID 主键的小队不可变快照。
 */
public record TeamData(
        @NotNull UUID teamId,
        @NotNull String name,
        @NotNull UUID leaderUuid,
        boolean friendlyFire,
        long createdAt,
        @NotNull Map<UUID, TeamMember> members
) {
    public TeamData {
        Objects.requireNonNull(teamId, "teamId must not be null");
        Objects.requireNonNull(name, "name must not be null");
        Objects.requireNonNull(leaderUuid, "leaderUuid must not be null");
        Objects.requireNonNull(members, "members must not be null");
        members = Collections.unmodifiableMap(new LinkedHashMap<>(members));
    }

    public int size() {
        return members.size();
    }

    public boolean hasMember(@NotNull UUID playerUuid) {
        return members.containsKey(playerUuid);
    }

    public boolean isLeader(@NotNull UUID playerUuid) {
        return leaderUuid.equals(playerUuid);
    }

    @Nullable
    public TeamRole roleOf(@NotNull UUID playerUuid) {
        TeamMember member = members.get(playerUuid);
        return member == null ? null : member.role();
    }

    @NotNull
    public JsonObject toJson() {
        JsonObject root = new JsonObject();
        root.addProperty("teamId", teamId.toString());
        root.addProperty("name", name);
        root.addProperty("leaderUuid", leaderUuid.toString());
        root.addProperty("friendlyFire", friendlyFire);
        root.addProperty("createdAt", createdAt);
        JsonArray arr = new JsonArray();
        for (TeamMember m : members.values()) {
            JsonObject item = new JsonObject();
            item.addProperty("playerUuid", m.playerUuid().toString());
            item.addProperty("role", m.role().dbValue());
            item.addProperty("joinedAt", m.joinedAt());
            arr.add(item);
        }
        root.add("members", arr);
        return root;
    }

    @Nullable
    public static TeamData fromJson(@Nullable JsonObject obj) {
        if (obj == null || !obj.has("teamId") || !obj.has("name") || !obj.has("leaderUuid")) {
            return null;
        }
        try {
            UUID teamId = UUID.fromString(obj.get("teamId").getAsString());
            String name = obj.get("name").getAsString();
            UUID leaderUuid = UUID.fromString(obj.get("leaderUuid").getAsString());
            boolean ff = obj.has("friendlyFire") && obj.get("friendlyFire").getAsBoolean();
            long createdAt = obj.has("createdAt") ? obj.get("createdAt").getAsLong() : 0L;
            Map<UUID, TeamMember> members = new LinkedHashMap<>();
            if (obj.has("members") && obj.get("members").isJsonArray()) {
                for (JsonElement el : obj.getAsJsonArray("members")) {
                    if (!el.isJsonObject()) {
                        continue;
                    }
                    JsonObject m = el.getAsJsonObject();
                    UUID pUuid = UUID.fromString(m.get("playerUuid").getAsString());
                    TeamRole role = TeamRole.parse(m.has("role") ? m.get("role").getAsString() : "MEMBER");
                    long joinedAt = m.has("joinedAt") ? m.get("joinedAt").getAsLong() : createdAt;
                    members.put(pUuid, new TeamMember(pUuid, role, joinedAt));
                }
            }
            return new TeamData(teamId, name, leaderUuid, ff, createdAt, members);
        } catch (Exception ignored) {
            return null;
        }
    }
}
