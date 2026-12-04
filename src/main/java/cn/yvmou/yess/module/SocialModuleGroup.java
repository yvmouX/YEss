package cn.yvmou.yess.module;

import cn.yvmou.ylib.module.ModuleManager;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.module.announcement.AnnouncementModule;
import cn.yvmou.yess.module.chat.ChatModule;
import cn.yvmou.yess.module.privatemessage.PrivateMessageModule;
import cn.yvmou.yess.module.team.TeamModule;
import org.jetbrains.annotations.NotNull;

/**
 * 社交通信组模块注册器。
 * <p>
 * 负责注册以下 4 个官方模块：
 * {@code chat}、{@code private-message}、{@code announcement}、{@code team}。
 * </p>
 */
public final class SocialModuleGroup implements ModuleGroup {

    @Override
    @NotNull
    public String groupName() {
        return "social";
    }

    @Override
    public void registerModules(@NotNull YEssPlugin plugin, @NotNull ModuleManager moduleManager) {
        moduleManager.register(new ChatModule(plugin));
        moduleManager.register(new PrivateMessageModule(plugin));
        moduleManager.register(new AnnouncementModule(plugin));
        moduleManager.register(new TeamModule(plugin));
    }
}
