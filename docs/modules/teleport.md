# `teleport` — 通用传送、返回与随机传送模块

> 返回总览：[README.md](../../README.md) | 模块索引：[modules/README.md](README.md) | 存储与跨服：[storage-and-cross-server.md](../storage-and-cross-server.md)

---

## 1. 模块概览

- **模块 ID**：`teleport`（所属功能组：`TeleportModuleGroup`）
- **默认状态**：**默认关闭（`enabled: false`）**
- **配置文件**：`plugins/YEss/modules/teleport.yml`
- **核心能力**：
  - 集成 **6 项可独立开关的常用传送工具**（均受 `features.*` 控制，关闭即完全不注册命令与钩子，支持 `/yess reload teleport` 热增删）：
    1. **`/tp`**：管理员跨服传送到玩家，或将玩家 A 跨服传送到玩家 B 身边。
    2. **`/tphere`（别名 `/s`）**：管理员将本服或远端节点玩家直接拉至自己身边。
    3. **`/tppos`**：传送至本服指定世界精确坐标，支持 `~` 与 `~<偏移量>` 相对坐标语法。
    4. **`/top`**：Folia/Canvas 区域线程安全升顶至当前列最高安全方块（自动兼容下界，不会传到 Y=128 基岩层之上）。
    5. **`/back` & `/back death`**：通过核心 `PreTeleportHook` 与 `PlayerDeathEvent` 自动异步持久化上次传送前位置与独立死亡点（`{prefix}death_locations`，不被后续普通传送覆盖），死亡提示按钮直达 `/back death`，支持**跨服返回**与死亡返回独立权限校验。
    6. **`/rtp`（别名 `/wild`、`/wilderness`）**：100% Paper/Folia/Canvas 区域线程安全的异步区块加载（`World#getChunkAtAsync`）随机落点探测，面积均匀采样、遵守世界边界、避开岩浆/水/火/仙人掌/虚空与可选树叶、探测失败不消耗冷却。
- **共存建议**：
  - 若已安装 `HuskHomes` 负责 `/back` 与 `/rtp`，但仍需要轻量 `/tppos` 与 `/top`，可在 `modules/teleport.yml` 中仅开启 `features.tppos: true` 与 `features.top: true`，其余全部设为 `false`。
  - 若希望由原版 `/minecraft:tp` 或其他管理插件接管 `/tp`，可将 `features.tp: false`、`features.tphere: false` 而仅保留 `/back` 与 `/rtp`。

---

## 2. 快速启用

### 方式一：在线热启用（推荐）

```text
/yess module enable teleport
```

启用后自动初始化 `{prefix}back_locations` 与 `{prefix}death_locations` 表并释放 `plugins/YEss/modules/teleport.yml`。

### 方式二：修改 `config.yml`

```yaml
modules:
  teleport: true
```

保存后执行 `/yess reload`；修改 `modules/teleport.yml` 中的任意 `features.*` 子开关或 RTP 参数后，执行 `/yess reload teleport` 即刻动态增删命令与钩子。

---

## 3. 命令与权限清单

### 命令表

| 命令 / 用法 | 别名 | 所属子开关 | 功能说明 | 权限节点 | 默认权限 | 支持对象 / 跨服说明 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `/tp <target>` | — | `features.tp` | 立即传送自己至目标玩家身边 | `yess.teleport.tp` | `op` | 仅玩家；支持全网跨服玩家补全与跨服定位传送 |
| `/tp <target> <destPlayer>` | — | `features.tp` | 将 `target` 立即传送至 `destPlayer` 身边 | `yess.teleport.tp` | `op` | 玩家/控制台；支持双方位于任意不同子服的跨服调度 |
| `/tphere <player>` | `/s` | `features.tphere` | 将指定在线玩家立即拉送至自己身边 | `yess.teleport.tphere` | `op` | 仅玩家；支持跨服拉取远端玩家 |
| `/tppos <x> <y> <z> [world]` | — | `features.tppos` | 传送至精确坐标（支持 `~`、`~10`、`~-5.5` 相对坐标） | `yess.teleport.tppos` | `op` | 仅玩家；本服指定世界（默认当前世界） |
| `/top` | — | `features.top` | 安全传送至当前 `(x, z)` 列最高安全落点（下界自动截断在 `Y <= 123`） | `yess.teleport.top` | `op` | 仅玩家；本服区域线程安全 |
| `/back` | — | `features.back` | 返回上一次传送前位置或最近死亡地点（支持跨服返回） | `yess.teleport.back` | `true` | 仅玩家；若上次记录为死亡点且开启校验，需额外拥有 `yess.teleport.back.death` |
| `/back death` | `/back d` | `features.back` | 直接返回最近一次死亡地点（独立存储，不被后续 `/world` / `/spawn` / `/home` 等普通传送覆盖） | `yess.teleport.back` | `true` | 仅玩家；若开启 `back.require-death-permission` 需同时拥有 `yess.teleport.back.death`；死亡提示点击按钮默认绑定此命令 |
| `/rtp [world]` | `/wild`, `/wilderness` | `features.rtp` | 在当前或指定世界异步探测安全落点并随机传送 | `yess.teleport.rtp` | `true` | 仅玩家；Tab 补全仅显示允许的世界；本服随机探索 |

### 附加权限节点

| 权限节点 | 默认权限 | 功能说明 |
| :--- | :--- | :--- |
| `yess.teleport.back.death` | `op`（`yess.admin` 放行） | 当 `back.require-death-permission: true` 时，允许通过 `/back` 返回死亡地点 |
| `yess.teleport.back.bypass-warmup` | `op`（`yess.admin` 放行） | 跳过 `/back` 读条预热（同时兼容 `yess.teleport.bypass.warmup`） |
| `yess.teleport.back.bypass-cooldown` | `op`（`yess.admin` 放行） | 忽略 `/back` 冷却时间（同时兼容 `yess.teleport.bypass.cooldown`） |
| `yess.teleport.rtp.bypass-warmup` | `op`（`yess.admin` 放行） | 跳过 `/rtp` 读条预热（同时兼容 `yess.teleport.bypass.warmup`） |
| `yess.teleport.rtp.bypass-cooldown` | `op`（`yess.admin` 放行） | 忽略 `/rtp` 冷却时间（同时兼容 `yess.teleport.bypass.cooldown`） |

---

## 4. 配置文件详解（`modules/teleport.yml`）

### 子功能独立开关（`features.*`）

| 子开关 | 默认值 | 关闭后的效果 |
| :--- | :--- | :--- |
| `features.tp` | `true` | 不注册 `/tp` 命令 |
| `features.tphere` | `true` | 不注册 `/tphere` 及别名 `/s` |
| `features.tppos` | `true` | 不注册 `/tppos` 命令 |
| `features.top` | `true` | 不注册 `/top` 命令 |
| `features.back` | `true` | 不注册 `/back` 命令，并立即卸载 `PreTeleportHook`、停止记录传送/死亡返回点 |
| `features.rtp` | `true` | 不注册 `/rtp` 及别名 `/wild`、`/wilderness` |

### 详细参数表

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `tppos.safe-location` | Boolean | `false` | `/tppos` 是否自动修正安全落点（`false` 严格传送到指定坐标） |
| `back.record-on-death` | Boolean | `true` | 玩家死亡时是否自动记录死亡点供 `/back` 与 `/back death` 使用（同步写入独立 `{prefix}death_locations` 表，后续普通传送不会覆盖死亡点） |
| `back.death-notify.enabled` | Boolean | `true` | 玩家死亡记录死亡点后，是否向拥有返回权限（`yess.teleport.back`，开启 `require-death-permission` 时同时校验 `yess.teleport.back.death`）的玩家发送可点击 `/back death` 提示（`messages.back.death-prompt` 留空亦可静默跳过） |
| `back.death-notify.timing` | String | `"ON_RESPAWN"` | 死亡返回提示发送时机：`ON_RESPAWN`（点击重生后发送，位于聊天栏底部方便点击）或 `ON_DEATH`（死亡瞬间立即发送） |
| `back.death-notify.delay-ticks` | Long | `1` | `ON_RESPAWN` 模式下重生后延迟发送 Tick 数（`0` 为立即发送） |
| `back.record-on-back` | Boolean | `true` | 执行 `/back` 时是否也将出发点写入返回记录（支持连续两次 `/back` 来回切换） |
| `back.require-death-permission` | Boolean | `true` | 返回死亡点时是否校验 `yess.teleport.back.death` |
| `back.warmup-seconds` | Integer | `3` | `/back` 读条预热秒数 |
| `back.cooldown-seconds` | Integer | `10` | `/back` 传送成功后的冷却秒数 |
| `back.cancel-on-move` | Boolean | `true` | `/back` 读条期间移动是否取消 |
| `back.cancel-on-damage` | Boolean | `true` | `/back` 读条期间受伤是否取消 |
| `back.safe-location` | Boolean | `true` | `/back` 落地前是否启用同区块安全落点检查 |
| `rtp.world-whitelist` | List\<String\> | `[]` | 允许 `/rtp` 的世界白名单（留空表示除黑名单外全部世界允许） |
| `rtp.world-blacklist` | List\<String\> | `["world_the_end"]` | 禁止 `/rtp` 的世界黑名单（不区分大小写） |
| `rtp.min-radius` | Integer | `100` | 随机采样最小半径（格，面积均匀分布采样） |
| `rtp.max-radius` | Integer | `2500` | 随机采样最大半径（格） |
| `rtp.use-world-spawn-center` | Boolean | `true` | `true` 以目标世界出生点为中心；`false` 使用下方 `center-x` / `center-z` |
| `rtp.center-x` / `rtp.center-z` | Double | `0.0` / `0.0` | 自定义随机中心 X/Z 坐标 |
| `rtp.respect-world-border` | Boolean | `true` | 是否自动将候选坐标裁剪在世界边界（`WorldBorder` 内缩 4 格）以内 |
| `rtp.max-attempts` | Integer | `12` | 异步区块安全落点探测的最大重试次数（全部失败不扣冷却） |
| `rtp.min-y` / `rtp.max-y` | Integer | `-60` / `310` | 允许扫描的 Y 轴区间（下界自动截断在 `Y <= 123` 基岩顶下方） |
| `rtp.avoid-leaves` | Boolean | `true` | 是否避免随机落点落在树叶（`*_LEAVES`）上 |
| `rtp.warmup-seconds` | Integer | `3` | 找到安全落点后的读条预热秒数 |
| `rtp.cooldown-seconds` | Integer | `60` | `/rtp` 成功传送后的冷却秒数 |
| `rtp.cancel-on-move` | Boolean | `true` | `/rtp` 读条期间移动是否取消 |
| `rtp.cancel-on-damage` | Boolean | `true` | `/rtp` 读条期间受伤是否取消 |

> `/back` 与 `/rtp` 等预热倒计时每秒展示模式（`ACTION_BAR` / `TITLE` / `SUBTITLE` / `CHAT` / `NONE`）与全套传送音效（`warmup-tick` / `complete` / `cancelled`）在核心 `config.yml` 的 `teleport:` 节点统一配置，详见 [架构与开发者指南](../architecture.md)。

### 典型 YAML 配置示例（仅保留 `/back` 与 `/rtp`）

```yaml
features:
  tp: false
  tphere: false
  tppos: false
  top: true
  back: true
  rtp: true

back:
  record-on-death: true
  death-notify:
    enabled: true
    timing: "ON_RESPAWN"
    delay-ticks: 1
  record-on-back: true
  require-death-permission: true
  warmup-seconds: 3
  cooldown-seconds: 10
  cancel-on-move: true
  cancel-on-damage: true
  safe-location: true

rtp:
  world-whitelist:
    - "world"
    - "resource"
  world-blacklist:
    - "world_the_end"
  min-radius: 200
  max-radius: 5000
  use-world-spawn-center: true
  respect-world-border: true
  max-attempts: 15
  min-y: -60
  max-y: 310
  avoid-leaves: true
  warmup-seconds: 3
  cooldown-seconds: 60
  cancel-on-move: true
  cancel-on-damage: true
```

---

## 5. 数据存储与跨服机制

### 数据表 `{prefix}back_locations`

首次启用由 `SchemaMigration`（命名空间 `yess:teleport`）自动创建，兼容 SQLite 与 MySQL：

| 字段 | 类型 | 说明 |
| :--- | :--- | :--- |
| `player_uuid` | `VARCHAR(36) PK` | 玩家 UUID |
| `server` | `VARCHAR(64)` | 上次位置所在服务器 `server-id` |
| `world` | `VARCHAR(128)` | 世界名 |
| `x`, `y`, `z` | `DOUBLE` | 坐标 |
| `yaw`, `pitch` | `FLOAT` | 视角朝向 |
| `reason` | `VARCHAR(64)` | 记录原因（`teleport` 或 `death`；首次入服、入服回主城与死亡重生主城自动跳过记录以免覆盖） |
| `updated_at` | `BIGINT` | 更新毫秒时间戳 |

### 数据表 `{prefix}death_locations`

Schema v2 自动创建的独立死亡返回点表，仅在玩家死亡且 `back.record-on-death: true` 时更新，普通传送永不覆盖，供 `/back death`（`/back d`）及死亡提示点击按钮跨服使用：

| 字段 | 类型 | 说明 |
| :--- | :--- | :--- |
| `player_uuid` | `VARCHAR(36) PK` | 玩家 UUID |
| `server` | `VARCHAR(64)` | 死亡位置所在服务器 `server-id` |
| `world` | `VARCHAR(128)` | 世界名 |
| `x`, `y`, `z` | `DOUBLE` | 坐标 |
| `yaw`, `pitch` | `FLOAT` | 视角朝向 |
| `updated_at` | `BIGINT` | 更新毫秒时间戳 |

### 跨服消息频道（`mod:teleport`）

| 动作（`action`） | 发送方式 | 行为说明 |
| :--- | :--- | :--- |
| `remote_tp_loc` | 定向投递至目标玩家所在服 | 管理员跨服 `/tphere` 或 `/tp <远端A> <本服B>` 时，通知远端服将玩家直接传送至指定 `ServerLocation` |
| `remote_tp_player` | 定向投递至目标玩家所在服 | 管理员执行 `/tp <远端A> <远端B>` 时，通知 A 所在服调用 `teleportToPlayer` 定位并传往 B |
| `back_sync` | 全网广播 | 玩家每次更新 `/back` 返回点写库后广播，其他节点按最新时间戳更新内存 `backCache` |
| `death_back_sync` | 全网广播 | 玩家死亡更新独立死亡点写库后广播，其他节点按最新时间戳更新内存 `deathBackCache` |

---

## 6. PlaceholderAPI 变量

本模块**不注册额外专属 PlaceholderAPI 变量**。可结合核心变量 `%yess_server_id%`、`%yess_player_server%` 使用。

---

## 7. 实用场景示例与常见问题排查

### 实用场景示例

#### 场景 1：仅向 VIP 开放死亡 `/back`，普通玩家仅可传送 `/back`
1. 保持 `back.record-on-death: true` 与 `back.require-death-permission: true`。
2. 普通玩家默认拥有 `yess.teleport.back`（从 `/home`、`/warp`、`/spawn` 传走后可用 `/back` 返回出发点），但死亡后尝试 `/back` 会被拦截提示需要 `yess.teleport.back.death`。
3. 在 LuckPerms 为 VIP 组授予 `yess.teleport.back.death` 即可解锁死亡返场能力。

#### 场景 2：资源服安全随机传送配置
- 在资源服启用 `teleport` 并仅开 `features.rtp: true`；设置 `rtp.world-whitelist: ["world"]`、`min-radius: 300`、`max-radius: 6000`、`respect-world-border: true`、`avoid-leaves: true`。
- 玩家在野外搜索落点全程异步加载区块并在区域线程校验方块，不会拉低主线程 TPS，也绝不会掉入岩浆海或海底。

### 常见问题排查

| 问题 | 排查方向与解决 |
| :--- | :--- |
| `/rtp` 经常提示「多次探测均未找到安全落点」 | 检查目标世界是否为海洋/岩浆占比极高、世界边界是否小于 `min-radius`、或 `min-y`/`max-y` 设置过窄；适当调高 `rtp.max-attempts`（如 `16~20`）并放宽采样半径。失败探测不会扣冷却。 |
| 玩家使用其他插件传送后 `/back` 没有记录 | `/back` 通过监听 YEss 核心 `CrossServerTeleportService` 的 `PreTeleportHook` 与 `PlayerDeathEvent` 触发；外部传送插件不会经过 YEss 传送管线。 |
| `/tppos` 传送到空中或地底被自动偏移了位置 | 检查 `tppos.safe-location` 是否被设为 `true`（默认 `false` 会严格传送到指定精确坐标）。 |
