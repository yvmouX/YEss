package cn.yvmou.yess.module.workbench;

import cn.yvmou.ylib.command.args.Argument;
import cn.yvmou.ylib.command.context.CommandContext;
import cn.yvmou.ylib.command.tree.CommandNode;
import cn.yvmou.ylib.module.ModuleContext;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.ComponentFormatter;
import cn.yvmou.yess.core.EssModule;
import cn.yvmou.yess.core.ModuleIds;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.Inventory;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * 便携工作站与容器模块（{@code workbench}）。
 * <p>
 * 所有子功能均受 {@code modules/workbench.yml} 的 {@code features.*} 开关控制，
 * 停用的子功能不会注册命令或事件监听器，支持运行时热重载自动同步启停状态。
 * </p>
 */
public final class WorkbenchModule extends EssModule {

    public static final String PERM_CRAFT = "yess.command.craft";
    public static final String PERM_CRAFT_OTHERS = "yess.command.craft.others";
    public static final String PERM_EC = "yess.command.ec";
    public static final String PERM_EC_OTHERS = "yess.command.ec.others";
    public static final String PERM_ANVIL = "yess.workbench.anvil";
    public static final String PERM_SMITHING = "yess.workbench.smithing";
    public static final String PERM_GRINDSTONE = "yess.workbench.grindstone";
    public static final String PERM_LOOM = "yess.workbench.loom";
    public static final String PERM_STONECUTTER = "yess.workbench.stonecutter";
    public static final String PERM_CARTOGRAPHY = "yess.workbench.cartography";
    public static final String PERM_TRASH = "yess.workbench.trash";

    private final List<String> activeCommands = new ArrayList<>();
    private final List<Listener> activeListeners = new ArrayList<>();
    private final Set<UUID> readonlyEnderViewers = ConcurrentHashMap.newKeySet();

    @Nullable
    private volatile ShulkerBoxManager shulkerBoxManager;

    public WorkbenchModule(@NotNull YEssPlugin plugin) {
        super(plugin, ModuleIds.WORKBENCH, "便携工作站与容器", "便携工作台、末影箱、铁砧/锻造台/砂轮/织布机/切石机/制图台、垃圾桶与手持潜影盒直开");
    }

    @Override
    protected void onModuleEnable(@NotNull ModuleContext context) {
        registerEnabledFeatures(context);
    }

    @Override
    protected void onModuleReload() {
        ModuleContext context = requireContext();
        unregisterDynamicFeatures(context);
        registerEnabledFeatures(context);
    }

    @Override
    protected void onModuleDisable() {
        ShulkerBoxManager manager = this.shulkerBoxManager;
        if (manager != null) {
            // 严禁使用 ModuleContext#runTask：ModuleManager 会在 onModuleDisable 返回后立刻取消全部上下文任务
            manager.closeAllSessions(this::runEntityCleanup);
            this.shulkerBoxManager = null;
        }
        readonlyEnderViewers.clear();
        activeCommands.clear();
        activeListeners.clear();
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

    @Nullable
    public ShulkerBoxManager shulkerBoxManager() {
        return shulkerBoxManager;
    }

    private void registerEnabledFeatures(@NotNull ModuleContext context) {
        FileConfiguration cfg = moduleConfig();

        if (cfg.getBoolean("features.craft", true)) {
            registerCmd(context, buildCraftCommand());
        }
        if (cfg.getBoolean("features.enderchest", true)) {
            registerCmd(context, buildEnderChestCommand());
            registerSubListener(context, new EnderChestReadonlyListener());
        }
        if (cfg.getBoolean("features.anvil", true)) {
            registerCmd(context, buildSimpleStationCommand("anvil", PERM_ANVIL, WorkbenchOpener.StationType.ANVIL));
        }
        if (cfg.getBoolean("features.smithing", true)) {
            registerCmd(context, buildSimpleStationCommand("smithing", PERM_SMITHING, WorkbenchOpener.StationType.SMITHING, "smithingtable"));
        }
        if (cfg.getBoolean("features.grindstone", true)) {
            registerCmd(context, buildSimpleStationCommand("grindstone", PERM_GRINDSTONE, WorkbenchOpener.StationType.GRINDSTONE));
        }
        if (cfg.getBoolean("features.loom", true)) {
            registerCmd(context, buildSimpleStationCommand("loom", PERM_LOOM, WorkbenchOpener.StationType.LOOM));
        }
        if (cfg.getBoolean("features.stonecutter", true)) {
            registerCmd(context, buildSimpleStationCommand("stonecutter", PERM_STONECUTTER, WorkbenchOpener.StationType.STONECUTTER));
        }
        if (cfg.getBoolean("features.cartography", true)) {
            registerCmd(context, buildSimpleStationCommand("cartography", PERM_CARTOGRAPHY, WorkbenchOpener.StationType.CARTOGRAPHY, "cartographytable"));
        }
        if (cfg.getBoolean("features.trash", true)) {
            registerCmd(context, buildTrashCommand());
            registerSubListener(context, new TrashCloseListener());
        }
        if (cfg.getBoolean("features.shulker-open", true)) {
            ShulkerBoxManager manager = new ShulkerBoxManager(
                    plugin(),
                    this::loadShulkerSettings,
                    (player, key) -> send(player, key),
                    this::hasPermission
            );
            this.shulkerBoxManager = manager;
            registerSubListener(context, manager);
        }
    }

    private void unregisterDynamicFeatures(@NotNull ModuleContext context) {
        ShulkerBoxManager manager = this.shulkerBoxManager;
        if (manager != null) {
            manager.closeAllSessions(context::runTask);
            this.shulkerBoxManager = null;
        }
        for (String cmd : activeCommands) {
            context.unregisterCommand(cmd);
        }
        activeCommands.clear();
        for (Listener listener : activeListeners) {
            context.unregisterListener(listener);
        }
        activeListeners.clear();
        readonlyEnderViewers.clear();
    }

    private void registerCmd(@NotNull ModuleContext context, @NotNull CommandNode node) {
        context.registerCommand(node);
        activeCommands.add(node.getLiteral());
    }

    private void registerSubListener(@NotNull ModuleContext context, @NotNull Listener listener) {
        context.registerListener(listener);
        activeListeners.add(listener);
    }

    // ==================== 命令构造 ====================

    private CommandNode buildCraftCommand() {
        return CommandNode.literal("craft")
                .aliases("wb", "workbench")
                .description("打开便携工作台")
                .permission(PERM_CRAFT)
                .executes(this::handleCraftSelf)
                .then(CommandNode.argument(localOnlinePlayerArg("player"))
                        .permission(PERM_CRAFT_OTHERS)
                        .executes(this::handleCraftOther));
    }

    private CommandNode buildEnderChestCommand() {
        return CommandNode.literal("ec")
                .aliases("enderchest", "echest")
                .description("打开便携末影箱")
                .permission(PERM_EC)
                .executes(this::handleEnderChestSelf)
                .then(CommandNode.argument(localOnlinePlayerArg("player"))
                        .permission(PERM_EC_OTHERS)
                        .executes(this::handleEnderChestOther));
    }

    private CommandNode buildSimpleStationCommand(
            @NotNull String name,
            @NotNull String permission,
            @NotNull WorkbenchOpener.StationType type,
            @NotNull String... aliases
    ) {
        CommandNode node = CommandNode.literal(name)
                .description("打开便携" + type.displayName())
                .permission(permission)
                .executes((sender, ctx) -> openStationForSelf(sender, type));
        if (aliases.length > 0) {
            node.aliases(aliases);
        }
        return node;
    }

    private CommandNode buildTrashCommand() {
        return CommandNode.literal("trash")
                .aliases("trashbin", "disposal")
                .description("打开便携垃圾桶")
                .permission(PERM_TRASH)
                .executes(this::handleTrash);
    }

    // ==================== 命令处理 ====================

    private void handleCraftSelf(CommandSender sender, CommandContext ctx) {
        openStationForSelf(sender, WorkbenchOpener.StationType.CRAFTING);
    }

    private void handleCraftOther(CommandSender sender, CommandContext ctx) {
        if (!requirePermission(sender, PERM_CRAFT_OTHERS)) {
            return;
        }
        String targetName = ctx.getRequired("player");
        Player target = Bukkit.getPlayerExact(targetName);
        if (target == null) {
            sendCore(sender, "common.player-offline", targetName);
            return;
        }
        ModuleContext mctx = requireContext();
        mctx.runTask(target, () -> {
            if (!target.isOnline()) {
                return;
            }
            boolean ok = WorkbenchOpener.open(target, WorkbenchOpener.StationType.CRAFTING);
            if (!ok) {
                send(sender, "workbench-unsupported", WorkbenchOpener.StationType.CRAFTING.displayName());
                return;
            }
            if (sender.equals(target)) {
                send(target, "opened-self", WorkbenchOpener.StationType.CRAFTING.displayName());
            } else {
                send(sender, "opened-for-other", target.getName(), WorkbenchOpener.StationType.CRAFTING.displayName());
                send(target, "opened-by-other", sender.getName(), WorkbenchOpener.StationType.CRAFTING.displayName());
            }
        });
    }

    private void openStationForSelf(CommandSender sender, WorkbenchOpener.StationType type) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        requireContext().runTask(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            if (!WorkbenchOpener.open(player, type)) {
                send(player, "workbench-unsupported", type.displayName());
            } else {
                send(player, "opened-self", type.displayName());
            }
        });
    }

    private void handleEnderChestSelf(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        requireContext().runTask(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            readonlyEnderViewers.remove(player.getUniqueId());
            player.openInventory(player.getEnderChest());
            send(player, "opened-self", "末影箱");
        });
    }

    private void handleEnderChestOther(CommandSender sender, CommandContext ctx) {
        if (!requirePermission(sender, PERM_EC_OTHERS)) {
            return;
        }
        String targetName = ctx.getRequired("player");
        Player target = Bukkit.getPlayerExact(targetName);
        if (target == null) {
            sendCore(sender, "common.player-offline", targetName);
            return;
        }

        String mode = moduleConfig().getString("enderchest.others-mode", "VIEW_TARGET")
                .trim().toUpperCase(Locale.ROOT);
        boolean openForTarget = "OPEN_FOR_TARGET".equals(mode) || !(sender instanceof Player);

        ModuleContext mctx = requireContext();
        if (openForTarget) {
            mctx.runTask(target, () -> {
                if (!target.isOnline()) {
                    return;
                }
                readonlyEnderViewers.remove(target.getUniqueId());
                target.openInventory(target.getEnderChest());
                if (!sender.equals(target)) {
                    send(sender, "opened-for-other", target.getName(), "末影箱");
                    send(target, "opened-by-other", sender.getName(), "末影箱");
                } else {
                    send(target, "opened-self", "末影箱");
                }
            });
            return;
        }

        Player viewer = (Player) sender;
        if (viewer.getUniqueId().equals(target.getUniqueId())) {
            handleEnderChestSelf(sender, ctx);
            return;
        }

        boolean allowEdit = moduleConfig().getBoolean("enderchest.allow-edit-others", true);
        Inventory targetEnder = target.getEnderChest();
        mctx.runTask(viewer, () -> {
            if (!viewer.isOnline() || !target.isOnline()) {
                return;
            }
            if (allowEdit) {
                readonlyEnderViewers.remove(viewer.getUniqueId());
            } else {
                readonlyEnderViewers.add(viewer.getUniqueId());
            }
            viewer.openInventory(targetEnder);
            send(viewer, "opened-other-enderchest", target.getName());
        });
    }

    private void handleTrash(CommandSender sender, CommandContext ctx) {
        Player player = requirePlayer(sender);
        if (player == null) {
            return;
        }
        int rows = Math.max(1, Math.min(6, moduleConfig().getInt("trash.rows", 4)));
        Component title = ComponentFormatter.format(
                moduleConfig().getString("trash.title", "<dark_red><bold>垃圾桶</bold></dark_red>")
        );
        requireContext().runTask(player, () -> {
            if (!player.isOnline()) {
                return;
            }
            TrashHolder holder = new TrashHolder(player.getUniqueId());
            Inventory inv = Bukkit.createInventory(holder, rows * 9, title);
            holder.bindInventory(inv);
            player.openInventory(inv);
        });
    }

    private ShulkerBoxManager.ShulkerSettings loadShulkerSettings() {
        FileConfiguration cfg = moduleConfig();
        return new ShulkerBoxManager.ShulkerSettings(
                cfg.getBoolean("shulker.require-sneak", false),
                cfg.getBoolean("shulker.allow-air-click", true),
                cfg.getBoolean("shulker.allow-block-click-while-sneaking", true),
                cfg.getBoolean("shulker.prevent-nested-shulker", true),
                cfg.getString("shulker.default-title", "<dark_purple>便携潜影盒"),
                cfg.getString("shulker.open-sound", "block.shulker_box.open"),
                cfg.getString("shulker.close-sound", "block.shulker_box.close")
        );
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

    // ==================== 内部监听器 ====================

    private final class TrashCloseListener implements Listener {
        @EventHandler(priority = EventPriority.MONITOR)
        public void onInventoryClose(InventoryCloseEvent event) {
            if (event.getInventory().getHolder() instanceof TrashHolder) {
                event.getInventory().clear();
                if (event.getPlayer() instanceof Player player) {
                    send(player, "trash-cleared");
                }
            }
        }
    }

    private final class EnderChestReadonlyListener implements Listener {
        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        public void onClick(InventoryClickEvent event) {
            if (!(event.getWhoClicked() instanceof Player player)) {
                return;
            }
            if (!readonlyEnderViewers.contains(player.getUniqueId())) {
                return;
            }
            if (event.getView().getTopInventory().getType() == InventoryType.ENDER_CHEST) {
                event.setCancelled(true);
                send(player, "enderchest-readonly");
            }
        }

        @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
        public void onDrag(InventoryDragEvent event) {
            if (!(event.getWhoClicked() instanceof Player player)) {
                return;
            }
            if (!readonlyEnderViewers.contains(player.getUniqueId())) {
                return;
            }
            if (event.getView().getTopInventory().getType() == InventoryType.ENDER_CHEST) {
                event.setCancelled(true);
                send(player, "enderchest-readonly");
            }
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onClose(InventoryCloseEvent event) {
            readonlyEnderViewers.remove(event.getPlayer().getUniqueId());
        }

        @EventHandler(priority = EventPriority.MONITOR)
        public void onQuit(PlayerQuitEvent event) {
            readonlyEnderViewers.remove(event.getPlayer().getUniqueId());
        }
    }
}
