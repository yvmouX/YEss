# `home` — 玩家之家模块

> 返回总览：[README.md](../../README.md) | 模块索引：[modules/README.md](README.md) | 存储与跨服：[storage-and-cross-server.md](../storage-and-cross-server.md)

---

## 1. 模块概览

- **模块 ID**：`home`（所属功能组：`TeleportModuleGroup`）
- **默认状态**：**默认关闭（`enabled: false`）**
- **配置文件**：`plugins/YEss/modules/home.yml`
- **核心能力**：
  - 完整的跨服玩家家园系统：支持在任意生存子服设置家，并在全网任意子服一键跨服直传回家。
  - 支持动态数字权限上限（`yess.home.limit.<n>` 多重权限自动取最大值）与无限家权限（`yess.home.limit.unlimited`）。
  - 支持世界黑名单（如禁止在末地设家）、同名覆盖策略、单个/多个家默认行为切换、聊天栏 MiniMessage 点击直传列表、管理员跨服查他人家与 `/home <player>:<name>` 传送。
  - 内置内存缓存预热与跨服缓存失效同步（`cache_invalidate`），同时提供 `%yess_home_count%` 与 `%yess_home_max%` 占位符。
- **共存建议**：
  - 若服务器已安装 `HuskHomes` 或 `EssentialsX` 负责家园系统，请保持本模块 `false`，不会抢占 `/home`、`/h`、`/sethome`、`/delhome`、`/homes` 等命令。

---

## 2. 快速启用

### 方式一：在线热启用（推荐）

```text
/yess module enable home
```

启用后自动初始化 `{prefix}homes` 表、释放 `plugins/YEss/modules/home.yml`，并为当前在线玩家预热家园缓存。

### 方式二：修改 `config.yml`

```yaml
modules:
  home: true
```

保存后执行 `/yess reload`；调整上限默认值、世界黑名单或消息文案后执行 `/yess reload home` 即可生效。

---

## 3. 命令与权限清单

### 命令表

| 命令 / 用法 | 别名 | 功能说明 | 权限节点 | 默认权限 | 支持对象 / 跨服说明 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `/sethome [name]` | — | 在当前位置设置或更新家（省略名称时使用 `default-home-name`，默认 `home`；支持中英文、数字、`_`、`-`） | `yess.home.set` | `true` | 仅玩家；增改后自动广播跨服缓存失效 |
| `/home [name]` | `/h` | 传送回指定家；不传名称时若仅 1 个家直接传送，多个家按 `default-home-behavior` 显示列表或传默认家 | `yess.home.use` | `true` | 仅玩家；支持 Tab 补全与跨服直传 |
| `/home <player>:<name>` | `/h <player>:<name>` | 管理员传送至指定玩家（支持离线档案解析）的指定家（无预热） | `yess.home.others` | `op` | 仅玩家；支持跨服直传他人之家 |
| `/delhome <name>` | `/rmhome` | 删除指定名称的家 | `yess.home.delete` | `true` | 仅玩家；支持 Tab 补全与跨服缓存失效 |
| `/homes` | — | 查看自己的家列表（含所在子服、世界、坐标及 MiniMessage 点击 `[传送]` 按钮） | `yess.home.list` | `true` | 仅玩家 |
| `/homes <player>` | — | 管理员查看指定玩家（支持离线玩家）的家列表，点击可直接触发 `/home <player>:<name>` | `yess.home.others` | `op` | 玩家/控制台；支持全网在线玩家 Tab 补全 |

### 附加权限节点

| 权限节点 | 默认权限 | 功能说明 |
| :--- | :--- | :--- |
| `yess.home.limit.<n>` | — | 授予玩家最多可拥有 `<n>` 个家（例如 `yess.home.limit.10`）；若玩家同时拥有多个权限节点，自动取数值最大者 |
| `yess.home.limit.unlimited` | `op`（`yess.admin` 放行） | 解除家数量上限（支持通配符 `yess.home.limit.*`） |
| `yess.home.bypass-world` | `op`（`yess.admin` 放行） | 忽略 `disabled-worlds` 禁止设家世界黑名单 |
| `yess.home.bypass-warmup` | `op`（`yess.admin` 放行） | 跳过 `/home` 读条预热（同时兼容 `yess.teleport.bypass.warmup`） |
| `yess.home.bypass-cooldown` | `op`（`yess.admin` 放行） | 忽略 `/home` 冷却时间（同时兼容 `yess.teleport.bypass.cooldown`） |

---

## 4. 配置文件详解（`modules/home.yml`）

### 配置项说明表

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `default-limit` | Integer | `3` | 玩家无 `yess.home.limit.*` 权限时的默认最大家数量 |
| `default-home-name` | String | `"home"` | 执行 `/sethome` 不传名称时的默认家名 |
| `max-name-length` | Integer | `32` | 家名称最大字符数（有效范围 `1~64`，正则匹配 `^[a-zA-Z0-9_\-\u4e00-\u9fa5]{1,32}$`） |
| `allow-overwrite` | Boolean | `true` | `true` 允许 `/sethome <已有名称>` 直接覆盖更新位置；`false` 时拒绝覆盖 |
| `default-home-behavior` | String | `"list"` | 拥有多个家且执行无参 `/home` 时的行为：`list`（展示可点击列表）或 `default`（优先传送名为 `default-home-name` 的家，不存在再展示列表） |
| `unlimited-display` | String | `"∞"` | 拥有无上限权限时，`/homes` 标题与 `%yess_home_max%` 显示的符号 |
| `disabled-worlds` | List\<String\> | `["world_the_end"]` | 禁止设家的世界名称列表（不区分大小写） |
| `teleport.warmup-seconds` | Integer | `3` | `/home` 读条预热秒数（`0` 为立即传送） |
| `teleport.cooldown-seconds` | Integer | `5` | `/home` 传送冷却秒数（`0` 为无冷却） |
| `teleport.cancel-on-move` | Boolean | `true` | 读条期间移动是否取消 |
| `teleport.cancel-on-damage` | Boolean | `true` | 读条期间受伤是否取消 |
| `teleport.safe-location` | Boolean | `true` | 落地前是否启用同区块安全落点检查 |
| `messages.*` | Section | 见模板 | 模块专属 MiniMessage 文案，含点击直传列表模板 `list-entry` / `list-entry-other` |

> 预热倒计时每秒展示模式（`ACTION_BAR` / `TITLE` / `SUBTITLE` / `CHAT` / `NONE`）与全套传送音效（`warmup-tick` / `complete` / `cancelled`）在核心 `config.yml` 的 `teleport:` 节点统一配置，详见 [架构与开发者指南](../architecture.md)。

### 典型 YAML 配置示例

```yaml
default-limit: 3
default-home-name: "home"
max-name-length: 32
allow-overwrite: true
default-home-behavior: "list"
unlimited-display: "∞"

disabled-worlds:
  - "world_the_end"
  - "resource_nether"

teleport:
  warmup-seconds: 3
  cooldown-seconds: 5
  cancel-on-move: true
  cancel-on-damage: true
  safe-location: true
```

---

## 5. 数据存储与跨服机制

### 数据表 `{prefix}homes`

首次启用由 `SchemaMigration`（命名空间 `yess:home`）建表，兼容 SQLite 与 MySQL：

| 字段 | 类型 | 说明 |
| :--- | :--- | :--- |
| `player_uuid` | `VARCHAR(36)` | 玩家 UUID（与 `home_name` 组成复合主键） |
| `home_name` | `VARCHAR(64)` | 规范化小写家名称（复合主键） |
| `server` | `VARCHAR(64)` | 所在服务器 `server-id` |
| `world` | `VARCHAR(128)` | 世界名 |
| `x`, `y`, `z` | `DOUBLE` | 坐标 |
| `yaw`, `pitch` | `FLOAT` | 视角朝向 |
| `created_at` | `BIGINT` | 创建毫秒时间戳 |
| `updated_at` | `BIGINT` | 更新毫秒时间戳 |

### 跨服消息频道（`mod:home`）

| 动作（`action`） | 发送方式 | 行为说明 |
| :--- | :--- | :--- |
| `cache_invalidate` | 全网广播 | 玩家新增、覆盖或删除家后广播其 `playerUuid`；其他节点立即失效旧缓存，若该玩家在线则异步重载最新家列表 |

跨服回家通过核心 `CrossServerTeleportService` 写入 `pending_teleports` 并经由代理切换至家所在节点后精确落地。

---

## 6. PlaceholderAPI 变量

启用 `home` 模块后自动注册以下 **2 个变量**（模块停用时自动注销）：

| 占位符 | 返回值说明 | 示例输出 |
| :--- | :--- | :--- |
| `%yess_home_count%` | 玩家当前已设置的家数量（读取实时缓存，离线或空返回 `0`） | `2` |
| `%yess_home_max%` | 玩家当前允许设置的最大家数量；拥有无限权限时返回 `unlimited-display`（默认 `∞`），离线玩家回退 `default-limit` | `5` / `∞` |

---

## 7. 实用场景示例与常见问题排查

### 实用场景示例

#### 场景 1：结合 LuckPerms 配置阶梯 VIP 家园上限
```text
# 普通玩家：使用 modules/home.yml 默认 default-limit: 3
# VIP 组（5 个家）：
/lp group vip permission set yess.home.limit.5 true
# MVP 组（10 个家，继承 VIP 组时自动取最大值 10）：
/lp group mvp permission set yess.home.limit.10 true
# 建筑师 / 管理员（无上限）：
/lp group builder permission set yess.home.limit.unlimited true
```
在侧边栏计分板（Scoreboard）或菜单中可直接展示：`家园：%yess_home_count% / %yess_home_max%`。

#### 场景 2：资源服禁止设家，但允许从资源服跨服回生存服的家
- 仅在资源服（`server-id: "resource"`）的 `modules/home.yml` 中，把资源服的世界名加入 `disabled-worlds`（如 `world`、`world_nether`、`world_the_end`）。
- 玩家在资源服无法 `/sethome`，但仍可随时执行 `/home` 一键跨服返回自己在 `survival-1` 设立的家。

### 常见问题排查

| 问题 | 排查方向与解决 |
| :--- | :--- |
| 给了 `yess.home.limit.10` 但显示仍是 `∞` | 检查玩家是否拥有 OP、`yess.admin`、`yess.home.limit.unlimited` 或 `yess.home.limit.*` 权限，这些权限优先级高于数字上限。 |
| 管理员查不到某离线玩家的家 | `/homes <player>` 依赖核心 `{prefix}players` 表将玩家名解析为 UUID，目标玩家至少需要在启用 YEss 后登录过一次服务器，或直接传入完整 UUID（`/homes <uuid>`）。 |
| 家名称带空格报错 | 家名称只允许单 token 且仅支持中英文、数字、下划线与连字符（`1~32` 位，且不超过 `max-name-length`），不可包含空格或冒号 `:`（冒号用于 `/home <player>:<name>` 语法）。 |
