# `warp` — 公共地标模块

> 返回总览：[README.md](../../README.md) | 模块索引：[modules/README.md](README.md) | 存储与跨服：[storage-and-cross-server.md](../storage-and-cross-server.md)

---

## 1. 模块概览

- **模块 ID**：`warp`（所属功能组：`TeleportModuleGroup`）
- **默认状态**：**默认关闭（`enabled: false`）**
- **配置文件**：`plugins/YEss/modules/warp.yml`
- **核心能力**：
  - 全网共享的跨服公共地标系统：任意子服设立的地标均自动广播同步至全网内存缓存，玩家输入 `/warp <地标名>` 即可跨服直达目标节点坐标。
  - `/setwarp <name> [description...]` 支持 YLib 贪婪字符串参数，可填写包含空格的完整中文描述，并在 `/warps` 列表中附带 MiniMessage 一键点击 `[传送]` 按钮。
  - 支持两种权限模式：全员通用地标模式与按地标独立权限模式（`yess.warp.use.<地标名>` / `yess.warp.use.*`），且 `/warps` 与 Tab 补全自动按玩家权限过滤隐藏无权地标。
  - 支持管理员执行 `/warp <name> <player>` 跨服将指定玩家拉送至公共地标。
- **共存建议**：
  - 若已有 `HuskHomes` 或其他地标插件接管 `/warp` 与 `/warps`，保持本模块 `false` 即可完全避让。
  - 本模块可与 `sign-ext` 模块的 `[Warp]` 交互木牌零耦合联动（木牌通过引导玩家执行 `/warp <name>` 触发，天然遵守权限、预热与冷却）。

---

## 2. 快速启用

### 方式一：在线热启用（推荐）

```text
/yess module enable warp
```

启用后自动初始化 `{prefix}warps` 表、释放 `plugins/YEss/modules/warp.yml` 并异步预热全量地标缓存。

### 方式二：修改 `config.yml`

```yaml
modules:
  warp: true
```

保存后执行 `/yess reload`；调整配置或手动改库后可执行 `/yess reload warp` 刷新地标缓存。

---

## 3. 命令与权限清单

### 命令表

| 命令 / 用法 | 别名 | 功能说明 | 权限节点 | 默认权限 | 支持对象 / 跨服说明 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `/setwarp <name> [description...]` | — | 在当前位置创建或覆盖公共地标（可选多词描述，最长 255 字符） | `yess.warp.set` | `op` | 仅玩家；保存后广播跨服同步缓存 |
| `/warp` | — | 无参数时等同于 `/warps`，展示当前可用的地标列表 | `yess.warp.use` | `true` | 玩家/控制台 |
| `/warp <name>` | — | 传送自己至指定公共地标（受读条预热、冷却与独立地标权限控制） | `yess.warp.use`（及可选 `yess.warp.use.<name>`） | `true` | 仅玩家；Tab 补全自动按权限过滤；支持跨服直达 |
| `/warp <name> <player>` | — | 管理员立即将指定玩家传送至指定地标（无预热） | `yess.warp.others` | `op` | 玩家/控制台；支持全网在线玩家补全与跨服拉送 |
| `/delwarp <name>` | `/rmwarp` | 删除指定公共地标 | `yess.warp.delete` | `op` | 玩家/控制台；删除后广播全网清除缓存 |
| `/warps` | — | 列出当前玩家有权访问的全部公共地标（带点击直传按钮） | `yess.warp.list` | `true` | 玩家/控制台 |

### 附加权限节点

| 权限节点 | 默认权限 | 功能说明 |
| :--- | :--- | :--- |
| `yess.warp.use.<name>` | — | 当 `per-warp-permission: true` 或该地标在数据库中 `permission_required = true` 时校验此独立权限（`<name>` 为小写地标名） |
| `yess.warp.use.*` | `op`（`yess.admin` 放行） | 放行全部公共地标的独立权限校验 |
| `yess.warp.bypass-warmup` | `op`（`yess.admin` 放行） | 跳过 `/warp` 读条预热（同时兼容 `yess.teleport.bypass.warmup`） |
| `yess.warp.bypass-cooldown` | `op`（`yess.admin` 放行） | 忽略 `/warp` 冷却时间（同时兼容 `yess.teleport.bypass.cooldown`） |

---

## 4. 配置文件详解（`modules/warp.yml`）

### 配置项说明表

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `max-name-length` | Integer | `32` | 地标名最大长度（`1~64`，正则 `^[a-zA-Z0-9_\-\u4e00-\u9fa5]{1,32}$`） |
| `per-warp-permission` | Boolean | `false` | `true` 时全局强制要求所有地标均校验 `yess.warp.use.<name>`；`false` 时仅校验数据库中 `permission_required = 1` 的地标 |
| `default-permission-required` | Boolean | `false` | 使用 `/setwarp` 新建/更新地标时，写入数据库字段 `permission_required` 的默认值 |
| `default-description` | String | `"公共地标"` | 当地标未填写描述时，`/warps` 列表显示的默认描述文本 |
| `teleport.warmup-seconds` | Integer | `3` | `/warp` 传送前读条预热秒数（`0` 为立即传送） |
| `teleport.cooldown-seconds` | Integer | `5` | `/warp` 传送冷却秒数（`0` 为无冷却） |
| `teleport.cancel-on-move` | Boolean | `true` | 读条期间移动是否取消 |
| `teleport.cancel-on-damage` | Boolean | `true` | 读条期间受伤是否取消 |
| `teleport.safe-location` | Boolean | `true` | 落地前是否启用同区块安全落点检查 |
| `messages.*` | Section | 见模板 | 模块专属 MiniMessage 文案与地标列表模板 `list-entry` |

> 预热倒计时每秒展示模式（`ACTION_BAR` / `TITLE` / `SUBTITLE` / `CHAT` / `NONE`）与全套传送音效（`warmup-tick` / `complete` / `cancelled`）在核心 `config.yml` 的 `teleport:` 节点统一配置，详见 [架构与开发者指南](../architecture.md)。

### 典型 YAML 配置示例

```yaml
max-name-length: 32
per-warp-permission: false
default-permission-required: false
default-description: "公共地标"

teleport:
  warmup-seconds: 3
  cooldown-seconds: 5
  cancel-on-move: true
  cancel-on-damage: true
  safe-location: true
```

---

## 5. 数据存储与跨服机制

### 数据表 `{prefix}warps`

首次启用由 `SchemaMigration`（命名空间 `yess:warp`）自动创建，兼容 SQLite 与 MySQL：

| 字段 | 类型（SQLite / MySQL） | 说明 |
| :--- | :--- | :--- |
| `warp_name` | `VARCHAR(64) PK` | 规范化小写地标名 |
| `server` | `VARCHAR(64)` | 所在服务器 `server-id` |
| `world` | `VARCHAR(128)` | 世界名 |
| `x`, `y`, `z` | `DOUBLE` | 坐标 |
| `yaw`, `pitch` | `FLOAT` | 视角朝向 |
| `description` | `VARCHAR(255)` | 地标描述（默认 `''`） |
| `permission_required` | `BOOLEAN` / `TINYINT(1)` | 是否要求 `yess.warp.use.<name>` 独立权限（默认 `0`） |
| `created_by` | `VARCHAR(64)` | 创建者名称 |
| `updated_at` | `BIGINT` | 最近更新毫秒时间戳 |

### 跨服消息频道（`mod:warp`）

| 动作（`action`） | 发送方式 | 行为说明 |
| :--- | :--- | :--- |
| `sync_warp` | 全网广播 | `/setwarp` 写入数据库后广播完整地标信息，其余节点即时更新 `warpCache` |
| `delete_warp` | 全网广播 | `/delwarp` 成功后广播删除对应地标缓存 |
| `force_warp` | 定向投递至目标玩家所在服 | 管理员执行 `/warp <name> <远端玩家>` 时，通知远端服对目标玩家立即执行跨服传送 |

---

## 6. PlaceholderAPI 变量

本模块**不注册额外专属 PlaceholderAPI 变量**。可在菜单或公告中使用核心变量（如 `%yess_server_id%`、`%yess_online_network%`）。

---

## 7. 实用场景示例与常见问题排查

### 实用场景示例

#### 场景 1：创建带多词描述的跨服商业街与副本入口地标
```text
# 在主城子服 (lobby) 设置主商业街：
/setwarp market 主城玩家交易市场与拍卖行

# 在副本子服 (dungeon) 设置限时副本入口：
/setwarp boss_ruin 远古遗迹 Boss 挑战入口（建议 4 人小队）
```
玩家在任何子服输入 `/warps`，即可看到全部地标与对应子服信息，点击 `[传送]` 按钮直接跨服跳转。

#### 场景 2：只对 VIP 专属地标加权限锁（其余地标全员开放）
1. 保持 `per-warp-permission: false`（普通地标只需默认权限 `yess.warp.use`）。
2. 创建地标前临时将 `default-permission-required` 改为 `true` 并执行 `/yess reload warp`，然后执行 `/setwarp vip_lounge VIP 专属休息区`，建好后可将配置改回 `false`（或直接在数据库中将 `vip_lounge` 的 `permission_required` 设为 `1` 后 `/yess reload warp`）。
3. 在 LuckPerms 中为 VIP 组授予 `yess.warp.use.vip_lounge`，普通玩家的 `/warps` 列表和 Tab 补全会自动隐藏该地标。

### 常见问题排查

| 问题 | 排查方向与解决 |
| :--- | :--- |
| 玩家执行 `/warps` 看不到刚创建的地标 | 检查 `per-warp-permission` 是否为 `true`，或该地标 `permission_required` 是否为 `1`；确认玩家具备对应 `yess.warp.use.<地标名>` 权限。 |
| 跨服创建地标后另一节点看不到 | 确认两服是否连接同一 MySQL 且 `cross-server.enabled: true`；若仅共用 MySQL 未开总线，在目标服执行 `/yess reload warp` 即可从库重新加载。 |
| `/setwarp` 提示无效地标名 | 地标名仅允许中英文、数字、下划线 `_` 与连字符 `-`（`1~32` 字符且不超过 `max-name-length`），不可包含特殊符号。 |
