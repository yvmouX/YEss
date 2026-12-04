package cn.yvmou.yess.sync;

import cn.yvmou.ylib.messaging.BusSubscription;
import cn.yvmou.ylib.scheduler.UniversalScheduler;
import cn.yvmou.ylib.scheduler.UniversalTask;
import cn.yvmou.yess.core.CoreConfig;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * 跨服全网在线玩家追踪器。
 * <p>
 * 维护本地与所有远端节点的实时在线玩家快照，支持跨服在线检测、所在节点查询、
 * 全网在线人数统计及跨服命令 Tab 补全。
 * </p>
 */
public final class NetworkPlayerTracker implements Listener {

    private static final String ACTION_JOIN = "player_join";
    private static final String ACTION_QUIT = "player_quit";
    private static final String ACTION_HEARTBEAT = "player_heartbeat";

    private final CrossServerService crossServer;
    private final UniversalScheduler scheduler;
    private final Supplier<CoreConfig> configSupplier;

    private final Map<UUID, NetworkPlayer> players = new ConcurrentHashMap<>();
    private final List<BusSubscription> subscriptions = new ArrayList<>();
    private volatile UniversalTask heartbeatTask;

    public NetworkPlayerTracker(
            @NotNull CrossServerService crossServer,
            @NotNull UniversalScheduler scheduler,
            @NotNull Supplier<CoreConfig> configSupplier
    ) {
        this.crossServer = Objects.requireNonNull(crossServer, "crossServer must not be null");
        this.scheduler = Objects.requireNonNull(scheduler, "scheduler must not be null");
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier must not be null");
    }

    public void start() {
        syncLocalPlayersSnapshot();

        subscriptions.add(crossServer.subscribe(CrossServerService.CORE_MODULE, ACTION_JOIN, this::onRemoteJoin));
        subscriptions.add(crossServer.subscribe(CrossServerService.CORE_MODULE, ACTION_QUIT, this::onRemoteQuit));
        subscriptions.add(crossServer.subscribe(CrossServerService.CORE_MODULE, ACTION_HEARTBEAT, this::onRemoteHeartbeat));

        restartHeartbeatTask();
        broadcastHeartbeat();
    }

    public void restartHeartbeatTask() {
        if (heartbeatTask != null) {
            heartbeatTask.cancel();
            heartbeatTask = null;
        }
        long periodTicks = Math.max(60L, configSupplier.get().crossServer().heartbeatIntervalSeconds() * 20L);
        heartbeatTask = scheduler.runTimerAsync(() -> {
            pruneExpiredRemotePlayers(System.currentTimeMillis());
            broadcastHeartbeat();
        }, periodTicks, periodTicks);
    }

    public void shutdown() {
        if (heartbeatTask != null) {
            heartbeatTask.cancel();
            heartbeatTask = null;
        }
        for (BusSubscription sub : subscriptions) {
            try {
                sub.unsubscribe();
            } catch (Throwable ignored) {
            }
        }
        subscriptions.clear();
        players.clear();
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        recordLocalJoin(player.getUniqueId(), player.getName());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        recordLocalQuit(event.getPlayer().getUniqueId());
    }

    public void recordLocalJoin(@NotNull UUID uuid, @NotNull String name) {
        String serverId = configSupplier.get().serverId();
        long now = System.currentTimeMillis();
        players.put(uuid, new NetworkPlayer(uuid, name, serverId, now));
        crossServer.publish(CrossServerService.CORE_MODULE, ACTION_JOIN, b -> b
                .put("uuid", uuid)
                .put("name", name)
                .put("server", serverId));
    }

    public void recordLocalQuit(@NotNull UUID uuid) {
        String serverId = configSupplier.get().serverId();
        players.computeIfPresent(uuid, (id, existing) -> existing.server().equalsIgnoreCase(serverId) ? null : existing);
        crossServer.publish(CrossServerService.CORE_MODULE, ACTION_QUIT, b -> b
                .put("uuid", uuid)
                .put("server", serverId));
    }

    public void syncLocalPlayersSnapshot() {
        String serverId = configSupplier.get().serverId();
        long now = System.currentTimeMillis();
        Set<UUID> localUuids = new HashSet<>();
        if (Bukkit.getServer() != null) {
            for (Player player : Bukkit.getOnlinePlayers()) {
                localUuids.add(player.getUniqueId());
                players.put(player.getUniqueId(), new NetworkPlayer(player.getUniqueId(), player.getName(), serverId, now));
            }
        }
        players.entrySet().removeIf(e -> e.getValue().server().equalsIgnoreCase(serverId) && !localUuids.contains(e.getKey()));
    }

    public void broadcastHeartbeat() {
        if (!crossServer.isEnabled()) {
            return;
        }
        String serverId = configSupplier.get().serverId();
        JsonArray arr = new JsonArray();
        for (NetworkPlayer np : players.values()) {
            if (np.server().equalsIgnoreCase(serverId)) {
                JsonObject item = new JsonObject();
                item.addProperty("uuid", np.uuid().toString());
                item.addProperty("name", np.name());
                arr.add(item);
            }
        }
        crossServer.publish(CrossServerService.CORE_MODULE, ACTION_HEARTBEAT, b -> b
                .put("server", serverId)
                .put("players", arr));
    }

    public void pruneExpiredRemotePlayers(long nowMillis) {
        String localServer = configSupplier.get().serverId();
        long timeoutMs = configSupplier.get().crossServer().playerTimeoutSeconds() * 1000L;
        players.entrySet().removeIf(entry -> {
            NetworkPlayer np = entry.getValue();
            if (np.server().equalsIgnoreCase(localServer)) {
                return false;
            }
            return (nowMillis - np.lastUpdated()) > timeoutMs;
        });
    }

    // ==================== 远端同步处理 ====================

    private void onRemoteJoin(CrossServerMessage msg) {
        UUID uuid = msg.getUuid("uuid");
        String name = msg.getString("name");
        String server = msg.getString("server", msg.sourceServer());
        if (uuid == null || name == null || name.isBlank()) {
            return;
        }
        players.put(uuid, new NetworkPlayer(uuid, name, server, System.currentTimeMillis()));
    }

    private void onRemoteQuit(CrossServerMessage msg) {
        UUID uuid = msg.getUuid("uuid");
        String server = msg.getString("server", msg.sourceServer());
        if (uuid == null) {
            return;
        }
        players.computeIfPresent(uuid, (id, existing) -> existing.server().equalsIgnoreCase(server) ? null : existing);
    }

    private void onRemoteHeartbeat(CrossServerMessage msg) {
        String server = msg.getString("server", msg.sourceServer());
        if (server.equalsIgnoreCase(configSupplier.get().serverId())) {
            return;
        }
        JsonObject payload = msg.payload();
        JsonElement rawList = payload.get("players");
        Set<UUID> aliveOnRemote = new HashSet<>();
        long now = System.currentTimeMillis();
        if (rawList != null && rawList.isJsonArray()) {
            for (JsonElement el : rawList.getAsJsonArray()) {
                if (!el.isJsonObject()) continue;
                JsonObject obj = el.getAsJsonObject();
                if (!obj.has("uuid") || !obj.has("name")) continue;
                try {
                    UUID uuid = UUID.fromString(obj.get("uuid").getAsString());
                    String name = obj.get("name").getAsString();
                    aliveOnRemote.add(uuid);
                    players.put(uuid, new NetworkPlayer(uuid, name, server, now));
                } catch (IllegalArgumentException ignored) {
                }
            }
        }
        players.entrySet().removeIf(e -> e.getValue().server().equalsIgnoreCase(server) && !aliveOnRemote.contains(e.getKey()));
    }

    // ==================== 公开查询 API ====================

    public boolean isOnlineAnywhere(@NotNull UUID uuid) {
        return players.containsKey(uuid);
    }

    public boolean isOnlineAnywhere(@NotNull String name) {
        return findPlayer(name).isPresent();
    }

    public boolean isOnlineLocally(@NotNull UUID uuid) {
        NetworkPlayer np = players.get(uuid);
        return np != null && np.server().equalsIgnoreCase(configSupplier.get().serverId());
    }

    @NotNull
    public Optional<NetworkPlayer> findPlayer(@NotNull UUID uuid) {
        return Optional.ofNullable(players.get(uuid));
    }

    @NotNull
    public Optional<NetworkPlayer> findPlayer(@NotNull String name) {
        for (NetworkPlayer np : players.values()) {
            if (np.name().equalsIgnoreCase(name)) {
                return Optional.of(np);
            }
        }
        return Optional.empty();
    }

    @NotNull
    public Optional<String> getPlayerServer(@NotNull UUID uuid) {
        return findPlayer(uuid).map(NetworkPlayer::server);
    }

    @NotNull
    public Optional<String> getPlayerServer(@NotNull String name) {
        return findPlayer(name).map(NetworkPlayer::server);
    }

    @NotNull
    public Collection<NetworkPlayer> getOnlinePlayers() {
        return Collections.unmodifiableCollection(new ArrayList<>(players.values()));
    }

    @NotNull
    public Collection<NetworkPlayer> getOnlinePlayersOnServer(@NotNull String serverId) {
        List<NetworkPlayer> list = new ArrayList<>();
        for (NetworkPlayer np : players.values()) {
            if (np.server().equalsIgnoreCase(serverId)) {
                list.add(np);
            }
        }
        return Collections.unmodifiableList(list);
    }

    @NotNull
    public List<String> getOnlinePlayerNames() {
        List<String> names = new ArrayList<>(players.size());
        for (NetworkPlayer np : players.values()) {
            names.add(np.name());
        }
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return Collections.unmodifiableList(names);
    }

    /**
     * 按前缀匹配全网在线玩家名（不区分大小写，按字母序返回），用于跨服命令 Tab 补全。
     */
    @NotNull
    public List<String> matchOnlinePlayerNames(@NotNull String prefix) {
        String lower = prefix.toLowerCase(Locale.ROOT);
        List<String> matched = new ArrayList<>();
        for (NetworkPlayer np : players.values()) {
            if (np.name().toLowerCase(Locale.ROOT).startsWith(lower)) {
                matched.add(np.name());
            }
        }
        matched.sort(Comparator.comparing(s -> s.toLowerCase(Locale.ROOT)));
        return matched;
    }

    public int getOnlineCount() {
        return players.size();
    }

    public int getLocalOnlineCount() {
        String local = configSupplier.get().serverId();
        int count = 0;
        for (NetworkPlayer np : players.values()) {
            if (np.server().equalsIgnoreCase(local)) {
                count++;
            }
        }
        return count;
    }
}
