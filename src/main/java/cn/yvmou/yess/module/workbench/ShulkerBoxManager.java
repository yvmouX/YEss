package cn.yvmou.yess.module.workbench;

import cn.yvmou.yess.core.ComponentFormatter;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Registry;
import org.bukkit.Sound;
import org.bukkit.Tag;
import org.bukkit.block.BlockState;
import org.bukkit.block.ShulkerBox;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryCloseEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.inventory.InventoryType;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.BlockStateMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

/**
 * 手持潜影盒右键直开与防刷物品会话管理器。
 * <p>
 * 防刷核心设计：
 * <ol>
 *     <li>打开时拒绝堆叠数量不为 1 的异常潜影盒，并拒绝重复并发打开。</li>
 *     <li>为打开中的潜影盒临时写入唯一 {@code sessionId} PDC 令牌，同时锁定原快捷栏槽位。</li>
 *     <li>会话期间全面拦截针对锁定槽位的点击、热键交换（1~9）、副手交换（F 键）、拖放、丢弃（Q 键）、切换手持槽位，以及潜影盒嵌套。</li>
 *     <li>关闭、掉线、死亡或模块停用时通过 {@link Map#remove(Object)} 保证写回操作严格原子且仅执行一次：
 *         校验原槽位仍为同一 {@code sessionId} 的单个潜影盒，将 GUI 内容克隆写回 {@link BlockStateMeta} 并清除临时令牌。</li>
 * </ol>
 * </p>
 */
public final class ShulkerBoxManager implements Listener {

    public static final String PERM_SHULKER = "yess.workbench.shulker";

    public record ShulkerSettings(
            boolean requireSneak,
            boolean allowAirClick,
            boolean allowBlockClickWhileSneaking,
            boolean preventNestedShulker,
            @NotNull String defaultTitle,
            @Nullable String openSound,
            @Nullable String closeSound
    ) {
    }

    public static final class ShulkerHolder implements InventoryHolder {
        private final UUID playerUuid;
        private final UUID sessionId;
        private final int lockedSlot;
        private Inventory inventory;

        ShulkerHolder(@NotNull UUID playerUuid, @NotNull UUID sessionId, int lockedSlot) {
            this.playerUuid = playerUuid;
            this.sessionId = sessionId;
            this.lockedSlot = lockedSlot;
        }

        @NotNull
        public UUID playerUuid() {
            return playerUuid;
        }

        @NotNull
        public UUID sessionId() {
            return sessionId;
        }

        public int lockedSlot() {
            return lockedSlot;
        }

        void bindInventory(@NotNull Inventory inventory) {
            this.inventory = inventory;
        }

        @Override
        @NotNull
        public Inventory getInventory() {
            return inventory;
        }
    }

    private record ShulkerSession(
            @NotNull UUID playerUuid,
            @NotNull UUID sessionId,
            int lockedSlot,
            @NotNull Inventory inventory
    ) {
    }

    private final NamespacedKey sessionKey;
    private final Supplier<ShulkerSettings> settingsSupplier;
    private final BiConsumer<Player, String> messageSender;
    private final java.util.function.BiPredicate<Player, String> permissionChecker;
    private final Map<UUID, ShulkerSession> activeSessions = new ConcurrentHashMap<>();

    public ShulkerBoxManager(
            @NotNull Plugin plugin,
            @NotNull Supplier<ShulkerSettings> settingsSupplier,
            @NotNull BiConsumer<Player, String> messageSender,
            @NotNull java.util.function.BiPredicate<Player, String> permissionChecker
    ) {
        this.sessionKey = new NamespacedKey(Objects.requireNonNull(plugin), "shulker_session");
        this.settingsSupplier = Objects.requireNonNull(settingsSupplier);
        this.messageSender = Objects.requireNonNull(messageSender);
        this.permissionChecker = Objects.requireNonNull(permissionChecker);
    }

    public boolean hasActiveSession(@NotNull UUID playerUuid) {
        return activeSessions.containsKey(playerUuid);
    }

    public int activeSessionCount() {
        return activeSessions.size();
    }

    /**
     * 判断材质是否为任意颜色潜影盒。
     */
    public static boolean isShulkerBox(@Nullable Material material) {
        if (material == null || material.isAir()) {
            return false;
        }
        try {
            if (Tag.SHULKER_BOXES.isTagged(material)) {
                return true;
            }
        } catch (Throwable ignored) {
        }
        return material.name().endsWith("SHULKER_BOX");
    }

    public static boolean isShulkerBox(@Nullable ItemStack item) {
        return item != null && isShulkerBox(item.getType());
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPlayerInteract(PlayerInteractEvent event) {
        if (event.getHand() != EquipmentSlot.HAND) {
            return;
        }
        Action action = event.getAction();
        boolean isAirClick = action == Action.RIGHT_CLICK_AIR;
        boolean isBlockClick = action == Action.RIGHT_CLICK_BLOCK;
        if (!isAirClick && !isBlockClick) {
            return;
        }

        Player player = event.getPlayer();
        ItemStack handItem = player.getInventory().getItemInMainHand();
        if (!isShulkerBox(handItem)) {
            return;
        }

        ShulkerSettings cfg = settingsSupplier.get();
        boolean sneaking = player.isSneaking();
        if (isAirClick) {
            if (!cfg.allowAirClick()) {
                return;
            }
            if (cfg.requireSneak() && !sneaking) {
                return;
            }
        } else {
            // 对方块右键仅在允许潜行直开且玩家潜行时拦截，否则保持原版放置行为
            if (!cfg.allowBlockClickWhileSneaking() || !sneaking) {
                return;
            }
        }

        if (!permissionChecker.test(player, PERM_SHULKER)) {
            return;
        }

        event.setCancelled(true);
        openShulkerFromMainHand(player);
    }

    /**
     * 尝试以防刷锁槽模式打开玩家主手潜影盒。
     */
    public boolean openShulkerFromMainHand(@NotNull Player player) {
        UUID playerUuid = player.getUniqueId();
        if (activeSessions.containsKey(playerUuid)) {
            messageSender.accept(player, "shulker-already-open");
            return false;
        }

        int heldSlot = player.getInventory().getHeldItemSlot();
        ItemStack handItem = player.getInventory().getItem(heldSlot);
        if (!isShulkerBox(handItem)) {
            return false;
        }
        if (handItem.getAmount() != 1) {
            messageSender.accept(player, "shulker-invalid-stack");
            return false;
        }
        ItemMeta rawMeta = handItem.getItemMeta();
        if (!(rawMeta instanceof BlockStateMeta blockStateMeta)) {
            return false;
        }
        BlockState state = blockStateMeta.getBlockState();
        if (!(state instanceof ShulkerBox shulkerBox)) {
            return false;
        }

        UUID sessionId = UUID.randomUUID();
        // 写入临时会话令牌，防止任何旁路调包
        blockStateMeta.getPersistentDataContainer().set(sessionKey, PersistentDataType.STRING, sessionId.toString());
        handItem.setItemMeta(blockStateMeta);
        player.getInventory().setItem(heldSlot, handItem);

        ShulkerSettings cfg = settingsSupplier.get();
        Component title = blockStateMeta.hasDisplayName() && blockStateMeta.displayName() != null
                ? blockStateMeta.displayName()
                : ComponentFormatter.format(cfg.defaultTitle());

        ShulkerHolder holder = new ShulkerHolder(playerUuid, sessionId, heldSlot);
        Inventory gui = createShulkerInventory(holder, title);
        holder.bindInventory(gui);

        ItemStack[] contents = shulkerBox.getInventory().getContents();
        ItemStack[] cloned = new ItemStack[Math.min(contents.length, gui.getSize())];
        for (int i = 0; i < cloned.length; i++) {
            cloned[i] = contents[i] == null ? null : contents[i].clone();
        }
        gui.setContents(cloned);

        ShulkerSession session = new ShulkerSession(playerUuid, sessionId, heldSlot, gui);
        if (activeSessions.putIfAbsent(playerUuid, session) != null) {
            // 并发保护：撤销临时令牌
            stripSessionToken(player, heldSlot, sessionId);
            messageSender.accept(player, "shulker-already-open");
            return false;
        }

        player.openInventory(gui);
        playSoundSafely(player, cfg.openSound());
        return true;
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        ShulkerSession session = activeSessions.get(player.getUniqueId());
        if (session == null) {
            return;
        }

        // 禁止用数字热键交换被锁定的潜影盒槽位
        if (event.getClick() == ClickType.NUMBER_KEY && event.getHotbarButton() == session.lockedSlot()) {
            event.setCancelled(true);
            messageSender.accept(player, "shulker-locked-slot");
            return;
        }

        // 禁止 F 键副手交换（可能调换主手锁定潜影盒）
        if (event.getClick() == ClickType.SWAP_OFFHAND) {
            event.setCancelled(true);
            messageSender.accept(player, "shulker-locked-slot");
            return;
        }

        // 禁止点击玩家背包中的锁定潜影盒槽位
        if (event.getClickedInventory() != null
                && event.getClickedInventory().equals(player.getInventory())
                && event.getSlot() == session.lockedSlot()) {
            event.setCancelled(true);
            messageSender.accept(player, "shulker-locked-slot");
            return;
        }

        // 禁止潜影盒嵌套
        if (settingsSupplier.get().preventNestedShulker()) {
            boolean clickingTop = event.getClickedInventory() != null
                    && event.getClickedInventory().getHolder() instanceof ShulkerHolder;
            if (clickingTop && isShulkerBox(event.getCursor())) {
                event.setCancelled(true);
                messageSender.accept(player, "shulker-nested-denied");
                return;
            }
            if (!clickingTop && event.isShiftClick() && isShulkerBox(event.getCurrentItem())) {
                event.setCancelled(true);
                messageSender.accept(player, "shulker-nested-denied");
                return;
            }
            if (clickingTop && event.getClick() == ClickType.NUMBER_KEY) {
                int hotbar = event.getHotbarButton();
                if (hotbar >= 0 && hotbar < 9 && isShulkerBox(player.getInventory().getItem(hotbar))) {
                    event.setCancelled(true);
                    messageSender.accept(player, "shulker-nested-denied");
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onInventoryDrag(InventoryDragEvent event) {
        if (!(event.getWhoClicked() instanceof Player player)) {
            return;
        }
        ShulkerSession session = activeSessions.get(player.getUniqueId());
        if (session == null) {
            return;
        }

        int topSize = event.getView().getTopInventory().getSize();
        boolean preventNested = settingsSupplier.get().preventNestedShulker();
        boolean cursorIsShulker = isShulkerBox(event.getOldCursor());

        for (int rawSlot : event.getRawSlots()) {
            if (rawSlot < topSize) {
                if (preventNested && cursorIsShulker) {
                    event.setCancelled(true);
                    messageSender.accept(player, "shulker-nested-denied");
                    return;
                }
            } else {
                int playerSlot = event.getView().convertSlot(rawSlot);
                if (playerSlot == session.lockedSlot()) {
                    event.setCancelled(true);
                    messageSender.accept(player, "shulker-locked-slot");
                    return;
                }
            }
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onPlayerDropItem(PlayerDropItemEvent event) {
        if (activeSessions.containsKey(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
            messageSender.accept(event.getPlayer(), "shulker-locked-slot");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onSwapHandItems(PlayerSwapHandItemsEvent event) {
        if (activeSessions.containsKey(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
            messageSender.accept(event.getPlayer(), "shulker-locked-slot");
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onItemHeldChange(PlayerItemHeldEvent event) {
        if (activeSessions.containsKey(event.getPlayer().getUniqueId())) {
            event.setCancelled(true);
            messageSender.accept(event.getPlayer(), "shulker-locked-slot");
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onInventoryClose(InventoryCloseEvent event) {
        if (!(event.getPlayer() instanceof Player player)) {
            return;
        }
        if (event.getInventory().getHolder() instanceof ShulkerHolder) {
            flushAndCloseSession(player, false);
        }
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlayerQuit(PlayerQuitEvent event) {
        flushAndCloseSession(event.getPlayer(), false);
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onPlayerDeath(PlayerDeathEvent event) {
        flushAndCloseSession(event.getEntity(), true);
    }

    /**
     * 原子提交并结束指定玩家的潜影盒会话（幂等，防止重复写回）。
     */
    public boolean flushAndCloseSession(@NotNull Player player, boolean forceCloseView) {
        ShulkerSession session = activeSessions.remove(player.getUniqueId());
        if (session == null) {
            return false;
        }
        boolean synced = writeBackAtomically(player, session);
        if (forceCloseView && player.getOpenInventory().getTopInventory().getHolder() instanceof ShulkerHolder) {
            player.closeInventory();
        }
        if (synced) {
            playSoundSafely(player, settingsSupplier.get().closeSound());
        } else {
            messageSender.accept(player, "shulker-sync-aborted");
        }
        return synced;
    }

    /**
     * 模块停用时安全回写并关闭全部打开中的潜影盒会话。
     */
    public void closeAllSessions(@NotNull BiConsumer<Player, Runnable> entityDispatcher) {
        for (UUID uuid : new ArrayList<>(activeSessions.keySet())) {
            Player player = Bukkit.getPlayer(uuid);
            if (player != null && player.isOnline()) {
                entityDispatcher.accept(player, () -> flushAndCloseSession(player, true));
            } else {
                activeSessions.remove(uuid);
            }
        }
    }

    private boolean writeBackAtomically(@NotNull Player player, @NotNull ShulkerSession session) {
        ItemStack slotItem = player.getInventory().getItem(session.lockedSlot());
        if (!isShulkerBox(slotItem) || slotItem.getAmount() != 1) {
            return false;
        }
        ItemMeta rawMeta = slotItem.getItemMeta();
        if (!(rawMeta instanceof BlockStateMeta blockStateMeta)) {
            return false;
        }
        PersistentDataContainer pdc = blockStateMeta.getPersistentDataContainer();
        String storedToken = pdc.get(sessionKey, PersistentDataType.STRING);
        if (!session.sessionId().toString().equals(storedToken)) {
            return false;
        }
        BlockState state = blockStateMeta.getBlockState();
        if (!(state instanceof ShulkerBox shulkerBox)) {
            return false;
        }

        ItemStack[] guiContents = session.inventory().getContents();
        ItemStack[] toSave = new ItemStack[shulkerBox.getInventory().getSize()];
        int len = Math.min(guiContents.length, toSave.length);
        for (int i = 0; i < len; i++) {
            ItemStack item = guiContents[i];
            if (item == null || item.getType().isAir()) {
                toSave[i] = null;
            } else if (settingsSupplier.get().preventNestedShulker() && isShulkerBox(item)) {
                // 终极兜底：绝不把潜影盒写入潜影盒
                toSave[i] = null;
            } else {
                toSave[i] = item.clone();
            }
        }

        shulkerBox.getInventory().setContents(toSave);
        blockStateMeta.setBlockState(shulkerBox);
        pdc.remove(sessionKey);
        slotItem.setItemMeta(blockStateMeta);
        player.getInventory().setItem(session.lockedSlot(), slotItem);
        return true;
    }

    private void stripSessionToken(@NotNull Player player, int slot, @NotNull UUID sessionId) {
        ItemStack item = player.getInventory().getItem(slot);
        if (item == null || !item.hasItemMeta()) {
            return;
        }
        ItemMeta meta = item.getItemMeta();
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        if (sessionId.toString().equals(pdc.get(sessionKey, PersistentDataType.STRING))) {
            pdc.remove(sessionKey);
            item.setItemMeta(meta);
            player.getInventory().setItem(slot, item);
        }
    }

    private static Inventory createShulkerInventory(@NotNull ShulkerHolder holder, @NotNull Component title) {
        try {
            return Bukkit.createInventory(holder, InventoryType.SHULKER_BOX, title);
        } catch (Throwable ignored) {
            return Bukkit.createInventory(holder, 27, title);
        }
    }

    /**
     * 将配置中的音效名称解析为 Bukkit {@link Sound}（优先匹配点分资源键如 {@code block.shulker_box.open}，
     * 并兼容旧式大写下划线枚举名如 {@code BLOCK_SHULKER_BOX_OPEN}）。
     */
    @Nullable
    public static Sound resolveBukkitSound(@Nullable String soundName) {
        if (soundName == null || soundName.isBlank()) {
            return null;
        }
        String trimmed = soundName.trim().toLowerCase(Locale.ROOT);
        NamespacedKey directKey = NamespacedKey.fromString(trimmed);
        if (directKey != null) {
            Sound exact = Registry.SOUNDS.get(directKey);
            if (exact != null) {
                return exact;
            }
        }
        // 兼容旧配置中的枚举风格名称（如 BLOCK_SHULKER_BOX_OPEN -> block.shulker_box.open）
        String withoutNs = trimmed.startsWith("minecraft:") ? trimmed.substring("minecraft:".length()) : trimmed;
        if (withoutNs.indexOf('.') < 0 && withoutNs.indexOf('_') >= 0) {
            for (Sound candidate : Registry.SOUNDS) {
                Key key = keyOfSound(candidate);
                if (key != null && key.value().replace('.', '_').equals(withoutNs)) {
                    return candidate;
                }
            }
        }
        return null;
    }

    /**
     * 将配置中的音效名称规范解析为 Adventure {@link Key}（支持原版点分键、自定义命名空间键与旧枚举名回退）。
     */
    @Nullable
    public static Key resolveSoundKey(@Nullable String soundName) {
        if (soundName == null || soundName.isBlank()) {
            return null;
        }
        Sound bukkitSound = resolveBukkitSound(soundName);
        if (bukkitSound != null) {
            return keyOfSound(bukkitSound);
        }
        String trimmed = soundName.trim().toLowerCase(Locale.ROOT);
        NamespacedKey parsed = NamespacedKey.fromString(trimmed);
        if (parsed != null) {
            return Key.key(parsed.getNamespace(), parsed.getKey());
        }
        return null;
    }

    @Nullable
    @SuppressWarnings("removal")
    private static Key keyOfSound(@NotNull Sound sound) {
        try {
            NamespacedKey nsKey = Registry.SOUNDS.getKey(sound);
            if (nsKey != null) {
                return Key.key(nsKey.getNamespace(), nsKey.getKey());
            }
        } catch (RuntimeException ignored) {
            // MockBukkit 未实现 Registry#getKey（抛出 TestAbortedException 子类），回退至 Sound#key()
        }
        return sound.key();
    }

    private static void playSoundSafely(@NotNull Player player, @Nullable String soundName) {
        if (soundName == null || soundName.isBlank()) {
            return;
        }
        try {
            Sound bukkitSound = resolveBukkitSound(soundName);
            if (bukkitSound != null) {
                player.playSound(player.getLocation(), bukkitSound, 0.8f, 1.0f);
                return;
            }
            Key key = resolveSoundKey(soundName);
            if (key != null) {
                player.playSound(net.kyori.adventure.sound.Sound.sound(
                        key,
                        net.kyori.adventure.sound.Sound.Source.BLOCK,
                        0.8f,
                        1.0f
                ));
            }
        } catch (Throwable ignored) {
        }
    }
}
