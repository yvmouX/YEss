# `flight` — 飞行能量系统模块

> 返回总览：[README.md](../../README.md) | 模块索引：[modules/README.md](README.md) | 存储与跨服：[storage-and-cross-server.md](../storage-and-cross-server.md)

---

## 1. 模块概览

- **模块 ID**：`flight`（所属功能组：`UtilityModuleGroup`）
- **默认状态**：**默认关闭（`enabled: false`）**
- **配置文件**：`plugins/YEss/modules/flight.yml`
- **可选软依赖**：`Dominion`（领地免费飞行）、`CraftEngine`（自定义充能道具识别）、`Vault`（经济金币购能）、`PlaceholderAPI`（7 个实时占位符）——全部采用纯反射零硬编译依赖封装，未安装时自动静默降级、零报错。
- **核心能力全景**：
  - **双池飞行能量模型**：将玩家能量划分为**每日基础池（`daily`）**与**永久额外储存池（`extra`）**；基础池负责每日免费额度或落地自然回充，额外池永久结余且不受每日重置清零，支持自由选择 `DAILY_FIRST`（先耗每日再耗额外，推荐）或 `EXTRA_FIRST` 消耗顺序。
  - **三种能量恢复模式**：支持 `DAILY_RESET`（按配置时区与逻辑重置时刻每日补满基础池）、`PASSIVE_REGEN`（停飞着陆延迟后按秒自然回充体力槽）以及 `BOTH`（每日重置补满 + 日间落地缓慢恢复）。
  - **权限组分级与 OP 防误判**：按 `yess.flight.group.<组名>` 分档配置每日基础容量、额外池上限与自然恢复速率，多组匹配严格按 **`priority` 数值最小优先**；支持 `yess.flight.infinite` 直授无限能量；对 OP 玩家内置**显式权限校验防误判机制**，避免管理员测试时被默认 OP 通配误判为最高档或无限组。
  - **动态消耗倍率与精细世界控制**：支持基础耗能速率、离地悬空才扣能、空中疾飞（冲刺）倍率与按世界自定义倍率（`0.0` 免费飞行、`1.5`/`2.0` 高危维度高耗能）；支持 `HANDLE_ALL`（黑名单禁飞）与 `NOT_HANDLE`（白名单允许）两种世界模式，并与 `world` 模块的 `allow-fly: false` 规则和谐共存。
  - **Dominion 领地免费飞行**：原生纯反射适配 Dominion 4.9.x，支持领地主人、内置 `Flags.FLY` 权限、`Flags.ADMIN` 及可配领地成员在领地内零耗能自由飞行；能量为 `0` 时亦可在己方领地起飞，离开领地瞬间若仍无余能则安全停飞并触发防摔保护。
  - **CraftEngine & 原版/CMD 物品充能**：支持 CraftEngine 自定义物品 ID（`craftengine-id`）、原版材质 + `CustomModelData` 及纯原版材质三类规则，内置**高优先级匹配 + CraftEngine/第三方 `CustomModelData` 物品绝不误匹配原版材质防误烧机制**、防溢出精准扣件算法、创造/旁观与容器防刷拦截、可交互方块放行及 `350ms` 右键防手抖冷却。
  - **Vault 金币购能**：支持 `/flight buy <数量>` 消耗经济金币购买额外飞行能量，采用 `BigDecimal` 精确计价防浮点误差，严格检验范围、容量剩余空间与 `EconomyResponse#transactionSuccess()` 原子扣款结果，杜绝白扣钱或白刷能。
  - **PvP / PvE 受击中断与高空断电防摔死**：空中受到玩家（含投射物/TNT/药水/驯服宠物归因）或怪物攻击时立即中断飞行并进入战斗冷却；能量耗尽、走出免费领地、进入禁飞世界、战斗打断或模块热停用导致的空中停飞，均自动赋予**一次性高空免摔伤保护 + 可选短暂缓降**，并在安全着地宽限或重新起飞时自动撤销免摔标记。
  - **实时视觉反馈与低能量预警**：原生 Adventure `BossBar` / `ActionBar` 动态刷新（原地更新防闪屏），支持正常/低能/危急/免费领地/无限五态自动变色，跨越低能量秒数阈值时自动播放提示音与预警消息且不重复刷屏。
  - **全异步双引擎持久化与跨服无缝同步**：支持 SQLite / MySQL 事务化双存储、入服水合防覆写、退服与跨服切服前即时落盘（含 `transferredOut` 防回档）、`mod:flight` 跨服实时余额同步（带 `updatedAt` 单调防回滚 + 15 秒先达缓冲）、远程强制切换飞行与跨服管理员修改转发。

### 与 `SweetFlight`、`player-utility` 及 `world` 模块共存与替换建议

| 场景 | 推荐配置 | 冲突与协同说明 |
| :--- | :--- | :--- |
| **保留现有 `SweetFlight`** | `config.yml` 保持 `modules.flight: false` | 默认关闭状态下零命令注册、零监听、零建表、零 PAPI 污染，与 `SweetFlight` 100% 零冲突。 |
| **同时启用 `flight` 与 `player-utility`** | 保持 `modules/flight.yml` 中 `features.fly-shortcut: false`（默认）；或将 `modules/player-utility.yml` 中 `features.fly: false` | 默认状态下 `flight` 仅注册 `/flight`（`/fe`、`/flyenergy`），不占用 `/fly`，可与 `player-utility` 的 `/fly` 零冲突共存；若希望全服统一走能量飞行，建议关闭 `player-utility` 的 `features.fly` 避免两套飞行逻辑互抢状态。 |
| **用 YEss `flight` 一键替代 `SweetFlight` 接管 `/fly`** | 1. 移除或停用 `SweetFlight`<br>2. 若启用了 `player-utility`，在其配置中设 `features.fly: false`<br>3. 在 `modules/flight.yml` 设 `features.fly-shortcut: true` 并执行 `/yess reload flight` | 支持热重载动态注册/注销 `/fly [player]` 直连飞行能量系统，无需重启服务器；权限组、每日重置时刻、消费顺序与 Dominion 领地免费飞均可完整承接并增强。 |
| **与 YEss `world` 模块协同使用** | 两者可自由同时开启，无需额外避让配置 | `flight` 切世界检查内置 **1 tick 延迟**，且主动查询 `WorldModule#isFlightAllowedForPlayer(player, worldName)`；当某世界在 `modules/world.yml` 中配置了 `allow-fly: false` 时，`flight` 绝不越权覆盖其禁飞规则（绕过需 `yess.world.bypass.fly`）。 |

---

## 2. 快速启用

### 方式一：在线热启用（推荐）

```text
/yess module enable flight
```

执行后插件会自动完成以下初始化，无需重启服务器：
1. 通过 `SchemaMigration`（命名空间 `yess:flight`）在 SQLite / MySQL 中幂等创建 `{prefix}flight_energy` 数据表；
2. 释放默认独立配置文件 `plugins/YEss/modules/flight.yml`；
3. 注册 `/flight`（别名 `/fe`、`/flyenergy`）主命令（若开启 `features.fly-shortcut: true` 则同时注册 `/fly`）、统一事件监听器、`onPostRespawn` 重生回调、`PreTeleportHook` 跨服切服落盘钩子、7 个 PlaceholderAPI 占位符、`mod:flight` 跨服订阅以及扣能/恢复/异步刷盘定时任务；
4. 为当前在线玩家异步加载飞行能量数据，同时原位写回 `config.yml` 将 `modules.flight` 更新为 `true`。

### 方式二：修改 `config.yml`

编辑 `plugins/YEss/config.yml`：

```yaml
modules:
  flight: true
```

保存后执行 `/yess reload` 激活模块。后续调整 `plugins/YEss/modules/flight.yml`（包括动态开关 `features.fly-shortcut`、`features.bar-toggle`、`features.item-charge`、`features.vault-buy`、权限组配额、世界倍率、充能物品与提示消息）后，仅需执行：

```text
/yess reload flight
```

即可立即热生效（命令树自动按最新 `features.*` 增量注册或注销，所有在线玩家的权限组与状态即时刷新）。

---

## 3. 命令与权限清单

### 命令表

> [!NOTE]
> 本模块采用简洁可控的经济与配额边界，**不包含 `/fly transfer` 或玩家间飞行能量转账命令**。所有 `[player]` 参数均支持全网跨服在线玩家 Tab 补全。

| 命令 / 用法 | 别名 | 生效条件 | 功能说明 | 权限节点 | 默认权限 | 支持对象 / 跨服说明 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `/flight` | `/fe`, `/flyenergy` | 始终注册 | 切换自己的飞行能量模式开关（等价于 `/flight toggle`） | `yess.flight.use` | `true` | 仅玩家 |
| `/flight toggle [player]` | `/fe toggle ...` | 始终注册 | 切换自己或指定在线玩家的飞行开关（空中关闭时自动赋予防摔保护） | 自身：`yess.flight.use`<br>他人：`yess.flight.others` | 自身：`true`<br>他人：`op` | 自己仅玩家；他人支持玩家/控制台，目标在远端服时自动经 `mod:flight#force_toggle` 跨服执行 |
| `/flight status [player]` | `/flight info [player]` | 始终注册 | 查看自己或目标玩家的权限组、当前开关/免费区状态、能量条模式、总/每日/额外能量与累计飞行时长 | 自身：`yess.flight.status`<br>他人：`yess.flight.others` | 自身：`true`<br>他人：`op` | 自己仅玩家；他人支持玩家/控制台及离线玩家查库（离线目标以 `default` 组上限作参考显示） |
| `/flight bar [bossbar\|actionbar\|none]` | `/fe bar ...` | `features.bar-toggle: true` | 切换个人能量条展示模式（省略参数时按 `bossbar → actionbar → none` 循环切换；亦兼容别名 `boss_bar`/`boss`/`action_bar`/`action`/`off`/`hide`），写入数据库并跨服同步 | `yess.flight.bar` | `true` | 仅玩家 |
| `/flight charge [all]` | `/fe charge ...` | `features.item-charge: true` | 消耗主手可充能物品补充至额外能量池；省略 `all` 消耗 1 个，加 `all` 按剩余容量精确计算最大不溢出件数批量消耗（自动拦截创造/旁观模式与已打开外部容器界面） | `yess.flight.charge` | `true` | 仅玩家；充能后立刻异步落库并广播同步 |
| `/flight buy <amount>` | `/fe buy ...` | `features.vault-buy: true` | 使用 Vault 经济金币购买 `<amount>` 点（整数）额外飞行能量，采用 `BigDecimal` 精确计价并严格受 `min-amount`/`max-amount` 与额外池上限约束 | `yess.flight.buy` | `true` | 仅玩家；原子扣款成功后立刻落库并广播同步 |
| `/flight give <player> <amount> [extra\|daily]` | `/fe give ...` | 始终注册 | 管理员向目标玩家的额外池（默认 `extra`）或基础池（`daily`）发放能量；`<amount>` 支持纯秒数或时长写法（如 `5m`、`1h30m`，须 `> 0`），自动遵守对应池上限 | `yess.flight.admin` | `op` | 玩家/控制台；本服在线直改、他服在线自动经 `mod:flight#admin_modify` 转发至目标服按真实组执行、离线玩家查库修改并广播 |
| `/flight take <player> <amount> [extra\|daily]` | `/fe take ...` | 始终注册 | 管理员从目标玩家指定池（默认 `extra`）扣除能量（须 `> 0`，最低归 `0`）；若在线玩家总能量归零且不在无限/免费区则立即安全停飞 | `yess.flight.admin` | `op` | 玩家/控制台；本服在线直改、他服在线自动转发 `admin_modify`、离线玩家查库修改并广播 |
| `/flight set <player> <amount> [extra\|daily]` | `/fe set ...` | 始终注册 | 管理员将目标玩家指定池（默认 `extra`）设为精确值（允许 `0`，自动钳制在 `[0, 上限]`） | `yess.flight.admin` | `op` | 玩家/控制台；本服在线直改、他服在线自动转发 `admin_modify`、离线玩家查库修改并广播 |
| `/flight reset <player>` | `/fe reset ...` | 始终注册 | 管理员立即重置目标玩家的每日基础池至所属组上限并刷新逻辑重置日（**保留额外储存池不动**） | `yess.flight.admin` | `op` | 玩家/控制台；本服在线直改、他服在线自动转发 `admin_modify` 按真实组重置、离线玩家按 `default` 组重置并广播 |
| `/flight help` | `/fe help` | 始终注册 | 显示飞行能量命令帮助（按当前子功能开关与权限动态过滤可见条目） | `yess.flight.use` | `true` | 玩家/控制台 |
| `/fly [player]` | — | `features.fly-shortcut: true`（默认 `false`） | 快捷开关命令，行为完全等价于 `/flight toggle [player]` | 自身：`yess.flight.use`<br>他人：`yess.flight.others` | 自身：`true`<br>他人：`op` | 支持热重载动态注册/注销；支持跨服切换他人 |

### 完整权限节点表

> 所有常规命令权限均受核心超级管理员权限 `yess.admin`（默认 `op`）自动放行；**但世界禁飞绕过节点 `yess.flight.bypass.world`、权限组节点 `yess.flight.group.<group>` 与无限能量节点 `yess.flight.infinite` 均启用了 OP 防误判机制（仅显式授予生效，不随 OP 或 `yess.admin` 自动放行）**。

| 分类 | 权限节点 | 默认权限 | 功能说明 |
| :--- | :--- | :--- | :--- |
| 基础权限 | `yess.flight.use` | `true` | 使用 `/flight`、`/flight toggle`、`/flight help` 及（开启快捷开关时）`/fly` |
| 基础权限 | `yess.flight.status` | `true` | 使用 `/flight status`（`/flight info`）查看个人飞行能量状态 |
| 基础权限 | `yess.flight.bar` | `true` | 使用 `/flight bar [bossbar\|actionbar\|none]` 切换个人能量条展示方式 |
| 基础权限 | `yess.flight.charge` | `true` | 使用 `/flight charge [all]` 命令与手持充能道具右键充能 |
| 基础权限 | `yess.flight.buy` | `true` | 使用 `/flight buy <amount>` 通过 Vault 金币购买额外飞行能量 |
| 管理权限 | `yess.flight.others` | `op` | 切换其他玩家飞行状态（`/flight toggle <player>`、`/fly <player>`）与查询他人状态（`/flight status <player>`） |
| 管理权限 | `yess.flight.admin` | `op` | 使用 `/flight give`、`take`、`set`、`reset` 管理在线或离线玩家飞行能量 |
| 绕过权限 | `yess.flight.bypass.world` | `false`（**仅显式授予，生存 OP 不自动放行**） | 绕过 `modules/flight.yml` 中 `worlds.mode` / `blacklist` / `whitelist` 的世界禁飞限制；创造/旁观模式不受此限制（若同时由 `world` 模块 `allow-fly: false` 禁飞，还需显式授予 `yess.world.bypass.fly`） |
| 绕过权限 | `yess.flight.bypass.combat` | `op` | 免疫 PvP/PvE 受击强制中断飞行与战斗冷却限制 |
| 特殊配额 | `yess.flight.infinite` | **仅显式授予（OP 不自动生效）** | 直接赋予玩家无限飞行能量（不消耗能量、显示无限能量条与 `%yess_flight_status% = infinite`） |
| 权限分组 | `yess.flight.group.<group>` | **仅显式授予（OP 不自动生效）** | 将玩家归属至 `modules/flight.yml` 的 `groups.<group>` 档位（`<group>` 自动转小写）；玩家同时拥有多个组权限时按 **`priority` 数值最小优先** |

> [!IMPORTANT]
> **OP 防误判机制说明（`FlightConfig#hasExplicitOrNonOpPermission`）**
> 在 Bukkit / Paper 中，OP 玩家默认对任何未显式配置的权限检查返回 `true`。若不做隔离，服主或管理员以 OP 身份进服测试时会被瞬间误判为 `infinite` 或最高优先级 VIP 组，无法验证普通玩家的耗能与界面体验。
> 因此，本模块在判定 `yess.flight.bypass.world`、`yess.flight.group.<group>` 与 `yess.flight.infinite` 时：
> - **非 OP 玩家**：走常规 `player.hasPermission(perm)`；
> - **OP 玩家**：仅当权限插件（如 LuckPerms）对该节点**显式配置为 `true`（`player.isPermissionSet(perm) == true`）**时才生效，否则不会因 OP 或 `yess.admin` 自动绕过世界禁飞或落入高档位组。
> 如需让 OP 管理员拥有无限飞行能量，请显式执行：
> ```text
> /lp user <管理员名> permission set yess.flight.infinite true
> ```

---

## 4. 配置文件详解（`modules/flight.yml`）

### 4.1 子功能开关与全局双池规则（`features.*`、`extra-max-capacity`、`consume-order`）

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `features.fly-shortcut` | Boolean | `false` | 是否额外动态注册 `/fly [player]` 快捷命令直连本模块（默认 `false` 避免与 `player-utility` 或 `SweetFlight` 冲突；修改后 `/yess reload flight` 即刻热注册/热注销） |
| `features.bar-toggle` | Boolean | `true` | 是否允许玩家切换个人能量条展示方式（控制 `/flight bar` 子命令注册与帮助显示；设为 `false` 并重载后立刻注销 `/flight bar`，且全部玩家统一按 `display.default-mode` 展示） |
| `features.item-charge` | Boolean | `true` | 是否启用物品充能子功能（控制 `/flight charge [all]` 命令注册与右键道具充能监听） |
| `features.vault-buy` | Boolean | `true` | 是否启用 Vault 金币购能子功能（控制 `/flight buy <amount>` 命令注册） |
| `extra-max-capacity` | Number / String | `7200`（缺失兜底 `-1`） | 全局默认额外能量池上限（单位：秒；支持时长写法如 `"2h"`，`-1` 或 `"infinite"` 表示无上限；各权限组可通过 `max-extra-capacity` 单独覆写） |
| `consume-order` | String | `"DAILY_FIRST"` | 双池扣除顺序（亦兼容旧写法 `consumption.consume-order`）：<br>• `DAILY_FIRST`：优先消耗每日基础池，耗尽后再消耗额外储存池（推荐，优先保住玩家付费/道具充值的永久额外能量）<br>• `EXTRA_FIRST`：优先消耗额外储存池，耗尽后再消耗每日基础池 |

### 4.2 权限分组与时长解析（`groups.<group>.*`）

玩家拥有 `yess.flight.group.<组名>` 即匹配对应分组；未匹配任何自定义组时自动落入 `default` 组（即使配置删除了 `default` 键，代码仍会合成兜底 `default` 组：`priority: 1000`、`daily-capacity: 300`）。

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `groups.<group>.priority` | Integer | `default` 为 `1000`，其余为 `100` | 匹配优先级，**数值越小越优先**（相同 `priority` 按组名小写字母序稳定排序） |
| `groups.<group>.daily-capacity` | Number / String | 兜底 `300.0` | 每日基础池容量（秒）。支持纯数字（`300`）、时长表达式（支持 `s`/`m`/`h`/`d` 及组合与小数，如 `"5m"`、`"2h"`、`"1h30m"`、`"1.5h"`）与无限关键字（`"infinite"` / `"unlimited"` / `"inf"` / `"forever"` / `"perm"` / `"permanent"` / `-1`） |
| `groups.<group>.max-extra-capacity` | Number / String | 继承全局 `extra-max-capacity` | 该组额外储存池上限，支持与 `daily-capacity` 相同的时长及 `-1`/`"infinite"` 无上限写法 |
| `groups.<group>.regen-per-second` | Double | 可选（省略继承 `recovery.passive.rate-per-second`） | 覆写该组在 `PASSIVE_REGEN` 或 `BOTH` 模式下的每秒自然恢复速率 |

默认模板内置 6 档示例组：`default`（`priority: 1000`, `5m`, extra `2h`）、`vip`（`40`, `15m`, `4h`, regen `0.8`）、`vipp`（`30`, `30m`, `6h`, `1.0`）、`mvp`（`20`, `1h`, `12h`, `1.5`）、`mvpp`（`10`, `2h`, `-1`, `2.0`）、`infinite`（`1`, `infinite`, `-1`）。

### 4.3 能量恢复机制（`recovery.*`）

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `recovery.mode` | String | `"DAILY_RESET"` | 基础池恢复模式：<br>• `DAILY_RESET`：到达每日重置时刻自动将 `daily_energy` 补满至当前组 `daily-capacity`（跨服按统一逻辑日判定，不清空 `extra_energy`）<br>• `PASSIVE_REGEN`（别名 `PASSIVE`/`REGEN`）：未消耗飞行能量时按速率自然回充至 `daily-capacity`<br>• `BOTH`（别名 `ALL`）：每日定时补满 + 日间着陆自然回充同时生效 |
| `recovery.daily-reset-time` | String | `"04:00"` | 每日重置时刻（24 小时制 `HH:mm` 或 `H:mm`）。例如设为 `"04:00"` 时，当日 `03:59` 仍归属前一逻辑日，抵达 `04:00` 切换至当日并触发重置 |
| `recovery.timezone` | String | `"Asia/Shanghai"` | 逻辑重置日计算所用的 IANA 时区 ID（如 `Asia/Shanghai`、`UTC`），或 `"system"` 表示跟随 JVM 默认时区 |
| `recovery.passive.rate-per-second` | Double | `0.5` | 默认自然恢复速率（能量/秒；权限组未配置 `regen-per-second` 时生效） |
| `recovery.passive.require-on-ground` | Boolean | `true` | 自然恢复是否要求玩家双脚着地（`isOnGround`） |
| `recovery.passive.delay-after-flight-seconds` | Long | `5` | 停止飞行后暂停自然恢复的等待延迟秒数，防止空中反复点断飞行白嫖瞬间回充 |

### 4.4 飞行耗能规则与世界控制（`consumption.*`、`worlds.*`）

单次 Tick 扣能公式：`消耗量 = base-per-second × 世界倍率 × (冲刺中 ? sprint-multiplier : 1.0) × (tick-interval-ticks / 20.0)`。创造模式（`CREATIVE`）与旁观模式（`SPECTATOR`）始终不消耗能量且自动隐藏能量条。

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `consumption.base-per-second` | Double | `1.0` | 基础飞行消耗速率（能量/秒） |
| `consumption.consume-while-hovering-only` | Boolean | `true` | `true`：仅真正离地悬空飞行（`player.isFlying()`）时扣能；`false`：只要开启飞行模式（`player.getAllowFlight()`）即持续扣能 |
| `consumption.sprint-multiplier` | Double | `1.5` | 空中疾飞（按住冲刺键）时的耗能倍率 |
| `consumption.tick-interval-ticks` | Long | `20` | 飞行状态检查、扣能、恢复与界面刷新周期（单位：Tick，`20 = 1 秒`，内部下限钳制为 `5`） |
| `worlds.mode` | String | `"HANDLE_ALL"` | 世界飞行限制模式：<br>• `HANDLE_ALL`：默认全部世界允许飞行，仅禁止 `blacklist` 中的世界<br>• `NOT_HANDLE`：默认全部世界禁飞，仅允许 `whitelist` 中的世界 |
| `worlds.whitelist` | List\<String\> | `[]` | `NOT_HANDLE` 模式下允许使用飞行能量的世界名单（不区分大小写） |
| `worlds.blacklist` | List\<String\> | `[]` | `HANDLE_ALL` 模式下禁止使用飞行能量的世界名单（不区分大小写；绕过权限 `yess.flight.bypass.world`） |
| `worlds.multipliers` | Map\<String, Double\> | `{}` | 分世界耗能倍率（键名不区分大小写，未配置的世界默认 `1.0`）：设为 `0.0` 即为**免费飞行世界**（不扣能、绿条展示、PAPI 状态 `free`）；设为 `1.5`/`2.0` 可提高资源服/下界/末地飞行成本 |

### 4.5 第三方软挂钩：Dominion 领地免费飞行（`hooks.dominion.*`）

本模块内置纯反射 `DominionFlightHook`（已完成 `Dominion-4.9.10-release-lite.jar` 实测反射契约校验），未安装 Dominion 时自动跳过，零报错。

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `hooks.dominion.enabled` | Boolean | `true` | 是否启用 Dominion 领地免费无限飞行 |
| `hooks.dominion.require-permission` | Boolean | `true` | `true`：按下方三级严格权限策略判定；`false`：任意玩家进入任意 Dominion 领地内均可免费飞行 |
| `hooks.dominion.allow-members` | Boolean | `true` | 当 Dominion 未启用内置 `fly` 旗标（`Flags.FLY.getEnable() == false`）时，是否允许该领地成员（`DominionAPI#getMember`）免费飞行 |

> [!TIP]
> **Dominion 严格三级权限判定策略（`require-permission: true`，彻底杜绝陌生访客蹭飞）**
> 实测发现当服主在 `Dominion/flags.yml` 中关闭内置 `fly` 旗标（`fly.enable: false`）以将飞行交给本模块管理时，Dominion 原生 `checkPrivilegeFlagSilence` 对已禁用旗标会直接返回 `true`。为杜绝陌生访客蹭飞，`DominionFlightHook` 严格按以下三步判定：
> 1. **领地主人直通**：首先比对 `DominionDTO#getOwner()`，领地主人始终享有免费飞行；
> 2. **Dominion 已启用 `Flags.FLY` 时**：`Flags.FLY.getEnable() == true` 时，直接调用 `DominionAPI#checkPrivilegeFlagSilence(dto, Flags.FLY, player)` 完全遵循该领地自身的飞行旗标权限配置；
> 3. **Dominion 未启用 `Flags.FLY` 时**：绝不调用已禁用的 `Flags.FLY`，改为放行领地管理员（`Flags.ADMIN` 且已启用）以及在 `allow-members: true` 时通过 `DominionAPI#getMember(dto, uuid)` 放行领地成员——**陌生访客始终返回拒绝，无法蹭飞**。

### 4.6 战斗受击中断与高空防摔死保护（`combat.*`、`fall-protection.*`）

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `combat.cancel-on-pvp` | Boolean | `true` | 受到其他玩家攻击（复用了全向攻击者溯源，覆盖近战、箭矢/三叉戟等投射物、药水、点燃 TNT 与可选宠物；自伤忽略）时立即强制关闭飞行 |
| `combat.cancel-on-pve` | Boolean | `false` | 受到怪物或非玩家实体攻击时立即强制关闭飞行 |
| `combat.cooldown-seconds` | Long | `10` | 受击中断后禁止重新开启飞行（含双击空格起飞与 `/flight` 命令）的战斗冷却秒数（`0` 表示无冷却；免疫权限 `yess.flight.bypass.combat`） |
| `combat.grant-fall-protection` | Boolean | `true` | 玩家在空中受击被中断飞行时，是否同时赋予高空防摔死保护 |
| `combat.include-tamed-pets` | Boolean | `true` | 是否将驯服宠物（如狼）造成的伤害归因为其主人，用于区分 PvP 与 PvE 中断规则 |
| `fall-protection.enabled` | Boolean | `true` | 是否启用高空断电防摔死保护（覆盖：能量耗尽、无余能离开免费领地、进入禁飞世界、空中手动/被管理关闭飞行、空中战斗打断及模块热停用） |
| `fall-protection.duration-seconds` | Long | `15` | 一次性摔落伤害免疫的最大持续有效期（秒，最小 `1`）；触发一次 `EntityDamageEvent(FALL)` 取消后立即消耗，玩家重新开启飞行或起飞时亦自动清零旧保护（防保护期内再次升空白嫖） |
| `fall-protection.ground-grace-ticks` | Long | `6` | 玩家安全着地后保留免疫的宽限 Tick 数（最小 `1`，确保落地瞬间免伤后再清除标记，防止玩家轻着陆后把免摔标记留存到后续跳崖白嫖） |
| `fall-protection.slow-falling-seconds` | Integer | `3` | 空中停飞时额外赋予的短暂 `SLOW_FALLING` 缓降药水效果时长（秒，`0` 表示不给缓降）；模块热停用时因摔伤监听已注销，会自动对空中玩家施加 `max(slow-falling-seconds, duration-seconds)` 秒足额缓降确保安全落地 |

### 4.7 能量条视觉反馈、低能量预警与音效粒子（`display.*`、`effects.*`）

`display.boss-bar.*` 与 `display.action-bar.*` 全部模板均支持 MiniMessage 富文本及 7 个内置占位变量：`{formatted}`（中文友好总时长）、`{daily}`（基础池整秒）、`{extra}`（额外池整秒）、`{energy}`（总能量整秒）、`{max}`（所属组基础池上限）、`{percent}`（百分比 `0~100`）、`{zone}`（当前免费领地名或免费世界名）。

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `display.default-mode` | String | `"BOSS_BAR"` | 新玩家默认展示模式：`BOSS_BAR` / `ACTION_BAR` / `NONE`（当 `features.bar-toggle: true` 时玩家可用 `/flight bar` 个性化覆盖并持久化；当 `features.bar-toggle: false` 时全服统一强制按此模式展示） |
| `display.show-only-when-flying` | Boolean | `false` | `true`：仅在真正离地飞行时展示能量条；`false`：开启飞行模式后即持续展示 |
| `display.low-threshold-percent` | Integer | `20` | BossBar 切换为低能量颜色（默认 `YELLOW`）的百分比阈值（`0~100`） |
| `display.critical-threshold-percent` | Integer | `10` | BossBar 切换为危急颜色（默认 `RED`）的百分比阈值（自动不大于 `low-threshold-percent`） |
| `display.low-warning-thresholds` | List\<Integer\> | `[30, 10, 5]` | 剩余总能量秒数向下跨越列表内任意阈值时，触发一次聊天提醒与 `low-warning` 提示音（同一阈值不重复刷屏；充能/重置/恢复超过该阈值后自动重新解锁预警） |
| `display.infinite-text` | String | `"无限"` | 无限能量状态在 BossBar、ActionBar、`/flight status` 与 PlaceholderAPI 中的展示文案 |
| `display.boss-bar.overlay` | String | `"PROGRESS"` | BossBar 样式：`PROGRESS`、`NOTCHED_6`、`NOTCHED_10`、`NOTCHED_12`、`NOTCHED_20` |
| `display.boss-bar.colors.*` | Section | `normal: BLUE`<br>`low: YELLOW`<br>`critical: RED`<br>`free: GREEN`<br>`infinite: PURPLE` | 五种运行状态对应的 BossBar 颜色（支持 Adventure `BossBar.Color`：`PINK`/`BLUE`/`RED`/`GREEN`/`YELLOW`/`PURPLE`/`WHITE`） |
| `display.boss-bar.format` / `free-format` / `infinite-format` | String | 见默认模板 | 普通态 / 免费区态 / 无限态 BossBar 标题模板 |
| `display.action-bar.format` / `free-format` / `infinite-format` | String | 见默认模板 | 普通态 / 免费区态 / 无限态 ActionBar 展示模板 |
| `effects.sounds.enabled` | Boolean | `true` | 飞行模块音效总开关 |
| `effects.sounds.<event>` | Section | `takeoff` / `land` / `low-warning` / `depleted` / `charge` / `buy` / `combat-cancel` | 各事件独立音效（含 `sound`、`volume`、`pitch`；支持点分资源键与旧式枚举名，`sound: ""` 静音单项） |
| `effects.particles.enabled` | Boolean | `true` | 飞行模块粒子总开关 |
| `effects.particles.takeoff` / `charge` | String | `"CLOUD"` / `"END_ROD"` | 起飞与充能时在玩家脚下生成的粒子（Bukkit `Particle` 枚举名，留空禁用） |

### 4.8 物品充能与 Vault 金币购能（`item-charge.*`、`vault-buy.*`）

#### 物品充能（`features.item-charge: true` 时生效）

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `item-charge.allow-right-click` | Boolean | `true` | 是否允许主手持充能道具右键直接消耗 1 件充能。内置多重安全防误触：① 仅响应主手（`EquipmentSlot.HAND`）且尊重保护插件（`useItemInHand() != DENY`）；② 自动拦截创造/旁观模式；③ 未潜行右键箱子/门/工作台等可交互方块（`isInteractable()`）时优先放行原版交互，防止开箱误烧水晶；④ 命中合法充能道具时始终取消原版右键行为并内置 **`350ms` 防手抖冷却**（连点冷却期内亦保持取消交互，杜绝误放方块或重复连烧） |
| `item-charge.right-click-only-custom-or-sneak` | Boolean | `true` | **防误触开关**：`true` 时，自定义物品规则（配置了 `craftengine-id` 或 `custom-model-data`）可直接右键充能，而纯原版材质规则需**潜行 + 右键**才能触发（防止使用幻翼膜修鞘翅、烈焰粉炼药或下界之星造信标时误烧）；`false` 时所有充能物品均可直接右键 |
| `item-charge.items.<id>.craftengine-id` | String | 可选 | CraftEngine 自定义物品 ID（如 `"pt:flight_crystal"`，自动转小写匹配） |
| `item-charge.items.<id>.material` | String | 可选 | 原版 Bukkit `Material` 材质名（如 `"PHANTOM_MEMBRANE"`、`"BLAZE_POWDER"`、`"NETHER_STAR"`） |
| `item-charge.items.<id>.custom-model-data` | Integer | 可选 | 与 `material` 组合使用的 `CustomModelData` 整数值 |
| `item-charge.items.<id>.energy` | Double | 必填（`> 0`） | 单件物品可补充的额外飞行能量点数（秒） |
| `item-charge.items.<id>.name` | String | 省略取 `<id>` | 充能成功消息中显示的物品名称（MiniMessage） |

> [!WARNING]
> **CraftEngine 与第三方自定义道具互斥防误烧规则 & 防溢出精准扣件**
> 1. **三级优先级排序**：配置加载时规则自动按精准度降序排列：**`craftengine-id`（30） > `material + custom-model-data`（20） > 纯 `material`（10）**。
> 2. **CraftEngine 物品绝不回退原版材质**：识别物品时优先调用 `CraftEngineItems#getCustomItemId(ItemStack)`。**只要该物品被识别为 CraftEngine 自定义物品**，则仅匹配对应的 `craftengine-id` 规则；若未配置任何匹配的 `craftengine-id`，立即返回不匹配，**绝不降级去匹配原版 `material` 规则**——彻底杜绝底层材质为幻翼膜/下界之星的 CraftEngine 神器或材料被误当作原版物品烧掉！
> 3. **纯原版材质规则隔离第三方 `CustomModelData` 物品**：未声明 `custom-model-data` 的纯原版材质规则严格要求物品不含 `CustomModelData`（`itemCmd == null`），绝不误烧 MythicMobs / ItemsAdder 等第三方插件的自定义道具。
> 4. **防刷与防溢出零浪费**：创造/旁观模式与已打开外部容器界面时自动禁止充能；若额外能量池已满（`extra-capacity-full`）或剩余空间小于单件能量（`charge-insufficient-room`），立即阻止充能不扣物品；执行 `/flight charge all` 时按 `floor(剩余空间 / 单件能量)` 精确计算最大不溢出件数并只扣除该精确数量。

#### Vault 金币购能（`features.vault-buy: true` 时生效）

总价严格使用 `BigDecimal`（保留 2 位小数 `HALF_UP`）计算并校验有限正数；若额外能量池剩余空间 `< 1.0` 直接提示已满并拒绝扣款；仅在 `EconomyResponse#transactionSuccess() == true` 时发放能量。

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `vault-buy.price-per-energy` | Double | `10.0` | 每 1 点飞行能量（1 秒）售价（最小钳制为 `0.01`） |
| `vault-buy.min-amount` | Integer | `10` | 单次购买最小点数（最小 `1`） |
| `vault-buy.max-amount` | Integer | `3600` | 单次购买最大点数（不低于 `min-amount`） |
| `vault-buy.currency-symbol` | String | `"金币"` | 当 Vault 经济插件未返回 `format()` 文案时的兜底货币单位后缀 |

### 4.9 持久化刷盘与自包含提示消息（`persistence.*`、`messages.*`）

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `persistence.flush-interval-seconds` | Long | `30` | 在线玩家飞行耗能/恢复脏数据的周期性批量异步落盘间隔（秒，最小 `5`） |
| `messages.*` | Section | 53 条内置中文 MiniMessage 模板 | 覆盖开关、游戏模式、数据加载中、能量耗尽/低能预警、每日重置、世界禁飞、Dominion 进出、战斗打断/冷却、能量条切换、物品充能（含创造/容器拦截）、Vault 购能、管理员增删设重置（含跨服远端转发）、状态面板与帮助文案。支持 `{0}`~`{4}` 参数防注入渲染；支持自定义 `messages.prefix`（设为 `""` 无前缀，省略继承核心前缀）；**将任意 `messages.<key>` 显式设为 `""` 即可静默禁用该条提示（切勿删除键或设为 `null`，否则回退 JAR 默认文案）** |

---

## 5. 数据存储与跨服机制

### 5.1 数据表结构（`{prefix}flight_energy`）

`flight` 模块首次启用时，由 `FlightRepository.migrate(...)` 通过 `SchemaMigration`（命名空间 `yess:flight`）幂等创建唯一独立表 `{prefix}flight_energy`，100% 兼容 SQLite 与 MySQL（`InnoDB` / `utf8mb4_unicode_ci`）：

| 字段 | 类型（SQLite / MySQL） | 约束 | 说明 |
| :--- | :--- | :--- | :--- |
| `player_uuid` | `VARCHAR(36)` | `NOT NULL`, `PRIMARY KEY` | 玩家 UUID |
| `daily_energy` | `DOUBLE` | `NOT NULL` | 当前每日基础池剩余能量（秒，非负） |
| `extra_energy` | `DOUBLE` | `NOT NULL` | 当前永久额外储存池剩余能量（秒，非负，不受每日重置清零） |
| `last_reset_day` | `VARCHAR(16)` | `NOT NULL` | 最近一次每日重置对应的逻辑日期（`yyyy-MM-dd`） |
| `fly_enabled` | `BOOLEAN` | `NOT NULL DEFAULT 0` | 玩家当前飞行模式开关状态 |
| `bar_mode` | `VARCHAR(16)` | `NOT NULL` | 玩家个人能量条偏好（`BOSS_BAR` / `ACTION_BAR` / `NONE`） |
| `total_flown_seconds` | `BIGINT` | `NOT NULL DEFAULT 0` | 玩家累计悬空飞行总秒数 |
| `updated_at` | `BIGINT` | `NOT NULL` | 最近状态变更毫秒时间戳（兼作跨服防回滚版本戳） |

- **双引擎 Upsert**：MySQL 使用 `INSERT INTO ... ON DUPLICATE KEY UPDATE ...`，SQLite 使用 `INSERT INTO ... ON CONFLICT(player_uuid) DO UPDATE SET ...`。

### 5.2 逻辑重置日跨服一致性

群组多服部署时，只要所有子服保持一致的 `recovery.daily-reset-time`（如 `"04:00"`）与 `recovery.timezone`（如 `"Asia/Shanghai"`），`FlightEngine.logicalResetDay(now, resetTime, zone)` 在任意子服计算的逻辑日期字符串完全一致。玩家在 `survival-1` 跨过重置点完成补满后，`last_reset_day` 写入新日期并同步至数据库与全网，切换至 `survival-2` 时比对 `last_reset_day` 相同绝不重复重置；离线跨天重登任意子服时也会立即触发且仅触发一次补满。

### 5.3 实时落盘、跨服同步（`mod:flight`）与热停用/关服保护

启用跨服总线（`redis` / `mysql_poll` / `plugin_message`）后，本模块在独立频道 `mod:flight` 上收发以下 **3 种跨服动作**：

| 动作（`action`） | 投递方式 | 负载与防回滚机制 |
| :--- | :--- | :--- |
| `energy_sync` | 全网广播 | 携带 `uuid`、`dailyEnergy`、`extraEnergy`、`lastResetDay`、`flyEnabled`、`barMode`、`totalFlownSeconds`、`updatedAt`（对 `daily`/`extra` 执行 `Double.isFinite` 消毒防异常值）。若目标玩家尚未完成入服或数据水合（`hydrated == false`），同步包自动进入 **`pendingRemoteSyncs`（15 秒 TTL 短缓冲）**，待入服查库完成后按 `updatedAt` 单调合并；对已水合的在线玩家则严格校验 **`incomingUpdatedAt < local.updatedAt` 或已切出（`transferredOut`）时丢弃旧包**（防网络抖动回滚余额），`totalFlownSeconds` 取较大值，随后切至实体线程协调飞行与能量条显示。 |
| `force_toggle` | 定向投递至目标玩家所在服 | 携带 `targetUuid`、`actorName`（及可选 `desiredState`）。当管理员在本服执行 `/flight toggle <远端玩家>` 或 `/fly <远端玩家>` 时触发；目标节点在目标玩家实体线程安全切换飞行状态、通知玩家、立刻落库并回广播 `energy_sync`。 |
| `admin_modify` | 定向投递至目标玩家所在服 | 携带 `targetUuid`、`op`（`GIVE`/`TAKE`/`SET`/`RESET`）、`pool`（`EXTRA`/`DAILY`）、`amount`、`actorName`。当管理员执行 `/flight give\|take\|set\|reset <远端在线玩家>` 时触发；定向转发至目标服实体线程按目标玩家的**真实权限组上限**执行修改、通知玩家、立刻落库并广播 `energy_sync`（彻底避免源服读滞后数据库或误套 `default` 组上限）。 |

**入服水合保护、切服防回档与跨服无缝衔接流程**：

- **入服水合保护（`hydrated`）**：玩家入服异步查询数据库返回前，内存占位态标记为 `hydrated = false`（禁止操作、禁止 Tick、禁止退服/定时刷盘覆写库），杜绝慢查库窗口下用空/满额占位态覆盖老玩家历史余额；数据水合完成时自动合并 `pendingRemoteSyncs`（15 秒缓冲）中更新的跨服包。
- **切服防回档（`transferredOut`）**：`PreTeleportHook` 在跨服切服前立刻落盘最新余额、广播 `energy_sync` 并置 `transferredOut = true`（源服随即停止 Tick，后续代理触发的 `PlayerQuitEvent` 不再重复落盘或伪造新时间戳）；普通退服亦仅在 `hydrated && dirty` 时更新时间戳并落盘同步。

```mermaid
sequenceDiagram
    participant P as 玩家 (survival-1)
    participant F1 as survival-1 (FlightModule)
    participant DB as 共享 MySQL (flight_energy)
    participant BUS as 跨服总线 (mod:flight)
    participant F2 as survival-2 (FlightModule)

    Note over F1: 飞行期间每 flush-interval-seconds (30s) 异步事务批量刷盘脏数据<br/>充能 / 购能 / 开关 / 重置 / 耗尽 / 战斗打断 / 管理员修改均立刻落盘并广播 energy_sync
    P->>F1: 发起跨服传送（或退出服务器）
    Note over F1: PreTeleportHook 切服前立即落盘并置 transferredOut=true<br/>后续源服 PlayerQuitEvent 不再重复写库或伪造新 updatedAt
    F1->>DB: upsertAsync(snapshot, updatedAt=now)
    F1->>BUS: broadcast energy_sync(updatedAt=now)
    P->>F2: 切入 survival-2
    Note over F2: 若 energy_sync 早于入服/水合抵达，暂存 pendingRemoteSyncs (15s TTL)
    F2->>DB: findAsync(uuid) 加载历史记录
    Note over F2: 按 updatedAt 单调合并 DB 与 15s 缓冲包 → 置 hydrated=true<br/>应用每日重置检查 → 切回实体线程恢复飞行与能量条
```

**模块热停用与服务器关服保护（`onModuleDisable()`）**：
- 仅快照已完成数据水合（`hydrated == true`）且未跨服切出的在线玩家记录，绝不将未加载占位态写入数据库。
- **热停用防摔与清理（`/yess module disable flight`）**：绕开将被取消的 `ModuleContext`，直接通过插件级 `scheduler()` 隐藏全员 BossBar、在实体线程关闭由本模块托管的生存/冒险模式飞行，并对所有空中（`isFlying || !isOnGround`）玩家施加 **`max(fall-protection.slow-falling-seconds, fall-protection.duration-seconds)` 秒足额缓降**（防止注销摔伤监听后高空摔死）；随后通过插件级事务化异步批量写入 `upsertBatchAsync`（`supplyInTransactionAsync`）安全落盘。
- **服务器关服停机（`plugin.isEnabled() == false`）**：在关库与取消任务前自动切换为**同步事务批量落盘 `upsertBatch`**，彻底杜绝关服瞬间丢失最后 30 秒在线飞行数据。

---

## 6. PlaceholderAPI 变量

以下 **7 个专属占位符** 在 `flight` 模块启用时自动注册，停用时由 `ModuleContext` 自动注销零残留（扩展标识 `yess`，均直接读取线程安全内存快照，零主线程阻塞、零数据库查询）：

| 占位符 | 返回值说明 | 无限能量 / 离线兜底返回值 | 示例返回值 |
| :--- | :--- | :--- | :--- |
| `%yess_flight_energy%` | 玩家当前剩余总飞行能量（`daily + extra`，向下取整秒数） | 无限：返回 `display.infinite-text`（默认 `"无限"`）<br>离线/未加载：`"0"` | `900` / `无限` |
| `%yess_flight_daily%` | 玩家当前每日基础池剩余能量（整秒） | 无限：返回 `display.infinite-text`<br>离线/未加载：`"0"` | `300` / `无限` |
| `%yess_flight_extra%` | 玩家当前永久额外储存池剩余能量（整秒，即使无限玩家也返回其真实额外池数值） | 离线/未加载：`"0"` | `600` |
| `%yess_flight_max%` | 玩家所属权限组的每日基础池上限（整秒） | 无限：返回 `display.infinite-text`<br>离线/未加载：返回 `default` 组基础池上限（默认 `"300"`） | `3600` / `无限` |
| `%yess_flight_formatted%` | 中文友好格式化后的剩余总时长（自动按小时/分/秒拼装） | 无限：返回 `display.infinite-text`<br>离线/未加载：`"0秒"` | `29分45秒`<br>`1小时5分`<br>`无限` |
| `%yess_flight_percent%` | 当前总能量相对所属组每日基础池上限的百分比整数（钳制在 `0`~`100`） | 无限：`"100"`<br>离线/未加载：`"0"` | `85` / `100` |
| `%yess_flight_status%` | 玩家当前飞行能量状态码：<br>• `infinite`：无限飞行权限或无限组<br>• `free`：位于 Dominion 免费领地或 `0.0x` 免费世界<br>• `on`：飞行模式已开启<br>• `off`：飞行模式关闭 | 离线/未加载：`"off"` | `on` / `off` / `free` / `infinite` |

---

## 7. 实用场景示例与常见问题排查

### 实用场景示例

#### 场景 1：对齐「邮票 / 提灯 / 怀表 / 徽印 / 金钥」会员分档 + Dominion 领地免费飞替代 `SweetFlight`

适合希望彻底卸载 `SweetFlight`、由 YEss `flight` 统一接管 `/fly` 并保留原有会员日额度、04:00 逻辑重置与 Dominion 领地内建房免费飞的生存服（若同时启用了 `player-utility`，请先将 `modules/player-utility.yml` 中 `features.fly` 设为 `false`）：

```yaml
features:
  fly-shortcut: true      # 一键接管 /fly [player]
  item-charge: true
  vault-buy: false        # 如仅靠会员每日额度与活动道具充能，可关闭金币直购

extra-max-capacity: "6h"
consume-order: "DAILY_FIRST"

groups:
  # 默认组 · 邮票（无需权限）
  default:
    priority: 1000
    daily-capacity: "5m"
    max-extra-capacity: "2h"
  # 提灯（yess.flight.group.vip）
  vip:
    priority: 999
    daily-capacity: "30m"
    max-extra-capacity: "4h"
  # 怀表（yess.flight.group.vipp）
  vipp:
    priority: 998
    daily-capacity: "60m"
    max-extra-capacity: "8h"
  # 徽印（yess.flight.group.mvp）
  mvp:
    priority: 997
    daily-capacity: "120m"
    max-extra-capacity: "12h"
  # 金钥（yess.flight.group.mvpp）
  mvpp:
    priority: 996
    daily-capacity: "240m"
    max-extra-capacity: -1
  # 管理/活动无限档（yess.flight.group.infinite）
  infinite:
    priority: 1
    daily-capacity: "infinite"
    max-extra-capacity: -1

recovery:
  mode: "DAILY_RESET"
  daily-reset-time: "04:00"
  timezone: "Asia/Shanghai"

consumption:
  base-per-second: 1.0
  consume-while-hovering-only: true
  sprint-multiplier: 1.0  # 与 SweetFlight 习惯对齐，疾飞不额外加倍扣能
  tick-interval-ticks: 20

hooks:
  dominion:
    enabled: true
    require-permission: true
    allow-members: true   # 领地主人、管理员与领地成员免费飞，严防陌生访客蹭飞

fall-protection:
  enabled: true
  duration-seconds: 15
  ground-grace-ticks: 6
  slow-falling-seconds: 3
```

对应 LuckPerms 权限组配置示例：

```text
/lp group vip  permission set yess.flight.group.vip true
/lp group vipp permission set yess.flight.group.vipp true
/lp group mvp  permission set yess.flight.group.mvp true
/lp group mvpp permission set yess.flight.group.mvpp true
```

---

#### 场景 2：体力槽自然回充 + CraftEngine「飞行水晶」道具充能 + 战斗中断 PvP 生存服

适合主打轻RPG与 PvP 冒险的生存服：基础池充当可落地缓慢回充的「短距滑翔体力槽」，长时间高空航行需右键消耗 CraftEngine 自定义「飞行能量水晶」（`pt:flight_crystal`），且空中受到玩家或怪物攻击立即击落并进入战斗冷却：

```yaml
features:
  fly-shortcut: false     # 保持使用 /flight，不抢占其他插件 /fly
  item-charge: true
  vault-buy: false

extra-max-capacity: "2h"
consume-order: "DAILY_FIRST"

groups:
  default:
    priority: 1000
    daily-capacity: "60"      # 60 秒基础体力槽
    max-extra-capacity: "30m"
    regen-per-second: 1.0     # 着地后每秒回充 1 秒
  vip:
    priority: 40
    daily-capacity: "120"
    max-extra-capacity: "2h"
    regen-per-second: 2.0

recovery:
  mode: "PASSIVE_REGEN"
  passive:
    rate-per-second: 1.0
    require-on-ground: true
    delay-after-flight-seconds: 5

consumption:
  base-per-second: 1.0
  consume-while-hovering-only: true
  sprint-multiplier: 1.8
  tick-interval-ticks: 10     # 每 0.5 秒丝滑刷新体力条

combat:
  cancel-on-pvp: true
  cancel-on-pve: true
  cooldown-seconds: 12
  grant-fall-protection: true
  include-tamed-pets: true

fall-protection:
  enabled: true
  duration-seconds: 15
  ground-grace-ticks: 6
  slow-falling-seconds: 2

item-charge:
  allow-right-click: true
  right-click-only-custom-or-sneak: true
  items:
    flight_crystal:
      craftengine-id: "pt:flight_crystal"
      energy: 300
      name: "<aqua>飞行能量水晶"
    flight_shard:
      craftengine-id: "pt:flight_shard"
      energy: 60
      name: "<light_purple>微光翼晶"
    phantom_membrane:
      material: "PHANTOM_MEMBRANE"
      energy: 30
      name: "<gray>幻翼膜"
```

---

#### 场景 3：跨服群组资源服高倍率耗能 + Vault 金币购能经济回收

适合共享 MySQL + Redis 跨服总线的多服群组：大厅世界免费飞（`0.0x`），主世界标准消耗（`1.0x`），资源服高危维度（下界/末地）采用高倍率消耗，竞技场完全禁飞，同时开放 `/flight buy` 作为服务器长线金币回收出口：

```yaml
features:
  fly-shortcut: true
  item-charge: true
  vault-buy: true

extra-max-capacity: "12h"
consume-order: "DAILY_FIRST"

recovery:
  mode: "BOTH"                # 每日 04:00 补满基础池 + 日间落地缓慢回充
  daily-reset-time: "04:00"
  timezone: "Asia/Shanghai"
  passive:
    rate-per-second: 0.25
    require-on-ground: true
    delay-after-flight-seconds: 8

consumption:
  base-per-second: 1.0
  consume-while-hovering-only: true
  sprint-multiplier: 1.5
  tick-interval-ticks: 20

worlds:
  mode: "HANDLE_ALL"
  whitelist: []
  blacklist:
    - "world_arena"
    - "world_dungeon"
  multipliers:
    world_lobby: 0.0          # 大厅世界免费飞行
    world: 1.0
    world_nether: 1.5         # 下界 1.5 倍耗能
    world_the_end: 2.0        # 末地 2.0 倍耗能

vault-buy:
  price-per-energy: 15.0      # 每 1 秒飞行能量售价 15 金币（1 分钟 = 900 金币）
  min-amount: 30
  max-amount: 3600
  currency-symbol: "金币"

persistence:
  flush-interval-seconds: 20
```

> 跨服部署时请确保所有子服的 `config.yml` 指向同一共享 MySQL、开启 `cross-server.enabled: true`（推荐 `redis`），且各子服 `modules/flight.yml` 中 `recovery.daily-reset-time` 与 `recovery.timezone` 保持一致。

---

### 常见问题排查

| 问题现象 | 排查方向与解决方法 |
| :--- | :--- |
| 我是 OP，为什么 `/flight status` 显示所属权限组为 `default` 而不是 `infinite`？ | 这是本模块刻意设计的 **OP 防误判机制**：OP 不会因默认通配自动命中 `yess.flight.group.<group>` 或 `yess.flight.infinite`。请使用 LuckPerms 显式授予节点（如 `/lp user <玩家> permission set yess.flight.infinite true`）。 |
| 开启 `flight` 后输入 `/fly` 提示未知命令或触发了其他插件的飞行 | 1. 本模块默认主命令为 `/flight`（`/fe`、`/flyenergy`），`features.fly-shortcut` 默认为 `false` 避免冲突；<br>2. 如需让 `flight` 接管 `/fly`，请先停用 `SweetFlight` 并在 `modules/player-utility.yml` 关闭 `features.fly: false`，再将 `modules/flight.yml` 的 `features.fly-shortcut` 设为 `true` 并执行 `/yess reload flight`。 |
| 玩家在自己的 Dominion 领地无法免费飞，或担心陌生访客进来蹭飞 | 1. 确认 `hooks.dominion.enabled: true` 与 `require-permission: true`；<br>2. 领地主人始终可免费飞；若 Dominion 开启了内置 `fly` 旗标，遵循该领地的 `FLY` 权限；若 Dominion 关闭了内置 `fly` 旗标，仅放行领地主人、管理员及（`allow-members: true` 时的）领地成员，陌生访客已被源码严格拦截。 |
| 玩家手持原版幻翼膜右键直接充能没反应，但 `/flight charge` 可以 | `item-charge.right-click-only-custom-or-sneak` 默认为 `true`（防日常使用原版建材误烧），纯原版材质需**潜行 + 主手右键**触发，自定义物品（`craftengine-id` 或 `custom-model-data`）才允许直接右键。如需取消潜行要求，可将该项改为 `false` 并重载。 |
| 担心服务器里的 CraftEngine / 第三方插件自定义道具被误烧，或手持飞行水晶开箱子时误触发充能 | 多重防护已全部内置：① 只要被识别为 CraftEngine 自定义物品，**绝不回退匹配原版 `material` 规则**；② 纯原版材质规则严禁匹配带 `CustomModelData` 的第三方插件物品；③ 未潜行右键箱子/门/工作台等可交互方块时自动放行原版交互不消耗水晶；④ 命中充能道具后具备 **`350ms` 防手抖冷却**，防止长按连烧多件高价值道具；⑤ 创造/旁观模式与打开外部容器界面时自动禁止充能。 |
| 执行 `/flight buy 60` 提示「服务器未安装 Vault 或未启用经济插件」 | 确认服务端已同时安装 `Vault` 与具体经济提供插件（如 XConomy、CMI Economy、EssentialsX Economy 等），且经济插件已成功向 Bukkit `ServicesManager` 注册并处于 `isEnabled() == true` 状态。 |
| 已经在 `modules/flight.yml` 允许了某世界飞行，为什么玩家进去还是被强制停飞？ | 检查是否同时启用了 YEss `world` 模块并在 `modules/world.yml` 对该世界配置了 `allow-fly: false`；`flight` 尊重 `world` 模块的禁飞裁决，不会越权覆盖（放行需调整 `world.yml` 或授予 `yess.world.bypass.fly`）。 |
| 跨服切服后能量余额偶尔不同步，或管理改完能量远端没刷新 | 1. 检查所有子服是否共用同一 MySQL 数据库且 `storage.table-prefix` 一致；<br>2. 确认 `cross-server.enabled: true`（生产环境推荐 `transport: redis`）；<br>3. 检查各子服服务器系统时钟是否已通过 NTP 对齐——跨服 `energy_sync` 使用 `updatedAt` 单调时间戳防回滚，若两台宿主机时钟偏差较大可能导致新包被误判为旧包丢弃。 |
| 运行中执行 `/yess module disable flight` 热停用或直接关服，空中玩家会摔死或丢数据吗？ | 不会。`onModuleDisable()` 仅落盘已完成水合（`hydrated`）且未切出的在线记录：热停用时通过插件级 `scheduler()` 隐藏全员 BossBar、关闭托管飞行并对空中玩家施加 `max(slow-falling-seconds, duration-seconds)` 秒足额缓降，同时事务化异步批量落盘；服务器关服时自动转为同步事务批量落盘，确保最后 30 秒数据零丢失。 |
