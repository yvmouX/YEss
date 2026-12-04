package cn.yvmou.yess.module;

import cn.yvmou.ylib.module.ModuleManager;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.module.moderation.ModerationModule;
import cn.yvmou.yess.module.nick.NickModule;
import cn.yvmou.yess.module.portalregion.PortalRegionModule;
import cn.yvmou.yess.module.signext.SignExtModule;
import org.jetbrains.annotations.NotNull;

/**
 * 管理与扩展组模块注册器。
 * <p>
 * 负责注册以下 4 个模块：
 * {@code nick}, {@code sign-ext}, {@code portal-region}, {@code moderation}
 * </p>
 */
public final class AdminModuleGroup implements ModuleGroup {

    @Override
    @NotNull
    public String groupName() {
        return "admin";
    }

    @Override
    public void registerModules(@NotNull YEssPlugin plugin, @NotNull ModuleManager moduleManager) {
        moduleManager.register(new NickModule(plugin));
        moduleManager.register(new SignExtModule(plugin));
        moduleManager.register(new PortalRegionModule(plugin));
        moduleManager.register(new ModerationModule(plugin));
    }
}
