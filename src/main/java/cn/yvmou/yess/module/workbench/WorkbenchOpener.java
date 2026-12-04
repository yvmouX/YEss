package cn.yvmou.yess.module.workbench;

import org.bukkit.entity.Player;
import org.bukkit.inventory.InventoryView;
import org.bukkit.inventory.MenuType;
import org.bukkit.inventory.view.builder.LocationInventoryViewBuilder;
import org.jetbrains.annotations.NotNull;

/**
 * 便携工作站安全打开工具。
 * <p>
 * 优先使用 Paper 1.21+ 现代 {@link MenuType} API（关闭距离可达校验 {@code checkReachable(false)}），
 * 在 MockBukkit 或不支持 {@code MenuType.builder()} 的运行环境下优雅回退至传统 {@link Player} 接口。
 * </p>
 */
public final class WorkbenchOpener {

    public enum StationType {
        CRAFTING("工作台"),
        ANVIL("铁砧"),
        SMITHING("锻造台"),
        GRINDSTONE("砂轮"),
        LOOM("织布机"),
        STONECUTTER("切石机"),
        CARTOGRAPHY("制图台");

        private final String displayName;

        StationType(String displayName) {
            this.displayName = displayName;
        }

        @NotNull
        public String displayName() {
            return displayName;
        }
    }

    private WorkbenchOpener() {
    }

    /**
     * 在玩家实体线程上安全打开指定便携工作站。
     *
     * @return 是否成功打开
     */
    public static boolean open(@NotNull Player player, @NotNull StationType type) {
        if (!player.isOnline()) {
            return false;
        }
        try {
            InventoryView view = buildView(player, type);
            if (view != null) {
                view.open();
                return true;
            }
        } catch (UnsupportedOperationException | NoSuchMethodError | NoClassDefFoundError | NullPointerException ignored) {
            // 降级到传统 Bukkit/Paper 接口（兼容 MockBukkit 等环境）
        }
        return openLegacyFallback(player, type);
    }

    private static InventoryView buildView(@NotNull Player player, @NotNull StationType type) {
        return switch (type) {
            case CRAFTING -> openTyped(MenuType.CRAFTING, player);
            case ANVIL -> openTyped(MenuType.ANVIL, player);
            case SMITHING -> openTyped(MenuType.SMITHING, player);
            case GRINDSTONE -> openTyped(MenuType.GRINDSTONE, player);
            case LOOM -> openTyped(MenuType.LOOM, player);
            case STONECUTTER -> openTyped(MenuType.STONECUTTER, player);
            case CARTOGRAPHY -> openTyped(MenuType.CARTOGRAPHY_TABLE, player);
        };
    }

    private static <V extends InventoryView> V openTyped(
            @NotNull MenuType.Typed<V, LocationInventoryViewBuilder<V>> menuType,
            @NotNull Player player
    ) {
        return menuType.builder()
                .checkReachable(false)
                .build(player);
    }

    @SuppressWarnings("deprecation")
    private static boolean openLegacyFallback(@NotNull Player player, @NotNull StationType type) {
        try {
            return switch (type) {
                case CRAFTING -> player.openWorkbench(null, true) != null;
                case ANVIL -> player.openAnvil(null, true) != null;
                case SMITHING -> player.openSmithingTable(null, true) != null;
                case GRINDSTONE -> player.openGrindstone(null, true) != null;
                case LOOM -> player.openLoom(null, true) != null;
                case STONECUTTER -> player.openStonecutter(null, true) != null;
                case CARTOGRAPHY -> player.openCartographyTable(null, true) != null;
            };
        } catch (UnsupportedOperationException | AbstractMethodError ex) {
            return false;
        }
    }
}
