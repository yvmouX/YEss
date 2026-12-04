package cn.yvmou.yess.module.signext;

import cn.yvmou.ylib.module.ModuleContext;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.ComponentFormatter;
import cn.yvmou.yess.core.EssModule;
import cn.yvmou.yess.core.ModuleIds;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.block.Block;
import org.bukkit.block.Sign;
import org.bukkit.block.sign.Side;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.block.SignChangeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 彩色木牌与功能交互木牌模块（{@code sign-ext}）。
 * <p>
 * 完全零耦合：不硬依赖 {@code warp}/{@code kit}/{@code spawn}/{@code workbench} 等其他模块代码，
 * 为彩色/MiniMessage 木牌及 8 种功能木牌（Warp/Kit/Spawn/Heal/Feed/Trash/Command/Server）均提供独立子开关。
 * </p>
 */
public final class SignExtModule extends EssModule {

    public static final String PERM_COLOR = "yess.sign.color";
    public static final String PERM_MINIMESSAGE = "yess.sign.minimessage";
    public static final String PERM_CREATE_COMMAND_CONSOLE = "yess.sign.create.command.console";
    public static final String PERM_BYPASS_COOLDOWN = "yess.sign.bypass.cooldown";

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    private static final Set<PotionEffectType> NEGATIVE_EFFECTS = Set.of(
            PotionEffectType.POISON,
            PotionEffectType.WITHER,
            PotionEffectType.SLOWNESS,
            PotionEffectType.MINING_FATIGUE,
            PotionEffectType.INSTANT_DAMAGE,
            PotionEffectType.NAUSEA,
            PotionEffectType.BLINDNESS,
            PotionEffectType.HUNGER,
            PotionEffectType.WEAKNESS,
            PotionEffectType.LEVITATION,
            PotionEffectType.UNLUCK,
            PotionEffectType.DARKNESS,
            PotionEffectType.INFESTED,
            PotionEffectType.OOZING,
            PotionEffectType.WEAVING,
            PotionEffectType.WIND_CHARGED
    );

    private volatile SignExtConfig config = SignExtConfig.defaults();
    private final Map<UUID, Long> clickDebounce = new ConcurrentHashMap<>();
    private final Map<UUID, Long> healCooldowns = new ConcurrentHashMap<>();
    private final Map<UUID, Long> feedCooldowns = new ConcurrentHashMap<>();

    public SignExtModule(@NotNull YEssPlugin plugin) {
        super(plugin, ModuleIds.SIGN_EXT, "木牌扩展", "彩色与 MiniMessage 木牌及零耦合功能交互木牌");
    }

    @Override
    protected void onModuleEnable(@NotNull ModuleContext context) {
        this.config = SignExtConfig.from(moduleConfig());
        context.registerListener(new SignExtListener());
    }

    @Override
    protected void onModuleReload() {
        this.config = SignExtConfig.from(moduleConfig());
    }

    @Override
    protected void onModuleDisable() {
        clickDebounce.clear();
        healCooldowns.clear();
        feedCooldowns.clear();
    }

    // =========================================================================
    // 事件监听
    // =========================================================================

    private final class SignExtListener implements Listener {

        @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
        public void onSignChange(SignChangeEvent event) {
            Player player = event.getPlayer();
            SignExtConfig cfg = config;

            List<String> rawPlainLines = new ArrayList<>(4);
            for (int i = 0; i < 4; i++) {
                Component lineComp = event.line(i);
                rawPlainLines.add(lineComp == null ? "" : PLAIN.serialize(lineComp));
            }

            // 1. 优先识别是否为功能交互木牌
            Optional<SignParser.ParsedSign> optParsed = SignParser.parsePlainLines(rawPlainLines);
            if (optParsed.isPresent()) {
                SignParser.ParsedSign parsed = optParsed.get();
                if (cfg.isActionEnabled(parsed.type())) {
                    handleFunctionalSignCreate(event, player, parsed, rawPlainLines, cfg);
                    return;
                }
            }

            // 2. 普通彩色 / MiniMessage 木牌渲染
            boolean allowLegacy = cfg.colorSignEnabled() && hasPermission(player, PERM_COLOR);
            boolean allowMini = cfg.miniMessageSignEnabled() && hasPermission(player, PERM_MINIMESSAGE);
            if (!allowLegacy && !allowMini) {
                return;
            }
            for (int i = 0; i < 4; i++) {
                String raw = rawPlainLines.get(i);
                if (!raw.isEmpty()) {
                    event.line(i, SignParser.renderSignLine(raw, allowLegacy, allowMini));
                }
            }
        }

        @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
        public void onPlayerInteract(PlayerInteractEvent event) {
            if (event.getAction() != Action.RIGHT_CLICK_BLOCK) {
                return;
            }
            if (event.getHand() != EquipmentSlot.HAND) {
                return;
            }
            Player player = event.getPlayer();
            if (player.isSneaking()) {
                return;
            }
            Block block = event.getClickedBlock();
            if (block == null || !(block.getState() instanceof Sign sign)) {
                return;
            }

            List<Component> lines = readSignLines(sign, player);
            Optional<SignParser.ParsedSign> optParsed = SignParser.parseComponentLines(lines);
            if (optParsed.isEmpty()) {
                return;
            }

            SignParser.ParsedSign parsed = optParsed.get();
            SignExtConfig cfg = config;
            if (!cfg.isActionEnabled(parsed.type())) {
                return;
            }

            // 阻止原版 1.20+ 右键打开木牌编辑界面
            event.setCancelled(true);

            // 防手抖冷却
            long now = System.currentTimeMillis();
            if (cfg.clickCooldownMs() > 0) {
                Long lastClick = clickDebounce.get(player.getUniqueId());
                if (lastClick != null && (now - lastClick) < cfg.clickCooldownMs()) {
                    return;
                }
                clickDebounce.put(player.getUniqueId(), now);
            }

            if (!requirePermission(player, parsed.type().usePermission())) {
                return;
            }
            if (!SignParser.hasValidArguments(parsed)) {
                send(player, "invalid-sign", parsed.type().tag());
                return;
            }

            executeFunctionalSign(player, parsed, cfg, now);
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onPlayerQuit(PlayerQuitEvent event) {
            UUID uuid = event.getPlayer().getUniqueId();
            clickDebounce.remove(uuid);
        }
    }

    // =========================================================================
    // 功能木牌创建与执行
    // =========================================================================

    private void handleFunctionalSignCreate(
            SignChangeEvent event,
            Player player,
            SignParser.ParsedSign parsed,
            List<String> rawLines,
            SignExtConfig cfg
    ) {
        SignActionType type = parsed.type();
        if (!requirePermission(player, type.createPermission())) {
            event.setCancelled(true);
            return;
        }
        if (type == SignActionType.COMMAND && parsed.consoleCommand()
                && !requirePermission(player, PERM_CREATE_COMMAND_CONSOLE)) {
            event.setCancelled(true);
            return;
        }
        if (!SignParser.hasValidArguments(parsed)) {
            event.setCancelled(true);
            send(player, "create-missing-arg", type.tag());
            return;
        }

        // 渲染标准功能木牌首行样式
        event.line(0, ComponentFormatter.format(cfg.headerTemplate(type)));

        // [Command] 木牌保留第 2~4 行原始命令文本，避免颜色代码破坏命令
        if (type != SignActionType.COMMAND) {
            boolean allowLegacy = cfg.colorSignEnabled() && hasPermission(player, PERM_COLOR);
            boolean allowMini = cfg.miniMessageSignEnabled() && hasPermission(player, PERM_MINIMESSAGE);
            if (allowLegacy || allowMini) {
                for (int i = 1; i < 4; i++) {
                    String raw = rawLines.get(i);
                    if (!raw.isEmpty()) {
                        event.line(i, SignParser.renderSignLine(raw, allowLegacy, allowMini));
                    }
                }
            }
        }

        send(player, "created", type.tag());
    }

    private void executeFunctionalSign(
            Player player,
            SignParser.ParsedSign parsed,
            SignExtConfig cfg,
            long nowMillis
    ) {
        switch (parsed.type()) {
            case WARP -> runOnPlayer(player, () -> player.performCommand("warp " + parsed.argument()));
            case KIT -> runOnPlayer(player, () -> player.performCommand("kit get " + parsed.argument()));
            case SPAWN -> runOnPlayer(player, () -> player.performCommand("spawn"));
            case HEAL -> executeHeal(player, cfg, nowMillis);
            case FEED -> executeFeed(player, cfg, nowMillis);
            case TRASH -> executeTrash(player, cfg);
            case COMMAND -> executeCommand(player, parsed);
            case SERVER -> executeServer(player, parsed.argument());
        }
    }

    private void executeHeal(Player player, SignExtConfig cfg, long nowMillis) {
        if (!checkActionCooldown(player, healCooldowns, cfg.healCooldownSeconds(), nowMillis)) {
            return;
        }
        runOnPlayer(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            AttributeInstance maxHpAttr = player.getAttribute(Attribute.MAX_HEALTH);
            double maxHealth = maxHpAttr != null ? maxHpAttr.getValue() : 20.0;
            player.setHealth(maxHealth);
            if (cfg.healExtinguishFire()) {
                player.setFireTicks(0);
            }
            if (cfg.healClearNegativeEffects()) {
                for (PotionEffect effect : new ArrayList<>(player.getActivePotionEffects())) {
                    if (NEGATIVE_EFFECTS.contains(effect.getType())) {
                        player.removePotionEffect(effect.getType());
                    }
                }
            }
            send(player, "healed");
        });
    }

    private void executeFeed(Player player, SignExtConfig cfg, long nowMillis) {
        if (!checkActionCooldown(player, feedCooldowns, cfg.feedCooldownSeconds(), nowMillis)) {
            return;
        }
        runOnPlayer(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            player.setFoodLevel(20);
            player.setSaturation((float) cfg.feedSaturation());
            try {
                player.setExhaustion(0f);
            } catch (RuntimeException ignored) {
                // 兼容 MockBukkit 等未实现 setExhaustion 的测试运行时
            }
            send(player, "fed");
        });
    }

    private void executeTrash(Player player, SignExtConfig cfg) {
        int size = Math.max(1, Math.min(6, cfg.trashRows())) * 9;
        Component title = ComponentFormatter.format(cfg.trashTitle());
        runOnPlayer(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            Inventory trashInv = Bukkit.createInventory(null, size, title);
            player.openInventory(trashInv);
        });
    }

    private void executeCommand(Player player, SignParser.ParsedSign parsed) {
        String command = SignParser.applyCommandPlaceholders(
                parsed.argument(),
                player.getName(),
                player.getUniqueId().toString()
        );
        if (command.isBlank()) {
            return;
        }
        if (parsed.consoleCommand()) {
            // Folia/Canvas：控制台派发命令必须在全局区域线程执行
            ModuleContext ctx = getContext();
            if (ctx != null) {
                ctx.runTask(() -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command));
            } else {
                scheduler().runTask(() -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), command));
            }
        } else {
            runOnPlayer(player, () -> {
                if (player.isOnline()) {
                    player.performCommand(command);
                }
            });
        }
    }

    private void executeServer(Player player, String targetServer) {
        runOnPlayer(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            boolean ok = crossServer().connectPlayer(player, targetServer);
            if (ok) {
                send(player, "server-connecting", targetServer);
            } else {
                send(player, "server-connect-failed", targetServer);
            }
        });
    }

    private boolean checkActionCooldown(Player player, Map<UUID, Long> cooldownMap, int cooldownSec, long nowMillis) {
        if (cooldownSec <= 0 || hasPermission(player, PERM_BYPASS_COOLDOWN)) {
            return true;
        }
        long expiresAt = cooldownMap.getOrDefault(player.getUniqueId(), 0L);
        if (expiresAt > nowMillis) {
            long remainingSec = Math.max(1L, (expiresAt - nowMillis + 999L) / 1000L);
            sendCore(player, "common.cooldown", remainingSec);
            return false;
        }
        cooldownMap.put(player.getUniqueId(), nowMillis + cooldownSec * 1000L);
        return true;
    }

    @NotNull
    private static List<Component> readSignLines(@NotNull Sign sign, @NotNull Player player) {
        try {
            return sign.getTargetSide(player).lines();
        } catch (Throwable ignored) {
            return sign.getSide(Side.FRONT).lines();
        }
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
    // 配置模型
    // =========================================================================

    private record SignExtConfig(
            boolean colorSignEnabled,
            boolean miniMessageSignEnabled,
            Map<SignActionType, Boolean> actionToggles,
            Map<SignActionType, String> headers,
            long clickCooldownMs,
            int healCooldownSeconds,
            boolean healClearNegativeEffects,
            boolean healExtinguishFire,
            int feedCooldownSeconds,
            double feedSaturation,
            String trashTitle,
            int trashRows
    ) {
        boolean isActionEnabled(@NotNull SignActionType type) {
            return Boolean.TRUE.equals(actionToggles.get(type));
        }

        @NotNull
        String headerTemplate(@NotNull SignActionType type) {
            return headers.getOrDefault(type, type.defaultHeader());
        }

        static SignExtConfig defaults() {
            Map<SignActionType, Boolean> toggles = new EnumMap<>(SignActionType.class);
            Map<SignActionType, String> headers = new EnumMap<>(SignActionType.class);
            for (SignActionType type : SignActionType.values()) {
                toggles.put(type, true);
                headers.put(type, type.defaultHeader());
            }
            return new SignExtConfig(
                    true, true, toggles, headers,
                    500L, 30, true, true, 30, 5.0,
                    "<dark_gray>垃圾桶 - 关闭后物品将销毁", 4
            );
        }

        static SignExtConfig from(@NotNull FileConfiguration cfg) {
            boolean colorSign = cfg.getBoolean("features.color-sign", true);
            boolean miniSign = cfg.getBoolean("features.minimessage-sign", true);

            Map<SignActionType, Boolean> toggles = new EnumMap<>(SignActionType.class);
            Map<SignActionType, String> headers = new EnumMap<>(SignActionType.class);
            for (SignActionType type : SignActionType.values()) {
                toggles.put(type, cfg.getBoolean("features." + type.configKey(), true));
                headers.put(type, cfg.getString("headers." + type.configKey(), type.defaultHeader()));
            }

            long clickMs = Math.max(0L, cfg.getLong("click-cooldown-ms", 500L));
            int healCd = Math.max(0, cfg.getInt("heal.cooldown-seconds", 30));
            boolean clearNeg = cfg.getBoolean("heal.clear-negative-effects", true);
            boolean extinguish = cfg.getBoolean("heal.extinguish-fire", true);
            int feedCd = Math.max(0, cfg.getInt("feed.cooldown-seconds", 30));
            double saturation = Math.max(0.0, cfg.getDouble("feed.saturation", 5.0));
            String trashTitle = cfg.getString("trash.title", "<dark_gray>垃圾桶 - 关闭后物品将销毁");
            int trashRows = Math.max(1, Math.min(6, cfg.getInt("trash.rows", 4)));

            return new SignExtConfig(
                    colorSign, miniSign, toggles, headers,
                    clickMs, healCd, clearNeg, extinguish,
                    feedCd, saturation,
                    trashTitle == null ? "<dark_gray>垃圾桶" : trashTitle,
                    trashRows
            );
        }
    }
}
