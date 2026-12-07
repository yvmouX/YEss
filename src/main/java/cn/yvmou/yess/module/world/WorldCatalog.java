package cn.yvmou.yess.module.world;

import cn.yvmou.yess.core.ServerLocation;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 线程安全的跨服世界目录缓存与统一目标路由解析器。
 * <p>
 * 支持按以下格式解析目标世界：
 * <ol>
 *     <li>{@code <server>:<world_or_alias>} — 显式跨服/本服定位</li>
 *     <li>配置中的友好别名（本地或远端别名映射）</li>
 *     <li>本服已加载世界名称（不区分大小写）</li>
 *     <li>远端同步目录中的世界别名或世界名称</li>
 * </ol>
 * </p>
 */
public final class WorldCatalog {

    private record RemoteServerSnapshot(
            @NotNull String serverId,
            @NotNull Map<String, WorldCatalogEntry> worldsByLowerName,
            long lastSeenMillis
    ) {
    }

    /**
     * 目标解析结果。
     */
    public record ResolvedTarget(
            @NotNull String server,
            @NotNull String world,
            @Nullable String alias,
            @NotNull String displayName,
            boolean local,
            boolean known,
            @Nullable WorldCatalogEntry entry
    ) {
        @NotNull
        public String compositeKey() {
            return WorldCatalog.compositeKey(server, world);
        }
    }

    private final Map<String, RemoteServerSnapshot> remoteServers = new ConcurrentHashMap<>();

    @NotNull
    public static String compositeKey(@NotNull String server, @NotNull String world) {
        return server.trim().toLowerCase(Locale.ROOT) + ":" + world.trim().toLowerCase(Locale.ROOT);
    }

    /**
     * 更新某远端节点上报的世界目录快照。
     */
    public void updateRemoteServer(
            @NotNull String serverId,
            @NotNull Collection<WorldCatalogEntry> entries,
            long nowMillis
    ) {
        String serverLower = serverId.trim().toLowerCase(Locale.ROOT);
        Map<String, WorldCatalogEntry> map = new LinkedHashMap<>();
        for (WorldCatalogEntry entry : entries) {
            map.put(entry.world().toLowerCase(Locale.ROOT), entry);
        }
        remoteServers.put(serverLower, new RemoteServerSnapshot(serverId, Collections.unmodifiableMap(map), nowMillis));
    }

    /**
     * 当收到 {@code world_spawn_sync} 时，刷新对应远端世界的默认出生点缓存。
     */
    public void updateRemoteSpawn(@NotNull ServerLocation spawn, long nowMillis) {
        String serverLower = spawn.server().trim().toLowerCase(Locale.ROOT);
        String worldLower = spawn.world().trim().toLowerCase(Locale.ROOT);
        remoteServers.compute(serverLower, (k, existing) -> {
            Map<String, WorldCatalogEntry> updated = new LinkedHashMap<>();
            if (existing != null) {
                updated.putAll(existing.worldsByLowerName());
            }
            WorldCatalogEntry prev = updated.get(worldLower);
            if (prev != null) {
                updated.put(worldLower, prev.withDefaultSpawn(spawn, nowMillis));
            } else {
                updated.put(worldLower, new WorldCatalogEntry(
                        spawn.server(), spawn.world(), null, spawn.world(), "", null, "UNKNOWN",
                        spawn, 0, false, false, false, nowMillis
                ));
            }
            return new RemoteServerSnapshot(
                    existing != null ? existing.serverId() : spawn.server(),
                    Collections.unmodifiableMap(updated),
                    nowMillis
            );
        });
    }

    /**
     * 当收到冷启动按需解析响应（含 {@code requirePermission}/{@code alias}/{@code displayName} 与出生点）时，写入或更新远端世界条目缓存。
     */
    public void updateRemoteResolvedEntry(@NotNull WorldCatalogEntry resolvedEntry, long nowMillis) {
        String serverLower = resolvedEntry.server().trim().toLowerCase(Locale.ROOT);
        String worldLower = resolvedEntry.world().trim().toLowerCase(Locale.ROOT);
        remoteServers.compute(serverLower, (k, existing) -> {
            Map<String, WorldCatalogEntry> updated = new LinkedHashMap<>();
            if (existing != null) {
                updated.putAll(existing.worldsByLowerName());
            }
            updated.put(worldLower, resolvedEntry);
            return new RemoteServerSnapshot(
                    existing != null ? existing.serverId() : resolvedEntry.server(),
                    Collections.unmodifiableMap(updated),
                    nowMillis
            );
        });
    }

    /**
     * 清理超时未续约的远端节点世界目录。
     */
    public void pruneExpired(long nowMillis, long timeoutMillis) {
        if (timeoutMillis <= 0L) {
            return;
        }
        remoteServers.entrySet().removeIf(e -> (nowMillis - e.getValue().lastSeenMillis()) > timeoutMillis);
    }

    public void clear() {
        remoteServers.clear();
    }

    @NotNull
    public List<WorldCatalogEntry> getAllRemoteEntries() {
        List<WorldCatalogEntry> list = new ArrayList<>();
        for (RemoteServerSnapshot snap : remoteServers.values()) {
            list.addAll(snap.worldsByLowerName().values());
        }
        list.sort(Comparator.comparing(WorldCatalogEntry::server, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(WorldCatalogEntry::world, String.CASE_INSENSITIVE_ORDER));
        return list;
    }

    @NotNull
    public Optional<WorldCatalogEntry> findRemoteEntry(@NotNull String server, @NotNull String worldOrAlias) {
        RemoteServerSnapshot snap = remoteServers.get(server.trim().toLowerCase(Locale.ROOT));
        if (snap == null) {
            return Optional.empty();
        }
        String lower = worldOrAlias.trim().toLowerCase(Locale.ROOT);
        WorldCatalogEntry direct = snap.worldsByLowerName().get(lower);
        if (direct != null) {
            return Optional.of(direct);
        }
        for (WorldCatalogEntry entry : snap.worldsByLowerName().values()) {
            if (entry.alias() != null && entry.alias().equalsIgnoreCase(lower)) {
                return Optional.of(entry);
            }
        }
        return Optional.empty();
    }

    @NotNull
    public Optional<WorldCatalogEntry> findRemoteByAlias(@NotNull String alias) {
        String lower = alias.trim().toLowerCase(Locale.ROOT);
        List<RemoteServerSnapshot> snapshots = new ArrayList<>(remoteServers.values());
        snapshots.sort(Comparator.comparing(RemoteServerSnapshot::serverId, String.CASE_INSENSITIVE_ORDER));
        for (RemoteServerSnapshot snap : snapshots) {
            for (WorldCatalogEntry entry : snap.worldsByLowerName().values()) {
                if (entry.alias() != null && entry.alias().equalsIgnoreCase(lower)) {
                    return Optional.of(entry);
                }
            }
        }
        return Optional.empty();
    }

    @NotNull
    public Optional<WorldCatalogEntry> findRemoteByWorldName(@NotNull String worldName) {
        String lower = worldName.trim().toLowerCase(Locale.ROOT);
        List<RemoteServerSnapshot> snapshots = new ArrayList<>(remoteServers.values());
        snapshots.sort(Comparator.comparing(RemoteServerSnapshot::serverId, String.CASE_INSENSITIVE_ORDER));
        for (RemoteServerSnapshot snap : snapshots) {
            WorldCatalogEntry found = snap.worldsByLowerName().get(lower);
            if (found != null) {
                return Optional.of(found);
            }
        }
        return Optional.empty();
    }

    /**
     * 汇总全网所有世界条目（本地已加载世界 + 远端目录同步世界 + 配置中静态声明的远端别名世界），去重并排序。
     */
    @NotNull
    public List<WorldCatalogEntry> collectNetworkEntries(
            @NotNull List<WorldCatalogEntry> localEntries,
            @NotNull String localServerId,
            @NotNull WorldConfig config,
            @NotNull Map<String, WorldRepository.WorldSpawnRecord> spawnCache
    ) {
        Map<String, WorldCatalogEntry> merged = new LinkedHashMap<>();
        for (WorldCatalogEntry local : localEntries) {
            merged.put(compositeKey(local.server(), local.world()), local);
        }
        for (WorldCatalogEntry remote : getAllRemoteEntries()) {
            if (remote.server().equalsIgnoreCase(localServerId)) {
                continue;
            }
            WorldConfig.WorldProfile staticProfile = config.findRemoteProfile(remote.server(), remote.world());
            WorldCatalogEntry enriched = enrichRemoteEntry(remote, staticProfile, spawnCache);
            merged.put(compositeKey(enriched.server(), enriched.world()), enriched);
        }
        // 补充配置中静态声明但尚未收到心跳的远端别名世界
        for (WorldConfig.WorldProfile profile : config.remoteProfilesByKey().values()) {
            if (!profile.enabled() || profile.isLocal(localServerId)) {
                continue;
            }
            String srv = profile.effectiveServer(localServerId);
            String ck = compositeKey(srv, profile.world());
            if (merged.containsKey(ck)) {
                continue;
            }
            WorldRepository.WorldSpawnRecord spawnRec = spawnCache.get(ck);
            String displayName = (profile.displayName() != null && !profile.displayName().isBlank())
                    ? profile.displayName()
                    : (profile.alias() != null ? profile.alias() : profile.world());
            boolean reqPerm = profile.requirePermission() != null
                    ? profile.requirePermission()
                    : config.defaults().requirePermission();
            merged.put(ck, new WorldCatalogEntry(
                    srv,
                    profile.world(),
                    profile.alias(),
                    displayName,
                    profile.description(),
                    profile.iconName(),
                    "UNKNOWN",
                    spawnRec != null ? spawnRec.location() : null,
                    0,
                    reqPerm,
                    profile.hidden(),
                    false,
                    spawnRec != null ? spawnRec.updatedAt() : 0L
            ));
        }

        List<WorldCatalogEntry> out = new ArrayList<>(merged.values());
        out.sort(Comparator.comparing(WorldCatalogEntry::local).reversed()
                .thenComparing(WorldCatalogEntry::server, String.CASE_INSENSITIVE_ORDER)
                .thenComparing(WorldCatalogEntry::world, String.CASE_INSENSITIVE_ORDER));
        return out;
    }

    /**
     * 统一解析用户输入的目标世界（支持 {@code server:world}、配置别名、本服世界名与远端同步目录）。
     */
    @NotNull
    public Optional<ResolvedTarget> resolveTarget(
            @NotNull String rawInput,
            @NotNull String localServerId,
            @NotNull List<WorldCatalogEntry> localEntries,
            @NotNull WorldConfig config,
            @NotNull Map<String, WorldRepository.WorldSpawnRecord> spawnCache,
            boolean crossServerEnabled
    ) {
        String input = rawInput.trim();
        if (input.isEmpty()) {
            return Optional.empty();
        }

        Map<String, WorldCatalogEntry> localByLower = new LinkedHashMap<>();
        for (WorldCatalogEntry entry : localEntries) {
            localByLower.put(entry.world().toLowerCase(Locale.ROOT), entry);
        }

        // 1. 显式 <server>:<world_or_alias>
        int colonIdx = input.indexOf(':');
        if (colonIdx > 0 && colonIdx < input.length() - 1) {
            String serverPart = input.substring(0, colonIdx).trim();
            String worldPart = input.substring(colonIdx + 1).trim();
            if (serverPart.isEmpty() || worldPart.isEmpty()) {
                return Optional.empty();
            }
            if (serverPart.equalsIgnoreCase(localServerId)) {
                WorldCatalogEntry local = matchLocalEntry(worldPart, localByLower, config, localServerId);
                if (local == null) {
                    return Optional.empty();
                }
                return Optional.of(new ResolvedTarget(
                        localServerId, local.world(), local.alias(), local.displayName(), true, true, local
                ));
            }
            // 远端 <server>:<world>
            Optional<WorldCatalogEntry> remoteOpt = findRemoteEntry(serverPart, worldPart);
            if (remoteOpt.isPresent()) {
                WorldConfig.WorldProfile staticProfile = config.findRemoteProfile(remoteOpt.get().server(), remoteOpt.get().world());
                WorldCatalogEntry enriched = enrichRemoteEntry(remoteOpt.get(), staticProfile, spawnCache);
                return Optional.of(new ResolvedTarget(
                        enriched.server(), enriched.world(), enriched.alias(), enriched.displayName(), false, true, enriched
                ));
            }
            WorldConfig.WorldProfile remoteProfile = config.findRemoteProfile(serverPart, worldPart);
            if (remoteProfile != null) {
                String srv = remoteProfile.effectiveServer(localServerId);
                String ck = compositeKey(srv, remoteProfile.world());
                WorldRepository.WorldSpawnRecord spawnRec = spawnCache.get(ck);
                String displayName = (remoteProfile.displayName() != null && !remoteProfile.displayName().isBlank())
                        ? remoteProfile.displayName()
                        : (remoteProfile.alias() != null ? remoteProfile.alias() : remoteProfile.world());
                boolean reqPerm = remoteProfile.requirePermission() != null
                        ? remoteProfile.requirePermission()
                        : config.defaults().requirePermission();
                WorldCatalogEntry entry = new WorldCatalogEntry(
                        srv, remoteProfile.world(), remoteProfile.alias(), displayName,
                        remoteProfile.description(), remoteProfile.iconName(), "UNKNOWN",
                        spawnRec != null ? spawnRec.location() : null, 0, reqPerm, remoteProfile.hidden(), false, 0L
                );
                return Optional.of(new ResolvedTarget(srv, remoteProfile.world(), remoteProfile.alias(), displayName, false, true, entry));
            }
            // 检查是否已在 world_spawns 数据库中有记录
            WorldRepository.WorldSpawnRecord dbSpawn = spawnCache.get(compositeKey(serverPart, worldPart));
            if (dbSpawn != null) {
                ServerLocation loc = dbSpawn.location();
                WorldCatalogEntry entry = new WorldCatalogEntry(
                        loc.server(), loc.world(), null, loc.world(), "", null, "UNKNOWN",
                        loc, 0, config.defaults().requirePermission(), false, false, dbSpawn.updatedAt()
                );
                return Optional.of(new ResolvedTarget(loc.server(), loc.world(), null, loc.world(), false, true, entry));
            }
            // 跨服开启时允许按需向远端节点解析（冷启动兜底）
            if (crossServerEnabled) {
                return Optional.of(new ResolvedTarget(serverPart, worldPart, null, worldPart, false, false, null));
            }
            return Optional.empty();
        }

        // 2. 配置别名优先（支持把别名指向本地世界或远端跨服世界）
        WorldConfig.WorldProfile aliasProfile = config.findProfileByAlias(input);
        if (aliasProfile != null && aliasProfile.enabled()) {
            if (aliasProfile.isLocal(localServerId)) {
                WorldCatalogEntry local = localByLower.get(aliasProfile.world().toLowerCase(Locale.ROOT));
                if (local != null) {
                    return Optional.of(new ResolvedTarget(
                            localServerId, local.world(), local.alias(), local.displayName(), true, true, local
                    ));
                }
            } else {
                String srv = aliasProfile.effectiveServer(localServerId);
                Optional<WorldCatalogEntry> remoteOpt = findRemoteEntry(srv, aliasProfile.world());
                if (remoteOpt.isPresent()) {
                    WorldCatalogEntry enriched = enrichRemoteEntry(remoteOpt.get(), aliasProfile, spawnCache);
                    return Optional.of(new ResolvedTarget(
                            enriched.server(), enriched.world(), enriched.alias(), enriched.displayName(), false, true, enriched
                    ));
                }
                String ck = compositeKey(srv, aliasProfile.world());
                WorldRepository.WorldSpawnRecord spawnRec = spawnCache.get(ck);
                String displayName = (aliasProfile.displayName() != null && !aliasProfile.displayName().isBlank())
                        ? aliasProfile.displayName()
                        : (aliasProfile.alias() != null ? aliasProfile.alias() : aliasProfile.world());
                boolean reqPerm = aliasProfile.requirePermission() != null
                        ? aliasProfile.requirePermission()
                        : config.defaults().requirePermission();
                WorldCatalogEntry entry = new WorldCatalogEntry(
                        srv, aliasProfile.world(), aliasProfile.alias(), displayName,
                        aliasProfile.description(), aliasProfile.iconName(), "UNKNOWN",
                        spawnRec != null ? spawnRec.location() : null, 0, reqPerm, aliasProfile.hidden(), false, 0L
                );
                return Optional.of(new ResolvedTarget(srv, aliasProfile.world(), aliasProfile.alias(), displayName, false, true, entry));
            }
        }

        // 3. 本服已加载世界名
        WorldCatalogEntry localDirect = localByLower.get(input.toLowerCase(Locale.ROOT));
        if (localDirect != null) {
            return Optional.of(new ResolvedTarget(
                    localServerId, localDirect.world(), localDirect.alias(), localDirect.displayName(), true, true, localDirect
            ));
        }

        // 4. 远端目录别名
        Optional<WorldCatalogEntry> remoteAlias = findRemoteByAlias(input);
        if (remoteAlias.isPresent()) {
            WorldCatalogEntry r = remoteAlias.get();
            WorldCatalogEntry enriched = enrichRemoteEntry(r, config.findRemoteProfile(r.server(), r.world()), spawnCache);
            return Optional.of(new ResolvedTarget(
                    enriched.server(), enriched.world(), enriched.alias(), enriched.displayName(), false, true, enriched
            ));
        }

        // 5. 远端目录世界名
        Optional<WorldCatalogEntry> remoteWorld = findRemoteByWorldName(input);
        if (remoteWorld.isPresent()) {
            WorldCatalogEntry r = remoteWorld.get();
            WorldCatalogEntry enriched = enrichRemoteEntry(r, config.findRemoteProfile(r.server(), r.world()), spawnCache);
            return Optional.of(new ResolvedTarget(
                    enriched.server(), enriched.world(), enriched.alias(), enriched.displayName(), false, true, enriched
            ));
        }

        return Optional.empty();
    }

    /**
     * 生成命令 Tab 补全候选项（包含本服世界名、配置别名、远端 {@code server:world} 及远端别名）。
     */
    @NotNull
    public List<String> suggestTargets(
            @NotNull Collection<WorldCatalogEntry> visibleEntries,
            @NotNull WorldConfig config,
            @Nullable String currentInput
    ) {
        String prefix = currentInput == null ? "" : currentInput.toLowerCase(Locale.ROOT);
        Set<String> candidates = new LinkedHashSet<>();

        for (WorldCatalogEntry entry : visibleEntries) {
            if (entry.local()) {
                addIfPrefix(candidates, entry.world(), prefix);
            } else {
                addIfPrefix(candidates, entry.serverWorldKey(), prefix);
            }
            if (entry.alias() != null && !entry.alias().isBlank()) {
                addIfPrefix(candidates, entry.alias(), prefix);
            }
        }
        // 补充多别名配置项
        Set<String> visibleKeys = new LinkedHashSet<>();
        for (WorldCatalogEntry entry : visibleEntries) {
            visibleKeys.add(compositeKey(entry.server(), entry.world()));
        }
        for (WorldConfig.WorldProfile profile : config.allProfiles()) {
            if (!profile.enabled()) continue;
            for (String alias : profile.aliases()) {
                for (WorldCatalogEntry entry : visibleEntries) {
                    if (entry.world().equalsIgnoreCase(profile.world())
                            && (profile.server() == null || profile.server().equalsIgnoreCase(entry.server()))) {
                        addIfPrefix(candidates, alias, prefix);
                        break;
                    }
                }
            }
        }

        List<String> out = new ArrayList<>(candidates);
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    private static void addIfPrefix(Set<String> target, String candidate, String lowerPrefix) {
        if (candidate != null && !candidate.isBlank()
                && candidate.toLowerCase(Locale.ROOT).startsWith(lowerPrefix)) {
            target.add(candidate);
        }
    }

    @Nullable
    private static WorldCatalogEntry matchLocalEntry(
            @NotNull String worldOrAlias,
            @NotNull Map<String, WorldCatalogEntry> localByLower,
            @NotNull WorldConfig config,
            @NotNull String localServerId
    ) {
        WorldCatalogEntry direct = localByLower.get(worldOrAlias.toLowerCase(Locale.ROOT));
        if (direct != null) {
            return direct;
        }
        WorldConfig.WorldProfile profile = config.findProfileByAlias(worldOrAlias);
        if (profile != null && profile.enabled() && profile.isLocal(localServerId)) {
            return localByLower.get(profile.world().toLowerCase(Locale.ROOT));
        }
        for (WorldCatalogEntry entry : localByLower.values()) {
            if (entry.alias() != null && entry.alias().equalsIgnoreCase(worldOrAlias)) {
                return entry;
            }
        }
        return null;
    }

    @NotNull
    private static WorldCatalogEntry enrichRemoteEntry(
            @NotNull WorldCatalogEntry remote,
            @Nullable WorldConfig.WorldProfile staticProfile,
            @NotNull Map<String, WorldRepository.WorldSpawnRecord> spawnCache
    ) {
        String ck = compositeKey(remote.server(), remote.world());
        WorldRepository.WorldSpawnRecord dbSpawn = spawnCache.get(ck);
        ServerLocation spawn = dbSpawn != null ? dbSpawn.location() : remote.defaultSpawn();
        if (staticProfile == null) {
            return spawn != remote.defaultSpawn() ? remote.withDefaultSpawn(spawn, remote.updatedAt()) : remote;
        }
        String alias = staticProfile.alias() != null ? staticProfile.alias() : remote.alias();
        String displayName = (staticProfile.displayName() != null && !staticProfile.displayName().isBlank())
                ? staticProfile.displayName()
                : remote.displayName();
        String desc = !staticProfile.description().isBlank() ? staticProfile.description() : remote.description();
        String icon = staticProfile.iconName() != null ? staticProfile.iconName() : remote.iconName();
        boolean reqPerm = staticProfile.requirePermission() != null
                ? staticProfile.requirePermission()
                : remote.requirePermission();
        boolean hidden = staticProfile.hidden() || remote.hidden();
        return new WorldCatalogEntry(
                remote.server(), remote.world(), alias, displayName, desc, icon,
                remote.environment(), spawn, remote.playerCount(), reqPerm, hidden, false, remote.updatedAt()
        );
    }
}
