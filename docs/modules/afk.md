# `afk` — 挂机检测、保护与跨服状态同步

> 返回：[模块总览](./README.md) | [架构与核心命令](../architecture.md) | [存储与跨服机制](../storage-and-cross-server.md) | [YEss 首页](../../README.md)

---

## 1. 模块概览

| 属性 | 说明 |
| :--- | :--- |
| **模块 ID** | `afk` |
| **显示名称** | 挂机检测与状态 |
| **所属模块组** | `UtilityModuleGroup`（实用工具组） |
| **默认状态** | **默认关闭（`modules.afk: false`）** |
| **独立配置文件** | `plugins/YEss/modules/afk.yml` |
| **数据持久化** | 无（纯内存状态追踪，退服/停用自动清理） |
| **跨服支持** | 支持全网 AFK 状态缓存同步与可选跨服广播 |

### 核心功能特性

- **手动与自动双触发**：支持玩家通过 `/afk [原因...]` 手动切换挂机状态（支持带空格的多词原因），也支持按无操作时长自动进入挂机。
- **6 维度活跃追踪**：可精细控制移动（方块级位移）、视角转动、方块/物品交互、聊天、执行命令（自动忽略 `/afk` 自身）与背包点击是否重置活跃时间戳并解除挂机。
- **挂机保护机制**：支持挂机期间免疫一切伤害、阻止怪物锁定仇恨、关闭实体碰撞箱防止被推走；退出挂机、玩家下线或模块停用时均会自动恢复碰撞状态，零状态残留。
- **可选超时踢出**：支持长时间无操作自动踢出服务器，并提供 `yess.afk.bypass-kick` 免疫权限。
- **Folia / Canvas 区域线程安全**：超时扫描任务在异步线程运行，命中状态变更、碰撞箱修改或踢出操作时自动切回目标玩家的实体线程执行。
- **跨服状态与 PAPI 集成**：全网同步挂机状态缓存，通过 `%yess_afk%` 与 `%yess_afk_tag%` 可直接在 TAB 列表、计分板或聊天前缀中展示挂机标识。

### 与其他插件共存建议

- 若服务器已安装 **AntiAFKPlus**、**CMI / EssentialsX AFK**、**AFK+** 或使用 **TAB** 内置 AFK 检测，建议保持 `modules.afk: false`，避免同时抢占 `/afk` 命令或重复广播挂机消息。
- 若希望由 YEss 统一管理跨服 AFK 标签并配合 TAB / 聊天插件显示，启用本模块后请关闭其他插件的 `/afk` 注册与自动踢出逻辑，并在 TAB 等插件中直接引用 `%yess_afk_tag%`。

---

## 2. 快速启用

### 方式一：通过核心配置文件开启

编辑 `plugins/YEss/config.yml`，将 `modules.afk` 改为 `true` 后重启或执行 `/yess reload`：

```yaml
modules:
  afk: true
```

### 方式二：运行时热启用（推荐）

在游戏内或控制台执行以下命令即可即时生效，并自动将状态写回 `config.yml`（需 `yess.module.manage` 或 `yess.admin` 权限）：

```text
/yess module enable afk
```

首次启用后，插件会自动释放独立配置文件：`plugins/YEss/modules/afk.yml`。修改配置后可执行热重载（自动按新周期重建扫描任务）：

```text
/yess reload afk
# 或
/yess module reload afk
```

---

## 3. 命令与权限清单

### 命令列表

| 命令与用法 | 别名 | 功能说明 | 权限节点 | 默认权限 | 支持对象 / 跨服 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `/afk [reason...]` | 无 | 手动进入或退出挂机状态；支持附带含空格的挂机原因（如 `/afk 吃饭 10 分钟`） | `yess.afk.use` | `op`（未声明默认公开，需在权限插件授予普通玩家） | 仅玩家；状态自动同步至全网 |

### 附加权限节点

| 权限节点 | 默认权限 | 说明 |
| :--- | :--- | :--- |
| `yess.afk.bypass-kick` | `op` | 免疫 `auto-kick` 长时间挂机自动踢出；达到踢出阈值时若玩家尚未挂机，将自动转为 AFK 而不踢出 |
| `yess.admin` | `op` | YEss 核心管理员权限，自动拥有上述全部权限 |

> [!TIP]
> `yess.afk.use` 在代码中未显式设置 `permissionDefault("true")`，因此 Bukkit 默认仅 OP 拥有。在 LuckPerms 等权限插件中，请记得为默认玩家组添加 `yess.afk.use`：
> ```text
> /lp group default permission set yess.afk.use true
> ```

---

## 4. 配置文件详解 (`modules/afk.yml`)

### 核心配置项说明

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `timeout-seconds` | Long | `300` | 玩家无操作超过多少秒自动进入挂机；设为 `<= 0` 则关闭自动挂机，仅保留手动 `/afk` |
| `check-interval-seconds` | Long | `5` | 后台异步超时扫描任务周期（秒），源码下限钳制为 `1` 秒（20 ticks） |
| `detection.detect-move` | Boolean | `true` | 玩家发生方块整数坐标位移时是否视为活跃并解除挂机 |
| `detection.detect-look` | Boolean | `true` | 玩家转动视角（`yaw` / `pitch` 变化）是否视为活跃 |
| `detection.detect-interact` | Boolean | `true` | 方块/空气/实体右键或左键交互是否视为活跃 |
| `detection.detect-chat` | Boolean | `true` | 发言聊天（`AsyncChatEvent`）是否视为活跃 |
| `detection.detect-command` | Boolean | `true` | 执行指令是否视为活跃（自动豁免 `/afk` 与 `/yess:afk` 本身，防止刚输指令就解除） |
| `detection.detect-inventory` | Boolean | `true` | 点击背包/容器槽位是否视为活跃 |
| `protection.prevent-damage` | Boolean | `true` | 挂机期间是否取消所有 `EntityDamageEvent` 伤害 |
| `protection.prevent-mob-target` | Boolean | `true` | 挂机期间是否阻止生物锁定仇恨（`EntityTargetLivingEntityEvent`） |
| `protection.prevent-push` | Boolean | `true` | 挂机期间是否调用 `setCollidable(false)` 防止被其他玩家或生物推动；退出/下线/停用自动恢复 |
| `auto-kick.enabled` | Boolean | `false` | 是否启用长时间挂机自动踢出 |
| `auto-kick.timeout-seconds` | Long | `900` | 累计无操作达到多少秒后执行踢出（应大于 `timeout-seconds`） |
| `broadcast.local` | Boolean | `true` | 进入/退出挂机时是否向本服全体在线玩家广播；为 `false` 时仅向玩家自己发送私密提示 |
| `broadcast.cross-server` | Boolean | `false` | 是否跨服广播挂机变更消息（需核心开启跨服，且发送服与接收服均设为 `true`） |
| `placeholder.tag` | String | `"[AFK]"` | `%yess_afk_tag%` 在玩家挂机时返回的文本（未挂机时返回空串 `""`） |

### 自包含消息模板 (`messages.*`)

所有消息均支持 MiniMessage 语法与 `{0}`、`{1}`、`{2}` 位置参数：

| 消息键 | 参数说明 |
| :--- | :--- |
| `afk-enter-broadcast` | `{0}` = 玩家名 |
| `afk-enter-reason-broadcast` | `{0}` = 玩家名，`{1}` = 挂机原因 |
| `afk-leave-broadcast` | `{0}` = 玩家名 |
| `afk-enter-cross-server` | `{0}` = 来源服务器 ID，`{1}` = 玩家名 |
| `afk-enter-reason-cross-server` | `{0}` = 来源服务器 ID，`{1}` = 玩家名，`{2}` = 挂机原因 |
| `afk-leave-cross-server` | `{0}` = 来源服务器 ID，`{1}` = 玩家名 |
| `afk-self-enter` | 无参数（`broadcast.local: false` 时仅对本人发送） |
| `afk-self-enter-reason` | `{0}` = 挂机原因 |
| `afk-self-leave` | 无参数 |
| `kick-message` | 自动踢出时的断线提示界面文本 |

### 典型配置片段

```yaml
timeout-seconds: 300
check-interval-seconds: 5

detection:
  detect-move: true
  detect-look: true
  detect-interact: true
  detect-chat: true
  detect-command: true
  detect-inventory: true

protection:
  prevent-damage: true
  prevent-mob-target: true
  prevent-push: true

auto-kick:
  enabled: true
  timeout-seconds: 1200

broadcast:
  local: true
  cross-server: false

placeholder:
  tag: "<gray>[AFK]</gray>"
```

---

## 5. 数据存储与跨服机制

### 数据存储

- **无数据库表**：本模块不创建任何 SQL 表，也不读写 `player_kv`。所有活跃时间戳与挂机状态均维护在内存级线程安全状态机 `AfkStateTracker` 中。
- 玩家下线或模块停用（`/yess module disable afk`）时会自动清理追踪状态，并恢复已被关闭的实体碰撞箱。

### 跨服同步机制

- **跨服频道**：`mod:afk`
- **跨服动作**：`afk_state`
  - 载荷字段：`uuid`、`name`、`server`、`afk`（布尔值）、`reason`（可选）、`broadcast`（是否请求远端广播）。
- **同步表现**：
  1. 即使 `broadcast.cross-server: false`，只要核心 `config.yml` 开启了跨服通信，各子服之间依然会实时同步远端玩家的 AFK 状态缓存（`remoteAfk`），因此在大厅服或其他子服读取 `%yess_afk%` / `%yess_afk_tag%` 时同样能准确反映其挂机状态。
  2. 当处于 AFK 状态的玩家从子服退出（或切服离开）时，源服务器会自动发送一条 `afk=false, broadcast=false` 的静默同步包清除远端缓存，避免产生「幽灵 AFK」残留。
  3. 仅当发送端与接收端同时配置 `broadcast.cross-server: true` 时，接收端才会向本服在线玩家输出跨服挂机公告。

---

## 6. PlaceholderAPI 变量

模块启用后自动注册以下变量（停用时自动注销，零残留）：

| 变量名 | 含义 | 示例返回值 |
| :--- | :--- | :--- |
| `%yess_afk%` | 玩家当前是否处于挂机状态（支持本服与跨服状态） | `true` / `false` |
| `%yess_afk_tag%` | 玩家挂机时的自定义标签（由 `placeholder.tag` 控制） | `[AFK]`（挂机中）或空字符串 `""`（未挂机） |

---

## 7. 实用场景示例与常见问题排查

### 场景一：高并发主生存服防挂机占位（VIP 免疫踢出）

在主生存服配置 5 分钟进入 AFK、20 分钟自动踢出以释放服内承载；同时避免刷怪塔挂机机用「水流转圈」绕过，可关闭 `detect-move` 仅依赖视角/交互/聊天判定：

```yaml
timeout-seconds: 300
detection:
  detect-move: false
  detect-look: true
  detect-interact: true
  detect-chat: true
  detect-command: true
  detect-inventory: true
auto-kick:
  enabled: true
  timeout-seconds: 1200
```

随后在 LuckPerms 中为 VIP / 管理员授予 `yess.afk.bypass-kick`，普通玩家满 20 分钟自动请离，VIP 满 20 分钟仍保留 AFK 保护而不被踢出。

### 场景二：纯净手动挂机 + TAB 列表标识（无公屏刷屏）

若不想让挂机进出消息在公屏刷屏，只需关闭 `broadcast.local` 并配合 TAB 列表展示标签：

```yaml
timeout-seconds: 600
broadcast:
  local: false
  cross-server: false
placeholder:
  tag: " &7[挂机]"
```

然后在 TAB 插件的 `tabname` 格式末尾追加 `%yess_afk_tag%`。

### 常见问题排查

1. **普通玩家执行 `/afk` 提示无权限**
   - 检查权限插件是否已授予 `yess.afk.use`（该节点未设为默认对所有人开放）。
2. **玩家刚输入 `/afk` 就立刻解除挂机**
   - 检查客户端是否有自动移动/自动转动视角类模组（如挂机防踢脚本），或在 `detection` 中临时关闭 `detect-look` 排查是否因鼠标微抖触发 `PlayerMoveEvent`。
3. **跨服广播没有在其他子服显示**
   - 确认所有子服的核心 `config.yml` 均已开启 `cross-server.enabled: true` 且传输正常（可用 `/yess status` 检查），并且**发送服与接收服**的 `modules/afk.yml` 中 `broadcast.cross-server` 均为 `true`。
4. **挂机玩家被怪物攻击或被推入岩浆**
   - 确认 `protection.prevent-damage`、`prevent-mob-target`、`prevent-push` 均为 `true`；注意若玩家尚未达到 `timeout-seconds` 也未手动 `/afk`，保护机制不会生效。
