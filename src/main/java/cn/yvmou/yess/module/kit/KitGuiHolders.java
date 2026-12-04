package cn.yvmou.yess.module.kit;

import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.jetbrains.annotations.NotNull;

import java.util.UUID;

/**
 * 礼包预览与编辑界面的独立会话 {@link InventoryHolder}。
 * <p>
 * 每次打开界面均创建独立实例，彻底杜绝旧版单例 Holder 在多玩家并发操作时的串数据问题。
 * </p>
 */
public final class KitGuiHolders {

    private KitGuiHolders() {
    }

    public static final class KitPreviewHolder implements InventoryHolder {
        private final String kitName;
        private final UUID viewerUuid;
        private Inventory inventory;

        public KitPreviewHolder(@NotNull String kitName, @NotNull UUID viewerUuid) {
            this.kitName = kitName;
            this.viewerUuid = viewerUuid;
        }

        @NotNull
        public String kitName() {
            return kitName;
        }

        @NotNull
        public UUID viewerUuid() {
            return viewerUuid;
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

    public static final class KitEditorHolder implements InventoryHolder {
        private final String kitName;
        private final UUID editorUuid;
        private Inventory inventory;

        public KitEditorHolder(@NotNull String kitName, @NotNull UUID editorUuid) {
            this.kitName = kitName;
            this.editorUuid = editorUuid;
        }

        @NotNull
        public String kitName() {
            return kitName;
        }

        @NotNull
        public UUID editorUuid() {
            return editorUuid;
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
}
