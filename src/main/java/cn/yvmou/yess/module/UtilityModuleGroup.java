package cn.yvmou.yess.module;

import cn.yvmou.ylib.module.ModuleManager;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.module.afk.AfkModule;
import cn.yvmou.yess.module.flight.FlightModule;
import cn.yvmou.yess.module.kit.KitModule;
import cn.yvmou.yess.module.playerinfo.PlayerInfoModule;
import cn.yvmou.yess.module.playerutility.PlayerUtilityModule;
import cn.yvmou.yess.module.workbench.WorkbenchModule;
import org.jetbrains.annotations.NotNull;

/**
 * 实用工具组模块注册器。
 * <p>
 * 负责注册以下 6 个模块：
 * {@code workbench}, {@code player-utility}, {@code player-info}, {@code kit}, {@code afk}, {@code flight}
 * </p>
 */
public final class UtilityModuleGroup implements ModuleGroup {

    @Override
    @NotNull
    public String groupName() {
        return "utility";
    }

    @Override
    public void registerModules(@NotNull YEssPlugin plugin, @NotNull ModuleManager moduleManager) {
        moduleManager.register(new WorkbenchModule(plugin));
        moduleManager.register(new PlayerUtilityModule(plugin));
        moduleManager.register(new PlayerInfoModule(plugin));
        moduleManager.register(new KitModule(plugin));
        moduleManager.register(new AfkModule(plugin));
        moduleManager.register(new FlightModule(plugin));
    }
}
