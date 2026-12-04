# `announcement` — 定时公告、跨服广播、欢迎页与进退服消息

> 返回：[模块总览](./README.md) | [架构与核心命令](../architecture.md) | [存储与跨服机制](../storage-and-cross-server.md) | [YEss 首页](../../README.md)

---

## 1. 模块概览

| 属性 | 说明 |
| :--- | :--- |
| **模块 ID** | `announcement` |
| **显示名称** | 定时公告与广播 |
| **所属模块组** | `SocialModuleGroup`（社交通信组） |
| **默认状态** | **默认关闭（`modules.announcement: false`）** |
| **独立配置文件** | `plugins/YEss/modules/announcement.yml` |
| **数据持久化** | 复用核心表 `{prefix}player_kv`（`namespace="announcement"`, `k="enabled"`） |
| **跨服支持** | 支持全网广播 `/broadcast`、全网手动触发公告 `/announce send <序号> -g` 与免打扰开关同步 |

### 核心功能特性（4 大独立子开关）

本模块内部将 4 项功能拆分为彼此独立的开关，**未开启的子功能绝不注册对应命令、定时任务与 PAPI 变量**，并支持 `/yess reload announcement` 热切换：

1. **`scheduler.enabled`（默认 `true`）— 定时自动公告**：
   - 支持 `CHAT`（多行聊天）、`ACTION_BAR`（快捷栏上方）、`TITLE`（主副标题）与 `BOSS_BAR`（顶部血条，自动延时隐藏并在退服/重载/停用时自动回收）4 种展示形式。
   - 支持 `SEQUENTIAL`（顺序轮播）与 `RANDOM`（随机抽取且避免连续重复）两种模式，支持按在线人数门槛触发、单条公告权限过滤与附加音效。
   - 玩家可通过 `/announce toggle` 开启免打扰模式，管理员可通过 `/announce list` / `/announce send <序号> [-g]` 手动插播。
2. **`broadcast.enabled`（默认 `true`）— 跨服全网广播**：
   - 提供 `/broadcast [-l] <消息...>`（支持 MiniMessage 与传统色码），默认向全网所有子服同步广播，附加 `-l` 参数则临时仅发本服。
3. **`welcome.enabled`（默认 `true`）— 欢迎页与 `/motd`、`/rules`**：
   - 区分普通入服与首次入服，自动在实体线程延迟指定 tick 发送聊天欢迎语、Title 与提示音（首次入服还支持全服欢迎播报）。
   - 提供 `/motd` 与 `/rules` 信息查询命令。
4. **`event-messages.enabled`（默认 `false`）— 自定义进退服消息**：
   - 默认关闭以避让其他进退服或聊天插件；开启后可自定义普通加入、首次加入与退出消息，留空并配合 `suppress-when-empty: true` 可静默隐藏原版进退服提示。

### 与其他插件共存建议

- 若已有 **CarbonChat**、**DeluxeJoin**、**TAB** 或 **CustomJoinMessages** 接管进退服消息，保持 `event-messages.enabled: false`（默认值）即可和平共存。
- 若已有独立公告插件（如 **TAB Announcements**、**AutoMessage**）但只需要 `/broadcast` 或 `/motd`/`/rules`，可将 `scheduler.enabled` 设为 `false`，仅保留所需子功能。

---

## 2. 快速启用

### 方式一：通过核心配置文件开启

编辑 `plugins/YEss/config.yml`：

```yaml
modules:
  announcement: true
```

### 方式二：运行时热启用（推荐）

```text
/yess module enable announcement
```

首次启用后会释放独立配置文件：`plugins/YEss/modules/announcement.yml`。调整子开关或公告条目后，执行以下命令即可动态生效（自动清理旧 BossBar 并重新绑定命令与定时任务）：

```text
/yess reload announcement
# 或
/yess module reload announcement
```

---

## 3. 命令与权限清单

> 注意：下表中的命令仅在对应子功能开关为 `true` 时才会注册到服务器。

| 命令与用法 | 别名 | 所属子开关 | 功能说明 | 权限节点 | 默认权限 | 支持对象 / 跨服 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `/announce` | `/ann` | `scheduler.enabled` | 显示公告子命令帮助 | 无（执行子命令时校验） | 所有人 | 玩家 / 控制台 |
| `/announce toggle` | `/ann toggle` | `scheduler.enabled` | 切换是否接收定时自动公告（免打扰开关） | `yess.announce.toggle` | `true`（所有玩家） | 仅玩家；持久化并跨服同步 |
| `/announce list` | `/ann list` | `scheduler.enabled` | 查看已配置的定时公告 1-based 序号、类型与文本预览 | `yess.announce.send` | `op` | 玩家 / 控制台 |
| `/announce send <index>` | `/ann send <index>` | `scheduler.enabled` | 手动向本服立即触发第 `index` 号公告（无视免打扰开关） | `yess.announce.send` | `op` | 玩家 / 控制台；仅本服 |
| `/announce send <index> -g` | `/ann send <index> -g` | `scheduler.enabled` | 手动向全网所有子服立即触发第 `index` 号公告 | `yess.announce.send` | `op` | 玩家 / 控制台；支持跨服 |
| `/broadcast <message...>` | `/bc`, `/sayall` | `broadcast.enabled` | 发送全网跨服广播（当 `broadcast.cross-server: true` 且跨服启用时） | `yess.announce.broadcast` | `op` | 玩家 / 控制台；支持跨服 |
| `/broadcast -l <message...>` | `/bc -l`, `/sayall -l` | `broadcast.enabled` | 临时仅向当前子服发送广播（使用 `local-format`） | `yess.announce.broadcast` | `op` | 玩家 / 控制台；仅本服 |
| `/motd` | 无 | `welcome.enabled` | 查看服务器欢迎信息（`welcome.motd`） | `yess.announce.motd` | `true`（所有玩家） | 玩家 / 控制台 |
| `/rules` | 无 | `welcome.enabled` | 查看服务器规则（`welcome.rules`） | `yess.announce.rules` | `true`（所有玩家） | 玩家 / 控制台 |

> 拥有核心权限 `yess.admin` 的管理员自动拥有以上全部权限。此外，每条定时公告还可在配置中单独指定 `permission` 字段进行受众过滤。

---

## 4. 配置文件详解 (`modules/announcement.yml`)

### 4.1 定时自动公告 (`scheduler.*`)

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `scheduler.enabled` | Boolean | `true` | 子开关：控制定时公告任务、`/announce` 命令与 `%yess_announce_enabled%` 变量 |
| `scheduler.interval-seconds` | Int | `300` | 轮播间隔秒数（源码下限钳制为 `5` 秒 / 100 ticks） |
| `scheduler.mode` | String | `"SEQUENTIAL"` | 轮播模式：`SEQUENTIAL`（顺序循环）或 `RANDOM`（随机抽取，条目 `>= 2` 时防连续重复） |
| `scheduler.min-players` | Int | `1` | 触发定时公告所需的最少本服在线人数（低于该人数跳过本轮） |
| `scheduler.entries` | List\<Map\> | 4 条示例 | 公告条目列表（见下表字段说明） |

**单条 `scheduler.entries[]` 支持字段**（模板支持 `{player}`、`{world}`、`{server}` 与任意 PAPI / `%yess_*%`）：

| 字段 | 适用类型 | 类型 / 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `type` | 全部 | String (`"CHAT"`) | `CHAT` / `ACTION_BAR` / `TITLE` / `BOSS_BAR` |
| `lines` | `CHAT` | List\<String\> (`[]`) | 多行聊天消息（若留空且填了 `message` 会自动退化为单行） |
| `message` | `ACTION_BAR` / `BOSS_BAR` | String (`""`) | 单行提示文本或 BossBar 标题 |
| `title` / `subtitle` | `TITLE` | String (`""`) | 主标题与副标题文本 |
| `fade-in` / `stay` / `fade-out` | `TITLE` | Int (`10` / `50` / `10`) | 淡入 / 停留 / 淡出时长（单位：tick，20 ticks = 1 秒） |
| `color` | `BOSS_BAR` | String (`"YELLOW"`) | Adventure `BossBar.Color`：`PINK`/`BLUE`/`RED`/`GREEN`/`YELLOW`/`PURPLE`/`WHITE` |
| `overlay` | `BOSS_BAR` | String (`"PROGRESS"`) | Adventure `BossBar.Overlay`：`PROGRESS`/`NOTCHED_6`/`NOTCHED_10`/`NOTCHED_12`/`NOTCHED_20` |
| `duration-seconds` | `BOSS_BAR` | Int (`8`) | BossBar 展示秒数（下限 `1` 秒），到期后自动隐藏 |
| `sound` / `sound-volume` / `sound-pitch` | 全部 | String (`""`) / Float (`1.0` / `1.0`) | 公告送达时可选播放的音效 |
| `permission` | 全部 | String (`""`) | 可选权限过滤节点；非空时仅对拥有该权限的玩家展示（例如仅对新手或 VIP 展示） |

### 4.2 跨服广播 (`broadcast.*`)

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `broadcast.enabled` | Boolean | `true` | 子开关：控制 `/broadcast`（`/bc`、`/sayall`）命令与跨服广播接收 |
| `broadcast.cross-server` | Boolean | `true` | 是否默认向全网广播（需核心跨服启用；仍可用 `-l` 临时限本服） |
| `broadcast.format` | String | `"<dark_gray>[<gradient:#F59E0B:#EF4444><bold>全服广播</bold></gradient><dark_gray>] <white>{message}"` | 全网广播模板（可用 `{message}`、`{sender}`、`{server}`） |
| `broadcast.local-format` | String | `"<dark_gray>[<gold><bold>公告</bold></gold><dark_gray>] <white>{message}"` | 仅本服广播模板（使用 `-l` 或跨服未开启时） |
| `broadcast.sound` | String | `"block.note_block.pling"` | 广播提示音（留空关闭） |
| `broadcast.sound-volume` | Float | `0.8` | 提示音量 |
| `broadcast.sound-pitch` | Float | `1.2` | 提示音调 |
| `broadcast.log-to-console` | Boolean | `true` | 广播消息是否同时记录到控制台日志 |

### 4.3 欢迎页与信息页 (`welcome.*`)

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `welcome.enabled` | Boolean | `true` | 子开关：控制入服欢迎页与 `/motd`、`/rules` 命令 |
| `welcome.delay-ticks` | Int | `2` | 玩家加入后延迟多少 tick 在实体线程发送欢迎内容（运行期最小 1 tick，防止被其他登录消息顶掉） |
| `welcome.join.*` | Section | 见默认配置 | 老玩家入服配置：`lines`、`title`、`subtitle`、`fade-in`（10）、`stay`（40）、`fade-out`（10）、`sound`（`"entity.player.levelup"`）、`sound-volume`（0.6）、`sound-pitch`（1.2） |
| `welcome.first-join.*` | Section | 见默认配置 | 首次入服配置（依据 `!player.hasPlayedBefore()`）：结构同 `welcome.join`，额外支持 `broadcast`（全服新玩家欢迎语，留空则不播报） |
| `welcome.motd` | List\<String\> | 5 行示例 | `/motd` 展示内容，支持 `{player}`、`{world}`、`{server}` 与 PAPI |
| `welcome.rules` | List\<String\> | 5 行示例 | `/rules` 展示内容，支持 `{player}`、`{world}`、`{server}` 与 PAPI |

### 4.4 自定义进退服消息 (`event-messages.*`)

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `event-messages.enabled` | Boolean | **`false`** | 子开关：是否接管 `PlayerJoinEvent` 与 `PlayerQuitEvent` 的进退服消息 |
| `event-messages.suppress-when-empty` | Boolean | `true` | 当下方对应模板设为 `""` 空字符串时，是否置空隐藏原版进退服提示 |
| `event-messages.join` | String | `"<dark_gray>[<green>+</green><dark_gray>] <gray>{player} 加入了游戏"` | 普通玩家加入消息模板 |
| `event-messages.first-join` | String | `"<dark_gray>[<aqua>NEW</aqua><dark_gray>] <white>{player} <gray>首次加入了服务器！"` | 首次加入消息模板（留空时回退 `event-messages.join`） |
| `event-messages.quit` | String | `"<dark_gray>[<red>-</red><dark_gray>] <gray>{player} 离开了游戏"` | 玩家离开消息模板 |

### 4.5 自包含消息 (`messages.*`)

包含 `toggle-on`、`toggle-off`、`send-success`、`send-success-global`、`invalid-index`、`no-entries`、`list-header`、`list-entry`、`help`。

---

## 5. 数据存储与跨服机制

### 数据存储

- **无额外独立表**，复用核心表 `{prefix}player_kv`：
  - `namespace = "announcement"`
  - `k = "enabled"`
  - `v = "true"` / `"false"`（默认 `"true"`，表示正常接收定时公告）
- 玩家下线时自动释放内存缓存与该玩家名下所有活跃 BossBar。

### 跨服同步机制

- **跨服频道**：`mod:announcement`
- **跨服动作清单**：
  1. `broadcast`：将 `/broadcast` 的 `senderName` 与 `message` 广播至所有开启了 `broadcast.enabled: true` 的子服，各节点以全局广播模板渲染并播放提示音。
  2. `announce_send`：将 `/announce send <index> -g` 的 1-based 序号广播至全网子服；各子服按本地配置的对应序号立即下发公告（请保持多服间 `scheduler.entries` 序号一致）。
  3. `toggle_sync`：同步玩家 `/announce toggle` 免打扰状态至全网子服缓存，确保切服后立即生效。

---

## 6. PlaceholderAPI 变量

| 变量名 | 生效条件 | 含义 | 返回值 |
| :--- | :--- | :--- | :--- |
| `%yess_announce_enabled%` | 仅当 `scheduler.enabled: true` 时注册 | 玩家当前是否开启定时自动公告接收 | `on`（开启接收）/ `off`（已开启免打扰） |

> 公告、欢迎页、MOTD、Rules 与进退服模板均原生支持任意 PlaceholderAPI 变量，并在未安装 PlaceholderAPI 时自动解析核心内置的 `%yess_*%` 变量。

---

## 7. 实用场景示例与常见问题排查

### 场景一：仅开启跨服 `/broadcast` 与 `/rules`，关闭定时公告和进退服消息

若服务器已使用 TAB 负责定时公告与进退服提示，只想使用 YEss 的全网广播和规则指令：

```yaml
scheduler:
  enabled: false
broadcast:
  enabled: true
  cross-server: true
welcome:
  enabled: true
  join:
    lines: []
    title: ""
    subtitle: ""
    sound: ""
  first-join:
    lines: []
    title: ""
    subtitle: ""
    sound: ""
    broadcast: ""
event-messages:
  enabled: false
```

重载后 `/announce` 命令与 `%yess_announce_enabled%` 自动注销，完全不占内存和命令名空间。

### 场景二：向特定权限组定向推送定时公告（如新手引导）

在 `scheduler.entries` 中利用内置 `permission` 字段区分受众：

```yaml
scheduler:
  enabled: true
  interval-seconds: 240
  mode: "RANDOM"
  entries:
    - type: "BOSS_BAR"
      message: "<green>新手福利：输入 <yellow>/kit get starter</yellow> 领取开荒礼包！"
      color: "GREEN"
      overlay: "NOTCHED_10"
      duration-seconds: 10
      permission: "group.newbie"
```

### 常见问题排查

1. **执行 `/announce send 1 -g` 后，其他子服播出的公告内容与本服不一致**
   - `announce_send` 跨服载荷传递的是公告的 1-based 序号 `index`，各子服按自身 `modules/announcement.yml` 中的对应条目渲染。跨服统一插播前请保持各子服 `scheduler.entries` 顺序一致。
2. **自定义进退服消息改了配置却不生效**
   - 检查 `event-messages.enabled` 是否已由默认的 `false` 改为 `true`，并执行 `/yess reload announcement`。若其他插件（如 CarbonChat）在更高优先级覆盖了 `joinMessage`/`quitMessage`，请关闭另一插件的进退服接管。
3. **大厅服不想显示原版进退服刷屏**
   - 开启 `event-messages.enabled: true`，将 `suppress-when-empty: true`，并把 `join`、`first-join`、`quit` 全部设为 `""` 即可彻底静默。
