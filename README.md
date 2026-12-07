# YEss v2.0.0

**YEss** 是一款基于 **YLib** 构建的现代模块化、跨服、Paper / Folia / Canvas 区域多线程安全基础功能插件，覆盖传送、跨服多世界管理、便携容器、玩家实用工具、档案统计、跨服礼包、挂机防护、飞行能量系统、聊天私聊、公告、小队、昵称、交互木牌、区域传送门与轻量管理等 **20 个独立可选模块**。

> [!IMPORTANT]
> **核心设计理念 —— 默认全部关闭（Zero-Conflict by Default）**
> 首次安装启动时，全部 **20 个模块均默认为 `false`（关闭状态）**。未启用的模块**不会注册任何命令、事件监听器、定时任务、PlaceholderAPI 变量或跨服频道，也不会创建任何模块数据表**，彻底避免与 `HuskHomes`、`Worlds`、`Multiverse-Core`、`CarbonChat`、`SweetFlight`、`OpenInv`、`AFK`、`ESU` 等现有专项插件发生命令抢占或逻辑冲突。你可以像搭积木一样，仅按需开启自己需要的模块甚至单个子功能。

---

## 核心特性

- **20 个高内聚独立模块**：划分为传送组、实用工具组、社交通信组、管理与扩展组 4 大功能域；复合模块（`teleport`、`workbench`、`player-utility`、`flight`、`announcement`、`sign-ext`、`moderation`）额外支持子功能粒度开关 `features.*`。
- **零泄漏运行时动态启停与热重载**：执行 `/yess module enable|disable|reload <id>` 可在不停服的情况下动态启停单个模块并原位写回 `config.yml`（保留中文注释）；停用时由 `ModuleContext` 自动卸载该模块的命令树、事件监听、调度任务、PAPI 占位符、跨服订阅与传送钩子。
- **原生 Paper / Folia / Canvas 区域多线程安全与跨平台重生桥接**：全链路基于 YLib `UniversalScheduler` 调度（实体线程 / 坐标区域线程 / 全局线程 / 异步 IO 线程）与 `RespawnService` 三平台重生事件桥接（兼容 Paper、原版 Folia 兜底与 Canvas 异步重生事件），异步数据库回调与跨服消息处理均严格切回对应实体或区域线程，杜绝跨区域并发异常。
- **SQLite / MySQL 双存储无缝切换**：单服开箱即用 SQLite（`plugins/YEss/yess.db`），多服群组无缝切换 MySQL（连接池 + 公平并发信号量 + 借出超时保护）；各模块通过 `SchemaMigration` 按需建表与版本迁移。
- **4 种跨服通信传输模式**：内置 `none`（单服）、`redis`（纯 Java RESP2 Pub/Sub，零外部重型依赖，推荐）、`mysql_poll`（共享 MySQL 轮询事件表，无 Redis 降级方案）与 `plugin_message`（Velocity / BungeeCord `BungeeCord` Forward 转发通道），配合 `ProxyBridge` 实现全网在线追踪与跨服精确坐标落地。
- **独立模块配置与自包含 MiniMessage 消息**：每个模块首次启用时自动释放独立配置文件 `plugins/YEss/modules/<模块ID>.yml`，专属提示置于其 `messages:` 节点下，支持 MiniMessage 富文本、`<click>`/`<hover>` 交互按钮与参数防标签注入保护。

---

## 运行环境与快速安装

### 前置环境

| 项 | 要求 |
| :--- | :--- |
| 服务端核心 | **Paper / Folia / Canvas 1.21+**（`api-version: '1.21'`，`folia-supported: true`） |
| Java 版本 | **Java 21+**（源码构建使用 JDK 25 Toolchain，编译目标 `--release 21`） |
| 运行时库 | 由 `plugin.yml` 的 `libraries:` 自动拉取 `org.xerial:sqlite-jdbc:3.49.1.0` 与 `com.mysql:mysql-connector-j:9.2.0` |
| 可选软依赖 | `PlaceholderAPI`（启用 `%yess_*%` 占位符扩展）、`Vault`（`chat` 识别主权限组与 `flight` 金币购能）、`Dominion`（`flight` 领地免费飞行）、`CraftEngine`（`flight` 自定义道具充能） |
| 跨服代理（可选） | Velocity（开启 Modern Forwarding 或 BungeeCord 兼容）/ BungeeCord |

### 快速安装步骤

1. 将构建产物 `YEss-2.0.0.jar` 放入服务端 `plugins/` 目录并启动服务器。
2. 插件会自动生成核心配置 `plugins/YEss/config.yml`、核心语言文件 `plugins/YEss/lang/messages_zh_CN.yml` / `messages_en_US.yml` 以及默认数据库 `plugins/YEss/yess.db`。
3. 此时 20 个模块均为关闭状态，可执行 `/yess status` 检查运行状态，或执行 `/yess module list` 查看全部模块。
4. 按需启用模块（任选一种方式）：
   - **在线热启用（推荐）**：执行 `/yess module enable <模块ID>`（例如 `/yess module enable workbench`），插件会立即建表、释放 `plugins/YEss/modules/<模块ID>.yml`、注册命令与监听，并自动更新 `config.yml`。
   - **修改配置后重载**：编辑 `plugins/YEss/config.yml` 将 `modules.<模块ID>` 改为 `true`，然后执行 `/yess reload`。
5. 如需多服同步，请参考 [存储与跨服部署指南](docs/storage-and-cross-server.md) 配置 `server-id`、MySQL 与跨服传输模式。

---

## YLib 版本与构建溯源

YEss 基于自研基础框架 **[YLib](https://github.com/yvmouX/YLib)** 构建，并通过 Gradle ShadowJar 将 `cn.yvmou.ylib` 重定位至 `cn.yvmou.yess.lib.ylib`（不打包 `net/kyori/**` 与 JDBC 驱动），避免与同服其他插件冲突。

| 溯源字段 | 当前构建值 |
| :--- | :--- |
| YLib 仓库 | `https://github.com/yvmouX/YLib` |
| YLib 版本 | `1.0.0-beta10` |
| YLib 分支 | `main` |
| YLib Commit | `a1172c8b1a5e9815a3d5cb4d285972c0a1b7c804`（简写 `a1172c8`） |
| 附带补丁 | `none`（所有框架增强与修复均已直接合入本地 YLib `main` 分支） |
| JAR 内溯源标记 | `META-INF/ylib-version.properties`、`META-INF/MANIFEST.MF`、`plugin.yml` |

运行 `/yess version` 可在游戏内或控制台实时查看当前 JAR 内嵌的 YLib 版本与 Commit 摘要。

### 从源码构建

```powershell
# 在 custom_plugin/YEss 目录执行（需确保本地 Maven 仓库已发布对应版本 YLib）
./gradlew clean test shadowJar
```

构建产物位于 `build/libs/YEss-2.0.0.jar`。

---

## 核心 `/yess` 命令速查

核心管理命令 `/yess` 始终注册（不受 20 个业务模块开关影响），所有子命令均支持智能 Tab 补全。

| 命令 | 别名 | 说明 | 所需权限 | 默认权限 |
| :--- | :--- | :--- | :--- | :--- |
| `/yess` / `/yess help` | — | 查看 YEss 核心管理帮助 | 任意核心权限（`yess.admin` / `yess.status` / `yess.reload` / `yess.module.*`） | `op` |
| `/yess version` | `/yess ver` | 查看 YEss 版本、YLib 溯源摘要与当前 `server-id` | `yess.status` | `op` |
| `/yess status` | — | 查看节点标识、服务端核心类型、存储引擎、跨服总线、全网在线人数与模块启停计数 | `yess.status` | `op` |
| `/yess reload` | — | 重载 `config.yml`、核心语言文件、定时任务及所有已启用模块 | `yess.reload` | `op` |
| `/yess reload <module>` | — | 热重载指定已启用模块的配置与子功能状态 | `yess.reload` | `op` |
| `/yess module` / `/yess module list` | `mod`, `m` | 列出全部 20 个模块及其启停状态 | `yess.module.list` | `op` |
| `/yess module info <id>` | `mod`, `m` | 查看模块名称、状态、简介、配置文件路径、已注册命令、监听器/任务数及异常信息 | `yess.module.info` | `op` |
| `/yess module enable <id>` | `mod`, `m` | 运行时热启用指定模块并自动写回 `config.yml` | `yess.module.manage` | `op` |
| `/yess module disable <id>` | `mod`, `m` | 运行时热停用指定模块（自动回收所有资源）并写回 `config.yml` | `yess.module.manage` | `op` |
| `/yess module reload <id>` | `mod`, `m` | 热重载指定已启用模块（等价于 `/yess reload <id>`） | `yess.reload` | `op` |

> [!TIP]
> `yess.admin`（默认 `op`）为超级管理员聚合节点，自动包含全部核心权限与所有模块的 `hasPermission(...)` 放行，并包含传送绕过权限 `yess.teleport.bypass.warmup` 与 `yess.teleport.bypass.cooldown`。

---

## 全部 20 个模块导航

所有模块默认均为 `false`（关闭）。点击模块 ID 查看对应独立详尽文档，或前往 [模块总索引与共存搭配指南](docs/modules/README.md) 查看完整能力矩阵。

| 功能域 | 模块 ID | 模块名称 | 核心功能概要 | 独立文档 |
| :--- | :--- | :--- | :--- | :--- |
| 传送组 | `spawn` | 主城与重生点 | 全局跨服/本服主城、首登与死亡重生回城（`/setspawn` `/spawn`） | [spawn.md](docs/modules/spawn.md) |
| 传送组 | `home` | 玩家之家 | 跨服家园、动态权限上限、世界黑名单、点击直传（`/sethome` `/home` `/delhome` `/homes`） | [home.md](docs/modules/home.md) |
| 传送组 | `warp` | 公共地标 | 跨服公共地标、多词描述、可选独立地标权限（`/setwarp` `/warp` `/delwarp` `/warps`） | [warp.md](docs/modules/warp.md) |
| 传送组 | `tpa` | 传送请求 | 全网跨服互传请求、可点击接受/拒绝按钮、请求提示音与免打扰开关（`/tpa` `/tpahere` `/tpaccept` `/tpdeny` `/tptoggle` + `%yess_tptoggle%`） | [tpa.md](docs/modules/tpa.md) |
| 传送组 | `teleport` | 通用传送工具 | 6 子开关：跨服 `/tp` `/tphere`、`/tppos`、`/top`、跨服 `/back`、异步安全 `/rtp` | [teleport.md](docs/modules/teleport.md) |
| 传送组 | `world` | 世界管理 | 本服与跨服世界传送、精准上次位置记忆、独立世界出生点、进出动作链、单世界规则与分页 GUI（`/world` `/worlds`） | [world.md](docs/modules/world.md) |
| 实用工具组 | `workbench` | 便携工作站与容器 | 10 子开关：`/craft` `/ec` `/anvil` `/smithing` `/grindstone` `/loom` `/stonecutter` `/cartography` `/trash` + 防刷手持潜影盒直开 | [workbench.md](docs/modules/workbench.md) |
| 实用工具组 | `player-utility` | 玩家便利工具 | 15 子开关：`/glow` `/nv` `/hat` `/heal` `/feed` `/fly` `/god` `/speed` `/repair` `/clear` `/suicide` `/ptime` `/pweather` `/ping` `/near` | [player-utility.md](docs/modules/player-utility.md) |
| 实用工具组 | `player-info` | 玩家档案与在线列表 | 离线档案 `/seen`、跨服实时状态 `/whois`、按服分组 `/list`、游玩时长排行 `/playtime` | [player-info.md](docs/modules/player-info.md) |
| 实用工具组 | `kit` | 跨服礼包系统 | 数据库共享礼包、事务原子防重领与冷却、预览/编辑 GUI、首次入服自动发礼包（`/kit` `/gift`） | [kit.md](docs/modules/kit.md) |
| 实用工具组 | `afk` | 挂机检测与状态 | 自动/手动 `/afk`、免伤/免仇恨/防推动保护、可选超时踢出、跨服状态同步 | [afk.md](docs/modules/afk.md) |
| 实用工具组 | `flight` | 飞行能量系统 | 3 子开关：双池飞行能量、每日重置/自然恢复、Dominion 领地免费飞、CraftEngine/原版充能、Vault 购能、战斗中断与高空防摔（`/flight` 及可选 `/fly`） | [flight.md](docs/modules/flight.md) |
| 社交通信组 | `chat` | 聊天频道与格式 | MiniMessage 聊天格式、Vault 组格式、敏感词过滤、冷却、`@提及`、跨服公屏与 `/clearchat` | [chat.md](docs/modules/chat.md) |
| 社交通信组 | `private-message` | 跨服私聊与屏蔽 | 全网跨服 `/msg` `/r`、离线屏蔽 `/ignore` `/ignorelist`、拒收 `/msgtoggle`、监控 `/socialspy` | [private-message.md](docs/modules/private-message.md) |
| 社交通信组 | `announcement` | 定时公告与广播 | 4 子开关：定时轮播（Chat/ActionBar/Title/BossBar）、跨服 `/broadcast`、入服欢迎 `/motd` `/rules`、自定义进退服消息 | [announcement.md](docs/modules/announcement.md) |
| 社交通信组 | `team` | 跨服小队系统 | UUID 跨服小队 `/team`、小队聊天 `/tc`、全向队内免伤（直击/投射物/宠物/药水） | [team.md](docs/modules/team.md) |
| 管理与扩展组 | `nick` | 跨服昵称 | 跨服昵称 `/nick` 与真名反查 `/realname`、防冒充/防重名与安全样式子集校验 | [nick.md](docs/modules/nick.md) |
| 管理与扩展组 | `sign-ext` | 木牌扩展 | 10 子开关：彩色/MiniMessage 木牌 + 8 种零耦合交互木牌（`[Warp]`/`[Kit]`/`[Spawn]`/`[Heal]`/`[Feed]`/`[Trash]`/`[Command]`/`[Server]`） | [sign-ext.md](docs/modules/sign-ext.md) |
| 管理与扩展组 | `portal-region` | 区域与维度传送门 | 高性能 AABB 多区域触发门（切服/命令/传送）+ 分世界禁用下界门/末地门/折跃门 | [portal-region.md](docs/modules/portal-region.md) |
| 管理与扩展组 | `moderation` | 轻量管理与巡查 | 8 子开关：跨服踢/封/禁言/警告/历史、`/freeze`、`/gm`、`/vanish`、`/invsee` `/ecsee`、`/staffchat`、`/sudo` | [moderation.md](docs/modules/moderation.md) |

---

## 文档索引

| 文档 | 内容说明 |
| :--- | :--- |
| [架构与开发者指南](docs/architecture.md) | 整体架构、`EssModule`/`ModuleContext` 生命周期、零泄漏热重载、Folia/Canvas 线程模型、核心命令/权限/PAPI 及新增自定义模块指南 |
| [存储与跨服部署指南](docs/storage-and-cross-server.md) | SQLite & MySQL 双引擎配置、全量表结构总览、4 种跨服传输模式对比、Velocity/BungeeCord 代理配置、跨服传送管线与集群排查清单 |
| [模块总索引与共存指南](docs/modules/README.md) | 20 个模块完整能力矩阵表（存储/跨服/PAPI/子开关速查）及与常见插件共存的按需组合推荐 |
