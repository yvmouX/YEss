package cn.yvmou.yess.module.home;

import cn.yvmou.ylib.command.args.Argument;
import cn.yvmou.ylib.command.context.CommandContext;
import cn.yvmou.ylib.command.tree.CommandNode;
import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.module.ModuleContext;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.EssModule;
import cn.yvmou.yess.core.ModuleIds;
import cn.yvmou.yess.core.ServerLocation;
import cn.yvmou.yess.sync.CrossServerMessage;
import cn.yvmou.yess.sync.CrossServerTeleportService;
import cn.yvmou.yess.sync.TeleportOptions;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.permissions.Permissible;
import org.bukkit.permissions.PermissionAttachmentInfo;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.regex.Pattern;

/**
 * {@code home} 模块 — 玩家之家（跨服回家、动态权限上限、世界黑名单、PAPI 变量与跨服缓存失效同步）。
 */
public final class HomeModule extends EssModule implements Listener {

    public static final String PERM_SET = "yess.home.set";
    public static final String PERM_USE = "yess.home.use";
    public static final String PERM_DELETE = "yess.home.delete";
    public static final String PERM_LIST = "yess.home.list";
    public static final String PERM_OTHERS = "yess.home.others";
    public static final String PERM_LIMIT_PREFIX = "yess.home.limit.";
    public static final String PERM_LIMIT_UNLIMITED = "yess.home.limit.unlimited";
    public static final String PERM_BYPASS_WORLD = "yess.home.bypass-world";
    public static final String PERM_BYPASS_WARMUP = "yess.home.bypass-warmup";
    public static final String PERM_BYPASS_COOLDOWN = "yess.home.bypass-cooldown";

    public static final String ACTION_CACHE_INVALIDATE = "cache_invalidate";
    public static final int UNLIMITED = -1;

    private static final Pattern VALID_HOME_NAME = Pattern.compile("^[a-zA-Z0-9_\\-\\u4e00-\\u9fa5]{1,32}$");

    private HomeRepository repository;
    private final Map<UUID, Map<String, HomeRecord>> homeCache = new ConcurrentHashMap<>();
    private final Map<UUID, Long> cooldownExpiresAt = new ConcurrentHashMap<>();

    public HomeModule(@NotNull YEssPlugin plugin) {
        super(plugin, ModuleIds.HOME, "玩家之家", "跨服家园系统（/sethome、/home、/delhome、/homes、权限上限与 PAPI 变量）");
    }

    @Override
    protected void initSchema(@NotNull Database database) throws Exception {
        HomeRepository.migrate(migration(), database);
    }

    @Override
    protected void onModuleEnable(@NotNull ModuleContext context) {
        this.repository = new HomeRepository(storage());
        this.homeCache.clear();
        this.cooldownExpiresAt.clear();

        // 为已在线玩家预热缓存
        for (Player online : Bukkit.getOnlinePlayers()) {
            loadHomesIntoCacheAsync(online.getUniqueId());
        }

        context.registerListener(this);
        context.registerCommand(buildSetHomeCommand());
        context.registerCommand(buildHomeCommand());
        context.registerCommand(buildDelHomeCommand());
        context.registerCommand(buildHomesCommand());

        registerPlaceholder("home_count", this::resolveHomeCountPlaceholder);
        registerPlaceholder("home_max", this::resolveHomeMaxPlaceholder);

        subscribeCrossServer(ACTION_CACHE_INVALIDATE, this::handleRemoteCacheInvalidate);
    }

    @Override
    protected void onModuleDisable() {
        homeCache.clear();
        cooldownExpiresAt.clear();
    }

    // ==================== 公开辅助（供单测与扩展调用） ====================

    @NotNull
    public HomeRepository repository() {
        return repository;
    }

    /**
     * 解析指定权限主体可拥有的最大家数量（{@link #UNLIMITED} 表示无上限）。
     */
    public int resolveHomeLimit(@NotNull Permissible permissible) {
        return calculateHomeLimit(permissible, Math.max(0, moduleConfig().getInt("default-limit", 3)));
    }

    /**
     * 纯函数权限上限计算（按 {@code yess.home.limit.unlimited} > 最大 {@code yess.home.limit.<n>} > 默认值 顺序判定）。
     */
    public static int calculateHomeLimit(@NotNull Permissible permissible, int defaultLimit) {
        if (permissible.hasPermission(PERM_LIMIT_UNLIMITED) || permissible.hasPermission("yess.admin")) {
            return UNLIMITED;
        }
        int best = -1;
        for (PermissionAttachmentInfo info : permissible.getEffectivePermissions()) {
            if (!info.getValue()) {
                continue;
            }
            String perm = info.getPermission().toLowerCase(Locale.ROOT);
            if (!perm.startsWith(PERM_LIMIT_PREFIX)) {
                continue;
            }
            String suffix = perm.substring(PERM_LIMIT_PREFIX.length());
            if ("unlimited".equals(suffix) || "*".equals(suffix)) {
                return UNLIMITED;
            }
            try {
                int parsed = Integer.parseInt(suffix);
                if (parsed >= 0 && parsed > best) {
                    best = parsed;
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return best >= 0 ? best : Math.max(0, defaultLimit);
    }

    public boolean isWorldDisabled(@NotNull String worldName) {
        List<String> blacklist = moduleConfig().getStringList("disabled-worlds");
        for (String w : blacklist) {
            if (w != null && w.equalsIgnoreCase(worldName)) {
                return true;
            }
        }
        return false;
    }

    public boolean isValidHomeName(@Nullable String name) {
        if (name == null || name.isBlank()) {
            return false;
        }
        int maxLen = Math.max(1, Math.min(64, moduleConfig().getInt("max-name-length", 32)));
        String trimmed = name.trim();
        return trimmed.length() <= maxLen && VALID_HOME_NAME.matcher(trimmed).matches();
    }

    @NotNull
    public Map<String, HomeRecord> getCachedHomes(@NotNull UUID playerUuid) {
        Map<String, HomeRecord> map = homeCache.get(playerUuid);
        return map == null ? Collections.emptyMap() : Collections.unmodifiableMap(map);
    }

    // ==================== 命令构建 ====================

    private CommandNode buildSetHomeCommand() {
        Argument<String> nameArg = Argument.string("name")
                .suggests((sender, ctx, current) -> suggestPlayerHomes(sender, current));

        return CommandNode.literal("sethome")
                .description("设置一个玩家之家")
                .permission(PERM_SET)
                .permissionDefault("true")
                .executes(this::handleSetHome)
                .then(CommandNode.argument(nameArg)
                        .permission(PERM_SET)
                        .executes(this::handleSetHome));
    }

    private CommandNode buildHomeCommand() {
        Argument<String> nameArg = Argument.string("name")
                .suggests((sender, ctx, current) -> suggestPlayerHomes(sender, current));

        return CommandNode.literal("home")
                .aliases("h")
                .description("传送回已设置的玩家之家")
                .permission(PERM_USE)
                .permissionDefault("true")
                .executes(this::handleHomeDefault)
                .then(CommandNode.argument(nameArg)
                        .permission(PERM_USE)
                        .executes(this::handleHomeNamed));
    }

    private CommandNode buildDelHomeCommand() {
        Argument<String> nameArg = Argument.string("name")
                .suggests((sender, ctx, current) -> suggestPlayerHomes(sender, current));

        return CommandNode.literal("delhome")
                .aliases("rmhome")
                .description("删除指定名称的玩家之家")
                .permission(PERM_DELETE)
                .permissionDefault("true")
                .then(CommandNode.argument(nameArg)
                        .permission(PERM_DELETE)
                        .executes(this::handleDelHome));
    }

    private CommandNode buildHomesCommand() {
        Argument<String> targetArg = Argument.string("player")
                .suggests((sender, ctx, current) -> networkPlayers().matchOnlinePlayerNames(current));

        return CommandNode.literal("homes")
                .description("查看玩家之家列表（支持点击直传）")
                .permission(PERM_LIST)
                .permissionDefault("true")
                .executes(this::handleHomesSelf)
                .then(CommandNode.argument(targetArg)
                        .permission(PERM_OTHERS)
                        .permissionDefault("op")
                        .executes(this::handleHomesOther));
    }

    // ==================== 命令处理 ====================

    private void handleSetHome(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        String rawName = ctx.get("name");
        String defaultName = defaultHomeName();
        String chosen = (rawName == null || rawName.isBlank()) ? defaultName : rawName.trim();
        if (!isValidHomeName(chosen)) {
            send(player, "invalid-name", chosen);
            return;
        }
        String normalized = HomeRepository.normalizeName(chosen);
        ModuleContext mc = requireContext();

        mc.runTask(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            String worldName = player.getWorld().getName();
            if (isWorldDisabled(worldName) && !hasPermission(player, PERM_BYPASS_WORLD)) {
                send(player, "world-disabled", worldName);
                return;
            }
            ServerLocation loc = ServerLocation.fromBukkit(serverId(), player.getLocation());
            int limit = resolveHomeLimit(player);
            boolean allowOverwrite = moduleConfig().getBoolean("allow-overwrite", true);
            UUID uuid = player.getUniqueId();

            loadOrGetHomes(uuid, homes -> {
                HomeRecord existing = homes.get(normalized);
                if (existing != null && !allowOverwrite) {
                    mc.runTask(player, () -> {
                        if (player.isOnline()) {
                            send(player, "already-exists", normalized);
                        }
                    });
                    return;
                }
                if (existing == null && limit != UNLIMITED && homes.size() >= limit) {
                    mc.runTask(player, () -> {
                        if (player.isOnline()) {
                            send(player, "limit-reached", homes.size(), limit);
                        }
                    });
                    return;
                }
                long now = System.currentTimeMillis();
                long createdAt = existing != null ? existing.createdAt() : now;
                HomeRecord record = new HomeRecord(uuid, normalized, loc, createdAt, now);

                repository.upsertAsync(record).whenComplete((ignored, err) -> {
                    if (err != null) {
                        plugin().getLogger().log(Level.SEVERE, "保存玩家之家失败: " + player.getName(), err);
                        mc.runTask(player, () -> sendCore(player, "common.internal-error"));
                        return;
                    }
                    homeCache.computeIfAbsent(uuid, k -> new ConcurrentHashMap<>()).put(normalized, record);
                    publishCrossServer(ACTION_CACHE_INVALIDATE, b -> b.put("playerUuid", uuid));

                    mc.runTask(player, () -> {
                        if (player.isOnline()) {
                            send(player, existing != null ? "updated" : "created", normalized, loc.formatCoords());
                        }
                    });
                });
            });
        });
    }

    private void handleHomeDefault(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        ModuleContext mc = requireContext();
        loadOrGetHomes(player.getUniqueId(), homes -> mc.runTask(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            if (homes.isEmpty()) {
                send(player, "no-homes");
                return;
            }
            if (homes.size() == 1) {
                HomeRecord only = homes.values().iterator().next();
                teleportToHome(player, only);
                return;
            }
            String behavior = moduleConfig().getString("default-home-behavior", "list");
            if ("default".equalsIgnoreCase(behavior)) {
                HomeRecord def = homes.get(HomeRepository.normalizeName(defaultHomeName()));
                if (def != null) {
                    teleportToHome(player, def);
                    return;
                }
            }
            sendHomeList(player, player.getName(), homes, resolveHomeLimit(player), true);
        }));
    }

    private void handleHomeNamed(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        String rawName = ctx.getRequired("name");
        ModuleContext mc = requireContext();

        // 支持管理员使用 /home <player>:<homeName> 访问他人之家
        int colon = rawName.indexOf(':');
        if (colon > 0 && colon < rawName.length() - 1) {
            if (!requirePermission(player, PERM_OTHERS)) {
                return;
            }
            String ownerName = rawName.substring(0, colon).trim();
            String homeKey = HomeRepository.normalizeName(rawName.substring(colon + 1));
            profiles().resolveUuid(ownerName).whenComplete((optUuid, err) -> {
                if (err != null || optUuid == null || optUuid.isEmpty()) {
                    mc.runTask(player, () -> sendCore(player, "common.player-not-found", ownerName));
                    return;
                }
                repository.findOneAsync(optUuid.get(), homeKey).whenComplete((optHome, err2) -> mc.runTask(player, () -> {
                    if (!player.isOnline()) {
                        return;
                    }
                    if (err2 != null || optHome == null || optHome.isEmpty()) {
                        send(player, "not-found", rawName);
                        return;
                    }
                    teleportService().teleport(player, optHome.get().location(), TeleportOptions.instant("home:others:" + homeKey));
                }));
            });
            return;
        }

        String normalized = HomeRepository.normalizeName(rawName);
        loadOrGetHomes(player.getUniqueId(), homes -> mc.runTask(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            HomeRecord record = homes.get(normalized);
            if (record == null) {
                send(player, "not-found", normalized);
                return;
            }
            teleportToHome(player, record);
        }));
    }

    private void handleDelHome(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        String rawName = ctx.getRequired("name");
        String normalized = HomeRepository.normalizeName(rawName);
        UUID uuid = player.getUniqueId();
        ModuleContext mc = requireContext();

        repository.deleteAsync(uuid, normalized).whenComplete((deleted, err) -> {
            if (err != null) {
                plugin().getLogger().log(Level.SEVERE, "删除玩家之家失败: " + player.getName(), err);
                mc.runTask(player, () -> sendCore(player, "common.internal-error"));
                return;
            }
            if (!Boolean.TRUE.equals(deleted)) {
                mc.runTask(player, () -> {
                    if (player.isOnline()) {
                        send(player, "not-found", normalized);
                    }
                });
                return;
            }
            Map<String, HomeRecord> cached = homeCache.get(uuid);
            if (cached != null) {
                cached.remove(normalized);
            }
            publishCrossServer(ACTION_CACHE_INVALIDATE, b -> b.put("playerUuid", uuid));
            mc.runTask(player, () -> {
                if (player.isOnline()) {
                    send(player, "deleted", normalized);
                }
            });
        });
    }

    private void handleHomesSelf(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        ModuleContext mc = requireContext();
        loadOrGetHomes(player.getUniqueId(), homes -> mc.runTask(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            if (homes.isEmpty()) {
                send(player, "no-homes");
                return;
            }
            sendHomeList(player, player.getName(), homes, resolveHomeLimit(player), true);
        }));
    }

    private void handleHomesOther(CommandSender sender, CommandContext ctx) {
        if (!requirePermission(sender, PERM_OTHERS)) {
            return;
        }
        String targetName = ctx.getRequired("player");
        profiles().resolveUuid(targetName).whenComplete((optUuid, err) -> {
            if (err != null || optUuid == null || optUuid.isEmpty()) {
                runForSender(sender, () -> sendCore(sender, "common.player-not-found", targetName));
                return;
            }
            UUID targetUuid = optUuid.get();
            repository.findByOwnerAsync(targetUuid).whenComplete((homes, err2) -> runForSender(sender, () -> {
                if (err2 != null) {
                    sendCore(sender, "common.internal-error");
                    return;
                }
                if (homes == null || homes.isEmpty()) {
                    send(sender, "other-no-homes", targetName);
                    return;
                }
                sendHomeList(sender, targetName, homes, UNLIMITED, false);
            }));
        });
    }

    // ==================== 事件监听与跨服同步 ====================

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerJoin(PlayerJoinEvent event) {
        loadHomesIntoCacheAsync(event.getPlayer().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlayerQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        homeCache.remove(uuid);
        cooldownExpiresAt.remove(uuid);
    }

    private void handleRemoteCacheInvalidate(CrossServerMessage msg) {
        UUID uuid = msg.getUuid("playerUuid");
        if (uuid == null) {
            return;
        }
        homeCache.remove(uuid);
        Player online = Bukkit.getPlayer(uuid);
        if (online != null && online.isOnline()) {
            loadHomesIntoCacheAsync(uuid);
        }
    }

    // ==================== PAPI 占位符 ====================

    private String resolveHomeCountPlaceholder(@Nullable OfflinePlayer player) {
        if (player == null) {
            return "0";
        }
        Map<String, HomeRecord> cached = homeCache.get(player.getUniqueId());
        return String.valueOf(cached == null ? 0 : cached.size());
    }

    private String resolveHomeMaxPlaceholder(@Nullable OfflinePlayer player) {
        int def = Math.max(0, moduleConfig().getInt("default-limit", 3));
        if (player == null) {
            return String.valueOf(def);
        }
        Player online = player.getPlayer();
        if (online == null) {
            return String.valueOf(def);
        }
        int limit = resolveHomeLimit(online);
        if (limit == UNLIMITED) {
            return moduleConfig().getString("unlimited-display", "∞");
        }
        return String.valueOf(limit);
    }

    // ==================== 内部辅助方法 ====================

    private void teleportToHome(@NotNull Player player, @NotNull HomeRecord home) {
        long remaining = getRemainingCooldownSeconds(player);
        if (remaining > 0) {
            send(player, "cooldown", remaining);
            return;
        }
        TeleportOptions opts = buildTeleportOptions(player, "home:" + home.homeName());
        teleportService().teleport(player, home.location(), opts).whenComplete((res, err) -> {
            if (err == null && (res == CrossServerTeleportService.TeleportResult.SUCCESS
                    || res == CrossServerTeleportService.TeleportResult.TRANSFERRED_CROSS_SERVER)) {
                recordCooldown(player);
            }
        });
    }

    private void sendHomeList(
            @NotNull CommandSender sender,
            @NotNull String ownerName,
            @NotNull Map<String, HomeRecord> homes,
            int limit,
            boolean isSelf
    ) {
        String limitText = limit == UNLIMITED
                ? moduleConfig().getString("unlimited-display", "∞")
                : String.valueOf(limit);
        if (isSelf) {
            sendPlain(sender, "list-header", homes.size(), limitText);
        } else {
            sendPlain(sender, "list-header-other", ownerName, homes.size());
        }
        List<HomeRecord> sorted = new ArrayList<>(homes.values());
        sorted.sort((a, b) -> a.homeName().compareToIgnoreCase(b.homeName()));

        String commandPrefix = isSelf ? "/home " : "/home " + ownerName + ":";
        for (HomeRecord rec : sorted) {
            ServerLocation loc = rec.location();
            Component line = component(
                    sender,
                    isSelf ? "list-entry" : "list-entry-other",
                    rec.homeName(),
                    loc.server(),
                    loc.world(),
                    String.format(Locale.ROOT, "%.1f", loc.x()),
                    String.format(Locale.ROOT, "%.1f", loc.y()),
                    String.format(Locale.ROOT, "%.1f", loc.z()),
                    commandPrefix + rec.homeName()
            );
            coreMessages().sendComponent(sender, line);
        }
        sendPlain(sender, "list-footer");
    }

    private void loadHomesIntoCacheAsync(@NotNull UUID uuid) {
        if (repository == null) {
            return;
        }
        repository.findByOwnerAsync(uuid).whenComplete((homes, err) -> {
            if (err != null) {
                plugin().getLogger().log(Level.WARNING, "异步加载玩家之家缓存失败: " + uuid, err);
                return;
            }
            Map<String, HomeRecord> concurrent = new ConcurrentHashMap<>();
            if (homes != null) {
                concurrent.putAll(homes);
            }
            homeCache.put(uuid, concurrent);
        });
    }

    private void loadOrGetHomes(@NotNull UUID uuid, @NotNull Consumer<Map<String, HomeRecord>> callback) {
        Map<String, HomeRecord> cached = homeCache.get(uuid);
        if (cached != null) {
            callback.accept(cached);
            return;
        }
        repository.findByOwnerAsync(uuid).whenComplete((homes, err) -> {
            Map<String, HomeRecord> concurrent = new ConcurrentHashMap<>();
            if (err == null && homes != null) {
                concurrent.putAll(homes);
            }
            homeCache.put(uuid, concurrent);
            callback.accept(concurrent);
        });
    }

    private List<String> suggestPlayerHomes(@NotNull CommandSender sender, @Nullable String current) {
        if (!(sender instanceof Player player)) {
            return Collections.emptyList();
        }
        Map<String, HomeRecord> cached = homeCache.get(player.getUniqueId());
        if (cached == null || cached.isEmpty()) {
            return Collections.emptyList();
        }
        String prefix = current == null ? "" : current.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        Set<String> keys = cached.keySet();
        for (String name : keys) {
            if (name.startsWith(prefix)) {
                out.add(name);
            }
        }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    private String defaultHomeName() {
        String name = moduleConfig().getString("default-home-name", "home");
        return (name == null || name.isBlank()) ? "home" : name.trim();
    }

    private TeleportOptions buildTeleportOptions(@NotNull Player player, @NotNull String reason) {
        int warmup = moduleConfig().getInt("teleport.warmup-seconds", coreConfig().teleport().defaultWarmupSeconds());
        boolean cancelMove = moduleConfig().getBoolean("teleport.cancel-on-move", coreConfig().teleport().cancelOnMove());
        boolean cancelDamage = moduleConfig().getBoolean("teleport.cancel-on-damage", coreConfig().teleport().cancelOnDamage());
        boolean safe = moduleConfig().getBoolean("teleport.safe-location", coreConfig().teleport().safeLocationCheck());
        boolean bypassWarmup = hasPermission(player, PERM_BYPASS_WARMUP)
                || hasPermission(player, CrossServerTeleportService.PERM_BYPASS_WARMUP);
        return TeleportOptions.builder()
                .warmupSeconds(Math.max(0, warmup))
                .cancelOnMove(cancelMove)
                .cancelOnDamage(cancelDamage)
                .safeLocation(safe)
                .bypassWarmup(bypassWarmup)
                .reason(reason)
                .build();
    }

    private long getRemainingCooldownSeconds(@NotNull Player player) {
        if (hasPermission(player, PERM_BYPASS_COOLDOWN) || hasPermission(player, "yess.teleport.bypass.cooldown")) {
            return 0L;
        }
        int cd = Math.max(0, moduleConfig().getInt("teleport.cooldown-seconds", 0));
        if (cd <= 0) {
            return 0L;
        }
        Long expires = cooldownExpiresAt.get(player.getUniqueId());
        if (expires == null) {
            return 0L;
        }
        long now = System.currentTimeMillis();
        if (expires <= now) {
            cooldownExpiresAt.remove(player.getUniqueId(), expires);
            return 0L;
        }
        return (expires - now + 999L) / 1000L;
    }

    private void recordCooldown(@NotNull Player player) {
        if (hasPermission(player, PERM_BYPASS_COOLDOWN) || hasPermission(player, "yess.teleport.bypass.cooldown")) {
            return;
        }
        int cd = Math.max(0, moduleConfig().getInt("teleport.cooldown-seconds", 0));
        if (cd > 0) {
            cooldownExpiresAt.put(player.getUniqueId(), System.currentTimeMillis() + cd * 1000L);
        }
    }

    private void runForSender(@NotNull CommandSender sender, @NotNull Runnable task) {
        if (sender instanceof Player player) {
            requireContext().runTask(player, () -> {
                if (player.isOnline()) {
                    task.run();
                }
            });
        } else {
            requireContext().runTask(task);
        }
    }
}
