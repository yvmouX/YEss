# YEss 架构与开发者指南

> 返回总览：[README.md](../README.md) | 存储与跨服：[storage-and-cross-server.md](storage-and-cross-server.md) | 模块总索引：[modules/README.md](modules/README.md)

本文档面向服主与插件开发者，系统介绍 YEss v2.0.0 的核心分层架构、模块生命周期、零泄漏热重载机制、Folia/Canvas 区域多线程安全模型、核心管理命令与占位符，以及如何编写和接入自定义模块。

---

## 1. 整体分层架构

YEss 采用「**YLib 基础设施层 → YEss 核心基座层 → 4 大功能域模块组（20 个独立模块）**」的三层解耦架构：

```mermaid
flowchart TD
    subgraph YLib["YLib 1.0.0-beta10 (重定位至 cn.yvmou.yess.lib.ylib)"]
        SCH["UniversalScheduler\nPaper / Folia / Canvas 调度与异步传送"]
        CMD["CommandManager\n命令树注册 / 动态注销 / Greedy 参数"]
        MOD["ModuleManager & ModuleContext\n模块容器与资源自动回收"]
        DB["Database & SchemaMigration\nSQLite / MySQL 双引擎 + 版本迁移"]
        BUS["CrossServerBus & ProxyBridge\nNONE / Redis / MySQL Poll / PluginMessage"]
        MSG["MessageService\nMiniMessage 多语言与富文本渲染"]
    end

    subgraph Core["YEss 核心基座 (cn.yvmou.yess)"]
        PLUGIN["YEssPlugin\n启动装配 / 热重载 / 原位配置回写"]
        STORE["StorageManager\n核心表 players / pending_teleports / player_kv"]
        PROFILE["PlayerProfileService\n玩家档案缓存与游玩时长定时落库"]
        SYNC["CrossServerService & NetworkPlayerTracker\n模块隔离 JSON 路由 + 全网在线追踪"]
        TP["CrossServerTeleportService\n统一读条视觉/音效 / 同区块安全检点 / 跨服落地票据"]
        PAPI["PlaceholderRegistry & YEssPapiExpansion\n%yess_*% 精确/前缀动态注册表"]
        MAINCMD["YEssMainCommand (/yess)\n核心管理与运行时模块启停"]
    end

    subgraph Modules["4 大模块组 · 20 个官方模块 (默认全部 false)"]
        G1["TeleportModuleGroup\nspawn · home · warp · tpa · teleport · world"]
        G2["UtilityModuleGroup\nworkbench · player-utility · player-info · kit · afk · flight"]
        G3["SocialModuleGroup\nchat · private-message · announcement · team"]
        G4["AdminModuleGroup\nnick · sign-ext · portal-region · moderation"]
    end

    PLUGIN --> SCH & CMD & MOD & DB & BUS & MSG
    PLUGIN --> STORE & PROFILE & SYNC & TP & PAPI & MAINCMD
    MOD --> G1 & G2 & G3 & G4
    G1 & G2 & G3 & G4 --> STORE & PROFILE & SYNC & TP & PAPI
```

### 启动与关服时序

`YEssPlugin#onEnable()` 按严格依赖顺序完成装配：

1. 加载 `config.yml` 并生成不可变快照 `CoreConfig`，读取 JAR 内的 `META-INF/ylib-version.properties` 形成 `YLibProvenance`。
2. 调用 `YLib.init(this)` 初始化调度器、命令管理器与多语言 `MessageService`（默认语言由 `config.yml` `language.default` 控制，内置 `zh_CN` / `en_US`）。
3. 初始化 `Database`（SQLite 或 MySQL）与 `StorageManager`，幂等执行 `initCoreSchema()` 建立核心 3 表（初始化失败时立即安全禁用插件）。
4. 构造并启动 `CrossServerBus` 与 `CrossServerService`（启用跨服时同步注册 `BungeeCord` 代理出站通道）。
5. 启动 `PlayerProfileService`、`NetworkPlayerTracker`、`CrossServerTeleportService` 并注册核心事件监听。
6. 初始化内部 `PlaceholderRegistry` 并注册 8 个核心占位符；检测到 `PlaceholderAPI` 已安装时注册持久化扩展 `YEssPapiExpansion`（`identifier = "yess"`，`persist() = true`）。
7. 创建 `ModuleManager`（**强制 `defaultEnabled = false`**），按序装载 `TeleportModuleGroup`（6 个）、`UtilityModuleGroup`（6 个）、`SocialModuleGroup`（4 个）、`AdminModuleGroup`（4 个）共 20 个模块，再调用 `moduleManager.applyConfig(coreConfig.modules())` 仅激活显式配置为 `true` 的模块。
8. 注册 `/yess` 核心管理命令树。

`YEssPlugin#onDisable()` 按**严格逆序**清理：注销 PAPI 扩展 → `moduleManager.disableAll()`（逆序停用全部已启用模块并回收资源）→ 注销全部命令 → 关闭传送服务/在线追踪/档案服务（同步刷盘剩余游玩时长）→ 关闭跨服总线 → 取消残余调度任务 → 关闭数据库连接 → `YLib.shutdown()`。

---

## 2. 高度模块化生命周期（`EssModule` & `ModuleContext`）

所有官方与自定义模块均继承抽象基类 `cn.yvmou.yess.core.EssModule`（底层继承 YLib `PluginModule`）。

### 模块状态机

每个模块拥有 4 种明确状态（`cn.yvmou.ylib.module.ModuleState`）：

- `REGISTERED`：已注册进 `ModuleManager`，尚未启用（零开销）。
- `ENABLED`：已启用，独立配置、数据表、命令、监听器、任务与变量全部就绪。
- `DISABLED`：已停用，所有托管资源已自动回收。
- `FAILED`：启用或重载过程中抛出异常，已自动触发回滚清理，异常对象保存在 `getLastError()` 中（可通过 `/yess module info <id>` 查看）。

### 模板方法生命周期

`EssModule` 将 `onEnable`、`onDisable`、`onReload` 声明为 `final`，子类只需按需覆写以下受保护钩子：

| 钩子方法 | 触发时机 | 典型职责 |
| :--- | :--- | :--- |
| `initSchema(Database)` | **仅首次启用时执行一次**（内部由 `schemaInitialized` 标志保护；未启用模块绝不建表） | 使用 `migration()`（自动以 `yess:<模块ID>` 为命名空间）创建或升级模块独立表 |
| `populateDefaultConfig(YamlConfiguration)` | JAR 中无 `modules/<id>.yml` 模板时回退调用 | 以代码方式写入默认配置键值 |
| `onModuleEnable(ModuleContext)` | 每次启用模块时（配置重载与按需建表之后） | 通过 `context` 注册命令、监听、定时任务，通过 `EssModule` 注册跨服订阅、PAPI 占位符、传送钩子 |
| `onModuleReload()` | 执行 `/yess reload [id]` 或 `/yess module reload <id>` 时（调用前已重新加载 `moduleConfig()`） | 刷新缓存，复合模块可根据最新 `features.*` 动态增删子命令、监听器与占位符 |
| `onModuleDisable()` | 停用模块时（在 `ModuleContext` 自动回收托管资源**之前**调用） | 落库脏数据、关闭 GUI 会话（如手持潜影盒写回）、恢复玩家临时状态（如隐身/碰撞）并清空内存缓存 |

### 独立配置与自包含消息机制

每个模块拥有完全独立的配置文件 `plugins/YEss/modules/<模块ID>.yml`：

- 首次启用时自动从 JAR 内 `src/main/resources/modules/<模块ID>.yml` 释放至磁盘，并挂载 JAR 默认值作为缺省回退（升级版本新增配置键时无需删除旧文件）。
- 模块专属提示全部写在 `modules/<模块ID>.yml` 的 `messages:` 节点下，彻底消除多模块抢写全局语言文件的维护冲突。
- 若模块配置定义了 `messages.prefix` 则使用该前缀（设为空串 `""` 表示无前缀），省略则自动继承核心语言文件的 `prefix`。
- **静默禁用单条提示**：在核心语言文件（`lang/messages_*.yml`）或任意模块配置（`modules/<模块ID>.yml`）的 `messages.*` 下，将任意消息显式设为 `""`（或纯空白字符串）即表示静音禁用该条提示（不发前缀、不发空行、不发 ActionBar/Title，且不回退默认值）。**切勿写成 `null` 或直接删除该键**——Bukkit 配置缺失键时会自动回退 JAR 内置默认文案。
- 所有消息渲染均经由 `ComponentFormatter`，支持 MiniMessage 与传统颜色码，对普通文本内的 `{0}`/`{1}` 采用 Adventure `TagResolver` 嵌入以**完全阻断玩家输入注入 MiniMessage 标签**，并对 `<click:...>` 等标签属性内的参数自动转义。

---

## 3. 零泄漏热重载与动态命令启停

YEss 依托 YLib 的 `ModuleContext` 与 `CommandManager` 动态注销能力，实现真正的零泄漏运行时启停与热重载：

### 自动资源回收清单

当模块被停用（`/yess module disable <id>` 或关服）或 `onModuleEnable` 中途抛错回滚时，`ModuleContext` 按以下机制自动回收所有托管资源：

1. **动态命令树注销**：调用 `CommandManager#unregisterCommand(name)` 按插件实例身份从 Bukkit `CommandMap.knownCommands` 中精确移除主名、别名与命名空间前缀项（绝不误删其他插件的同名别名），并安全刷新玩家客户端补全树。
2. **事件监听器卸载**：自动对通过 `context.registerListener(...)` 注册的全部监听器调用 `HandlerList.unregisterAll`。
3. **调度任务取消**：取消所有托管的全局、区域、实体及异步任务；一次性任务执行完成后自动移出追踪集合，防止长期运行产生内存堆积。
4. **自定义清理回调（LIFO 逆序）**：
   - `EssModule` 自动向 `context.addCleanup(...)` 注册 `placeholders().unregisterByOwner(getId())`，确保该模块注册的全部精确/前缀 PAPI 变量零残留。
   - `subscribeCrossServer(...)` 与 `registerPreTeleportHook(...)` / `registerPostTeleportHook(...)` 均自动托管至 `context.trackCloseable(...)`，停用时自动退订并从传送管线移除。

### 复合模块的子功能动态热切换

对于包含 `features.*` 子开关的复合模块（`teleport`、`workbench`、`player-utility`、`flight`、`announcement`、`sign-ext`、`moderation`），修改 `modules/<id>.yml` 中的任意 `features.<subfeature>` 后，直接执行 `/yess reload <id>` 即可**实时注册新开启的子命令/监听/变量，并立即注销已关闭的子命令/监听/变量**，无需重启服务器。

### 原位写回 `config.yml`

执行 `/yess module enable <id>` 或 `/yess module disable <id>` 成功后，`YEssPlugin#persistModuleToggle` 会以正则精确替换 `config.yml` `modules:` 节下对应行的 `true`/`false`，**100% 保留原文件排版与中文注释（UTF-8 无 BOM）**。

> [!NOTE]
> 执行 `/yess reload`（全局重载）会重载 `config.yml`、核心语言文件、游玩时长刷新周期、全网在线心跳周期、根据 `config.yml` 中的 `modules:` 差量启停模块，并重载所有已启用模块。但更改 `storage.*`（数据库类型/连接地址）或 `cross-server.transport`（跨服传输模式）需要重启服务器生效。

---

## 4. Paper / Folia / Canvas 区域多线程安全模型

Folia 与 Canvas 将世界按独立区块区域（Region）拆分到不同线程池并行执行，直接跨区域操作实体或方块会触发线程断言崩溃。YEss 从核心基座到 20 个模块均遵守以下线程安全铁律：

| 线程上下文 | 调度 API | 允许的操作 |
| :--- | :--- | :--- |
| **异步线程（Async）** | `context.runAsync(...)`、`storage().supplyAsync(...)`、`storage().runAsync(...)` | SQLite / MySQL 全部读写与事务、Redis/跨服消息反序列化、心跳广播、过期票据与请求清理 |
| **玩家/实体区域线程（Entity）** | `context.runTask(player, ...)`、`context.runLater(player, ..., ticks)`、`context.runTimer(player, ...)` | 读写玩家位置/血量/饱食/药水/背包/GUI、开关飞行/发光/隐身、调用 `player.performCommand(...)`、执行读条预热倒计时 |
| **坐标区域线程（Region / Location）** | `context.runTask(location, ...)`、`scheduler().runTask(location, ...)` | 目标坐标方块读写、安全落点检测（`CrossServerTeleportService#findSafeLocationInChunk` 严格限定在同区块内扫描，绝不跨区块越界）、`/rtp` 异步加载区块后的列扫描 |
| **全局区域线程（Global）** | `context.runTask(...)` | 控制台派发命令（如 `[Command]` / `portal-region` 的 `COMMAND_CONSOLE`）、无实体关联的全局回调 |
| **异步传送（Async Teleport）** | `scheduler().teleportAsync(entity, location)` | 统一封装 Paper/Folia/Canvas 异步传送 `CompletableFuture<Boolean>`，实体退役或目标为空时安全返回 `false` |

**重要约定**：在所有异步数据库回调（`whenComplete` / `thenAccept`）与跨服消息回调（`subscribeCrossServer`）中，凡涉及 `Player`、`Entity`、`World`、`Block`、`Inventory` 或 `Bukkit.dispatchCommand`，均先切回目标实体线程、坐标区域线程或全局线程，并二次校验 `player.isOnline()` 与 `isEnabled()`。

---

## 5. 核心管理命令、权限与 PlaceholderAPI 变量

### 核心 `/yess` 命令与权限清单

权限声明位于 `src/main/resources/plugin.yml`：

| 权限节点 | 默认权限 | 说明 | 包含子权限 |
| :--- | :--- | :--- | :--- |
| `yess.admin` | `op` | YEss 核心管理员全权限（各模块 `hasPermission` 均自动放行） | `yess.reload`、`yess.status`、`yess.module.list`、`yess.module.info`、`yess.module.manage`、`yess.teleport.bypass.warmup`、`yess.teleport.bypass.cooldown` |
| `yess.reload` | `op` | 允许使用 `/yess reload [module]` 与 `/yess module reload <id>` | — |
| `yess.status` | `op` | 允许使用 `/yess version`（别名 `ver`）与 `/yess status` | — |
| `yess.module.list` | `op` | 允许使用 `/yess module` 与 `/yess module list`（别名 `mod`, `m`） | — |
| `yess.module.info` | `op` | 允许使用 `/yess module info <id>` | — |
| `yess.module.manage` | `op` | 允许使用 `/yess module enable <id>` 与 `/yess module disable <id>` | — |
| `yess.teleport.bypass.warmup` | `op` | 全局忽略核心传送管线及传送类模块的读条预热等待 | — |
| `yess.teleport.bypass.cooldown` | `op` | 全局忽略传送类模块的传送冷却时间 | — |

> [!TIP]
> `/yess` 根节点与 `/yess module` 中间节点不设硬性 `yess.admin` 门槛：管理员可按最小权限原则单独授予 `yess.status`、`yess.reload` 或 `yess.module.*` 中的任意子权限，拥有任意核心权限即可查看 `/yess help`。

### 核心内置 PlaceholderAPI 变量

扩展标识为 `yess`（`persist() = true`），以下 **8 个核心变量** 只要插件启动即始终可用（不依赖任何业务模块开关）：

| 占位符 | 返回值说明 | 示例输出 |
| :--- | :--- | :--- |
| `%yess_server_id%` | 当前节点 `config.yml` 配置的 `server-id` | `survival-1` |
| `%yess_online_network%` | 全网跨服实时在线玩家总数（单服模式下等于本服在线数） | `42` |
| `%yess_online_local%` | 本服在线玩家数 | `18` |
| `%yess_modules_enabled%` | 当前已启用的模块数量 | `6` |
| `%yess_modules_total%` | 已注册的模块总数（官方默认 `20`） | `20` |
| `%yess_playtime%` | 玩家累计游玩总秒数（含当前在线未落库的实时增量） | `54320` |
| `%yess_playtime_formatted%` | 格式化后的累计游玩时长（`Xd Xh Xm` 或 `Xs`） | `15h 5m` |
| `%yess_player_server%` | 玩家当前所在节点 `server-id`（离线时为空字符串） | `survival-1` |

> 各功能模块注册的专属占位符（如 `%yess_home_count%`、`%yess_tptoggle%`、`%yess_world_alias%`、`%yess_glow_status%`、`%yess_kit_cooldown_<name>%`、`%yess_afk%`、`%yess_flight_energy%`、`%yess_team_name%`、`%yess_nick%`、`%yess_vanish%` 等）仅在对应模块（及子开关）启用时生效，停用后立即注销。全量 36 个变量（8 核心 + 28 模块）清单见 [模块总索引](modules/README.md)。

### 核心通用传送管线配置（`config.yml` → `teleport`）

`spawn`、`home`、`warp`、`tpa`、`teleport`、`world` 与 `portal-region` 均共享核心 `config.yml` 的 `teleport:` 视觉与音效配置（修改后执行 `/yess reload` 即刻生效；若传送参数设置 `TeleportOptions.silent() = true` 则静默跳过倒计时视觉与全部音效）：

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `teleport.default-warmup-seconds` | Integer | `0` | 全局默认预热秒数（模块未覆写时使用；`yess.teleport.bypass.warmup` 跳过） |
| `teleport.cancel-on-move` | Boolean | `true` | 读条期间移动超过 `0.25` 格是否取消传送 |
| `teleport.cancel-on-damage` | Boolean | `true` | 读条期间受到伤害是否取消传送 |
| `teleport.safe-location-check` | Boolean | `true` | 是否默认启用同区块安全落点检查 |
| `teleport.warmup-display` | String | `"ACTION_BAR"` | 预热期间每秒倒计时视觉展示模式，支持 5 种模式：<br>• `ACTION_BAR`：动作栏显示（默认，使用 `teleport.warmup-tick`）<br>• `TITLE`：屏幕中央主标题 + 副标题（使用 `teleport.warmup-title` 与 `teleport.warmup-subtitle`）<br>• `SUBTITLE`：仅屏幕副标题（使用 `teleport.warmup-tick`）<br>• `CHAT`：聊天栏每秒推送（使用 `teleport.warmup-tick`）<br>• `NONE`：关闭每秒倒计时视觉刷新（仅保留开始/取消/完成文本） |
| `teleport.sounds.enabled` | Boolean | `true` | 传送管线与 TPA 互传请求音效总开关（所有音效均严格在玩家实体线程播放） |
| `teleport.sounds.warmup-tick` | Section | `block.note_block.banjo`<br>(`volume: 0.7`, `pitch: 1.0`) | 预热倒计时每秒提示音（支持点分资源键与旧式枚举名兼容，如 `BLOCK_NOTE_BLOCK_BANJO`；`sound` 留空静音） |
| `teleport.sounds.complete` | Section | `entity.enderman.teleport`<br>(`volume: 0.8`, `pitch: 1.0`) | 同服传送成功与跨服票据落地成功时播放 |
| `teleport.sounds.cancelled` | Section | `entity.item.break`<br>(`volume: 0.8`, `pitch: 0.9`) | 因移动、受伤或取消导致预热中断时播放（玩家离线上锁取消不触发） |
| `teleport.sounds.tpa-request` | Section | `entity.experience_orb.pickup`<br>(`volume: 0.8`, `pitch: 1.2`) | 玩家收到本地或跨服 `/tpa` / `/tpahere` 互传请求时播放（可在 `modules/tpa.yml` 单独覆盖） |

> 倒计时模板位于 `lang/messages_zh_CN.yml` / `lang/messages_en_US.yml` 的 `teleport.warmup-tick`、`teleport.warmup-title` 与 `teleport.warmup-subtitle`，均支持 `{0}` 剩余秒数占位符与 MiniMessage 富文本。

---

## 6. 开发者指南：如何新增自定义模块

新增一个规范模块仅需 4 步，完全零侵入其他模块：

### 第 1 步：编写模块类（继承 `EssModule`）

```java
package cn.yvmou.yess.module.example;

import cn.yvmou.ylib.command.tree.CommandNode;
import cn.yvmou.ylib.database.Database;
import cn.yvmou.ylib.module.ModuleContext;
import cn.yvmou.yess.YEssPlugin;
import cn.yvmou.yess.core.EssModule;
import org.jetbrains.annotations.NotNull;

public final class ExampleModule extends EssModule {

    public ExampleModule(@NotNull YEssPlugin plugin) {
        super(plugin, "example", "示例模块", "演示独立配置、建表、命令、PAPI 与跨服消息");
    }

    @Override
    protected void initSchema(@NotNull Database database) throws Exception {
        // 仅在首次启用时执行一次，{prefix} 自动替换为 storage.table-prefix
        migration().step(1, "Create example table",
                "CREATE TABLE IF NOT EXISTS `{prefix}example` (`player_uuid` VARCHAR(36) PRIMARY KEY, `val` TEXT NOT NULL)",
                "CREATE TABLE IF NOT EXISTS `{prefix}example` (`player_uuid` VARCHAR(36) NOT NULL, `val` TEXT NOT NULL, PRIMARY KEY (`player_uuid`)) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4"
        ).migrate(database);
    }

    @Override
    protected void onModuleEnable(@NotNull ModuleContext context) {
        // 1. 注册命令（模块停用自动动态注销）
        context.registerCommand(CommandNode.literal("hello")
                .description("示例命令")
                .permission("yess.example.use")
                .permissionDefault("true")
                .executes((sender, ctx) -> send(sender, "hello-world", serverId())));

        // 2. 注册 PAPI 变量 %yess_example_tag%（停用自动注销）
        registerPlaceholder("example_tag", player -> moduleConfig().getString("tag", "OK"));

        // 3. 订阅跨服动作（停用自动退订，回调在异步线程执行，操作玩家需切回实体线程）
        subscribeCrossServer("ping", msg -> {
            String from = msg.sourceServer();
            plugin().getLogger().info("收到来自 " + from + " 的示例跨服消息");
        });
    }

    @Override
    protected void onModuleReload() {
        // 调用前 moduleConfig() 已自动刷新，可在此同步子开关或缓存
    }

    @Override
    protected void onModuleDisable() {
        // 清理自定义内存缓存（托管命令/监听/任务/PAPI/订阅无需手动释放）
    }
}
```

### 第 2 步：提供独立默认配置模板

在 `src/main/resources/modules/example.yml` 创建 UTF-8 无 BOM 配置文件：

```yaml
tag: "OK"

messages:
  hello-world: "<green>你好！当前服务器节点：<aqua>{0}</aqua>"
```

### 第 3 步：注册模块与默认关闭声明

1. 在 `cn.yvmou.yess.core.ModuleIds` 添加模块常量并加入 `ModuleIds.ALL`。
2. 在对应的 `ModuleGroup`（如 `UtilityModuleGroup#registerModules`）中调用 `moduleManager.register(new ExampleModule(plugin))`。
3. 在 `src/main/resources/config.yml` 的 `modules:` 节下声明 `example: false`。

### 第 4 步：开发规范检查清单

- **全异步数据库访问**：所有 SQL 必须经由 `storage().supplyAsync(...)` / `storage().runAsync(...)` / `storage().supplyInTransactionAsync(...)` 执行，禁止阻塞主线程或区域线程。
- **双引擎 SQL 兼容**：Upsert 语句按 `storage().isMysql()` 区分 `ON DUPLICATE KEY UPDATE`（MySQL）与 `ON CONFLICT(...) DO UPDATE`（SQLite）；MySQL 的 `TEXT`/`BLOB` 列不可声明 `DEFAULT` 值；索引与主键严格控制 `utf8mb4` 键长。
- **Folia 线程边界**：异步回调或跨服回调中操作 `Player`/`Entity` 使用 `context.runTask(player, ...)`，操作方块使用 `context.runTask(location, ...)`，切勿直接调用 `Bukkit.getScheduler()`。
- **零泄漏托管**：所有命令、监听、任务、跨服订阅、传送钩子必须通过 `ModuleContext` 或 `EssModule` 托管方法注册，确保 `disableModule` 后无任何残留。
- **MockBukkit 集成测试**：可参考 `src/test/java/cn/yvmou/yess/CoreIntegrationTest.java` 使用 `YEssPlugin.TestOverrides` 注入测试调度器、SQLite 数据库或模拟跨服总线编写自动化单元测试。
