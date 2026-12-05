package cn.yvmou.yess.module.announcement;

import cn.yvmou.ylib.command.args.Argument;
import cn.yvmou.ylib.command.context.CommandContext;
import cn.yvmou.ylib.command.tree.CommandNode;
import cn.yvmou.ylib.module.ModuleContext;
import cn.yvmou.ylib.scheduler.UniversalTask;
import cn.yvmou.ylib.text.TextRenderer;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.EssModule;
import cn.yvmou.yess.core.ModuleIds;
import cn.yvmou.yess.sync.CrossServerMessage;
import me.clip.placeholderapi.PlaceholderAPI;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.sound.Sound;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * YEss {@code announcement} 模块：定时自动公告、跨服广播、欢迎页与 MOTD/Rules、自定义进退服消息。
 * <p>
 * 内部 4 大子能力（{@code scheduler} / {@code broadcast} / {@code welcome} / {@code event-messages}）
 * 各自拥有独立开关，未开启的子功能不会注册其命令与定时任务，热重载时自动按最新配置重新绑定。
 * </p>
 */
public final class AnnouncementModule extends EssModule implements Listener {

    public static final String PERM_TOGGLE = "yess.announce.toggle";
    public static final String PERM_SEND = "yess.announce.send";
    public static final String PERM_BROADCAST = "yess.announce.broadcast";
    public static final String PERM_MOTD = "yess.announce.motd";
    public static final String PERM_RULES = "yess.announce.rules";

    public static final String KV_ENABLED = "enabled";

    public static final String ACTION_BROADCAST = "broadcast";
    public static final String ACTION_ANNOUNCE_SEND = "announce_send";
    public static final String ACTION_TOGGLE_SYNC = "toggle_sync";

    private static final MiniMessage MINI = MiniMessage.miniMessage();
    private static final Pattern YESS_PLACEHOLDER_PATTERN = Pattern.compile("%yess_([a-zA-Z0-9_]+)%");

    private volatile AnnouncementConfig config;
    private volatile AnnouncementRotation rotation;
    private volatile UniversalTask schedulerTask;

    private final Map<UUID, Boolean> announceEnabledCache = new ConcurrentHashMap<>();
    private final Map<UUID, Set<BossBar>> activeBossBars = new ConcurrentHashMap<>();

    public AnnouncementModule(@NotNull YEssPlugin plugin) {
        super(plugin, ModuleIds.ANNOUNCEMENT, "定时公告与广播", "定时自动公告、跨服广播、欢迎页 MOTD/Rules 与自定义进退服消息");
    }

    @Override
    protected void onModuleEnable(@NotNull ModuleContext context) {
        context.registerListener(this);
        subscribeCrossServer(ACTION_BROADCAST, this::onRemoteBroadcast);
        subscribeCrossServer(ACTION_ANNOUNCE_SEND, this::onRemoteAnnounceSend);
        subscribeCrossServer(ACTION_TOGGLE_SYNC, this::onRemoteToggleSync);

        applySubFeatures(context);

        for (Player player : Bukkit.getOnlinePlayers()) {
            loadToggleAsync(player.getUniqueId());
        }
    }

    @Override
    protected void onModuleReload() {
        clearAllBossBars();
        ModuleContext ctx = getContext();
        if (ctx != null) {
            teardownSubFeatures(ctx);
            applySubFeatures(ctx);
        }
    }

    @Override
    protected void onModuleDisable() {
        cancelSchedulerTask();
        clearAllBossBars();
        announceEnabledCache.clear();
    }

    @NotNull
    public AnnouncementConfig announcementConfig() {
        return config;
    }

    @NotNull
    public AnnouncementRotation rotation() {
        return rotation;
    }

    public boolean isPlayerAnnounceEnabled(@NotNull UUID uuid) {
        return announceEnabledCache.getOrDefault(uuid, true);
    }

    // =========================================================================
    // 子功能按开关动态绑定 / 卸载
    // =========================================================================

    private void applySubFeatures(@NotNull ModuleContext context) {
        AnnouncementConfig cfg = AnnouncementConfig.from(moduleConfig());
        this.config = cfg;
        this.rotation = new AnnouncementRotation(cfg.scheduler().entries(), cfg.scheduler().mode());

        // 1. 定时公告子功能
        if (cfg.scheduler().enabled()) {
            context.registerCommand(buildAnnounceCommand());
            registerPlaceholder("announce_enabled", player -> {
                if (player == null) {
                    return "on";
                }
                return isPlayerAnnounceEnabled(player.getUniqueId()) ? "on" : "off";
            });
            startSchedulerTask(context, cfg.scheduler());
        }

        // 2. 跨服广播子功能
        if (cfg.broadcast().enabled()) {
            context.registerCommand(buildBroadcastCommand());
        }

        // 3. 欢迎页与 /motd /rules 子功能
        if (cfg.welcome().enabled()) {
            context.registerCommand(buildMotdCommand());
            context.registerCommand(buildRulesCommand());
        }
    }

    private void teardownSubFeatures(@NotNull ModuleContext context) {
        cancelSchedulerTask();
        context.unregisterCommand("announce");
        context.unregisterCommand("broadcast");
        context.unregisterCommand("motd");
        context.unregisterCommand("rules");
        placeholders().unregisterByOwner(getId());
    }

    private void startSchedulerTask(@NotNull ModuleContext context, @NotNull AnnouncementConfig.SchedulerSettings sched) {
        cancelSchedulerTask();
        if (!sched.enabled() || sched.entries().isEmpty()) {
            return;
        }
        long periodTicks = Math.max(100L, sched.intervalSeconds() * 20L);
        this.schedulerTask = context.runTimerAsync(this::runScheduledTick, periodTicks, periodTicks);
    }

    private void cancelSchedulerTask() {
        UniversalTask task = this.schedulerTask;
        this.schedulerTask = null;
        if (task != null) {
            try {
                task.cancel();
            } catch (Throwable ignored) {
            }
        }
    }

    private void runScheduledTick() {
        AnnouncementConfig cfg = this.config;
        AnnouncementRotation rot = this.rotation;
        if (cfg == null || rot == null || !cfg.scheduler().enabled() || rot.isEmpty()) {
            return;
        }
        Collection<? extends Player> online = Bukkit.getOnlinePlayers();
        if (online.size() < cfg.scheduler().minPlayers()) {
            return;
        }
        rot.nextEntry().ifPresent(entry -> deliverEntryToOnline(entry, true));
    }

    // =========================================================================
    // 命令构建
    // =========================================================================

    @NotNull
    private CommandNode buildAnnounceCommand() {
        Argument<Integer> indexArg = Argument.integer("index")
                .suggests((sender, ctx, current) -> {
                    AnnouncementRotation rot = this.rotation;
                    if (rot == null || rot.isEmpty()) {
                        return List.of();
                    }
                    List<String> list = new ArrayList<>(rot.size());
                    for (int i = 1; i <= rot.size(); i++) {
                        String s = String.valueOf(i);
                        if (s.startsWith(current)) {
                            list.add(s);
                        }
                    }
                    return list;
                });

        return CommandNode.literal("announce")
                .aliases("ann")
                .description("公告免打扰开关与管理员手动触发")
                .executes((sender, ctx) -> send(sender, "help"))
                .then(CommandNode.literal("toggle")
                        .description("开关定时自动公告接收")
                        .permission(PERM_TOGGLE)
                        .permissionDefault("true")
                        .executes(this::handleAnnounceToggle))
                .then(CommandNode.literal("list")
                        .description("查看已配置的定时公告序号列表")
                        .permission(PERM_SEND)
                        .permissionDefault("op")
                        .executes(this::handleAnnounceList))
                .then(CommandNode.literal("send")
                        .description("手动触发指定序号的公告")
                        .permission(PERM_SEND)
                        .permissionDefault("op")
                        .then(CommandNode.argument(indexArg)
                                .permission(PERM_SEND)
                                .executes((sender, ctx) -> handleAnnounceSend(sender, ctx, false))
                                .then(CommandNode.literal("-g")
                                        .permission(PERM_SEND)
                                        .executes((sender, ctx) -> handleAnnounceSend(sender, ctx, true)))));
    }

    @NotNull
    private CommandNode buildBroadcastCommand() {
        Argument<String> msgArg = Argument.greedyString("message");

        return CommandNode.literal("broadcast")
                .aliases("bc", "sayall")
                .description("发送跨服全网广播（加 -l 仅限本服）")
                .permission(PERM_BROADCAST)
                .permissionDefault("op")
                .then(CommandNode.literal("-l")
                        .permission(PERM_BROADCAST)
                        .then(CommandNode.argument(msgArg)
                                .permission(PERM_BROADCAST)
                                .executes((sender, ctx) -> handleBroadcast(sender, ctx, true))))
                .then(CommandNode.argument(msgArg)
                        .permission(PERM_BROADCAST)
                        .executes((sender, ctx) -> handleBroadcast(sender, ctx, false)));
    }

    @NotNull
    private CommandNode buildMotdCommand() {
        return CommandNode.literal("motd")
                .description("查看服务器欢迎信息")
                .permission(PERM_MOTD)
                .permissionDefault("true")
                .executes(this::handleMotd);
    }

    @NotNull
    private CommandNode buildRulesCommand() {
        return CommandNode.literal("rules")
                .description("查看服务器规则")
                .permission(PERM_RULES)
                .permissionDefault("true")
                .executes(this::handleRules);
    }

    // =========================================================================
    // 命令执行逻辑
    // =========================================================================

    private void handleAnnounceToggle(@NotNull CommandSender sender, @NotNull CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        UUID uuid = player.getUniqueId();
        boolean next = !isPlayerAnnounceEnabled(uuid);
        announceEnabledCache.put(uuid, next);
        setPlayerFlag(uuid, KV_ENABLED, next).thenRun(() -> {
            send(player, next ? "toggle-on" : "toggle-off");
            publishCrossServer(ACTION_TOGGLE_SYNC, b -> b
                    .put("playerUuid", uuid)
                    .put("enabled", next));
        });
    }

    private void handleAnnounceList(@NotNull CommandSender sender, @NotNull CommandContext ctx) {
        AnnouncementConfig cfg = this.config;
        List<AnnouncementConfig.AnnouncementEntry> entries = cfg.scheduler().entries();
        if (entries.isEmpty()) {
            send(sender, "no-entries");
            return;
        }
        sendPlain(sender, "list-header", entries.size());
        for (int i = 0; i < entries.size(); i++) {
            AnnouncementConfig.AnnouncementEntry entry = entries.get(i);
            String preview = TextRenderer.strip(entry.previewText());
            if (preview.length() > 48) {
                preview = preview.substring(0, 48) + "...";
            }
            sendPlain(sender, "list-entry", i + 1, entry.type().name(), preview);
        }
    }

    private void handleAnnounceSend(@NotNull CommandSender sender, @NotNull CommandContext ctx, boolean global) {
        int index = ctx.getRequired("index");
        AnnouncementRotation rot = this.rotation;
        if (rot == null || rot.isEmpty()) {
            send(sender, "no-entries");
            return;
        }
        Optional<AnnouncementConfig.AnnouncementEntry> opt = rot.getByOneBasedIndex(index);
        if (opt.isEmpty()) {
            send(sender, "invalid-index", index, rot.size());
            return;
        }
        deliverEntryToOnline(opt.get(), false);
        if (global && crossServer().isEnabled()) {
            publishCrossServer(ACTION_ANNOUNCE_SEND, b -> b.put("index", index));
            send(sender, "send-success-global", index);
        } else {
            send(sender, "send-success", index);
        }
    }

    private void handleBroadcast(@NotNull CommandSender sender, @NotNull CommandContext ctx, boolean localOnly) {
        String rawMessage = ctx.getRequired("message");
        if (rawMessage.isBlank()) {
            sendCore(sender, "common.invalid-args", "/broadcast [-l] <message>");
            return;
        }
        AnnouncementConfig.BroadcastSettings bc = config.broadcast();
        boolean sendCrossServer = !localOnly && bc.crossServer() && crossServer().isEnabled();
        String senderName = sender.getName();
        String srcServer = serverId();

        deliverLocalBroadcast(rawMessage, senderName, srcServer, sendCrossServer);
        if (sendCrossServer) {
            publishCrossServer(ACTION_BROADCAST, b -> b
                    .put("senderName", senderName)
                    .put("message", rawMessage));
        }
    }

    private void handleMotd(@NotNull CommandSender sender, @NotNull CommandContext ctx) {
        Player player = (sender instanceof Player p) ? p : null;
        for (String line : config.welcome().motd()) {
            coreMessages().sendComponent(sender, renderPlayerTemplate(line, player));
        }
    }

    private void handleRules(@NotNull CommandSender sender, @NotNull CommandContext ctx) {
        Player player = (sender instanceof Player p) ? p : null;
        for (String line : config.welcome().rules()) {
            coreMessages().sendComponent(sender, renderPlayerTemplate(line, player));
        }
    }

    // =========================================================================
    // 玩家加入 / 退出监听（欢迎页 + 可选进退服消息 + 免打扰状态加载）
    // =========================================================================

    @EventHandler(priority = EventPriority.HIGH)
    public void onPlayerJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        AnnouncementConfig cfg = this.config;
        if (cfg == null) {
            return;
        }
        boolean firstJoin = !player.hasPlayedBefore();

        if (cfg.scheduler().enabled()) {
            loadToggleAsync(player.getUniqueId());
        }

        // 4. 自定义进服消息（仅当 event-messages.enabled == true 时接管，默认 false 不干扰其他插件）
        if (cfg.eventMessages().enabled()) {
            String template = firstJoin && !cfg.eventMessages().firstJoin().isBlank()
                    ? cfg.eventMessages().firstJoin()
                    : cfg.eventMessages().join();
            if (template.isBlank()) {
                if (cfg.eventMessages().suppressWhenEmpty()) {
                    event.joinMessage(null);
                }
            } else {
                event.joinMessage(renderPlayerTemplate(template, player));
            }
        }

        // 3. 欢迎页（Folia 安全：延迟到实体线程发送）
        if (cfg.welcome().enabled()) {
            AnnouncementConfig.WelcomeProfile profile = firstJoin ? cfg.welcome().firstJoin() : cfg.welcome().join();
            ModuleContext ctx = getContext();
            if (ctx != null) {
                long delay = Math.max(1L, cfg.welcome().delayTicks());
                ctx.runLater(player, () -> {
                    if (!player.isOnline()) {
                        return;
                    }
                    deliverWelcomeProfile(player, profile);
                }, delay);
            }
            if (firstJoin && !profile.broadcast().isBlank()) {
                Component bc = renderPlayerTemplate(profile.broadcast(), player);
                for (Player online : Bukkit.getOnlinePlayers()) {
                    online.sendMessage(bc);
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPlayerQuit(PlayerQuitEvent event) {
        Player player = event.getPlayer();
        UUID uuid = player.getUniqueId();
        announceEnabledCache.remove(uuid);
        clearBossBarsFor(player);

        AnnouncementConfig cfg = this.config;
        if (cfg != null && cfg.eventMessages().enabled()) {
            String template = cfg.eventMessages().quit();
            if (template.isBlank()) {
                if (cfg.eventMessages().suppressWhenEmpty()) {
                    event.quitMessage(null);
                }
            } else {
                event.quitMessage(renderPlayerTemplate(template, player));
            }
        }
    }

    // =========================================================================
    // 跨服回调
    // =========================================================================

    private void onRemoteBroadcast(@NotNull CrossServerMessage msg) {
        AnnouncementConfig cfg = this.config;
        if (cfg == null || !cfg.broadcast().enabled()) {
            return;
        }
        String senderName = msg.getString("senderName", "Console");
        String rawMessage = msg.getString("message", "");
        if (rawMessage.isBlank()) {
            return;
        }
        deliverLocalBroadcast(rawMessage, senderName, msg.sourceServer(), true);
    }

    private void onRemoteAnnounceSend(@NotNull CrossServerMessage msg) {
        AnnouncementConfig cfg = this.config;
        AnnouncementRotation rot = this.rotation;
        if (cfg == null || rot == null || !cfg.scheduler().enabled()) {
            return;
        }
        int index = msg.getInt("index", -1);
        rot.getByOneBasedIndex(index).ifPresent(entry -> deliverEntryToOnline(entry, false));
    }

    private void onRemoteToggleSync(@NotNull CrossServerMessage msg) {
        UUID uuid = msg.getUuid("playerUuid");
        if (uuid != null) {
            announceEnabledCache.put(uuid, msg.getBoolean("enabled", true));
        }
    }

    // =========================================================================
    // 公告与欢迎内容渲染投递（全面 Folia 实体线程安全）
    // =========================================================================

    public void deliverEntryToOnline(@NotNull AnnouncementConfig.AnnouncementEntry entry, boolean respectToggle) {
        ModuleContext ctx = getContext();
        if (ctx == null) {
            return;
        }
        for (Player player : Bukkit.getOnlinePlayers()) {
            if (respectToggle && !isPlayerAnnounceEnabled(player.getUniqueId())) {
                continue;
            }
            if (!entry.permission().isBlank() && !player.hasPermission(entry.permission())) {
                continue;
            }
            ctx.runTask(player, () -> {
                if (!player.isOnline()) {
                    return;
                }
                deliverEntryToPlayer(ctx, player, entry);
            });
        }
    }

    private void deliverEntryToPlayer(
            @NotNull ModuleContext ctx,
            @NotNull Player player,
            @NotNull AnnouncementConfig.AnnouncementEntry entry
    ) {
        switch (entry.type()) {
            case CHAT -> {
                for (String line : entry.lines()) {
                    player.sendMessage(renderPlayerTemplate(line, player));
                }
            }
            case ACTION_BAR -> {
                if (!entry.message().isBlank()) {
                    player.sendActionBar(renderPlayerTemplate(entry.message(), player));
                }
            }
            case TITLE -> {
                if (!entry.title().isBlank() || !entry.subtitle().isBlank()) {
                    Component title = renderPlayerTemplate(entry.title(), player);
                    Component subtitle = renderPlayerTemplate(entry.subtitle(), player);
                    Title.Times times = Title.Times.times(
                            Duration.ofMillis(entry.fadeInTicks() * 50L),
                            Duration.ofMillis(entry.stayTicks() * 50L),
                            Duration.ofMillis(entry.fadeOutTicks() * 50L)
                    );
                    player.showTitle(Title.title(title, subtitle, times));
                }
            }
            case BOSS_BAR -> {
                Component title = renderPlayerTemplate(entry.message(), player);
                BossBar bar = BossBar.bossBar(title, 1.0f, entry.bossBarColor(), entry.bossBarOverlay());
                player.showBossBar(bar);
                UUID uid = player.getUniqueId();
                activeBossBars.computeIfAbsent(uid, k -> ConcurrentHashMap.newKeySet()).add(bar);
                long delayTicks = Math.max(20L, entry.bossBarDurationSeconds() * 20L);
                ctx.runLater(player, () -> hideBossBar(player, bar), delayTicks);
            }
        }
        if (!entry.sound().isBlank()) {
            playSoundSafe(player, entry.sound(), entry.soundVolume(), entry.soundPitch());
        }
    }

    private void deliverLocalBroadcast(
            @NotNull String rawMessage,
            @NotNull String senderName,
            @NotNull String sourceServer,
            boolean isGlobalStyle
    ) {
        AnnouncementConfig.BroadcastSettings bc = config.broadcast();
        String template = isGlobalStyle ? bc.format() : bc.localFormat();
        Component msgComp = parseMiniSafe(rawMessage);
        Component full = renderBroadcastTemplate(template, msgComp, senderName, sourceServer);

        ModuleContext ctx = getContext();
        for (Player player : Bukkit.getOnlinePlayers()) {
            player.sendMessage(full);
            if (!bc.sound().isBlank() && ctx != null) {
                ctx.runTask(player, () -> {
                    if (player.isOnline()) {
                        playSoundSafe(player, bc.sound(), bc.soundVolume(), bc.soundPitch());
                    }
                });
            }
        }
        if (bc.logToConsole()) {
            Bukkit.getConsoleSender().sendMessage(full);
        }
    }

    private void deliverWelcomeProfile(@NotNull Player player, @NotNull AnnouncementConfig.WelcomeProfile profile) {
        for (String line : profile.lines()) {
            player.sendMessage(renderPlayerTemplate(line, player));
        }
        if (!profile.title().isBlank() || !profile.subtitle().isBlank()) {
            Component title = renderPlayerTemplate(profile.title(), player);
            Component subtitle = renderPlayerTemplate(profile.subtitle(), player);
            Title.Times times = Title.Times.times(
                    Duration.ofMillis(profile.fadeInTicks() * 50L),
                    Duration.ofMillis(profile.stayTicks() * 50L),
                    Duration.ofMillis(profile.fadeOutTicks() * 50L)
            );
            player.showTitle(Title.title(title, subtitle, times));
        }
        if (!profile.sound().isBlank()) {
            playSoundSafe(player, profile.sound(), profile.soundVolume(), profile.soundPitch());
        }
    }

    // =========================================================================
    // BossBar 生命周期与清理
    // =========================================================================

    private void hideBossBar(@NotNull Player player, @NotNull BossBar bar) {
        Set<BossBar> bars = activeBossBars.get(player.getUniqueId());
        if (bars != null) {
            bars.remove(bar);
        }
        try {
            if (player.isOnline()) {
                player.hideBossBar(bar);
            }
        } catch (Throwable ignored) {
        }
    }

    private void clearBossBarsFor(@NotNull Player player) {
        Set<BossBar> bars = activeBossBars.remove(player.getUniqueId());
        if (bars == null) {
            return;
        }
        for (BossBar bar : bars) {
            try {
                player.hideBossBar(bar);
            } catch (Throwable ignored) {
            }
        }
    }

    private void clearAllBossBars() {
        for (Map.Entry<UUID, Set<BossBar>> entry : activeBossBars.entrySet()) {
            Player player = Bukkit.getPlayer(entry.getKey());
            if (player != null && player.isOnline()) {
                for (BossBar bar : entry.getValue()) {
                    try {
                        player.hideBossBar(bar);
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        activeBossBars.clear();
    }

    // =========================================================================
    // 模板与 PAPI 解析辅助
    // =========================================================================

    private void loadToggleAsync(@NotNull UUID uuid) {
        getPlayerFlag(uuid, KV_ENABLED, true).thenAccept(val -> announceEnabledCache.put(uuid, val));
    }

    @NotNull
    private Component renderBroadcastTemplate(
            @NotNull String template,
            @NotNull Component messageComponent,
            @NotNull String senderName,
            @NotNull String sourceServer
    ) {
        String normalized = TextRenderer.normalize(template)
                .replace("{message}", "<yess_bc_msg>")
                .replace("{sender}", "<yess_bc_sender>")
                .replace("{server}", "<yess_bc_server>");
        TagResolver resolver = TagResolver.builder()
                .resolver(Placeholder.component("yess_bc_msg", messageComponent))
                .resolver(Placeholder.component("yess_bc_sender", Component.text(senderName)))
                .resolver(Placeholder.component("yess_bc_server", Component.text(sourceServer)))
                .build();
        try {
            return MINI.deserialize(normalized, resolver);
        } catch (Exception ignored) {
            return messageComponent;
        }
    }

    @NotNull
    Component renderPlayerTemplate(@NotNull String template, @Nullable Player player) {
        if (template.isEmpty()) {
            return Component.empty();
        }
        String resolved = resolvePlaceholders(template, player);
        String playerName = player != null ? player.getName() : "Console";
        String worldName = (player != null && player.getWorld() != null) ? player.getWorld().getName() : "";

        String normalized = TextRenderer.normalize(resolved)
                .replace("{player}", "<yess_a_player>")
                .replace("{world}", "<yess_a_world>")
                .replace("{server}", "<yess_a_server>");
        TagResolver resolver = TagResolver.builder()
                .resolver(Placeholder.component("yess_a_player", Component.text(playerName)))
                .resolver(Placeholder.component("yess_a_world", Component.text(worldName)))
                .resolver(Placeholder.component("yess_a_server", Component.text(serverId())))
                .build();
        try {
            return MINI.deserialize(normalized, resolver);
        } catch (Exception ignored) {
            return Component.text(resolved);
        }
    }

    @NotNull
    private String resolvePlaceholders(@NotNull String raw, @Nullable Player player) {
        if (raw.indexOf('%') < 0) {
            return raw;
        }
        String out = raw;
        if (player != null && isPlaceholderApiAvailable()) {
            try {
                out = PlaceholderApiHook.setPlaceholders(player, out);
            } catch (Throwable ignored) {
            }
        }
        if (out.contains("%yess_")) {
            Matcher matcher = YESS_PLACEHOLDER_PATTERN.matcher(out);
            StringBuilder sb = new StringBuilder(out.length());
            int lastEnd = 0;
            while (matcher.find()) {
                sb.append(out, lastEnd, matcher.start());
                String key = matcher.group(1);
                String val = placeholders().resolve(player, key);
                sb.append(val != null ? val : matcher.group(0));
                lastEnd = matcher.end();
            }
            sb.append(out, lastEnd, out.length());
            out = sb.toString();
        }
        return out;
    }

    @NotNull
    private static Component parseMiniSafe(@NotNull String raw) {
        if (raw.isEmpty()) {
            return Component.empty();
        }
        try {
            return MINI.deserialize(TextRenderer.normalize(raw));
        } catch (Exception ignored) {
            return Component.text(raw);
        }
    }

    private static void playSoundSafe(@NotNull Player player, @NotNull String soundName, float volume, float pitch) {
        if (soundName.isBlank()) {
            return;
        }
        try {
            String normalized = (soundName.contains(":") || soundName.contains("."))
                    ? soundName.trim().toLowerCase(Locale.ROOT)
                    : "minecraft:" + soundName.trim().toLowerCase(Locale.ROOT).replace('_', '.');
            player.playSound(Sound.sound(Key.key(normalized), Sound.Source.MASTER, volume, pitch));
        } catch (Throwable ignored) {
        }
    }

    private static boolean isPlaceholderApiAvailable() {
        try {
            return Bukkit.getServer() != null
                    && Bukkit.getPluginManager() != null
                    && Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI");
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static final class PlaceholderApiHook {
        private static String setPlaceholders(Player player, String text) {
            return PlaceholderAPI.setPlaceholders(player, text);
        }
    }
}
