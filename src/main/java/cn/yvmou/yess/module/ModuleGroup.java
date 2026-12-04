package cn.yvmou.yess.module;

import cn.yvmou.ylib.module.ModuleManager;
import cn.yvmou.yess.YEssPlugin;
import org.jetbrains.annotations.NotNull;

/**
 * YEss 模块组注册器契约，用于将 18 个官方模块按功能域解耦为 4 个零冲突并行开发组。
 */
public interface ModuleGroup {

    @NotNull
    String groupName();

    void registerModules(@NotNull YEssPlugin plugin, @NotNull ModuleManager moduleManager);
}
