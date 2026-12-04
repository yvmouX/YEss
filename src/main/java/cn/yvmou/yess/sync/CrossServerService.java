package cn.yvmou.yess.sync;

import cn.yvmou.ylib.messaging.BusMessage;
import cn.yvmou.ylib.messaging.BusSubscription;
import cn.yvmou.ylib.messaging.CrossServerBus;
import cn.yvmou.ylib.messaging.CrossServerMode;
import cn.yvmou.ylib.messaging.ProxyBridge;
import cn.yvmou.yess.core.CoreConfig;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * YEss 跨服通信服务，封装 YLib {@link CrossServerBus} 与 {@link ProxyBridge}。
 * <p>
 * 提供按 {@code module + action} 路由的 JSON 消息发布与订阅（模块间完全隔离），
 * 并在订阅句柄关闭时自动退订释放，防止模块热停用后产生残留回调。
 * </p>
 */
public final class CrossServerService implements AutoCloseable {

    public static final String CORE_MODULE = "_core";
    private static final String ACTION_WILDCARD = "*";

    private final Plugin plugin;
    private final CrossServerBus bus;
    private final Supplier<CoreConfig> configSupplier;
    private final Logger logger;

    private final Map<String, ModuleChannelState> moduleChannels = new ConcurrentHashMap<>();
    private final AtomicBoolean proxyChannelRegistered = new AtomicBoolean(false);

    public CrossServerService(
            @Nullable Plugin plugin,
            @NotNull CrossServerBus bus,
            @NotNull Supplier<CoreConfig> configSupplier,
            @NotNull Logger logger
    ) {
        this.plugin = plugin;
        this.bus = Objects.requireNonNull(bus, "bus must not be null");
        this.configSupplier = Objects.requireNonNull(configSupplier, "configSupplier must not be null");
        this.logger = Objects.requireNonNull(logger, "logger must not be null");
    }

    public void start() {
        if (plugin != null && configSupplier.get().crossServer().enabled()) {
            try {
                ProxyBridge.registerChannel(plugin);
                proxyChannelRegistered.set(true);
            } catch (Throwable ex) {
                logger.log(Level.WARNING, "注册 BungeeCord/Velocity 代理切服通道失败", ex);
            }
        }
        bus.start();
    }

    @Override
    public void close() {
        for (ModuleChannelState state : moduleChannels.values()) {
            state.closeUnderlying();
        }
        moduleChannels.clear();
        try {
            bus.close();
        } catch (Throwable ex) {
            logger.log(Level.WARNING, "关闭跨服消息总线时发生异常", ex);
        }
        if (plugin != null && proxyChannelRegistered.compareAndSet(true, false)) {
            try {
                ProxyBridge.unregisterChannel(plugin);
            } catch (Throwable ignored) {
            }
        }
    }

    public boolean isEnabled() {
        return configSupplier.get().crossServer().enabled() && bus.getMode() != CrossServerMode.NONE;
    }

    public boolean isRunning() {
        return bus.isRunning();
    }

    @NotNull
    public CrossServerMode mode() {
        return bus.getMode();
    }

    @NotNull
    public String serverId() {
        return configSupplier.get().serverId();
    }

    @NotNull
    public String describe() {
        return bus.describe();
    }

    @NotNull
    public CrossServerBus rawBus() {
        return bus;
    }

    // ==================== 消息发布 ====================

    public void publish(@NotNull CrossServerMessage message) {
        Objects.requireNonNull(message, "message must not be null");
        if (!isEnabled()) {
            return;
        }
        bus.publish(busChannelForModule(message.module()), message.toJson());
    }

    public void publish(
            @NotNull String module,
            @NotNull String action,
            @NotNull Consumer<CrossServerMessage.Builder> payloadBuilder
    ) {
        if (!isEnabled()) {
            return;
        }
        CrossServerMessage.Builder builder = CrossServerMessage.builder(serverId(), module, action);
        payloadBuilder.accept(builder);
        publish(builder.build());
    }

    public void publishTo(
            @NotNull String targetServer,
            @NotNull String module,
            @NotNull String action,
            @NotNull Consumer<CrossServerMessage.Builder> payloadBuilder
    ) {
        if (!isEnabled()) {
            return;
        }
        CrossServerMessage.Builder builder = CrossServerMessage.builder(serverId(), module, action)
                .targetServer(targetServer);
        payloadBuilder.accept(builder);
        publish(builder.build());
    }

    // ==================== 模块级隔离订阅 ====================

    /**
     * 订阅指定模块的特定 {@code action} 跨服消息。
     */
    @NotNull
    public BusSubscription subscribe(
            @NotNull String module,
            @NotNull String action,
            @NotNull Consumer<CrossServerMessage> handler
    ) {
        Objects.requireNonNull(module, "module must not be null");
        Objects.requireNonNull(action, "action must not be null");
        Objects.requireNonNull(handler, "handler must not be null");
        return registerHandler(module, action, handler);
    }

    /**
     * 订阅指定模块的全部跨服消息（任意 {@code action}）。
     */
    @NotNull
    public BusSubscription subscribeModule(
            @NotNull String module,
            @NotNull Consumer<CrossServerMessage> handler
    ) {
        Objects.requireNonNull(module, "module must not be null");
        Objects.requireNonNull(handler, "handler must not be null");
        return registerHandler(module, ACTION_WILDCARD, handler);
    }

    // ==================== 代理端切服桥接 ====================

    public boolean connectPlayer(@NotNull Player player, @NotNull String targetServer) {
        Objects.requireNonNull(player, "player must not be null");
        Objects.requireNonNull(targetServer, "targetServer must not be null");
        if (plugin == null) {
            return false;
        }
        if (!proxyChannelRegistered.get()) {
            try {
                ProxyBridge.registerChannel(plugin);
                proxyChannelRegistered.set(true);
            } catch (Throwable ex) {
                logger.log(Level.WARNING, "按需注册代理切服通道失败", ex);
                return false;
            }
        }
        return ProxyBridge.connect(plugin, player, targetServer);
    }

    public boolean connectOtherPlayer(@NotNull Player carrier, @NotNull String targetPlayerName, @NotNull String targetServer) {
        Objects.requireNonNull(carrier, "carrier must not be null");
        if (plugin == null) {
            return false;
        }
        if (!proxyChannelRegistered.get()) {
            try {
                ProxyBridge.registerChannel(plugin);
                proxyChannelRegistered.set(true);
            } catch (Throwable ex) {
                logger.log(Level.WARNING, "按需注册代理切服通道失败", ex);
                return false;
            }
        }
        return ProxyBridge.connectOther(plugin, carrier, targetPlayerName, targetServer);
    }

    // ==================== 内部路由 ====================

    @NotNull
    public static String busChannelForModule(@NotNull String module) {
        return "mod:" + module;
    }

    private BusSubscription registerHandler(String module, String action, Consumer<CrossServerMessage> handler) {
        ModuleChannelState state = moduleChannels.computeIfAbsent(module, this::createChannelState);
        HandlerEntry entry = new HandlerEntry(action, handler);
        state.handlers.add(entry);

        String channelName = busChannelForModule(module) + "#" + action;
        return new BusSubscription() {
            private final AtomicBoolean active = new AtomicBoolean(true);

            @Override
            public @NotNull String getChannel() {
                return channelName;
            }

            @Override
            public boolean isActive() {
                return active.get();
            }

            @Override
            public void unsubscribe() {
                if (!active.compareAndSet(true, false)) {
                    return;
                }
                state.handlers.remove(entry);
                cleanupChannelIfEmpty(module, state);
            }

            @Override
            public void close() {
                unsubscribe();
            }
        };
    }

    private ModuleChannelState createChannelState(String module) {
        ModuleChannelState state = new ModuleChannelState();
        String busChannel = busChannelForModule(module);
        state.underlying = bus.subscribe(busChannel, msg -> handleIncoming(module, state, msg));
        return state;
    }

    private void cleanupChannelIfEmpty(String module, ModuleChannelState state) {
        if (state.handlers.isEmpty()) {
            moduleChannels.computeIfPresent(module, (k, existing) -> {
                if (existing == state && existing.handlers.isEmpty()) {
                    existing.closeUnderlying();
                    return null;
                }
                return existing;
            });
        }
    }

    private void handleIncoming(String module, ModuleChannelState state, BusMessage raw) {
        if (raw == null || raw.getPayload() == null || raw.getPayload().isBlank()) {
            return;
        }
        CrossServerMessage message;
        try {
            message = CrossServerMessage.fromJson(raw.getPayload());
        } catch (Exception ex) {
            logger.log(Level.WARNING, "解析模块 '" + module + "' 的跨服消息失败: " + ex.getMessage());
            return;
        }
        String localServer = serverId();
        if (localServer.equalsIgnoreCase(message.sourceServer())) {
            return;
        }
        if (!message.isAddressedTo(localServer)) {
            return;
        }
        for (HandlerEntry entry : state.handlers) {
            if (ACTION_WILDCARD.equals(entry.action) || entry.action.equals(message.action())) {
                try {
                    entry.handler.accept(message);
                } catch (Throwable ex) {
                    logger.log(Level.SEVERE, "处理模块 '" + module + "' 跨服动作 '" + message.action() + "' 异常", ex);
                }
            }
        }
    }

    private record HandlerEntry(@NotNull String action, @NotNull Consumer<CrossServerMessage> handler) {
    }

    private static final class ModuleChannelState {
        final List<HandlerEntry> handlers = new CopyOnWriteArrayList<>();
        volatile BusSubscription underlying;

        void closeUnderlying() {
            BusSubscription sub = underlying;
            underlying = null;
            if (sub != null) {
                try {
                    sub.unsubscribe();
                } catch (Throwable ignored) {
                }
            }
        }
    }
}
