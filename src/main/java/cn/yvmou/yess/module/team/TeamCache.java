package cn.yvmou.yess.module.team;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 小队本地内存缓存（O(1) 并发安全读取，支持热同步与原子更新全部成员索引）。
 * <p>
 * 写入加锁维护 {@code teamsById}、{@code playerToTeamId} 与 {@code nameLowerToTeamId} 三张索引的强一致性；
 * 高频战斗伤害检查（{@link #getTeamByPlayer(UUID)}）无锁直读 {@link ConcurrentHashMap}，零主线程开销。
 * </p>
 */
public final class TeamCache {

    private final Map<UUID, TeamData> teamsById = new ConcurrentHashMap<>();
    private final Map<UUID, UUID> playerToTeamId = new ConcurrentHashMap<>();
    private final Map<String, UUID> nameLowerToTeamId = new ConcurrentHashMap<>();

    public synchronized void replaceAll(@NotNull Collection<TeamData> teams) {
        teamsById.clear();
        playerToTeamId.clear();
        nameLowerToTeamId.clear();
        for (TeamData team : teams) {
            putTeamInternal(team);
        }
    }

    public synchronized void putTeam(@NotNull TeamData team) {
        putTeamInternal(team);
    }

    private void putTeamInternal(@NotNull TeamData team) {
        UUID teamId = team.teamId();
        TeamData previous = teamsById.put(teamId, team);

        if (previous != null) {
            // 清理旧名称索引
            String oldLower = previous.name().toLowerCase(Locale.ROOT);
            if (teamId.equals(nameLowerToTeamId.get(oldLower))) {
                nameLowerToTeamId.remove(oldLower);
            }
            // 清理已离队/被踢成员的 player -> team 映射
            for (UUID oldMember : previous.members().keySet()) {
                if (!team.hasMember(oldMember) && teamId.equals(playerToTeamId.get(oldMember))) {
                    playerToTeamId.remove(oldMember);
                }
            }
        }

        nameLowerToTeamId.put(team.name().toLowerCase(Locale.ROOT), teamId);
        for (UUID memberUuid : team.members().keySet()) {
            playerToTeamId.put(memberUuid, teamId);
        }
    }

    @Nullable
    public synchronized TeamData removeTeam(@NotNull UUID teamId) {
        TeamData removed = teamsById.remove(teamId);
        if (removed == null) {
            return null;
        }
        String lower = removed.name().toLowerCase(Locale.ROOT);
        if (teamId.equals(nameLowerToTeamId.get(lower))) {
            nameLowerToTeamId.remove(lower);
        }
        for (UUID memberUuid : removed.members().keySet()) {
            if (teamId.equals(playerToTeamId.get(memberUuid))) {
                playerToTeamId.remove(memberUuid);
            }
        }
        return removed;
    }

    @Nullable
    public TeamData getTeamById(@NotNull UUID teamId) {
        return teamsById.get(teamId);
    }

    @Nullable
    public TeamData getTeamByPlayer(@NotNull UUID playerUuid) {
        UUID teamId = playerToTeamId.get(playerUuid);
        if (teamId == null) {
            return null;
        }
        TeamData team = teamsById.get(teamId);
        if (team == null || !team.hasMember(playerUuid)) {
            return null;
        }
        return team;
    }

    @Nullable
    public TeamData getTeamByName(@NotNull String name) {
        UUID teamId = nameLowerToTeamId.get(name.toLowerCase(Locale.ROOT));
        return teamId == null ? null : teamsById.get(teamId);
    }

    public boolean isSameTeam(@NotNull UUID playerA, @NotNull UUID playerB) {
        UUID teamA = playerToTeamId.get(playerA);
        if (teamA == null) {
            return false;
        }
        UUID teamB = playerToTeamId.get(playerB);
        return teamA.equals(teamB);
    }

    @NotNull
    public List<TeamData> allTeams() {
        return Collections.unmodifiableList(new ArrayList<>(teamsById.values()));
    }

    @NotNull
    public List<String> allTeamNames() {
        List<String> names = new ArrayList<>(teamsById.size());
        for (TeamData team : teamsById.values()) {
            names.add(team.name());
        }
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return names;
    }

    public synchronized void clear() {
        teamsById.clear();
        playerToTeamId.clear();
        nameLowerToTeamId.clear();
    }
}
