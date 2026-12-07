# YEss 模块总索引与插件共存指南

> 返回总览：[README.md](../../README.md) | 架构与开发：[architecture.md](../architecture.md) | 存储与跨服：[storage-and-cross-server.md](../storage-and-cross-server.md)

YEss v2.0.0 共提供 **20 个独立可选模块**，按 4 大功能域分组注册（传送组 6 个、实用工具组 6 个、社交通信组 4 个、管理与扩展组 4 个）。**所有模块在默认配置中均为 `false`（关闭状态）**，关闭时零命令注册、零监听开销、零数据库建表、零 PAPI 污染。

---

## 1. 如何启用与管理模块

- **方式一（在线热启用，推荐）**：
  ```text
  /yess module enable <模块ID>
  ```
  立即建表（如有）、释放 `plugins/YEss/modules/<模块ID>.yml`、注册命令/监听/变量并自动写回 `config.yml`。
- **方式二（手动编辑配置）**：
  在 `plugins/YEss/config.yml` 的 `modules:` 节点下将对应 `<模块ID>` 设为 `true`，执行 `/yess reload`。
- **查看与热重载**：
  - `/yess module list`：查看全部 20 个模块当前状态。
  - `/yess module info <模块ID>`：查看该模块已注册的命令、配置文件路径与运行统计。
  - `/yess reload <模块ID>`：修改 `modules/<模块ID>.yml`（含 `features.*` 子开关）后实时生效。

---

## 2. 全部 20 个模块能力总矩阵

### 第一组：传送与位置组（`TeleportModuleGroup`）

> 传送组 6 个模块共享核心 `config.yml` 中 `teleport.warmup-display`（支持 `ACTION_BAR` / `TITLE` / `SUBTITLE` / `CHAT` / `NONE` 五种每秒倒计时视觉模式）与 `teleport.sounds.*`（`warmup-tick` / `complete` / `cancelled` / `tpa-request` 全套音效）。

| 模块 ID | 中文名 | 子开关 | 核心命令 | 独立数据表 / KV | 跨服同步能力 | PlaceholderAPI 变量 | 文档 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `spawn` | 主城与重生点 | — | `/setspawn` `/spawn` | `{prefix}spawns`<br>`player_kv(spawn)` | 全局跨服主城、缓存同步、跨服拉回主城 | 无（可用核心变量） | [spawn.md](spawn.md) |
| `home` | 玩家之家 | — | `/sethome` `/home` `/delhome` `/homes` | `{prefix}homes` | 跨服直传回家、缓存跨服失效同步 | `%yess_home_count%`<br>`%yess_home_max%` | [home.md](home.md) |
| `warp` | 公共地标 | — | `/setwarp` `/warp` `/delwarp` `/warps` | `{prefix}warps` | 跨服直传地标、增删同步、跨服拉送他人 | 无（可用核心变量） | [warp.md](warp.md) |
| `tpa` | 传送请求 | — | `/tpa` `/tpahere` `/tpaccept` `/tpdeny` `/tptoggle` | `player_kv(tpa)` | 全网跨服发起/点击接受/拒绝、跨服免打扰同步 | `%yess_tptoggle%` | [tpa.md](tpa.md) |
| `teleport` | 通用传送工具 | 6 项 `features.*` | `/tp` `/tphere` `/tppos` `/top` `/back` `/rtp` | `{prefix}back_locations` | 跨服 `/tp` `/tphere`、跨服 `/back` 同步 | 无（可用核心变量） | [teleport.md](teleport.md) |
| `world` | 世界管理 | — | `/world`（`wtp`）<br>`/worlds`（`worldlist`） | `{prefix}world_last_locations`<br>`{prefix}world_spawns`<br>`{prefix}world_visits` | 全网世界目录同步、跨服世界传送与上次位置记忆、独立出生点同步、跨服拉送与冷启动按需解析 | `%yess_world_alias%`<br>`%yess_world_players_<target>%`<br>`%yess_world_has_lastpos_<target>%` | [world.md](world.md) |

### 第二组：实用工具组（`UtilityModuleGroup`）

| 模块 ID | 中文名 | 子开关 | 核心命令 | 独立数据表 / KV | 跨服同步能力 | PlaceholderAPI 变量 | 文档 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `workbench` | 便携工作站与容器 | 10 项 `features.*` | `/craft` `/ec` `/anvil` `/smithing` `/grindstone` `/loom` `/stonecutter` `/cartography` `/trash` + 潜影盒直开 | 无 | 无（纯本地容器） | 无（可用核心变量） | [workbench.md](workbench.md) |
| `player-utility` | 玩家便利工具 | 15 项 `features.*` | `/glow` `/nv` `/hat` `/heal` `/feed` `/fly` `/god` `/speed` `/repair` `/clear` `/suicide` `/ptime` `/pweather` `/ping` `/near` | `player_kv(player-utility)` | `glow`/`nv`/`fly`/`god` 跨服实时同步与登录恢复 | `%yess_glow_status%`<br>`%yess_nv_status%`<br>`%yess_fly_status%`<br>`%yess_god_status%` | [player-utility.md](player-utility.md) |
| `player-info` | 玩家档案与在线列表 | — | `/seen` `/whois` `/list` `/playtime` | 只读核心 `{prefix}players` 与 `player_kv` | 全网在线分组 `/list`、跨服实时状态 `/whois` | 无（核心内置 `%yess_playtime*` / `%yess_online_*%`） | [player-info.md](player-info.md) |
| `kit` | 跨服礼包系统 | — | `/kit`（别名 `/gift`） | `{prefix}kits`<br>`{prefix}kit_claims` | 数据库全网共享、事务原子防重领、编辑广播刷新 | `%yess_kit_cooldown_<name>%` | [kit.md](kit.md) |
| `afk` | 挂机检测与状态 | — | `/afk` | 无 | 跨服挂机状态广播与缓存同步 | `%yess_afk%`<br>`%yess_afk_tag%` | [afk.md](afk.md) |
| `flight` | 飞行能量系统 | 3 项 `features.*`（`fly-shortcut` 默认关） | `/flight`（`fe`, `flyenergy`）<br>可选 `/fly` | `{prefix}flight_energy` | 双池能量跨服同步（`updatedAt` 防回滚 + 15s 缓冲）、切服前即时落盘、跨服强制切换与远端管理修改转发 | `%yess_flight_energy%`<br>`%yess_flight_daily%`<br>`%yess_flight_extra%`<br>`%yess_flight_max%`<br>`%yess_flight_formatted%`<br>`%yess_flight_percent%`<br>`%yess_flight_status%` | [flight.md](flight.md) |

### 第三组：社交通信组（`SocialModuleGroup`）

| 模块 ID | 中文名 | 子开关 | 核心命令 | 独立数据表 / KV | 跨服同步能力 | PlaceholderAPI 变量 | 文档 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `chat` | 聊天频道与格式 | 多节独立开关 | `/clearchat`（`cc`） | 无 | 跨服公屏、跨服 `@提及`、跨服清屏 `-g` | 无（模板支持 PAPI） | [chat.md](chat.md) |
| `private-message` | 跨服私聊与屏蔽 | — | `/msg` `/r` `/ignore` `/ignorelist` `/msgtoggle` `/socialspy` | `{prefix}ignores`<br>`player_kv(private-message)` | 全网跨服私聊/回复、屏蔽与拒收跨服同步、跨服 SocialSpy | `%yess_msg_toggle%` | [private-message.md](private-message.md) |
| `announcement` | 定时公告与广播 | 4 节独立开关 | `/announce` `/broadcast` `/motd` `/rules` | `player_kv(announcement)` | 跨服广播、手动跨服公告 `-g`、开关同步 | `%yess_announce_enabled%` | [announcement.md](announcement.md) |
| `team` | 跨服小队系统 | — | `/team`（`party`）`/tc` | `{prefix}teams`<br>`{prefix}team_members` | 全网跨服组队/邀请/管理、跨服小队聊天 | `%yess_team_name%`<br>`%yess_team_role%`<br>`%yess_team_size%` | [team.md](team.md) |

### 第四组：管理与扩展组（`AdminModuleGroup`）

| 模块 ID | 中文名 | 子开关 | 核心命令 | 独立数据表 / KV | 跨服同步能力 | PlaceholderAPI 变量 | 文档 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `nick` | 跨服昵称 | — | `/nick` `/realname` | `player_kv(nick)` | 全网昵称同步、清除同步与全网真名反查 | `%yess_nick%`<br>`%yess_nick_plain%` | [nick.md](nick.md) |
| `sign-ext` | 木牌扩展 | 10 项 `features.*` | 无（木牌编辑与右键交互） | 无 | `[Server]` 交互木牌直连跨服代理切服 | 无（可用核心变量） | [sign-ext.md](sign-ext.md) |
| `portal-region` | 区域与维度传送门 | `vanilla-portals.enabled` + 每区域开关 | 无（配置驱动区域监听） | 无 | `SERVER` 切服与 `TELEPORT` 跨服精确坐标落地 | 无（可用核心变量） | [portal-region.md](portal-region.md) |
| `moderation` | 轻量管理与巡查 | 8 项 `features.*`（`inventory-inspect` 默认关） | `/kick` `/ban` `/tempban` `/unban` `/warn` `/history` `/mute` `/unmute` `/freeze` `/gm` `/vanish` `/invsee` `/ecsee` `/staffchat` `/sudo` | `{prefix}punishments`<br>`player_kv(moderation)` | 跨服即刻踢/封/禁言/警告/冻结/隐身/管理频道/Sudo | `%yess_vanish%` | [moderation.md](moderation.md) |

---

## 3. 与常见专项插件共存的推荐组合方案

YEss 的「默认全关闭 + 模块级隔离 + 复合模块子开关」专为已有成熟生态的生存/RPG/群组服打造。以下为常见共存场景的推荐配置：

### 场景 A：已有 `HuskHomes` + `CarbonChat` + `AFK` + `SweetFlight` + `OpenInv` + `ESU`

若你的服务器已安装上述专项插件，仅希望用 YEss 补齐**便携工作站、发光/夜视/实用便利、跨服礼包、跨服小队、木牌扩展、区域传送门与档案统计**，推荐配置如下：

1. **`config.yml` 开启模块**：
   - **保持关闭（避让专项插件）**：`spawn`、`home`、`warp`、`tpa`（由 HuskHomes 负责）、`chat`、`private-message`（由 CarbonChat 负责）、`afk`（由专业 AFK 插件负责）、`flight`（若继续保留 `SweetFlight` 则保持 `false`；若准备用 YEss `flight` 替代 `SweetFlight`，可卸载 `SweetFlight` 后开启 `flight` 并将 `modules/flight.yml` 的 `features.fly-shortcut` 设为 `true`）；若已使用 `Worlds` 独占 `/world` 命令可保持 `world: false`（或通过根目录 `commands.yml` 分流别名）。
   - **推荐开启**：`workbench`、`player-utility`、`player-info`、`kit`、`team`、`sign-ext`、`portal-region`、`world`（与 `Multiverse-Core` 无主命令冲突，适合补齐跨服世界传送、精准上次位置记忆、动作链与箱子 GUI）、`announcement`（按需）、`moderation`（按需）。
2. **关键复合模块子开关微调**：
   - `modules/player-utility.yml`：将 `features.fly: false`（完全避让 `SweetFlight` 或 YEss `flight` 飞行能量体系，避免两套 `/fly` 抢占状态），其余 `/glow` `/nv` `/hat` `/heal` `/feed` `/repair` 等保留 `true`。
   - `modules/workbench.yml`：若 `OpenInv` 已接管 `/ec` 查看他人末影箱，可将 `features.enderchest: false`（或保留 `features.enderchest: true` 并设 `enderchest.others-mode: OPEN_FOR_TARGET`），同时畅享 `/craft` `/anvil` `/smithing` `/trash` 与手持潜影盒直开。
   - `modules/teleport.yml`（如只需 `/rtp` 或 `/top`）：将 `features.tp` / `tphere` / `tppos` / `back` 设为 `false`，仅开启 `features.rtp: true`、`features.top: true`。
   - `modules/moderation.yml`（如开启管理模块）：`features.inventory-inspect` 默认已为 `false`（天然避让 `OpenInv`）；若已有专业封禁插件（如 LiteBans），将 `features.punishments: false`、`features.mute: false`，仅保留 `freeze`、`vanish`、`staff-chat`、`gm` 等轻量巡查功能。
   - `modules/announcement.yml`：`event-messages.enabled` 默认已为 `false`（天然避让 ESU 或其他进退服消息插件）。

### 场景 B：全新轻量化单服或中小型多服群组（一站式 EssentialsX 现代替代）

无需堆叠十几个重型插件，仅安装 **YEss + LuckPerms + PlaceholderAPI** 即可开箱构建完整生存/多服生态：

- **传送体系**：开启 `spawn`、`home`、`warp`、`tpa`、`teleport`、`world`。
- **基础生存与运营**：开启 `workbench`、`player-utility`、`player-info`、`kit`、`afk`、`flight`（推荐同时在 `modules/player-utility.yml` 设 `features.fly: false` 并在 `modules/flight.yml` 设 `features.fly-shortcut: true` 由飞行能量模块统一接管 `/fly`）、`sign-ext`、`portal-region`。
- **社交与管理**：开启 `chat`、`private-message`、`announcement`、`team`、`nick`、`moderation`。

### 场景 C：大厅服（Lobby）极简配置

大厅服无需加载生存与背包类模块，推荐仅启用：
- `spawn`（设置 `join.enabled: true`，每次入服自动回大厅出生点）
- `portal-region`（配置区域传送门 `action: SERVER` 走入即切服，并禁用下界/末地门）
- `announcement`（配置大厅欢迎 Title、MOTD 与定时轮播公告）
- `chat`（可选，开启跨服公屏同步）

---

## 4. 全量 PlaceholderAPI 变量速查（共 36 个：8 核心 + 28 模块）

| 占位符 | 注册来源 | 生效条件 | 返回值示例 |
| :--- | :--- | :--- | :--- |
| `%yess_server_id%` | 核心基座 | 始终生效 | `survival-1` |
| `%yess_online_network%` | 核心基座 | 始终生效 | `42` |
| `%yess_online_local%` | 核心基座 | 始终生效 | `18` |
| `%yess_modules_enabled%` | 核心基座 | 始终生效 | `6` |
| `%yess_modules_total%` | 核心基座 | 始终生效 | `20` |
| `%yess_playtime%` | 核心基座 | 始终生效 | `54320` |
| `%yess_playtime_formatted%` | 核心基座 | 始终生效 | `15h 5m` |
| `%yess_player_server%` | 核心基座 | 始终生效 | `survival-1` |
| `%yess_home_count%` | `home` | `home` 启用 | `2` |
| `%yess_home_max%` | `home` | `home` 启用 | `5` 或 `∞` |
| `%yess_tptoggle%` | `tpa` | `tpa` 启用 | `true`（屏蔽）/ `false`（允许），可在 `tpa.yml` 自定义 |
| `%yess_world_alias%` | `world` | `world` 启用 | `<green>主世界`（当前所在世界显示名） |
| `%yess_world_players_<target>%` | `world` | `world` 启用 | `12` 或 `0`（支持本服/别名/`server:world`/远端别名） |
| `%yess_world_has_lastpos_<target>%` | `world` | `world` 启用 | `true` / `false`（可在 `world.yml` 自定义） |
| `%yess_glow_status%` | `player-utility` | `player-utility` 且 `features.glow=true` | `on` / `off` |
| `%yess_nv_status%` | `player-utility` | `player-utility` 且 `features.night-vision=true` | `on` / `off` |
| `%yess_fly_status%` | `player-utility` | `player-utility` 且 `features.fly=true` | `on` / `off` |
| `%yess_god_status%` | `player-utility` | `player-utility` 且 `features.god=true` | `on` / `off` |
| `%yess_kit_cooldown_<name>%` | `kit` | `kit` 启用 | 剩余冷却秒数或 `0` |
| `%yess_afk%` | `afk` | `afk` 启用 | `true` / `false` |
| `%yess_afk_tag%` | `afk` | `afk` 启用 | `[AFK]` 或空串 |
| `%yess_flight_energy%` | `flight` | `flight` 启用 | `900` 或 `无限`（剩余总能量秒数） |
| `%yess_flight_daily%` | `flight` | `flight` 启用 | `300` 或 `无限`（每日基础池余量） |
| `%yess_flight_extra%` | `flight` | `flight` 启用 | `600`（永久额外储存池余量） |
| `%yess_flight_max%` | `flight` | `flight` 启用 | `3600` 或 `无限`（当前权限组每日上限） |
| `%yess_flight_formatted%` | `flight` | `flight` 启用 | `29分45秒` / `1小时5分` / `无限` |
| `%yess_flight_percent%` | `flight` | `flight` 启用 | `85` / `100`（占基础上限百分比 `0~100`） |
| `%yess_flight_status%` | `flight` | `flight` 启用 | `on` / `off` / `free` / `infinite` |
| `%yess_msg_toggle%` | `private-message` | `private-message` 启用 | `on` / `off` |
| `%yess_announce_enabled%` | `announcement` | `announcement` 且 `scheduler.enabled=true` | `on` / `off` |
| `%yess_team_name%` | `team` | `team` 启用 | 小队名或配置缺省值 |
| `%yess_team_role%` | `team` | `team` 启用 | 队长/队员文案或空串 |
| `%yess_team_size%` | `team` | `team` 启用 | `3` 或 `0` |
| `%yess_nick%` | `nick` | `nick` 启用 | 带前缀样式的昵称或真名 |
| `%yess_nick_plain%` | `nick` | `nick` 启用 | 纯文本昵称或真名 |
| `%yess_vanish%` | `moderation` | `moderation` 且 `features.vanish=true` | `true` / `false` |
