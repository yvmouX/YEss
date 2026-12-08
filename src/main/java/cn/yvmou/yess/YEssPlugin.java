package cn.yvmou.yess;

import cn.yvmou.ylib.YLib;
import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.database.DatabaseConfig;
import cn.yvmou.ylib.message.MessageService;
import cn.yvmou.ylib.message.MessageSettings;
import cn.yvmou.ylib.messaging.CrossServerBus;
import cn.yvmou.ylib.messaging.CrossServerConfig;
import cn.yvmou.ylib.messaging.CrossServerMode;
import cn.yvmou.ylib.module.ModuleManager;
import cn.yvmou.ylib.scheduler.UniversalScheduler;
import cn.yvmou.yess.command.YEssMainCommand;
import cn.yvmou.yess.core.CoreConfig;
import cn.yvmou.yess.core.PlayerProfileService;
import cn.yvmou.yess.core.YLibProvenance;
import cn.yvmou.yess.module.AdminModuleGroup;
import cn.yvmou.yess.module.ModuleGroup;
import cn.yvmou.yess.module.SocialModuleGroup;
import cn.yvmou.yess.module.TeleportModuleGroup;
import cn.yvmou.yess.module.UtilityModuleGroup;
import cn.yvmou.yess.papi.PlaceholderRegistry;
import cn.yvmou.yess.papi.YEssPapiExpansion;
import cn.yvmou.yess.storage.StorageManager;
import cn.yvmou.yess.sync.CrossServerService;
import cn.yvmou.yess.sync.CrossServerTeleportService;
import cn.yvmou.yess.sync.NetworkPlayerTracker;
import org.bukkit.Bukkit;
import org.bukkit.plugin.java.JavaPlugin;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.logging.Level;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * YEss 主插件入口（现代模块化、跨服、Paper/Folia/Canvas 区域多线程安全架构）。
 */
public class YEssPlugin extends JavaPlugin {

    private static volatile TestOverrides pendingTestOverrides;

    /**
     * 可选测试注入覆盖点（生产环境为 {@code null}，自动装配真实实现）。
     */
    public record TestOverrides(
            @Nullable UniversalScheduler scheduler,
            @Nullable Database database,
            @Nullable CrossServerBus crossServerBus,
            @Nullable List<ModuleGroup> extraModuleGroups
    ) {
    }

    public static void setTestOverrides(@Nullable TestOverrides overrides) {
        pendingTestOverrides = overrides;
    }

    private YLib ylib;
    private UniversalScheduler scheduler;
    private YLibProvenance ylibProvenance;
    private volatile CoreConfig coreConfig;
    private MessageService coreMessages;
    private Database database;
    private StorageManager storage;
    private CrossServerService crossServer;
    private PlayerProfileService profiles;
    private NetworkPlayerTracker networkPlayers;
    private CrossServerTeleportService teleportService;
    private PlaceholderRegistry placeholders;
    private YEssPapiExpansion papiExpansion;
    private ModuleManager moduleManager;

    @Override
    public void onEnable() {
        TestOverrides overrides = pendingTestOverrides;
        pendingTestOverrides = null;

        saveDefaultConfig();
        this.coreConfig = CoreConfig.from(getConfig());
        this.ylibProvenance = YLibProvenance.load(getClassLoader());

        // 1. 初始化 YLib（调度器 / 命令管理器 / 多语言 / 模块容器 / 跨服总线）
        this.ylib = YLib.init(this, overrides == null ? null : overrides.scheduler());
        this.scheduler = ylib.getScheduler();

        this.coreMessages = ylib.createMessageService(MessageSettings.builder()
                .defaultLanguage(coreConfig.language())
                .availableLanguages("zh_CN", "en_US")
                .filePattern("messages_%s.yml")
                .languageFolder("lang")
                .prefixKey("prefix")
                .useClientLocale(coreConfig.useClientLocale())
                .addMinecraftLanguageCode("zh_CN", "zh_cn")
                .addMinecraftLanguageCode("en_US", "en_us")
                .build());

        // 2. 初始化 SQLite / MySQL 存储层与核心表
        try {
            if (overrides != null && overrides.database() != null) {
                this.database = overrides.database();
                if (!this.database.isOpen()) {
                    this.database.open();
                }
            } else {
                DatabaseConfig dbCfg = DatabaseConfig.fromSection(
                        getConfig().getConfigurationSection("storage"),
                        getDataFolder(),
                        "yess.db",
                        "yess_"
                );
                this.database = ylib.createDatabase(dbCfg);
                this.database.open();
            }
            this.storage = new StorageManager(database, scheduler, getLogger());
            this.storage.initCoreSchema();
        } catch (Exception ex) {
            getLogger().log(Level.SEVERE, "YEss 数据库初始化失败，插件将禁用", ex);
            Bukkit.getPluginManager().disablePlugin(this);
            return;
        }

        // 3. 初始化跨服通信服务（NONE / REDIS / MYSQL_POLL / PLUGIN_MESSAGE + ProxyBridge）
        CrossServerBus bus = (overrides != null && overrides.crossServerBus() != null)
                ? overrides.crossServerBus()
                : ylib.createCrossServerBus(buildCrossServerConfig(coreConfig), database);
        this.crossServer = new CrossServerService(this, bus, this::coreConfig, getLogger());
        this.crossServer.start();

        // 4. 初始化玩家档案、全网在线追踪与跨服安全传送管线
        this.profiles = new PlayerProfileService(storage, scheduler, this::coreConfig, getLogger());
        this.networkPlayers = new NetworkPlayerTracker(crossServer, scheduler, this::coreConfig);
        this.teleportService = new CrossServerTeleportService(
                storage, crossServer, networkPlayers, scheduler, coreMessages, this::coreConfig, getLogger()
        );

        Bukkit.getPluginManager().registerEvents(profiles, this);
        Bukkit.getPluginManager().registerEvents(networkPlayers, this);
        Bukkit.getPluginManager().registerEvents(teleportService, this);

        this.profiles.start();
        this.networkPlayers.start();
        this.teleportService.start();

        // 5. 初始化 PAPI 注册表与扩展（即使未安装 PAPI，内部注册表也始终可用）
        this.placeholders = new PlaceholderRegistry();
        YEssPapiExpansion.registerCorePlaceholders(this, placeholders);
        if (Bukkit.getPluginManager().getPlugin("PlaceholderAPI") != null) {
            try {
                this.papiExpansion = new YEssPapiExpansion(this, placeholders);
                this.papiExpansion.register();
                getLogger().info("已注册 PlaceholderAPI 扩展：%yess_*%");
            } catch (Throwable ex) {
                getLogger().log(Level.WARNING, "注册 PlaceholderAPI 扩展失败", ex);
            }
        }

        // 6. 初始化模块容器（严格默认全关闭 defaultEnabled = false）并注册 4 个模块组
        this.moduleManager = ylib.createModuleManager(false);
        List<ModuleGroup> groups = List.of(
                new TeleportModuleGroup(),
                new UtilityModuleGroup(),
                new SocialModuleGroup(),
                new AdminModuleGroup()
        );
        for (ModuleGroup group : groups) {
            group.registerModules(this, moduleManager);
        }
        if (overrides != null && overrides.extraModuleGroups() != null) {
            for (ModuleGroup extra : overrides.extraModuleGroups()) {
                extra.registerModules(this, moduleManager);
            }
        }
        this.moduleManager.applyConfig(coreConfig.modules());

        // 7. 注册 /yess 核心管理主命令
        ylib.getCommandManager().register(new YEssMainCommand(this).build());

        getLogger().info("YEss v" + getDescription().getVersion()
                + " 已启动 [YLib " + ylibProvenance.compactSummary()
                + " | " + storage.describe()
                + " | " + crossServer.describe()
                + " | 模块 " + moduleManager.getEnabledModules().size()
                + "/" + moduleManager.getModules().size() + " 已启用]");
    }

    @Override
    public void onDisable() {
        if (papiExpansion != null) {
            try {
                papiExpansion.unregister();
            } catch (Throwable ignored) {
            }
            papiExpansion = null;
        }
        if (placeholders != null) {
            placeholders.clear();
        }
        if (moduleManager != null) {
            try {
                moduleManager.disableAll();
            } catch (Throwable ex) {
                getLogger().log(Level.WARNING, "停用模块时发生异常", ex);
            }
        }
        if (ylib != null) {
            try {
                ylib.getCommandManager().unregisterAll();
            } catch (Throwable ignored) {
            }
        }
        if (teleportService != null) {
            teleportService.shutdown();
        }
        if (networkPlayers != null) {
            networkPlayers.shutdown();
        }
        if (profiles != null) {
            profiles.shutdown();
        }
        if (crossServer != null) {
            crossServer.close();
        }
        if (scheduler != null) {
            try {
                scheduler.cancelAllTasks(this);
            } catch (Throwable ignored) {
            }
        }
        if (storage != null) {
            storage.close();
        }
        YLib.shutdown();
    }

    // =========================================================================
    // 运行时管理操作（重载 / 动态启停模块并写回 config.yml）
    // =========================================================================

    public void reloadCore() {
        reloadConfig();
        this.coreConfig = CoreConfig.from(getConfig());
        if (coreMessages != null) {
            coreMessages.setLanguage(coreConfig.language());
            coreMessages.reload();
        }
        if (profiles != null) {
            profiles.restartFlushTask();
        }
        if (networkPlayers != null) {
            networkPlayers.restartHeartbeatTask();
        }
        if (ylib != null) {
            ylib.getCommandManager().reload();
        }
        if (moduleManager != null) {
            moduleManager.applyConfig(coreConfig.modules());
            moduleManager.reloadAll();
        }
    }

    public boolean enableModuleAndSave(@NotNull String moduleId) {
        if (moduleManager == null) {
            return false;
        }
        boolean ok = moduleManager.enableModule(moduleId);
        if (ok) {
            persistModuleToggle(moduleId, true);
        }
        return ok;
    }

    public boolean disableModuleAndSave(@NotNull String moduleId) {
        if (moduleManager == null) {
            return false;
        }
        boolean ok = moduleManager.disableModule(moduleId);
        if (ok) {
            persistModuleToggle(moduleId, false);
        }
        return ok;
    }

    public boolean reloadSingleModule(@NotNull String moduleId) {
        if (ylib != null) {
            ylib.getCommandManager().reload();
        }
        return moduleManager != null && moduleManager.reloadModule(moduleId);
    }

    /**
     * 将模块开关同步持久化回 {@code config.yml}（仅更新 {@code modules:} 节下的对应行，保留原文件中文注释，UTF-8 无 BOM）。
     */
    private void persistModuleToggle(@NotNull String moduleId, boolean enabled) {
        getConfig().set("modules." + moduleId, enabled);
        File configFile = new File(getDataFolder(), "config.yml");
        boolean updatedInPlace = false;
        if (configFile.isFile()) {
            try {
                List<String> lines = Files.readAllLines(configFile.toPath(), StandardCharsets.UTF_8);
                Pattern keyPattern = Pattern.compile("^(\\s+" + Pattern.quote(moduleId) + "\\s*:\\s*)(true|false)(.*)$");
                boolean inModules = false;
                for (int i = 0; i < lines.size(); i++) {
                    String line = lines.get(i);
                    String trimmed = line.trim();
                    if (!trimmed.isEmpty() && !trimmed.startsWith("#") && !Character.isWhitespace(line.charAt(0))) {
                        inModules = trimmed.equals("modules:") || trimmed.startsWith("modules:#") || trimmed.startsWith("modules: ");
                        continue;
                    }
                    if (inModules) {
                        Matcher matcher = keyPattern.matcher(line);
                        if (matcher.matches()) {
                            lines.set(i, matcher.group(1) + enabled + matcher.group(3));
                            updatedInPlace = true;
                            break;
                        }
                    }
                }
                if (updatedInPlace) {
                    Files.writeString(configFile.toPath(), String.join("\n", lines) + "\n", StandardCharsets.UTF_8);
                }
            } catch (IOException ex) {
                getLogger().log(Level.WARNING, "原位更新 config.yml 模块开关失败，回退常规保存", ex);
            }
        }
        if (!updatedInPlace) {
            saveConfig();
        }
        this.coreConfig = CoreConfig.from(getConfig());
    }

    @NotNull
    private CrossServerConfig buildCrossServerConfig(@NotNull CoreConfig cfg) {
        boolean mysqlAvailable = database == null || database.isMysql();
        CoreConfig.CrossServerSettings cs = cfg.crossServer();
        if (cs.enabled() && CrossServerMode.parse(cs.normalizedTransport(), CrossServerMode.NONE) == CrossServerMode.MYSQL_POLL && !mysqlAvailable) {
            getLogger().warning("cross-server.transport=mysql_poll 需要 storage.type=mysql，当前将降级为 NONE");
        }
        return buildCrossServerConfig(cfg, mysqlAvailable);
    }

    @NotNull
    static CrossServerConfig buildCrossServerConfig(@NotNull CoreConfig cfg, boolean mysqlAvailable) {
        CoreConfig.CrossServerSettings cs = cfg.crossServer();
        if (!cs.enabled()) {
            return CrossServerConfig.none(cfg.serverId());
        }
        CrossServerMode mode = CrossServerMode.parse(cs.normalizedTransport(), CrossServerMode.NONE);
        if (mode == CrossServerMode.MYSQL_POLL && !mysqlAvailable) {
            return CrossServerConfig.none(cfg.serverId());
        }
        String rawPrefix = mode == CrossServerMode.PLUGIN_MESSAGE
                ? cs.pluginMessageSubChannel()
                : cs.redisChannelPrefix();
        String channelPrefix = normalizeChannelPrefix(rawPrefix);
        return CrossServerConfig.builder(mode)
                .serverId(cfg.serverId())
                .channelPrefix(channelPrefix)
                .redisHost(cs.redisHost())
                .redisPort(cs.redisPort())
                .redisPassword(cs.redisPassword())
                .redisDatabase(cs.redisDatabase())
                .pollIntervalTicks(Math.max(1L, cs.mysqlPollIntervalMs() / 50L))
                .messageTtlSeconds(cs.mysqlRetentionSeconds())
                .build();
    }

    @NotNull
    static String normalizeChannelPrefix(@Nullable String rawPrefix) {
        if (rawPrefix == null) {
            return "";
        }
        String trimmed = rawPrefix.trim();
        if (trimmed.isEmpty()) {
            return "";
        }
        return trimmed.endsWith(":") ? trimmed : trimmed + ":";
    }

    // =========================================================================
    // 核心服务访问器（供 20 个模块与测试调用）
    // =========================================================================

    @NotNull
    public YLib ylib() {
        return ylib;
    }

    @NotNull
    public UniversalScheduler scheduler() {
        return scheduler;
    }

    @NotNull
    public YLibProvenance ylibProvenance() {
        return ylibProvenance;
    }

    @NotNull
    public CoreConfig coreConfig() {
        return coreConfig;
    }

    @NotNull
    public MessageService coreMessages() {
        return coreMessages;
    }

    @NotNull
    public StorageManager storage() {
        return storage;
    }

    @NotNull
    public PlayerProfileService profiles() {
        return profiles;
    }

    @NotNull
    public CrossServerService crossServer() {
        return crossServer;
    }

    @NotNull
    public NetworkPlayerTracker networkPlayers() {
        return networkPlayers;
    }

    @NotNull
    public CrossServerTeleportService teleportService() {
        return teleportService;
    }

    @NotNull
    public PlaceholderRegistry placeholders() {
        return placeholders;
    }

    @NotNull
    public ModuleManager moduleManager() {
        return moduleManager;
    }
}
