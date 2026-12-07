# `spawn` — 主城与重生点模块

> 返回总览：[README.md](../../README.md) | 模块索引：[modules/README.md](README.md) | 存储与跨服：[storage-and-cross-server.md](../storage-and-cross-server.md)

---

## 1. 模块概览

- **模块 ID**：`spawn`（所属功能组：`TeleportModuleGroup`）
- **默认状态**：**默认关闭（`enabled: false`）**
- **配置文件**：`plugins/YEss/modules/spawn.yml`
- **核心能力**：
  - 支持 **全局跨服主城**（`global-spawn: true`，全网共享同一个主城，任意子服执行 `/spawn` 自动切服精准落地）与 **本服独立主城**（`global-spawn: false`，每个子服按各自 `server-id` 独立维护）。
  - 集成核心安全传送管线，支持读条预热、移动/受伤打断、同区块安全落点检测、冷却限制以及管理员跨服拉送他人回主城。
  - 支持首次入服自动传送主城（依托核心 `player_kv` 跨服严格去重：同服主城优先在登录出生定位事件直达零途经/零闪烁，延迟或跨服路径则纳入 `CrossServerTeleportService` 入服重定向窗口，与 `world` 模块首进动作链零竞态；**仅在主城存在且传送/直达成功后才写入完成标记**，失败时输出控制台 `WARNING` 排查日志）、每次入服自动回主城（适合大厅服）与三平台兼容死亡重生回主城（Paper / Canvas 零闪烁直达，原版 Folia 自动异步传送兜底，可选优先尊重玩家床/重生锚）。
- **共存建议**：
  - 若服务器已安装 `HuskHomes` 或 `EssentialsX Spawn` 并由它们负责 `/spawn` 与重生逻辑，保持本模块为 `false` 即可零冲突共存。
  - 在多服群组中，可仅在大厅服或所有未安装 HuskHomes 的子服单独启用本模块。

---

## 2. 快速启用

### 方式一：在线热启用（推荐）

```text
/yess module enable spawn
```

启用后自动初始化 `{prefix}spawns` 数据表、释放默认配置 `plugins/YEss/modules/spawn.yml`，并将 `config.yml` 更新为 `spawn: true`。

### 方式二：修改 `config.yml`

```yaml
modules:
  spawn: true
```

保存后执行 `/yess reload`；修改 `plugins/YEss/modules/spawn.yml` 后可执行 `/yess reload spawn` 立即刷新缓存与策略。

---

## 3. 命令与权限清单

### 命令表

| 命令 / 用法 | 别名 | 功能说明 | 权限节点 | 默认权限 | 支持对象 / 跨服说明 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `/setspawn` | — | 将当前站立坐标（含朝向 `yaw`/`pitch`）设为主城出生点 | `yess.spawn.set` | `op` | 仅玩家；写入后自动广播跨服刷新缓存 |
| `/spawn` | — | 传送自己至主城出生点（受读条预热与冷却控制） | `yess.spawn.use` | `true` | 仅玩家；全局主城模式下自动跨服落地 |
| `/spawn <player>` | — | 管理员立即将指定在线玩家传送至主城（无预热） | `yess.spawn.others` | `op` | 玩家/控制台；支持全网跨服 Tab 补全与跨服拉送 |

### 附加权限节点

| 权限节点 | 默认权限 | 功能说明 |
| :--- | :--- | :--- |
| `yess.spawn.bypass-warmup` | `op`（仅检查，`yess.admin` 放行） | 跳过 `/spawn` 读条预热（同时兼容全局 `yess.teleport.bypass.warmup`） |
| `yess.spawn.bypass-cooldown` | `op`（仅检查，`yess.admin` 放行） | 忽略 `/spawn` 冷却时间（同时兼容全局 `yess.teleport.bypass.cooldown`） |
| `yess.spawn.bypass-join` | `op`（仅检查，`yess.admin` 放行） | 当 `join.enabled: true` 时，拥有此权限的玩家入服不强制拉回主城 |

---

## 4. 配置文件详解（`modules/spawn.yml`）

### 配置项说明表

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `global-spawn` | Boolean | `true` | `true` 时全网共用 `spawn-key` 对应的全局主城；`false` 时按当前节点 `server-id` 读写本服独立主城 |
| `spawn-key` | String | `"default"` | 全局主城在 `{prefix}spawns` 表中的键名（自动转小写，仅 `global-spawn: true` 生效） |
| `teleport.warmup-seconds` | Integer | `3` | `/spawn` 传送前读条预热秒数（`0` 表示立即传送） |
| `teleport.cooldown-seconds` | Integer | `5` | `/spawn` 传送成功后触发的冷却秒数（`0` 表示无冷却；传送失败或被取消不扣冷却） |
| `teleport.cancel-on-move` | Boolean | `true` | 读条期间移动超过 `0.25` 格是否取消传送 |
| `teleport.cancel-on-damage` | Boolean | `true` | 读条期间受到伤害是否取消传送 |
| `teleport.safe-location` | Boolean | `true` | 落地前是否在同区块内执行安全落点检查（同时作用于 `/spawn`、首登/每次入服自动回主城与跨服重生传送） |
| `first-join.enabled` | Boolean | `true` | 新玩家首次入服是否自动静默传送至主城（同服主城优先经由 `AsyncPlayerSpawnLocationEvent` / `PlayerSpawnLocationEvent` 直达零途经，其余场景走延迟传送并登记入服重定向窗口；仅当直达或传送返回 `SUCCESS` / `TRANSFERRED_CROSS_SERVER` 后才写入 `first_join_done`，失败输出 `WARNING` 日志） |
| `first-join.delay-ticks` | Long | `3` | 当无法在登录出生定位阶段直达（如跨服主城、延迟回落或服务端未派发出生定位事件）时，首次入服与每次入服自动回主城的延迟 tick 数（最低 `1`） |
| `join.enabled` | Boolean | `false` | 是否每次登录都强制传送至主城（适合大厅服，拥有 `yess.spawn.bypass-join` 可跳过） |
| `respawn.enabled` | Boolean | `true` | 玩家死亡重生时是否自动回到主城（基于 YLib 三平台重生桥接：Paper/Canvas 同服主城零闪烁直达，原版 Folia 自动 `teleportAsync` 兜底；跨服主城在 `onPostRespawn` 阶段延迟 `2` tick 切服落地） |
| `respawn.respect-bed-spawn` | Boolean | `true` | 若玩家存在有效床或重生锚重生点，是否优先使用原版重生点而非主城 |
| `messages.*` | Section | 见模板 | 模块专属 MiniMessage 提示文案（省略 `messages.prefix` 时继承核心前缀） |

> 预热倒计时每秒展示模式（`ACTION_BAR` / `TITLE` / `SUBTITLE` / `CHAT` / `NONE`）与全套传送音效（`warmup-tick` / `complete` / `cancelled`）在核心 `config.yml` 的 `teleport:` 节点统一配置，详见 [架构与开发者指南](../architecture.md)。`first-join` 静默传送默认跳过倒计时与音效。

### 典型 YAML 配置示例

```yaml
global-spawn: true
spawn-key: "default"

teleport:
  warmup-seconds: 3
  cooldown-seconds: 5
  cancel-on-move: true
  cancel-on-damage: true
  safe-location: true

first-join:
  enabled: true
  delay-ticks: 3

join:
  enabled: false

respawn:
  enabled: true
  respect-bed-spawn: true
```

---

## 5. 数据存储与跨服机制

### 数据表与 KV 存储

1. **独立表 `{prefix}spawns`**（首次启用通过 `SchemaMigration` 命名空间 `yess:spawn` 自动建表，兼容 SQLite & MySQL）：
   | 字段 | 类型（SQLite / MySQL） | 说明 |
   | :--- | :--- | :--- |
   | `spawn_key` | `VARCHAR(64) PK` | 主城键名（全局模式为 `spawn-key`，独立模式为 `server-id`，均规范为小写） |
   | `server` | `VARCHAR(64)` | 主城所在服务器 `server-id` |
   | `world` | `VARCHAR(128)` | 世界名 |
   | `x`, `y`, `z` | `DOUBLE` | 精确坐标 |
   | `yaw`, `pitch` | `FLOAT` | 视角朝向 |
   | `updated_at` | `BIGINT` | 最近更新毫秒时间戳 |
2. **核心表 `{prefix}player_kv`**：
   - `namespace = "spawn"`，`k = "first_join_done"`，`v = "true"`：仅当新玩家首次入服主城传送实际成功（`SUCCESS` 或 `TRANSFERRED_CROSS_SERVER`）后才写入该标记，避免进入其他子服时重复触发；若因主城未设置、世界未加载、落点不安全或跨服未开启导致失败，则不会提前落标并在控制台输出 `WARNING` 日志。

### 三平台登录出生直达与 `world` 模块零竞态协同

当同时启用 `spawn`（如主城位于独立世界 `worlds_city`）与 `world`（如默认主世界 `world` 配置了 `on-first-enter: ['[delay:1][player] rtp']`）时，本模块通过双道防线保障新玩家不会途经污染 `world`：

1. **第一道防线（登录出生定位零途经直达）**：动态反射适配服务端登录出生定位事件——Canvas 26.x / Paper 1.21.9+ 优先监听 `AsyncPlayerSpawnLocationEvent`（不注册已废弃的 Spigot 事件，异步线程绝不访问区块方块），Paper 1.21.4–1.21.8 自动回退 `PlayerSpawnLocationEvent`（非 Folia 主线程可选校验同区块安全落点）。同服主城且无待领取跨服票据时直接在配置/出生定位阶段把玩家落地坐标设为目标主城，`PlayerJoinEvent` 仅补写 `first_join_done = true` 并跳过二次传送。
2. **第二道防线（入服重定向窗口保护）**：若为跨服主城、缓存冷启动或服务端未派发出生定位事件而走 `PlayerJoinEvent` 延迟回主城路径，`SpawnModule#onPlayerJoin`（`EventPriority.HIGH`）会早于 `WorldModule`（`MONITOR`）在 `CrossServerTeleportService` 登记入服重定向窗口（`beginJoinRedirectCheck` / `isJoinRedirecting` / `awaitJoinSettlement`）。在确认落地目标主城或跨服切出前，`WorldModule` 不会对途经默认世界触发 `on-first-enter` / `on-enter` / `on-leave`，也不会污染 `{prefix}world_visits` 与 `{prefix}world_last_locations`。

### 三平台死亡重生兼容机制（Paper / Folia / Canvas）

本模块通过 YLib 跨平台重生事件桥接（`EssModule#onRespawn` / `EssModule#onPostRespawn`）统一处理死亡回主城，无需额外配置即可自动适配三大服务端核心：

- **Paper / Spigot**：监听标准 `PlayerRespawnEvent` 原地改写同服重生点（零闪烁直达），跨服主城则在 `PlayerPostRespawnEvent`（纯 Spigot 为下一 tick 实体线程）延迟 `2` tick 执行跨服传送。
- **Canvas**：动态桥接 `PlayerRespawnAsyncEvent` 与 `PlayerPostRespawnAsyncEvent`，同服主城同样零闪烁直达，跨服主城在玩家实体线程安全触发切服。
- **原版 Folia**：在原生重生事件未派发时由 YLib 死亡复活轮询兜底，同服主城自动经由 `UniversalScheduler#teleportAsync` 落地，跨服主城在 `onPostRespawn` 阶段触发切服，且保留床/重生锚识别与零重复触发保护。

### 跨服消息频道（`mod:spawn`）

| 动作（`action`） | 发送方式 | 行为说明 |
| :--- | :--- | :--- |
| `sync_spawn` | 全网广播 | 执行 `/setspawn` 保存入库后广播新坐标，其余节点立即更新内存 `spawnCache` |
| `force_spawn` | 定向投递至目标玩家所在服 | 管理员执行 `/spawn <远端玩家>` 时，通知目标所在节点在玩家实体线程立刻发送提示并执行跨服传送 |

---

## 6. PlaceholderAPI 变量

本模块**不注册额外专属 PlaceholderAPI 变量**。可搭配 YEss 核心内置变量使用：

- `%yess_server_id%` — 当前子服标识
- `%yess_player_server%` — 玩家所在子服标识
- `%yess_online_network%` / `%yess_online_local%` — 全网 / 本服在线人数

---

## 7. 实用场景示例与常见问题排查

### 实用场景示例

#### 场景 1：多服群组共享「大厅主城」
1. 所有子服配置共享 MySQL 与 Redis 跨服总线，并将 `modules/spawn.yml` 保持 `global-spawn: true`、`spawn-key: "default"`。
2. 在大厅服（`server-id: "lobby"`）登录并站在出生点广场执行 `/setspawn`。
3. 玩家无论在 `survival-1` 还是 `resource` 执行 `/spawn`，都会在读条 3 秒后通过 `pending_teleports` 自动切回 `lobby` 并精准落地。
4. 若希望大厅服每次登录强制回广场而生存服不强制：在大厅服的 `modules/spawn.yml` 中单独设置 `join.enabled: true`，生存服保持 `join.enabled: false`。

#### 场景 2：每个子服拥有独立出生点
- 在每个子服的 `modules/spawn.yml` 中设置 `global-spawn: false`，然后分别在各自子服执行 `/setspawn`。数据库会自动以各服的 `server-id` 为 `spawn_key` 独立存储，互不干扰。

### 常见问题排查

| 问题 | 排查方向与解决 |
| :--- | :--- |
| 玩家执行 `/spawn` 提示「尚未设置主城出生点」 | 确认是否在当前模式对应的键下执行过 `/setspawn`（切换 `global-spawn` 布尔值会改变查询键名）；如刚在另一子服设置且未开跨服总线，执行 `/yess reload spawn` 强制从库刷新。 |
| 新玩家首次入服没有被传送到主城 | 查看服务端控制台是否出现 `[spawn] 自动传送失败 (spawn:first-join)` 的 `WARNING` 日志：常见原因包括主城尚未 `/setspawn`、目标世界未加载、主城方块不安全（可修正地形或将 `modules/spawn.yml` 的 `teleport.safe-location` 设为 `false`）或跨服未启用。传送失败时不会提前写入 `first_join_done`。 |
| 跨服死亡重生后没有切回全局主城 | 检查 `respawn.enabled` 是否为 `true`、玩家是否绑定了床/重生锚（`respect-bed-spawn: true` 时会优先回床），以及 `config.yml` 的 `cross-server.enabled` 是否开启。 |
| 每次登录大厅都被强制拉回主城，管理员想停留在施工处 | 为建筑师/管理员授予 `yess.spawn.bypass-join`（或 `yess.admin`）权限节点。 |
