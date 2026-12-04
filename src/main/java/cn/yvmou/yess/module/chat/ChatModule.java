package cn.yvmou.yess.module.chat;

import cn.yvmou.ylib.command.context.CommandContext;
import cn.yvmou.ylib.command.tree.CommandNode;
import cn.yvmou.ylib.module.ModuleContext;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.EssModule;
import cn.yvmou.yess.core.ModuleIds;
import cn.yvmou.yess.sync.CrossServerMessage;
import cn.yvmou.yess.sync.NetworkPlayer;
import io.papermc.paper.chat.ChatRenderer;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.gson.GsonComponentSerializer;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import net.milkbowl.vault.permission.Permission;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.RegisteredServiceProvider;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * YEss {@code chat} 模块：MiniMessage 聊天格式、按权限组模板、防注入、敏感词过滤、冷却防刷屏、
 * {@code @玩家} 跨服提醒、跨服公屏同步以及 {@code /clearchat [-g]}。
 */
public final class ChatModule extends EssModule implements Listener {

    public static final String PERM_COLOR = "yess.chat.color";
    public static final String PERM_MINIMESSAGE = "yess.chat.minimessage";
    public static final String PERM_BYPASS_FILTER = "yess.chat.bypass-filter";
    public static final String PERM_BYPASS_COOLDOWN = "yess.chat.bypass-cooldown";
    public static final String PERM_CLEAR = "yess.chat.clear";
    public static final String PERM_CLEAR_BYPASS = "yess.chat.clear.bypass";

    public static final String ACTION_CHAT = "chat";
    public static final String ACTION_MENTION = "mention";
    public static final String ACTION_CLEAR_CHAT = "clear_chat";

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();
    private static final GsonComponentSerializer GSON = GsonComponentSerializer.gson();

    private volatile ChatConfig config;
    private volatile ChatFilter filter;
    private final Map<UUID, Long> lastChatMillis = new ConcurrentHashMap<>();

    public ChatModule(@NotNull YEssPlugin plugin) {
        super(plugin, ModuleIds.CHAT, "聊天频道与格式", "MiniMessage 聊天格式、敏感词过滤、@提醒、跨服公屏与清屏");
    }

    @Override
    protected void onModuleEnable(@NotNull ModuleContext context) {
        refreshSettings();

        context.registerListener(this);
        context.registerCommand(buildClearChatCommand());

        subscribeCrossServer(ACTION_CHAT, this::onRemoteChat);
        subscribeCrossServer(ACTION_MENTION, this::onRemoteMention);
        subscribeCrossServer(ACTION_CLEAR_CHAT, this::onRemoteClearChat);
    }

    @Override
    protected void onModuleReload() {
        refreshSettings();
    }

    @Override
    protected void onModuleDisable() {
        lastChatMillis.clear();
    }

    private void refreshSettings() {
        ChatConfig parsed = ChatConfig.from(moduleConfig());
        this.config = parsed;
        this.filter = new ChatFilter(parsed.filter());
    }

    @NotNull
    public ChatConfig chatConfig() {
        return config;
    }

    @NotNull
    public ChatFilter chatFilter() {
        return filter;
    }

    // =========================================================================
    // AsyncChatEvent 处理（运行在异步线程，严格遵守 Folia/Canvas 线程安全）
    // =========================================================================

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onAsyncChat(AsyncChatEvent event) {
        ChatConfig cfg = this.config;
        ChatFilter currentFilter = this.filter;
        if (cfg == null || currentFilter == null) {
            return;
        }

        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();

        // 1. 冷却防刷屏检查
        if (cfg.cooldown().enabled() && cfg.cooldown().millis() > 0L
                && !hasPermission(player, PERM_BYPASS_COOLDOWN)) {
            long now = System.currentTimeMillis();
            long prev = lastChatMillis.getOrDefault(uuid, 0L);
            long remainMs = (prev + cfg.cooldown().millis()) - now;
            if (remainMs > 0L) {
                event.setCancelled(true);
                String remainSec = String.format(Locale.ROOT, "%.1f", Math.max(0.1, remainMs / 1000.0));
                send(player, "cooldown", remainSec);
                return;
            }
            lastChatMillis.put(uuid, now);
        }

        // 2. 提取玩家纯文本并执行敏感词过滤
        String rawText = PLAIN.serialize(event.message());
        String processedText = rawText;
        if (!hasPermission(player, PERM_BYPASS_FILTER)) {
            ChatFilter.FilterResult result = currentFilter.filter(rawText);
            if (result.blocked()) {
                event.setCancelled(true);
                send(player, "blocked");
                return;
            }
            processedText = result.output();
        }

        // 3. 按权限安全构建玩家消息组件（防 MiniMessage 标签注入）
        boolean allowColor = hasPermission(player, PERM_COLOR);
        boolean allowMini = hasPermission(player, PERM_MINIMESSAGE);
        Component messageComp = ChatFormatter.formatPlayerMessage(processedText, allowColor, allowMini);

        // 4. @玩家提醒检测与高亮
        List<ChatFormatter.MentionCandidate> mentioned = List.of();
        if (cfg.mention().enabled()) {
            Collection<ChatFormatter.MentionCandidate> candidates = collectMentionCandidates(cfg.mention().crossServer());
            ChatFormatter.MentionResult mentionResult = ChatFormatter.applyMentions(
                    messageComp, processedText, candidates, uuid, cfg.mention()
            );
            messageComp = mentionResult.component();
            mentioned = mentionResult.mentioned();
        }

        event.message(messageComp);

        // 5. 选择权限组格式模板并渲染最终消息组件
        String localServerId = serverId();
        String serverDisplay = cfg.displayNameForServer(localServerId);
        String worldName = player.getWorld() != null ? player.getWorld().getName() : "";

        Component renderedFull;
        if (cfg.formatEnabled()) {
            String template = resolveFormatTemplate(player, cfg);
            renderedFull = ChatFormatter.renderChatTemplate(
                    template,
                    player,
                    placeholders(),
                    localServerId,
                    serverDisplay,
                    player.getName(),
                    player.displayName(),
                    worldName,
                    messageComp
            );
            final Component finalRendered = renderedFull;
            event.renderer(ChatRenderer.viewerUnaware((source, sourceDisplayName, msg) -> finalRendered));
        } else {
            renderedFull = Component.text("<" + player.getName() + "> ").append(messageComp);
        }

        // 6. 触发本地与跨服 @提醒通知
        boolean willBroadcastCrossServer = cfg.crossServerChat().enabled() && crossServer().isEnabled();
        if (!mentioned.isEmpty()) {
            notifyMentionedPlayers(player.getName(), localServerId, serverDisplay, mentioned, cfg.mention(), willBroadcastCrossServer);
        }

        // 7. 跨服公屏同步广播
        if (willBroadcastCrossServer) {
            final String finalPlainText = processedText;
            final Component finalMessageComp = messageComp;
            final Component finalFullComp = renderedFull;
            publishCrossServer(ACTION_CHAT, b -> b
                    .put("senderUuid", uuid)
                    .put("senderName", player.getName())
                    .put("serverDisplay", serverDisplay)
                    .put("plainMessage", finalPlainText)
                    .put("renderedJson", GSON.serialize(finalFullComp))
                    .put("messageJson", GSON.serialize(finalMessageComp)));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        lastChatMillis.remove(event.getPlayer().getUniqueId());
    }

    // =========================================================================
    // 跨服消息接收处理
    // =========================================================================

    private void onRemoteChat(@NotNull CrossServerMessage msg) {
        ChatConfig cfg = this.config;
        if (cfg == null || !cfg.crossServerChat().enabled()) {
            return;
        }
        String senderName = msg.getString("senderName", "Unknown");
        UUID senderUuid = msg.getUuid("senderUuid");
        String sourceServer = msg.sourceServer();
        String serverDisplay = msg.getString("serverDisplay", cfg.displayNameForServer(sourceServer));
        String plainMessage = msg.getString("plainMessage", "");
        Component renderedComp = deserializeGsonSafe(msg.getString("renderedJson"), Component.text(senderName + ": " + plainMessage));
        Component messageComp = deserializeGsonSafe(msg.getString("messageJson"), Component.text(plainMessage));

        Component output = ChatFormatter.renderCrossServerTemplate(
                cfg.crossServerChat().format(),
                sourceServer,
                serverDisplay,
                senderName,
                renderedComp,
                messageComp
        );

        for (Player online : Bukkit.getOnlinePlayers()) {
            online.sendMessage(output);
        }
        if (cfg.crossServerChat().logToConsole()) {
            Bukkit.getConsoleSender().sendMessage(output);
        }

        // 检查本服是否有被 @ 提及的在线玩家并播放提示音（切回实体线程）
        if (cfg.mention().enabled() && cfg.mention().crossServer() && !plainMessage.isEmpty()) {
            Collection<ChatFormatter.MentionCandidate> localCandidates = collectMentionCandidates(false);
            ChatFormatter.MentionResult result = ChatFormatter.applyMentions(
                    messageComp, plainMessage, localCandidates, senderUuid, cfg.mention()
            );
            for (ChatFormatter.MentionCandidate candidate : result.mentioned()) {
                Player target = Bukkit.getPlayer(candidate.uuid());
                if (target != null && target.isOnline()) {
                    notifyLocalMentionTarget(target, senderName, serverDisplay, true, cfg.mention());
                }
            }
        }
    }

    private void onRemoteMention(@NotNull CrossServerMessage msg) {
        ChatConfig cfg = this.config;
        if (cfg == null || !cfg.mention().enabled() || !cfg.mention().crossServer()) {
            return;
        }
        UUID targetUuid = msg.getUuid("targetUuid");
        if (targetUuid == null) {
            return;
        }
        Player target = Bukkit.getPlayer(targetUuid);
        if (target == null || !target.isOnline()) {
            return;
        }
        String senderName = msg.getString("senderName", "Unknown");
        String serverDisplay = msg.getString("serverDisplay", cfg.displayNameForServer(msg.sourceServer()));
        notifyLocalMentionTarget(target, senderName, serverDisplay, true, cfg.mention());
    }

    private void onRemoteClearChat(@NotNull CrossServerMessage msg) {
        String actor = msg.getString("actorName", "Console");
        String serverDisplay = msg.getString("serverDisplay", msg.sourceServer());
        clearLocalChat(actor, serverDisplay, true);
    }

    // =========================================================================
    // 命令：/clearchat [-g]（别名 cc）
    // =========================================================================

    @NotNull
    private CommandNode buildClearChatCommand() {
        return CommandNode.literal("clearchat")
                .aliases("cc")
                .description("清空聊天屏幕（支持 -g 跨服清屏）")
                .permission(PERM_CLEAR)
                .permissionDefault("op")
                .executes((sender, ctx) -> handleClearChat(sender, false))
                .then(CommandNode.literal("-g")
                        .permission(PERM_CLEAR)
                        .executes((sender, ctx) -> handleClearChat(sender, true)));
    }

    private void handleClearChat(@NotNull CommandSender sender, boolean global) {
        String actorName = sender.getName();
        String serverDisplay = config.displayNameForServer(serverId());
        if (global) {
            clearLocalChat(actorName, serverDisplay, true);
            if (crossServer().isEnabled()) {
                publishCrossServer(ACTION_CLEAR_CHAT, b -> b
                        .put("actorName", actorName)
                        .put("serverDisplay", serverDisplay));
            } else {
                send(sender, "cross-server-disabled");
            }
        } else {
            clearLocalChat(actorName, serverDisplay, false);
        }
    }

    private void clearLocalChat(@NotNull String actorName, @NotNull String serverDisplay, boolean global) {
        int lines = config != null ? config.clearChatLines() : 100;
        Component blank = Component.empty();
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (player.hasPermission(PERM_CLEAR_BYPASS)) {
                continue;
            }
            for (int i = 0; i < lines; i++) {
                player.sendMessage(blank);
            }
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (global) {
                send(player, "chat-cleared-global", actorName, serverDisplay);
            } else {
                send(player, "chat-cleared", actorName);
            }
        }
    }

    // =========================================================================
    // 内部辅助：权限组解析、@提醒候选收集、安全音效播放
    // =========================================================================

    @NotNull
    String resolveFormatTemplate(@NotNull Player player, @NotNull ChatConfig cfg) {
        if (cfg.groupFormats().isEmpty()) {
            return cfg.defaultFormat();
        }
        // 1. 优先匹配 Vault 主权限组（若服务器安装了 Vault）
        String vaultGroup = resolveVaultPrimaryGroup(player);
        if (vaultGroup != null && !vaultGroup.isBlank()) {
            for (ChatConfig.GroupFormat gf : cfg.groupFormats()) {
                if (gf.name().equalsIgnoreCase(vaultGroup)) {
                    return gf.format();
                }
            }
        }
        // 2. 按 priority 降序匹配显式权限节点（避免 OP 自动命中所有未声明权限）
        for (ChatConfig.GroupFormat gf : cfg.groupFormats()) {
            String perm = gf.permission();
            if (perm.isBlank()) {
                continue;
            }
            if ((player.isPermissionSet(perm) && player.hasPermission(perm))
                    || (!player.isOp() && player.hasPermission(perm))) {
                return gf.format();
            }
        }
        return cfg.defaultFormat();
    }

    @Nullable
    private static String resolveVaultPrimaryGroup(@NotNull Player player) {
        try {
            if (Bukkit.getServer() == null || !Bukkit.getPluginManager().isPluginEnabled("Vault")) {
                return null;
            }
            return VaultHook.getPrimaryGroup(player);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static final class VaultHook {
        @Nullable
        private static String getPrimaryGroup(Player player) {
            RegisteredServiceProvider<Permission> rsp = Bukkit.getServicesManager().getRegistration(Permission.class);
            if (rsp == null || rsp.getProvider() == null) {
                return null;
            }
            return rsp.getProvider().getPrimaryGroup(player);
        }
    }

    @NotNull
    private Collection<ChatFormatter.MentionCandidate> collectMentionCandidates(boolean includeRemote) {
        Map<UUID, ChatFormatter.MentionCandidate> map = new LinkedHashMap<>();
        String localServer = serverId();
        for (Player p : Bukkit.getOnlinePlayers()) {
            map.put(p.getUniqueId(), new ChatFormatter.MentionCandidate(p.getUniqueId(), p.getName(), localServer));
        }
        if (includeRemote) {
            for (NetworkPlayer np : networkPlayers().getOnlinePlayers()) {
                map.putIfAbsent(np.uuid(), new ChatFormatter.MentionCandidate(np.uuid(), np.name(), np.server()));
            }
        }
        return new ArrayList<>(map.values());
    }

    private void notifyMentionedPlayers(
            @NotNull String senderName,
            @NotNull String localServer,
            @NotNull String serverDisplay,
            @NotNull List<ChatFormatter.MentionCandidate> mentioned,
            @NotNull ChatConfig.MentionSettings settings,
            boolean handledByCrossServerChat
    ) {
        for (ChatFormatter.MentionCandidate target : mentioned) {
            Player localPlayer = Bukkit.getPlayer(target.uuid());
            if (localPlayer != null && localPlayer.isOnline()) {
                notifyLocalMentionTarget(localPlayer, senderName, serverDisplay, false, settings);
            } else if (settings.crossServer()
                    && !handledByCrossServerChat
                    && crossServer().isEnabled()
                    && !localServer.equalsIgnoreCase(target.server())) {
                publishCrossServerTo(target.server(), ACTION_MENTION, b -> b
                        .put("targetUuid", target.uuid())
                        .put("targetName", target.name())
                        .put("senderName", senderName)
                        .put("serverDisplay", serverDisplay));
            }
        }
    }

    private void notifyLocalMentionTarget(
            @NotNull Player target,
            @NotNull String senderName,
            @NotNull String serverDisplay,
            boolean fromRemote,
            @NotNull ChatConfig.MentionSettings settings
    ) {
        ModuleContext ctx = getContext();
        if (ctx == null) {
            return;
        }
        // Folia/Canvas 线程安全：实体音效与 ActionBar 切回目标实体线程执行
        ctx.runTask(target, () -> {
            if (!target.isOnline()) {
                return;
            }
            playSoundSafe(target, settings.sound(), settings.soundVolume(), settings.soundPitch());
            if (settings.notifyActionBar()) {
                if (fromRemote) {
                    sendActionBar(target, "mention-cross-server-actionbar", senderName, serverDisplay);
                } else {
                    sendActionBar(target, "mention-actionbar", senderName);
                }
            }
        });
    }

    static void playSoundSafe(@NotNull Player player, @Nullable String soundName, float volume, float pitch) {
        if (soundName == null || soundName.isBlank()) {
            return;
        }
        String normalized = normalizeSoundKey(soundName);
        try {
            Key key = Key.key(normalized);
            player.playSound(Sound.sound(key, Sound.Source.MASTER, volume, pitch));
        } catch (Throwable ignored) {
        }
    }

    @NotNull
    private static String normalizeSoundKey(@NotNull String raw) {
        String trimmed = raw.trim();
        if (trimmed.contains(":") || trimmed.contains(".")) {
            return trimmed.toLowerCase(Locale.ROOT);
        }
        return "minecraft:" + trimmed.toLowerCase(Locale.ROOT).replace('_', '.');
    }

    @NotNull
    private static Component deserializeGsonSafe(@Nullable String json, @NotNull Component fallback) {
        if (json == null || json.isBlank()) {
            return fallback;
        }
        try {
            return GSON.deserialize(json);
        } catch (Throwable ignored) {
            return fallback;
        }
    }
}
