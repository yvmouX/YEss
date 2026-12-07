package cn.yvmou.yess.module;

import cn.yvmou.ylib.module.ModuleManager;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.module.home.HomeModule;
import cn.yvmou.yess.module.spawn.SpawnModule;
import cn.yvmou.yess.module.teleport.TeleportModule;
import cn.yvmou.yess.module.tpa.TpaModule;
import cn.yvmou.yess.module.warp.WarpModule;
import cn.yvmou.yess.module.world.WorldModule;
import org.jetbrains.annotations.NotNull;

/**
 * 传送与位置功能组模块注册器。
 * <p>
 * 负责注册以下 6 个官方模块：
 * {@code spawn}, {@code home}, {@code warp}, {@code tpa}, {@code teleport}, {@code world}
 * </p>
 */
public final class TeleportModuleGroup implements ModuleGroup {

    @Override
    @NotNull
    public String groupName() {
        return "teleport";
    }

    @Override
    public void registerModules(@NotNull YEssPlugin plugin, @NotNull ModuleManager moduleManager) {
        moduleManager.register(new SpawnModule(plugin));
        moduleManager.register(new HomeModule(plugin));
        moduleManager.register(new WarpModule(plugin));
        moduleManager.register(new TpaModule(plugin));
        moduleManager.register(new TeleportModule(plugin));
        moduleManager.register(new WorldModule(plugin));
    }
}
