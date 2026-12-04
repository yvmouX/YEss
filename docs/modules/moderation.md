# `moderation` — 轻量跨服管理、处罚与巡查工具

> 返回：[模块总览](./README.md) | [架构与核心命令](../architecture.md) | [存储与跨服机制](../storage-and-cross-server.md) | [YEss 首页](../../README.md)

---

## 1. 模块概览

| 属性 | 说明 |
| :--- | :--- |
| **模块 ID** | `moderation` |
| **显示名称** | 轻量管理与巡查 |
| **所属模块组** | `AdminModuleGroup`（管理与扩展组） |
| **默认状态** | **默认关闭（`modules.moderation: false`）** |
| **独立配置文件** | `plugins/YEss/modules/moderation.yml` |
| **数据持久化** | 独立业务表 `{prefix}punishments` + 核心表 `{prefix}player_kv`（`namespace="moderation"`） |
| **跨服支持** | 跨服踢出/封禁/禁言/解禁言/警告/冻结/冻结退服告警/隐身/管理频道/Sudo 全覆盖 |

### 核心功能特性（8 组独立子开关，按需零泄漏启停）

本模块内置 **8 组独立子功能开关**（`features.*`）。**未启用的子功能绝不注册其命令、事件监听器、跨服消息订阅与 PAPI 变量**，并且支持修改 `modules/moderation.yml` 后通过 `/yess reload moderation` 在运行时动态增删子功能：

1. **`features.punishments`（默认 `true`）— 处罚与审计系统**：`/kick`、`/ban`、`/tempban`、`/unban`、`/warn`、`/history` 与 `AsyncPlayerPreLoginEvent` 异步查库封禁拦截（过期临时封禁自动失效放行，完整支持离线玩家名与 UUID）。
2. **`features.mute`（默认 `true`）— 通用跨插件禁言**：`/mute`、`/unmute`，在 `AsyncChatEvent`（`LOW`）与 `PlayerCommandPreprocessEvent`（`LOW`）双端拦截公屏发言与可配置的私聊指令表（兼容任意第三方聊天插件）。
3. **`features.freeze`（默认 `true`）— 跨服冻结核查**：`/freeze` 锁定移动（保留视角转动）、破坏、放置、受击、攻击、丢弃、交互与非白名单指令；状态持久化并跨服同步，**被冻结玩家离线时立即向本服及全网管理员发送告警**。
4. **`features.gamemode`（默认 `true`）— 快捷游戏模式切换**：`/gm`（`/gamemode`），支持数字、简写与全称。
5. **`features.vanish`（默认 `true`）— 管理员隐身巡查**：`/vanish`（`/v`），支持 `hidePlayer`/`showPlayer` 隐身、防拾取、免伤害、防怪物仇恨，持久化并跨服同步，注册 `%yess_vanish%`；模块停用或关闭本子开关时自动令所有隐身管理员显形。
6. **`features.inventory-inspect`（默认 `false`）— 背包与末影箱查验**：`/invsee`、`/ecsee` 查看并实时编辑在线玩家背包与末影箱（**默认关闭以避让 OpenInv**）。
7. **`features.staff-chat`（默认 `true`）— 跨服管理员频道**：`/staffchat`（`/sc`），支持单次发言或无参数切换「锁定模式」（自动将后续公屏发言转入跨服管理频道）。
8. **`features.sudo`（默认 `true`）— 远程强制执行**：`/sudo` 强制本服或跨服在线玩家执行命令或发言（`c:` 前缀），严格受 `yess.mod.sudo.exempt` 豁免保护。

### 与其他插件共存建议

- **与 OpenInv 共存**：`features.inventory-inspect` 默认已设为 `false`，完全不会抢占 OpenInv 的 `/invsee` 与 `/ecsee`。
- **与 LiteBans / LibertyBans / AdvancedBan 共存**：若服务器使用专业反作弊封禁系统（如 IP 封禁、Web 封禁榜），只需关闭 `features.punishments: false` 和 `features.mute: false`，依然可以优雅地保留 `freeze`、`vanish`、`staff-chat`、`gamemode` 等轻量巡查工具。
- **与 SuperVanish / PremiumVanish / ESU 共存**：哪项已有更专业的插件就关闭对应的 `features.*` 开关并重载，零命令与监听残留。

---

## 2. 快速启用

### 方式一：通过核心配置文件开启

编辑 `plugins/YEss/config.yml`：

```yaml
modules:
  moderation: true
```

### 方式二：运行时热启用（推荐）

```text
/yess module enable moderation
```

首次启用时会自动通过 `SchemaMigration` 创建 `{prefix}punishments` 表与索引，并释放配置文件：`plugins/YEss/modules/moderation.yml`。修改任何子开关或拦截指令表后，执行热重载即可动态增删命令与监听：

```text
/yess reload moderation
# 或
/yess module reload moderation
```

---

## 3. 命令与权限清单

> 注意：下表命令仅在对应 `features.*` 开关为 `true` 时注册；全部管理权限默认仅 `op`（含 `yess.admin`）拥有。

### 命令列表（共 15 条命令）

| 命令与用法 | 别名 | 所属子开关 | 功能说明 | 权限节点 | 默认权限 | 支持对象 / 跨服 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `/kick <player> [reason...]` | 无 | `punishments` | 踢出在线玩家并写入 `KICK` 审计记录 | `yess.mod.kick` | `op` | 玩家 / 控制台；支持跨服踢出 |
| `/ban <player> [reason...]` | 无 | `punishments` | 永久封禁玩家（支持离线名与 UUID），即时全网踢出 | `yess.mod.ban` | `op` | 玩家 / 控制台；支持跨服与离线 |
| `/tempban <player> <duration> [reason...]` | 无 | `punishments` | 临时封禁玩家（时长支持 `30s`/`10m`/`2h`/`7d`/`1w` 及复合写法如 `1d12h30m`） | `yess.mod.tempban` | `op` | 玩家 / 控制台；支持跨服与离线 |
| `/unban <player>` | 无 | `punishments` | 解除指定玩家当前生效的封禁（支持离线名与 UUID） | `yess.mod.unban` | `op` | 玩家 / 控制台；全网生效 |
| `/warn <player> <reason...>` | 无 | `punishments` | 记录警告并向目标发送提醒（支持离线名与 UUID） | `yess.mod.warn` | `op` | 玩家 / 控制台；支持跨服提醒 |
| `/history <player>` | 无 | `punishments` | 异步按时间倒序查询玩家全部处罚记录（含生效/过期/撤销状态） | `yess.mod.history` | `op` | 玩家 / 控制台；支持离线与 UUID |
| `/mute <player> [duration] [reason...]` | 无 | `mute` | 禁言玩家；首词自动识别时长或永久关键字（`perm`/`permanent`/`forever`/`-1`），否则整段为原因并永久禁言 | `yess.mod.mute` | `op` | 玩家 / 控制台；跨服同步缓存 |
| `/unmute <player>` | 无 | `mute` | 解除指定玩家的禁言并刷新全网缓存 | `yess.mod.unmute` | `op` | 玩家 / 控制台；支持跨服与离线 |
| `/freeze <player>` | 无 | `freeze` | 切换冻结/解冻玩家（冻结中离线触发全网告警） | `yess.mod.freeze` | `op` | 玩家 / 控制台；持久化并跨服同步 |
| `/gm <mode> [player]` | `/gamemode` | `gamemode` | 切换游戏模式；`mode` 支持 `0`/`s`/`survival`、`1`/`c`/`creative`、`2`/`a`/`adventure`、`3`/`sp`/`spec`/`spectator` | `yess.mod.gamemode`（改他人额外需 `yess.mod.gamemode.others`） | `op` | 玩家 / 控制台（须传目标）；仅本服在线 |
| `/vanish [player]` | `/v` | `vanish` | 切换自己或本服在线他人的隐身状态 | `yess.mod.vanish`（切他人额外需 `yess.mod.vanish.others`） | `op` | 玩家 / 控制台（须传目标）；持久化并跨服同步 |
| `/invsee <player>` | 无 | `inventory-inspect` | 查看并实时编辑本服在线玩家背包（禁止查自己） | `yess.mod.invsee` | `op` | 仅玩家；仅本服在线 |
| `/ecsee <player>` | 无 | `inventory-inspect` | 查看并实时编辑本服在线玩家末影箱 | `yess.mod.ecsee` | `op` | 仅玩家；仅本服在线 |
| `/staffchat [message...]` | `/sc` | `staff-chat` | 带内容时向全网管理员发送消息；不带参数时切换管理员频道锁定模式 | `yess.mod.staffchat` | `op` | 玩家（支持锁定与发言）/ 控制台（仅发言）；支持跨服 |
| `/sudo <player> <action...>` | 无 | `sudo` | 强制在线玩家执行命令，或以 `c:<内容>` 强制发言（自动校验豁免权） | `yess.mod.sudo` | `op` | 玩家 / 控制台；支持跨服转发 |

### 附加权限节点

| 权限节点 | 默认权限 | 说明 |
| :--- | :--- | :--- |
| `yess.mod.gamemode.others` | `op` | 允许使用 `/gm <mode> <player>` 切换他人游戏模式 |
| `yess.mod.vanish.others` | `op` | 允许使用 `/vanish <player>` 切换他人隐身状态 |
| `yess.mod.vanish.see` | `op` | 允许看见处于隐身状态的其他管理员 |
| `yess.mod.sudo.exempt` | `op` | 受保护免疫权限：拒绝任何针对拥有此权限玩家的 `/sudo` 操作（本服与跨服接收端均二次校验） |
| `yess.admin` | `op` | YEss 核心管理员权限，自动拥有上述管理权限 |

---

## 4. 配置文件详解 (`modules/moderation.yml`)

### 4.1 独立子开关 (`features.*`)

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `features.punishments` | Boolean | `true` | 控制 `/kick`、`/ban`、`/tempban`、`/unban`、`/warn`、`/history` 与预登录封禁拦截 |
| `features.mute` | Boolean | `true` | 控制 `/mute`、`/unmute` 与聊天/私聊指令禁言拦截 |
| `features.freeze` | Boolean | `true` | 控制 `/freeze`、8 项冻结防护与离线告警 |
| `features.gamemode` | Boolean | `true` | 控制 `/gm`（`/gamemode`） |
| `features.vanish` | Boolean | `true` | 控制 `/vanish`（`/v`）、隐身保护与 `%yess_vanish%` |
| `features.inventory-inspect` | Boolean | **`false`** | 控制 `/invsee` 与 `/ecsee`（默认关闭以避让 OpenInv） |
| `features.staff-chat` | Boolean | `true` | 控制 `/staffchat`（`/sc`）与锁定频道监听 |
| `features.sudo` | Boolean | `true` | 控制 `/sudo` |

### 4.2 默认文案与细分规则

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `defaults.kick-reason` | String | `"违反服务器规则"` | `/kick` 未填写原因时的默认文案 |
| `defaults.ban-reason` | String | `"违反服务器规则"` | `/ban` 与 `/tempban` 未填写原因时的默认文案 |
| `defaults.mute-reason` | String | `"违反聊天规范"` | `/mute` 未填写原因时的默认文案 |
| `defaults.history-limit` | Int | `20` | `/history` 单次默认展示条数（源码钳制在 `1 ~ 100` 之间） |
| `mute.blocked-commands` | List\<String\> | `["msg","w","r","tell","whisper","reply","m","pm","t","me","emsg","etell"]` | 禁言期间额外拦截的指令列表（忽略大小写，自动剥离 `/` 与命名空间前缀如 `minecraft:tell`、`yess:msg`） |
| `freeze.allowed-commands` | List\<String\> | `["msg","w","r","tell","helpop"]` | 冻结期间仅允许执行的申诉/联系指令白名单，其余指令全部拦截 |
| `vanish.prevent-pickup` | Boolean | `true` | 隐身期间是否禁止拾取地面掉落物 |
| `vanish.prevent-damage` | Boolean | `true` | 隐身期间是否免疫所有伤害 |
| `vanish.prevent-mob-target` | Boolean | `true` | 隐身期间是否阻止怪物锁定仇恨 |
| `staff-chat.log-to-console` | Boolean | `true` | 管理员频道发言是否同时打印至服务端控制台 |

### 4.3 自包含消息 (`messages.*`)

包含全部命令用法提示（`usage-*`）、`invalid-duration`、封禁/踢出断线屏幕模板（`kick-screen` / `ban-screen` 支持 `\n` 多行）、禁言/警告/历史/冻结/游戏模式/隐身/查背包/管理频道与 Sudo 的完整可自定义中文消息。

---

## 5. 数据存储与跨服机制

### 数据存储（SQLite / MySQL 双引擎自动建表）

1. **独立业务表 `{prefix}punishments`**（模块首次启用时通过 `SchemaMigration` 创建）：

| 字段名 | 类型（SQLite / MySQL） | 说明 |
| :--- | :--- | :--- |
| `id` | `INTEGER AUTOINCREMENT` / `BIGINT AUTO_INCREMENT` | 自增主键 |
| `type` | `VARCHAR(16) NOT NULL` | 处罚类型：`BAN` / `MUTE` / `WARN` / `KICK` |
| `target_uuid` | `VARCHAR(36) NOT NULL` | 被处罚玩家 UUID（完整支持离线玩家） |
| `target_name` | `VARCHAR(32) NOT NULL` | 处罚时的目标玩家名快照 |
| `actor_uuid` | `VARCHAR(36) NULL` | 执行者 UUID（控制台操作时为 `NULL`） |
| `actor_name` | `VARCHAR(32) NOT NULL` | 执行者名称 |
| `reason` | `TEXT NOT NULL` | 处罚原因 |
| `created_at` | `BIGINT NOT NULL` | 创建时间戳（毫秒） |
| `expires_at` | `BIGINT NOT NULL` | 到期时间戳（毫秒，`-1` 表示永久或瞬时记录） |
| `active` | `BOOLEAN NOT NULL DEFAULT 1` | 当前是否生效（同类型新 `BAN`/`MUTE` 写入时会在事务内将旧生效记录标为 `active=0, revoked_by='REPLACED'`；到期自动标为 `revoked_by='EXPIRED'`） |
| `revoked_by` | `VARCHAR(64) NULL` | 撤销者名称、`EXPIRED` 或 `REPLACED` |
| `revoked_at` | `BIGINT NULL` | 撤销/失效时间戳（毫秒） |

内置索引：
- `idx_{prefix}punishments_target_type_active (target_uuid, type, active)`：保障登录封禁拦截与禁言查询毫秒级命中。
- `idx_{prefix}punishments_target_created (target_uuid, created_at)`：加速 `/history` 倒序查询。

2. **复用核心表 `{prefix}player_kv`**（`namespace = "moderation"`）：
   - `k = "vanished"`：存储 `"true"` / `"false"`，记录隐身持久化状态。
   - `k = "frozen"`：存储 `"true"` / `"false"`，记录冻结持久化状态。

### 跨服同步机制

- **跨服频道**：`mod:moderation`（仅在对应子开关启用时订阅）
- **跨服动作清单（10 个动作）**：
  - `punishments` 子开关：`kick`（定向踢出）、`ban`（全网广播踢出，防止切服竞争）、`warn`（定向在线警告提醒）。
  - `mute` 子开关：`mute`（全网广播即时生效禁言缓存并通知在线目标）、`unmute`（全网广播清除禁言缓存）。
  - `freeze` 子开关：`freeze`（全网同步冻结/解冻状态并通知）、`freeze_quit`（被冻结玩家离线时向全网拥有 `yess.mod.freeze` 的管理员告警）。
  - `vanish` 子开关：`vanish`（全网同步隐身状态）。
  - `staff-chat` 子开关：`staff_chat`（全网广播管理员频道消息）。
  - `sudo` 子开关：`sudo`（定向发往目标所在子服执行，接收端仍二次校验 `yess.mod.sudo.exempt`）。

### 单服与多服部署注意事项

- **多服集群必须配置共享 MySQL**：`AsyncPlayerPreLoginEvent` 会在玩家连入任何子服时实时异步查询 `{prefix}punishments` 校验封禁状态；如果各子服使用各自独立的 SQLite，在一个子服 `/ban` 无法阻止玩家登录其他子服。
- 跨服 `kick` / `ban` / `mute` / `freeze` / `staff_chat` 均依赖核心跨服通信，推荐使用 `transport: "redis"` 实现毫秒级即时拦截。

---

## 6. PlaceholderAPI 变量

| 变量名 | 生效条件 | 含义 | 返回值 |
| :--- | :--- | :--- | :--- |
| `%yess_vanish%` | 仅当 `features.vanish: true` 时注册（关闭后自动注销） | 玩家当前是否处于隐身状态 | `true` / `false` |

---

## 7. 实用场景示例与常见问题排查

### 场景一：已有 OpenInv + LiteBans 的服务器，只取 YEss 巡查四件套

如果你只想用 YEss 的冻结、隐身、游戏模式与跨服管理频道，而把封禁/禁言交给 LiteBans、背包检查交给 OpenInv：

```yaml
features:
  punishments: false
  mute: false
  freeze: true
  gamemode: true
  vanish: true
  inventory-inspect: false
  staff-chat: true
  sudo: false
```

重载后 `/ban`、`/mute`、`/invsee`、`/sudo` 均不会注册，与外部插件零冲突。

### 场景二：反作弊人工核查标准流程（隐身 → 冻结 → 查历史 → 临时封禁）

1. 管理员输入 `/v` 隐身并输入 `/sc 正在巡查玩家 BadPlayer` 跨服通知其他在线管理。
2. 观察到疑似违规行为后，输入 `/freeze BadPlayer` 锁死其移动与操作，并通过 `/msg BadPlayer 请在 3 分钟内配合屏幕核查` 沟通（`msg`/`r`/`helpop` 默认在 `freeze.allowed-commands` 白名单内，对方可以回复申诉）。
3. 若对方心虚强退，全网所有子服管理员均会立刻收到 `[冻结告警]` 提示；管理员随后查看 `/history BadPlayer`，并执行 `/tempban BadPlayer 7d 冻结核查期间恶意逃逸`，全网即刻生效并入库留档。

### 常见问题排查

1. **为什么 `/invsee` 和 `/ecsee` 提示未知命令？**
   - 为了避让 OpenInv，`features.inventory-inspect` **默认值为 `false`**。如确认服务器未装 OpenInv 且需要使用，请将其改为 `true` 并执行 `/yess reload moderation`。
2. **禁言玩家依然能用某个小众私聊指令（如 `/tellraw` 或自定义 `/whisper2`）发消息**
   - 在 `mute.blocked-commands` 中补充该命令的主名称（不含 `/` 和命名空间前缀），执行 `/yess reload moderation` 即可即时拦截。
3. **跨服执行 `/sudo` 某管理员没有生效且没有报错**
   - 本服执行 `/sudo` 时会当场提示 `sudo-exempt`；跨服转发时，接收端在真正执行前仍会强制二次校验目标是否拥有 `yess.mod.sudo.exempt`（OP / `yess.admin` 默认拥有），命中豁免权时会被静默拦截以确保安全。
4. **临时封禁到期后，玩家在 `/history` 里还是显示曾经的记录吗？**
   - 是的，`/history` 保留完整审计历史；到期后状态标签会自动显示为「已过期」（并在下一次检查时将数据库 `active` 标记为失效、`revoked_by` 记为 `EXPIRED`），玩家可直接正常登录游戏。
