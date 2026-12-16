# `world` — 跨服多世界管理模块

> 返回总览：[README.md](../../README.md) | 模块索引：[modules/README.md](README.md) | 存储与跨服：[storage-and-cross-server.md](../storage-and-cross-server.md)

---

## 1. 模块概览

- **模块 ID**：`world`（所属功能组：`TeleportModuleGroup`）
- **默认状态**：**默认关闭（`enabled: false`）**
- **配置文件**：`plugins/YEss/modules/world.yml`
- **核心能力全景**：
  - **本服与群组跨服世界传送**：支持通过 `<世界名>`、友好别名或 `<server>:<world_or_alias>` 在单服多世界或多服群组间自由穿梭；无缝接入核心 `CrossServerTeleportService` 安全传送管线，支持预热读条、移动/受伤打断、同区块安全落点检测、独立冷却及管理员跨服拉送他人。
  - **精准记忆每个世界离开位置**：玩家离开任意允许记录的世界（跨世界传送、跨服切服、离线退出或模块热停用）时自动异步持久化精准坐标与朝向；下次使用 `/world <目标>` 默认回到上次离开位置，附带 `--spawn` 或使用 `/world spawn` 则强制回到世界出生点。支持全局不记录黑名单 `last-location-blacklist` 与单世界开关 `remember-last-location`。
  - **独立世界出生点与跨服同步**：管理员可通过 `/world setspawn` 为每个世界设定高精度独立出生点（支持 `yaw`/`pitch`），写入 `{prefix}world_spawns` 并即时广播至全网所有子服，可选同步更新原版 `World#setSpawnLocation`。
  - **进入 / 首次进入 / 离开世界动作链**：支持按世界独立配置 `on-enter`、`on-first-enter` 与 `on-leave` 动作链，内置 `[delay:<ticks>]`、`[console]`、`[player]`、`[message]`、`[actionbar]`、`[title]`、`[sound]` 全部语法与变量/PAPI 展开，100% 遵循 Paper / Folia / Canvas 线程模型；其中 `on-first-enter` 通过 `{prefix}world_visits` 实现全网原子去重。
  - **精细单世界规则控制**：按世界覆盖准入权限（`require-permission`）、强制游戏模式（`forced-gamemode`）、飞行控制（`allow-fly`）、鞘翅滑翔控制（`allow-elytra`，同步拦截 `EntityToggleGlideEvent` 起飞、`PlayerElytraBoostEvent` 烟花推进且不消耗烟花，并在空中切入/重连/热重载强制收翼时给予 3 秒缓降防摔）、禁 PvP（`pvp: false`，完整覆盖近战、投射物、有害喷溅药水、滞留药水云 `AreaEffectCloudApplyEvent`、火焰弓/火焰附加点燃 `EntityCombustByEntityEvent`、点燃 TNT、唤魔者尖牙、闪电及可选驯服宠物）、禁全部伤害（`disable-damage`，含防着火 `EntityCombustEvent` 与滞留有害药水云）、禁饥饿消耗（`disable-hunger`）与禁用命令（`blocked-commands`，支持多词子命令、自动折叠连续空白并拦截 `plugin:cmd` 命名空间绕过）。
  - **全网目录同步与可视化分页 GUI 菜单**：自动定时向群组广播本服世界清单（名称、别名、简介、图标、维度、出生点、在线人数与可见性）；玩家可通过 `/world gui`（或开启 `gui.open-on-worlds-command: true` 后使用 `/worlds`）打开自动分页箱子导航菜单——**左键点击传送至上次位置，右键点击强制前往世界出生点**。
- **与 `Worlds` / `Multiverse-Core` 共存建议**：
  - **默认零冲突**：只要 `config.yml` 中 `modules.world` 保持 `false`，YEss 不会注册 `/world`、`/worlds` 或任何事件监听器与数据表。
  - **与 `Multiverse-Core` 共存**：`Multiverse-Core` 使用 `/mv`、`/mvtp` 作为主命令，与 YEss `world` 的 `/world`（别名 `/wtp`）和 `/worlds`（别名 `/worldlist`）**无主命令冲突**。推荐由 `Multiverse-Core` 负责创建、导入与卸载世界，由 YEss `world` 统一接管玩家跨服世界传送、精准上次位置记忆、动作链与可视化 GUI 菜单。
  - **与 `Worlds` 等同样占用 `/world` / `/worlds` 的插件共存**：若同服安装了占用 `/world` 命令的世界管理插件，可在服务端根目录 `commands.yml` 的 `aliases:` 中显式分配命令路由，或改用 YEss 自带的别名 `/wtp`、`/worldlist` 与命名空间 `/yess:world`、`/yess:worlds`：
    ```yaml
    # 服务端根目录 commands.yml 示例：保留 Worlds 插件接管 /world，将 YEss 映射至 /wgo 与 /wgui
    aliases:
      world:
        - "worlds:world $1-"
      wgo:
        - "yess:world $1-"
      wgui:
        - "yess:world gui"
    ```

---

## 2. 快速启用

### 方式一：在线热启用（推荐）

```text
/yess module enable world
```

执行后插件会自动完成以下初始化，无需重启服务器：
1. 通过 `SchemaMigration`（命名空间 `yess:world`）按需创建 `{prefix}world_last_locations`、`{prefix}world_spawns` 与 `{prefix}world_visits` 三张表；
2. 释放默认配置文件 `plugins/YEss/modules/world.yml`；
3. 注册 `/world`（`/wtp`）、`/worlds`（`/worldlist`）命令、事件监听器、3 个 PlaceholderAPI 占位符与 `mod:world` 跨服订阅；
4. 立即广播本服世界目录并请求远端节点目录，同时原位写回 `config.yml` 将 `modules.world` 更新为 `true`。

### 方式二：修改 `config.yml`

编辑 `plugins/YEss/config.yml`：

```yaml
modules:
  world: true
```

保存后执行 `/yess reload` 激活模块。后续修改 `plugins/YEss/modules/world.yml` 后，仅需执行：

```text
/yess reload world
```

即可立即热刷新世界规则、别名映射、GUI 样式、动作链与跨服目录广播周期。

---

## 3. 命令与权限清单

### 命令表

所有 `<target>` 参数均支持智能 Tab 补全（自动过滤无准入权限及非管理员不可见的 `hidden: true` 世界，包含本服世界名、配置别名、远端 `<server>:<world>` 与远端别名）；所有 `[player]` 参数支持全网跨服在线玩家 Tab 补全。

| 命令 / 用法 | 别名 | 功能说明 | 权限节点 | 默认权限 | 支持对象 / 跨服说明 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `/world` | `/wtp` | `gui.open-on-worlds-command: true` 且有 `yess.world.gui` 时打开世界导航 GUI；否则输出可点击世界列表 | `yess.world.use` | `true` | 玩家/控制台（控制台仅输出文本列表） |
| `/world <target> [--spawn]` | `/wtp ...` | 传送自己到指定世界/别名/`server:world`；默认回到上次离开位置，加 `--spawn` 强制传送至世界出生点 | `yess.world.use` | `true` | 仅玩家；支持本服与跨服精准落地 |
| `/world spawn <target> [player]` | `/wtp spawn ...` | 强制传送自己（或指定玩家）至目标世界的独立/默认出生点 | 自身：`yess.world.use`<br>他人：`yess.world.others` | 自身：`true`<br>他人：`op` | 传自己仅玩家；传他人支持玩家/控制台及跨服拉送 |
| `/world tp <target> [player] [--spawn]` | `/wtp tp ...` | 传送自己或指定玩家至目标世界（传他人自动跳过准入权限、预热与冷却校验） | 自身：`yess.world.use`<br>他人：`yess.world.others` | 自身：`true`<br>他人：`op` | 传自己仅玩家；传他人支持玩家/控制台及跨服拉送 |
| `/world list` | `/wtp list` | 在聊天栏列出全网全部可见世界，附带 `<click>` 一键传送按钮、本服/跨服标记、在线人数与简介 | `yess.world.list` | `true` | 玩家/控制台 |
| `/world gui` | `/wtp gui` | 打开可视化分页箱子世界导航菜单（左键上次位置，右键强制世界出生点） | `yess.world.gui` | `true` | 仅玩家 |
| `/world info [target]` | `/wtp info ...` | 查看当前所在世界或指定目标世界的节点、别名、维度、人数、出生点、生效规则与个人上次坐标 | `yess.world.info` | `true` | 省略 `target` 仅玩家；指定 `target` 支持玩家/控制台 |
| `/world setspawn` | `/wtp setspawn` | 将当前站立坐标（含 `yaw`/`pitch`）设为当前世界的独立出生点并全网同步 | `yess.world.setspawn` | `op` | 仅玩家；实时广播 `world_spawn_sync` 与目录刷新 |
| `/world lastpos <target> [player]` | `/wtp lastpos ...` | 查看自己或指定玩家在目标世界记录的上次坐标 | 自身：`yess.world.lastpos`<br>他人：`yess.world.lastpos.others` | 自身：`true`<br>他人：`op` | 查他人支持玩家/控制台、离线玩家与已离线远端 `server:world` |
| `/world clearpos <target\|all> [player]` | `/wtp clearpos ...` | 清除自己或指定玩家在某世界或全部世界（`all` 或 `*`）的上次位置记录并跨服清缓存 | 自身：`yess.world.clearpos`<br>他人：`yess.world.clearpos.others` | 自身：`true`<br>他人：`op` | 清他人支持玩家/控制台、离线玩家与跨服广播缓存失效 |
| `/world help` | `/wtp help` | 显示世界管理模块全部命令帮助 | `yess.world.use` | `true` | 玩家/控制台 |
| `/worlds` | `/worldlist` | 查看可用世界列表或直接打开世界导航 GUI（受 `gui.open-on-worlds-command` 控制） | `yess.world.list` | `true` | 玩家/控制台（打开 GUI 需同时拥有 `yess.world.gui`） |

### 完整权限节点表

> 除特殊注明的显式绕过权限（`yess.world.bypass.fly`、`yess.world.bypass.elytra`）外，常规模块权限均受核心超级管理员权限 `yess.admin`（默认 `op`）自动放行。

| 分类 | 权限节点 | 默认权限 | 功能说明 |
| :--- | :--- | :--- | :--- |
| 基础权限 | `yess.world.use` | `true` | 使用 `/world`（`/wtp`）传送自己、`/world spawn <target>`、`/world tp <target>` 与 `/world help` |
| 基础权限 | `yess.world.list` | `true` | 使用 `/world list` 与 `/worlds`（`/worldlist`）查看可用世界列表 |
| 基础权限 | `yess.world.gui` | `true` | 使用 `/world gui` 打开可视化世界导航菜单（也是 `/worlds` 直开 GUI 的必要权限） |
| 基础权限 | `yess.world.info` | `true` | 使用 `/world info [target]` 查看世界详情与生效规则 |
| 基础权限 | `yess.world.lastpos` | `true` | 使用 `/world lastpos <target>` 查询自己某世界的上次离开坐标 |
| 基础权限 | `yess.world.clearpos` | `true` | 使用 `/world clearpos <target\|all>` 清除自己某世界或全部世界的上次位置记录 |
| 管理权限 | `yess.world.others` | `op` | 使用 `/world tp <target> <player>` 与 `/world spawn <target> <player>` 跨服传送他人；**自动包含子权限 `yess.world.lastpos.others` 与 `yess.world.clearpos.others`** |
| 管理权限 | `yess.world.setspawn` | `op` | 使用 `/world setspawn` 设置当前世界的独立出生点 |
| 管理权限 | `yess.world.lastpos.others` | `op` | 查询其他在线或离线玩家的世界历史位置（可由 `yess.world.others` 继承） |
| 管理权限 | `yess.world.clearpos.others` | `op` | 清除其他在线或离线玩家的世界历史位置（可由 `yess.world.others` 继承） |
| 准入权限 | `yess.world.access.<world_or_alias>` | `op`（仅检查） | 当目标世界开启 `require-permission: true` 时必需的准入权限；`<world_or_alias>` 匹配**世界原名**或**主别名**（自动小写），满足其一即放行；同时控制列表/GUI/Tab 补全可见性与 `PlayerTeleportEvent` 拦截 |
| 准入权限 | `yess.world.access.*` | `op`（仅检查，`yess.admin` 放行） | 通配访问所有开启 `require-permission: true` 的受限世界 |
| 绕过权限 | `yess.world.bypass.warmup` | `op`（仅检查，`yess.admin` 放行） | 跳过世界传送的读条预热等待（同时兼容核心全局 `yess.teleport.bypass.warmup`） |
| 绕过权限 | `yess.world.bypass.cooldown` | `op`（仅检查，`yess.admin` 放行） | 忽略世界传送冷却时间（同时兼容核心全局 `yess.teleport.bypass.cooldown`） |
| 绕过权限 | `yess.world.bypass.gamemode` | `op`（仅检查，`yess.admin` 放行） | 进入配置了 `forced-gamemode` 的世界时保留原游戏模式，不被强制切换 |
| 绕过权限 | `yess.world.bypass.fly` | `false`（**仅显式授予，生存 OP 不自动放行**） | 在配置了 `allow-fly: false` 的禁飞世界中绕过禁飞限制；未显式授予时，生存/冒险模式 OP 同样被禁飞（创造/旁观模式受 `rules.allow-fly-bypass-creative` 控制） |
| 绕过权限 | `yess.world.bypass.elytra` | `false`（**仅显式授予，生存 OP 不自动放行**） | 在配置了 `allow-elytra: false` 的禁鞘翅世界中绕过禁鞘翅与烟花推进限制；未显式授予时，生存/冒险模式 OP 同样被拦截（创造/旁观模式受 `rules.allow-elytra-bypass-creative` 控制） |
| 绕过权限 | `yess.world.bypass.commands` | `op`（仅检查，`yess.admin` 放行） | 绕过世界的 `blocked-commands` 禁用命令拦截 |
| 可见性权限 | `yess.world.seehidden` | `op`（仅检查，`yess.admin` 放行） | 在 `/world list`、`/worlds`、`/world gui` 与命令 Tab 补全中看到标记了 `hidden: true` 的隐藏世界 |

---

## 4. 配置文件详解（`modules/world.yml`）

### 4.1 全局基础、跨服目录与规则行为参数

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `default-description` | String | `"可探索世界"` | 某世界未填写 `description` 时，在 `/world list` / `/worlds` 中显示的默认简介（配置缺失时代码兜底为 `"世界"`） |
| `sync-vanilla-world-spawn` | Boolean | `false` | 执行 `/world setspawn` 时，是否同步调用原版 `World#setSpawnLocation` 覆写世界默认出生点 |
| `last-location-blacklist` | List\<String\> | `[]` | **永不记录上次离开位置**的世界黑名单（不区分大小写，优先级高于 `defaults` 与 `worlds.<name>.remember-last-location`；适合大厅、登录服或临时活动副本） |
| `cross-server.catalog-sync-enabled` | Boolean | `true` | 是否向群组服定时广播本服世界目录并响应其他子服目录同步 |
| `cross-server.catalog-sync-interval-seconds` | Integer | `30` | 本服世界目录周期心跳广播间隔（秒，最小自动钳制为 `5`） |
| `cross-server.catalog-timeout-seconds` | Integer | `90` | 远端子服世界目录过期淘汰超时（秒，最小自动不低于 `2 * catalog-sync-interval-seconds`） |
| `cross-server.resolve-timeout-ms` | Integer | `3000` | 冷启动尚未收到远端目录且数据库无出生点时，发起跨服按需出生点解析的最大等待时间（毫秒，最小 `500`） |
| `rules.allow-fly-bypass-creative` | Boolean | `true` | 当世界设置了 `allow-fly: false` 时，是否自动对创造模式（`CREATIVE`）与旁观模式（`SPECTATOR`）玩家放行飞行 |
| `rules.allow-elytra-bypass-creative` | Boolean | `true` | 当世界设置了 `allow-elytra: false` 时，是否自动对创造模式（`CREATIVE`）与旁观模式（`SPECTATOR`）玩家放行鞘翅滑翔与烟花推进 |
| `rules.trigger-enter-on-join` | Boolean | `true` | 玩家正常登录本服时，是否触发当前所在世界的 `on-enter` / `on-first-enter` 动作链（强制模式、禁飞与禁鞘翅规则始终应用；登录流程通过 `awaitJoinSettlement` 统一等待跨服票据查库与 `spawn` 首登/入服回主城重定向 settle 后再触发，零竞态） |
| `rules.trigger-leave-on-quit` | Boolean | `false` | 玩家离线退出服务器时，是否触发当前所在世界的 `on-leave` 动作链（离线离开坐标记录不受此项影响，只要允许记忆即自动保存） |
| `rules.protect-pets-in-no-pvp` | Boolean | `true` | 在 `pvp: false` 的世界中，是否同时拦截驯服宠物（如狼）攻击其他玩家 |
| `rules.notify-cooldown-seconds` | Integer | `2` | 规则拦截提示（无准入权限、禁飞、禁用命令、禁 PvP）的防刷屏冷却（秒，`0` 表示不冷却） |

### 4.2 可视化箱子 GUI 与 PAPI 配置（`gui.*`、`papi.*`）

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `gui.open-on-worlds-command` | Boolean | `false` | 玩家执行 `/worlds`（`/worldlist`）或无参 `/world` 时是否直接打开 GUI 菜单（`false` 输出可点击文本列表；为 `true` 时需玩家拥有 `yess.world.gui`） |
| `gui.title` | String | `"<dark_gray>✦ <gradient:#38BDF8:#818CF8><bold>跨服世界导航</bold></gradient> <gray>({0}/{1})"` | GUI 菜单标题（MiniMessage 格式；`{0}` 为当前页码，`{1}` 为总页数） |
| `gui.rows` | Integer | `4` | 箱子行数（`1~6`）；当 `rows >= 2` 时，最底行固定为导航栏（左下 `size-9` 上一页、正中 `size-5` 关闭、右下 `size-1` 下一页），上方 `(rows - 1) * 9` 格自动分页展示世界图标 |
| `gui.filler-material` | String | `"GRAY_STAINED_GLASS_PANE"` | 底部导航栏空位填充材质（Bukkit `Material` 名；填 `"AIR"` 或 `"NONE"` 表示不填充） |
| `gui.prev-page-material` | String | `"ARROW"` | 上一页按钮材质（仅第 2 页及以上显示） |
| `gui.next-page-material` | String | `"ARROW"` | 下一页按钮材质（仅存在下一页时显示） |
| `gui.close-material` | String | `"BARRIER"` | 关闭菜单按钮材质 |
| `papi.has-lastpos-true` | String | `"true"` | `%yess_world_has_lastpos_<target>%` 存在历史位置记录时的返回值 |
| `papi.has-lastpos-false` | String | `"false"` | `%yess_world_has_lastpos_<target>%` 无历史位置记录时的返回值 |

> [!NOTE]
> GUI 中每个世界图标会自动显示：世界显示名、简介、节点与世界名及 `[本服]`/`[跨服]` 徽标、主别名（如有）、实时在线人数、该玩家在此世界的上次位置坐标（或「暂无上次位置（将传送至出生点）」），以及操作提示「左键 传送至上次位置 / 右键 强制传送至世界出生点」。界面内所有点击（含 Shift 放入、热键交换）与拖拽均会被取消，且运行中执行 `/yess module disable world` 热停用时会自动清空并关闭所有玩家打开中的 `WorldGuiHolder` 菜单，彻底杜绝物品拿取漏洞。

### 4.3 全局默认世界规则（`defaults.*`）

所有未在 `worlds.<key>` 中单独覆写的本服世界均继承以下默认规则：

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `defaults.remember-last-location` | Boolean | `true` | 是否记录玩家离开该世界的坐标，并在下次 `/world` 传送时优先回到上次位置 |
| `defaults.clear-last-location-on-death` | Boolean | `true` | 玩家在该世界死亡时是否立即清除其在该世界的历史上次位置（含内存缓存、数据库与跨服同步广播），并保护死亡/重生离开过程及死亡界面退服绝不将死亡坐标写入上次位置 |
| `defaults.require-permission` | Boolean | `false` | 是否要求准入权限 `yess.world.access.<world_or_alias>`（或 `yess.world.access.*`） |
| `defaults.forced-gamemode` | String | `"NONE"` | 进入世界后强制切换的游戏模式：`NONE`/`DEFAULT`/`OFF` 不干预；支持 `SURVIVAL`（`0`/`S`）、`CREATIVE`（`1`/`C`）、`ADVENTURE`（`2`/`A`）、`SPECTATOR`（`3`/`SP`） |
| `defaults.allow-fly` | String / Boolean | `"NONE"` | 飞行控制：`NONE`/`DEFAULT`/`INHERIT` 不干预；`true` 进入时开启允许飞行；`false` 进入时立即落地取消飞行并拦截起飞（`PlayerToggleFlightEvent`） |
| `defaults.allow-elytra` | String / Boolean | `"NONE"` | 鞘翅滑翔控制：`NONE`/`DEFAULT`/`INHERIT` 不干预；`true` 允许鞘翅；`false` 拦截起飞（`EntityToggleGlideEvent`）与烟花推进（`PlayerElytraBoostEvent`，且不消耗烟花），空中切入/重连/切换至生存模式或热重载时立即收翼并给予 3 秒缓降防摔 |
| `defaults.pvp` | String / Boolean | `"NONE"` | PvP 控制：`NONE` 或 `true` 允许 PvP；`false` 禁止玩家间近战、投射物、16 种有害喷溅药水、滞留有害药水云（`AreaEffectCloudApplyEvent` 效果剥离）、火焰弓/火焰附加点燃（`EntityCombustByEntityEvent`）、点燃 TNT、唤魔者尖牙、闪电及（可选）驯服宠物互伤 |
| `defaults.disable-hunger` | Boolean | `false` | 是否禁止饱食度下降（仅拦截 `FoodLevelChangeEvent` 饱食度降低，仍允许正常进食恢复） |
| `defaults.disable-damage` | Boolean | `false` | 是否免疫玩家受到的所有伤害（含摔落、火焰、怪物、PvP、有害喷溅药水、滞留有害药水云以及 `EntityCombustEvent` 玩家着火拦截） |
| `defaults.blocked-commands` | List\<String\> | `[]` | 禁止玩家执行的命令列表（不含前导 `/`；自动转小写、支持多词子命令如 `"warp shop"`，匹配前自动折叠连续空白/制表符防双空格绕过，并剥离 `plugin:cmd` 命名空间前缀） |
| `defaults.on-enter` | List\<String\> | `[]` | 每次进入世界时执行的动作链 |
| `defaults.on-first-enter` | List\<String\> | `[]` | 玩家全网首次进入该世界时额外执行的动作链（由 `{prefix}world_visits` 原子去重） |
| `defaults.on-enter-without-lastpos` | List\<String\> | `[]` | 正常 `/world` 传送进入本服世界（`remember-last-location: true` 且未加 `--spawn`）且**无历史上次位置**（如首次进入或死亡清除后）时额外执行的动作链；回到上次位置或显式 `--spawn` 均不触发 |
| `defaults.on-leave` | List\<String\> | `[]` | 离开世界时执行的动作链 |
| `defaults.teleport.warmup-seconds` | Integer | `0` | 默认世界传送读条预热秒数（省略时回退 `config.yml` 的 `teleport.default-warmup-seconds`） |
| `defaults.teleport.cooldown-seconds` | Integer | `3` | 默认世界传送成功后的冷却秒数（`0` 表示无冷却；传送失败或取消不扣冷却） |
| `defaults.teleport.cancel-on-move` | Boolean | `true` | 预热期间移动超过 `0.25` 格是否取消传送（省略时回退核心配置） |
| `defaults.teleport.cancel-on-damage` | Boolean | `true` | 预热期间受到伤害是否取消传送（省略时回退核心配置） |
| `defaults.teleport.safe-location` | Boolean | `true` | 落地前是否启用同区块安全落点检查（省略时回退核心配置） |

> 预热倒计时视觉模式（`ACTION_BAR` / `TITLE` / `SUBTITLE` / `CHAT` / `NONE`）与全套传送音效（`warmup-tick` / `complete` / `cancelled`）在核心 `config.yml` 的 `teleport:` 节点统一配置，详见 [架构与开发者指南](../architecture.md)。

### 4.4 单世界精细配置与跨服别名映射（`worlds.<key>.*`）

`worlds:` 下的每个节点 `<key>` 既可用于**精细覆写本服某个世界的展示、规则与动作链**，也可通过声明 `server:` 将一个友好别名**直接映射到群组中其他子服的指定世界**。

| 配置键 | 类型 | 默认值 / 继承行为 | 说明 |
| :--- | :--- | :--- | :--- |
| `server` | String | 留空（本服） | 省略或与当前 `server-id` 相同时为**本服世界配置**；填写其他子服的 `server-id` 时为**跨服世界静态别名映射**（例如 `server: "resource-1"`） |
| `world` | String | 取 `<key>` 键名 | 目标真实世界名；若 `<key>` 与 `world` 不同（例如 `worlds.resource_hub` 指向 `world: "world"`），`<key>` 本身也会自动加入别名列表，支持直接 `/world resource_hub` |
| `alias` | String | 无 | 主友好别名（用于命令快捷跳转、GUI 展示、准入权限 `yess.world.access.<alias>` 及 `%world_alias%`） |
| `aliases` | List\<String\> | `[]` | 附加多别名列表（可为一个世界绑定多个命令别名；若未填写 `alias`，列表首项自动作为主别名） |
| `display-name` | String | 回退 `alias` → `world` | 世界显示名称，支持 MiniMessage 富文本；同时也是 `%yess_world_alias%` 的返回值 |
| `description` | String | `""` | 世界简介文本，显示在 `/world list` 与 GUI 图标 Lore 中 |
| `icon` | String | 按维度自动推断 | GUI 图标 Bukkit `Material` 名（如 `GRASS_BLOCK`、`DIAMOND_PICKAXE`）；留空或非法时自动按世界维度选择：`NORMAL` → `GRASS_BLOCK`、`NETHER` → `NETHERRACK`、`THE_END` → `END_STONE`，未知维度 → `COMPASS` |
| `hidden` | Boolean | `false` | 设为 `true` 后不在 `/world list`、`/worlds`、`/world gui` 与 Tab 补全中向普通玩家展示（拥有 `yess.world.seehidden` 可见；知道名称且具备准入权限时仍可直接 `/world <target>` 传送） |
| `enabled` | Boolean | `true` | 是否启用本条配置项；设为 `false` 时跳过该条配置注册（典型用途：在单服环境下禁用预留的跨服世界别名映射，使其不出现在列表与 GUI 中） |
| `remember-last-location` | Boolean / `"NONE"` | 继承 `defaults` | 覆写是否记录/优先回到该世界的上次离开位置（若世界位于全局 `last-location-blacklist` 则强制不记录；远端静态映射也可覆写该值以控制本服发起跨服传送时是否优先上次位置） |
| `clear-last-location-on-death` | Boolean / `"NONE"` | 继承 `defaults` | 覆写该世界死亡时是否自动清除上次位置记录（设为 `false` 可保留死亡前的生前上次位置，且依然不会把死亡坐标覆盖写入） |
| `require-permission` | Boolean / `"NONE"` | 继承 `defaults` | 覆写准入权限开关（远端静态映射与远端目录合并时以静态显式覆写优先） |
| `forced-gamemode` | String | 继承 `defaults` | 覆写强制游戏模式（设 `"NONE"` 可显式取消全局默认强制模式；仅对本服世界生效，跨服世界规则由目标子服本地配置生效） |
| `allow-fly` | Boolean / `"NONE"` | 继承 `defaults` | 覆写飞行控制 |
| `allow-elytra` | Boolean / `"NONE"` | 继承 `defaults` | 覆写鞘翅滑翔控制 |
| `pvp` | Boolean / `"NONE"` | 继承 `defaults` | 覆写 PvP 控制 |
| `disable-hunger` | Boolean / `"NONE"` | 继承 `defaults` | 覆写禁饥饿开关 |
| `disable-damage` | Boolean / `"NONE"` | 继承 `defaults` | 覆写禁伤害开关 |
| `blocked-commands` | List\<String\> | 继承 `defaults` | 覆写本世界禁用命令列表（写 `[]` 可清空全局默认禁用命令） |
| `on-enter` | List\<String\> | 继承 `defaults` | 覆写每次进入世界的动作链（写 `[]` 可清空全局默认） |
| `on-first-enter` | List\<String\> | 继承 `defaults` | 覆写全网首次进入世界的动作链 |
| `on-enter-without-lastpos` | List\<String\> | 继承 `defaults` | 覆写正常进入本服世界且无历史上次位置时的动作链（如 `[delay:1][console] customrtp %player% world ...`，写 `[]` 可清空全局默认） |
| `on-leave` | List\<String\> | 继承 `defaults` | 覆写离开世界的动作链 |
| `teleport.*` | Section | 按子键覆写 `defaults.teleport` | 可单独覆盖 `warmup-seconds`、`cooldown-seconds`、`cancel-on-move`、`cancel-on-damage`、`safe-location`（本服与跨服静态映射均支持） |

### 4.5 模块专属提示消息（`messages.*`）

`modules/world.yml` 的 `messages:` 节点内建全部 33 条模块提示消息（覆盖未找到/不可达/无可用世界/无准入权限/冷却/设出生点/本服与跨服传送反馈/管理员强传/上次位置查删/禁飞/禁鞘翅 `elytra-disabled`/禁命令/禁 PvP/帮助/列表/详情），全部支持 MiniMessage 富文本与 `{0}`~`{6}` 占位参数：

- **前缀控制**：默认省略 `messages.prefix` 时自动继承核心语言文件的 `prefix`；若显式设置 `messages.prefix: ""` 则不附加前缀，设置自定义文本则使用该前缀（`help-*`、`list-*`、`info-*` 固定无前缀输出）。
- **静默禁用单条提示**：将任意 `messages.<key>` 显式设为 `""`（空字符串或纯空白）即可彻底静默跳过该条提示（不发前缀、不发空行、不回退默认文案）。**切勿删除该键或设为 `null`**，否则会自动回退 JAR 内置默认文案。

### 4.6 动作链完整语法指南（`on-enter` / `on-first-enter` / `on-enter-without-lastpos` / `on-leave`）

世界进出动作链由 `WorldActionExecutor` 解析并按声明顺序线程安全地调度执行，**所有动作标签均不区分大小写**。

#### 动作标签总表

| 动作语法 | 别名 | 执行线程（Folia/Canvas 安全） | 详细说明与示例 |
| :--- | :--- | :--- | :--- |
| `[delay:<ticks>]` | `[delay] <ticks>` | —（累加调度偏移） | **独立行**写法：为之后所有动作累加延迟 tick（`20 ticks = 1 秒`）。<br>示例：`"[delay:20]"` |
| `[delay:<ticks>] <其他动作>` | — | 取决于后接动作 | **行内前缀**写法：仅对**当前这一行**在已有累加延迟基础上再额外延迟 `<ticks>`，不影响后续行。<br>示例：`"[delay:15] [message] <green>祝你游戏愉快！"` |
| `[console] <命令>` | `[cmd]`、`[command]` | 实体线程展开变量 → 全局区域线程执行 | 严格先在玩家实体线程安全展开内置变量与 PAPI，再将纯命令字符串投递至全局区域线程以控制台身份调用 `Bukkit.dispatchCommand`（自动去除前导 `/` 与换行符）。<br>示例：`"[console] give %player% minecraft:cooked_beef 16"` |
| `[player] <命令>` | — | 玩家实体线程 | 以玩家自身身份执行命令（受玩家自身权限约束，自动去除前导 `/`）。<br>示例：`"[player] warp shop"` |
| `[message] <MiniMessage>` | `[msg]` | 玩家实体线程 | 向玩家发送 MiniMessage 富文本消息；**展开后若为空或纯空白则静默跳过**。<br>示例：`"[message] <green>欢迎来到 %world_alias%！"` |
| `[actionbar] <MiniMessage>` | `[ab]` | 玩家实体线程 | 向玩家发送 ActionBar 动作栏文本；**展开后若为空或纯空白则静默跳过**。<br>示例：`"[actionbar] <aqua>当前所在：%world_alias%"` |
| `[title] <主标题>\|<副标题>\|<fadeIn>\|<stay>\|<fadeOut>` | — | 玩家实体线程 | 发送屏幕主/副标题（竖线 `\|` 分隔，后三项时间单位为 tick 且均可省略，默认 `10\|40\|10`）；主标题与副标题均为空白时静默跳过，支持仅主标题或仅副标题。<br>示例：`"[title] <gold>资源世界\|<gray>定期重置，请勿建家\|10\|40\|10"` |
| `[sound] <sound_key> [volume] [pitch]` | — | 玩家实体线程 | 播放音效（复用核心 `SoundEffects`，支持点分资源键如 `entity.player.levelup`、自定义命名空间键与旧枚举名如 `ENTITY_PLAYER_LEVELUP`）；`volume` 默认 `1.0`（`<= 0` 静音跳过），`pitch` 默认 `1.0`（自动钳制在 `0.1~2.0`）。<br>示例：`"[sound] entity.player.levelup 1.0 1.2"` |

#### 可用内置变量与占位符

动作链文本在执行时自动替换以下内置变量，并在仍包含 `%` 时进一步展开 **PlaceholderAPI** 与 YEss 内置 `%yess_*%` 占位符：

| 变量 | 含义说明 |
| :--- | :--- |
| `%player%` | 玩家名 |
| `%uuid%` | 玩家 UUID 字符串 |
| `%world%` | 当前触发动作的世界原名（`on-leave` 时为离开的世界原名） |
| `%world_alias%` | 触发世界的主别名；若未配置 `alias` 则回退为 `display-name`，再回退为世界原名 |
| `%server%` | 当前服务器节点 `server-id` |
| `%from_world%` | 切换进入前的来源世界名（玩家正常登录或跨服落地时为空串 `""`；`on-leave` 时与 `%world%` 相同） |
| `%yess_*%` / `%<papi>%` | 自动解析全部已启用的 YEss 内置占位符与第三方 PlaceholderAPI 变量 |

> [!TIP]
> 所有带 `[delay:<ticks>]` 的延迟动作（包括 `[console]`、`[player]`、`[message]`、`[actionbar]`、`[title]`、`[sound]`）均在玩家实体线程计时并在到期前检查 `player.isOnline()`，玩家一旦离线或切服即自动中止执行，避免跨区域读写实体、空指针或对离线玩家误发命令。

---

## 5. 数据存储与跨服机制

### 5.1 三张 SQLite / MySQL 双引擎数据表

`world` 模块首次启用时，由 `WorldRepository.migrate(...)` 通过 `SchemaMigration`（命名空间 `yess:world`）幂等创建 3 张独立表（未启用时绝不建表），全量兼容 SQLite 与 MySQL（`InnoDB` / `utf8mb4_unicode_ci`）：

#### 1. `{prefix}world_last_locations`（玩家各服各世界上次离开位置）

| 字段 | 类型（SQLite / MySQL） | 约束与索引 | 说明 |
| :--- | :--- | :--- | :--- |
| `player_uuid` | `VARCHAR(36)` | `NOT NULL`，复合 PK + 普通索引（`idx_{prefix}world_last_loc_player` / `idx_yess_world_last_loc_player`） | 玩家 UUID |
| `server` | `VARCHAR(64)` | `NOT NULL`，复合 PK | 服务器 `server-id` |
| `world` | `VARCHAR(128)` | `NOT NULL`，复合 PK | 世界名称 |
| `x`, `y`, `z` | `DOUBLE` | `NOT NULL` | 精确离开坐标 |
| `yaw`, `pitch` | `FLOAT` | `NOT NULL` | 离开时视角朝向 |
| `updated_at` | `BIGINT` | `NOT NULL` | 最近记录毫秒时间戳 |

- **主键**：`PRIMARY KEY (player_uuid, server, world)`；Upsert 按引擎分别使用 MySQL `ON DUPLICATE KEY UPDATE` 与 SQLite `ON CONFLICT(...) DO UPDATE`。

#### 2. `{prefix}world_spawns`（各服各世界独立出生点）

| 字段 | 类型（SQLite / MySQL） | 约束与索引 | 说明 |
| :--- | :--- | :--- | :--- |
| `server` | `VARCHAR(64)` | `NOT NULL`，复合 PK | 服务器 `server-id` |
| `world` | `VARCHAR(128)` | `NOT NULL`，复合 PK | 世界名称 |
| `x`, `y`, `z` | `DOUBLE` | `NOT NULL` | 独立出生点坐标 |
| `yaw`, `pitch` | `FLOAT` | `NOT NULL` | 出生点视角朝向 |
| `updated_at` | `BIGINT` | `NOT NULL` | 最近更新毫秒时间戳 |

- **主键**：`PRIMARY KEY (server, world)`；所有节点启动或重载时异步加载至内存 `worldSpawnCache`。

#### 3. `{prefix}world_visits`（全网首次进入世界去重表）

| 字段 | 类型（SQLite / MySQL） | 约束与索引 | 说明 |
| :--- | :--- | :--- | :--- |
| `player_uuid` | `VARCHAR(36)` | `NOT NULL`，复合 PK + 普通索引（`idx_{prefix}world_visits_player` / `idx_yess_world_visits_player`） | 玩家 UUID |
| `server` | `VARCHAR(64)` | `NOT NULL`，复合 PK（写入时规范小写） | 服务器 `server-id` |
| `world` | `VARCHAR(128)` | `NOT NULL`，复合 PK（写入时规范小写） | 世界名称 |
| `first_enter_at` | `BIGINT` | `NOT NULL` | 首次进入毫秒时间戳 |

- **原子去重**：通过 MySQL `INSERT IGNORE INTO` / SQLite `INSERT OR IGNORE INTO` 原子抢占插入；仅当受影响行数 `> 0` 时返回 `true` 并触发 `on-first-enter`，保证并发登录与多服群组下**绝不重复发奖**。

### 5.2 跨服消息频道（`mod:world`）与世界目录同步

启用跨服总线（`redis` / `mysql_poll` / `plugin_message`）后，本模块在独立频道 `mod:world` 上订阅并收发以下 7 种跨服动作：

| 动作（`action`） | 投递方式 | 行为说明 |
| :--- | :--- | :--- |
| `world_catalog_sync` | 全网广播 / 定向回复 | 周期性（默认每 `30` 秒）或在 `/world setspawn`、重载、响应请求时上报本服全部世界清单（含别名、显示名、简介、图标、维度、出生点、在线人数、准入与隐藏标记）；超过 `catalog-timeout-seconds`（默认 `90` 秒）未续约的远端节点目录自动淘汰 |
| `world_catalog_request` | 全网广播 | 节点启用模块时广播一次，通知其他在线子服立即定向回发 `world_catalog_sync`，消除刚开服时的等待窗口 |
| `world_spawn_sync` | 全网广播 | 执行 `/world setspawn` 落库后广播新坐标，其余节点即时更新 `worldSpawnCache` 与远端目录出生点 |
| `world_lastpos_sync` | 全网广播 | 玩家保存新离开坐标或执行 `/world clearpos` 后广播，仅对其他节点中已有缓存或在线的对应玩家刷新/删除内存 `lastLocationCache`（防止内存无界增长） |
| `world_force_tp` | 定向投递至目标玩家所在服 | 管理员执行 `/world tp` / `/world spawn <target> <远端玩家>` 时，通知远端节点在目标玩家实体线程发送提示并立即执行传送 |
| `world_spawn_resolve_req` | 定向投递至目标世界所在服 | 冷启动兜底：向尚未同步目录的远端节点发送带 `queryId` 的世界出生点按需解析请求 |
| `world_spawn_resolve_res` | 定向回复请求节点 | 目标节点解析本地世界独立出生点或默认出生点，并同步携带 `requirePermission`、`alias`、`displayName`、`hidden`、`environment` 元数据返回（未找到则返回 `found: false`）；请求节点回填远端目录缓存、复核准入权限后继续跨服传送 |

### 5.3 四级目标路由解析优先级

当玩家输入 `/world <target>`、查询 `/world info <target>` 或解析 `%yess_world_players_<target>%` 时，`WorldCatalog#resolveTarget` 按以下严格优先级解析目标：

1. **显式 `<server>:<world_or_alias>`**：
   - 若 `<server>` 等于本服 `server-id`，匹配本服已加载世界名或本服配置别名；
   - 若 `<server>` 为远端节点，依次查找：远端实时同步目录 → 本地静态远端别名配置 → 数据库 `world_spawns` 缓存；若三者均未命中但已开启跨服总线，则标记为未知冷启动目标，允许在传送阶段按需触发 `world_spawn_resolve_req` 兜底解析。
2. **本地配置文件友好别名（`worlds.*.alias` / `aliases` / 非同名 `<key>`）**：支持将一个简短别名（如 `resource`、`zy`）无缝映射到本服世界或跨服远端子服世界。
3. **本服已加载世界名**：不区分大小写匹配当前节点的 Bukkit 世界名（如 `world`、`world_nether`）。
4. **远端同步目录（先匹配远端别名，再匹配远端世界名）**：按 `server-id` 字典序遍历各远端节点上报的世界目录，优先匹配远端声明的 `alias`，其次匹配远端世界名。

### 5.4 上次位置优先、出生点解析与冷启动流程

```mermaid
flowchart TD
    A["玩家执行 /world &lt;target&gt; [--spawn]"] --> B["四级目标路由解析\n(server:world → 配置别名 → 本服名 → 远端目录)"]
    B --> C{"是否跨服冷启动未知目标?"}
    C -- "是(尚无远端目录)" --> C0["先发 world_spawn_resolve_req\n获取出生点 + requirePermission/alias/displayName 元数据并缓存"]
    C0 --> D{"准入权限 & 冷却校验"}
    C -- "否" --> D
    D -- "不通过" --> Z1["提示拦截并结束"]
    D -- "通过" --> E{"未带 --spawn 且允许记忆上次位置?"}
    E -- "是" --> F["异步查询 world_last_locations"]
    F -- "命中有效记录" --> H["选定上次离开坐标"]
    F -- "无记录" --> G["解析世界出生点"]
    E -- "否" --> G
    G --> G1["1. worldSpawnCache / DB world_spawns\n2. 本服预捕获默认出生点 / 远端目录 defaultSpawn\n3. 跨服冷启动按需解析 world_spawn_resolve_req (超时 resolve-timeout-ms)"]
    G1 -- "找到坐标" --> H
    G1 -- "未找到/超时" --> Z2["提示 not-found 或 world-unreachable"]
    H --> I["交由 CrossServerTeleportService\n读条预热 → 同区块安全检点 → 同服异步传送 / 跨服票据切服"]
```

> [!NOTE]
> **冷启动准入安全保障**：当目标为尚未同步目录的跨服冷启动世界时，即使数据库 `{prefix}world_last_locations` 中已存在该玩家的历史坐标，源服仍会先通过 `world_spawn_resolve_req` / `world_spawn_resolve_res` 获取目标世界的 `requirePermission`、`alias`、`displayName`、`hidden`、`environment` 元数据并缓存，随后在源服复核准入权限（非管理员强制传人场景），彻底防止借冷启动窗口绕过目标服 `require-permission: true`。

### 5.5 离开坐标精准捕获与跨服落地防覆写机制

为彻底规避多世界与群组跨服场景下的常见并发陷阱，本模块在架构层内置了双重保护：

1. **精准捕获离开前坐标（杜绝 `PlayerChangedWorldEvent` 误存新世界坐标）**：
   - 经由 YEss 核心传送管线（`/world`、`/home`、`/warp`、`/spawn`、`/tpa`、`/tp` 等）跨世界或跨服传走时，由 `PreTeleportHook` 在离开前第一时间保存源坐标 `from`。
   - 经由第三方插件、传送门或原版指令同服切世界时，由 `WorldRulesListener` 在 `PlayerTeleportEvent`（`EventPriority.MONITOR`）捕获 **`event.getFrom()`**，绝不在 `PlayerChangedWorldEvent` 中读取已被切换为新世界的 `player.getLocation()`。
   - 玩家退出服务器时由 `PlayerQuitEvent`（`EventPriority.HIGH`）落库；管理员执行 `/yess module disable world` 热停用模块时，先通过插件级 `scheduler()` 安全清空并关闭所有打开中的 `WorldGuiHolder` 菜单（防注销监听后拖出图标），再独立调度 `storage().runAsync` 落库所有非跨服落地窗口期的在线玩家位置（**不会被 `ModuleContext#cleanup()` 误取消**）；关服阶段则尽力同步批量落库。
2. **跨服落地与 `spawn` 首登回主城统一入服重定向保护（`awaitJoinSettlement` + `isJoinRedirecting` 机制）**：
   - 玩家连入节点时，`CrossServerTeleportService#onPlayerJoin`（`EventPriority.HIGH`）同步登记跨服票据查库，同时 `SpawnModule#onPlayerJoin`（`EventPriority.HIGH`）在需要延迟/跨服回主城时同步开启入服重定向窗口（同服主城若已通过 `AsyncPlayerSpawnLocationEvent` / `PlayerSpawnLocationEvent` 零途经直达，则玩家第 0 tick 已位于目标主城，无需途经默认世界）。
   - `isJoinRedirecting(UUID)` **统一覆盖跨服票据查库/落地期与 `spawn` 首登/入服重定向期**，并向外暴露 `awaitJoinSettlement(UUID)`：
     - **零竞态登录判定**：`WorldModule#handlePlayerJoin` 等待 `awaitJoinSettlement(uuid)` 确认本次登录既无跨服落地票据、也无 `spawn` 延迟/跨服回主城重定向后，才对当前世界执行普通入服的规则与动作链，彻底杜绝新玩家途经原版默认 `world` 时误触发 `world.on-first-enter`（例如 `[delay:1][player] rtp`）或污染 `{prefix}world_visits`。
     - **全窗口防覆写保护**：整个入服重定向窗口期内，`WorldModule#onBeforeTeleport` 与 `WorldRulesListener` 均跳过途经默认世界的离开坐标保存、准入拦截与 `on-leave`；同时 `WorldRulesListener#onPlayerQuit` 设为 `EventPriority.HIGH`（早于 `CrossServerTeleportService#onPlayerQuit` 的 `MONITOR` 清理），即使玩家在重定向窗口或跨服切出瞬间断线，也不会把途经默认世界坐标覆写进 `{prefix}world_last_locations`！
     - **目标世界精准单次触发**：无论重定向落点位于其他世界（触发 `PlayerChangedWorldEvent`）还是与默认登录世界同名（由 `PostTeleportHook` 兜底），均通过 `currentEnteredWorld` 去重保障最终到达的目标世界精准触发一次进入逻辑（跨服非主城票据始终触发动作链，`spawn:first-join` / `spawn:join` 遵从 `rules.trigger-enter-on-join` 配置）。

---

## 6. PlaceholderAPI 变量

以下 **3 个专属占位符** 在 `world` 模块启用时自动注册，停用时由 `ModuleContext` 自动注销零残留（需安装 `PlaceholderAPI`，扩展前缀 `yess`）：

| 占位符 | 参数说明 | 返回值说明 | 示例与返回输出 |
| :--- | :--- | :--- | :--- |
| `%yess_world_alias%` | 无 | 当前玩家所在世界的显示名称（优先 `display-name`，回退 `alias`，再回退世界原名；玩家离线或世界为空时返回空串 `""`） | `%yess_world_alias%` → `<green>主世界` |
| `%yess_world_players_<target>%` | `<target>`：本服世界名、友好别名、`<server>:<world>` 或远端别名 | 指定世界的实时在线人数（本服直接读取世界人数并内置 Folia 安全映射兜底；跨服读取远端目录心跳人数；目标未知时返回 `"0"`） | `%yess_world_players_world%` → `18`<br>`%yess_world_players_survival-2:resource%` → `12`<br>`%yess_world_players_zy%` → `12` |
| `%yess_world_has_lastpos_<target>%` | `<target>`：本服世界名、友好别名或 `<server>:<world>` | 当前玩家在目标世界是否已有上次离开位置记录（返回值可在 `modules/world.yml` 的 `papi.has-lastpos-true` / `papi.has-lastpos-false` 自定义，默认 `"true"` / `"false"`；离线或无记录返回 false 文案） | `%yess_world_has_lastpos_main%` → `true`<br>`%yess_world_has_lastpos_resource%` → `false` |

---

## 7. 实用场景示例与常见问题排查

### 实用场景示例

#### 场景 1：生存服 ↔ 跨服资源服自动记忆上次挖矿点

适合多服群组（如 `survival-1` 与 `resource-1` 共享 MySQL + Redis 跨服总线）：玩家在生存服输入 `/world zy`（或点击 `/worlds` 菜单图标）直接跨服切到资源服并回到上次挖矿点；加 `--spawn` 或右键 GUI 图标则返回资源服采集营地出生点。

**生存服（`server-id: "survival-1"`）`plugins/YEss/modules/world.yml` 片段**：

```yaml
cross-server:
  catalog-sync-enabled: true
  catalog-sync-interval-seconds: 30
  catalog-timeout-seconds: 90
  resolve-timeout-ms: 3000

gui:
  open-on-worlds-command: true
  rows: 4

defaults:
  remember-last-location: true
  teleport:
    warmup-seconds: 3
    cooldown-seconds: 5
    cancel-on-move: true
    cancel-on-damage: true
    safe-location: true

worlds:
  world:
    alias: "main"
    aliases: ["survival", "zhu"]
    display-name: "<green>生存主世界"
    description: "长期家园建造世界，不重置"
    icon: "GRASS_BLOCK"
    remember-last-location: true

  # 跨服别名映射：指向 resource-1 子服的 world 世界
  resource_hub:
    enabled: true
    server: "resource-1"
    world: "world"
    alias: "zy"
    aliases: ["resource", "kuang"]
    display-name: "<gold>跨服资源世界"
    description: "跨服矿区与森林采集世界，每月 1 日重置"
    icon: "DIAMOND_PICKAXE"
    remember-last-location: true
    teleport:
      warmup-seconds: 2
      cooldown-seconds: 5
```

**资源服（`server-id: "resource-1"`）对应要点**：
1. 同样启用 `world` 模块，在采集营地执行 `/world setspawn` 设定独立出生点（自动同步至全网）；
2. 在 `worlds:` 中配置本服 `world`（`remember-last-location: true`）以及指回生存服的跨服别名映射（`server: "survival-1"`，`world: "world"`，`alias: "main"`），实现双向记忆上次位置无缝穿梭。

---

#### 场景 2：主城 / 大厅世界强制冒险 + 禁飞 + 禁饥饿 + 禁伤害 + 入城 Title 与音效

适合将主城/大厅世界打造为绝对安全、不记上次位置（每次回大厅都在广场出生点）、且带仪式感入场提示的区域：

```yaml
# 大厅世界列入全局不记录黑名单：离开大厅不保存上次位置，每次进入都回大厅出生点
last-location-blacklist:
  - "world_lobby"

rules:
  allow-fly-bypass-creative: true
  trigger-enter-on-join: true
  trigger-leave-on-quit: false
  protect-pets-in-no-pvp: true
  notify-cooldown-seconds: 2

worlds:
  world_lobby:
    alias: "lobby"
    aliases: ["hub", "spawn"]
    display-name: "<aqua>星辉主城"
    description: "交易广场、活动大厅与跨服传送中枢"
    icon: "BEACON"
    remember-last-location: false
    forced-gamemode: "ADVENTURE"
    allow-fly: false
    pvp: false
    disable-hunger: true
    disable-damage: true
    teleport:
      warmup-seconds: 0
      cooldown-seconds: 2
    on-enter:
      - "[title] <gradient:#38BDF8:#818CF8><bold>星辉主城</bold></gradient>|<gray>欢迎回来，%player%|10|45|10"
      - "[sound] block.amethyst_block.chime 1.0 1.2"
      - "[delay:25]"
      - "[actionbar] <gray>当前大厅在线：<green>%yess_world_players_lobby% <gray>| 全网在线：<aqua>%yess_online_network%"
```

> 建筑师或管理员如需在大厅以生存模式保留飞行或鞘翅，需在 LuckPerms 显式授予 `yess.world.bypass.gamemode`、`yess.world.bypass.fly` / `yess.world.bypass.elytra`（注意：为防 OP 在生存模式误绕过禁飞/禁鞘翅，`yess.world.bypass.fly` 与 `yess.world.bypass.elytra` 默认 `false` 且不随 `yess.admin` 或 OP 自动放行；切换至创造/旁观模式则默认放行）。

---

#### 场景 3：VIP / 活动副本世界准入权限 + 禁指令 + 首次进入原子发奖励

适合活动副本、会员专属矿区或赛季秘境：无权限者不仅无法使用 `/world` 传送，也无法通过其他传送方式进入，且在副本内禁止 `/sethome` 与 `/warp shop` 刷点；首次进入由 `world_visits` 跨服原子去重发放一次性开荒礼包：

```yaml
worlds:
  world_vip_dungeon:
    alias: "vip"
    aliases: ["dungeon"]
    display-name: "<light_purple><bold>秘境·星陨矿域</bold>"
    description: "VIP 专属高倍率探索秘境（需准入权限）"
    icon: "AMETHYST_CLUSTER"
    hidden: false
    require-permission: true
    remember-last-location: true
    forced-gamemode: "SURVIVAL"
    allow-fly: false
    pvp: false
    disable-hunger: false
    disable-damage: false
    blocked-commands:
      - "sethome"
      - "esethome"
      - "warp shop"
    teleport:
      warmup-seconds: 3
      cooldown-seconds: 15
    on-first-enter:
      - "[message] <gold>✦ 恭喜 <white>%player% <gold>首次踏入 %world_alias%<gold>，已发放一次性开荒补给！"
      - "[sound] ui.toast.challenge_complete 1.0 1.0"
      - "[console] give %player% minecraft:golden_apple 3"
      - "[delay:20] [message] <gray>提示：本世界禁止设置家园（/sethome）与飞行，祝探索顺利！"
    on-enter:
      - "[actionbar] <light_purple>已进入 %world_alias% <dark_gray>· <gray>来源：%from_world%"
    on-leave:
      - "[actionbar] <gray>已离开 %world_alias%，系统已自动记住你当前位置"
```

在 LuckPerms 中为 VIP 组放行权限（世界原名与主别名任选其一即可生效）：

```text
/lp group vip permission set yess.world.access.vip true
```

---

### 常见问题排查

| 问题现象 | 排查方向与解决方法 |
| :--- | :--- |
| 跨服传送 `/world server2:world` 提示「跨服世界当前暂不可达或尚未完成启动同步」 | 1. 检查源服与目标服的 `config.yml` 是否均已开启 `cross-server.enabled: true` 且共享同一 MySQL 与跨服总线；<br>2. 确认目标服 `world` 模块已启用且目标世界已加载；<br>3. 若刚重启目标服，可适当调大 `cross-server.resolve-timeout-ms`（如 `5000`），或等待一次 `catalog-sync-interval-seconds` 心跳。 |
| 玩家执行 `/worlds` 显示文本列表而不是箱子 GUI | `modules/world.yml` 中 `gui.open-on-worlds-command` 默认为 `false`；将其改为 `true` 并执行 `/yess reload world`，同时确认玩家拥有 `yess.world.gui`（默认 `true`）。 |
| 跨服切服落地到子服其他世界后，原来在该子服默认世界 `world` 的上次位置被覆盖了吗？ | **不会被覆盖**。自玩家连入目标服触发 `PlayerJoinEvent(HIGH)` 查库起直至异步落地完成，玩家全程处于 `CrossServerTeleportService#isCrossServerLanding` 保护窗口内（含查库期与落地期，且退服监听早于窗口清理），系统自动跳过默认登录大厅的瞬态坐标保存，完整保留玩家原有历史位置。 |
| 玩家通过 `/essentials:sethome` 或 `/warp   shop` 多空格尝试绕过 `blocked-commands` | 无法绕过。`EffectiveWorldRules#isCommandBlocked` 会自动去除前导 `/`、折叠所有连续空白与制表符为单空格，并剥离首个词段中冒号前的插件命名空间前缀再匹配，因此配置 `"sethome"` 或 `"warp shop"` 会同时拦截命名空间绕过与双空格绕过（除非玩家拥有 `yess.world.bypass.commands`）。 |
| 玩家进入世界时 `on-first-enter` 没有触发或想让其重新触发 | 1. 若通过登录触发，确认 `rules.trigger-enter-on-join: true`；<br>2. `on-first-enter` 由 `{prefix}world_visits` 按 `(player_uuid, server, world)` 永久去重，同一玩家再次进入同一世界不会重复触发；如需为测试重置，可删除数据库 `{prefix}world_visits` 中对应记录。 |
| 世界设置了 `hidden: true`，但普通玩家直接输命令仍然能传进去 | `hidden: true` 仅控制该世界是否在列表、GUI 与 Tab 补全中隐藏展示（`yess.world.seehidden` 可见）；如需彻底禁止无权限玩家进入，请同时开启 `require-permission: true`。 |
| 在运行中执行 `/yess module disable world`，在线玩家的当前位置会丢失吗？打开中的菜单会刷物品吗？ | 均安全无虞。停用钩子首先在实体线程自动清空并关闭所有打开中的 `WorldGuiHolder` 菜单（杜绝注销监听后拖出图标物品），再通过插件级 `scheduler()` 与 `storage().runAsync` 独立调度落库所有非跨服落地窗口期的在线玩家当前坐标（忽略黑名单与关闭记忆的世界），不会被 `ModuleContext#cleanup()` 取消。 |
| 已经安装了 `Worlds` 插件导致 `/world` 命令冲突 | 保持 `modules.world: false`，或在服务端根目录 `commands.yml` 的 `aliases:` 中将 `/world` 显式指向 `worlds:world`，玩家使用 `/wtp`、`/worldlist` 或自定义的 `/wgui` 别名访问 YEss 世界菜单。 |
