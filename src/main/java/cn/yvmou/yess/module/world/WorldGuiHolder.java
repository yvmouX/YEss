package cn.yvmou.yess.module.world;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * 世界选择 GUI 的每会话独立 {@link InventoryHolder}。
 * <p>
 * 每次打开界面均创建全新实例，彻底杜绝多玩家并发翻页或点击时的数据串扰。
 * </p>
 */
public final class WorldGuiHolder implements InventoryHolder {

    private final UUID viewerUuid;
    private final int page;
    private final int totalPages;
    private final Map<Integer, WorldCatalogEntry> slotEntries;
    private final int prevPageSlot;
    private final int nextPageSlot;
    private final int closeSlot;
    private Inventory inventory;

    public WorldGuiHolder(
            @NotNull UUID viewerUuid,
            int page,
            int totalPages,
            @NotNull Map<Integer, WorldCatalogEntry> slotEntries,
            int prevPageSlot,
            int nextPageSlot,
            int closeSlot
    ) {
        this.viewerUuid = Objects.requireNonNull(viewerUuid, "viewerUuid must not be null");
        this.page = page;
        this.totalPages = totalPages;
        this.slotEntries = Collections.unmodifiableMap(slotEntries);
        this.prevPageSlot = prevPageSlot;
        this.nextPageSlot = nextPageSlot;
        this.closeSlot = closeSlot;
    }

    @NotNull
    public UUID viewerUuid() {
        return viewerUuid;
    }

    public int page() {
        return page;
    }

    public int totalPages() {
        return totalPages;
    }

    @NotNull
    public Map<Integer, WorldCatalogEntry> slotEntries() {
        return slotEntries;
    }

    @Nullable
    public WorldCatalogEntry entryAt(int slot) {
        return slotEntries.get(slot);
    }

    public int prevPageSlot() {
        return prevPageSlot;
    }

    public int nextPageSlot() {
        return nextPageSlot;
    }

    public int closeSlot() {
        return closeSlot;
    }

    public void bindInventory(@NotNull Inventory inventory) {
        this.inventory = inventory;
    }

    @Override
    @NotNull
    public Inventory getInventory() {
        return inventory;
    }
}
