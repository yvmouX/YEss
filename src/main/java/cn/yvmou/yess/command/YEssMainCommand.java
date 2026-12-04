package cn.yvmou.yess.command;

import cn.yvmou.ylib.command.args.Argument;
import cn.yvmou.ylib.command.context.CommandContext;
import cn.yvmou.ylib.command.tree.CommandNode;
import cn.yvmou.ylib.message.MessageService;
import cn.yvmou.ylib.module.ModuleManager;
import cn.yvmou.ylib.module.PluginModule;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.EssModule;
import org.bukkit.command.CommandSender;
import org.jetbrains.annotations.NotNull;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * YEss 核心管理主命令 {@code /yess}。
 * <p>
 * 支持：
 * <ul>
 *     <li>{@code /yess help} — 显示管理命令帮助</li>
 *     <li>{@code /yess version} — 显示 YEss 与 YLib 版本/Commit 溯源信息</li>
 *     <li>{@code /yess status} — 显示节点、存储引擎、跨服总线、全网在线与模块状态</li>
 *     <li>{@code /yess reload [module]} — 重载核心+全部已启用模块，或仅重载指定模块</li>
 *     <li>{@code /yess module list|info|enable|disable|reload <id>} — 运行时动态管理模块并同步回写 config.yml</li>
 * </ul>
 * </p>
 */
public final class YEssMainCommand {

    private final YEssPlugin plugin;

    public YEssMainCommand(@NotNull YEssPlugin plugin) {
        this.plugin = plugin;
    }

    @NotNull
    public CommandNode build() {
        Argument<String> moduleArg = Argument.string("module")
                .suggests((sender, ctx, current) -> suggestModules(current));

        Argument<String> enabledModuleArg = Argument.string("module")
                .suggests((sender, ctx, current) -> suggestModulesByState(current, true));

        Argument<String> disabledModuleArg = Argument.string("module")
                .suggests((sender, ctx, current) -> suggestModulesByState(current, false));

        return CommandNode.literal("yess")
                .description("YEss 核心管理主命令")
                .executes(this::handleHelp)
                .then(CommandNode.literal("help")
                        .description("查看管理命令帮助")
                        .executes(this::handleHelp))
                .then(CommandNode.literal("version")
                        .aliases("ver")
                        .description("查看 YEss 与 YLib 构建版本信息")
                        .permission("yess.status")
                        .executes(this::handleVersion))
                .then(CommandNode.literal("status")
                        .description("查看存储、跨服与模块运行状态")
                        .permission("yess.status")
                        .executes(this::handleStatus))
                .then(CommandNode.literal("reload")
                        .description("重载 YEss 核心或指定模块配置")
                        .permission("yess.reload")
                        .executes(this::handleReloadAll)
                        .then(CommandNode.argument(enabledModuleArg)
                                .permission("yess.reload")
                                .executes(this::handleReloadModule)))
                .then(CommandNode.literal("module")
                        .aliases("mod", "m")
                        .description("模块运行时管理")
                        .executes(this::handleModuleList)
                        .then(CommandNode.literal("list")
                                .permission("yess.module.list")
                                .executes(this::handleModuleList))
                        .then(CommandNode.literal("info")
                                .permission("yess.module.info")
                                .then(CommandNode.argument(moduleArg)
                                        .permission("yess.module.info")
                                        .executes(this::handleModuleInfo)))
                        .then(CommandNode.literal("enable")
                                .permission("yess.module.manage")
                                .then(CommandNode.argument(disabledModuleArg)
                                        .permission("yess.module.manage")
                                        .executes(this::handleModuleEnable)))
                        .then(CommandNode.literal("disable")
                                .permission("yess.module.manage")
                                .then(CommandNode.argument(enabledModuleArg)
                                        .permission("yess.module.manage")
                                        .executes(this::handleModuleDisable)))
                        .then(CommandNode.literal("reload")
                                .permission("yess.reload")
                                .then(CommandNode.argument(enabledModuleArg)
                                        .permission("yess.reload")
                                        .executes(this::handleReloadModule))));
    }

    private boolean hasAnyCorePermission(CommandSender sender) {
        return sender.hasPermission("yess.admin")
                || sender.hasPermission("yess.status")
                || sender.hasPermission("yess.reload")
                || sender.hasPermission("yess.module.list")
                || sender.hasPermission("yess.module.info")
                || sender.hasPermission("yess.module.manage");
    }

    private void handleHelp(CommandSender sender, CommandContext ctx) {
        if (!hasAnyCorePermission(sender)) {
            plugin.coreMessages().send(sender, "common.no-permission");
            return;
        }
        MessageService msg = plugin.coreMessages();
        msg.sendComponent(sender, msg.component(sender, "command.help-header", plugin.getDescription().getVersion()));
        msg.sendComponent(sender, msg.component(sender, "command.help-line", "/yess version", "查看版本与 YLib 溯源信息"));
        msg.sendComponent(sender, msg.component(sender, "command.help-line", "/yess status", "查看存储、跨服与模块状态"));
        msg.sendComponent(sender, msg.component(sender, "command.help-line", "/yess reload [module]", "重载核心配置或指定模块"));
        msg.sendComponent(sender, msg.component(sender, "command.help-line", "/yess module list", "列出全部模块及开关状态"));
        msg.sendComponent(sender, msg.component(sender, "command.help-line", "/yess module info <id>", "查看指定模块详细信息"));
        msg.sendComponent(sender, msg.component(sender, "command.help-line", "/yess module enable <id>", "运行时启用模块并写入 config.yml"));
        msg.sendComponent(sender, msg.component(sender, "command.help-line", "/yess module disable <id>", "运行时停用模块并写入 config.yml"));
        msg.sendComponent(sender, msg.component(sender, "command.help-line", "/yess module reload <id>", "热重载指定已启用模块"));
        msg.sendComponent(sender, msg.component(sender, "command.help-footer"));
    }

    private void handleVersion(CommandSender sender, CommandContext ctx) {
        plugin.coreMessages().send(
                sender,
                "command.version",
                plugin.getDescription().getVersion(),
                plugin.ylibProvenance().compactSummary(),
                plugin.coreConfig().serverId()
        );
    }

    private void handleStatus(CommandSender sender, CommandContext ctx) {
        MessageService msg = plugin.coreMessages();
        ModuleManager mm = plugin.moduleManager();
        String platform = plugin.scheduler().isFolia() ? "Folia/Canvas" : "Paper/Spigot";

        msg.sendComponent(sender, msg.component(sender, "command.status-header"));
        msg.sendComponent(sender, msg.component(sender, "command.status-server", plugin.coreConfig().serverId(), platform));
        msg.sendComponent(sender, msg.component(sender, "command.status-storage", plugin.storage().describe()));
        msg.sendComponent(sender, msg.component(sender, "command.status-cross-server",
                plugin.crossServer().describe(), plugin.networkPlayers().getOnlineCount()));
        msg.sendComponent(sender, msg.component(sender, "command.status-modules",
                mm.getEnabledModules().size(), mm.getModules().size()));
        msg.sendComponent(sender, msg.component(sender, "command.help-footer"));
    }

    private void handleReloadAll(CommandSender sender, CommandContext ctx) {
        long start = System.currentTimeMillis();
        plugin.reloadCore();
        long elapsed = System.currentTimeMillis() - start;
        plugin.coreMessages().send(sender, "command.reload-core-success", elapsed);
    }

    private void handleReloadModule(CommandSender sender, CommandContext ctx) {
        String id = normalizeId(ctx.getRequired("module"));
        Optional<PluginModule> opt = plugin.moduleManager().getModule(id);
        if (opt.isEmpty()) {
            plugin.coreMessages().send(sender, "command.module-not-found", id);
            return;
        }
        if (!opt.get().isEnabled()) {
            plugin.coreMessages().send(sender, "command.reload-module-not-enabled", id);
            return;
        }
        if (plugin.reloadSingleModule(id)) {
            plugin.coreMessages().send(sender, "command.reload-module-success", id);
        } else {
            Throwable err = opt.get().getLastError();
            String reason = err == null ? "unknown error" : String.valueOf(err.getMessage());
            plugin.coreMessages().send(sender, "command.module-enable-failed", id, reason);
        }
    }

    private void handleModuleList(CommandSender sender, CommandContext ctx) {
        if (!sender.hasPermission("yess.module.list") && !sender.hasPermission("yess.admin")) {
            plugin.coreMessages().send(sender, "common.no-permission");
            return;
        }
        MessageService msg = plugin.coreMessages();
        ModuleManager mm = plugin.moduleManager();
        List<PluginModule> all = new ArrayList<>(mm.getModules());
        all.sort(Comparator.comparing(PluginModule::getId));

        msg.sendComponent(sender, msg.component(sender, "command.module-list-header",
                mm.getEnabledModules().size(), all.size()));
        for (PluginModule module : all) {
            String key = module.isEnabled()
                    ? "command.module-list-entry-enabled"
                    : "command.module-list-entry-disabled";
            msg.sendComponent(sender, msg.component(sender, key, module.getId(), module.getDisplayName()));
        }
        msg.sendComponent(sender, msg.component(sender, "command.help-footer"));
    }

    private void handleModuleInfo(CommandSender sender, CommandContext ctx) {
        String id = normalizeId(ctx.getRequired("module"));
        Optional<PluginModule> opt = plugin.moduleManager().getModule(id);
        if (opt.isEmpty()) {
            plugin.coreMessages().send(sender, "command.module-not-found", id);
            return;
        }
        PluginModule mod = opt.get();
        MessageService msg = plugin.coreMessages();
        msg.sendComponent(sender, msg.component(sender, "command.module-info-header", mod.getId()));
        msg.sendComponent(sender, msg.component(sender, "command.module-info-line", "名称", mod.getDisplayName()));
        msg.sendComponent(sender, msg.component(sender, "command.module-info-line", "状态", mod.getState().name()));
        if (!mod.getDescription().isBlank()) {
            msg.sendComponent(sender, msg.component(sender, "command.module-info-line", "简介", mod.getDescription()));
        }
        if (mod instanceof EssModule ess) {
            msg.sendComponent(sender, msg.component(sender, "command.module-info-line", "配置文件", ess.getConfigResourcePath()));
        }
        if (mod.getContext() != null) {
            msg.sendComponent(sender, msg.component(sender, "command.module-info-line", "已注册命令",
                    String.join(", ", mod.getContext().getRegisteredCommands())));
            msg.sendComponent(sender, msg.component(sender, "command.module-info-line", "监听器 / 任务数",
                    mod.getContext().getListenerCount() + " / " + mod.getContext().getActiveTaskCount()));
        }
        if (mod.getLastError() != null) {
            msg.sendComponent(sender, msg.component(sender, "command.module-info-line", "最近异常",
                    String.valueOf(mod.getLastError().getMessage())));
        }
        msg.sendComponent(sender, msg.component(sender, "command.help-footer"));
    }

    private void handleModuleEnable(CommandSender sender, CommandContext ctx) {
        String id = normalizeId(ctx.getRequired("module"));
        Optional<PluginModule> opt = plugin.moduleManager().getModule(id);
        if (opt.isEmpty()) {
            plugin.coreMessages().send(sender, "command.module-not-found", id);
            return;
        }
        if (opt.get().isEnabled()) {
            plugin.coreMessages().send(sender, "command.module-enable-already", id);
            return;
        }
        if (plugin.enableModuleAndSave(id)) {
            plugin.coreMessages().send(sender, "command.module-enable-success", id);
        } else {
            Throwable err = opt.get().getLastError();
            String reason = err == null ? "unknown error" : String.valueOf(err.getMessage());
            plugin.coreMessages().send(sender, "command.module-enable-failed", id, reason);
        }
    }

    private void handleModuleDisable(CommandSender sender, CommandContext ctx) {
        String id = normalizeId(ctx.getRequired("module"));
        Optional<PluginModule> opt = plugin.moduleManager().getModule(id);
        if (opt.isEmpty()) {
            plugin.coreMessages().send(sender, "command.module-not-found", id);
            return;
        }
        if (!opt.get().isEnabled()) {
            plugin.coreMessages().send(sender, "command.module-disable-already", id);
            return;
        }
        if (plugin.disableModuleAndSave(id)) {
            plugin.coreMessages().send(sender, "command.module-disable-success", id);
        } else {
            Throwable err = opt.get().getLastError();
            String reason = err == null ? "unknown error" : String.valueOf(err.getMessage());
            plugin.coreMessages().send(sender, "command.module-disable-failed", id, reason);
        }
    }

    private List<String> suggestModules(String current) {
        String prefix = current == null ? "" : current.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (String id : plugin.moduleManager().getModuleIds()) {
            if (id.startsWith(prefix)) {
                out.add(id);
            }
        }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    private List<String> suggestModulesByState(String current, boolean enabled) {
        String prefix = current == null ? "" : current.toLowerCase(Locale.ROOT);
        List<String> out = new ArrayList<>();
        for (PluginModule mod : plugin.moduleManager().getModules()) {
            if (mod.isEnabled() == enabled && mod.getId().startsWith(prefix)) {
                out.add(mod.getId());
            }
        }
        out.sort(String.CASE_INSENSITIVE_ORDER);
        return out;
    }

    private static String normalizeId(String raw) {
        return raw.trim().toLowerCase(Locale.ROOT);
    }
}
