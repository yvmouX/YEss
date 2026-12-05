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
  - 支持首次入服自动传送主城（依托核心 `player_kv` 跨服严格去重，不会因切换子服重复触发）、每次入服自动回主城（适合大厅服）与死亡重生回主城（可选优先尊重玩家床/重生锚）。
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
| `teleport.safe-location` | Boolean | `true` | 落地前是否在同区块内执行安全落点检查 |
| `first-join.enabled` | Boolean | `true` | 新玩家首次入服是否自动静默传送至主城（结合 `player_kv` 跨服去重） |
| `first-join.delay-ticks` | Long | `3` | 首次入服与每次入服自动回主城的延迟 tick 数（最低 `1`，等待客户端完成世界同步） |
| `join.enabled` | Boolean | `false` | 是否每次登录都强制传送至主城（适合大厅服，拥有 `yess.spawn.bypass-join` 可跳过） |
| `respawn.enabled` | Boolean | `true` | 玩家死亡重生时是否自动回到主城（跨服主城将在重生后延迟 `2` tick 切服落地） |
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
   - `namespace = "spawn"`，`k = "first_join_done"`，`v = "true"`：标记玩家已完成全网首次入服回主城，避免进入其他子服时再次触发。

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
| 跨服死亡重生后没有切回全局主城 | 检查 `respawn.enabled` 是否为 `true`、玩家是否绑定了床/重生锚（`respect-bed-spawn: true` 时会优先回床），以及 `config.yml` 的 `cross-server.enabled` 是否开启。 |
| 每次登录大厅都被强制拉回主城，管理员想停留在施工处 | 为建筑师/管理员授予 `yess.spawn.bypass-join`（或 `yess.admin`）权限节点。 |
