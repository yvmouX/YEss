package cn.yvmou.yess.module.tpa;

import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 线程安全的 TPA 请求状态机：管理入站待处理请求、出站防重复记录与超时过期清理。
 */
public final class TpaRequestManager {

    private final Map<UUID, List<TpaRequest>> incomingByTarget = new ConcurrentHashMap<>();
    private final Map<UUID, Map<UUID, Long>> outgoingByRequester = new ConcurrentHashMap<>();

    public synchronized boolean hasActiveOutgoing(@NotNull UUID requesterUuid, @NotNull UUID targetUuid, long nowMillis) {
        Map<UUID, Long> targets = outgoingByRequester.get(requesterUuid);
        if (targets == null) {
            return false;
        }
        Long expires = targets.get(targetUuid);
        if (expires == null) {
            return false;
        }
        if (nowMillis >= expires) {
            targets.remove(targetUuid);
            if (targets.isEmpty()) {
                outgoingByRequester.remove(requesterUuid);
            }
            return false;
        }
        return true;
    }

    public synchronized void recordOutgoing(@NotNull UUID requesterUuid, @NotNull UUID targetUuid, long expiresAt) {
        outgoingByRequester.computeIfAbsent(requesterUuid, k -> new ConcurrentHashMap<>())
                .put(targetUuid, expiresAt);
    }

    public synchronized void clearOutgoing(@NotNull UUID requesterUuid, @NotNull UUID targetUuid) {
        Map<UUID, Long> targets = outgoingByRequester.get(requesterUuid);
        if (targets != null) {
            targets.remove(targetUuid);
            if (targets.isEmpty()) {
                outgoingByRequester.remove(requesterUuid);
            }
        }
    }

    /**
     * 登记一条指向本服目标玩家的待处理请求；若来自同一发起者的未过期请求已存在则返回 {@code false}。
     */
    public synchronized boolean addIncoming(@NotNull TpaRequest request, long nowMillis) {
        List<TpaRequest> list = incomingByTarget.computeIfAbsent(request.targetUuid(), k -> new ArrayList<>());
        list.removeIf(r -> r.isExpired(nowMillis));
        for (TpaRequest existing : list) {
            if (existing.requesterUuid().equals(request.requesterUuid())) {
                return false;
            }
        }
        list.add(request);
        return true;
    }

    /**
     * 原子消费一条待处理请求。
     *
     * @param targetUuid    接收者 UUID
     * @param requesterName 可选的发起者玩家名；为空时优先消费最新收到的一条有效请求
     * @param nowMillis     当前时间戳
     */
    @NotNull
    public synchronized Optional<TpaRequest> consumeIncoming(
            @NotNull UUID targetUuid,
            @Nullable String requesterName,
            long nowMillis
    ) {
        List<TpaRequest> list = incomingByTarget.get(targetUuid);
        if (list == null || list.isEmpty()) {
            return Optional.empty();
        }
        list.removeIf(r -> r.isExpired(nowMillis));
        if (list.isEmpty()) {
            incomingByTarget.remove(targetUuid);
            return Optional.empty();
        }

        TpaRequest matched = null;
        if (requesterName == null || requesterName.isBlank()) {
            matched = list.remove(list.size() - 1);
        } else {
            for (int i = list.size() - 1; i >= 0; i--) {
                if (list.get(i).requesterName().equalsIgnoreCase(requesterName.trim())) {
                    matched = list.remove(i);
                    break;
                }
            }
        }
        if (list.isEmpty()) {
            incomingByTarget.remove(targetUuid);
        }
        if (matched != null) {
            clearOutgoing(matched.requesterUuid(), matched.targetUuid());
        }
        return Optional.ofNullable(matched);
    }

    @NotNull
    public synchronized List<TpaRequest> getPendingForTarget(@NotNull UUID targetUuid, long nowMillis) {
        List<TpaRequest> list = incomingByTarget.get(targetUuid);
        if (list == null || list.isEmpty()) {
            return Collections.emptyList();
        }
        list.removeIf(r -> r.isExpired(nowMillis));
        if (list.isEmpty()) {
            incomingByTarget.remove(targetUuid);
            return Collections.emptyList();
        }
        return List.copyOf(list);
    }

    @NotNull
    public synchronized List<String> matchPendingRequesterNames(
            @NotNull UUID targetUuid,
            @Nullable String prefix,
            long nowMillis
    ) {
        List<TpaRequest> pending = getPendingForTarget(targetUuid, nowMillis);
        if (pending.isEmpty()) {
            return Collections.emptyList();
        }
        String lower = prefix == null ? "" : prefix.toLowerCase(Locale.ROOT);
        List<String> names = new ArrayList<>();
        for (TpaRequest r : pending) {
            if (r.requesterName().toLowerCase(Locale.ROOT).startsWith(lower)) {
                names.add(r.requesterName());
            }
        }
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return names;
    }

    /**
     * 清理全部已过期请求，并返回本次过期的入站请求列表（供通知玩家）。
     */
    @NotNull
    public synchronized List<TpaRequest> pruneExpired(long nowMillis) {
        List<TpaRequest> expired = new ArrayList<>();
        Iterator<Map.Entry<UUID, List<TpaRequest>>> it = incomingByTarget.entrySet().iterator();
        while (it.hasNext()) {
            Map.Entry<UUID, List<TpaRequest>> entry = it.next();
            List<TpaRequest> list = entry.getValue();
            Iterator<TpaRequest> reqIt = list.iterator();
            while (reqIt.hasNext()) {
                TpaRequest req = reqIt.next();
                if (req.isExpired(nowMillis)) {
                    expired.add(req);
                    reqIt.remove();
                    clearOutgoing(req.requesterUuid(), req.targetUuid());
                }
            }
            if (list.isEmpty()) {
                it.remove();
            }
        }

        Iterator<Map.Entry<UUID, Map<UUID, Long>>> outIt = outgoingByRequester.entrySet().iterator();
        while (outIt.hasNext()) {
            Map<UUID, Long> targets = outIt.next().getValue();
            targets.entrySet().removeIf(e -> nowMillis >= e.getValue());
            if (targets.isEmpty()) {
                outIt.remove();
            }
        }
        return expired;
    }

    public synchronized void clearTarget(@NotNull UUID targetUuid) {
        List<TpaRequest> removed = incomingByTarget.remove(targetUuid);
        if (removed != null) {
            for (TpaRequest req : removed) {
                clearOutgoing(req.requesterUuid(), req.targetUuid());
            }
        }
    }

    public synchronized void clearAll() {
        incomingByTarget.clear();
        outgoingByRequester.clear();
    }
}
