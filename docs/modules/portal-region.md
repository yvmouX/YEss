# `portal-region` — 区域传送门与原版维度传送门控制

> 返回：[模块总览](./README.md) | [架构与核心命令](../architecture.md) | [存储与跨服机制](../storage-and-cross-server.md) | [YEss 首页](../../README.md)

---

## 1. 模块概览

| 属性 | 说明 |
| :--- | :--- |
| **模块 ID** | `portal-region` |
| **显示名称** | 区域与维度传送门 |
| **所属模块组** | `AdminModuleGroup`（管理与扩展组） |
| **默认状态** | **默认关闭（`modules.portal-region: false`）** |
| **独立配置文件** | `plugins/YEss/modules/portal-region.yml` |
| **数据持久化** | 无（配置驱动，冷却状态纯内存级） |
| **跨服支持** | `SERVER` 动作复用代理切服桥；`TELEPORT` 动作复用核心跨服传送管线 |

### 核心功能特性

- **零分配高性能 AABB 区域传送门**：
  - `PlayerMoveEvent` 入口严格先比对 `from` 与 `to` 的方块整数坐标（`getBlockX/Y/Z`），视角转动与方块内微移直接零对象分配返回。
  - 加载配置时自动规范化 `min` / `max` 边界（坐标顺序写反亦自动修正），并按世界名建立 O(1) 哈希索引，仅检索玩家当前所在世界的已启用区域。
  - 支持 4 种触发动作：`SERVER`（代理切服）、`COMMAND_CONSOLE`（Folia 全局区域线程执行控制台命令）、`COMMAND_PLAYER`（实体线程执行玩家命令）与 `TELEPORT`（统一安全传送管线，支持同服与跨服精确坐标落地）。
- **原版维度传送门分世界精细控制**：
  - 独立配置禁用 **下界传送门（`nether`）**、**末地传送门（`end`）** 与 **末地折跃门（`end-gateway`）** 的世界列表，支持 `"*"` 通配全部世界。
  - 支持全局绕过权限与按维度细粒度绕过权限、防刷屏提示冷却，以及可选同步拦截非玩家实体（生物/物品等）穿过传送门。
- **支持热重载即时刷新**：修改 `modules/portal-region.yml` 后执行 `/yess reload portal-region` 即可原子切换内存中的区域与维度规则快照，无需重启。

### 与其他插件共存建议

- **与 Multiverse-Portals / AdvancedPortals / BungeePortals 共存**：若服务器已有专用区域传送门插件，请保持 `modules.portal-region: false`；如果只需要「分世界禁用原版下界门/末地门」而不想使用区域传送门，只需将 `regions` 留空（或全部 `enabled: false`），仅保留 `vanilla-portals.enabled: true` 即可，不会对任何第三方传送门产生干扰。
- **与 WorldGuard 共存**：本模块区域检测仅做读取与动作触发，不拦截方块破坏/放置，与 WorldGuard 区域保护完全兼容。

---

## 2. 快速启用

### 方式一：通过核心配置文件开启

编辑 `plugins/YEss/config.yml`：

```yaml
modules:
  portal-region: true
```

### 方式二：运行时热启用（推荐）

```text
/yess module enable portal-region
```

首次启用后会释放配置文件：`plugins/YEss/modules/portal-region.yml`（内置的两条区域示例默认 `enabled: false`，避免误触发）。调整坐标和规则后执行热重载即可生效：

```text
/yess reload portal-region
# 或
/yess module reload portal-region
```

---

## 3. 命令与权限清单

本模块为纯配置与事件驱动模块，**不注册任何额外命令**。

### 权限节点清单

| 权限节点 | 默认权限 | 说明 |
| :--- | :--- | :--- |
| `yess.portal.bypass` | `op` | 绕过所有原版维度传送门（下界门、末地门、末地折跃门）禁用规则 |
| `yess.portal.bypass.nether` | `op` | 仅绕过下界传送门（`nether`）禁用规则 |
| `yess.portal.bypass.end` | `op` | 仅绕过末地传送门（`end`）禁用规则 |
| `yess.portal.bypass.end-gateway` | `op` | 仅绕过末地折跃门（`end-gateway`）禁用规则 |
| `<region.permission>` | 按区域自定义 | 若某区域传送门配置了非空的 `permission` 字段，玩家必须拥有该权限（或 `yess.admin`）才能触发 |
| `yess.admin` | `op` | YEss 核心管理员权限，自动绕过全部维度限制与区域权限检查 |

---

## 4. 配置文件详解 (`modules/portal-region.yml`)

### 4.1 区域传送门 (`regions`)

`regions` 同时兼容 **YAML 列表写法**（推荐，如下方默认模板）与 **YAML 映射段写法**（以键名作为区域 `id`）。每个区域支持以下字段：

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `id` | String | 列表模式为 `region-<序号>` / 映射模式为键名 | 区域唯一标识，用于冷却隔离、日志定位与 `%region%` 占位符 |
| `enabled` | Boolean | 代码解析默认 `true`（内置示例为 `false`） | 是否启用该区域传送门 |
| `world` | String | 必填 | 区域所在世界名称（匹配时忽略大小写） |
| `min.x` / `min.y` / `min.z` | Int | 必填 | 区域包围盒一角方块坐标（闭区间包含边界，与 `max` 自动取小/大归一化） |
| `max.x` / `max.y` / `max.z` | Int | 必填 | 区域包围盒对角方块坐标 |
| `action` | String | 必填 | 触发动作类型（大小写不敏感，`-` 自动转 `_`）：`SERVER` / `COMMAND_CONSOLE` / `COMMAND_PLAYER` / `TELEPORT` |
| `target` | String | `""` | `SERVER` 模式填代理端子服名；`COMMAND_CONSOLE`/`COMMAND_PLAYER` 模式可填单条命令（可与 `commands` 同时使用） |
| `commands` | List\<String\> | `[]` | `COMMAND_CONSOLE`/`COMMAND_PLAYER` 模式的多条命令列表（自动剥离前导 `/`），支持 `%player%`、`%uuid%`、`%world%`、`%region%` |
| `destination`（兼容别名 `teleport`） | Section | `TELEPORT` 模式必填 | 目标位置：`server`（默认当前 `server-id`）、`world`（默认区域 `world`）、`x`、`y`（默认 `64.0`）、`z`、`yaw`（`0.0`）、`pitch`（`0.0`） |
| `cooldown-seconds` | Int | `3` | 单玩家针对该区域的触发防抖冷却秒数（运行期强制最小 `250ms` 防抖） |
| `permission` | String | `""` | 可选触发权限节点；留空则所有玩家均可触发 |
| `message` | String | `""` | 触发时向玩家发送的 MiniMessage 提示（附加模块前缀，支持 `{0}`=玩家名、`{1}`=区域 ID） |

> [!NOTE]
> `TELEPORT` 动作调用核心 `CrossServerTeleportService` 时，固定使用 `bypassWarmup(true)`（步入传送门立即传送，不读条）与 `safeLocation(false)`（精准落到配置的 `x/y/z/yaw/pitch` 坐标），并记录传送原因为 `portal:<id>`（会正常触发 `teleport` 模块的 `/back` 位置记录钩子）。

### 4.2 原版维度传送门控制 (`vanilla-portals.*`)

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `vanilla-portals.enabled` | Boolean | `true` | 是否开启原版维度传送门控制 |
| `vanilla-portals.notify-cooldown-seconds` | Int | `3` | 玩家触发维度禁用或区域无权限提示时的防刷屏节流间隔（秒，最小 `500ms`） |
| `vanilla-portals.block-non-player-entities` | Boolean | `false` | 是否同时在 `EntityPortalEvent` 中拦截生物、掉落物、矿车等非玩家实体穿过被禁用的传送门 |
| `vanilla-portals.disabled-worlds.nether` | List\<String\> | `[]` | 禁用下界传送门的世界名列表（忽略大小写，填 `"*"` 表示全部世界禁用） |
| `vanilla-portals.disabled-worlds.end` | List\<String\> | `[]` | 禁用末地传送门的世界名列表（支持 `"*"`） |
| `vanilla-portals.disabled-worlds.end-gateway` | List\<String\> | `[]` | 禁用末地折跃门的世界名列表（支持 `"*"`） |

### 4.3 自包含消息 (`messages.*`)

包含 `region-no-permission`、`region-server-connecting`、`region-server-failed`、`vanilla-blocked-nether`、`vanilla-blocked-end`、`vanilla-blocked-end-gateway`。

---

## 5. 数据存储与跨服机制

- **数据存储**：本模块不创建独立 SQL 表，不使用 `player_kv`。所有区域冷却与拒绝提示节流均存储在内存 `ConcurrentHashMap`，玩家退服或模块停用时自动回收。
- **跨服机制**：本模块无独立 `mod:portal-region` 跨服订阅，直接复用核心基础设施：
  - `SERVER` 动作：调用 `crossServer().connectPlayer(player, target)`，通过 Velocity / BungeeCord 代理切服通道切换子服。
  - `TELEPORT` 动作：当 `destination.server` 与当前 `server-id` 不同时，自动经由核心 `CrossServerTeleportService` 向核心表 `{prefix}pending_teleports` 写入落地票据并切服，玩家抵达目标子服后自动精准落到指定坐标。

---

## 6. PlaceholderAPI 变量

本模块无额外变量，可直接使用核心变量（如 `%yess_server_id%`、`%yess_online_network%`、`%yess_player_server%`）。

---

## 7. 实用场景示例与常见问题排查

### 场景一：大厅服跨服水门 + 副本入口权限门

```yaml
regions:
  # 玩家走入水门即切往生存一区
  - id: "gate_survival_1"
    enabled: true
    world: "lobby"
    min: { x: 10, y: 65, z: -2 }
    max: { x: 10, y: 69, z: 2 }
    action: "SERVER"
    target: "survival-1"
    cooldown-seconds: 5
    permission: ""
    message: "<gray>正在穿过传送门前往 <green>生存一区</green>..."

  # VIP 专属竞技场入口：校验权限并由控制台给 Buff 后精确传送
  - id: "gate_vip_arena"
    enabled: true
    world: "lobby"
    min: { x: -15, y: 64, z: -2 }
    max: { x: -15, y: 68, z: 2 }
    action: "COMMAND_CONSOLE"
    commands:
      - "effect give %player% minecraft:speed 10 1 true"
      - "warp vip_arena %player%"
    cooldown-seconds: 4
    permission: "server.arena.vip"
    message: "<gold>欢迎进入 VIP 竞技场！"
```

### 场景二：主城/资源世界禁止搭建下界门与末地门，仅允许生存世界开启

```yaml
vanilla-portals:
  enabled: true
  notify-cooldown-seconds: 5
  block-non-player-entities: true
  disabled-worlds:
    nether:
      - "lobby"
      - "spawn_world"
    end:
      - "*"
    end-gateway: []
```

上述配置会在 `lobby` 与 `spawn_world` 禁止下界门、在全部世界禁止末地门，并阻止掉落物/生物借传送门刷物品；管理员（OP 或拥有 `yess.portal.bypass`）不受限制。

### 常见问题排查

1. **走入配置好的区域传送门没有任何反应**
   - 检查 4 点：① 该区域的 `enabled` 是否改为了 `true`（默认示例是 `false`）；② `world` 名称是否与实际世界文件夹名一致；③ 玩家脚下方块坐标（F3 的 `Block` 整数坐标）是否确实落在 `[min, max]` 闭区间内；④ 控制台在重载时是否输出了 `[portal-region] 忽略...` 警告日志。
2. **管理员测试禁用下界门时，发现自己还是能穿过去**
   - OP 与拥有 `yess.admin`、`yess.portal.bypass` 或 `yess.portal.bypass.nether` 的玩家会自动绕过禁用规则；请用无 OP 的普通小号测试。
3. **`TELEPORT` 跨服传送门切服后没有落到配置坐标**
   - 检查两端服务器是否共享同一个 MySQL 数据库（用于读写 `{prefix}pending_teleports` 落地票据），且 `destination.server` 与目标子服 `config.yml` 中的 `server-id` 以及代理端配置的名称完全一致。
