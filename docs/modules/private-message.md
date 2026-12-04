# `private-message` — 跨服私聊、屏蔽列表与实时监控

> 返回：[模块总览](./README.md) | [架构与核心命令](../architecture.md) | [存储与跨服机制](../storage-and-cross-server.md) | [YEss 首页](../../README.md)

---

## 1. 模块概览

| 属性 | 说明 |
| :--- | :--- |
| **模块 ID** | `private-message` |
| **显示名称** | 跨服私聊与屏蔽 |
| **所属模块组** | `SocialModuleGroup`（社交通信组） |
| **默认状态** | **默认关闭（`modules.private-message: false`）** |
| **独立配置文件** | `plugins/YEss/modules/private-message.yml` |
| **数据持久化** | 独立业务表 `{prefix}ignores` + 核心表 `{prefix}player_kv`（`namespace="private-message"`） |
| **跨服支持** | 全网跨服私聊、跨服追踪 `/r` 快捷回复、跨服屏蔽/拒收校验、跨服 SocialSpy |

### 核心功能特性

- **全网无缝私聊与自动追踪回复**：支持 `/msg` 向本服或任意其他子服的在线玩家发送私聊（支持带空格的多词消息与全网玩家 Tab 补全）；`/r` 自动按 UUID 追踪最近私聊对象，**即使对方刚切换子服仍可准确送达**。
- **持久化屏蔽系统（支持离线玩家）**：`/ignore <玩家>` 与 `/ignorelist` 基于 UUID 存入独立表 `{prefix}ignores`，支持对全网在线及历史离线玩家执行屏蔽/取消屏蔽，并即时跨服同步内存缓存。
- **一键拒收私聊（免打扰）**：`/msgtoggle` 持久化至 `player_kv` 并跨服同步，同时提供 `%yess_msg_toggle%` PAPI 变量。
- **跨服 SocialSpy 监控**：管理员使用 `/socialspy` 实时监看全网所有子服之间的私聊往来，支持可选同步输出至服务端控制台。
- **送达确认机制与安全色码**：跨服私聊采用「定向投递 + 状态回执（`OK`/`TOGGLED`/`IGNORED`/`OFFLINE`）」协议，确保只有对方真实收到时发送方才会显示已发送并更新 `/r` 目标；支持 `yess.msg.color` 控制 `&` / `&#RRGGBB` 彩色私聊。

### 与其他插件共存建议

- 若服务器已使用 **CarbonChat**、**HuskChat**、**TrChat** 或 **EssentialsX** 的私聊功能，由于 `/msg`、`/tell`、`/w`、`/r`、`/ignore`、`/socialspy` 命令名称重合，请二选一：若由外部插件接管私聊，请保持 `modules.private-message: false`。
- 本模块可与 YEss `moderation` 模块的禁言功能完美配合：`moderation.yml` 的 `mute.blocked-commands` 默认已包含 `msg`、`w`、`r`、`tell`、`whisper`、`reply`、`m`，被禁言玩家无法借私聊绕过处罚。

---

## 2. 快速启用

### 方式一：通过核心配置文件开启

编辑 `plugins/YEss/config.yml`：

```yaml
modules:
  private-message: true
```

### 方式二：运行时热启用（推荐）

```text
/yess module enable private-message
```

首次启用时会自动执行 `SchemaMigration` 创建 `{prefix}ignores` 表，并释放配置文件：`plugins/YEss/modules/private-message.yml`。修改配置后可执行：

```text
/yess reload private-message
# 或
/yess module reload private-message
```

---

## 3. 命令与权限清单

### 命令列表

| 命令与用法 | 别名 | 功能说明 | 权限节点 | 默认权限 | 支持对象 / 跨服 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `/msg <player> <message...>` | `/tell`, `/w`, `/m`, `/whisper` | 向指定在线玩家发送私聊（支持多词空格文本与全网玩家补全） | `yess.msg.use` | `true`（所有玩家） | 玩家 / 控制台；支持跨服 |
| `/r <message...>` | `/reply` | 快速回复最近一次收到或发送私聊的对象（对方切服后仍自动追踪） | `yess.msg.use` | `true`（所有玩家） | 仅玩家；支持跨服 |
| `/ignore <player>` | 无 | 屏蔽或取消屏蔽指定玩家的私聊（支持离线玩家档案 UUID 解析） | `yess.msg.ignore` | `true`（所有玩家） | 仅玩家；持久化并跨服同步 |
| `/ignorelist` | `/ignores` | 查看自己当前已屏蔽的所有玩家列表 | `yess.msg.ignore` | `true`（所有玩家） | 仅玩家；全网共享列表 |
| `/msgtoggle` | 无 | 切换是否拒收他人私聊（开启后其他无绕过权限的玩家无法私聊你） | `yess.msg.toggle` | `true`（所有玩家） | 仅玩家；持久化并跨服同步 |
| `/socialspy` | `/spy` | 开启或关闭跨服私聊实时监控 | `yess.msg.socialspy` | `op` | 仅玩家；持久化并跨服同步 |

### 附加权限节点

| 权限节点 | 默认权限 | 说明 |
| :--- | :--- | :--- |
| `yess.msg.color` | `op` | 允许在私聊消息中使用 `&` 与 `&#RRGGBB` 传统颜色码（不解析 MiniMessage 标签，防注入） |
| `yess.msg.bypass-ignore` | `op` | 无视目标玩家的 `/ignore` 屏蔽与 `/msgtoggle` 拒收状态（适合管理员通知玩家） |
| `yess.admin` | `op` | YEss 核心管理员权限，自动拥有上述全部权限 |

---

## 4. 配置文件详解 (`modules/private-message.yml`)

### 核心配置项说明

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `allow-self-message` | Boolean | `false` | 是否允许向自己发送私聊（调试时可临时设为 `true`） |
| `sound.enabled` | Boolean | `true` | 收到私聊时是否向接收者播放提示音（在实体线程安全播放） |
| `sound.name` | String | `"entity.experience_orb.pickup"` | 提示音键名（留空则不播放） |
| `sound.volume` | Float | `0.8` | 提示音量 |
| `sound.pitch` | Float | `1.4` | 提示音调 |
| `socialspy-log-console` | Boolean | `false` | 是否同时将所有私聊的 SocialSpy 记录输出到服务器控制台 |
| `papi.toggle-on` | String | `"on"` | `%yess_msg_toggle%` 在玩家**已开启拒收私聊**时返回的文本 |
| `papi.toggle-off` | String | `"off"` | `%yess_msg_toggle%` 在玩家**正常接收私聊**时返回的文本 |

### 自包含消息模板 (`messages.*`)

| 消息键 | 占位符说明 |
| :--- | :--- |
| `format-sent` / `format-sent-cross` | 本服/跨服发送方视图：`{0}`=目标名，`{1}`=消息内容，`{2}`=目标所在服务器 |
| `format-received` / `format-received-cross` | 本服/跨服接收方视图：`{0}`=发送者名，`{1}`=消息内容，`{2}`=发送者所在服务器 |
| `socialspy-format` | 监控视图：`{0}`=发送者，`{1}`=接收者，`{2}`=消息内容，`{3}`=来源服，`{4}`=目标服 |
| `cannot-message-self` / `no-reply-target` | 禁止自聊 / 无最近回复对象提示 |
| `target-toggled` / `target-ignored` | 目标已拒收 / 目标已屏蔽提示（`{0}`=目标名） |
| `cross-server-unavailable` | 跨服通信未启用提示 |
| `cannot-ignore-self` / `ignore-added` / `ignore-removed` / `ignore-list-empty` / `ignore-list-header` / `ignore-list-entry` | 屏蔽相关反馈与列表展示 |
| `toggle-on` / `toggle-off` | 拒收开关切换反馈 |
| `socialspy-on` / `socialspy-off` | SocialSpy 开关切换反馈 |

### 典型配置片段

```yaml
allow-self-message: false

sound:
  enabled: true
  name: "entity.experience_orb.pickup"
  volume: 0.8
  pitch: 1.4

socialspy-log-console: true

papi:
  toggle-on: "<red>拒收中</red>"
  toggle-off: "<green>正常接收</green>"
```

---

## 5. 数据存储与跨服机制

### 数据存储（SQLite / MySQL 双引擎自动建表）

1. **独立业务表 `{prefix}ignores`**（仅在 `private-message` 模块首次启用时通过 `SchemaMigration` 创建）：

| 字段名 | 类型 | 约束与说明 |
| :--- | :--- | :--- |
| `player_uuid` | `VARCHAR(36)` | 发起屏蔽者的 UUID（复合主键之一） |
| `target_uuid` | `VARCHAR(36)` | 被屏蔽目标的 UUID（复合主键之一，建有索引 `idx_{prefix}ignores_target`） |
| `created_at` | `BIGINT` | 屏蔽操作时间戳（毫秒） |

2. **复用核心表 `{prefix}player_kv`**（`namespace = "private-message"`）：
   - `k = "msgtoggle"`：存储 `"true"` / `"false"`，记录玩家是否拒收私聊。
   - `k = "socialspy"`：存储 `"true"` / `"false"`，记录管理员是否开启私聊监控。

### 跨服同步机制

- **跨服频道**：`mod:private-message`
- **跨服动作清单**：
  1. `pm_send`（定向发往目标所在子服）：携带发送者、目标、原始正文、`allowColor` 与 `bypassIgnore` 标记；在目标服执行最终的拒收与屏蔽判定并投递消息与提示音。
  2. `pm_result`（目标服定向回执发起服）：回传投递状态 `OK` / `TOGGLED` / `IGNORED` / `OFFLINE`；仅当 `OK` 时，发起服才渲染 `format-sent-cross` 并更新发起方的 `/r` 快捷回复目标。
  3. `pm_spy`（全网广播）：将送达成功的私聊同步推送至其他子服已开启 SocialSpy 且拥有 `yess.msg.socialspy` 的在线管理员（自动过滤私聊当事双方，避免自己监控自己）。
  4. `sync_state`（全网广播）：同步 `msgtoggle`、`socialspy`、`ignore_add`、`ignore_remove` 变更，保持全网内存缓存实时一致。

### 单服与多服部署注意事项

- **多服集群必须使用共享 MySQL**：如果跨服场景下各子服仍使用各自本地 SQLite，玩家切服后将读取不到在其他子服设置的 `/ignore` 与 `/msgtoggle` 状态。
- 跨服玩家路由依赖核心 `NetworkPlayerTracker` 心跳；若玩家刚上线不足 1 个心跳周期，在本地尚未感知时稍等数秒即可发现（默认心跳周期 10 秒，可在核心 `config.yml` 的 `cross-server.heartbeat-interval-seconds` 调整）。

---

## 6. PlaceholderAPI 变量

| 变量名 | 含义 | 默认返回值 |
| :--- | :--- | :--- |
| `%yess_msg_toggle%` | 玩家当前是否已开启「拒收私聊」（`/msgtoggle` 状态），输出文案可在 `papi.toggle-on` / `papi.toggle-off` 自定义 | `on`（已拒收）/ `off`（正常接收） |

---

## 7. 实用场景示例与常见问题排查

### 场景一：主播/KOL 防骚扰与管理直通

- 主播或大型活动主持人在游戏内输入 `/msgtoggle` 即可一键开启全网私聊免打扰，并在计分板或菜单中通过 `%yess_msg_toggle%` 展示当前状态。
- 服务器管理员组拥有 `yess.msg.bypass-ignore`，必要时仍可直接通过 `/msg <主播名> ...` 联系对方，不受拒收与屏蔽限制。

### 场景二：跨服社群合规审计（SocialSpy + 控制台留痕）

1. 将各子服 `modules/private-message.yml` 的 `socialspy-log-console` 设为 `true`，使私聊自动写入服务器日志便于事后审计。
2. 在线巡查员执行 `/socialspy`（或 `/spy`）即可跨服实时查看任意两个子服玩家之间的私聊（格式自带来源服与目标服标识），下线后状态自动持久化，下次登录无需重复开启。

### 常见问题排查

1. **给其他子服的玩家发 `/msg` 提示「跨服通信未启用」或「玩家不在线」**
   - 执行 `/yess status` 确认 `cross-server` 已处于运行状态（非 `NONE`）且「全网在线」人数正确；同时确保对方所在子服也启用了 `private-message` 模块。
2. **拉黑某玩家后，对方还是能给我发私聊**
   - 检查对方是否为 OP 或拥有 `yess.msg.bypass-ignore` / `yess.admin` 权限，该权限会绕过 `/ignore` 与 `/msgtoggle`。
3. **对方切换子服后执行 `/r` 失败**
   - `/r` 依赖 `NetworkPlayerTracker` 按 UUID 查寻对方当前所在节点；若对方正在切服瞬间（旧节点已退、新节点心跳未到），等待 1~2 秒重试即可，无需重新输入 `/msg <名字>`。
