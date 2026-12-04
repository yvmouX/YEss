package cn.yvmou.yess.module.workbench;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * 每次打开 {@code /trash} 独立分配的 {@link InventoryHolder}，确保多玩家并发安全且关闭即销毁。
 */
public final class TrashHolder implements InventoryHolder {

    private final UUID ownerUuid;
    private Inventory inventory;

    public TrashHolder(@NotNull UUID ownerUuid) {
        this.ownerUuid = ownerUuid;
    }

    @NotNull
    public UUID ownerUuid() {
        return ownerUuid;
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
