# `chat` — 聊天格式、敏感词过滤、@提醒与跨服公屏

> 返回：[模块总览](./README.md) | [架构与核心命令](../architecture.md) | [存储与跨服机制](../storage-and-cross-server.md) | [YEss 首页](../../README.md)

---

## 1. 模块概览

| 属性 | 说明 |
| :--- | :--- |
| **模块 ID** | `chat` |
| **显示名称** | 聊天频道与格式 |
| **所属模块组** | `SocialModuleGroup`（社交通信组） |
| **默认状态** | **默认关闭（`modules.chat: false`）** |
| **独立配置文件** | `plugins/YEss/modules/chat.yml` |
| **数据持久化** | 无（冷却时间戳为内存级，退服/停用自动清理） |
| **跨服支持** | 支持跨服公屏同步、跨服 `@玩家` 提醒与跨服清屏 `/clearchat -g` |

### 核心功能特性

- **安全防注入的 MiniMessage 聊天格式**：监听 Paper 原生 `AsyncChatEvent`，PlaceholderAPI 变量**仅解析于配置模板**，绝不展开玩家输入的正文，彻底杜绝 `%...%` 信息泄露或 `<click>` / `<hover>` 恶意标签注入。
- **按权限组分级模板**：支持 **Vault 主权限组** 与 **显式权限节点（按 `priority` 降序）** 双重匹配；显式权限匹配自带防 OP 通配保护（避免 OP 自动误命中未显式赋予的组模板）。
- **权限分级色码**：无权限玩家强制纯文本；`yess.chat.color` 仅解析 `&` / `&#RRGGBB`（绝不解析 `<tag>`）；`yess.chat.minimessage` 仅开放安全样式子集（颜色、装饰、渐变、彩虹、重置）。
- **敏感词过滤**：支持普通关键词与 `regex:` 正则表达式，提供 `REPLACE`（替换掩码，支持等长替换）与 `BLOCK`（拦截发言）两种模式；无效正则会自动跳过防止崩溃。
- **冷却防刷屏与清屏**：支持小数秒级冷却间隔与 `/clearchat [-g]` 本服/跨服清屏。
- **`@玩家` 跨服提醒**：按玩家名长度降序匹配（避免 `@Alex` 截断 `@Alex123`），高亮显示并切回实体线程向被提及者播放提示音与 ActionBar（支持跨服提及）。
- **跨服公屏同步**：基于 GSON Component 完整保留原服渲染样式，可为各子服配置中文显示名称。

### 与其他插件共存建议

- 若服务器已使用 **CarbonChat**、**TrChat**、**VentureChat**、**ChatControl**、**EssentialsXChat** 等聊天接管插件，**强烈建议保持 `modules.chat: false`**，以免双方同时监听 `AsyncChatEvent` 造成格式冲突或跨服公屏重复发送。
- 若希望仅使用 YEss 的私聊（`private-message`）或定时公告（`announcement`），可单独开启对应模块而无需启用 `chat`。
- 与 YEss `moderation` 模块的禁言功能（`EventPriority.LOW`）与管理员锁定聊天（`EventPriority.LOWEST`）天然兼容：`chat` 监听优先级为 `HIGHEST` 且 `ignoreCancelled = true`，被禁言或发往管理频道的消息不会被重复渲染或跨服公屏广播。

---

## 2. 快速启用

### 方式一：通过核心配置文件开启

编辑 `plugins/YEss/config.yml`：

```yaml
modules:
  chat: true
```

### 方式二：运行时热启用（推荐）

```text
/yess module enable chat
```

首次启用后会自动生成独立配置文件：`plugins/YEss/modules/chat.yml`。修改配置后可通过以下命令热重载（即时重建敏感词正则与格式配置快照）：

```text
/yess reload chat
# 或
/yess module reload chat
```

---

## 3. 命令与权限清单

### 命令列表

| 命令与用法 | 别名 | 功能说明 | 权限节点 | 默认权限 | 支持对象 / 跨服 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `/clearchat` | `/cc` | 向本服非免疫玩家发送多行空白清空聊天屏幕并通告清屏者 | `yess.chat.clear` | `op` | 玩家 / 控制台；仅本服 |
| `/clearchat -g` | `/cc -g` | 清空本服聊天屏幕并向全网所有子服广播清屏（跨服未启用时自动回退本服并提示） | `yess.chat.clear` | `op` | 玩家 / 控制台；支持跨服 |

### 聊天能力与组格式权限节点

| 权限节点 | 默认权限 | 说明 |
| :--- | :--- | :--- |
| `yess.chat.color` | `op` | 允许玩家在聊天中使用 `&` 及 `&#RRGGBB` 传统颜色码（不解析 MiniMessage `<tag>`） |
| `yess.chat.minimessage` | `op` | 允许玩家使用安全 MiniMessage 标签子集（`color`、`decorations`、`gradient`、`rainbow`、`reset`）；屏蔽 `<click>`、`<hover>`、`<selector>`、`<nbt>` 等危险标签 |
| `yess.chat.bypass-filter` | `op` | 免疫敏感词过滤（替换与拦截均跳过） |
| `yess.chat.bypass-cooldown` | `op` | 免疫聊天冷却防刷屏 |
| `yess.chat.clear.bypass` | `op` | 被 `/clearchat` 清屏时跳过空白行（仍会看到清屏通告提示） |
| `yess.chat.group.<组名>` | 无（需显式授予） | 对应 `format.groups.<组名>.permission` 的默认权限节点（内置示例含 `yess.chat.group.admin`、`yess.chat.group.vip`） |
| `yess.admin` | `op` | YEss 核心管理员权限，自动拥有上述管理与能力权限 |

---

## 4. 配置文件详解 (`modules/chat.yml`)

### 4.1 子服显示名映射 (`server-display-names.*`)

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `server-display-names.<server-id>` | Map\<String, String\> | `survival-1: "生存一区"`、`survival-2: "生存二区"`、`lobby: "大厅"` | 将核心 `config.yml` 中的 `server-id` 映射为易读名称（支持 MiniMessage 样式），用于 `{server_display}`；未配置时自动回退为原始 `server-id` |

### 4.2 聊天格式 (`format.*`)

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `format.enabled` | Boolean | `true` | 是否接管 `AsyncChatEvent` 聊天格式渲染器；设为 `false` 时保留过滤/冷却/@提醒/跨服功能，聊天以 `<玩家名> 消息` 形式传入跨服 |
| `format.default` | String | `"<dark_gray>[<aqua>{server_display}</aqua>] <white>{displayname}</white><dark_gray>: <reset>{message}"` | 默认聊天格式模板 |
| `format.groups.<id>.priority` | Int | `0`（示例中 `admin=100`、`vip=50`） | 权限组匹配优先级，**数值越大优先级越高** |
| `format.groups.<id>.permission` | String | `"yess.chat.group.<id>"` | 显式匹配该组所需的权限节点 |
| `format.groups.<id>.format` | String | 见默认配置 | 该组的聊天格式模板 |

**聊天模板可用内置占位符**（除此之外还支持任意 PlaceholderAPI 变量 `%...%`，未安装 PAPI 时仍会自动解析内置 `%yess_*%`）：
- `{server}`：当前子服 `server-id`
- `{server_display}`：映射后的子服显示名
- `{player}`：玩家真实用户名
- `{displayname}`：玩家显示名（若启用 `nick` 模块会自动呈现彩色昵称）
- `{world}`：玩家当前所在世界名
- `{message}`：经过过滤与权限安全渲染后的消息组件

### 4.3 敏感词过滤 (`filter.*`)

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `filter.enabled` | Boolean | `true` | 是否开启敏感词过滤 |
| `filter.mode` | String | `"REPLACE"` | 过滤模式：`REPLACE`（替换掩码）或 `BLOCK`（直接取消发言并提示） |
| `filter.replacement` | String | `"*"` | `REPLACE` 模式使用的掩码字符或固定替换词 |
| `filter.mask-length` | Boolean | `true` | 当 `replacement` 为单字符时，是否按命中敏感词的长度等长重复替换（例如 3 字敏感词替换为 `***`） |
| `filter.case-insensitive` | Boolean | `true` | 匹配时是否忽略英文大小写（含 Unicode 大小写折叠） |
| `filter.words` | List\<String\> | `["傻逼", "草泥马", "nmsl"]` | 敏感词列表；以 `regex:` 开头的条目会作为正则表达式编译（如 `"regex:https?://\\S+"`），语法错误的正则会被静默跳过 |

### 4.4 冷却防刷屏 (`cooldown.*`)

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `cooldown.enabled` | Boolean | `true` | 是否启用发言冷却 |
| `cooldown.seconds` | Double | `1.5` | 两次发言最小间隔秒数（支持小数；设为 `0` 等效于关闭） |

### 4.5 `@玩家` 提醒 (`mention.*`)

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `mention.enabled` | Boolean | `true` | 是否启用 `@玩家` 提及高亮与提醒 |
| `mention.prefix` | String | `"@"` | 提及触发前缀（留空自动回退 `"@"`） |
| `mention.format` | String | `"<yellow><bold>@{name}</bold></yellow>"` | 聊天消息中提及标签的高亮样式（支持 `{name}`） |
| `mention.sound` | String | `"entity.experience_orb.pickup"` | 被提及时播放的提示音键名（留空不播放；兼容命名空间键与枚举下划线写法） |
| `mention.sound-volume` | Float | `1.0` | 提示音量（下限 `0.0`） |
| `mention.sound-pitch` | Float | `1.2` | 提示音调（下限 `0.1`） |
| `mention.cross-server` | Boolean | `true` | 是否将其他子服的在线玩家也纳入 `@` 提及候选并发送跨服提醒 |
| `mention.allow-self` | Boolean | `false` | 是否允许玩家 `@自己` 触发提醒 |
| `mention.notify-actionbar` | Boolean | `true` | 被提及时是否同时发送 ActionBar 提示 |

### 4.6 跨服公屏与清屏 (`cross-server-chat.*` / `clear-chat.*`)

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `cross-server-chat.enabled` | Boolean | `true` | 是否同步公屏聊天至其他子服（依赖核心 `cross-server.enabled: true`） |
| `cross-server-chat.format` | String | `"<dark_gray>[<aqua>{server_display}</aqua>] {rendered}"` | 接收端展示远端聊天时的外层模板；可用 `{rendered}`（原服完整渲染组件）、`{server}`、`{server_display}`、`{player}`、`{message}` |
| `cross-server-chat.log-to-console` | Boolean | `true` | 接收到的跨服公屏消息是否同时输出至本服控制台 |
| `clear-chat.lines` | Int | `100` | `/clearchat` 发送的空白行数（源码钳制在 `1 ~ 300` 之间） |

### 4.7 自包含消息 (`messages.*`)

包括：`cooldown`（`{0}` 剩余秒数）、`blocked`、`mention-actionbar`（`{0}` 提及者）、`mention-cross-server-actionbar`（`{0}` 提及者、`{1}` 来源子服显示名）、`chat-cleared`（`{0}` 执行者）、`chat-cleared-global`（`{0}` 执行者、`{1}` 来源子服显示名）、`cross-server-disabled`。

---

## 5. 数据存储与跨服机制

### 数据存储

- **无数据库表**：本模块不创建 SQL 表，不使用 `player_kv`。玩家发言冷却记录仅保存在内存 `ConcurrentHashMap` 中，退服或停用模块时自动释放。

### 跨服同步机制

- **跨服频道**：`mod:chat`
- **跨服动作清单**：
  1. `chat`：跨服公屏同步。源服务器在渲染完成后，将 `senderUuid`、`senderName`、`serverDisplay`、`plainMessage`、`renderedJson`（GSON 序列化的完整组件）与 `messageJson` 广播至所有子服。接收端按 `cross-server-chat.format` 包装输出，并自动检测本服在线玩家是否被 `@提及`，若命中则在目标实体线程播放音效与 ActionBar。
  2. `mention`：定向跨服 `@` 提醒。仅当 `cross-server-chat.enabled: false` 且 `mention.cross-server: true` 时触发，将提醒定向发往目标玩家所在子服。
  3. `clear_chat`：由 `/clearchat -g` 触发，通知全网其他子服同步清空在线玩家聊天屏并显示全局清屏提示。

> [!NOTE]
> **防重复子服前缀提醒**：默认的 `format.default` 已包含 `[<aqua>{server_display}</aqua>]`，而默认的 `cross-server-chat.format` 也包含 `[<aqua>{server_display}</aqua>] {rendered}`。在多服同步公屏时，若不希望远端看到两遍子服标签，建议将 `cross-server-chat.format` 直接设为 `"{rendered}"`（或去掉本地 `format.default` 中的子服前缀）。

---

## 6. PlaceholderAPI 变量

本模块无额外注册的 PlaceholderAPI 变量，可直接使用核心变量（如 `%yess_server_id%`、`%yess_online_network%`、`%yess_online_local%`、`%yess_playtime_formatted%`）以及其他已启用模块的变量（如 `%yess_nick%`、`%yess_afk_tag%`、`%yess_team_name%`）。

同时，`format.default` 与 `format.groups.*.format` 模板原生支持任意 PlaceholderAPI 变量（如 LuckPerms 的 `%luckperms_prefix%`）；即使服务器未安装 PlaceholderAPI，模板中的 `%yess_*%` 变量也会自动由 YEss 内部引擎解析。

---

## 7. 实用场景示例与常见问题排查

### 场景一：多服公屏统一风格（避免双子服前缀）+ 联动 `nick` 与 `afk`

```yaml
server-display-names:
  lobby: "<yellow>大厅</yellow>"
  survival-1: "<green>生存一区</green>"
  resource: "<aqua>资源服</aqua>"

format:
  enabled: true
  default: "<dark_gray>[{server_display}<dark_gray>] <gray>%yess_afk_tag%</gray>%luckperms_prefix%<white>{displayname}</white><dark_gray>: <gray>{message}"

cross-server-chat:
  enabled: true
  # 因为 format.default 已经带有 {server_display}，远端直接原样输出 {rendered} 即可
  format: "{rendered}"
  log-to-console: true
```

### 场景二：严控广告网址与私服宣传（正则拦截）

```yaml
filter:
  enabled: true
  mode: "BLOCK"
  case-insensitive: true
  words:
    - "regex:(https?://|www\\.)\\S+"
    - "regex:\\b\\d{1,3}(\\.\\d{1,3}){3}(:\\d{1,5})?\\b"
    - "regex:(?i)qq\\s*群?[:：]?\\s*\\d{6,11}"
```

### 常见问题排查

1. **为什么管理员（OP）的聊天格式没有套用 `format.groups.admin`？**
   - 源码在匹配 `format.groups` 时：先查 Vault 主权限组名是否等于组键名（如 `admin`）；若未安装 Vault 或组名不同，再检查显式权限节点时**刻意屏蔽了 OP 自动通配**（防止 OP 同时满足 `admin` 与 `vip` 导致错乱）。请在 LuckPerms 中为管理员组显式授予 `yess.chat.group.admin`，或让 Vault 主组名与配置键一致。
2. **玩家输入 `<red>你好` 原样输出没有变色**
   - 仅拥有 `yess.chat.color` 时只解析 `&` / `&#RRGGBB`，不解析 MiniMessage 标签；如需支持 `<red>`、`<gradient:...>` 等安全样式标签，需额外授予 `yess.chat.minimessage`。
3. **跨服聊天中其他子服看不到消息**
   - 检查三项：① 核心 `config.yml` 的 `cross-server.enabled: true` 且 `transport` 不为 `none`；② 所有子服均已启用 `chat` 模块；③ 所有子服 `modules/chat.yml` 的 `cross-server-chat.enabled` 均为 `true`。
