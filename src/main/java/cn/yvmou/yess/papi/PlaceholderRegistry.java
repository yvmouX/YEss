package cn.yvmou.yess.papi;

import org.bukkit.OfflinePlayer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.Function;

/**
 * 线程安全的占位符注册表（不直接依赖 PlaceholderAPI 类加载，可独立单测）。
 * <p>
 * 支持按模块 ID 绑定精确键（如 {@code glow_status}）与前缀键（如 {@code kit_cooldown_}），
 * 模块停用时调用 {@link #unregisterByOwner(String)} 自动清理该模块的全部变量，零残留。
 * </p>
 */
public final class PlaceholderRegistry {

    @FunctionalInterface
    public interface PlaceholderResolver {
        @Nullable
        String resolve(@Nullable OfflinePlayer player, @NotNull String params);
    }

    private record Entry(@NotNull String owner, @NotNull PlaceholderResolver resolver) {
    }

    private final Map<String, Entry> exactHandlers = new ConcurrentHashMap<>();
    private final Map<String, Entry> prefixHandlers = new ConcurrentHashMap<>();

    public void registerExact(@NotNull String owner, @NotNull String key, @NotNull Function<OfflinePlayer, String> resolver) {
        Objects.requireNonNull(resolver, "resolver must not be null");
        registerExact(owner, key, (player, ignored) -> resolver.apply(player));
    }

    public void registerExact(@NotNull String owner, @NotNull String key, @NotNull PlaceholderResolver resolver) {
        Objects.requireNonNull(owner, "owner must not be null");
        Objects.requireNonNull(key, "key must not be null");
        Objects.requireNonNull(resolver, "resolver must not be null");
        exactHandlers.put(key.toLowerCase(Locale.ROOT), new Entry(owner, resolver));
    }

    public void registerPrefix(@NotNull String owner, @NotNull String prefix, @NotNull BiFunction<OfflinePlayer, String, String> resolver) {
        Objects.requireNonNull(owner, "owner must not be null");
        Objects.requireNonNull(prefix, "prefix must not be null");
        Objects.requireNonNull(resolver, "resolver must not be null");
        String normalized = prefix.toLowerCase(Locale.ROOT);
        prefixHandlers.put(normalized, new Entry(owner, resolver::apply));
    }

    public void unregisterExact(@NotNull String key) {
        exactHandlers.remove(key.toLowerCase(Locale.ROOT));
    }

    public void unregisterPrefix(@NotNull String prefix) {
        prefixHandlers.remove(prefix.toLowerCase(Locale.ROOT));
    }

    /**
     * 清除指定模块注册的全部精确与前缀占位符。
     */
    public int unregisterByOwner(@NotNull String owner) {
        int removed = 0;
        var exactIt = exactHandlers.entrySet().iterator();
        while (exactIt.hasNext()) {
            if (exactIt.next().getValue().owner().equals(owner)) {
                exactIt.remove();
                removed++;
            }
        }
        var prefixIt = prefixHandlers.entrySet().iterator();
        while (prefixIt.hasNext()) {
            if (prefixIt.next().getValue().owner().equals(owner)) {
                prefixIt.remove();
                removed++;
            }
        }
        return removed;
    }

    @Nullable
    public String resolve(@Nullable OfflinePlayer player, @NotNull String rawParams) {
        String lower = rawParams.toLowerCase(Locale.ROOT);
        Entry exact = exactHandlers.get(lower);
        if (exact != null) {
            return exact.resolver().resolve(player, rawParams);
        }
        String bestPrefix = null;
        Entry bestEntry = null;
        for (Map.Entry<String, Entry> entry : prefixHandlers.entrySet()) {
            String prefix = entry.getKey();
            if (lower.startsWith(prefix) && (bestPrefix == null || prefix.length() > bestPrefix.length())) {
                bestPrefix = prefix;
                bestEntry = entry.getValue();
            }
        }
        if (bestEntry != null) {
            String suffix = rawParams.substring(bestPrefix.length());
            return bestEntry.resolver().resolve(player, suffix);
        }
        return null;
    }

    @NotNull
    public Set<String> registeredExactKeys() {
        return Set.copyOf(exactHandlers.keySet());
    }

    @NotNull
    public Set<String> registeredPrefixes() {
        return Set.copyOf(prefixHandlers.keySet());
    }

    public void clear() {
        exactHandlers.clear();
        prefixHandlers.clear();
    }
}
