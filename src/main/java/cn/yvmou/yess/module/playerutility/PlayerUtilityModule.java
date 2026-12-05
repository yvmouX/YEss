package cn.yvmou.yess.module.playerutility;

import cn.yvmou.ylib.command.args.Argument;
import cn.yvmou.ylib.command.context.CommandContext;
import cn.yvmou.ylib.command.tree.CommandNode;
import cn.yvmou.ylib.event.RespawnContext;
import cn.yvmou.ylib.event.RespawnSubscription;
import cn.yvmou.ylib.module.ModuleContext;
import cn.yvmou.ylib.scheduler.UniversalTask;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.EssModule;
import cn.yvmou.yess.core.ModuleIds;
import cn.yvmou.yess.sync.CrossServerMessage;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.WeatherType;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.entity.FoodLevelChangeEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.text.DecimalFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.OptionalLong;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * 玩家状态与生存便利工具模块（{@code player-utility}）。
 * <p>
 * 15 项实用功能在 {@code modules/player-utility.yml} 中均具备独立开关 {@code features.*}，
 * 未开启的功能绝不注册对应命令、事件监听与 PAPI 占位符，便于与 {@code SweetFlight} 等插件零冲突共存。
 * {@code glow / nv / fly / god} 四项状态持久化至 {@code player_kv} 并跨服实时同步。
 * </p>
 */
public final class PlayerUtilityModule extends EssModule {

    public static final String KV_GLOW = "glow";
    public static final String KV_NV = "nv";
    public static final String KV_FLY = "fly";
    public static final String KV_GOD = "god";
    public static final String ACTION_STATE_SYNC = "state_sync";

    public static final String PERM_GLOW = "yess.command.glow";
    public static final String PERM_GLOW_OTHERS = "yess.command.glow.others";
    public static final String PERM_NV = "yess.utility.nv";
    public static final String PERM_NV_OTHERS = "yess.utility.nv.others";
    public static final String PERM_HAT = "yess.utility.hat";
    public static final String PERM_HAT_BYPASS_CURSE = "yess.utility.hat.bypass-curse";
    public static final String PERM_HEAL = "yess.utility.heal";
    public static final String PERM_HEAL_OTHERS = "yess.utility.heal.others";
    public static final String PERM_HEAL_BYPASS_CD = "yess.utility.heal.bypass-cooldown";
    public static final String PERM_FEED = "yess.utility.feed";
    public static final String PERM_FEED_OTHERS = "yess.utility.feed.others";
    public static final String PERM_FEED_BYPASS_CD = "yess.utility.feed.bypass-cooldown";
    public static final String PERM_FLY = "yess.utility.fly";
    public static final String PERM_FLY_OTHERS = "yess.utility.fly.others";
    public static final String PERM_GOD = "yess.utility.god";
    public static final String PERM_GOD_OTHERS = "yess.utility.god.others";
    public static final String PERM_SPEED = "yess.utility.speed";
    public static final String PERM_SPEED_OTHERS = "yess.utility.speed.others";
    public static final String PERM_REPAIR = "yess.utility.repair";
    public static final String PERM_REPAIR_ALL = "yess.utility.repair.all";
    public static final String PERM_REPAIR_BYPASS_CD = "yess.utility.repair.bypass-cooldown";
    public static final String PERM_CLEAR = "yess.utility.clear";
    public static final String PERM_CLEAR_OTHERS = "yess.utility.clear.others";
    public static final String PERM_SUICIDE = "yess.utility.suicide";
    public static final String PERM_SUICIDE_BYPASS_CD = "yess.utility.suicide.bypass-cooldown";
    public static final String PERM_PTIME = "yess.utility.ptime";
    public static final String PERM_PTIME_OTHERS = "yess.utility.ptime.others";
    public static final String PERM_PWEATHER = "yess.utility.pweather";
    public static final String PERM_PWEATHER_OTHERS = "yess.utility.pweather.others";
    public static final String PERM_PING = "yess.utility.ping";
    public static final String PERM_NEAR = "yess.utility.near";

    private static final DecimalFormat SPEED_FORMAT = new DecimalFormat("0.##");

    private final Set<UUID> glowStates = ConcurrentHashMap.newKeySet();
    private final Set<UUID> nvStates = ConcurrentHashMap.newKeySet();
    private final Set<UUID> flyStates = ConcurrentHashMap.newKeySet();
    private final Set<UUID> godStates = ConcurrentHashMap.newKeySet();
    private final UtilityCooldownTracker cooldowns = new UtilityCooldownTracker();

    private final List<String> activeCommands = new ArrayList<>();
    private final List<Listener> activeListeners = new ArrayList<>();
    private final List<RespawnSubscription> activeRespawnSubscriptions = new ArrayList<>();

    public PlayerUtilityModule(@NotNull YEssPlugin plugin) {
        super(plugin, ModuleIds.PLAYER_UTILITY, "玩家便利工具", "发光、夜视、戴帽、治疗、喂食、飞行、无敌、速度、修复、清背包、自杀、个人时间天气、延迟与附近玩家");
    }

    @Override
    protected void onModuleEnable(@NotNull ModuleContext context) {
        subscribeCrossServer(ACTION_STATE_SYNC, this::handleCrossServerStateSync);
        registerEnabledFeatures(context);
        for (Player player : Bukkit.getOnlinePlayers()) {
            loadAndApplyPlayerStates(player);
        }
    }

    @Override
    protected void onModuleReload() {
        ModuleContext context = requireContext();
        unregisterDynamicFeatures(context);
        registerEnabledFeatures(context);
        for (Player player : Bukkit.getOnlinePlayers()) {
            loadAndApplyPlayerStates(player);
        }
    }

    @Override
    protected void onModuleDisable() {
        glowStates.clear();
        nvStates.clear();
        flyStates.clear();
        godStates.clear();
        cooldowns.clearAll();
        activeCommands.clear();
        activeListeners.clear();
        for (RespawnSubscription sub : activeRespawnSubscriptions) {
            sub.close();
        }
        activeRespawnSubscriptions.clear();
    }

    // ==================== 公开状态查询（供单测与 PAPI 使用） ====================

    public boolean isGlowEnabled(@NotNull UUID playerUuid) {
        return glowStates.contains(playerUuid);
    }

    public boolean isNightVisionEnabled(@NotNull UUID playerUuid) {
        return nvStates.contains(playerUuid);
    }

    public boolean isFlyEnabled(@NotNull UUID playerUuid) {
        return flyStates.contains(playerUuid);
    }

    public boolean isGodEnabled(@NotNull UUID playerUuid) {
        return godStates.contains(playerUuid);
    }

    // ==================== 特性开关驱动注册 ====================

    private void registerEnabledFeatures(@NotNull ModuleContext context) {
        FileConfiguration cfg = moduleConfig();

        boolean glowOn = cfg.getBoolean("features.glow", true);
        boolean nvOn = cfg.getBoolean("features.night-vision", true);
        boolean flyOn = cfg.getBoolean("features.fly", true);
        boolean godOn = cfg.getBoolean("features.god", true);

        if (glowOn || nvOn || flyOn || godOn) {
            registerSubListener(context, new PersistentStateListener());
            if (glowOn || nvOn || flyOn) {
                activeRespawnSubscriptions.add(onPostRespawn(EventPriority.MONITOR, this::handlePlayerPostRespawn));
            }
        }

        if (glowOn) {
            registerCmd(context, buildToggleCommand("glow", PERM_GLOW, PERM_GLOW_OTHERS, "切换永久发光状态",
                    (sender, target) -> togglePersistentState(sender, target, KV_GLOW, "glow-self", "glow-other")));
            registerPlaceholder("glow_status", this::resolveGlowPlaceholder);
        }
        if (nvOn) {
            registerCmd(context, buildToggleCommand("nv", PERM_NV, PERM_NV_OTHERS, "切换夜视状态",
                    (sender, target) -> togglePersistentState(sender, target, KV_NV, "nv-self", "nv-other"), "nightvision"));
            registerPlaceholder("nv_status", this::resolveNvPlaceholder);
        }
        if (cfg.getBoolean("features.hat", true)) {
            registerCmd(context, CommandNode.literal("hat")
                    .description("将手持物品戴在头上")
                    .permission(PERM_HAT)
                    .executes(this::handleHat));
        }
        if (cfg.getBoolean("features.heal", true)) {
            registerCmd(context, buildTargetOptionalCommand("heal", PERM_HEAL, PERM_HEAL_OTHERS, "治疗并恢复状态",
                    this::handleHeal));
        }
        if (cfg.getBoolean("features.feed", true)) {
            registerCmd(context, buildTargetOptionalCommand("feed", PERM_FEED, PERM_FEED_OTHERS, "恢复饱食度",
                    this::handleFeed));
        }
        if (flyOn) {
            registerCmd(context, buildToggleCommand("fly", PERM_FLY, PERM_FLY_OTHERS, "切换飞行模式",
                    (sender, target) -> togglePersistentState(sender, target, KV_FLY, "fly-self", "fly-other")));
            registerPlaceholder("fly_status", p -> p != null && flyStates.contains(p.getUniqueId()) ? "on" : "off");
        }
        if (godOn) {
            registerCmd(context, buildToggleCommand("god", PERM_GOD, PERM_GOD_OTHERS, "切换无敌模式",
                    (sender, target) -> togglePersistentState(sender, target, KV_GOD, "god-self", "god-other")));
            registerSubListener(context, new GodProtectionListener());
            registerPlaceholder("god_status", p -> p != null && godStates.contains(p.getUniqueId()) ? "on" : "off");
        }
        if (cfg.getBoolean("features.speed", true)) {
            registerCmd(context, buildSpeedCommand());
        }
        if (cfg.getBoolean("features.repair", true)) {
            registerCmd(context, buildRepairCommand());
        }
        if (cfg.getBoolean("features.clear", true)) {
            registerCmd(context, buildTargetOptionalCommand("clear", PERM_CLEAR, PERM_CLEAR_OTHERS, "清空背包",
                    this::handleClear, "ci", "clearinventory"));
        }
        if (cfg.getBoolean("features.suicide", true)) {
            registerCmd(context, CommandNode.literal("suicide")
                    .description("自杀脱困")
                    .permission(PERM_SUICIDE)
                    .executes(this::handleSuicide));
        }
        if (cfg.getBoolean("features.ptime", true)) {
            registerCmd(context, buildPTimeCommand());
        }
        if (cfg.getBoolean("features.pweather", true)) {
            registerCmd(context, buildPWeatherCommand());
        }
        if (cfg.getBoolean("features.ping", true)) {
            registerCmd(context, CommandNode.literal("ping")
                    .description("查看网络延迟")
                    .permission(PERM_PING)
                    .executes(this::handlePingSelf)
                    .then(CommandNode.argument(localOnlinePlayerArg("player"))
                            .permission(PERM_PING)
                            .executes(this::handlePingOther)));
        }
        if (cfg.getBoolean("features.near", true)) {
            registerCmd(context, CommandNode.literal("near")
                    .description("扫描附近玩家")
                    .permission(PERM_NEAR)
                    .executes(this::handleNearDefault)
                    .then(CommandNode.argument(Argument.integer("radius"))
                            .permission(PERM_NEAR)
                            .executes(this::handleNearWithRadius)));
        }
    }

    private void unregisterDynamicFeatures(@NotNull ModuleContext context) {
        for (String cmd : activeCommands) {
            context.unregisterCommand(cmd);
        }
        activeCommands.clear();
        for (Listener listener : activeListeners) {
            context.unregisterListener(listener);
        }
        activeListeners.clear();
        for (RespawnSubscription sub : activeRespawnSubscriptions) {
            sub.close();
        }
        activeRespawnSubscriptions.clear();
        placeholders().unregisterByOwner(getId());
    }

    private void registerCmd(@NotNull ModuleContext context, @NotNull CommandNode node) {
        context.registerCommand(node);
        activeCommands.add(node.getLiteral());
    }

    private void registerSubListener(@NotNull ModuleContext context, @NotNull Listener listener) {
        context.registerListener(listener);
        activeListeners.add(listener);
    }

    // ==================== 持久化状态同步（glow / nv / fly / god） ====================

    private String resolveGlowPlaceholder(@Nullable OfflinePlayer player) {
        if (player == null) {
            return "off";
        }
        return glowStates.contains(player.getUniqueId()) ? "on" : "off";
    }

    private String resolveNvPlaceholder(@Nullable OfflinePlayer player) {
        if (player == null) {
            return "off";
        }
        return nvStates.contains(player.getUniqueId()) ? "on" : "off";
    }

    public CompletableFuture<Void> loadAndApplyPlayerStates(@NotNull Player player) {
        UUID uuid = player.getUniqueId();
        return getPlayerKvAll(uuid).thenAccept(kv -> {
            if (!isEnabled()) {
                return;
            }
            ModuleContext ctx = getContext();
            if (ctx == null) {
                return;
            }
            boolean glow = Boolean.parseBoolean(kv.getOrDefault(KV_GLOW, "false"));
            boolean nv = Boolean.parseBoolean(kv.getOrDefault(KV_NV, "false"));
            boolean fly = Boolean.parseBoolean(kv.getOrDefault(KV_FLY, "false"));
            boolean god = Boolean.parseBoolean(kv.getOrDefault(KV_GOD, "false"));

            ctx.runTask(player, () -> {
                if (!player.isOnline() || !isEnabled()) {
                    return;
                }
                FileConfiguration cfg = moduleConfig();
                if (cfg.getBoolean("features.glow", true)) {
                    boolean allowed = glow && (!cfg.getBoolean("glow.require-permission-on-join", false)
                            || hasPermission(player, PERM_GLOW));
                    updateSet(glowStates, uuid, allowed);
                    player.setGlowing(allowed);
                }
                if (cfg.getBoolean("features.night-vision", true)) {
                    boolean allowed = nv && (!cfg.getBoolean("night-vision.require-permission-on-join", false)
                            || hasPermission(player, PERM_NV));
                    updateSet(nvStates, uuid, allowed);
                    applyNightVisionEffect(player, allowed);
                }
                if (cfg.getBoolean("features.fly", true)) {
                    boolean allowed = fly && (!cfg.getBoolean("fly.require-permission-on-join", true)
                            || hasPermission(player, PERM_FLY));
                    updateSet(flyStates, uuid, allowed);
                    if (allowed) {
                        player.setAllowFlight(true);
                    }
                }
                if (cfg.getBoolean("features.god", true)) {
                    boolean allowed = god && (!cfg.getBoolean("god.require-permission-on-join", true)
                            || hasPermission(player, PERM_GOD));
                    updateSet(godStates, uuid, allowed);
                }
            });
        });
    }

    private void togglePersistentState(
            @NotNull CommandSender sender,
            @NotNull Player target,
            @NotNull String key,
            @NotNull String selfMessageKey,
            @NotNull String otherMessageKey
    ) {
        UUID uuid = target.getUniqueId();
        Set<UUID> stateSet = stateSetForKey(key);
        boolean newState = !stateSet.contains(uuid);
        updateSet(stateSet, uuid, newState);

        requireContext().runTask(target, () -> {
            if (!target.isOnline()) {
                return;
            }
            applySingleStateOnEntityThread(target, key, newState);
            Component stateComp = component(target, newState ? "state-on" : "state-off");
            if (sender.equals(target)) {
                send(target, selfMessageKey, stateComp);
            } else {
                send(sender, otherMessageKey, target.getName(), component(sender, newState ? "state-on" : "state-off"));
                send(target, selfMessageKey, stateComp);
            }
        });

        setPlayerFlag(uuid, key, newState);
        publishCrossServer(ACTION_STATE_SYNC, b -> b
                .put("uuid", uuid)
                .put("key", key)
                .put("value", newState));
    }

    private void handleCrossServerStateSync(@NotNull CrossServerMessage message) {
        UUID uuid = message.getUuid("uuid");
        String key = message.getString("key");
        if (uuid == null || key == null) {
            return;
        }
        if (!isFeatureEnabledForKey(key)) {
            return;
        }
        boolean value = message.getBoolean("value", false);
        updateSet(stateSetForKey(key), uuid, value);

        Player local = Bukkit.getPlayer(uuid);
        ModuleContext ctx = getContext();
        if (local != null && local.isOnline() && ctx != null) {
            ctx.runTask(local, () -> {
                if (local.isOnline() && isEnabled()) {
                    applySingleStateOnEntityThread(local, key, value);
                }
            });
        }
    }

    private void applySingleStateOnEntityThread(@NotNull Player player, @NotNull String key, boolean enabled) {
        switch (key) {
            case KV_GLOW -> player.setGlowing(enabled);
            case KV_NV -> applyNightVisionEffect(player, enabled);
            case KV_FLY -> {
                player.setAllowFlight(enabled);
                if (!enabled && player.isFlying()) {
                    player.setFlying(false);
                }
            }
            case KV_GOD -> {
                if (enabled) {
                    player.setFireTicks(0);
                }
            }
            default -> {
            }
        }
    }

    private static void applyNightVisionEffect(@NotNull Player player, boolean enabled) {
        if (enabled) {
            player.addPotionEffect(new PotionEffect(
                    PotionEffectType.NIGHT_VISION,
                    PotionEffect.INFINITE_DURATION,
                    0,
                    true,
                    false,
                    false
            ));
        } else {
            player.removePotionEffect(PotionEffectType.NIGHT_VISION);
        }
    }

    private boolean isFeatureEnabledForKey(@NotNull String key) {
        FileConfiguration cfg = moduleConfig();
        return switch (key) {
            case KV_GLOW -> cfg.getBoolean("features.glow", true);
            case KV_NV -> cfg.getBoolean("features.night-vision", true);
            case KV_FLY -> cfg.getBoolean("features.fly", true);
            case KV_GOD -> cfg.getBoolean("features.god", true);
            default -> false;
        };
    }

    private Set<UUID> stateSetForKey(@NotNull String key) {
        return switch (key) {
            case KV_GLOW -> glowStates;
            case KV_NV -> nvStates;
            case KV_FLY -> flyStates;
            case KV_GOD -> godStates;
            default -> throw new IllegalArgumentException("Unknown state key: " + key);
        };
    }

    private static void updateSet(@NotNull Set<UUID> set, @NotNull UUID uuid, boolean enabled) {
        if (enabled) {
            set.add(uuid);
        } else {
            set.remove(uuid);
        }
    }

    // ==================== 各命令实现 ====================

    private void handleHat(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        requireContext().runTask(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            PlayerInventory inv = player.getInventory();
            ItemStack hand = inv.getItemInMainHand();
            if (hand.getType().isAir()) {
                send(player, "hat-empty");
                return;
            }
            Set<Material> blacklist = UtilityParsers.parseMaterialBlacklist(moduleConfig().getStringList("hat.blacklist"));
            if (blacklist.contains(hand.getType())) {
                send(player, "hat-blacklisted", hand.getType().name());
                return;
            }
            ItemStack currentHelmet = inv.getHelmet();
            if (currentHelmet != null && !currentHelmet.getType().isAir()
                    && currentHelmet.containsEnchantment(Enchantment.BINDING_CURSE)
                    && !hasPermission(player, PERM_HAT_BYPASS_CURSE)) {
                send(player, "hat-cursed");
                return;
            }

            boolean singleOnly = moduleConfig().getBoolean("hat.single-item-only", true);
            if (!singleOnly || hand.getAmount() == 1) {
                inv.setHelmet(hand.clone());
                inv.setItemInMainHand(currentHelmet == null ? null : currentHelmet.clone());
                send(player, "hat-success");
                return;
            }

            // 手持数量 > 1 且仅佩戴 1 个
            if (currentHelmet != null && !currentHelmet.getType().isAir()) {
                if (inv.firstEmpty() == -1) {
                    send(player, "hat-inventory-full");
                    return;
                }
                inv.addItem(currentHelmet.clone());
            }
            ItemStack singleHat = hand.clone();
            singleHat.setAmount(1);
            inv.setHelmet(singleHat);
            hand.setAmount(hand.getAmount() - 1);
            inv.setItemInMainHand(hand);
            send(player, "hat-success");
        });
    }

    private void handleHeal(CommandSender sender, Player target) {
        boolean self = sender.equals(target);
        if (self && sender instanceof Player p && !hasPermission(p, PERM_HEAL_BYPASS_CD)) {
            long rem = cooldowns.remainingSeconds("heal", p.getUniqueId());
            if (rem > 0L) {
                sendCore(p, "common.cooldown", rem);
                return;
            }
            cooldowns.record("heal", p.getUniqueId(), moduleConfig().getLong("heal.cooldown-seconds", 60L));
        }

        boolean clearNeg = moduleConfig().getBoolean("heal.clear-negative-effects", true);
        boolean extinguish = moduleConfig().getBoolean("heal.extinguish-fire", true);
        boolean restoreFood = moduleConfig().getBoolean("heal.restore-food", true);

        requireContext().runTask(target, () -> {
            if (!target.isOnline()) {
                return;
            }
            AttributeInstance maxHealthAttr = target.getAttribute(Attribute.MAX_HEALTH);
            double maxHealth = maxHealthAttr != null ? maxHealthAttr.getValue() : 20.0;
            target.setHealth(Math.max(1.0, maxHealth));
            if (restoreFood) {
                target.setFoodLevel(20);
                target.setSaturation(20.0f);
                target.setExhaustion(0.0f);
            }
            if (extinguish) {
                target.setFireTicks(0);
            }
            if (clearNeg) {
                for (PotionEffect effect : new ArrayList<>(target.getActivePotionEffects())) {
                    if (UtilityParsers.isHarmfulEffect(effect.getType())) {
                        target.removePotionEffect(effect.getType());
                    }
                }
            }
            if (self) {
                send(target, "heal-self");
            } else {
                send(sender, "heal-other", target.getName());
                send(target, "heal-by-other", sender.getName());
            }
        });
    }

    private void handleFeed(CommandSender sender, Player target) {
        boolean self = sender.equals(target);
        if (self && sender instanceof Player p && !hasPermission(p, PERM_FEED_BYPASS_CD)) {
            long rem = cooldowns.remainingSeconds("feed", p.getUniqueId());
            if (rem > 0L) {
                sendCore(p, "common.cooldown", rem);
                return;
            }
            cooldowns.record("feed", p.getUniqueId(), moduleConfig().getLong("feed.cooldown-seconds", 30L));
        }

        float saturation = (float) Math.max(0.0, Math.min(20.0, moduleConfig().getDouble("feed.saturation", 20.0)));
        requireContext().runTask(target, () -> {
            if (!target.isOnline()) {
                return;
            }
            target.setFoodLevel(20);
            target.setSaturation(saturation);
            target.setExhaustion(0.0f);
            if (self) {
                send(target, "feed-self");
            } else {
                send(sender, "feed-other", target.getName());
                send(target, "feed-by-other", sender.getName());
            }
        });
    }

    private CommandNode buildSpeedCommand() {
        Argument<String> valueArg = Argument.string("value")
                .suggests((s, c, cur) -> filterPrefix(List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10", "reset"), cur));

        return CommandNode.literal("speed")
                .description("调节行走或飞行速度")
                .permission(PERM_SPEED)
                .then(CommandNode.literal("reset")
                        .permission(PERM_SPEED)
                        .executes((s, c) -> handleSpeedReset(s, null))
                        .then(CommandNode.argument(localOnlinePlayerArg("player"))
                                .permission(PERM_SPEED_OTHERS)
                                .executes((s, c) -> handleSpeedReset(s, c.getRequired("player")))))
                .then(CommandNode.literal("walk")
                        .permission(PERM_SPEED)
                        .then(CommandNode.literal("reset")
                                .permission(PERM_SPEED)
                                .executes((s, c) -> handleSpeedReset(s, null))
                                .then(CommandNode.argument(localOnlinePlayerArg("player"))
                                        .permission(PERM_SPEED_OTHERS)
                                        .executes((s, c) -> handleSpeedReset(s, c.getRequired("player")))))
                        .then(CommandNode.argument(valueArg)
                                .permission(PERM_SPEED)
                                .executes((s, c) -> handleSpeedSet(s, c.getRequired("value"), Boolean.FALSE, null))
                                .then(CommandNode.argument(localOnlinePlayerArg("player"))
                                        .permission(PERM_SPEED_OTHERS)
                                        .executes((s, c) -> handleSpeedSet(s, c.getRequired("value"), Boolean.FALSE, c.getRequired("player"))))))
                .then(CommandNode.literal("fly")
                        .permission(PERM_SPEED)
                        .then(CommandNode.literal("reset")
                                .permission(PERM_SPEED)
                                .executes((s, c) -> handleSpeedReset(s, null))
                                .then(CommandNode.argument(localOnlinePlayerArg("player"))
                                        .permission(PERM_SPEED_OTHERS)
                                        .executes((s, c) -> handleSpeedReset(s, c.getRequired("player")))))
                        .then(CommandNode.argument(valueArg)
                                .permission(PERM_SPEED)
                                .executes((s, c) -> handleSpeedSet(s, c.getRequired("value"), Boolean.TRUE, null))
                                .then(CommandNode.argument(localOnlinePlayerArg("player"))
                                        .permission(PERM_SPEED_OTHERS)
                                        .executes((s, c) -> handleSpeedSet(s, c.getRequired("value"), Boolean.TRUE, c.getRequired("player"))))))
                .then(CommandNode.argument(valueArg)
                        .permission(PERM_SPEED)
                        .executes((s, c) -> handleSpeedSet(s, c.getRequired("value"), null, null))
                        .then(CommandNode.argument(localOnlinePlayerArg("player"))
                                .permission(PERM_SPEED_OTHERS)
                                .executes((s, c) -> handleSpeedSet(s, c.getRequired("value"), null, c.getRequired("player")))));
    }

    private void handleSpeedReset(@NotNull CommandSender sender, @Nullable String targetName) {
        Player target = resolveTarget(sender, targetName, PERM_SPEED_OTHERS);
        if (target == null) {
            return;
        }
        boolean self = sender.equals(target);
        requireContext().runTask(target, () -> {
            if (!target.isOnline()) {
                return;
            }
            target.setWalkSpeed(UtilityParsers.DEFAULT_WALK_SPEED);
            target.setFlySpeed(UtilityParsers.DEFAULT_FLY_SPEED);
            if (self) {
                send(target, "speed-reset-self");
            } else {
                send(sender, "speed-reset-other", target.getName());
                send(target, "speed-reset-self");
            }
        });
    }

    private void handleSpeedSet(
            @NotNull CommandSender sender,
            @NotNull String rawValue,
            @Nullable Boolean forceFly,
            @Nullable String targetName
    ) {
        if ("reset".equalsIgnoreCase(rawValue)) {
            handleSpeedReset(sender, targetName);
            return;
        }
        OptionalDouble parsed = UtilityParsers.parseSpeed(rawValue);
        if (parsed.isEmpty()) {
            send(sender, "speed-invalid");
            return;
        }
        Player target = resolveTarget(sender, targetName, PERM_SPEED_OTHERS);
        if (target == null) {
            return;
        }
        double userSpeed = parsed.getAsDouble();
        boolean self = sender.equals(target);
        requireContext().runTask(target, () -> {
            if (!target.isOnline()) {
                return;
            }
            boolean flyMode = forceFly != null ? forceFly : target.isFlying();
            float bukkitSpeed = UtilityParsers.toBukkitSpeed(userSpeed, flyMode);
            if (flyMode) {
                target.setFlySpeed(bukkitSpeed);
            } else {
                target.setWalkSpeed(bukkitSpeed);
            }
            String typeKey = flyMode ? "speed-type-fly" : "speed-type-walk";
            String formattedVal = SPEED_FORMAT.format(userSpeed);
            if (self) {
                send(target, "speed-set-self", component(target, typeKey), formattedVal);
            } else {
                send(sender, "speed-set-other", target.getName(), component(sender, typeKey), formattedVal);
                send(target, "speed-set-self", component(target, typeKey), formattedVal);
            }
        });
    }

    private CommandNode buildRepairCommand() {
        return CommandNode.literal("repair")
                .aliases("fix")
                .description("修复手持或全身装备")
                .permission(PERM_REPAIR)
                .executes((s, c) -> handleRepair(s, false))
                .then(CommandNode.literal("hand")
                        .permission(PERM_REPAIR)
                        .executes((s, c) -> handleRepair(s, false)))
                .then(CommandNode.literal("all")
                        .permission(PERM_REPAIR_ALL)
                        .executes((s, c) -> handleRepair(s, true)));
    }

    private void handleRepair(CommandSender sender, boolean repairAll) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        if (repairAll && !requirePermission(player, PERM_REPAIR_ALL)) {
            return;
        }
        if (!hasPermission(player, PERM_REPAIR_BYPASS_CD)) {
            long rem = cooldowns.remainingSeconds("repair", player.getUniqueId());
            if (rem > 0L) {
                sendCore(player, "common.cooldown", rem);
                return;
            }
        }
        Set<Material> blacklist = UtilityParsers.parseMaterialBlacklist(moduleConfig().getStringList("repair.blacklist"));
        long cdSeconds = moduleConfig().getLong("repair.cooldown-seconds", 120L);

        requireContext().runTask(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            if (!repairAll) {
                ItemStack hand = player.getInventory().getItemInMainHand();
                if (hand.getType().isAir()) {
                    send(player, "repair-hand-empty");
                    return;
                }
                if (blacklist.contains(hand.getType())) {
                    send(player, "repair-blacklisted");
                    return;
                }
                if (!tryRepairItem(hand, blacklist)) {
                    send(player, "repair-not-needed");
                    return;
                }
                if (!hasPermission(player, PERM_REPAIR_BYPASS_CD)) {
                    cooldowns.record("repair", player.getUniqueId(), cdSeconds);
                }
                send(player, "repair-hand-success");
                return;
            }

            PlayerInventory inv = player.getInventory();
            int count = 0;
            for (ItemStack item : inv.getContents()) {
                if (tryRepairItem(item, blacklist)) {
                    count++;
                }
            }
            if (count == 0) {
                send(player, "repair-all-none");
                return;
            }
            if (!hasPermission(player, PERM_REPAIR_BYPASS_CD)) {
                cooldowns.record("repair", player.getUniqueId(), cdSeconds);
            }
            send(player, "repair-all-success", count);
        });
    }

    private static boolean tryRepairItem(@Nullable ItemStack item, @NotNull Set<Material> blacklist) {
        if (item == null || item.getType().isAir() || blacklist.contains(item.getType())) {
            return false;
        }
        ItemMeta meta = item.getItemMeta();
        if (!(meta instanceof Damageable damageable) || !damageable.hasDamage()) {
            return false;
        }
        damageable.setDamage(0);
        item.setItemMeta(damageable);
        return true;
    }

    private void handleClear(CommandSender sender, Player target) {
        boolean self = sender.equals(target);
        boolean includeArmor = moduleConfig().getBoolean("clear.include-armor", true);
        boolean includeOffhand = moduleConfig().getBoolean("clear.include-offhand", true);

        requireContext().runTask(target, () -> {
            if (!target.isOnline()) {
                return;
            }
            PlayerInventory inv = target.getInventory();
            ItemStack[] armor = includeArmor ? null : inv.getArmorContents().clone();
            ItemStack offhand = includeOffhand ? null : inv.getItemInOffHand().clone();
            inv.clear();
            if (!includeArmor && armor != null) {
                inv.setArmorContents(armor);
            }
            if (!includeOffhand && offhand != null) {
                inv.setItemInOffHand(offhand);
            }
            if (self) {
                send(target, "clear-self");
            } else {
                send(sender, "clear-other", target.getName());
                send(target, "clear-by-other", sender.getName());
            }
        });
    }

    private void handleSuicide(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        if (!hasPermission(player, PERM_SUICIDE_BYPASS_CD)) {
            long rem = cooldowns.remainingSeconds("suicide", player.getUniqueId());
            if (rem > 0L) {
                sendCore(player, "common.cooldown", rem);
                return;
            }
            cooldowns.record("suicide", player.getUniqueId(), moduleConfig().getLong("suicide.cooldown-seconds", 30L));
        }
        boolean broadcast = moduleConfig().getBoolean("suicide.broadcast", false);
        requireContext().runTask(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            // 若玩家正处于无敌模式，临时放行自杀扣血
            boolean wasGod = godStates.remove(player.getUniqueId());
            try {
                player.setHealth(0.0);
            } finally {
                if (wasGod) {
                    godStates.add(player.getUniqueId());
                }
            }
            send(player, "suicide-self");
            if (broadcast) {
                Component msg = modulePrefix(player).append(component("suicide-broadcast", player.getName()));
                for (Player online : Bukkit.getOnlinePlayers()) {
                    coreMessages().sendComponent(online, msg);
                }
            }
        });
    }

    private CommandNode buildPTimeCommand() {
        Argument<String> timeArg = Argument.string("time")
                .suggests((s, c, cur) -> filterPrefix(List.of("day", "noon", "sunset", "night", "midnight", "reset"), cur));
        return CommandNode.literal("ptime")
                .description("设置玩家个人时间")
                .permission(PERM_PTIME)
                .then(CommandNode.argument(timeArg)
                        .permission(PERM_PTIME)
                        .executes((s, c) -> handlePTime(s, c.getRequired("time"), null))
                        .then(CommandNode.argument(localOnlinePlayerArg("player"))
                                .permission(PERM_PTIME_OTHERS)
                                .executes((s, c) -> handlePTime(s, c.getRequired("time"), c.getRequired("player")))));
    }

    private void handlePTime(@NotNull CommandSender sender, @NotNull String rawTime, @Nullable String targetName) {
        Player target = resolveTarget(sender, targetName, PERM_PTIME_OTHERS);
        if (target == null) {
            return;
        }
        boolean self = sender.equals(target);
        if ("reset".equalsIgnoreCase(rawTime)) {
            requireContext().runTask(target, () -> {
                if (!target.isOnline()) {
                    return;
                }
                target.resetPlayerTime();
                if (self) {
                    send(target, "ptime-reset-self");
                } else {
                    send(sender, "ptime-reset-other", target.getName());
                    send(target, "ptime-reset-self");
                }
            });
            return;
        }
        OptionalLong parsed = UtilityParsers.parsePlayerTime(rawTime);
        if (parsed.isEmpty()) {
            send(sender, "ptime-invalid");
            return;
        }
        long ticks = parsed.getAsLong();
        requireContext().runTask(target, () -> {
            if (!target.isOnline()) {
                return;
            }
            target.setPlayerTime(ticks, false);
            if (self) {
                send(target, "ptime-set-self", rawTime);
            } else {
                send(sender, "ptime-set-other", target.getName(), rawTime);
                send(target, "ptime-set-self", rawTime);
            }
        });
    }

    private CommandNode buildPWeatherCommand() {
        Argument<String> weatherArg = Argument.string("weather")
                .suggests((s, c, cur) -> filterPrefix(List.of("clear", "rain", "reset"), cur));
        return CommandNode.literal("pweather")
                .description("设置玩家个人天气")
                .permission(PERM_PWEATHER)
                .then(CommandNode.argument(weatherArg)
                        .permission(PERM_PWEATHER)
                        .executes((s, c) -> handlePWeather(s, c.getRequired("weather"), null))
                        .then(CommandNode.argument(localOnlinePlayerArg("player"))
                                .permission(PERM_PWEATHER_OTHERS)
                                .executes((s, c) -> handlePWeather(s, c.getRequired("weather"), c.getRequired("player")))));
    }

    private void handlePWeather(@NotNull CommandSender sender, @NotNull String rawWeather, @Nullable String targetName) {
        Player target = resolveTarget(sender, targetName, PERM_PWEATHER_OTHERS);
        if (target == null) {
            return;
        }
        boolean self = sender.equals(target);
        if ("reset".equalsIgnoreCase(rawWeather)) {
            requireContext().runTask(target, () -> {
                if (!target.isOnline()) {
                    return;
                }
                target.resetPlayerWeather();
                if (self) {
                    send(target, "pweather-reset-self");
                } else {
                    send(sender, "pweather-reset-other", target.getName());
                    send(target, "pweather-reset-self");
                }
            });
            return;
        }
        Optional<WeatherType> parsed = UtilityParsers.parsePlayerWeather(rawWeather);
        if (parsed.isEmpty()) {
            send(sender, "pweather-invalid");
            return;
        }
        WeatherType weather = parsed.get();
        requireContext().runTask(target, () -> {
            if (!target.isOnline()) {
                return;
            }
            target.setPlayerWeather(weather);
            if (self) {
                send(target, "pweather-set-self", rawWeather);
            } else {
                send(sender, "pweather-set-other", target.getName(), rawWeather);
                send(target, "pweather-set-self", rawWeather);
            }
        });
    }

    private void handlePingSelf(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        requireContext().runTask(player, () -> {
            if (player.isOnline()) {
                send(player, "ping-self", player.getPing());
            }
        });
    }

    private void handlePingOther(CommandSender sender, CommandContext ctx) {
        String name = ctx.getRequired("player");
        Player target = Bukkit.getPlayerExact(name);
        if (target == null) {
            sendCore(sender, "common.player-offline", name);
            return;
        }
        requireContext().runTask(target, () -> {
            if (!target.isOnline()) {
                return;
            }
            int ping = target.getPing();
            if (sender.equals(target)) {
                send(target, "ping-self", ping);
            } else {
                send(sender, "ping-other", target.getName(), ping);
            }
        });
    }

    private void handleNearDefault(CommandSender sender, CommandContext ctx) {
        int radius = Math.max(1, moduleConfig().getInt("near.default-radius", 200));
        handleNear(sender, radius);
    }

    private void handleNearWithRadius(CommandSender sender, CommandContext ctx) {
        Integer raw = ctx.getRequired("radius");
        int maxRadius = Math.max(1, moduleConfig().getInt("near.max-radius", 1000));
        int radius = Math.max(1, Math.min(maxRadius, raw));
        handleNear(sender, radius);
    }

    private record PlayerPositionSnapshot(
            @NotNull UUID uuid,
            @NotNull String name,
            @NotNull String worldName,
            double x,
            double y,
            double z
    ) {
    }

    private void handleNear(CommandSender sender, int radius) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        boolean hideVanished = moduleConfig().getBoolean("near.hide-vanished", true);
        ModuleContext mctx = requireContext();

        mctx.runTask(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            Location origin = player.getLocation();
            if (origin.getWorld() == null) {
                send(player, "near-empty", radius);
                return;
            }
            String originWorld = origin.getWorld().getName();
            double ox = origin.getX();
            double oy = origin.getY();
            double oz = origin.getZ();

            List<CompletableFuture<Optional<PlayerPositionSnapshot>>> futures = new ArrayList<>();
            for (Player other : Bukkit.getOnlinePlayers()) {
                if (other.getUniqueId().equals(player.getUniqueId())) {
                    continue;
                }
                if (hideVanished && !player.canSee(other)) {
                    continue;
                }
                CompletableFuture<Optional<PlayerPositionSnapshot>> f = new CompletableFuture<>();
                try {
                    UniversalTask task = mctx.runTask(other, () -> {
                        if (!other.isOnline() || other.getWorld() == null) {
                            f.complete(Optional.empty());
                            return;
                        }
                        Location loc = other.getLocation();
                        f.complete(Optional.of(new PlayerPositionSnapshot(
                                other.getUniqueId(),
                                other.getName(),
                                other.getWorld().getName(),
                                loc.getX(),
                                loc.getY(),
                                loc.getZ()
                        )));
                    });
                    if (task == null || task.isCancelled()) {
                        f.complete(Optional.empty());
                    }
                } catch (Throwable ex) {
                    f.complete(Optional.empty());
                }
                futures.add(f.completeOnTimeout(Optional.empty(), 2L, TimeUnit.SECONDS));
            }

            CompletableFuture.allOf(futures.toArray(new CompletableFuture[0])).thenRun(() -> {
                double maxDistSq = (double) radius * (double) radius;
                record NearMatch(String name, int distance) {
                }
                List<NearMatch> matches = new ArrayList<>();
                for (CompletableFuture<Optional<PlayerPositionSnapshot>> f : futures) {
                    Optional<PlayerPositionSnapshot> snapOpt = f.join();
                    if (snapOpt.isEmpty()) {
                        continue;
                    }
                    PlayerPositionSnapshot snap = snapOpt.get();
                    if (!originWorld.equals(snap.worldName())) {
                        continue;
                    }
                    double dx = snap.x() - ox;
                    double dy = snap.y() - oy;
                    double dz = snap.z() - oz;
                    double distSq = dx * dx + dy * dy + dz * dz;
                    if (distSq <= maxDistSq) {
                        matches.add(new NearMatch(snap.name(), (int) Math.round(Math.sqrt(distSq))));
                    }
                }
                matches.sort(Comparator.comparingInt(NearMatch::distance).thenComparing(NearMatch::name, String.CASE_INSENSITIVE_ORDER));

                mctx.runTask(player, () -> {
                    if (!player.isOnline()) {
                        return;
                    }
                    if (matches.isEmpty()) {
                        send(player, "near-empty", radius);
                        return;
                    }
                    Component joined = Component.empty();
                    for (int i = 0; i < matches.size(); i++) {
                        if (i > 0) {
                            joined = joined.append(Component.text(", "));
                        }
                        NearMatch m = matches.get(i);
                        joined = joined.append(component(player, "near-entry", m.name(), m.distance()));
                    }
                    send(player, "near-result", radius, matches.size(), joined);
                });
            });
        });
    }

    // ==================== 命令构造辅助 ====================

    @FunctionalInterface
    private interface SenderTargetAction {
        void execute(@NotNull CommandSender sender, @NotNull Player target);
    }

    private CommandNode buildToggleCommand(
            @NotNull String name,
            @NotNull String permSelf,
            @NotNull String permOthers,
            @NotNull String description,
            @NotNull SenderTargetAction action,
            @NotNull String... aliases
    ) {
        return buildTargetOptionalCommand(name, permSelf, permOthers, description, action, aliases);
    }

    private CommandNode buildTargetOptionalCommand(
            @NotNull String name,
            @NotNull String permSelf,
            @NotNull String permOthers,
            @NotNull String description,
            @NotNull SenderTargetAction action,
            @NotNull String... aliases
    ) {
        CommandNode node = CommandNode.literal(name)
                .description(description)
                .permission(permSelf)
                .executes((sender, ctx) -> {
                    Player self = requirePlayer(sender);
                    if (self != null) {
                        action.execute(sender, self);
                    }
                })
                .then(CommandNode.argument(localOnlinePlayerArg("player"))
                        .permission(permOthers)
                        .executes((sender, ctx) -> {
                            Player target = resolveTarget(sender, ctx.getRequired("player"), permOthers);
                            if (target != null) {
                                action.execute(sender, target);
                            }
                        }));
        if (aliases.length > 0) {
            node.aliases(aliases);
        }
        return node;
    }

    @Nullable
    private Player resolveTarget(@NotNull CommandSender sender, @Nullable String targetName, @NotNull String othersPerm) {
        if (targetName == null || targetName.isBlank()) {
            return requirePlayer(sender);
        }
        Player target = Bukkit.getPlayerExact(targetName);
        if (target == null) {
            sendCore(sender, "common.player-offline", targetName);
            return null;
        }
        if (!sender.equals(target) && !requirePermission(sender, othersPerm)) {
            return null;
        }
        return target;
    }

    private static Argument<String> localOnlinePlayerArg(@NotNull String name) {
        return Argument.string(name).suggests((sender, ctx, current) -> {
            String lower = current == null ? "" : current.toLowerCase(Locale.ROOT);
            return Bukkit.getOnlinePlayers().stream()
                    .map(Player::getName)
                    .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(lower))
                    .sorted(String.CASE_INSENSITIVE_ORDER)
                    .collect(Collectors.toList());
        });
    }

    private static List<String> filterPrefix(@NotNull List<String> candidates, @Nullable String current) {
        String lower = current == null ? "" : current.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String item : candidates) {
            if (item.toLowerCase(Locale.ROOT).startsWith(lower)) {
                out.add(item);
            }
        }
        return out;
    }

    private void handlePlayerPostRespawn(@NotNull RespawnContext ctx) {
        if (!isEnabled()) {
            return;
        }
        Player player = ctx.getPlayer();
        if (!player.isOnline()) {
            return;
        }
        UUID uuid = player.getUniqueId();
        FileConfiguration cfg = moduleConfig();
        if (cfg.getBoolean("features.night-vision", true)
                && cfg.getBoolean("night-vision.restore-on-respawn", true)
                && nvStates.contains(uuid)) {
            applyNightVisionEffect(player, true);
        }
        if (cfg.getBoolean("features.glow", true) && glowStates.contains(uuid)) {
            player.setGlowing(true);
        }
        if (cfg.getBoolean("features.fly", true) && flyStates.contains(uuid)) {
            player.setAllowFlight(true);
        }
    }

    // ==================== 内部监听器 ====================

    private final class PersistentStateListener implements Listener {

        @EventHandler(priority = EventPriority.MONITOR)
        public void onJoin(PlayerJoinEvent event) {
            loadAndApplyPlayerStates(event.getPlayer());
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onQuit(PlayerQuitEvent event) {
            UUID uuid = event.getPlayer().getUniqueId();
            glowStates.remove(uuid);
            nvStates.remove(uuid);
            flyStates.remove(uuid);
            godStates.remove(uuid);
            cooldowns.clearPlayer(uuid);
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onWorldChange(PlayerChangedWorldEvent event) {
            Player player = event.getPlayer();
            UUID uuid = player.getUniqueId();
            if (moduleConfig().getBoolean("features.fly", true) && flyStates.contains(uuid)) {
                ModuleContext ctx = getContext();
                if (ctx != null) {
                    ctx.runTask(player, () -> {
                        if (player.isOnline() && flyStates.contains(uuid)) {
                            player.setAllowFlight(true);
                        }
                    });
                }
            }
        }
    }

    private final class GodProtectionListener implements Listener {

        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        public void onDamage(EntityDamageEvent event) {
            if (event.getEntity() instanceof Player player && godStates.contains(player.getUniqueId())) {
                event.setCancelled(true);
                player.setFireTicks(0);
            }
        }

        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        public void onHunger(FoodLevelChangeEvent event) {
            if (event.getEntity() instanceof Player player
                    && godStates.contains(player.getUniqueId())
                    && moduleConfig().getBoolean("god.prevent-hunger", true)
                    && event.getFoodLevel() < player.getFoodLevel()) {
                event.setCancelled(true);
            }
        }
    }
}
