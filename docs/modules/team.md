# `team` — UUID 跨服小队、全向免伤与小队聊天

> 返回：[模块总览](./README.md) | [架构与核心命令](../architecture.md) | [存储与跨服机制](../storage-and-cross-server.md) | [YEss 首页](../../README.md)

---

## 1. 模块概览

| 属性 | 说明 |
| :--- | :--- |
| **模块 ID** | `team` |
| **显示名称** | 跨服小队系统 |
| **所属模块组** | `SocialModuleGroup`（社交通信组） |
| **默认状态** | **默认关闭（`modules.team: false`）** |
| **独立配置文件** | `plugins/YEss/modules/team.yml` |
| **数据持久化** | 独立业务表 `{prefix}teams` 与 `{prefix}team_members`（全 UUID 主键，事务写库） |
| **跨服支持** | 全网小队缓存同步、跨服点击邀请/拒绝、跨服小队聊天 `/tc`、跨服成员在线节点展示 |

### 核心功能特性

- **全链路 UUID 架构与事务持久化**：小队 ID、队长与成员全部基于 UUID 存储，彻底兼容玩家改名；建队、入队、踢人、队长转让、解散等全部多表操作在数据库事务内原子执行。
- **跨服一键邀请与交互按钮**：队长可通过 `/team invite <玩家>` 邀请本服或其他子服在线玩家，受邀者收到带 MiniMessage `<click>` 按钮的 `[接受]` / `[拒绝]` 提示，点击即可入队。
- **全向队内免伤（全面归因）**：当队内友伤关闭（`friendly_fire = false`，默认开启免伤）时，**全向拦截队长↔队员与队员↔队员间全部伤害**，放行自伤与非队友伤害：
  - 精准归因 7 类直接/间接伤害源：近战直击、投射物（箭/三叉戟/雪球/火球/烟花等）、滞留药水云（`AreaEffectCloud`）、点燃 TNT（`TNTPrimed`，支持递归归因）、唤魔者尖牙（`EvokerFangs`）、闪电（`LightningStrike`）与驯服宠物（`Tameable`）。
  - 拦截 16 种负面喷溅药水（中毒、凋零、瞬间伤害、缓慢、虚弱、挖掘疲劳、失明、黑暗、饥饿、反胃、飘浮、霉运、虫蚀、渗浆、盘丝、蓄风）对队友的效果，同时正常放行治疗、抗性、迅捷等增益药水。
- **跨服小队频道**：支持 `/tc <消息...>`（以及 `/team chat`）在全网任意子服与队友实时交流，自动附带队长徽章与来源子服标识。
- **离线成员管理**：队长支持按玩家名或 UUID 踢出离线队员，或将队长职位转让给离线队员。

### 与其他插件共存建议

- 若服务器已安装 **Parties**、**MMOCore Party**、**DungeonXL** 或 **BetterTeams**，由于 `/team`、`/party`、`/tc`、`/pc` 命令与队内免伤功能可能重叠，请根据需要二选一；若使用外部组队插件，保持 `modules.team: false` 即可零冲突。
- 与本服 RPG/Boss 副本（如 MythicMobs 技能伤害）共存时：若玩家技能使用 Bukkit `EntityDamageByEntityEvent` 且攻击者归因为玩家，队内免伤可自动防止技能误伤队友。

---

## 2. 快速启用

### 方式一：通过核心配置文件开启

编辑 `plugins/YEss/config.yml`：

```yaml
modules:
  team: true
```

### 方式二：运行时热启用（推荐）

```text
/yess module enable team
```

首次启用时会自动通过 `SchemaMigration` 创建 `{prefix}teams` 与 `{prefix}team_members` 两张表、异步预热小队缓存，并释放配置文件：`plugins/YEss/modules/team.yml`。修改配置后可执行热重载：

```text
/yess reload team
# 或
/yess module reload team
```

---

## 3. 命令与权限清单

### 命令列表

| 命令与用法 | 别名 | 功能说明 | 权限节点 | 默认权限 | 支持对象 / 跨服 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `/team` / `/team help` | `/party`, `/party help` | 查看小队命令帮助列表 | `yess.team.use` | `true`（所有玩家） | 玩家 / 控制台 |
| `/team create <name>` | `/party create <name>` | 创建新小队（校验长度、正则与全局唯一队名） | `yess.team.use` | `true`（所有玩家） | 仅玩家；同步全网 |
| `/team invite <player>` | `/party invite <player>` | （仅队长）邀请在线玩家入队，发送可点击 `[接受]`/`[拒绝]` 提示 | `yess.team.use` | `true`（所有玩家） | 仅玩家；支持跨服邀请 |
| `/team accept [team]` | `/party accept [team]` | 接受小队邀请（不填队名自动接受最近收到的有效邀请） | `yess.team.use` | `true`（所有玩家） | 仅玩家；跨服入队同步 |
| `/team deny [team]` | `/party deny [team]` | 拒绝小队邀请，并通知邀请者（支持跨服通知） | `yess.team.use` | `true`（所有玩家） | 仅玩家；支持跨服回执 |
| `/team leave` | `/party leave` | 离开当前小队；若队长离开且队内有他人则阻止并提示转让或解散，仅剩 1 人时自动解散 | `yess.team.use` | `true`（所有玩家） | 仅玩家；同步全网 |
| `/team kick <player>` | `/party kick <player>` | （仅队长）将指定队员移出小队（支持在线、跨服与离线队员及 UUID） | `yess.team.use` | `true`（所有玩家） | 仅玩家；跨服通知被踢者 |
| `/team promote <player>` | `/party promote <player>` | （仅队长）原子事务将队长职位转让给指定队员（支持离线队员） | `yess.team.use` | `true`（所有玩家） | 仅玩家；同步全网 |
| `/team disband` | `/party disband` | （仅队长）解散小队并通知全网在线队员 | `yess.team.use` | `true`（所有玩家） | 仅玩家；同步全网 |
| `/team info [team]` | `/party info [team]` | 查看自己或指定小队详情、友伤开关与全网成员实时在线节点 | `yess.team.use` | `true`（所有玩家） | 玩家（无参看自己）/ 控制台（须传队名） |
| `/team ff` | `/party ff` | （仅队长）切换队内友伤开关并通知全队 | `yess.team.use` | `true`（所有玩家） | 仅玩家；同步全网 |
| `/team chat <message...>` | `/team c <message...>`, `/party chat`, `/party c` | 在小队频道发送跨服聊天消息 | `yess.team.use` | `true`（所有玩家） | 仅玩家；支持跨服 |
| `/tc <message...>` | `/teamchat`, `/pc` | 快捷发送跨服小队聊天消息 | `yess.team.use` | `true`（所有玩家） | 仅玩家；支持跨服 |

### 附加权限节点

| 权限节点 | 默认权限 | 说明 |
| :--- | :--- | :--- |
| `yess.team.chat.color` | `op` | 允许在小队聊天（`/tc`、`/team chat`）中使用 `&` 与 `&#RRGGBB` 传统颜色码 |
| `yess.admin` | `op` | YEss 核心管理员权限，自动拥有上述权限 |

---

## 4. 配置文件详解 (`modules/team.yml`)

### 核心配置项说明

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `max-size` | Int | `6` | 单个小队允许的最大人数（源码下限钳制为 `2`） |
| `name.min-length` | Int | `2` | 小队名称最小字符数（下限 `1`） |
| `name.max-length` | Int | `16` | 小队名称最大字符数（上限 `32`，与数据库字段宽度一致） |
| `name.pattern` | String | `"^[A-Za-z0-9_\\u4e00-\\u9fa5-]+$"` | 小队名称白名单正则（默认允许英文、数字、中文、下划线与连字符）；热重载即时生效 |
| `default-friendly-fire` | Boolean | `false` | 新建小队的默认友伤状态（`false` = 默认开启全向队内免伤） |
| `friendly-fire-protect-pets` | Boolean | `true` | 队内免伤时是否同时拦截己方驯服宠物（狼等）攻击队友 |
| `friendly-fire-protect-potions` | Boolean | `true` | 队内免伤时是否同时拦截负面喷溅药水对队友生效 |
| `friendly-fire-notice-cooldown-ms` | Long | `2000` | 触发队内免伤拦截后向攻击者发送 ActionBar 提示的节流冷却（毫秒） |
| `invite-expire-seconds` | Int | `60` | 组队邀请有效期秒数（源码下限钳制为 `10` 秒） |
| `papi.no-team` | String | `""` | 无小队时 `%yess_team_name%` 的返回值 |
| `papi.no-role` | String | `""` | 无小队时 `%yess_team_role%` 的返回值 |
| `papi.role-leader` | String | `"LEADER"` | 队长在 `%yess_team_role%` 中的显示文本 |
| `papi.role-member` | String | `"MEMBER"` | 队员在 `%yess_team_role%` 中的显示文本 |

### 小队聊天与消息模板 (`messages.*`)

- `team-chat-format`：`{0}`=队名、`{1}`=职位徽章（队长取 `role-badge-leader` 默认 `"★"`，队员取 `role-badge-member` 默认 `""`）、`{2}`=发送者名、`{3}`=来源服务器 ID、`{4}`=消息内容。
- 其余键涵盖建队、邀请（含 MiniMessage 可点击按钮）、入队、离队、踢出、转让、解散、友伤提示及 `/team info` 各行样式。

### 典型配置片段

```yaml
max-size: 8
name:
  min-length: 2
  max-length: 12
  pattern: "^[A-Za-z0-9_\\u4e00-\\u9fa5-]+$"

default-friendly-fire: false
friendly-fire-protect-pets: true
friendly-fire-protect-potions: true
friendly-fire-notice-cooldown-ms: 1500
invite-expire-seconds: 90

papi:
  no-team: "无"
  no-role: "-"
  role-leader: "队长"
  role-member: "队员"
```

---

## 5. 数据存储与跨服机制

### 数据存储（SQLite / MySQL 双引擎自动建表）

模块首次启用时通过 `SchemaMigration` 创建两张独立业务表：

1. **`{prefix}teams`**（小队主表）：

| 字段名 | 类型 | 约束与说明 |
| :--- | :--- | :--- |
| `team_id` | `VARCHAR(36)` | 主键，小队 UUID |
| `name` | `VARCHAR(32)` | `NOT NULL UNIQUE`（MySQL 索引 `uk_{prefix}teams_name`），小队名称（建队时大小写不敏感查重） |
| `leader_uuid` | `VARCHAR(36)` | `NOT NULL`，队长 UUID（索引 `idx_{prefix}teams_leader`） |
| `friendly_fire` | `BOOLEAN` | `NOT NULL DEFAULT 0/FALSE`，是否允许队内友伤 |
| `created_at` | `BIGINT` | `NOT NULL`，创建时间戳（毫秒） |

2. **`{prefix}team_members`**（成员关系表）：

| 字段名 | 类型 | 约束与说明 |
| :--- | :--- | :--- |
| `team_id` | `VARCHAR(36)` | 复合主键之一，关联小队 UUID |
| `player_uuid` | `VARCHAR(36)` | 复合主键之一，且有**全局唯一约束** `uk_{prefix}team_members_player`（数据库层保证每名玩家最多属于 1 个小队） |
| `role` | `VARCHAR(16)` | `NOT NULL`，职位：`LEADER` 或 `MEMBER` |
| `joined_at` | `BIGINT` | `NOT NULL`，入队时间戳（毫秒） |

### 跨服同步机制

- **跨服频道**：`mod:team`
- **跨服动作清单（6 个动作）**：
  1. `team_sync`：小队创建、加人、离队、踢人、转让队长或切换 `ff` 后，序列化最新完整 `TeamData` JSON 广播全网，各子服即时覆盖内存缓存 `TeamCache`，免伤判定零延迟生效。
  2. `team_disband`：小队解散时清除所有子服缓存并通知远端在线队员。
  3. `team_invite`：定向发往受邀者所在子服，在目标服记录待处理邀请并展示可点击 `[接受]`/`[拒绝]` 按钮。
  4. `team_invite_denied`：受邀者点击拒绝后定向回执邀请者所在子服。
  5. `team_chat`：将 `/tc` 与 `/team chat` 消息全网广播，所有子服向本服在线的同队成员投递。
  6. `team_notify`：支持按 `teamId` 向全队在线成员广播事件通知（入队、离队、转让、切免伤），或按 `targetPlayerUuid` 定向通知单个成员（被移出小队提醒）。

### 单服与多服部署注意事项

- 多服集群请务必启用**共享 MySQL** + **跨服总线（推荐 Redis）**，并在所有子服保持一致的 `max-size` 配置。
- 玩家加入任意子服时，模块也会触发一次异步 `loadTeamByPlayerAsync` 兜底刷新缓存，防止某节点因短暂断连错过跨服同步包。

---

## 6. PlaceholderAPI 变量

| 变量名 | 含义 | 默认返回值（示例） |
| :--- | :--- | :--- |
| `%yess_team_name%` | 玩家当前所在小队名称（无小队返回 `papi.no-team`） | `星辰远征队` 或 `""` |
| `%yess_team_role%` | 玩家在队内的职位（由 `papi.role-leader` / `papi.role-member` / `papi.no-role` 自定义） | `LEADER` / `MEMBER` / `""` |
| `%yess_team_size%` | 玩家所在小队的当前总人数（无小队返回 `0`） | `4` 或 `0` |

---

## 7. 实用场景示例与常见问题排查

### 场景一：多服副本开荒（聊天前缀 + 全向免伤）

1. 在 `modules/team.yml` 中配置 `default-friendly-fire: false`、`friendly-fire-protect-pets: true`、`friendly-fire-protect-potions: true`。
2. 在聊天格式或 TAB 列表中加入 `%yess_team_name%`，队友在生存一区组好队后一起跨服进入副本服，免伤与 `/tc` 小队频道无缝延续，无需重新组队。

### 场景二：队长暂离时安全交接

- 队长因事需要退出队伍时，执行 `/team leave` 会收到防误删提醒；此时可直接执行 `/team promote <队员名>`（哪怕对方处于离线或位于其他子服），数据库会在单事务内原子更新队长并刷新全网缓存，随后原队长再执行 `/team leave` 即可安全离队。

### 常见问题排查

1. **队友之间还是打出了伤害，怎么排查？**
   - 先执行 `/team info` 确认「队内友伤」显示为「关闭(免伤)」（若显示开启，由队长执行 `/team ff` 切换）。
   - 检查是否涉及第三方自定义技能插件绕过了标准 `EntityDamageByEntityEvent`（例如直接调用 `LivingEntity#damage(amount)` 不传攻击者实体）；若是标准玩家/投射物/药水/TNT/驯服宠物伤害都会被自动拦截。
2. **跨服邀请对方时提示玩家不在线**
   - 确认目标玩家所在子服已启用 `team` 模块，且核心 `cross-server.enabled: true`（可通过 `/yess status` 查看全网在线人数是否包含其他子服）。
3. **重装或迁移后玩家提示「你已经在一个小队中」但查不到队伍**
   - 多服环境下切勿混用本地 SQLite 与 MySQL；统一指向同一个 MySQL 库后执行 `/yess reload team` 即可同步最新状态。
