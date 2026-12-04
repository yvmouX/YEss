package cn.yvmou.yess.papi;

import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.PlayerProfile;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * YEss PlaceholderAPI 扩展（{@code %yess_<key>%}，{@link #persist()} = {@code true}）。
 * <p>
 * 内置核心变量并委托给 {@link PlaceholderRegistry} 解析各已启用模块动态注册的占位符；
 * 模块停用时自动清理该模块变量，零残留。
 * </p>
 */
public final class YEssPapiExpansion extends PlaceholderExpansion {

    public static final String CORE_OWNER = "_core";

    private final YEssPlugin plugin;
    private final PlaceholderRegistry registry;

    public YEssPapiExpansion(@NotNull YEssPlugin plugin, @NotNull PlaceholderRegistry registry) {
        this.plugin = Objects.requireNonNull(plugin, "plugin must not be null");
        this.registry = Objects.requireNonNull(registry, "registry must not be null");
        registerCorePlaceholders(plugin, registry);
    }

    /**
     * 将 YEss 核心占位符注册到共享 {@link PlaceholderRegistry}（即使未安装 PAPI 也可供内部与单测调用）。
     */
    public static void registerCorePlaceholders(@NotNull YEssPlugin plugin, @NotNull PlaceholderRegistry registry) {
        registry.registerExact(CORE_OWNER, "server_id", p -> plugin.coreConfig().serverId());
        registry.registerExact(CORE_OWNER, "online_network", p -> String.valueOf(plugin.networkPlayers().getOnlineCount()));
        registry.registerExact(CORE_OWNER, "online_local", p -> String.valueOf(plugin.networkPlayers().getLocalOnlineCount()));
        registry.registerExact(CORE_OWNER, "modules_enabled", p -> String.valueOf(plugin.moduleManager().getEnabledModules().size()));
        registry.registerExact(CORE_OWNER, "modules_total", p -> String.valueOf(plugin.moduleManager().getModules().size()));
        registry.registerExact(CORE_OWNER, "playtime", p -> {
            if (p == null) return "0";
            return String.valueOf(plugin.profiles().getLivePlaytimeSeconds(p.getUniqueId()));
        });
        registry.registerExact(CORE_OWNER, "playtime_formatted", p -> {
            if (p == null) return "0s";
            return PlayerProfile.formatPlaytime(plugin.profiles().getLivePlaytimeSeconds(p.getUniqueId()));
        });
        registry.registerExact(CORE_OWNER, "player_server", p -> {
            if (p == null) return "";
            return plugin.networkPlayers().getPlayerServer(p.getUniqueId()).orElse("");
        });
    }

    @Override
    @NotNull
    public String getIdentifier() {
        return "yess";
    }

    @Override
    @NotNull
    public String getAuthor() {
        return "yvmoux";
    }

    @Override
    @NotNull
    public String getVersion() {
        return plugin.getDescription().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    @Nullable
    public String onRequest(OfflinePlayer player, @NotNull String params) {
        return registry.resolve(player, params);
    }
}
