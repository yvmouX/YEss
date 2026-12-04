# `player-info` — 玩家档案、全网在线列表与游玩时长排行模块

> 返回总览：[README.md](../../README.md) | 模块索引：[modules/README.md](README.md) | 存储与跨服：[storage-and-cross-server.md](../storage-and-cross-server.md)

---

## 1. 模块概览

- **模块 ID**：`player-info`（所属功能组：`UtilityModuleGroup`）
- **默认状态**：**默认关闭（`enabled: false`）**
- **配置文件**：`plugins/YEss/modules/player-info.yml`
- **核心能力**：
  - **`/seen <player>`**：异步查询任意在线或离线玩家的全网档案（当前所在节点或已离线时长、首次入服时间、最后在线时间、累计游玩时长；有权限者额外显示最近登录 IP）。
  - **`/whois <player>`**：查询玩家深度信息（UUID、所在子服、实时世界坐标、生命/饱食度、游戏模式、飞行/无敌状态、网络延迟、累计时长、首次入服与 IP）。若目标位于**远端在线节点**，自动通过跨服总线发起实时状态快照查询（默认 1500ms 超时优雅降级基础档案）。
  - **`/list`（别名 `/online`、`/who`）**：按子服分组展示全网在线玩家列表（本服置顶，其余子服按字母序排列，自动尊重本服隐身状态）。
  - **`/playtime [player|top [page]]`（别名 `/pt`）**：查询个人或他人累计游玩时长（实时合并在线未落库增量），并提供全网数据库分页游玩时长排行榜 `/playtime top [page]`。
- **共存建议**：
  - 若你的服务器没有单独的在线列表或游玩时长排行插件，推荐直接启用本模块；它直接复用核心表 `{prefix}players`，零额外建表、零性能开销。
  - 若服务器已有其他插件占用 `/list` 或 `/seen`，可在评估命令归属后再决定是否启用。

---

## 2. 快速启用

### 方式一：在线热启用（推荐）

```text
/yess module enable player-info
```

启用后自动释放 `plugins/YEss/modules/player-info.yml`、注册 4 个查询命令与跨服 `whois` 实时快照应答订阅。

### 方式二：修改 `config.yml`

```yaml
modules:
  player-info: true
```

保存后执行 `/yess reload`；修改时间格式、时区或排行榜页大小后执行 `/yess reload player-info` 立即生效。

---

## 3. 命令与权限清单

> [!NOTE]
> 本模块命令权限节点未预设 `default: true`，默认仅 OP（及拥有 `yess.admin` 的管理员）可用。若要向普通玩家开放 `/list`、`/seen` 或 `/playtime`，请在 LuckPerms 中授予对应节点。

### 命令表

| 命令 / 用法 | 别名 | 功能说明 | 权限节点 | 默认权限 | 支持对象 / 跨服说明 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `/seen <player>` | — | 查询玩家全网在线状态或离线时长、首登/末次登录与游玩时长 | `yess.info.seen` | `op`（需授权） | 玩家/控制台；支持离线玩家档案与跨服在线识别 |
| `/whois <player>` | — | 查看玩家完整档案与实时坐标/血量/游戏模式/飞行/无敌/延迟 | `yess.info.whois` | `op` | 玩家/控制台；自动跨服向远端节点请求实时快照 |
| `/list` | `/online`, `/who` | 按子服分组展示全网在线玩家名单与总人数 | `yess.info.list` | `op`（需授权） | 玩家/控制台；展示全网所有节点在线玩家 |
| `/playtime` | `/pt` | 查看自己的实时累计游玩时长 | `yess.info.playtime` | `op`（需授权） | 仅玩家 |
| `/playtime <player>` | `/pt <player>` | 查询指定在线或离线玩家的累计游玩时长 | `yess.info.playtime.others` | `op` | 玩家/控制台；查自己时放行 |
| `/playtime top [page]` | `/pt top [page]` | 查看全网累计游玩时长排行榜（支持分页） | `yess.info.playtime` | `op`（需授权） | 玩家/控制台；跨服共享数据（依赖共享 MySQL） |

### 附加细分权限

| 权限节点 | 默认权限 | 功能说明 |
| :--- | :--- | :--- |
| `yess.info.seen.ip` | `op`（`yess.admin` 放行） | 在 `/seen` 与 `/whois` 结果中额外显示目标玩家最近一次登录 IP |
| `yess.info.whois.ip` | `op`（`yess.admin` 放行） | 在 `/whois` 结果中额外显示目标玩家最近一次登录 IP |
| `yess.info.list.vanished` | `op`（`yess.admin` 放行） | 忽略 `list.respect-vanish`，在 `/list` 中显示本服隐身玩家 |

---

## 4. 配置文件详解（`modules/player-info.yml`）

### 配置项说明表

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `date-format` | String | `"yyyy-MM-dd HH:mm:ss"` | Java `DateTimeFormatter` 日期时间格式（格式非法时自动回退默认格式） |
| `timezone` | String | `""` | 显示时区（如 `"Asia/Shanghai"`）；留空使用服务端操作系统默认时区 |
| `whois.remote-query-timeout-ms` | Long | `1500` | `/whois` 向远端节点请求实时玩家快照的最大等待时间（毫秒，最低 `200`）；超时后优雅回退仅展示基础档案 |
| `list.respect-vanish` | Boolean | `true` | 玩家执行 `/list` 时是否隐藏本服对发送者不可见（`!sender.canSee(target)`）的隐身玩家 |
| `list.player-separator` | String | `", "` | `/list` 每行中玩家名之间的连接分隔符 |
| `playtime.top-page-size` | Integer | `10` | `/playtime top` 每页展示的排名条数（最低 `1`） |
| `playtime.top-max-entries` | Integer | `100` | `/playtime top` 允许翻页查询的最大总名次上限 |
| `messages.*` | Section | 见模板 | `/seen`、`/whois`、`/list`、`/playtime` 的全部 MiniMessage 展示模板 |

### 典型 YAML 配置示例

```yaml
date-format: "yyyy-MM-dd HH:mm:ss"
timezone: "Asia/Shanghai"

whois:
  remote-query-timeout-ms: 1500

list:
  respect-vanish: true
  player-separator: ", "

playtime:
  top-page-size: 10
  top-max-entries: 100
```

---

## 5. 数据存储与跨服机制

### 数据存储（纯只读复用核心表）

本模块**不新建任何独立数据表**，全部查询异步读取核心表：
- **`{prefix}players`**：`/seen`、`/whois`、`/playtime <player>` 与 `/playtime top` 均基于该表异步查询，同时将本服在线玩家的实时会话增量秒数合并计算。
- **`{prefix}player_kv`**：`/whois` 采集本地/远端实时快照时，异步读取 `namespace = "player-utility", k = "god"` 并结合 `player.isInvulnerable()` 综合判定无敌状态。

### 跨服消息频道（`mod:player-info`）

| 动作（`action`） | 发送方式 | 行为说明 |
| :--- | :--- | :--- |
| `whois_request` | 定向投递至目标玩家所在服 | 发起服发送 `{requestId, targetUuid}` 请求远端实时状态 |
| `whois_response` | 定向回传至发起服 | 目标所在服在玩家实体线程安全采集 `{server, world, x, y, z, health, maxHealth, food, gameMode, allowFlight, flying, godMode, ping}` 后回传 |

> [!TIP]
> 远端节点需同样启用 `player-info` 模块才能响应 `whois_request`；若远端未启用本模块或网络超时，发起服将在 `remote-query-timeout-ms` 后自动展示基础持久化档案并附带提示，不会卡顿或报错。

---

## 6. PlaceholderAPI 变量

本模块**不注册额外专属占位符**，因为 YEss 核心基座已内置以下高频档案与在线变量（无需额外配置即可全局使用）：

| 核心占位符 | 返回值说明 | 示例输出 |
| :--- | :--- | :--- |
| `%yess_playtime%` | 玩家实时累计游玩秒数 | `54320` |
| `%yess_playtime_formatted%` | 格式化后的累计游玩时长 | `15h 5m` |
| `%yess_online_network%` | 全网在线玩家总数 | `42` |
| `%yess_online_local%` | 本服在线玩家数 | `18` |
| `%yess_player_server%` | 玩家当前所在子服 `server-id` | `survival-1` |

---

## 7. 实用场景示例与常见问题排查

### 实用场景示例

#### 场景 1：向全服玩家开放 `/list` 与 `/playtime`，仅管理员可看 IP 与 `/whois`
```text
# 普通玩家组
/lp group default permission set yess.info.list true
/lp group default permission set yess.info.playtime true
/lp group default permission set yess.info.seen true

# 管理员组（可查他人时长、跨服实时状态与登录 IP）
/lp group staff permission set yess.info.whois true
/lp group staff permission set yess.info.whois.ip true
/lp group staff permission set yess.info.seen.ip true
/lp group staff permission set yess.info.playtime.others true
/lp group staff permission set yess.info.list.vanished true
```

#### 场景 2：跨服巡查异常玩家位置与状态
- 管理员在大厅服执行 `/whois BadPlayer`，即使对方在 `survival-2`，大厅服也能实时拉取对方当前世界、精确坐标、血量、游戏模式、是否开飞/无敌及延迟，直接辅助判断是否需要跨服介入处理。

### 常见问题排查

| 问题 | 排查方向与解决 |
| :--- | :--- |
| `/whois` 查询远端玩家总是提示「未获取到远端实时位置，以上为全网基础档案」 | 1. 确认目标所在子服也已启用 `player-info` 模块；<br>2. 若跨服传输为 `mysql_poll`（默认 1000ms 轮询），一次往返可能超过 `1500ms`，请将 `whois.remote-query-timeout-ms` 调大至 `3000~4000` 或改用 `redis`。 |
| `/seen` 或 `/playtime` 查不到某位从未在更新后上过线的老玩家 | `{prefix}players` 表仅在玩家登录安装了 YEss v2.0.0 的节点后写入记录。 |
| `/seen` 时间与本地北京时间差 8 小时 | 服务器操作系统可能为 UTC 时区，请在 `modules/player-info.yml` 中显式设置 `timezone: "Asia/Shanghai"` 并 `/yess reload player-info`。 |
