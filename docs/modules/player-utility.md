# `player-utility` — 玩家状态与生存便利工具模块

> 返回总览：[README.md](../../README.md) | 模块索引：[modules/README.md](README.md) | 存储与跨服：[storage-and-cross-server.md](../storage-and-cross-server.md)

---

## 1. 模块概览

- **模块 ID**：`player-utility`（所属功能组：`UtilityModuleGroup`）
- **默认状态**：**默认关闭（`enabled: false`）**
- **配置文件**：`plugins/YEss/modules/player-utility.yml`
- **核心能力**：
  - 集成 **15 项可独立开关的玩家状态与生存便利工具**（全部由 `features.*` 精确控制，关闭即不注册对应命令、监听器与 PAPI 占位符，支持 `/yess reload player-utility` 动态热增删）：
    - **4 项跨服持久化状态**：永久发光 `/glow`、无限夜视 `/nv`、飞行模式 `/fly`、无敌模式 `/god` —— 统一持久化至核心 `{prefix}player_kv` 并通过跨服总线实时同步，重登、切服、重生、切换世界自动按权限策略恢复，并提供 4 个实时 PAPI 占位符。
    - **11 项高频生存与管理便利命令**：戴帽 `/hat`、治疗 `/heal`、饱食 `/feed`、速度调节 `/speed`、装备修复 `/repair`、清空背包 `/clear`、自杀脱困 `/suicide`、个人时间 `/ptime`、个人天气 `/pweather`、延迟查询 `/ping`、附近玩家扫描 `/near`（Folia 多实体线程异步快照采集）。
- **共存建议**：
  - **与 `SweetFlight` 等专业飞行插件共存**：只需将 `modules/player-utility.yml` 中的 `features.fly` 设为 `false`，即不会注册 `/fly` 命令、飞行恢复监听与 `%yess_fly_status%`，其余 14 项工具零冲突照常使用。
  - **与旧版 YEss v1.0.0 迁移**：本模块完整保留 `/glow [player]`（权限 `yess.command.glow`）与 `%yess_glow_status%` 占位符，平滑承接旧配置与菜单。

---

## 2. 快速启用

### 方式一：在线热启用（推荐）

```text
/yess module enable player-utility
```

启用后自动释放 `plugins/YEss/modules/player-utility.yml`、注册所有开启的子功能并为当前在线玩家异步加载持久化状态。

### 方式二：修改 `config.yml`

```yaml
modules:
  player-utility: true
```

保存后执行 `/yess reload`；调整 `features.*` 子开关或冷却/黑名单参数后，执行 `/yess reload player-utility` 实时生效。

---

## 3. 命令与权限清单

> [!NOTE]
> 本模块命令权限节点默认仅 OP（及拥有 `yess.admin` 的管理员）拥有，请按需在权限插件（如 LuckPerms）中为普通玩家或 VIP 组授予对应节点。

### 命令表

| 命令 / 用法 | 别名 | 所属子开关 | 功能说明 | 权限节点 | 默认权限 | 支持对象 / 跨服说明 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `/glow [player]` | — | `features.glow` | 切换永久发光效果（持久化并跨服同步） | `yess.command.glow` / `yess.command.glow.others` | `op` | 自己：玩家；他人：本服在线目标，状态同步全网 |
| `/nv [player]` | `/nightvision` | `features.night-vision` | 切换无限夜视效果（无粒子，可选重生恢复，跨服同步） | `yess.utility.nv` / `yess.utility.nv.others` | `op` | 自己：玩家；他人：本服在线目标，状态同步全网 |
| `/hat` | — | `features.hat` | 将主手持有的物品戴到头盔槽（支持黑名单与防绑定诅咒替换） | `yess.utility.hat` | `op` | 仅玩家；绕过绑定诅咒需 `yess.utility.hat.bypass-curse` |
| `/heal [player]` | — | `features.heal` | 回满最大生命值（可选清除负面药水、灭火、回满饱食度） | `yess.utility.heal` / `yess.utility.heal.others` | `op` | 自己受冷却限制（`yess.utility.heal.bypass-cooldown` 绕过）；他人为本服在线目标 |
| `/feed [player]` | — | `features.feed` | 回满饱食度与配置饱和度 | `yess.utility.feed` / `yess.utility.feed.others` | `op` | 自己受冷却限制（`yess.utility.feed.bypass-cooldown` 绕过）；他人为本服在线目标 |
| `/fly [player]` | — | `features.fly` | 切换飞行模式（持久化、切世界恢复、跨服同步） | `yess.utility.fly` / `yess.utility.fly.others` | `op` | 自己：玩家；他人：本服在线目标，状态同步全网 |
| `/god [player]` | — | `features.god` | 切换无敌模式（拦截一切伤害与可选饥饿消耗，跨服同步） | `yess.utility.god` / `yess.utility.god.others` | `op` | 自己：玩家；他人：本服在线目标，状态同步全网 |
| `/speed <1-10\|reset> [player]`<br>`/speed <walk\|fly> <1-10\|reset> [player]` | — | `features.speed` | 调节行走或飞行速度（`1~10` 线性映射至原版速度，不指定模式时按当前是否飞行自动判断；`reset` 恢复默认） | `yess.utility.speed` / `yess.utility.speed.others` | `op` | 自己：玩家；他人：本服在线目标 |
| `/repair [hand\|all]` | `/fix` | `features.repair` | 修复主手物品耐久（默认 `hand`）或全身背包全部受损装备（`all`） | `yess.utility.repair` / `yess.utility.repair.all` | `op` | 仅玩家；绕过冷却需 `yess.utility.repair.bypass-cooldown` |
| `/clear [player]` | `/ci`, `/clearinventory` | `features.clear` | 清空背包（可配置是否同时清空盔甲槽与副手） | `yess.utility.clear` / `yess.utility.clear.others` | `op` | 自己：玩家；他人：本服在线目标 |
| `/suicide` | — | `features.suicide` | 立即自我了断（卡地形脱困；若处于无敌模式会临时放行扣血并在死亡后保持无敌标记） | `yess.utility.suicide` | `op` | 仅玩家；绕过冷却需 `yess.utility.suicide.bypass-cooldown` |
| `/ptime <time\|reset> [player]` | — | `features.ptime` | 设置客户端个人时间（支持 `day`/`morning`/`noon`/`midday`/`sunset`/`dusk`/`night`/`midnight`/`0~24000`/`reset`） | `yess.utility.ptime` / `yess.utility.ptime.others` | `op` | 自己：玩家；他人：本服在线目标 |
| `/pweather <weather\|reset> [player]` | — | `features.pweather` | 设置客户端个人天气（支持 `clear`/`sun`/`sunny`/`rain`/`storm`/`downfall`/`reset`） | `yess.utility.pweather` / `yess.utility.pweather.others` | `op` | 自己：玩家；他人：本服在线目标 |
| `/ping [player]` | — | `features.ping` | 查看自己或本服其他在线玩家的网络延迟（ms） | `yess.utility.ping` | `op` | 玩家/控制台（查他人） |
| `/near [radius]` | — | `features.near` | 扫描同世界指定半径内的其他玩家并按距离升序展示（自动尊重隐身可见性） | `yess.utility.near` | `op` | 仅玩家；Folia 多实体线程安全采集 |

### 附加绕过权限汇总

| 权限节点 | 功能说明 |
| :--- | :--- |
| `yess.utility.hat.bypass-curse` | 允许 `/hat` 替换带有「绑定诅咒」附魔的头盔 |
| `yess.utility.heal.bypass-cooldown` | 绕过 `/heal` 冷却时间 |
| `yess.utility.feed.bypass-cooldown` | 绕过 `/feed` 冷却时间 |
| `yess.utility.repair.bypass-cooldown` | 绕过 `/repair` 冷却时间 |
| `yess.utility.suicide.bypass-cooldown` | 绕过 `/suicide` 冷却时间 |

---

## 4. 配置文件详解（`modules/player-utility.yml`）

### 子功能独立开关（`features.*`）

15 项子开关默认均为 `true`：`glow`、`night-vision`、`hat`、`heal`、`feed`、`fly`、`god`、`speed`、`repair`、`clear`、`suicide`、`ptime`、`pweather`、`ping`、`near`。将任意项设为 `false` 并 `/yess reload player-utility`，立即卸载对应命令、监听器与 PAPI 占位符。

### 详细参数表

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `glow.require-permission-on-join` | Boolean | `false` | 登录恢复持久化发光状态时，是否要求玩家仍持有 `yess.command.glow` |
| `night-vision.require-permission-on-join` | Boolean | `false` | 登录恢复夜视时，是否要求玩家仍持有 `yess.utility.nv` |
| `night-vision.restore-on-respawn` | Boolean | `true` | 死亡重生后是否经由三平台 `onPostRespawn`（Paper / Folia / Canvas 实体线程安全）自动重新赋予夜视效果（发光与飞行权限也会同步恢复） |
| `fly.require-permission-on-join` | Boolean | `true` | 登录或切换世界恢复飞行状态时，是否要求玩家仍持有 `yess.utility.fly`（防止 VIP 到期后保留飞行） |
| `god.require-permission-on-join` | Boolean | `true` | 登录恢复无敌状态时，是否要求玩家仍持有 `yess.utility.god` |
| `god.prevent-hunger` | Boolean | `true` | 无敌模式下是否同时阻止饥饿度下降 |
| `hat.single-item-only` | Boolean | `true` | 手持物品数量 `> 1` 时仅取 1 个戴到头盔槽（`false` 则整组戴上） |
| `hat.blacklist` | List\<String\> | 基岩/屏障/命令方块等 7 项 | 禁止作为帽子佩戴的原版 `Material` 材质黑名单 |
| `heal.cooldown-seconds` | Long | `60` | `/heal` 冷却秒数（`0` 无冷却） |
| `heal.clear-negative-effects` | Boolean | `true` | `/heal` 是否同时清除所有负面药水效果（Paper `PotionEffectTypeCategory.HARMFUL`） |
| `heal.extinguish-fire` | Boolean | `true` | `/heal` 是否同时扑灭火焰 |
| `heal.restore-food` | Boolean | `true` | `/heal` 是否同时回满饱食度与饱和度 |
| `feed.cooldown-seconds` | Long | `30` | `/feed` 冷却秒数 |
| `feed.saturation` | Double | `20.0` | `/feed` 恢复的饱和度（范围 `0.0~20.0`） |
| `repair.cooldown-seconds` | Long | `120` | `/repair` 冷却秒数（无受损物品时不扣冷却） |
| `repair.blacklist` | List\<String\> | `[]` | 禁止通过 `/repair` 修复的物品材质黑名单 |
| `clear.include-armor` | Boolean | `true` | `/clear` 是否一并清空盔甲槽 |
| `clear.include-offhand` | Boolean | `true` | `/clear` 是否一并清空副手物品 |
| `suicide.cooldown-seconds` | Long | `30` | `/suicide` 冷却秒数 |
| `suicide.broadcast` | Boolean | `false` | `/suicide` 时是否向本服所有玩家广播提示 |
| `near.default-radius` | Integer | `200` | `/near` 不带参数时的默认扫描半径（格） |
| `near.max-radius` | Integer | `1000` | `/near <radius>` 允许的最大扫描半径上限 |
| `near.hide-vanished` | Boolean | `true` | 是否自动隐藏对发送者不可见的隐身玩家（基于 `player.canSee(other)`） |
| `messages.*` | Section | 见模板 | 全部 15 项功能的 MiniMessage 提示文案 |

### 典型 YAML 配置示例（与 `SweetFlight` 共存）

```yaml
features:
  glow: true
  night-vision: true
  hat: true
  heal: true
  feed: true
  fly: false           # 关闭飞行功能，完全交由 SweetFlight 处理
  god: true
  speed: true
  repair: true
  clear: true
  suicide: true
  ptime: true
  pweather: true
  ping: true
  near: true

fly:
  require-permission-on-join: true

repair:
  cooldown-seconds: 300
  blacklist:
    - ELYTRA
    - TRIDENT
```

---

## 5. 数据存储与跨服机制

### 数据持久化

本模块复用核心表 **`{prefix}player_kv`**（`namespace = "player-utility"`）：

| 键 `k` | 值 `v` | 作用 |
| :--- | :--- | :--- |
| `glow` | `"true"` / `"false"` | 永久发光状态 |
| `nv` | `"true"` / `"false"` | 夜视效果状态 |
| `fly` | `"true"` / `"false"` | 飞行权限状态 |
| `god` | `"true"` / `"false"` | 无敌模式状态（`player-info` 模块 `/whois` 也会异步读取此键展示无敌状态） |

### 跨服消息频道（`mod:player-utility`）

| 动作（`action`） | 发送方式 | 行为说明 |
| :--- | :--- | :--- |
| `state_sync` | 全网广播 | 切换 `glow`/`nv`/`fly`/`god` 时携带 `{uuid, key, value}` 广播至全网，各节点即时更新本地内存状态集合；若目标玩家当时在线则切至实体线程应用效果 |

---

## 6. PlaceholderAPI 变量

以下 4 个占位符与各自 `features.*` 子开关**动态绑定**（关闭子开关或停用模块时立即注销）：

| 占位符 | 生效条件 | 返回值 | 说明 |
| :--- | :--- | :--- | :--- |
| `%yess_glow_status%` | `features.glow: true` | `on` / `off` | 玩家当前是否处于发光状态 |
| `%yess_nv_status%` | `features.night-vision: true` | `on` / `off` | 玩家当前是否开启夜视 |
| `%yess_fly_status%` | `features.fly: true` | `on` / `off` | 玩家当前是否开启飞行 |
| `%yess_god_status%` | `features.god: true` | `on` / `off` | 玩家当前是否处于无敌模式 |

---

## 7. 实用场景示例与常见问题排查

### 实用场景示例

#### 场景 1：配合自定义菜单（TrMenu / DeluxeMenus）做开关面板
- 按钮展示当前状态：`当前发光：%yess_glow_status%`、`当前夜视：%yess_nv_status%`。
- 点击按钮引导玩家执行 `/glow` 或 `/nv`，点击后立即更新数据库、广播至所有子服并刷新占位符返回值。

#### 场景 2：为建筑服/RPG 玩家配置便利权限包
```text
/lp group vip permission set yess.command.glow true
/lp group vip permission set yess.utility.nv true
/lp group vip permission set yess.utility.hat true
/lp group vip permission set yess.utility.feed true
/lp group vip permission set yess.utility.ptime true
/lp group vip permission set yess.utility.pweather true
/lp group vip permission set yess.utility.ping true
```

### 常见问题排查

| 问题 | 排查方向与解决 |
| :--- | :--- |
| VIP 过期收回了 `yess.utility.fly`，但重登后玩家仍能飞 | 检查 `fly.require-permission-on-join` 是否保持为 `true`（默认 `true` 会在重登/切服时复核权限，无权限不再赋予飞行）。 |
| `/hat` 手持一组 64 个方块，但背包满时提示无法收纳原有头盔 | 当 `hat.single-item-only: true` 且手里物品数量 `> 1` 时，原头盔无法直接和主手整组交换，必须放入空背包格；空出一格背包或手持 1 个物品即可。 |
| 装备修不动，`/repair` 提示无需修复或被禁止 | 检查该材质是否加入了 `repair.blacklist`，或物品是否为满耐久/不可损耗物品（非 `Damageable`）。 |
