# `nick` — 跨服玩家昵称与反查真名

> 返回：[模块总览](./README.md) | [架构与核心命令](../architecture.md) | [存储与跨服机制](../storage-and-cross-server.md) | [YEss 首页](../../README.md)

---

## 1. 模块概览

| 属性 | 说明 |
| :--- | :--- |
| **模块 ID** | `nick` |
| **显示名称** | 跨服昵称 |
| **所属模块组** | `AdminModuleGroup`（管理与扩展组） |
| **默认状态** | **默认关闭（`modules.nick: false`）** |
| **独立配置文件** | `plugins/YEss/modules/nick.yml` |
| **数据持久化** | 复用核心表 `{prefix}player_kv`（`namespace="nick"`, `k="nickname"`） |
| **跨服支持** | 全网昵称缓存同步、跨服改名/重置实时生效、全网 `/realname` 模糊反查 |

### 核心功能特性

- **严格合规校验**：内置独立校验器 `NickValidator`，完整检查原始字符串长度（防超长数据包攻击）、剥离格式后的可视字符上下限、允许字符正则白名单、大小写不敏感敏感词黑名单、防冒充其他在线/历史玩家真实用户名、以及防重名昵称。
- **权限分级富文本与防注入**：普通玩家仅可设置纯文本昵称；`yess.nick.color` 开放 `&` / `&#RRGGBB`；`yess.nick.minimessage` 仅开放安全视觉样式标签（`color`、`decorations`、`gradient`、`rainbow`、`transition`、`reset`），彻底阻断 `<click>`、`<hover>`、`<selector>`、`<nbt>` 等危险标签。
- **实时多端同步显示**：玩家登录、修改昵称或收到跨服同步包时，在实体线程安全应用 `Player#displayName` 与可选 `Player#playerListName`；模块停用时自动还原所有在线玩家原始名称，零状态残留。
- **全网模糊反查真名**：`/realname <关键词>`（支持空格）按昵称纯文本与真实用户名不区分大小写模糊检索本服及全网在线玩家，并标明对方当前所在子服。
- **支持离线管理**：管理员可通过 `/nick <昵称|off> <玩家>` 修改或清除跨服在线或历史离线玩家的昵称。

### 与其他插件共存建议

- **与 TAB / NametagEdit 共存**：如果服务器使用 **TAB** 管理 Tab 列表名称，建议在 `modules/nick.yml` 中将 `display.apply-tab-list-name` 设为 `false`，并在 TAB 配置中使用 `%yess_nick%` 统一渲染，避免两个插件互相覆盖 `playerListName`。
- **与 EssentialsX / CMI / UltraNick 共存**：若已有其他插件提供 `/nick` 与 `/realname` 命令，请保持 `modules.nick: false` 或关闭另一侧的对应命令。
- **与 YEss `chat` 模块联动**：启用 `nick` 且 `display.apply-display-name: true` 后，`chat` 模块模板中的 `{displayname}` 会自动呈现玩家的彩色昵称。

---

## 2. 快速启用

### 方式一：通过核心配置文件开启

编辑 `plugins/YEss/config.yml`：

```yaml
modules:
  nick: true
```

### 方式二：运行时热启用（推荐）

```text
/yess module enable nick
```

首次启用后会异步预加载全部已持久化昵称至缓存、自动应用给当前在线玩家，并释放配置文件：`plugins/YEss/modules/nick.yml`。修改校验规则或昵称前缀后可执行热重载（会自动为当前在线玩家即时刷新显示名）：

```text
/yess reload nick
# 或
/yess module reload nick
```

---

## 3. 命令与权限清单

### 命令列表

| 命令与用法 | 别名 | 功能说明 | 权限节点 | 默认权限 | 支持对象 / 跨服 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `/nick <nickname\|off>` | `/nickname` | 设置自己的昵称；输入 `off`、`reset` 或 `clear` 恢复原始用户名 | `yess.nick.use` | `op`（未声明默认公开，需在权限插件授予普通玩家/VIP） | 仅玩家；持久化并跨服同步 |
| `/nick <nickname\|off> <player>` | `/nickname` | 为指定玩家设置或清除昵称（支持本服、跨服在线及离线档案） | `yess.nick.use` + `yess.nick.others` | `op` | 玩家 / 控制台；支持跨服与离线 |
| `/realname <query>` | `/rn` | 按昵称或真实用户名模糊反查本服及全网在线玩家的真实用户名与所在子服 | `yess.nick.realname` | `op`（未声明默认公开，按需授予玩家或管理员） | 玩家 / 控制台；查询范围覆盖全网在线 |

### 附加权限节点

| 权限节点 | 默认权限 | 说明 |
| :--- | :--- | :--- |
| `yess.nick.others` | `op` | 允许使用 `/nick <nickname\|off> <player>` 修改或清除他人昵称 |
| `yess.nick.color` | `op` | 允许在昵称中使用传统 `&` 与 `&#RRGGBB` 颜色码（若包含颜色码但无此权限将被拒绝） |
| `yess.nick.minimessage` | `op` | 允许在昵称中使用 MiniMessage 安全视觉样式标签（颜色、渐变、彩虹、过渡、装饰、重置） |
| `yess.admin` | `op` | YEss 核心管理员权限，自动拥有上述全部权限 |

> [!TIP]
> `/nick` 与 `/realname` 的权限节点默认仅 OP 拥有。如需向 VIP 开放改名（含彩色）并向全体玩家开放反查真名，可在 LuckPerms 执行：
> ```text
> /lp group default permission set yess.nick.realname true
> /lp group vip permission set yess.nick.use true
> /lp group vip permission set yess.nick.color true
> ```

---

## 4. 配置文件详解 (`modules/nick.yml`)

### 核心配置项说明

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `validation.min-length` | Int | `2` | 剥离颜色码与标签后的纯文本最小长度（下限 `1`） |
| `validation.max-length` | Int | `16` | 剥离颜色码与标签后的纯文本最大长度 |
| `validation.max-raw-length` | Int | `64` | 原始输入字符串（含颜色码与标签）的最大长度，防止超长渐变标签造成数据包膨胀 |
| `validation.allowed-pattern` | String | `"^[\\p{L}\\p{N}_\\-]+$"` | 纯文本正则白名单（默认允许中文/各国字母、数字、下划线与连字符）；留空或非法正则时不启用字符正则校验 |
| `validation.blacklist` | List\<String\> | `["admin","owner","op","staff","console","server","gm","管理","服主"]` | 敏感词黑名单（不区分大小写，子串命中即拦截） |
| `validation.prevent-impersonation` | Boolean | `true` | 是否禁止昵称纯文本冒充其他在线或历史档案玩家的真实用户名（玩家使用自己的真名加样式不受限制） |
| `validation.prevent-duplicate` | Boolean | `true` | 是否禁止与其他玩家当前已设置的昵称纯文本重名（忽略大小写） |
| `display.prefix` | String | `""` | 昵称展示前缀（例如 `"<gray>~</gray>"`；作用于 `displayName`、`playerListName` 与 `%yess_nick%`，不影响 `%yess_nick_plain%`） |
| `display.apply-display-name` | Boolean | `true` | 登录、改名与跨服同步时是否自动设置 `Player#displayName` |
| `display.apply-tab-list-name` | Boolean | `true` | 登录、改名与跨服同步时是否同步设置 `Player#playerListName` |

### 自包含消息 (`messages.*`)

包含 21 条完整中文提示：`usage-nick`、`usage-realname`、`set-self`、`set-other`、`set-by-other`、`clear-self`、`clear-other`、`clear-by-other`、8 种校验错误提示（`error-empty` / `error-raw-too-long` / `error-no-color-permission` / `error-no-minimessage-permission` / `error-too-short` / `error-too-long` / `error-invalid-chars` / `error-blacklisted`）、`impersonation`、`duplicate-nick` 以及 `/realname` 结果模板（`realname-not-found`、`realname-header`、`realname-entry`）。

### 典型配置片段

```yaml
validation:
  min-length: 2
  max-length: 12
  max-raw-length: 96
  allowed-pattern: "^[\\p{L}\\p{N}_\\-]+$"
  blacklist:
    - "admin"
    - "owner"
    - "op"
    - "staff"
    - "管理"
    - "服主"
  prevent-impersonation: true
  prevent-duplicate: true

display:
  prefix: "<gray>~</gray>"
  apply-display-name: true
  # 由 TAB 插件通过 %yess_nick% 接管 Tab 列表时请设为 false
  apply-tab-list-name: false
```

---

## 5. 数据存储与跨服机制

### 数据存储

- **无独立业务表**，复用核心表 `{prefix}player_kv`：
  - `namespace = "nick"`
  - `k = "nickname"`
  - `v` = 玩家通过校验后的原始昵称字符串（保留 `&` 或 MiniMessage 样式）
- **缓存与一致性**：
  - 模块启用时异步调用 `findAllByKvKeyAsync("nick", "nickname")` 预热全服昵称缓存，确保重名校验与 `/realname` 在内存 O(N) 毫秒级完成。
  - 玩家进服时立即先应用内存缓存，同时异步回查数据库权威记录，确保跨服切服或重启后的最终一致性。

### 跨服同步机制

- **跨服频道**：`mod:nick`
- **跨服动作清单**：
  1. `sync`：载荷含 `uuid`、`rawNick`、`plainNick`；所有子服收到后更新本地缓存，若该玩家正在本服在线则立即在实体线程应用新显示名。
  2. `clear`：载荷含 `uuid`；所有子服收到后移除缓存，若该玩家在本服在线则立即重置 `displayName` 与 `playerListName`。

---

## 6. PlaceholderAPI 变量

| 变量名 | 含义 | 示例返回值 |
| :--- | :--- | :--- |
| `%yess_nick%` | 玩家带样式与可选 `display.prefix` 的传统 `§` 格式化昵称（支持 RGB）；**未设置昵称时自动回退真实用户名** | `§7~§6星辰`（或无昵称时返回 `Steve`） |
| `%yess_nick_plain%` | 去除所有格式与前缀的纯文本昵称；**未设置昵称时自动回退真实用户名** | `星辰`（或无昵称时返回 `Steve`） |

---

## 7. 实用场景示例与常见问题排查

### 场景一：VIP 渐变昵称 + 防止识别困难

1. 将 `display.prefix` 设为 `"<gray>~</gray>"`，让所有玩家一眼分辨哪些名字是自定义昵称。
2. 保持 `validation.prevent-impersonation: true` 与 `prevent-duplicate: true`，并授予赞助者组 `yess.nick.use` 与 `yess.nick.minimessage`（并适当把 `max-raw-length` 调至 `96` 以容纳 `<gradient:#ff8800:#ffff00>...</gradient>` 语法）。
3. 普通玩家可使用 `/rn <昵称片段>` 随时反查对方的真实用户名。

### 场景二：配合 TAB 与第三方聊天插件使用

- 将 `display.apply-tab-list-name: false`，防止与 TAB 冲突。
- 在 TAB 的 `customtabname` 与 CarbonChat/TrChat 的聊天模板中统一使用 `%yess_nick%`，在日志审计或处罚系统中继续使用玩家真实用户名，实现全服昵称一处设置、全网生效。

### 常见问题排查

1. **输入渐变昵称 `<gradient:#38BDF8:#818CF8>星辰</gradient>` 提示「原始长度过长」**
   - 默认 `validation.max-raw-length` 为 `64`，长渐变标签较占字符；适当调大至 `96` 或 `128` 并执行 `/yess reload nick` 即可。
2. **为什么玩家改名后 Tab 列表一闪又变回原名？**
   - 服务器安装了 TAB 等会周期刷新 `playerListName` 的插件。请关闭 `display.apply-tab-list-name: false`，改在 TAB 插件中配置 `%yess_nick%`。
3. **玩家设置昵称时被提示包含不允许的字符**
   - 检查 `validation.allowed-pattern` 正则（默认不允许空格和特殊符号如 `★`、`[`）；如需允许空格或特定符号，请按需放宽正则并重载模块。
