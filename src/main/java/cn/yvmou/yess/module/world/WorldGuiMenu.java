package cn.yvmou.yess.module.world;

import cn.yvmou.yess.core.ComponentFormatter;
import cn.yvmou.yess.core.ServerLocation;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 全网世界选择箱子 GUI 构建与打开器（每会话独立 {@link WorldGuiHolder}，支持自动分页）。
 */
public final class WorldGuiMenu {

    private WorldGuiMenu() {
    }

    @NotNull
    public static WorldGuiHolder open(
            @NotNull Player player,
            @NotNull List<WorldCatalogEntry> entries,
            @NotNull Map<String, WorldRepository.WorldLastLocationRecord> lastLocations,
            @NotNull WorldConfig config,
            int requestedPage
    ) {
        WorldConfig.GuiSettings guiCfg = config.gui();
        int rows = Math.max(1, Math.min(6, guiCfg.rows()));
        int size = rows * 9;
        boolean hasNavBar = rows >= 2;
        int contentSlots = hasNavBar ? (rows - 1) * 9 : size;
        int totalPages = Math.max(1, (entries.size() + contentSlots - 1) / contentSlots);
        int page = Math.max(0, Math.min(requestedPage, totalPages - 1));

        int start = page * contentSlots;
        int end = Math.min(entries.size(), start + contentSlots);

        Map<Integer, WorldCatalogEntry> slotEntries = new LinkedHashMap<>();
        for (int i = start; i < end; i++) {
            slotEntries.put(i - start, entries.get(i));
        }

        int prevSlot = hasNavBar && page > 0 ? size - 9 : -1;
        int closeSlot = hasNavBar ? size - 5 : -1;
        int nextSlot = hasNavBar && page < totalPages - 1 ? size - 1 : -1;

        WorldGuiHolder holder = new WorldGuiHolder(
                player.getUniqueId(),
                page,
                totalPages,
                slotEntries,
                prevSlot,
                nextSlot,
                closeSlot
        );
        Component title = ComponentFormatter.format(guiCfg.title(), page + 1, totalPages);
        Inventory inv = Bukkit.createInventory(holder, size, title);
        holder.bindInventory(inv);

        // 填充当前页世界图标
        for (Map.Entry<Integer, WorldCatalogEntry> e : slotEntries.entrySet()) {
            WorldCatalogEntry entry = e.getValue();
            WorldRepository.WorldLastLocationRecord lastPos = lastLocations.get(
                    WorldCatalog.compositeKey(entry.server(), entry.world())
            );
            inv.setItem(e.getKey(), buildWorldItem(entry, lastPos));
        }

        // 填充底部导航栏
        if (hasNavBar) {
            ItemStack filler = buildNavButton(guiCfg.fillerMaterial(), Material.GRAY_STAINED_GLASS_PANE, " ", List.of());
            if (filler != null) {
                for (int slot = size - 9; slot < size; slot++) {
                    inv.setItem(slot, filler.clone());
                }
            }
            if (prevSlot >= 0) {
                ItemStack prev = buildNavButton(
                        guiCfg.prevPageMaterial(),
                        Material.ARROW,
                        "<!i><yellow>« 上一页 <gray>(" + page + "/" + totalPages + ")",
                        List.of("<!i><gray>点击切换至上一页世界列表")
                );
                if (prev != null) {
                    inv.setItem(prevSlot, prev);
                }
            }
            if (closeSlot >= 0) {
                ItemStack close = buildNavButton(
                        guiCfg.closeMaterial(),
                        Material.BARRIER,
                        "<!i><red>关闭菜单",
                        List.of("<!i><gray>点击关闭世界导航界面")
                );
                if (close != null) {
                    inv.setItem(closeSlot, close);
                }
            }
            if (nextSlot >= 0) {
                ItemStack next = buildNavButton(
                        guiCfg.nextPageMaterial(),
                        Material.ARROW,
                        "<!i><yellow>下一页 » <gray>(" + (page + 2) + "/" + totalPages + ")",
                        List.of("<!i><gray>点击切换至下一页世界列表")
                );
                if (next != null) {
                    inv.setItem(nextSlot, next);
                }
            }
        }

        player.openInventory(inv);
        return holder;
    }

    @NotNull
    private static ItemStack buildWorldItem(
            @NotNull WorldCatalogEntry entry,
            @Nullable WorldRepository.WorldLastLocationRecord lastPos
    ) {
        Material mat = WorldConfig.resolveIconMaterial(entry.iconName(), entry.environment());
        ItemStack stack = new ItemStack(mat);
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return stack;
        }

        String rawName = entry.displayName();
        String styledName = (rawName.indexOf('<') >= 0 || rawName.indexOf('&') >= 0 || rawName.indexOf('§') >= 0)
                ? "<!i>" + rawName
                : "<!i><aqua><bold>" + rawName + "</bold></aqua>";
        meta.displayName(ComponentFormatter.format(styledName));

        List<Component> lore = new ArrayList<>();
        if (!entry.description().isBlank()) {
            lore.add(ComponentFormatter.format("<!i><gray>" + entry.description()));
        }
        String scopeBadge = entry.local() ? "<green>[本服]</green>" : "<light_purple>[跨服]</light_purple>";
        lore.add(ComponentFormatter.format(
                "<!i><dark_gray>节点：<white>{0}</white> <dark_gray>| <dark_gray>世界：<white>{1}</white> " + scopeBadge,
                entry.server(),
                entry.world()
        ));
        if (entry.alias() != null && !entry.alias().isBlank()) {
            lore.add(ComponentFormatter.format("<!i><dark_gray>别名：<aqua>{0}</aqua>", entry.alias()));
        }
        lore.add(ComponentFormatter.format("<!i><dark_gray>在线人数：<green>{0}</green>", entry.playerCount()));

        if (lastPos != null) {
            ServerLocation loc = lastPos.location();
            String coords = String.format(Locale.ROOT, "%.1f, %.1f, %.1f", loc.x(), loc.y(), loc.z());
            lore.add(ComponentFormatter.format("<!i><green>✔ 上次位置：<gray>({0})", coords));
        } else {
            lore.add(ComponentFormatter.format("<!i><gray>• 暂无上次位置（将传送至出生点）"));
        }

        lore.add(Component.empty());
        lore.add(ComponentFormatter.format("<!i><yellow>左键 <gray>传送至上次位置"));
        lore.add(ComponentFormatter.format("<!i><aqua>右键 <gray>强制传送至世界出生点"));
        meta.lore(lore);

        try {
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES);
        } catch (Throwable ignored) {
        }
        stack.setItemMeta(meta);
        return stack;
    }

    @Nullable
    private static ItemStack buildNavButton(
            @Nullable String configuredMaterial,
            @NotNull Material fallback,
            @NotNull String displayName,
            @NotNull List<String> loreLines
    ) {
        Material mat = null;
        if (configuredMaterial != null && !configuredMaterial.isBlank()) {
            if ("AIR".equalsIgnoreCase(configuredMaterial.trim()) || "NONE".equalsIgnoreCase(configuredMaterial.trim())) {
                return null;
            }
            mat = Material.matchMaterial(configuredMaterial.trim());
        }
        if (mat == null || mat.isAir() || !mat.isItem()) {
            mat = fallback;
        }
        ItemStack item = new ItemStack(mat);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.displayName(ComponentFormatter.format(displayName));
            if (!loreLines.isEmpty()) {
                List<Component> lore = new ArrayList<>(loreLines.size());
                for (String line : loreLines) {
                    lore.add(ComponentFormatter.format(line));
                }
                meta.lore(lore);
            }
            item.setItemMeta(meta);
        }
        return item;
    }
}
