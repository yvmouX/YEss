package cn.yvmou.yess.module.afk;

import cn.yvmou.ylib.command.args.Argument;
import cn.yvmou.ylib.command.context.CommandContext;
import cn.yvmou.ylib.command.tree.CommandNode;
import cn.yvmou.ylib.module.ModuleContext;
import cn.yvmou.ylib.scheduler.UniversalTask;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.EssModule;
import cn.yvmou.yess.core.ModuleIds;
import cn.yvmou.yess.sync.CrossServerMessage;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.EntityTargetLivingEntityEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 挂机检测、保护与跨服状态同步模块（{@code afk}）。
 * <p>
 * 监听玩家移动/视角/交互/聊天/命令/背包操作更新活跃时间戳；
 * 后台异步定时扫描超时自动进入 AFK（切回实体线程执行状态变更、防推碰撞与可选超时踢出）；
 * 跨服同步 AFK 状态缓存并提供 {@code %yess_afk%} 与 {@code %yess_afk_tag%} PAPI 占位符。
 * </p>
 */
public final class AfkModule extends EssModule {

    public static final String PERM_USE = "yess.afk.use";
    public static final String PERM_BYPASS_KICK = "yess.afk.bypass-kick";
    public static final String ACTION_AFK_STATE = "afk_state";

    private final AfkStateTracker tracker = new AfkStateTracker();
    private final Set<UUID> modifiedCollidable = ConcurrentHashMap.newKeySet();
    private volatile UniversalTask scanTask;

    public AfkModule(@NotNull YEssPlugin plugin) {
        super(plugin, ModuleIds.AFK, "挂机检测与状态", "自动/手动 AFK 挂机、伤害与仇恨保护、防推动、可选超时踢出与跨服状态同步");
    }

    @Override
    protected void onModuleEnable(@NotNull ModuleContext context) {
        for (Player player : Bukkit.getOnlinePlayers()) {
            tracker.recordJoin(player.getUniqueId());
        }

        subscribeCrossServer(ACTION_AFK_STATE, this::handleRemoteAfkState);
        context.registerListener(new AfkListener());
        context.registerCommand(buildAfkCommand());

        registerPlaceholder("afk", this::resolveAfkPlaceholder);
        registerPlaceholder("afk_tag", this::resolveAfkTagPlaceholder);

        restartScanTask(context);
    }

    @Override
    protected void onModuleReload() {
        restartScanTask(requireContext());
    }

    @Override
    protected void onModuleDisable() {
        UniversalTask task = this.scanTask;
        if (task != null) {
            task.cancel();
            this.scanTask = null;
        }
        // 严禁使用 ModuleContext#runTask：ModuleManager 会在 onModuleDisable 返回后立刻取消上下文内全部任务
        for (UUID uuid : new java.util.ArrayList<>(modifiedCollidable)) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null && player.isOnline()) {
                runEntityCleanup(player, () -> {
                    if (player.isOnline()) {
                        player.setCollidable(true);
                    }
                });
            }
        }
        modifiedCollidable.clear();
        tracker.clear();
    }

    private void runEntityCleanup(@NotNull Player player, @NotNull Runnable task) {
        if (plugin().isEnabled()) {
            try {
                scheduler().runTask(player, task);
                return;
            } catch (IllegalStateException ignored) {
                // 插件正在关闭导致调度器拒收时降级处理
            }
        }
        if (!scheduler().isFolia()) {
            task.run();
        }
    }

    @NotNull
    public AfkStateTracker tracker() {
        return tracker;
    }

    public boolean isAfk(@NotNull UUID playerUuid) {
        return tracker.isAfkAnywhere(playerUuid);
    }

    private void restartScanTask(@NotNull ModuleContext context) {
        UniversalTask prev = this.scanTask;
        if (prev != null) {
            prev.cancel();
            this.scanTask = null;
        }
        long periodTicks = Math.max(20L, moduleConfig().getLong("check-interval-seconds", 5L) * 20L);
        this.scanTask = context.runTimerAsync(this::scanTimeouts, periodTicks, periodTicks);
    }

    // ==================== 命令（/afk [reason...]） ====================

    private CommandNode buildAfkCommand() {
        return CommandNode.literal("afk")
                .description("手动切换挂机状态")
                .permission(PERM_USE)
                .executes((sender, ctx) -> handleToggleAfk(sender, null))
                .then(CommandNode.argument(Argument.greedyString("reason"))
                        .permission(PERM_USE)
                        .executes((sender, ctx) -> handleToggleAfk(sender, ctx.getRequired("reason"))));
    }

    private void handleToggleAfk(@NotNull CommandSender sender, @Nullable String reason) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        requireContext().runTask(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            if (tracker.isLocalAfk(player.getUniqueId())) {
                leaveAfkOnEntityThread(player, true);
            } else {
                enterAfkOnEntityThread(player, reason);
            }
        });
    }

    // ==================== AFK 状态切换（实体线程安全） ====================

    private void enterAfkOnEntityThread(@NotNull Player player, @Nullable String reason) {
        String cleanedReason = (reason == null || reason.isBlank()) ? null : reason.trim();
        if (!tracker.enterLocalAfk(player.getUniqueId(), serverId(), cleanedReason)) {
            return;
        }

        FileConfiguration cfg = moduleConfig();
        if (cfg.getBoolean("protection.prevent-push", true)) {
            player.setCollidable(false);
            modifiedCollidable.add(player.getUniqueId());
        }

        boolean broadcastLocal = cfg.getBoolean("broadcast.local", true);
        boolean broadcastCross = cfg.getBoolean("broadcast.cross-server", false);
        if (broadcastLocal) {
            if (cleanedReason == null) {
                broadcastLocalPlain("afk-enter-broadcast", player.getName());
            } else {
                broadcastLocalPlain("afk-enter-reason-broadcast", player.getName(), cleanedReason);
            }
        } else {
            if (cleanedReason == null) {
                send(player, "afk-self-enter");
            } else {
                send(player, "afk-self-enter-reason", cleanedReason);
            }
        }

        publishCrossServer(ACTION_AFK_STATE, b -> b
                .put("uuid", player.getUniqueId())
                .put("name", player.getName())
                .put("server", serverId())
                .put("afk", true)
                .put("reason", cleanedReason)
                .put("broadcast", broadcastCross));
    }

    private void leaveAfkOnEntityThread(@NotNull Player player, boolean notify) {
        if (!tracker.exitLocalAfk(player.getUniqueId())) {
            return;
        }
        if (modifiedCollidable.remove(player.getUniqueId())) {
            player.setCollidable(true);
        }

        FileConfiguration cfg = moduleConfig();
        boolean broadcastLocal = notify && cfg.getBoolean("broadcast.local", true);
        boolean broadcastCross = notify && cfg.getBoolean("broadcast.cross-server", false);
        if (notify) {
            if (broadcastLocal) {
                broadcastLocalPlain("afk-leave-broadcast", player.getName());
            } else {
                send(player, "afk-self-leave");
            }
        }

        publishCrossServer(ACTION_AFK_STATE, b -> b
                .put("uuid", player.getUniqueId())
                .put("name", player.getName())
                .put("server", serverId())
                .put("afk", false)
                .put("broadcast", broadcastCross));
    }

    private void handleActivityOnEntityThread(@NotNull Player player) {
        if (tracker.isLocalAfk(player.getUniqueId())) {
            leaveAfkOnEntityThread(player, true);
        } else {
            tracker.touchActivity(player.getUniqueId());
        }
    }

    // ==================== 异步超时扫描 ====================

    private void scanTimeouts() {
        if (!isEnabled()) {
            return;
        }
        ModuleContext ctx = getContext();
        if (ctx == null) {
            return;
        }
        FileConfiguration cfg = moduleConfig();
        long afkTimeout = cfg.getLong("timeout-seconds", 300L);
        boolean kickEnabled = cfg.getBoolean("auto-kick.enabled", false);
        long kickTimeout = cfg.getLong("auto-kick.timeout-seconds", 900L);

        AfkStateTracker.TimeoutScanResult result = tracker.evaluateTimeouts(afkTimeout, kickEnabled, kickTimeout);

        for (UUID uuid : result.toEnterAfk()) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null && player.isOnline()) {
                ctx.runTask(player, () -> {
                    if (player.isOnline() && isEnabled()) {
                        enterAfkOnEntityThread(player, null);
                    }
                });
            }
        }
        for (UUID uuid : result.toKick()) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null && player.isOnline()) {
                ctx.runTask(player, () -> {
                    if (!player.isOnline() || !isEnabled()) {
                        return;
                    }
                    if (hasPermission(player, PERM_BYPASS_KICK)) {
                        if (!tracker.isLocalAfk(uuid)) {
                            enterAfkOnEntityThread(player, null);
                        }
                        return;
                    }
                    player.kick(component(player, "kick-message"));
                });
            }
        }
    }

    // ==================== 跨服同步与 PAPI ====================

    private void handleRemoteAfkState(@NotNull CrossServerMessage msg) {
        UUID uuid = msg.getUuid("uuid");
        String name = msg.getString("name");
        String remoteServer = msg.getString("server", msg.sourceServer());
        if (uuid == null) {
            return;
        }
        boolean afk = msg.getBoolean("afk", false);
        String reason = msg.getString("reason");
        tracker.setRemoteAfk(uuid, remoteServer, afk, reason);

        if (name != null && msg.getBoolean("broadcast", false)
                && moduleConfig().getBoolean("broadcast.cross-server", false)) {
            if (afk) {
                if (reason == null || reason.isBlank()) {
                    broadcastLocalPlain("afk-enter-cross-server", remoteServer, name);
                } else {
                    broadcastLocalPlain("afk-enter-reason-cross-server", remoteServer, name, reason);
                }
            } else {
                broadcastLocalPlain("afk-leave-cross-server", remoteServer, name);
            }
        }
    }

    private String resolveAfkPlaceholder(@Nullable OfflinePlayer player) {
        return (player != null && tracker.isAfkAnywhere(player.getUniqueId())) ? "true" : "false";
    }

    private String resolveAfkTagPlaceholder(@Nullable OfflinePlayer player) {
        if (player == null || !tracker.isAfkAnywhere(player.getUniqueId())) {
            return "";
        }
        return moduleConfig().getString("placeholder.tag", "[AFK]");
    }

    private void broadcastLocalPlain(@NotNull String key, @NotNull Object... args) {
        if (isMessageSilenced(null, key)) {
            return;
        }
        Component component = component(key, args);
        for (Player online : Bukkit.getOnlinePlayers()) {
            coreMessages().sendComponent(online, component);
        }
    }

    // ==================== 监听器 ====================

    private final class AfkListener implements Listener {

        @EventHandler(priority = EventPriority.MONITOR)
        public void onJoin(PlayerJoinEvent event) {
            tracker.recordJoin(event.getPlayer().getUniqueId());
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onQuit(PlayerQuitEvent event) {
            Player player = event.getPlayer();
            if (modifiedCollidable.remove(player.getUniqueId())) {
                player.setCollidable(true);
            }
            boolean wasAfk = tracker.recordQuit(player.getUniqueId());
            if (wasAfk) {
                publishCrossServer(ACTION_AFK_STATE, b -> b
                        .put("uuid", player.getUniqueId())
                        .put("name", player.getName())
                        .put("server", serverId())
                        .put("afk", false)
                        .put("broadcast", false));
            }
        }

        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        public void onMove(PlayerMoveEvent event) {
            Location from = event.getFrom();
            Location to = event.getTo();
            if (to == null) {
                return;
            }
            boolean blockMoved = from.getBlockX() != to.getBlockX()
                    || from.getBlockY() != to.getBlockY()
                    || from.getBlockZ() != to.getBlockZ();
            boolean looked = Float.compare(from.getYaw(), to.getYaw()) != 0
                    || Float.compare(from.getPitch(), to.getPitch()) != 0;

            FileConfiguration cfg = moduleConfig();
            boolean active = (blockMoved && cfg.getBoolean("detection.detect-move", true))
                    || (looked && cfg.getBoolean("detection.detect-look", true));
            if (!active) {
                return;
            }
            handleActivityOnEntityThread(event.getPlayer());
        }

        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        public void onInteract(PlayerInteractEvent event) {
            if (moduleConfig().getBoolean("detection.detect-interact", true)) {
                handleActivityOnEntityThread(event.getPlayer());
            }
        }

        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        public void onChat(AsyncChatEvent event) {
            if (!moduleConfig().getBoolean("detection.detect-chat", true)) {
                return;
            }
            Player player = event.getPlayer();
            if (tracker.isLocalAfk(player.getUniqueId())) {
                ModuleContext ctx = getContext();
                if (ctx != null) {
                    ctx.runTask(player, () -> {
                        if (player.isOnline()) {
                            leaveAfkOnEntityThread(player, true);
                        }
                    });
                }
            } else {
                tracker.touchActivity(player.getUniqueId());
            }
        }

        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        public void onCommand(PlayerCommandPreprocessEvent event) {
            if (!moduleConfig().getBoolean("detection.detect-command", true)) {
                return;
            }
            String lower = event.getMessage().trim().toLowerCase(Locale.ROOT);
            if (lower.equals("/afk") || lower.startsWith("/afk ")
                    || lower.equals("/yess:afk") || lower.startsWith("/yess:afk ")) {
                return;
            }
            handleActivityOnEntityThread(event.getPlayer());
        }

        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        public void onInventoryClick(InventoryClickEvent event) {
            if (moduleConfig().getBoolean("detection.detect-inventory", true)
                    && event.getWhoClicked() instanceof Player player) {
                handleActivityOnEntityThread(player);
            }
        }

        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        public void onDamage(EntityDamageEvent event) {
            if (event.getEntity() instanceof Player player
                    && tracker.isLocalAfk(player.getUniqueId())
                    && moduleConfig().getBoolean("protection.prevent-damage", true)) {
                event.setCancelled(true);
            }
        }

        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        public void onMobTarget(EntityTargetLivingEntityEvent event) {
            if (event.getTarget() instanceof Player player
                    && tracker.isLocalAfk(player.getUniqueId())
                    && moduleConfig().getBoolean("protection.prevent-mob-target", true)) {
                event.setCancelled(true);
            }
        }
    }
}
