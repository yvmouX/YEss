# 存储引擎与跨服部署指南

> 返回总览：[README.md](../README.md) | 架构与开发：[architecture.md](architecture.md) | 模块总索引：[modules/README.md](modules/README.md)

本文档详细介绍 YEss v2.0.0 的 SQLite / MySQL 双存储配置、数据库表结构与迁移机制、4 种跨服通信传输模式对比与配置示例、Velocity / BungeeCord 代理端配置、全网在线追踪与跨服安全传送管线原理，以及多服集群上线检查清单与常见故障排查。

---

## 1. SQLite 与 MySQL 双引擎配置

YEss 的持久化层由 `StorageManager` 封装 YLib `Database`，通过 `config.yml` 的 `storage:` 节无缝切换单服 SQLite 与多服共享 MySQL。JDBC 驱动（`sqlite-jdbc:3.49.1.0` 与 `mysql-connector-j:9.2.0`）通过 `plugin.yml` 的 `libraries:` 由服务端自动加载，无需手动下载。

### 配置参数说明（`config.yml` → `storage`）

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `storage.type` | String | `"sqlite"` | 存储引擎类型：`sqlite`（单服推荐）或 `mysql`（多服群组必需） |
| `storage.sqlite-file` | String | `"yess.db"` | SQLite 数据库文件名（位于 `plugins/YEss/` 目录下） |
| `storage.table-prefix` | String | `"yess_"` | 所有核心表、迁移表、轮询表与模块表的统一表前缀 |
| `storage.busy-timeout-ms` | Integer | `5000` | SQLite 文件锁等待超时（毫秒，最低 `500`） |
| `storage.mysql.host` | String | `"127.0.0.1"` | MySQL 服务器地址 |
| `storage.mysql.port` | Integer | `3306` | MySQL 端口 |
| `storage.mysql.database` | String | `"minecraft"` | 数据库名称（默认参数含 `createDatabaseIfNotExist=true`，权限允许时自动建库） |
| `storage.mysql.username` | String | `"root"` | MySQL 用户名 |
| `storage.mysql.password` | String | `""` | MySQL 密码 |
| `storage.mysql.pool-size` | Integer | `8` | MySQL 连接池并发上限（YLib 内置公平 `Semaphore(poolSize)` 保护，建议单节点 6~12） |
| `storage.mysql.borrow-timeout-ms` | Long | `5000` | 连接池借出连接的最大等待超时（毫秒，最低 `100`；YLib 默认回退 `10000`） |
| `storage.mysql.parameters` | String | 见下方示例 | JDBC URL 附加参数 |

### 单服 SQLite 推荐配置

```yaml
server-id: "survival-1"

storage:
  type: "sqlite"
  sqlite-file: "yess.db"
  table-prefix: "yess_"
  busy-timeout-ms: 5000

cross-server:
  enabled: false
  transport: "none"
```

### 多服共享 MySQL 推荐配置

> [!IMPORTANT]
> 多服集群部署时，**所有子服必须连接到同一个 MySQL 数据库并使用完全一致的 `storage.table-prefix`**，否则跨服传送票据（`pending_teleports`）、玩家档案、家园、地标、世界上次位置/出生点/首次访问记录、飞行能量、礼包防重领、处罚记录与小队数据将无法互通！

```yaml
storage:
  type: "mysql"
  table-prefix: "yess_"
  mysql:
    host: "10.0.0.10"
    port: 3306
    database: "yess_network"
    username: "yess_user"
    password: "YourStrongPassword"
    pool-size: 8
    borrow-timeout-ms: 5000
    parameters: "useSSL=false&allowPublicKeyRetrieval=true&characterEncoding=utf8&serverTimezone=UTC&createDatabaseIfNotExist=true&rewriteBatchedStatements=true"
```

---

## 2. 数据库表结构与 `SchemaMigration` 迁移总览

YEss 遵循「**核心最小建表 + 模块按需建表**」原则：
- **核心 3 张表**在插件启动时由 `StorageManager#initCoreSchema()` 幂等创建。
- **模块独立表**仅在对应模块首次启用时通过 YLib `SchemaMigration`（命名空间 `yess:<模块ID>`）自动创建，并登记版本号至 `{prefix}schema_migrations`（写入版本号采用 MySQL `INSERT IGNORE INTO` / SQLite `INSERT OR IGNORE INTO`，保障多服同时首次启动连共享 MySQL 零主键冲突）。**未启用的模块不会创建任何表。**

### 全部数据表清单（共 19 张表：3 核心 + 2 框架/总线 + 14 模块独立表，`{prefix}` 默认为 `yess_`）

| 表名 | 所属层/模块 | 建表时机 | 主键与主要字段说明 |
| :--- | :--- | :--- | :--- |
| `{prefix}players` | 核心基座 | 启动即建 | `uuid` PK，`name`, `name_lower` (索引), `first_join`, `last_seen`, `last_server`, `playtime_seconds`, `last_ip` |
| `{prefix}pending_teleports` | 核心基座 | 启动即建 | `player_uuid` PK，`target_server`, `target_world`, `x`, `y`, `z`, `yaw`, `pitch`, `reason`, `created_at`, `expires_at`；索引 `(target_server, expires_at)` |
| `{prefix}player_kv` | 核心基座 | 启动即建 | `(player_uuid, namespace, k)` 复合 PK，`v`, `updated_at`；索引 `(namespace, k)`。供多个轻量状态模块复用 |
| `{prefix}schema_migrations` | YLib 迁移引擎 | 首个含迁移模块启用时 | `(namespace, version)` 复合 PK，`description`, `applied_at` |
| `{prefix}cross_server_events` | YLib `mysql_poll` 总线 | 仅 `transport: mysql_poll` 时 | 自增 `id` PK，`channel`, `source_server`, `payload`, `created_at` |
| `{prefix}spawns` | `spawn` | `spawn` 首次启用 | `spawn_key` PK，`server`, `world`, `x`, `y`, `z`, `yaw`, `pitch`, `updated_at` |
| `{prefix}homes` | `home` | `home` 首次启用 | `(player_uuid, home_name)` 复合 PK，`server`, `world`, `x`, `y`, `z`, `yaw`, `pitch`, `created_at`, `updated_at` |
| `{prefix}warps` | `warp` | `warp` 首次启用 | `warp_name` PK，`server`, `world`, `x`, `y`, `z`, `yaw`, `pitch`, `description`, `permission_required`, `created_by`, `updated_at` |
| `{prefix}back_locations` | `teleport` | `teleport` 首次启用 | `player_uuid` PK，`server`, `world`, `x`, `y`, `z`, `yaw`, `pitch`, `reason`, `updated_at` |
| `{prefix}world_last_locations` | `world` | `world` 首次启用 | `(player_uuid, server, world)` 复合 PK，`x`, `y`, `z`, `yaw`, `pitch`, `updated_at`；索引 `(player_uuid)` |
| `{prefix}world_spawns` | `world` | `world` 首次启用 | `(server, world)` 复合 PK，`x`, `y`, `z`, `yaw`, `pitch`, `updated_at` |
| `{prefix}world_visits` | `world` | `world` 首次启用 | `(player_uuid, server, world)` 复合 PK，`first_enter_at`；索引 `(player_uuid)`（原子 `INSERT [OR] IGNORE` 跨服去重 `on-first-enter`） |
| `{prefix}kits` | `kit` | `kit` 首次启用 | `kit_name` PK，`display_name`, `permission`, `cooldown_seconds`, `max_claims`, `first_join`, `items_blob`, `updated_at` |
| `{prefix}kit_claims` | `kit` | `kit` 首次启用 | `(player_uuid, kit_name)` 复合 PK，`claim_count`, `last_claimed_at`；索引 `(kit_name)` |
| `{prefix}flight_energy` | `flight` | `flight` 首次启用 | `player_uuid` PK，`daily_energy`, `extra_energy`, `last_reset_day`, `fly_enabled`, `bar_mode`, `total_flown_seconds`, `updated_at` |
| `{prefix}ignores` | `private-message` | `private-message` 首次启用 | `(player_uuid, target_uuid)` 复合 PK，`created_at` |
| `{prefix}teams` | `team` | `team` 首次启用 | `team_id` PK，`name` (UNIQUE), `leader_uuid`, `friendly_fire`, `created_at` |
| `{prefix}team_members` | `team` | `team` 首次启用 | `(team_id, player_uuid)` 复合 PK，`player_uuid` (UNIQUE), `role`, `joined_at` |
| `{prefix}punishments` | `moderation` | `moderation` 首次启用 | 自增 `id` PK，`type`, `target_uuid`, `target_name`, `actor_uuid`, `actor_name`, `reason`, `created_at`, `expires_at`, `active`, `revoked_by`, `revoked_at` |

### `{prefix}player_kv` 命名空间与键速查

| `namespace`（模块 ID） | 键名 `k` | 用途说明 |
| :--- | :--- | :--- |
| `spawn` | `first_join_done` | 记录玩家全网首次入服主城传送标记（防止多服重复触发） |
| `tpa` | `blocked` | `/tptoggle` 传送请求免打扰开关（`true`/`false`） |
| `player-utility` | `glow` / `nv` / `fly` / `god` | 发光、夜视、飞行、无敌 4 项跨服持久化状态（`true`/`false`） |
| `private-message` | `msgtoggle` / `socialspy` | 私聊拒收与私聊监控开关持久化 |
| `announcement` | `enabled` | 定时公告玩家个人接收开关（`/announce toggle`） |
| `nick` | `nickname` | 玩家自定义昵称持久化 |
| `moderation` | `vanished` / `frozen` | 管理员隐身与玩家冻结状态持久化 |

---

## 3. 四种跨服传输模式对比与配置

`CrossServerService` 封装 YLib `CrossServerBus`，按模块隔离为独立通道 `mod:<模块ID>`（核心内部通道为 `mod:_core`），所有负载均为 Gson 序列化的 `CrossServerMessage` JSON 信封（自动过滤本服回环并支持全网广播或按 `targetServer` 定向投递）。

### 传输模式对比

| 特性维度 | `none` | `redis`（推荐） | `mysql_poll` | `plugin_message` |
| :--- | :--- | :--- | :--- | :--- |
| 适用场景 | 单服部署 | 生产级多服集群（低延迟、高并发） | 已有共享 MySQL 但无 Redis 的中小群组 | 极简代理群组（零额外组件） |
| 外部依赖 | 无 | Redis 服务端（YLib 内置纯 Java Socket RESP2 客户端，无需 Jedis/Lettuce 依赖） | 必须 `storage.type: mysql` | Velocity / BungeeCord 代理 |
| 端到端延迟 | — | **毫秒级（< 5ms）** | 取决于 `poll-interval-ms`（默认约 0.5~1s） | 极低（随代理转发） |
| 空服能否收发消息 | — | **支持**（守护线程长连接 `PSUBSCRIBE`） | **支持**（异步定时查表） | **不支持**（源服与目标服均须至少有 1 名在线玩家作为载体） |
| 单条负载限制 | — | 最大 4 MiB RESP 帧 | 受 MySQL `TEXT`/`MEDIUMTEXT` 限制 | 最大 `32700` 字节（`BungeeCord` Forward 协议上限） |
| 断线容错 | — | 自动指数退避重连（1s~30s）+ `PING` 保活 | 随连接池自动恢复 | 依赖玩家连接，空服静默丢弃 |

> [!WARNING]
> 若配置 `cross-server.transport: "mysql_poll"` 但 `storage.type` 仍为 `"sqlite"`，YEss 启动时会输出警告日志并**自动降级为 `NONE`**，不会报错崩溃。

### 跨服通用配置项（`config.yml` → `cross-server`）

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `server-id`（顶级键） | String | `"survival-1"` | 当前节点唯一标识，**必须与 Velocity/BungeeCord 中的服务器名称完全一致**（影响切服目标名） |
| `cross-server.enabled` | Boolean | `false` | 跨服总开关；为 `false` 时无论 `transport` 如何填写均强制使用 `none` |
| `cross-server.transport` | String | `"none"` | 传输模式：`none` / `redis` / `mysql_poll` / `plugin_message` |
| `cross-server.redis.host` | String | `"127.0.0.1"` | Redis 主机地址 |
| `cross-server.redis.port` | Integer | `6379` | Redis 端口 |
| `cross-server.redis.password` | String | `""` | Redis 密码（无密码留空） |
| `cross-server.redis.database` | Integer | `0` | Redis 逻辑库编号（`0` 起） |
| `cross-server.redis.channel-prefix` | String | `"yess"` | `redis` 与 `mysql_poll` 模式使用的频道前缀（自动规范补齐末尾 `:`，如 `yess:` → `yess:mod:<模块ID>`；多套独立集群共用同一 Redis 时务必区分） |
| `cross-server.mysql-poll.poll-interval-ms` | Long | `1000` | MySQL 轮询周期（毫秒，最低 `200`，内部按 `max(1, ms / 50)` 转为 tick） |
| `cross-server.mysql-poll.retention-seconds` | Integer | `60` | 轮询事件行保留时长（秒，最低 `10`，每 30 秒自动清理过期行） |
| `cross-server.plugin-message.sub-channel` | String | `"YEssSync"` | `plugin_message` 模式使用的代理端转发频道前缀（自动规范补齐末尾 `:`，如 `YEssSync:` → `YEssSync:mod:<模块ID>`） |
| `cross-server.heartbeat-interval-seconds` | Integer | `10` | 全网在线玩家心跳广播间隔（秒，最低 `3`） |
| `cross-server.player-timeout-seconds` | Integer | `30` | 远端节点在线快照超时淘汰阈值（秒，自动不低于 `2 * heartbeat-interval-seconds`） |
| `cross-server.teleport-ticket-ttl-seconds` | Integer | `30` | 跨服传送落地票据有效期（秒，最低 `5`） |

### 典型配置示例

#### 模式 A：Redis Pub/Sub（生产集群首选）

```yaml
server-id: "survival-1" # 其他子服分别改为 lobby、survival-2、resource 等

storage:
  type: "mysql"
  table-prefix: "yess_"
  mysql:
    host: "10.0.0.10"
    port: 3306
    database: "yess_network"
    username: "yess"
    password: "StrongMysqlPassword"
    pool-size: 8
    borrow-timeout-ms: 5000

cross-server:
  enabled: true
  transport: "redis"
  redis:
    host: "10.0.0.10"
    port: 6379
    password: "StrongRedisPassword"
    database: 0
    channel-prefix: "yess"
  heartbeat-interval-seconds: 10
  player-timeout-seconds: 30
  teleport-ticket-ttl-seconds: 30
```

#### 模式 B：MySQL 轮询降级（无 Redis 环境）

```yaml
server-id: "survival-1"

storage:
  type: "mysql"
  table-prefix: "yess_"
  mysql:
    host: "10.0.0.10"
    port: 3306
    database: "yess_network"
    username: "yess"
    password: "StrongMysqlPassword"
    pool-size: 8

cross-server:
  enabled: true
  transport: "mysql_poll"
  mysql-poll:
    poll-interval-ms: 1000
    retention-seconds: 60
  heartbeat-interval-seconds: 10
  player-timeout-seconds: 30
  teleport-ticket-ttl-seconds: 30
```

#### 模式 C：PluginMessage 转发（极简代理模式）

```yaml
server-id: "survival-1"

storage:
  type: "mysql" # 跨服传送落地票据与跨服家/地标仍需共享 MySQL
  table-prefix: "yess_"
  mysql:
    host: "10.0.0.10"
    port: 3306
    database: "yess_network"
    username: "yess"
    password: "StrongMysqlPassword"

cross-server:
  enabled: true
  transport: "plugin_message"
  plugin-message:
    sub-channel: "YEssSync"
  heartbeat-interval-seconds: 10
  player-timeout-seconds: 30
  teleport-ticket-ttl-seconds: 30
```

> [!TIP]
> 即使选择 `plugin_message` 作为跨服消息总线，**凡涉及跨服传送落地、跨服家园/地标、跨服礼包与跨服处罚的功能，仍需配置共享 MySQL**，因为 `pending_teleports` 与各业务表依赖数据库持久化共享。

---

## 4. Velocity / BungeeCord 代理端配置

YEss 使用标准 `BungeeCord` 插件消息通道完成跨服切服（`Connect` / `ConnectOther`）与可选的 `Forward` 消息转发。**无需在代理端额外安装 YEss 插件**，只需确保代理端与后端配置正确匹配。

### Velocity 推荐配置（Modern Forwarding）

1. **`velocity.toml`**：
   ```toml
   player-info-forwarding-mode = "modern"

   [servers]
   # 此处的服务器名称必须与各后端 plugins/YEss/config.yml 的 server-id 完全一致！
   lobby = "127.0.0.1:25566"
   survival-1 = "127.0.0.1:25567"
   survival-2 = "127.0.0.1:25568"

   [advanced]
   # 必须为 true，允许后端使用 BungeeCord Connect / Forward 通道
   bungee-plugin-message-channel = true
   ```
2. **各后端 Paper / Folia / Canvas 的 `config/paper-global.yml`**：
   ```yaml
   proxies:
     velocity:
       enabled: true
       online-mode: true
       secret: "<与 velocity/forwarding.secret 完全一致>"
   ```
3. **各后端 `server.properties`**：确保 `online-mode=false`（由 Velocity 统一正版验证并转发真实 UUID）。

### BungeeCord / Waterfall 配置

1. **`config.yml`（BungeeCord）**：确保 `ip_forward: true`，`servers:` 下的节点名称与各后端 YEss `server-id` 一致。
2. **各后端 `spigot.yml`**：确保 `settings.bungeecord: true` 且 `server.properties` 中 `online-mode=false`。

> [!IMPORTANT]
> 请务必确保全网玩家的 **UUID 一致性**（Velocity 开启 Modern Forwarding 或统一验证机制）。YEss 所有核心表与模块表均以 UUID 为主键，若不同子服同一玩家 UUID 不一致，将导致跨服传送票据无法领取、家园/礼包/小队数据隔离。

---

## 5. 核心跨服机制原理

### 5.1 全网在线玩家追踪（`NetworkPlayerTracker`）

- 玩家在本服上下线时，监听 `PlayerJoinEvent` / `PlayerQuitEvent`，立即更新本地 `ConcurrentHashMap<UUID, NetworkPlayer>` 并向 `mod:_core` 广播 `player_join` / `player_quit` 消息。
- 后台异步定时器每隔 `heartbeat-interval-seconds`（默认 10 秒）广播一次本服完整在线快照 `player_heartbeat`，同时清理超过 `player-timeout-seconds`（默认 30 秒）未收到更新的远端节点玩家条目（即使某子服意外宕机崩溃，30 秒后也会自动从全网列表中摘除）。
- 为所有跨服模块提供零延迟的全网在线检测、节点定位与 `matchOnlinePlayerNames(prefix)` 跨服 Tab 补全。

### 5.2 统一跨服安全传送管线（`CrossServerTeleportService`）

`spawn`、`home`、`warp`、`tpa`、`teleport`、`world` 与 `portal-region` 全部复用同一套跨服安全传送管线：

```mermaid
sequenceDiagram
    participant P as 玩家 (survival-1)
    participant S1 as survival-1 (CrossServerTeleportService)
    participant DB as 共享 MySQL (pending_teleports)
    participant Proxy as Velocity / BungeeCord
    participant S2 as survival-2 (CrossServerTeleportService)

    P->>S1: 发起跨服传送 (如 /home base、/world zy 或 /tpa Bob)
    Note over S1: 1. 在实体线程执行读条预热<br/>每秒刷新倒计时(ACTION_BAR/TITLE/SUBTITLE/CHAT/NONE)+warmup-tick 音<br/>检测移动(>0.25格)与受伤取消(+cancelled 音)
    Note over S1: 2. 触发 PreTeleportHook<br/>(供 teleport 记录 /back，world 保存离开前坐标，flight 切服前即时落盘同步)
    S1->>DB: 3. 异步写入 pending_teleports 落地票据 (TTL 30s)
    S1->>Proxy: 4. 发送 BungeeCord Connect(survival-2)
    Proxy->>S2: 5. 玩家连接切入 survival-2
    S2->>DB: 6. PlayerJoinEvent(HIGH) 同步登记 pendingLandingChecks，异步事务原子领取票据
    Note over S2: 7. isCrossServerLanding(uuid) 覆盖查库期与落地期<br/>命中票据后延迟 2 tick 切回实体线程，在目标区块区域线程执行安全落点修正
    S2->>P: 8. teleportAsync 异步精准落地、播放 complete 音、触发 PostTeleportHook 并退出迁移窗口
```

> 预热倒计时视觉模式（`teleport.warmup-display`）与全套音效（`teleport.sounds.*`，含 `warmup-tick`、`complete`、`cancelled`、`tpa-request`）在核心 `config.yml` 的 `teleport:` 节点统一配置，详见 [架构与开发者指南](architecture.md)。若传送参数启用 `TeleportOptions.silent()`，将静默跳过倒计时视觉刷新与全部音效。

**跨服落地查库与迁移窗口（`pendingLandingChecks` + `isCrossServerLanding`）**：`CrossServerTeleportService#onPlayerJoin`（`EventPriority.HIGH`）会同步登记 `pendingLandingChecks`（`CompletableFuture<Boolean>`）并在命中票据后置入 `crossServerLandings`，使 `isCrossServerLanding(UUID)` **同时覆盖异步查票据期与落地迁移期**，并暴露 `awaitCrossServerLandingCheck(UUID)`。`world` 模块的入服逻辑会等待该 Future 确认无票据后才按普通登录处理（彻底消除高延迟 MySQL 查库竞态），同时结合 `PlayerQuitEvent(HIGH)` 与 `PostTeleportHook` 防止默认登录大厅瞬态坐标覆写玩家原有历史位置，并保障同名默认世界落地精准单次触发进世界规则与动作链。

**跨服寻人传送（`teleportToPlayer`）**：当目标玩家在远端服时，源服先向目标服发送 `_core#tp_locate_req`，目标服在目标玩家实体线程安全读取实时 `ServerLocation` 后回复 `_core#tp_locate_res`（3 秒超时），源服拿到精确坐标后再走上述跨服落地管线。

**同区块安全落点算法（`findSafeLocationInChunk`）**：
- 若目标坐标本身脚下为安全实心方块且脚/头两格可通过且无危险方块（岩浆、火焰、灵魂火、岩浆块、仙人掌、营火、浆果丛、细雪、钟乳石、凋零玫瑰），直接原样落点。
- 否则在当前目标位置垂直 ±8 格，以及**严格不跨越当前区块边界**的水平 2 格范围内搜寻安全点，100% 满足 Folia/Canvas 单区域线程约束。

### 5.3 核心与模块跨服协议总览（`mod:<模块ID>`）

所有跨服消息均按模块隔离在独立总线频道 `mod:<模块ID>` 上，未启用的模块不会注册任何订阅：

| 频道 | 所属核心/模块 | 跨服动作（`action`）清单 | 协议职责概要 |
| :--- | :--- | :--- | :--- |
| `mod:_core` | 核心基座 | `player_join`、`player_quit`、`player_heartbeat`、`tp_locate_req`、`tp_locate_res` | 全网在线玩家心跳与跨服实时寻人定位 |
| `mod:spawn` | `spawn` | `sync_spawn`、`force_spawn` | 全局主城坐标刷新与管理员跨服拉回主城 |
| `mod:home` | `home` | `cache_invalidate` | 玩家跨服家园缓存失效同步 |
| `mod:warp` | `warp` | `sync_warp`、`delete_warp`、`force_warp` | 公共地标增删同步与跨服拉送地标 |
| `mod:tpa` | `tpa` | `request`、`request_failed`、`accept_execute`、`notify_accepted`、`deny`、`toggle_sync` | 全网跨服互传请求闭环与 `/tptoggle` 状态同步 |
| `mod:teleport` | `teleport` | `remote_tp_loc`、`remote_tp_player`、`back_sync` | 跨服 `/tp` `/tphere` 调度与 `/back` 返回点缓存同步 |
| `mod:world` | `world` | `world_catalog_sync`、`world_catalog_request`、`world_spawn_sync`、`world_lastpos_sync`、`world_force_tp`、`world_spawn_resolve_req`、`world_spawn_resolve_res` | 全网世界目录心跳同步、独立出生点与上次位置缓存同步、管理员跨服强传与冷启动按需出生点解析 |
| `mod:player-utility` | `player-utility` | `state_sync` | 发光、夜视、飞行、无敌状态跨服同步 |
| `mod:player-info` | `player-info` | `whois_request`、`whois_response` | 跨服实时 `/whois` 状态查询 |
| `mod:kit` | `kit` | `kits_reload` | 礼包定义编辑后广播全网重载缓存 |
| `mod:afk` | `afk` | `afk_state` | 玩家挂机状态跨服同步 |
| `mod:flight` | `flight` | `energy_sync`、`force_toggle`、`admin_modify` | 双池飞行能量实时同步（带 `updatedAt` 单调防回滚与 15s 先达缓冲）、管理员跨服切换飞行及远端在线玩家按真实权限组执行管理增删设重置 |
| `mod:chat` | `chat` | `chat`、`mention`、`clear_chat` | 跨服公屏、跨服 `@提及` 与全局清屏 |
| `mod:private-message` | `private-message` | `pm_send`、`pm_result`、`pm_spy`、`sync_state` | 跨服私聊、送达回执、跨服监控与屏蔽/拒收同步 |
| `mod:announcement` | `announcement` | `broadcast`、`announce_send`、`toggle_sync` | 跨服广播、手动跨服公告与个人接收开关同步 |
| `mod:team` | `team` | `team_sync`、`team_disband`、`team_invite`、`team_invite_denied`、`team_chat`、`team_notify` | 跨服小队同步、邀请通知与小队聊天 |
| `mod:nick` | `nick` | `sync`、`clear` | 跨服昵称更新与清除同步 |
| `mod:moderation` | `moderation` | `kick`、`ban`、`mute`、`unmute`、`warn`、`freeze`、`freeze_quit`、`vanish`、`staff_chat`、`sudo` | 跨服实时处罚执行、冻结/隐身同步、管理频道与 Sudo |

---

## 6. 多服集群部署 Checklist 与故障排查

### 上线前检查清单

- [ ] 每个后端节点的 `config.yml` 中 `server-id` 均唯一，且与代理端 `velocity.toml` / BungeeCord `config.yml` 里的 server 名称**完全一致（区分大小写建议全小写）**。
- [ ] 所有子服的 `storage.type` 均为 `mysql`，指向同一数据库，且 `storage.table-prefix` 一致。
- [ ] 所有子服的 `cross-server.enabled` 为 `true`，`transport` 一致；使用 Redis 时 `redis.host/port/password/database/channel-prefix` 全部一致。
- [ ] Velocity 已开启 `bungee-plugin-message-channel = true` 且 Modern Forwarding 密钥一致（确保全网 UUID 一致）。
- [ ] 按需在各子服启用对应模块（不同子服可启用不同模块，例如大厅服仅启用 `spawn` + `portal-region`，生存服启用全套业务模块）。
- [ ] 在每个子服执行 `/yess status`，确认显示预期的存储引擎、跨服总线状态及一致的全网在线人数。

### 常见故障排查

| 现象 | 可能原因 | 排查与解决方法 |
| :--- | :--- | :--- |
| `/yess status` 显示跨服为 `NONE`，或跨服传送提示「跨服功能未启用」 | 1. `cross-server.enabled` 仍为 `false`<br>2. `transport: mysql_poll` 但 `storage.type` 为 `sqlite`<br>3. 修改跨服传输模式后仅执行了 `/yess reload` | 检查 `config.yml` 配置并**重启服务器**；查看启动日志是否有降级警告。 |
| 切服成功进入目标服，但没有传送到目标坐标 | 1. 源服与目标服未共用同一 MySQL 或表前缀不同<br>2. 切服耗时超过 `teleport-ticket-ttl-seconds`<br>3. 代理未开启 Modern Forwarding 导致两服 UUID 不同 | 核对两服 `storage.*` 配置与表前缀；增大 `teleport-ticket-ttl-seconds`（如 `60`）；核对两服玩家的 UUID 是否一致。 |
| 触发跨服切服无反应 | 1. `server-id` 与 Velocity `velocity.toml` 中 `[servers]` 键名不一致<br>2. Velocity `bungee-plugin-message-channel` 被设为 `false` | 核对目标位置的 `server` 字段与代理配置的服务器名完全一致；开启 Velocity 的 BungeeCord 插件消息通道。 |
| Redis 连接失败或跨服消息延迟/丢失 | 1. Redis 防火墙未放行或密码/库号错误<br>2. 多套环境共用 Redis 且 `channel-prefix` 冲突<br>3. Redis `protected-mode yes` 且未设密码或未绑定内网 IP | 检查控制台 `YLib-RedisSub-*` 线程告警；使用 `redis-cli` 测试连通性；确保各节点 `channel-prefix` 一致且独立于其他集群。 |
| `plugin_message` 模式下跨服指令或广播无响应 | 源服或目标服当时无任何在线玩家 | `BungeeCord` Forward 协议依赖在线玩家载体，空服无法收发消息；生产环境强烈建议改用 `redis` 或 `mysql_poll`。 |
| MySQL 报错 `Too many connections` 或借出超时 | `pool-size` 过大超出 MySQL `max_connections`，或数据库负载过高 | 按 `子节点数 × pool-size < MySQL max_connections × 0.8` 规划连接池大小，适当调高 `borrow-timeout-ms` 或优化慢查询。 |
