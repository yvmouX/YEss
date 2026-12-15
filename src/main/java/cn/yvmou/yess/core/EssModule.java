package cn.yvmou.yess.core;

import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.database.SchemaMigration;
import cn.yvmou.ylib.event.RespawnContext;
import cn.yvmou.ylib.event.RespawnService;
import cn.yvmou.ylib.event.RespawnSubscription;
import cn.yvmou.ylib.message.MessageService;
import cn.yvmou.ylib.messaging.BusSubscription;
import cn.yvmou.ylib.module.ModuleContext;
import cn.yvmou.ylib.module.PluginModule;
import cn.yvmou.ylib.scheduler.UniversalScheduler;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.papi.PlaceholderRegistry;
import cn.yvmou.yess.storage.StorageManager;
import cn.yvmou.yess.sync.CrossServerMessage;
import cn.yvmou.yess.sync.CrossServerService;
import cn.yvmou.yess.sync.CrossServerTeleportService;
import cn.yvmou.yess.sync.NetworkPlayerTracker;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventPriority;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.logging.Level;

/**
 * YEss 功能模块统一基类（继承自 YLib {@link PluginModule}）。
 * <p>
 * 面向 20 个官方模块提供开箱即用的标准化契约：
 * <ol>
 *     <li><b>独立配置与自包含消息</b>：自动释放并加载 {@code plugins/YEss/modules/<id>.yml}，
 *         模块专属提示置于该文件的 {@code messages:} 节点下，彻底杜绝多模块争抢全局语言文件。</li>
 *     <li><b>按需建表钩子</b>：覆写 {@link #initSchema(Database)}，仅在模块首次启用时自动执行一次，未启用模块绝不污染数据库。</li>
 *     <li><b>PAPI 占位符自动托管</b>：通过 {@link #registerPlaceholder} 注册的变量在模块停用时自动注销。</li>
 *     <li><b>跨服频道自动托管</b>：通过 {@link #subscribeCrossServer} 注册的跨服监听在模块停用时自动退订。</li>
 *     <li><b>跨平台重生事件托管</b>：通过 {@link #onRespawn} / {@link #onPostRespawn} 统一适配 Paper / Folia / Canvas，停用时自动注销。</li>
 *     <li><b>传送钩子与键值状态</b>：内置 {@code player_kv} 读写便捷方法与传送前后钩子自动回收。</li>
 * </ol>
 * </p>
 */
public abstract class EssModule extends PluginModule {

    private final YEssPlugin plugin;
    private final String description;
    private volatile FileConfiguration moduleConfig = new YamlConfiguration();
    private volatile boolean schemaInitialized = false;

    protected EssModule(@NotNull YEssPlugin plugin, @NotNull String id, @NotNull String displayName) {
        this(plugin, id, displayName, "");
    }

    protected EssModule(
            @NotNull YEssPlugin plugin,
            @NotNull String id,
            @NotNull String displayName,
            @NotNull String description
    ) {
        super(id, displayName);
        this.plugin = Objects.requireNonNull(plugin, "plugin must not be null");
        this.description = description == null ? "" : description;
    }

    @Override
    @NotNull
    public String getDescription() {
        return description;
    }

    // =========================================================================
    // 生命周期模板方法（子类覆写 onModuleEnable / onModuleDisable / onModuleReload）
    // =========================================================================

    @Override
    protected final void onEnable(@NotNull ModuleContext context) throws Exception {
        reloadModuleConfig();
        if (!schemaInitialized) {
            initSchema(storage().database());
            schemaInitialized = true;
        }
        // 模块停用或启用中途失败时自动清理本模块注册的全部 PAPI 占位符
        context.addCleanup(() -> placeholders().unregisterByOwner(getId()));
        onModuleEnable(context);
    }

    @Override
    protected final void onDisable() throws Exception {
        onModuleDisable();
    }

    @Override
    protected final void onReload() throws Exception {
        reloadModuleConfig();
        onModuleReload();
    }

    /**
     * 模块独立数据表初始化钩子（仅首次启用时调用一次；未启用模块不会执行）。
     */
    protected void initSchema(@NotNull Database database) throws Exception {
    }

    /**
     * 若 JAR 中不存在 {@code modules/<id>.yml} 模板，可覆写此方法填充默认配置。
     */
    protected void populateDefaultConfig(@NotNull YamlConfiguration defaults) {
    }

    /**
     * 模块启用业务逻辑：请通过 {@code context} 注册命令、事件监听器与定时任务。
     */
    protected abstract void onModuleEnable(@NotNull ModuleContext context) throws Exception;

    /**
     * 模块停用收尾逻辑（此时上下文中注册的命令/监听/任务/清理回调尚未回收，适合先落库或恢复玩家状态）。
     */
    protected void onModuleDisable() throws Exception {
    }

    /**
     * 模块热重载逻辑（调用前 {@link #moduleConfig()} 已重新从磁盘加载）。
     */
    protected void onModuleReload() throws Exception {
    }

    // =========================================================================
    // 核心服务访问器
    // =========================================================================

    @NotNull
    protected final YEssPlugin plugin() {
        return plugin;
    }

    @NotNull
    protected final CoreConfig coreConfig() {
        return plugin.coreConfig();
    }

    @NotNull
    protected final String serverId() {
        return plugin.coreConfig().serverId();
    }

    @NotNull
    protected final UniversalScheduler scheduler() {
        return plugin.scheduler();
    }

    @NotNull
    protected final StorageManager storage() {
        return plugin.storage();
    }

    @NotNull
    protected final PlayerProfileService profiles() {
        return plugin.profiles();
    }

    @NotNull
    protected final CrossServerService crossServer() {
        return plugin.crossServer();
    }

    @NotNull
    protected final NetworkPlayerTracker networkPlayers() {
        return plugin.networkPlayers();
    }

    @NotNull
    protected final CrossServerTeleportService teleportService() {
        return plugin.teleportService();
    }

    @NotNull
    protected final MessageService coreMessages() {
        return plugin.coreMessages();
    }

    @NotNull
    protected final PlaceholderRegistry placeholders() {
        return plugin.placeholders();
    }

    @NotNull
    protected final SchemaMigration migration() {
        return SchemaMigration.create("yess:" + getId());
    }

    // =========================================================================
    // 模块独立配置管理（plugins/YEss/modules/<id>.yml）
    // =========================================================================

    @NotNull
    public final String getConfigResourcePath() {
        return "modules/" + getId() + ".yml";
    }

    @NotNull
    public final File getConfigFile() {
        return new File(new File(plugin.getDataFolder(), "modules"), getId() + ".yml");
    }

    @NotNull
    public final FileConfiguration moduleConfig() {
        return moduleConfig;
    }

    public final void reloadModuleConfig() {
        File file = getConfigFile();
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        String resourcePath = getConfigResourcePath();
        if (!file.exists()) {
            try (InputStream in = plugin.getResource(resourcePath)) {
                if (in != null) {
                    Files.copy(in, file.toPath(), StandardCopyOption.REPLACE_EXISTING);
                } else {
                    YamlConfiguration generated = new YamlConfiguration();
                    populateDefaultConfig(generated);
                    generated.save(file);
                }
            } catch (IOException ex) {
                plugin.getLogger().log(Level.WARNING, "释放模块默认配置失败: " + resourcePath, ex);
            }
        }

        YamlConfiguration loaded = YamlConfiguration.loadConfiguration(file);
        try (InputStream defStream = plugin.getResource(resourcePath)) {
            if (defStream != null) {
                try (InputStreamReader reader = new InputStreamReader(defStream, StandardCharsets.UTF_8)) {
                    YamlConfiguration defaults = YamlConfiguration.loadConfiguration(reader);
                    loaded.setDefaults(defaults);
                }
            }
        } catch (IOException ex) {
            plugin.getLogger().log(Level.WARNING, "加载模块内置默认配置失败: " + resourcePath, ex);
        }
        this.moduleConfig = loaded;
    }

    public final void saveModuleConfig() {
        File file = getConfigFile();
        File parent = file.getParentFile();
        if (parent != null && !parent.exists()) {
            parent.mkdirs();
        }
        try {
            moduleConfig.save(file);
        } catch (IOException ex) {
            plugin.getLogger().log(Level.SEVERE, "保存模块配置失败: " + file.getName(), ex);
        }
    }

    // =========================================================================
    // 模块自包含消息发送（优先读取 modules/<id>.yml 的 messages.<key>）
    // =========================================================================

    @Nullable
    protected final String lookupModuleMessageTemplate(@NotNull String key) {
        String path = key.startsWith("messages.") ? key : "messages." + key;
        return moduleConfig.getString(path);
    }

    /**
     * 判断指定消息键是否已被显式设为静默（空字符串或纯空白）。
     * <p>
     * 优先检查模块配置 {@code modules/<id>.yml} 的 {@code messages.<key>}；
     * 若模块未定义该键，则回退检查核心语言文件（仅在核心键存在时检查，避免重复缺失键告警）。
     * </p>
     */
    protected final boolean isMessageSilenced(@Nullable CommandSender sender, @NotNull String key) {
        String tpl = lookupModuleMessageTemplate(key);
        if (tpl != null) {
            return tpl.isBlank();
        }
        return isCoreMessageSilenced(sender, key);
    }

    private boolean isCoreMessageSilenced(@Nullable CommandSender sender, @NotNull String key) {
        MessageService core = coreMessages();
        if (!core.has(key)) {
            return false;
        }
        String rendered = sender != null ? core.raw(sender, key) : core.raw(key);
        return rendered.isBlank();
    }

    @NotNull
    protected final Component modulePrefix(@NotNull CommandSender sender) {
        String customPrefix = moduleConfig.getString("messages.prefix");
        if (customPrefix != null) {
            return customPrefix.isEmpty() ? Component.empty() : ComponentFormatter.format(customPrefix);
        }
        return coreMessages().component(sender, "prefix");
    }

    @NotNull
    protected final Component component(@NotNull String key, @NotNull Object... args) {
        String tpl = lookupModuleMessageTemplate(key);
        if (tpl != null) {
            return ComponentFormatter.format(tpl, args);
        }
        return coreMessages().component(key, args);
    }

    @NotNull
    protected final Component component(@NotNull CommandSender sender, @NotNull String key, @NotNull Object... args) {
        String tpl = lookupModuleMessageTemplate(key);
        if (tpl != null) {
            return ComponentFormatter.format(tpl, args);
        }
        return coreMessages().component(sender, key, args);
    }

    /**
     * 发送带前缀的模块消息（优先读 {@code modules/<id>.yml} 的 {@code messages.<key>}，缺失时回退核心语言文件）。
     * 若模板为空字符串或纯空白则静默跳过（不发前缀、不发空行、不回退核心语言）。
     */
    protected final void send(@NotNull CommandSender sender, @NotNull String key, @NotNull Object... args) {
        String tpl = lookupModuleMessageTemplate(key);
        if (tpl != null) {
            if (tpl.isBlank()) {
                return;
            }
            Component body = ComponentFormatter.format(tpl, args);
            coreMessages().sendComponent(sender, modulePrefix(sender).append(body));
            return;
        }
        String customPrefix = moduleConfig.getString("messages.prefix");
        if (customPrefix == null) {
            coreMessages().send(sender, key, args);
            return;
        }
        if (isCoreMessageSilenced(sender, key)) {
            return;
        }
        Component body = coreMessages().component(sender, key, args);
        coreMessages().sendComponent(sender, modulePrefix(sender).append(body));
    }

    /**
     * 发送不带前缀的模块消息（模板为空字符串或纯空白时静默跳过）。
     */
    protected final void sendPlain(@NotNull CommandSender sender, @NotNull String key, @NotNull Object... args) {
        String tpl = lookupModuleMessageTemplate(key);
        if (tpl != null) {
            if (tpl.isBlank()) {
                return;
            }
            coreMessages().sendComponent(sender, ComponentFormatter.format(tpl, args));
            return;
        }
        if (isCoreMessageSilenced(sender, key)) {
            return;
        }
        coreMessages().sendComponent(sender, coreMessages().component(sender, key, args));
    }

    /**
     * 发送任意 MiniMessage 文本（自动附加模块前缀；文本为空或纯空白时静默跳过）。
     */
    protected final void sendRaw(@NotNull CommandSender sender, @NotNull String miniMessageTemplate, @NotNull Object... args) {
        if (miniMessageTemplate.isBlank()) {
            return;
        }
        Component body = ComponentFormatter.format(miniMessageTemplate, args);
        coreMessages().sendComponent(sender, modulePrefix(sender).append(body));
    }

    /**
     * 直接发送核心语言文件消息（如 {@code common.no-permission}；模板为空或纯空白时静默跳过）。
     */
    protected final void sendCore(@NotNull CommandSender sender, @NotNull String coreKey, @NotNull Object... args) {
        coreMessages().send(sender, coreKey, args);
    }

    protected final void sendActionBar(@NotNull Player player, @NotNull String key, @NotNull Object... args) {
        String tpl = lookupModuleMessageTemplate(key);
        if (tpl != null) {
            if (tpl.isBlank()) {
                return;
            }
            player.sendActionBar(ComponentFormatter.format(tpl, args));
        } else {
            coreMessages().sendActionBar(player, key, args);
        }
    }

    protected final void sendTitle(
            @NotNull Player player,
            @Nullable String titleKey,
            @Nullable String subtitleKey,
            int fadeInTicks,
            int stayTicks,
            int fadeOutTicks,
            @NotNull Object... args
    ) {
        boolean hasTitle = titleKey != null && !titleKey.isBlank() && !isMessageSilenced(player, titleKey);
        boolean hasSubtitle = subtitleKey != null && !subtitleKey.isBlank() && !isMessageSilenced(player, subtitleKey);
        if (!hasTitle && !hasSubtitle) {
            return;
        }
        Component title = hasTitle ? component(player, titleKey, args) : Component.empty();
        Component subtitle = hasSubtitle ? component(player, subtitleKey, args) : Component.empty();
        Title.Times times = Title.Times.times(
                Duration.ofMillis(Math.max(0, fadeInTicks) * 50L),
                Duration.ofMillis(Math.max(0, stayTicks) * 50L),
                Duration.ofMillis(Math.max(0, fadeOutTicks) * 50L)
        );
        player.showTitle(Title.title(title, subtitle, times));
    }

    // =========================================================================
    // PAPI 占位符托管（模块停用自动清理）
    // =========================================================================

    protected final void registerPlaceholder(@NotNull String exactKey, @NotNull Function<OfflinePlayer, String> resolver) {
        requireContext();
        placeholders().registerExact(getId(), exactKey, resolver);
    }

    protected final void registerPlaceholder(@NotNull String exactKey, @NotNull PlaceholderRegistry.PlaceholderResolver resolver) {
        requireContext();
        placeholders().registerExact(getId(), exactKey, resolver);
    }

    protected final void registerPlaceholderPrefix(
            @NotNull String prefix,
            @NotNull BiFunction<OfflinePlayer, String, String> resolver
    ) {
        requireContext();
        placeholders().registerPrefix(getId(), prefix, resolver);
    }

    // =========================================================================
    // 跨服消息托管（模块停用自动退订）
    // =========================================================================

    @NotNull
    protected final BusSubscription subscribeCrossServer(
            @NotNull String action,
            @NotNull Consumer<CrossServerMessage> handler
    ) {
        ModuleContext ctx = requireContext();
        BusSubscription sub = crossServer().subscribe(getId(), action, handler);
        return ctx.trackCloseable(sub);
    }

    @NotNull
    protected final BusSubscription subscribeAllCrossServer(@NotNull Consumer<CrossServerMessage> handler) {
        ModuleContext ctx = requireContext();
        BusSubscription sub = crossServer().subscribeModule(getId(), handler);
        return ctx.trackCloseable(sub);
    }

    protected final void publishCrossServer(
            @NotNull String action,
            @NotNull Consumer<CrossServerMessage.Builder> payloadBuilder
    ) {
        crossServer().publish(getId(), action, payloadBuilder);
    }

    protected final void publishCrossServerTo(
            @NotNull String targetServer,
            @NotNull String action,
            @NotNull Consumer<CrossServerMessage.Builder> payloadBuilder
    ) {
        crossServer().publishTo(targetServer, getId(), action, payloadBuilder);
    }

    // =========================================================================
    // 传送钩子托管（模块停用自动注销）
    // =========================================================================

    @NotNull
    protected final AutoCloseable registerPreTeleportHook(@NotNull CrossServerTeleportService.PreTeleportHook hook) {
        ModuleContext ctx = requireContext();
        return ctx.trackCloseable(teleportService().registerPreTeleportHook(hook));
    }

    @NotNull
    protected final AutoCloseable registerPostTeleportHook(@NotNull CrossServerTeleportService.PostTeleportHook hook) {
        ModuleContext ctx = requireContext();
        return ctx.trackCloseable(teleportService().registerPostTeleportHook(hook));
    }

    // =========================================================================
    // 跨平台重生事件托管（Paper / Folia / Canvas 统一桥接，模块停用自动注销）
    // =========================================================================

    @NotNull
    protected final RespawnService respawnService() {
        return plugin.ylib().getRespawnService();
    }

    @NotNull
    protected final RespawnSubscription onRespawn(@NotNull Consumer<RespawnContext> handler) {
        return requireContext().onRespawn(handler);
    }

    @NotNull
    protected final RespawnSubscription onRespawn(
            @NotNull EventPriority priority,
            @NotNull Consumer<RespawnContext> handler
    ) {
        return requireContext().onRespawn(priority, handler);
    }

    @NotNull
    protected final RespawnSubscription onPostRespawn(@NotNull Consumer<RespawnContext> handler) {
        return requireContext().onPostRespawn(handler);
    }

    @NotNull
    protected final RespawnSubscription onPostRespawn(
            @NotNull EventPriority priority,
            @NotNull Consumer<RespawnContext> handler
    ) {
        return requireContext().onPostRespawn(priority, handler);
    }

    // =========================================================================
    // 模块专属 player_kv 持久化便捷读写（以模块 ID 作为 namespace）
    // =========================================================================

    @NotNull
    protected final CompletableFuture<Optional<String>> getPlayerKv(@NotNull UUID playerUuid, @NotNull String key) {
        return storage().getPlayerKvAsync(playerUuid, getId(), key);
    }

    @NotNull
    protected final CompletableFuture<Void> setPlayerKv(@NotNull UUID playerUuid, @NotNull String key, @NotNull String value) {
        return storage().setPlayerKvAsync(playerUuid, getId(), key, value);
    }

    @NotNull
    protected final CompletableFuture<Boolean> getPlayerFlag(@NotNull UUID playerUuid, @NotNull String key, boolean defaultValue) {
        return storage().getPlayerFlagAsync(playerUuid, getId(), key, defaultValue);
    }

    @NotNull
    protected final CompletableFuture<Void> setPlayerFlag(@NotNull UUID playerUuid, @NotNull String key, boolean value) {
        return storage().setPlayerFlagAsync(playerUuid, getId(), key, value);
    }

    @NotNull
    protected final CompletableFuture<Boolean> deletePlayerKv(@NotNull UUID playerUuid, @NotNull String key) {
        return storage().deletePlayerKvAsync(playerUuid, getId(), key);
    }

    @NotNull
    protected final CompletableFuture<Map<String, String>> getPlayerKvAll(@NotNull UUID playerUuid) {
        return storage().getPlayerKvNamespaceAsync(playerUuid, getId());
    }

    // =========================================================================
    // 权限与命令发送者校验便捷方法
    // =========================================================================

    protected final boolean hasPermission(@NotNull CommandSender sender, @NotNull String permission) {
        return sender.hasPermission(permission) || sender.hasPermission("yess.admin");
    }

    /**
     * 显式权限判定（不因 {@code yess.admin} 或 OP 默认通配而放行）。
     * <p>
     * 适用于禁飞、禁鞘翅等在生存模式下对 OP 同样生效的世界限制绕过权限：
     * 非 OP 走常规 {@link Player#hasPermission(String)}；OP 仅当该权限节点被显式设为 {@code true} 时放行。
     * </p>
     */
    protected final boolean hasExplicitPermission(@NotNull Player player, @NotNull String permission) {
        if (player.isPermissionSet(permission)) {
            return player.hasPermission(permission);
        }
        return !player.isOp() && player.hasPermission(permission);
    }

    protected final boolean requirePermission(@NotNull CommandSender sender, @NotNull String permission) {
        if (hasPermission(sender, permission)) {
            return true;
        }
        sendCore(sender, "common.no-permission");
        return false;
    }

    @Nullable
    protected final Player requirePlayer(@NotNull CommandSender sender) {
        if (sender instanceof Player player) {
            return player;
        }
        sendCore(sender, "common.player-only");
        return null;
    }
}
