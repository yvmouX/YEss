package cn.yvmou.yess.module.kit;

import cn.yvmou.ylib.command.args.Argument;
import cn.yvmou.ylib.command.context.CommandContext;
import cn.yvmou.ylib.command.tree.CommandNode;
import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.module.ModuleContext;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.ComponentFormatter;
import cn.yvmou.yess.core.EssModule;
import cn.yvmou.yess.core.ModuleIds;
import cn.yvmou.yess.core.PlayerProfile;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.OfflinePlayer;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.logging.Level;
import java.util.stream.Collectors;

/**
 * 跨服礼包模块（{@code kit}，主命令 {@code /kit}，别名 {@code /gift}）。
 * <p>
 * 全面替代旧版文件存储 {@code gift}：
 * <ul>
 *     <li>礼包定义与物品 Base64 存于共享表 {@code {prefix}kits}，编辑/删除自动跨服广播刷新缓存。</li>
 *     <li>玩家领取记录存于 {@code {prefix}kit_claims}，事务原子校验冷却、最大领取次数与首次入服防重领。</li>
 *     <li>预览与编辑 GUI 均使用每会话独立 {@link org.bukkit.inventory.InventoryHolder}，零并发串数据风险。</li>
 * </ul>
 * </p>
 */
public final class KitModule extends EssModule {

    public static final String PERM_LIST = "yess.kit.list";
    public static final String PERM_USE = "yess.kit.use";
    public static final String PERM_PREVIEW = "yess.kit.preview";
    public static final String PERM_ADMIN = "yess.kit.admin";
    public static final String PERM_CLAIM_PREFIX = "yess.kit.claim.";

    public static final String ACTION_KITS_RELOAD = "kits_reload";

    private static final PlainTextComponentSerializer PLAIN = PlainTextComponentSerializer.plainText();

    private record SweetMailSettings(
            boolean enabled,
            @NotNull String sender,
            @NotNull String title,
            @NotNull String icon,
            int expireDays,
            @NotNull List<String> content
    ) {
        private static final String DEFAULT_SENDER = "系统";
        private static final String DEFAULT_TITLE = "【礼包补发】{kit}";
        private static final String DEFAULT_ICON = "CHEST";
        private static final int DEFAULT_EXPIRE_DAYS = 30;
        private static final List<String> DEFAULT_CONTENT = List.of(
                "你在领取礼包【{kit}】时背包空间不足，",
                "{sender}已将剩余 {count} 组物品打包寄送至你的邮箱，请及时查收附件！"
        );
    }

    private record DeliveryResult(int droppedCount, int mailedCount) {
        boolean anyDropped() {
            return droppedCount > 0;
        }

        boolean anyMailed() {
            return mailedCount > 0;
        }
    }

    private final Map<String, KitDefinition> kitCache = new ConcurrentHashMap<>();
    private final Map<UUID, Map<String, KitRepository.ClaimRecord>> playerClaimCache = new ConcurrentHashMap<>();
    private final SweetMailKitHook sweetMailHook = new SweetMailKitHook();
    private KitRepository repository;

    public KitModule(@NotNull YEssPlugin plugin) {
        super(plugin, ModuleIds.KIT, "跨服礼包系统", "全网共享数据库礼包、事务级跨服防重领冷却限次、独立会话预览/编辑 GUI 与首次入服新手礼包");
    }

    @Override
    protected void initSchema(@NotNull Database database) throws SQLException {
        KitRepository.migrate(migration(), database);
    }

    @Override
    protected void onModuleEnable(@NotNull ModuleContext context) {
        this.repository = new KitRepository(storage());
        this.sweetMailHook.refresh();
        reloadKitCacheAsync();

        subscribeCrossServer(ACTION_KITS_RELOAD, msg -> reloadKitCacheAsync());
        context.registerListener(new KitListener());
        context.registerCommand(buildKitCommand());

        registerPlaceholderPrefix("kit_cooldown_", this::resolveKitCooldownPlaceholder);
        for (Player player : Bukkit.getOnlinePlayers()) {
            refreshPlayerClaimCacheAsync(player.getUniqueId());
        }
    }

    @Override
    protected void onModuleReload() {
        this.sweetMailHook.refresh();
        reloadKitCacheAsync();
    }

    @Override
    protected void onModuleDisable() {
        kitCache.clear();
        playerClaimCache.clear();
    }

    @NotNull
    public KitRepository repository() {
        return repository;
    }

    @NotNull
    public SweetMailKitHook sweetMailHook() {
        return sweetMailHook;
    }

    @NotNull
    public Optional<KitDefinition> getCachedKit(@NotNull String rawName) {
        return Optional.ofNullable(kitCache.get(KitDefinition.normalizeName(rawName)));
    }

    @NotNull
    public Collection<KitDefinition> getCachedKits() {
        return Collections.unmodifiableCollection(kitCache.values());
    }

    @NotNull
    public CompletableFuture<Void> reloadKitCacheAsync() {
        return repository.findAllKitsAsync().thenAccept(loaded -> {
            kitCache.clear();
            kitCache.putAll(loaded);
        }).exceptionally(ex -> {
            plugin().getLogger().log(Level.SEVERE, "异步刷新礼包缓存失败", ex);
            return null;
        });
    }

    // ==================== 命令树（/kit, 别名 /gift） ====================

    private CommandNode buildKitCommand() {
        Argument<String> kitArg = Argument.string("name")
                .suggests((s, c, cur) -> suggestKitNames(cur));
        Argument<String> newKitArg = Argument.string("name");
        Argument<String> playerArg = Argument.string("player")
                .suggests((s, c, cur) -> {
                    String lower = cur == null ? "" : cur.toLowerCase(Locale.ROOT);
                    return Bukkit.getOnlinePlayers().stream()
                            .map(Player::getName)
                            .filter(n -> n.toLowerCase(Locale.ROOT).startsWith(lower))
                            .sorted(String.CASE_INSENSITIVE_ORDER)
                            .collect(Collectors.toList());
                });

        return CommandNode.literal("kit")
                .aliases("gift")
                .description("跨服礼包主命令")
                .executes(this::handleList)
                .then(CommandNode.literal("list")
                        .permission(PERM_LIST)
                        .executes(this::handleList))
                .then(CommandNode.literal("get")
                        .permission(PERM_USE)
                        .then(CommandNode.argument(kitArg)
                                .permission(PERM_USE)
                                .executes(this::handleGet)))
                .then(CommandNode.literal("claim")
                        .permission(PERM_USE)
                        .then(CommandNode.argument(kitArg)
                                .permission(PERM_USE)
                                .executes(this::handleGet)))
                .then(CommandNode.literal("preview")
                        .permission(PERM_PREVIEW)
                        .then(CommandNode.argument(kitArg)
                                .permission(PERM_PREVIEW)
                                .executes(this::handlePreview)))
                .then(CommandNode.literal("look")
                        .permission(PERM_PREVIEW)
                        .then(CommandNode.argument(kitArg)
                                .permission(PERM_PREVIEW)
                                .executes(this::handlePreview)))
                .then(CommandNode.literal("create")
                        .permission(PERM_ADMIN)
                        .then(CommandNode.argument(newKitArg)
                                .permission(PERM_ADMIN)
                                .executes(this::handleCreate)))
                .then(CommandNode.literal("edit")
                        .permission(PERM_ADMIN)
                        .then(CommandNode.argument(kitArg)
                                .permission(PERM_ADMIN)
                                .executes(this::handleEdit)))
                .then(CommandNode.literal("delete")
                        .permission(PERM_ADMIN)
                        .then(CommandNode.argument(kitArg)
                                .permission(PERM_ADMIN)
                                .executes(this::handleDelete)))
                .then(CommandNode.literal("give")
                        .permission(PERM_ADMIN)
                        .then(CommandNode.argument(playerArg)
                                .permission(PERM_ADMIN)
                                .then(CommandNode.argument(kitArg)
                                        .permission(PERM_ADMIN)
                                        .executes(this::handleGive))))
                .then(CommandNode.literal("setcooldown")
                        .permission(PERM_ADMIN)
                        .then(CommandNode.argument(kitArg)
                                .permission(PERM_ADMIN)
                                .then(CommandNode.argument(Argument.integer("seconds"))
                                        .permission(PERM_ADMIN)
                                        .executes(this::handleSetCooldown))))
                .then(CommandNode.literal("setmax")
                        .permission(PERM_ADMIN)
                        .then(CommandNode.argument(kitArg)
                                .permission(PERM_ADMIN)
                                .then(CommandNode.argument(Argument.integer("count"))
                                        .permission(PERM_ADMIN)
                                        .executes(this::handleSetMax))))
                .then(CommandNode.literal("setfirstjoin")
                        .permission(PERM_ADMIN)
                        .then(CommandNode.argument(kitArg)
                                .permission(PERM_ADMIN)
                                .then(CommandNode.argument(Argument.bool("enabled"))
                                        .permission(PERM_ADMIN)
                                        .executes(this::handleSetFirstJoin))))
                .then(CommandNode.literal("setautoequip")
                        .permission(PERM_ADMIN)
                        .then(CommandNode.argument(kitArg)
                                .permission(PERM_ADMIN)
                                .then(CommandNode.argument(Argument.bool("enabled"))
                                        .permission(PERM_ADMIN)
                                        .executes(this::handleSetAutoEquip))));
    }

    // ==================== 玩家命令处理 ====================

    private void handleList(CommandSender sender, CommandContext ctx) {
        if (!requirePermission(sender, PERM_LIST)) {
            return;
        }
        List<KitDefinition> kits = new ArrayList<>(kitCache.values());
        kits.sort(Comparator.comparing(KitDefinition::name));
        if (kits.isEmpty()) {
            send(sender, "list-empty");
            return;
        }

        if (!(sender instanceof Player player)) {
            sendPlain(sender, "list-header", kits.size());
            for (KitDefinition kit : kits) {
                sendPlain(sender, "list-entry",
                        formatKitDisplayName(kit),
                        kit.name(),
                        component(sender, "list-status-ready"),
                        kit.name());
            }
            sendPlain(sender, "list-footer");
            return;
        }

        repository.getPlayerClaimsAsync(player.getUniqueId()).whenComplete((claims, err) -> {
            if (err != null) {
                sendCore(player, "common.internal-error");
                return;
            }
            playerClaimCache.put(player.getUniqueId(), new ConcurrentHashMap<>(claims));
            long now = System.currentTimeMillis();
            requireContext().runTask(player, () -> {
                if (!player.isOnline()) {
                    return;
                }
                sendPlain(player, "list-header", kits.size());
                for (KitDefinition kit : kits) {
                    Component status = buildStatusComponent(player, kit, claims.get(kit.name()), now);
                    sendPlain(player, "list-entry", formatKitDisplayName(kit), kit.name(), status, kit.name());
                }
                sendPlain(player, "list-footer");
            });
        });
    }

    private Component buildStatusComponent(
            @NotNull Player player,
            @NotNull KitDefinition kit,
            @Nullable KitRepository.ClaimRecord record,
            long nowMillis
    ) {
        if (!hasKitClaimPermission(player, kit)) {
            return component(player, "list-status-no-perm");
        }
        int count = record == null ? 0 : record.claimCount();
        long lastClaimed = record == null ? 0L : record.lastClaimedAt();
        if (kit.maxClaims() > 0 && count >= kit.maxClaims()) {
            return component(player, "list-status-exhausted", count, kit.maxClaims());
        }
        if (kit.cooldownSeconds() > 0L && lastClaimed > 0L) {
            long unlockAt = lastClaimed + kit.cooldownSeconds() * 1000L;
            if (nowMillis < unlockAt) {
                long rem = (unlockAt - nowMillis + 999L) / 1000L;
                return component(player, "list-status-cooldown", PlayerProfile.formatPlaytime(rem));
            }
        }
        return component(player, "list-status-ready");
    }

    private void handleGet(CommandSender sender, CommandContext ctx) {
        if (!requirePermission(sender, PERM_USE)) {
            return;
        }
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        String kitName = KitDefinition.normalizeName(ctx.getRequired("name"));
        KitDefinition kit = kitCache.get(kitName);
        if (kit == null) {
            send(player, "not-found", kitName);
            return;
        }
        if (!hasKitClaimPermission(player, kit)) {
            send(player, "no-kit-permission", formatKitDisplayName(kit));
            return;
        }

        List<ItemStack> items = KitItemSerializer.extractNonEmptyItems(KitItemSerializer.deserializeFromBase64(kit.itemsBlob()));
        if (items.isEmpty()) {
            send(player, "empty-kit", formatKitDisplayName(kit));
            return;
        }

        boolean rejectWhenFull = !isSweetMailActive()
                && "REJECT".equalsIgnoreCase(moduleConfig().getString("inventory-full-policy", "DROP"));
        boolean autoEquip = isAutoEquipEnabledForKit(kit);
        boolean includeOffhand = isAutoEquipIncludeOffhand();
        ModuleContext mctx = requireContext();

        // 在玩家实体线程预检背包空位（若配置为 REJECT 模式，扣除可直接穿戴到空闲装备槽的件数）
        mctx.runTask(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            if (rejectWhenFull) {
                int emptySlots = countEmptyStorageSlots(player);
                int requiredSlots = requiredStorageSlotsForDelivery(player, items, autoEquip, includeOffhand);
                if (emptySlots < requiredSlots) {
                    send(player, "inventory-full-reject", requiredSlots, formatKitDisplayName(kit));
                    return;
                }
            }

            long now = System.currentTimeMillis();
            repository.tryClaimAtomicAsync(player.getUniqueId(), kit, now).whenComplete((result, err) -> {
                if (err != null) {
                    plugin().getLogger().log(Level.SEVERE, "原子领取礼包失败: " + kit.name(), err);
                    sendCore(player, "common.internal-error");
                    return;
                }
                if (result.status() == KitRepository.ClaimStatus.MAX_CLAIMS_REACHED) {
                    mctx.runTask(player, () -> {
                        if (player.isOnline()) {
                            send(player, "max-claims-reached", formatKitDisplayName(kit), result.claimCount(), result.maxClaims());
                        }
                    });
                    return;
                }
                if (result.status() == KitRepository.ClaimStatus.ON_COOLDOWN) {
                    mctx.runTask(player, () -> {
                        if (player.isOnline()) {
                            send(player, "cooldown", formatKitDisplayName(kit), PlayerProfile.formatPlaytime(result.remainingCooldownSeconds()));
                        }
                    });
                    return;
                }

                // 事务成功：更新本地缓存并切回实体线程发放物品
                playerClaimCache
                        .computeIfAbsent(player.getUniqueId(), k -> new ConcurrentHashMap<>())
                        .put(kit.name(), new KitRepository.ClaimRecord(result.claimCount(), now));

                mctx.runTask(player, () -> {
                    if (!player.isOnline()) {
                        // 极小概率竞态：事务提交后发放前掉线，自动回滚计数防吞礼包
                        repository.rollbackClaimAsync(player.getUniqueId(), kit.name(), result.previousLastClaimedAt());
                        return;
                    }
                    DeliveryResult delivery = deliverItemsOnEntityThread(player, kit, items, autoEquip);
                    Component kitDisplay = formatKitDisplayName(kit);
                    if (delivery.anyMailed()) {
                        send(player, "claimed", kitDisplay);
                        send(player, "overflow-mailed", delivery.mailedCount(), loadSweetMailSettings().sender(), kitDisplay);
                    } else {
                        send(player, delivery.anyDropped() ? "claimed-dropped" : "claimed", kitDisplay);
                    }
                });
            });
        });
    }

    private void handlePreview(CommandSender sender, CommandContext ctx) {
        if (!requirePermission(sender, PERM_PREVIEW)) {
            return;
        }
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        String kitName = KitDefinition.normalizeName(ctx.getRequired("name"));
        KitDefinition kit = kitCache.get(kitName);
        if (kit == null) {
            send(player, "not-found", kitName);
            return;
        }

        int rows = Math.max(1, Math.min(6, moduleConfig().getInt("gui.rows", 6)));
        Component title = ComponentFormatter.format(
                moduleConfig().getString("gui.preview-title", "<dark_aqua>礼包预览：<white>{0}</white>"),
                formatKitDisplayName(kit)
        );
        ItemStack[] items = KitItemSerializer.deserializeFromBase64(kit.itemsBlob());

        requireContext().runTask(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            KitGuiHolders.KitPreviewHolder holder = new KitGuiHolders.KitPreviewHolder(kit.name(), player.getUniqueId());
            Inventory inv = Bukkit.createInventory(holder, rows * 9, title);
            holder.bindInventory(inv);
            fillInventorySafely(inv, items);
            player.openInventory(inv);
        });
    }

    // ==================== 管理员命令处理 ====================

    private void handleCreate(CommandSender sender, CommandContext ctx) {
        if (!requirePermission(sender, PERM_ADMIN)) {
            return;
        }
        String rawName = ctx.getRequired("name");
        if (!KitDefinition.isValidName(rawName)) {
            send(sender, "invalid-name");
            return;
        }
        String name = KitDefinition.normalizeName(rawName);
        if (kitCache.containsKey(name)) {
            send(sender, "already-exists", name);
            return;
        }
        KitDefinition created = new KitDefinition(name, rawName.trim(), null, 0L, 0, false, false, "", System.currentTimeMillis());
        kitCache.put(name, created);

        repository.saveKitAsync(created).whenComplete((v, err) -> {
            if (err != null) {
                kitCache.remove(name, created);
                sendCore(sender, "common.internal-error");
                return;
            }
            broadcastReload();
            if (sender instanceof Player player) {
                requireContext().runTask(player, () -> {
                    if (player.isOnline()) {
                        send(player, "created", name);
                        openEditorGui(player, created);
                    }
                });
            } else {
                send(sender, "created-console", name);
            }
        });
    }

    private void handleEdit(CommandSender sender, CommandContext ctx) {
        if (!requirePermission(sender, PERM_ADMIN)) {
            return;
        }
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        String name = KitDefinition.normalizeName(ctx.getRequired("name"));
        KitDefinition kit = kitCache.get(name);
        if (kit == null) {
            send(player, "not-found", name);
            return;
        }
        requireContext().runTask(player, () -> {
            if (player.isOnline()) {
                openEditorGui(player, kit);
            }
        });
    }

    private void handleDelete(CommandSender sender, CommandContext ctx) {
        if (!requirePermission(sender, PERM_ADMIN)) {
            return;
        }
        String name = KitDefinition.normalizeName(ctx.getRequired("name"));
        if (!kitCache.containsKey(name)) {
            send(sender, "not-found", name);
            return;
        }
        repository.deleteKitAsync(name).whenComplete((deleted, err) -> {
            if (err != null) {
                sendCore(sender, "common.internal-error");
                return;
            }
            kitCache.remove(name);
            for (Map<String, KitRepository.ClaimRecord> claims : playerClaimCache.values()) {
                claims.remove(name);
            }
            broadcastReload();
            send(sender, "deleted", name);
        });
    }

    private void handleGive(CommandSender sender, CommandContext ctx) {
        if (!requirePermission(sender, PERM_ADMIN)) {
            return;
        }
        String targetName = ctx.getRequired("player");
        String kitName = KitDefinition.normalizeName(ctx.getRequired("name"));
        Player target = Bukkit.getPlayerExact(targetName);
        if (target == null) {
            sendCore(sender, "common.player-offline", targetName);
            return;
        }
        KitDefinition kit = kitCache.get(kitName);
        if (kit == null) {
            send(sender, "not-found", kitName);
            return;
        }
        List<ItemStack> items = KitItemSerializer.extractNonEmptyItems(KitItemSerializer.deserializeFromBase64(kit.itemsBlob()));
        if (items.isEmpty()) {
            send(sender, "empty-kit", formatKitDisplayName(kit));
            return;
        }
        boolean autoEquip = isAutoEquipEnabledForKit(kit);
        requireContext().runTask(target, () -> {
            if (!target.isOnline()) {
                return;
            }
            DeliveryResult delivery = deliverItemsOnEntityThread(target, kit, items, autoEquip);
            Component kitDisplay = formatKitDisplayName(kit);
            send(sender, "given-sender", target.getName(), kitDisplay);
            send(target, "given-target", sender.getName(), kitDisplay);
            if (delivery.anyMailed()) {
                send(target, "overflow-mailed", delivery.mailedCount(), loadSweetMailSettings().sender(), kitDisplay);
            }
        });
    }

    private void handleSetCooldown(CommandSender sender, CommandContext ctx) {
        if (!requirePermission(sender, PERM_ADMIN)) {
            return;
        }
        String name = KitDefinition.normalizeName(ctx.getRequired("name"));
        Integer seconds = ctx.getRequired("seconds");
        if (seconds < 0) {
            sendCore(sender, "common.invalid-number", seconds);
            return;
        }
        KitDefinition existing = kitCache.get(name);
        if (existing == null) {
            send(sender, "not-found", name);
            return;
        }
        KitDefinition updated = existing.withCooldownSeconds(seconds, System.currentTimeMillis());
        kitCache.put(name, updated);
        repository.saveKitAsync(updated).whenComplete((v, err) -> {
            if (err != null) {
                sendCore(sender, "common.internal-error");
                return;
            }
            broadcastReload();
            send(sender, "cooldown-updated", formatKitDisplayName(updated), seconds);
        });
    }

    private void handleSetMax(CommandSender sender, CommandContext ctx) {
        if (!requirePermission(sender, PERM_ADMIN)) {
            return;
        }
        String name = KitDefinition.normalizeName(ctx.getRequired("name"));
        Integer count = ctx.getRequired("count");
        if (count < 0) {
            sendCore(sender, "common.invalid-number", count);
            return;
        }
        KitDefinition existing = kitCache.get(name);
        if (existing == null) {
            send(sender, "not-found", name);
            return;
        }
        KitDefinition updated = existing.withMaxClaims(count, System.currentTimeMillis());
        kitCache.put(name, updated);
        repository.saveKitAsync(updated).whenComplete((v, err) -> {
            if (err != null) {
                sendCore(sender, "common.internal-error");
                return;
            }
            broadcastReload();
            send(sender, "max-claims-updated", formatKitDisplayName(updated), count);
        });
    }

    private void handleSetFirstJoin(CommandSender sender, CommandContext ctx) {
        if (!requirePermission(sender, PERM_ADMIN)) {
            return;
        }
        String name = KitDefinition.normalizeName(ctx.getRequired("name"));
        Boolean enabled = ctx.getRequired("enabled");
        KitDefinition existing = kitCache.get(name);
        if (existing == null) {
            send(sender, "not-found", name);
            return;
        }
        KitDefinition updated = existing.withFirstJoin(Boolean.TRUE.equals(enabled), System.currentTimeMillis());
        kitCache.put(name, updated);
        repository.saveKitAsync(updated).whenComplete((v, err) -> {
            if (err != null) {
                sendCore(sender, "common.internal-error");
                return;
            }
            broadcastReload();
            send(sender, "first-join-updated", formatKitDisplayName(updated), enabled);
        });
    }

    private void handleSetAutoEquip(CommandSender sender, CommandContext ctx) {
        if (!requirePermission(sender, PERM_ADMIN)) {
            return;
        }
        String name = KitDefinition.normalizeName(ctx.getRequired("name"));
        Boolean enabled = ctx.getRequired("enabled");
        KitDefinition existing = kitCache.get(name);
        if (existing == null) {
            send(sender, "not-found", name);
            return;
        }
        KitDefinition updated = existing.withAutoEquip(Boolean.TRUE.equals(enabled), System.currentTimeMillis());
        kitCache.put(name, updated);
        repository.saveKitAsync(updated).whenComplete((v, err) -> {
            if (err != null) {
                sendCore(sender, "common.internal-error");
                return;
            }
            broadcastReload();
            send(sender, "auto-equip-updated", formatKitDisplayName(updated), enabled);
        });
    }

    // ==================== GUI / 物品发放 / 首次入服 ====================

    private void openEditorGui(@NotNull Player player, @NotNull KitDefinition kit) {
        int rows = Math.max(1, Math.min(6, moduleConfig().getInt("gui.rows", 6)));
        Component title = ComponentFormatter.format(
                moduleConfig().getString("gui.editor-title", "<dark_green>编辑礼包：<white>{0}</white>"),
                formatKitDisplayName(kit)
        );
        KitGuiHolders.KitEditorHolder holder = new KitGuiHolders.KitEditorHolder(kit.name(), player.getUniqueId());
        Inventory inv = Bukkit.createInventory(holder, rows * 9, title);
        holder.bindInventory(inv);
        fillInventorySafely(inv, KitItemSerializer.deserializeFromBase64(kit.itemsBlob()));
        player.openInventory(inv);
    }

    private boolean hasKitClaimPermission(@NotNull Player player, @NotNull KitDefinition kit) {
        if (!hasPermission(player, PERM_USE)) {
            return false;
        }
        if (kit.permission() != null && !kit.permission().isBlank()) {
            return hasPermission(player, kit.permission());
        }
        if (moduleConfig().getBoolean("require-per-kit-permission", false)) {
            return hasPermission(player, PERM_CLAIM_PREFIX + kit.name());
        }
        return true;
    }

    private void grantFirstJoinKits(@NotNull Player player) {
        if (!moduleConfig().getBoolean("first-join.enabled", true)) {
            return;
        }
        List<KitDefinition> firstJoinKits = new ArrayList<>();
        for (KitDefinition kit : kitCache.values()) {
            if (kit.firstJoin()) {
                firstJoinKits.add(kit);
            }
        }
        if (firstJoinKits.isEmpty()) {
            return;
        }

        ModuleContext mctx = getContext();
        if (mctx == null) {
            return;
        }
        long delayTicks = Math.max(1L, moduleConfig().getLong("first-join.delay-ticks", 20L));
        mctx.runLater(player, () -> {
            if (!player.isOnline() || !isEnabled()) {
                return;
            }
            long now = System.currentTimeMillis();
            for (KitDefinition kit : firstJoinKits) {
                List<ItemStack> items = KitItemSerializer.extractNonEmptyItems(
                        KitItemSerializer.deserializeFromBase64(kit.itemsBlob()));
                if (items.isEmpty()) {
                    continue;
                }
                repository.tryClaimFirstJoinAtomicAsync(player.getUniqueId(), kit.name(), now).whenComplete((granted, err) -> {
                    if (err != null || !Boolean.TRUE.equals(granted)) {
                        return;
                    }
                    playerClaimCache
                            .computeIfAbsent(player.getUniqueId(), k -> new ConcurrentHashMap<>())
                            .put(kit.name(), new KitRepository.ClaimRecord(1, now));
                    boolean autoEquip = isAutoEquipEnabledForKit(kit);
                    mctx.runTask(player, () -> {
                        if (!player.isOnline()) {
                            return;
                        }
                        DeliveryResult delivery = deliverItemsOnEntityThread(player, kit, items, autoEquip);
                        Component kitDisplay = formatKitDisplayName(kit);
                        send(player, "first-join-granted", kitDisplay);
                        if (delivery.anyMailed()) {
                            send(player, "overflow-mailed", delivery.mailedCount(), loadSweetMailSettings().sender(), kitDisplay);
                        }
                    });
                });
            }
        }, delayTicks);
    }

    private void refreshPlayerClaimCacheAsync(@NotNull UUID playerUuid) {
        repository.getPlayerClaimsAsync(playerUuid).thenAccept(claims ->
                playerClaimCache.put(playerUuid, new ConcurrentHashMap<>(claims)));
    }

    private void broadcastReload() {
        publishCrossServer(ACTION_KITS_RELOAD, b -> b.put("ts", System.currentTimeMillis()));
    }

    private String resolveKitCooldownPlaceholder(@Nullable OfflinePlayer player, @NotNull String rawKitName) {
        if (player == null || rawKitName.isBlank()) {
            return "0";
        }
        String name = KitDefinition.normalizeName(rawKitName);
        KitDefinition kit = kitCache.get(name);
        if (kit == null || kit.cooldownSeconds() <= 0L) {
            return "0";
        }
        Map<String, KitRepository.ClaimRecord> claims = playerClaimCache.get(player.getUniqueId());
        if (claims == null) {
            return "0";
        }
        KitRepository.ClaimRecord rec = claims.get(name);
        if (rec == null || rec.lastClaimedAt() <= 0L) {
            return "0";
        }
        long unlockAt = rec.lastClaimedAt() + kit.cooldownSeconds() * 1000L;
        long now = System.currentTimeMillis();
        if (now >= unlockAt) {
            return "0";
        }
        return Long.toString((unlockAt - now + 999L) / 1000L);
    }

    private List<String> suggestKitNames(@Nullable String current) {
        String lower = current == null ? "" : current.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String name : kitCache.keySet()) {
            if (name.startsWith(lower)) {
                out.add(name);
            }
        }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    @NotNull
    private static Component formatKitDisplayName(@NotNull KitDefinition kit) {
        return ComponentFormatter.format(kit.displayName());
    }

    private static void fillInventorySafely(@NotNull Inventory inv, @NotNull ItemStack[] items) {
        int limit = Math.min(inv.getSize(), items.length);
        for (int i = 0; i < limit; i++) {
            if (items[i] != null && !items[i].getType().isAir()) {
                inv.setItem(i, items[i].clone());
            }
        }
    }

    private boolean isAutoEquipEnabledForKit(@NotNull KitDefinition kit) {
        return kit.autoEquip() || moduleConfig().getBoolean("auto-equip.default-enabled", false);
    }

    private boolean isAutoEquipReplacePolicy() {
        return "REPLACE".equalsIgnoreCase(moduleConfig().getString("auto-equip.conflict-policy", "EMPTY_ONLY"));
    }

    private boolean isAutoEquipIncludeOffhand() {
        return moduleConfig().getBoolean("auto-equip.include-offhand", false);
    }

    private static int countEmptyStorageSlots(@NotNull Player player) {
        int empty = 0;
        for (ItemStack slot : player.getInventory().getStorageContents()) {
            if (slot == null || slot.getType().isAir()) {
                empty++;
            }
        }
        return empty;
    }

    /**
     * 计算发放本批物品所需的背包普通槽位数（可直接穿戴到空闲装备槽的装备不占普通背包格）。
     */
    private static int requiredStorageSlotsForDelivery(
            @NotNull Player player,
            @NotNull List<ItemStack> items,
            boolean autoEquip,
            boolean includeOffhand
    ) {
        if (!autoEquip) {
            return items.size();
        }
        PlayerInventory inv = player.getInventory();
        Set<EquipmentSlot> claimedSlots = EnumSet.noneOf(EquipmentSlot.class);
        int required = 0;
        for (ItemStack item : items) {
            EquipmentSlot slot = resolveAutoEquipSlot(item, includeOffhand);
            if (slot != null && !claimedSlots.contains(slot) && isAir(getEquipmentInSlot(inv, slot))) {
                claimedSlots.add(slot);
            } else {
                required++;
            }
        }
        return required;
    }

    private boolean isSweetMailActive() {
        return moduleConfig().getBoolean("hooks.sweetmail.enabled", false) && sweetMailHook.isAvailable();
    }

    @NotNull
    private SweetMailSettings loadSweetMailSettings() {
        ConfigurationSection sec = moduleConfig().getConfigurationSection("hooks.sweetmail");
        if (sec == null) {
            return new SweetMailSettings(
                    false,
                    SweetMailSettings.DEFAULT_SENDER,
                    SweetMailSettings.DEFAULT_TITLE,
                    SweetMailSettings.DEFAULT_ICON,
                    SweetMailSettings.DEFAULT_EXPIRE_DAYS,
                    SweetMailSettings.DEFAULT_CONTENT
            );
        }
        boolean enabled = sec.getBoolean("enabled", false);
        String sender = nonBlankOrDefault(sec.getString("sender"), SweetMailSettings.DEFAULT_SENDER);
        String title = nonBlankOrDefault(sec.getString("title"), SweetMailSettings.DEFAULT_TITLE);
        String icon = nonBlankOrDefault(sec.getString("icon"), SweetMailSettings.DEFAULT_ICON);
        int expireDays = Math.max(0, sec.getInt("expire-days", SweetMailSettings.DEFAULT_EXPIRE_DAYS));
        List<String> content = sec.contains("content")
                ? sec.getStringList("content")
                : SweetMailSettings.DEFAULT_CONTENT;
        if (content.isEmpty()) {
            content = SweetMailSettings.DEFAULT_CONTENT;
        }
        return new SweetMailSettings(enabled, sender, title, icon, expireDays, List.copyOf(content));
    }

    private boolean sendOverflowViaSweetMail(
            @NotNull Player player,
            @NotNull KitDefinition kit,
            @NotNull List<ItemStack> overflowItems,
            @NotNull SweetMailSettings mailCfg
    ) {
        String kitPlain = PLAIN.serialize(formatKitDisplayName(kit)).trim();
        if (kitPlain.isEmpty()) {
            kitPlain = kit.name();
        }
        int stackCount = overflowItems.size();
        String title = applyMailVars(mailCfg.title(), kitPlain, stackCount, mailCfg.sender());
        List<String> pages = new ArrayList<>(mailCfg.content().size());
        for (String line : mailCfg.content()) {
            pages.add(applyMailVars(line, kitPlain, stackCount, mailCfg.sender()));
        }
        long expireAtMs = mailCfg.expireDays() > 0
                ? System.currentTimeMillis() + TimeUnit.DAYS.toMillis(mailCfg.expireDays())
                : 0L;
        return sweetMailHook.sendItems(
                player,
                mailCfg.sender(),
                title,
                mailCfg.icon(),
                pages,
                overflowItems,
                expireAtMs
        );
    }

    @NotNull
    private static String applyMailVars(@NotNull String template, @NotNull String kitName, int count, @NotNull String sender) {
        return template
                .replace("{kit}", kitName)
                .replace("{count}", Integer.toString(count))
                .replace("{sender}", sender);
    }

    @NotNull
    private static String nonBlankOrDefault(@Nullable String raw, @NotNull String fallback) {
        return (raw == null || raw.isBlank()) ? fallback : raw.trim();
    }

    /**
     * 在玩家实体线程发放物品：
     * <ol>
     *     <li>开启自动穿戴时优先将可穿戴装备穿入对应装备槽；</li>
     *     <li>其余物品放入玩家背包，无法容纳的溢出物品统一收集；</li>
     *     <li>若启用了 SweetMail 钩子且服务可用，将所有溢出物品打包为单封系统邮件寄送至邮箱；
     *         若未启用或寄送失败，则安全掉落至玩家脚下以防丢物。</li>
     * </ol>
     */
    @NotNull
    private DeliveryResult deliverItemsOnEntityThread(
            @NotNull Player player,
            @NotNull KitDefinition kit,
            @NotNull List<ItemStack> items,
            boolean autoEquip
    ) {
        boolean replaceExisting = autoEquip && isAutoEquipReplacePolicy();
        boolean includeOffhand = autoEquip && isAutoEquipIncludeOffhand();
        PlayerInventory inv = player.getInventory();
        Set<EquipmentSlot> equippedThisDelivery = EnumSet.noneOf(EquipmentSlot.class);
        List<ItemStack> overflowItems = new ArrayList<>();

        for (ItemStack template : items) {
            ItemStack toDeliver = template.clone();
            if (autoEquip) {
                EquipmentSlot slot = resolveAutoEquipSlot(toDeliver, includeOffhand);
                if (slot != null && !equippedThisDelivery.contains(slot)) {
                    ItemStack current = getEquipmentInSlot(inv, slot);
                    if (isAir(current)) {
                        setEquipmentInSlot(inv, slot, toDeliver);
                        equippedThisDelivery.add(slot);
                        continue;
                    }
                    if (replaceExisting) {
                        setEquipmentInSlot(inv, slot, toDeliver);
                        equippedThisDelivery.add(slot);
                        collectInventoryOverflow(inv, current, overflowItems);
                        continue;
                    }
                }
            }
            collectInventoryOverflow(inv, toDeliver, overflowItems);
        }

        if (overflowItems.isEmpty()) {
            return new DeliveryResult(0, 0);
        }

        SweetMailSettings mailCfg = loadSweetMailSettings();
        if (mailCfg.enabled() && sweetMailHook.isAvailable()) {
            if (sendOverflowViaSweetMail(player, kit, overflowItems, mailCfg)) {
                return new DeliveryResult(0, overflowItems.size());
            }
            plugin().getLogger().warning("[kit] SweetMail 寄送玩家 " + player.getName()
                    + " 的礼包 '" + kit.name() + "' 溢出物品失败，已自动回退为掉落至脚下以防丢物");
        }

        int dropped = dropItemsOnEntityThread(player, overflowItems);
        return new DeliveryResult(dropped, 0);
    }

    private static void collectInventoryOverflow(
            @NotNull PlayerInventory inv,
            @NotNull ItemStack item,
            @NotNull List<ItemStack> overflowOut
    ) {
        Map<Integer, ItemStack> overflow = inv.addItem(item);
        if (!overflow.isEmpty()) {
            for (ItemStack extra : overflow.values()) {
                if (!isAir(extra)) {
                    overflowOut.add(extra);
                }
            }
        }
    }

    private static int dropItemsOnEntityThread(@NotNull Player player, @NotNull List<ItemStack> overflowItems) {
        if (player.getWorld() == null) {
            return 0;
        }
        int dropped = 0;
        for (ItemStack extra : overflowItems) {
            if (!isAir(extra)) {
                player.getWorld().dropItemNaturally(player.getLocation(), extra);
                dropped++;
            }
        }
        return dropped;
    }

    /**
     * 解析物品对应的自动穿戴槽位：优先识别 MC 1.21.2+ / CraftEngine 原生 {@code equippable} 数据组件，
     * 其次识别原版盔甲、鞘翅与可选盾牌；仅限单件物品（{@code amount == 1}），避免堆叠方块误戴头上。
     */
    @Nullable
    static EquipmentSlot resolveAutoEquipSlot(@Nullable ItemStack item, boolean includeOffhand) {
        if (isAir(item) || item.getAmount() != 1) {
            return null;
        }
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            try {
                if (meta.hasEquippable()) {
                    EquipmentSlot componentSlot = meta.getEquippable().getSlot();
                    return filterAllowedEquipSlot(componentSlot, includeOffhand);
                }
            } catch (Throwable ignored) {
                // 兼容未实现 Paper EquippableComponent 的精简测试桩，回退原版材质识别
            }
        }
        Material type = item.getType();
        String name = type.name();
        if (name.endsWith("_HELMET")) {
            return EquipmentSlot.HEAD;
        }
        if (name.endsWith("_CHESTPLATE") || type == Material.ELYTRA) {
            return EquipmentSlot.CHEST;
        }
        if (name.endsWith("_LEGGINGS")) {
            return EquipmentSlot.LEGS;
        }
        if (name.endsWith("_BOOTS")) {
            return EquipmentSlot.FEET;
        }
        if (includeOffhand && type == Material.SHIELD) {
            return EquipmentSlot.OFF_HAND;
        }
        return null;
    }

    @Nullable
    private static EquipmentSlot filterAllowedEquipSlot(@Nullable EquipmentSlot slot, boolean includeOffhand) {
        if (slot == null) {
            return null;
        }
        return switch (slot) {
            case HEAD, CHEST, LEGS, FEET -> slot;
            case OFF_HAND -> includeOffhand ? EquipmentSlot.OFF_HAND : null;
            default -> null;
        };
    }

    @Nullable
    private static ItemStack getEquipmentInSlot(@NotNull PlayerInventory inv, @NotNull EquipmentSlot slot) {
        return switch (slot) {
            case HEAD -> inv.getHelmet();
            case CHEST -> inv.getChestplate();
            case LEGS -> inv.getLeggings();
            case FEET -> inv.getBoots();
            case OFF_HAND -> inv.getItemInOffHand();
            default -> null;
        };
    }

    private static void setEquipmentInSlot(
            @NotNull PlayerInventory inv,
            @NotNull EquipmentSlot slot,
            @NotNull ItemStack item
    ) {
        switch (slot) {
            case HEAD -> inv.setHelmet(item);
            case CHEST -> inv.setChestplate(item);
            case LEGS -> inv.setLeggings(item);
            case FEET -> inv.setBoots(item);
            case OFF_HAND -> inv.setItemInOffHand(item);
            default -> {
            }
        }
    }

    private static boolean isAir(@Nullable ItemStack item) {
        return item == null || item.getType().isAir() || item.getAmount() <= 0;
    }

    // ==================== 内部事件监听器 ====================

    private final class KitListener implements Listener {

        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        public void onPreviewClick(InventoryClickEvent event) {
            if (event.getView().getTopInventory().getHolder() instanceof KitGuiHolders.KitPreviewHolder) {
                event.setCancelled(true);
            }
        }

        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        public void onPreviewDrag(InventoryDragEvent event) {
            if (event.getView().getTopInventory().getHolder() instanceof KitGuiHolders.KitPreviewHolder) {
                event.setCancelled(true);
            }
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onEditorClose(InventoryCloseEvent event) {
            if (!(event.getInventory().getHolder() instanceof KitGuiHolders.KitEditorHolder holder)) {
                return;
            }
            KitDefinition existing = kitCache.get(holder.kitName());
            if (existing == null) {
                return;
            }
            ItemStack[] contents = event.getInventory().getContents();
            int nonEmptyCount = KitItemSerializer.extractNonEmptyItems(contents).size();
            String blob = KitItemSerializer.serializeToBase64(contents);
            KitDefinition updated = existing.withItemsBlob(blob, System.currentTimeMillis());
            kitCache.put(updated.name(), updated);

            repository.saveKitAsync(updated).whenComplete((v, err) -> {
                if (err != null) {
                    plugin().getLogger().log(Level.SEVERE, "保存编辑后的礼包失败: " + updated.name(), err);
                    if (event.getPlayer() instanceof Player p) {
                        sendCore(p, "common.internal-error");
                    }
                    return;
                }
                broadcastReload();
                if (event.getPlayer() instanceof Player p && p.isOnline()) {
                    ModuleContext ctx = getContext();
                    if (ctx != null) {
                        ctx.runTask(p, () -> {
                            if (p.isOnline()) {
                                send(p, "saved", formatKitDisplayName(updated), nonEmptyCount);
                            }
                        });
                    }
                }
            });
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onJoin(PlayerJoinEvent event) {
            Player player = event.getPlayer();
            refreshPlayerClaimCacheAsync(player.getUniqueId());
            grantFirstJoinKits(player);
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onQuit(PlayerQuitEvent event) {
            playerClaimCache.remove(event.getPlayer().getUniqueId());
        }
    }
}
