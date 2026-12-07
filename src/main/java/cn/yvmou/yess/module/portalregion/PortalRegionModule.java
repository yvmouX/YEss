package cn.yvmou.yess.module.portalregion;

import cn.yvmou.ylib.module.ModuleContext;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.EssModule;
import cn.yvmou.yess.core.ModuleIds;
import cn.yvmou.yess.core.ServerLocation;
import cn.yvmou.yess.sync.TeleportOptions;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityPortalEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerPortalEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.logging.Logger;

/**
 * 区域传送门与原版维度传送门控制模块（{@code portal-region}）。
 * <p>
 * 彻底重构旧版 {@code PortalListener} 与 {@code PlayerPortalListener}：
 * <ul>
 *     <li>多区域命名 AABB 传送门（{@code SERVER} / {@code COMMAND_CONSOLE} / {@code COMMAND_PLAYER} / {@code TELEPORT}），
 *         移动事件入口先严格比对方块整数坐标，按世界 O(1) 索引，零性能浪费。</li>
 *     <li>原版下界门 / 末地门 / 末地折跃门分世界精细禁用，支持 {@code yess.portal.bypass} 绕过与冷却防刷屏提示。</li>
 * </ul>
 * </p>
 */
public final class PortalRegionModule extends EssModule {

    public static final String PERM_BYPASS = "yess.portal.bypass";

    private volatile PortalConfigSnapshot config = PortalConfigSnapshot.empty();
    private final Map<UUID, Map<String, Long>> regionCooldowns = new ConcurrentHashMap<>();
    private final Map<UUID, Long> denyNotifyCooldowns = new ConcurrentHashMap<>();

    public PortalRegionModule(@NotNull YEssPlugin plugin) {
        super(plugin, ModuleIds.PORTAL_REGION, "区域与维度传送门", "高性能 AABB 区域传送门与原版维度传送门分世界控制");
    }

    @Override
    protected void onModuleEnable(@NotNull ModuleContext context) {
        this.config = PortalConfigSnapshot.load(moduleConfig(), serverId(), plugin().getLogger());
        context.registerListener(new PortalRegionListener());
    }

    @Override
    protected void onModuleReload() {
        this.config = PortalConfigSnapshot.load(moduleConfig(), serverId(), plugin().getLogger());
    }

    @Override
    protected void onModuleDisable() {
        regionCooldowns.clear();
        denyNotifyCooldowns.clear();
    }

    @NotNull
    public List<PortalRegion> getLoadedRegions() {
        return config.allRegions();
    }

    @NotNull
    public VanillaPortalRules getVanillaPortalRules() {
        return config.vanillaRules();
    }

    // =========================================================================
    // 事件监听
    // =========================================================================

    private final class PortalRegionListener implements Listener {

        @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
        public void onPlayerMove(PlayerMoveEvent event) {
            // 严格优先比对方块整数坐标：视角转动或方块内微移直接零分配返回
            Location from = event.getFrom();
            Location to = event.getTo();
            if (to == null) {
                return;
            }
            int toX = to.getBlockX();
            int toY = to.getBlockY();
            int toZ = to.getBlockZ();
            if (from.getBlockX() == toX && from.getBlockY() == toY && from.getBlockZ() == toZ) {
                return;
            }

            World world = to.getWorld();
            if (world == null) {
                return;
            }

            PortalConfigSnapshot snap = config;
            List<PortalRegion> worldRegions = snap.regionsForWorld(world.getName());
            if (worldRegions.isEmpty()) {
                return;
            }

            Player player = event.getPlayer();
            long now = System.currentTimeMillis();

            for (PortalRegion region : worldRegions) {
                if (!region.containsBlock(toX, toY, toZ)) {
                    continue;
                }
                if (isOnRegionCooldown(player.getUniqueId(), region.id(), now)) {
                    continue;
                }
                if (region.permission() != null && !hasPermission(player, region.permission())) {
                    if (shouldNotifyDenied(player.getUniqueId(), snap.vanillaRules().notifyCooldownSeconds(), now)) {
                        send(player, "region-no-permission", region.id());
                    }
                    continue;
                }

                markRegionCooldown(player.getUniqueId(), region.id(), region.cooldownSeconds(), now);
                triggerRegion(player, region);
                return;
            }
        }

        @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
        public void onPlayerPortal(PlayerPortalEvent event) {
            PortalConfigSnapshot snap = config;
            VanillaPortalRules rules = snap.vanillaRules();
            if (!rules.enabled()) {
                return;
            }

            Optional<VanillaPortalRules.VanillaPortalType> optType =
                    VanillaPortalRules.VanillaPortalType.fromTeleportCause(event.getCause());
            if (optType.isEmpty()) {
                return;
            }

            Location from = event.getFrom();
            if (from.getWorld() == null) {
                return;
            }

            VanillaPortalRules.VanillaPortalType type = optType.get();
            if (!rules.isDisabled(type, from.getWorld().getName())) {
                return;
            }

            Player player = event.getPlayer();
            if (hasPermission(player, PERM_BYPASS) || hasPermission(player, type.bypassPermission())) {
                return;
            }

            event.setCancelled(true);
            long now = System.currentTimeMillis();
            if (shouldNotifyDenied(player.getUniqueId(), rules.notifyCooldownSeconds(), now)) {
                send(player, type.blockedMessageKey(), from.getWorld().getName());
            }
        }

        @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
        public void onEntityPortal(EntityPortalEvent event) {
            if (event.getEntity() instanceof Player) {
                return;
            }
            VanillaPortalRules rules = config.vanillaRules();
            if (!rules.enabled() || !rules.blockNonPlayerEntities()) {
                return;
            }
            if (event.getFrom().getWorld() == null) {
                return;
            }
            Optional<VanillaPortalRules.VanillaPortalType> optType =
                    VanillaPortalRules.VanillaPortalType.fromPortalType(event.getPortalType());
            if (optType.isPresent() && rules.isDisabled(optType.get(), event.getFrom().getWorld().getName())) {
                event.setCancelled(true);
            }
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onPlayerQuit(PlayerQuitEvent event) {
            UUID uuid = event.getPlayer().getUniqueId();
            regionCooldowns.remove(uuid);
            denyNotifyCooldowns.remove(uuid);
        }
    }

    // =========================================================================
    // 区域动作执行
    // =========================================================================

    private void triggerRegion(@NotNull Player player, @NotNull PortalRegion region) {
        if (region.message() != null) {
            sendRaw(player, region.message(), player.getName(), region.id());
        }

        switch (region.actionType()) {
            case SERVER -> {
                if (region.target().isBlank()) {
                    return;
                }
                runOnPlayer(player, () -> {
                    if (!player.isOnline()) {
                        return;
                    }
                    boolean ok = crossServer().connectPlayer(player, region.target());
                    if (ok) {
                        if (region.message() == null) {
                            send(player, "region-server-connecting", region.target());
                        }
                    } else {
                        send(player, "region-server-failed", region.target());
                    }
                });
            }
            case COMMAND_CONSOLE -> {
                List<String> cmds = collectCommands(region, player);
                if (cmds.isEmpty()) {
                    return;
                }
                // Folia/Canvas：控制台命令需在全局区域线程执行
                ModuleContext ctx = getContext();
                Runnable task = () -> {
                    for (String cmd : cmds) {
                        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
                    }
                };
                if (ctx != null) {
                    ctx.runTask(task);
                } else {
                    scheduler().runTask(task);
                }
            }
            case COMMAND_PLAYER -> {
                List<String> cmds = collectCommands(region, player);
                if (cmds.isEmpty()) {
                    return;
                }
                runOnPlayer(player, () -> {
                    if (!player.isOnline()) {
                        return;
                    }
                    for (String cmd : cmds) {
                        player.performCommand(cmd);
                    }
                });
            }
            case TELEPORT -> {
                ServerLocation dest = region.destination();
                if (dest == null) {
                    return;
                }
                TeleportOptions opts = TeleportOptions.builder()
                        .bypassWarmup(true)
                        .safeLocation(false)
                        .suppressSuccessMessage(region.message() != null)
                        .reason("portal:" + region.id())
                        .build();
                teleportService().teleport(player, dest, opts);
            }
        }
    }

    private List<String> collectCommands(@NotNull PortalRegion region, @NotNull Player player) {
        List<String> raw = new ArrayList<>();
        if (!region.target().isBlank()) {
            raw.add(region.target());
        }
        raw.addAll(region.commands());

        String worldName = player.getWorld().getName();
        List<String> resolved = new ArrayList<>(raw.size());
        for (String line : raw) {
            if (line == null || line.isBlank()) {
                continue;
            }
            String cmd = line.trim();
            if (cmd.startsWith("/")) {
                cmd = cmd.substring(1).trim();
            }
            cmd = cmd.replace("%player%", player.getName())
                    .replace("%uuid%", player.getUniqueId().toString())
                    .replace("%world%", worldName)
                    .replace("%region%", region.id());
            if (!cmd.isBlank()) {
                resolved.add(cmd);
            }
        }
        return resolved;
    }

    private boolean isOnRegionCooldown(@NotNull UUID uuid, @NotNull String regionId, long nowMillis) {
        Map<String, Long> map = regionCooldowns.get(uuid);
        if (map == null) {
            return false;
        }
        return map.getOrDefault(regionId, 0L) > nowMillis;
    }

    private void markRegionCooldown(@NotNull UUID uuid, @NotNull String regionId, int cooldownSec, long nowMillis) {
        long durationMs = Math.max(250L, cooldownSec * 1000L);
        regionCooldowns.computeIfAbsent(uuid, k -> new ConcurrentHashMap<>())
                .put(regionId, nowMillis + durationMs);
    }

    private boolean shouldNotifyDenied(@NotNull UUID uuid, int cooldownSec, long nowMillis) {
        long cdMs = Math.max(500L, cooldownSec * 1000L);
        Long next = denyNotifyCooldowns.get(uuid);
        if (next != null && next > nowMillis) {
            return false;
        }
        denyNotifyCooldowns.put(uuid, nowMillis + cdMs);
        return true;
    }

    private void runOnPlayer(@NotNull Player player, @NotNull Runnable action) {
        ModuleContext ctx = getContext();
        if (ctx != null) {
            ctx.runTask(player, action);
        } else {
            scheduler().runTask(player, action);
        }
    }

    // =========================================================================
    // 配置解析快照（同时支持 regions 列表与 regions 映射段）
    // =========================================================================

    static final class PortalConfigSnapshot {
        private final List<PortalRegion> allRegions;
        private final Map<String, List<PortalRegion>> enabledByWorldLower;
        private final VanillaPortalRules vanillaRules;

        private PortalConfigSnapshot(
                List<PortalRegion> allRegions,
                Map<String, List<PortalRegion>> enabledByWorldLower,
                VanillaPortalRules vanillaRules
        ) {
            this.allRegions = allRegions;
            this.enabledByWorldLower = enabledByWorldLower;
            this.vanillaRules = vanillaRules;
        }

        static PortalConfigSnapshot empty() {
            return new PortalConfigSnapshot(List.of(), Map.of(), VanillaPortalRules.empty());
        }

        List<PortalRegion> allRegions() {
            return allRegions;
        }

        List<PortalRegion> regionsForWorld(@NotNull String worldName) {
            return enabledByWorldLower.getOrDefault(worldName.toLowerCase(Locale.ROOT), List.of());
        }

        VanillaPortalRules vanillaRules() {
            return vanillaRules;
        }

        static PortalConfigSnapshot load(@NotNull FileConfiguration cfg, @NotNull String defaultServerId, @NotNull Logger logger) {
            List<PortalRegion> regions = new ArrayList<>();

            // 1. 支持列表写法：regions: [ { id: ..., world: ..., min: ..., max: ... } ]
            if (cfg.isList("regions")) {
                List<Map<?, ?>> list = cfg.getMapList("regions");
                int idx = 0;
                for (Map<?, ?> rawMap : list) {
                    idx++;
                    parseRegionFromMap(rawMap, "region-" + idx, defaultServerId, logger).ifPresent(regions::add);
                }
            } else if (cfg.isConfigurationSection("regions")) {
                // 2. 同时兼容映射写法：regions: { lobby_gate: { world: ..., ... } }
                ConfigurationSection sec = cfg.getConfigurationSection("regions");
                if (sec != null) {
                    for (String key : sec.getKeys(false)) {
                        ConfigurationSection item = sec.getConfigurationSection(key);
                        if (item != null) {
                            parseRegionFromMap(item.getValues(false), key, defaultServerId, logger).ifPresent(regions::add);
                        }
                    }
                }
            }

            Map<String, List<PortalRegion>> byWorld = new HashMap<>();
            for (PortalRegion region : regions) {
                if (!region.enabled()) {
                    continue;
                }
                byWorld.computeIfAbsent(region.world().toLowerCase(Locale.ROOT), k -> new ArrayList<>()).add(region);
            }
            Map<String, List<PortalRegion>> immutableByWorld = new HashMap<>(byWorld.size());
            for (Map.Entry<String, List<PortalRegion>> e : byWorld.entrySet()) {
                immutableByWorld.put(e.getKey(), Collections.unmodifiableList(e.getValue()));
            }

            // 3. 原版传送门分世界控制规则
            boolean vpEnabled = cfg.getBoolean("vanilla-portals.enabled", true);
            int notifyCd = cfg.getInt("vanilla-portals.notify-cooldown-seconds", 3);
            boolean blockEntities = cfg.getBoolean("vanilla-portals.block-non-player-entities", false);
            Map<VanillaPortalRules.VanillaPortalType, List<String>> disabledMap =
                    new EnumMap<>(VanillaPortalRules.VanillaPortalType.class);
            for (VanillaPortalRules.VanillaPortalType type : VanillaPortalRules.VanillaPortalType.values()) {
                disabledMap.put(type, cfg.getStringList("vanilla-portals.disabled-worlds." + type.configKey()));
            }

            return new PortalConfigSnapshot(
                    Collections.unmodifiableList(regions),
                    Collections.unmodifiableMap(immutableByWorld),
                    new VanillaPortalRules(vpEnabled, notifyCd, blockEntities, disabledMap)
            );
        }

        private static Optional<PortalRegion> parseRegionFromMap(
                Map<?, ?> map,
                String fallbackId,
                String defaultServerId,
                Logger logger
        ) {
            String id = getString(map, "id", fallbackId);
            boolean enabled = getBoolean(map, "enabled", true);
            String world = getString(map, "world", "");
            if (world.isBlank()) {
                logger.warning("[portal-region] 忽略缺少 world 的区域配置: " + id);
                return Optional.empty();
            }

            Map<?, ?> minMap = asMap(map.get("min"));
            Map<?, ?> maxMap = asMap(map.get("max"));
            if (minMap == null || maxMap == null) {
                logger.warning("[portal-region] 忽略缺少 min/max 坐标的区域配置: " + id);
                return Optional.empty();
            }

            int x1 = getInt(minMap, "x", 0);
            int y1 = getInt(minMap, "y", 0);
            int z1 = getInt(minMap, "z", 0);
            int x2 = getInt(maxMap, "x", 0);
            int y2 = getInt(maxMap, "y", 0);
            int z2 = getInt(maxMap, "z", 0);

            String rawAction = getString(map, "action", "");
            Optional<PortalActionType> optAction = PortalActionType.parse(rawAction);
            if (optAction.isEmpty()) {
                logger.warning("[portal-region] 区域 '" + id + "' 的动作类型无效: " + rawAction);
                return Optional.empty();
            }
            PortalActionType action = optAction.get();

            String target = getString(map, "target", "");
            List<String> commands = getStringList(map.get("commands"));
            int cooldown = getInt(map, "cooldown-seconds", 3);
            String permission = getString(map, "permission", "");
            String message = getString(map, "message", "");

            ServerLocation dest = null;
            if (action == PortalActionType.TELEPORT) {
                Map<?, ?> tpMap = asMap(map.get("destination"));
                if (tpMap == null) {
                    tpMap = asMap(map.get("teleport"));
                }
                if (tpMap == null) {
                    logger.warning("[portal-region] TELEPORT 区域 '" + id + "' 缺少 destination 配置");
                    return Optional.empty();
                }
                String destServer = getString(tpMap, "server", defaultServerId);
                String destWorld = getString(tpMap, "world", world);
                double dx = getDouble(tpMap, "x", 0.0);
                double dy = getDouble(tpMap, "y", 64.0);
                double dz = getDouble(tpMap, "z", 0.0);
                float yaw = (float) getDouble(tpMap, "yaw", 0.0);
                float pitch = (float) getDouble(tpMap, "pitch", 0.0);
                dest = new ServerLocation(destServer, destWorld, dx, dy, dz, yaw, pitch);
            }

            return Optional.of(new PortalRegion(
                    id, enabled, world,
                    x1, y1, z1, x2, y2, z2,
                    action, target, commands, dest,
                    cooldown, permission, message
            ));
        }

        @Nullable
        private static Map<?, ?> asMap(@Nullable Object obj) {
            if (obj instanceof Map<?, ?> m) {
                return m;
            }
            if (obj instanceof ConfigurationSection cs) {
                return cs.getValues(false);
            }
            return null;
        }

        private static String getString(Map<?, ?> map, String key, String def) {
            Object val = map.get(key);
            return val == null ? def : String.valueOf(val);
        }

        private static boolean getBoolean(Map<?, ?> map, String key, boolean def) {
            Object val = map.get(key);
            if (val instanceof Boolean b) return b;
            if (val instanceof String s) return Boolean.parseBoolean(s);
            return def;
        }

        private static int getInt(Map<?, ?> map, String key, int def) {
            Object val = map.get(key);
            if (val instanceof Number n) return n.intValue();
            if (val instanceof String s) {
                try {
                    return Integer.parseInt(s.trim());
                } catch (NumberFormatException ignored) {
                }
            }
            return def;
        }

        private static double getDouble(Map<?, ?> map, String key, double def) {
            Object val = map.get(key);
            if (val instanceof Number n) return n.doubleValue();
            if (val instanceof String s) {
                try {
                    return Double.parseDouble(s.trim());
                } catch (NumberFormatException ignored) {
                }
            }
            return def;
        }

        private static List<String> getStringList(@Nullable Object val) {
            if (!(val instanceof List<?> rawList)) {
                return List.of();
            }
            List<String> out = new ArrayList<>(rawList.size());
            for (Object item : rawList) {
                if (item != null) {
                    out.add(String.valueOf(item));
                }
            }
            return out;
        }
    }
}
