# `tpa` — 跨服玩家互传请求模块

> 返回总览：[README.md](../../README.md) | 模块索引：[modules/README.md](README.md) | 存储与跨服：[storage-and-cross-server.md](../storage-and-cross-server.md)

---

## 1. 模块概览

- **模块 ID**：`tpa`（所属功能组：`TeleportModuleGroup`）
- **默认状态**：**默认关闭（`enabled: false`）**
- **配置文件**：`plugins/YEss/modules/tpa.yml`
- **核心能力**：
  - **全网跨服玩家互传请求**：支持 `/tpa`（我传到你）与 `/tpahere`（你传到我）两种方向，通过 `NetworkPlayerTracker` 实现全网在线玩家自动 Tab 补全与智能跨服路由。
  - **富文本交互按钮与请求提示音**：接收方收到本地或跨服请求后，聊天栏直接呈现携带 MiniMessage `<click:run_command:'/tpaccept ...'>` 与 `<click:run_command:'/tpdeny ...'>` 的 `[接受]` / `[拒绝]` 按钮，并在实体线程播放提示音（默认沿用核心 `config.yml` 的 `teleport.sounds.tpa-request`，支持在 `modules/tpa.yml` 单独覆盖）。
  - **完整防骚扰、状态机与 PAPI**：内置请求超时自动过期提醒（后台每 2 秒巡检）、防重复发请求、发请求冷却、持久化且跨服实时同步的 `/tptoggle` 免打扰开关，以及同步反映屏蔽状态的 `%yess_tptoggle%` 占位符。
  - **统一读条视觉与音效**：接受请求后的传送读条每秒展示模式（`ACTION_BAR` / `TITLE` / `SUBTITLE` / `CHAT` / `NONE`）与预热/取消/完成音效统一由核心 `config.yml` 的 `teleport:` 节点控制。
- **共存建议**：
  - 若服务器已使用 `HuskHomes` 的 `/tpa` / `/tpahere` 功能，保持本模块 `false` 即可完全零冲突。

---

## 2. 快速启用

### 方式一：在线热启用（推荐）

```text
/yess module enable tpa
```

启用后自动释放 `plugins/YEss/modules/tpa.yml`、注册 5 个命令、6 个跨服动作监听与 `%yess_tptoggle%` 占位符，并加载在线玩家的 `tptoggle` 持久化状态。

### 方式二：修改 `config.yml`

```yaml
modules:
  tpa: true
```

保存后执行 `/yess reload`；修改超时/冷却/预热配置后执行 `/yess reload tpa` 即刻生效。

---

## 3. 命令与权限清单

### 命令表

| 命令 / 用法 | 别名 | 功能说明 | 权限节点 | 默认权限 | 支持对象 / 跨服说明 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `/tpa <player>` | `/tpask` | 请求将自己传送到目标玩家身边 | `yess.tpa.use` | `true` | 仅玩家；支持全网跨服玩家补全与跨服发起 |
| `/tpahere <player>` | — | 邀请目标玩家传送到自己身边 | `yess.tpa.here` | `true` | 仅玩家；支持全网跨服玩家补全与跨服邀请 |
| `/tpaccept [player]` | `/tpyes` | 接受收到的传送请求（不填玩家名时自动接受最新一条待处理请求） | `yess.tpa.accept` | `true` | 仅玩家；Tab 补全待处理发起者；支持跨服落地 |
| `/tpdeny [player]` | `/tpno` | 拒绝收到的传送请求（不填玩家名时拒绝最新一条） | `yess.tpa.deny` | `true` | 仅玩家；跨服实时通知发起者 |
| `/tptoggle` | — | 切换是否拒收其他玩家的 TPA / TPAHERE 请求（持久化跨服同步） | `yess.tpa.toggle` | `true` | 仅玩家；跨服实时生效 |

### 附加权限节点

| 权限节点 | 默认权限 | 功能说明 |
| :--- | :--- | :--- |
| `yess.tpa.bypass-toggle` | `op`（`yess.admin` 放行） | 忽略目标玩家的 `/tptoggle` 免打扰设置，强制发送传送请求 |
| `yess.tpa.bypass-warmup` | `op`（`yess.admin` 放行） | 跳过 TPA 被接受后执行传送时的读条预热（同时兼容 `yess.teleport.bypass.warmup`） |
| `yess.tpa.bypass-cooldown` | `op`（`yess.admin` 放行） | 忽略发送 TPA 请求的冷却限制（同时兼容 `yess.teleport.bypass.cooldown`） |

---

## 4. 配置文件详解（`modules/tpa.yml`）

### 配置项说明表

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `request-timeout-seconds` | Integer | `60` | 传送请求的有效等待时长（秒，最低 `5`），超时自动失效 |
| `request-cooldown-seconds` | Integer | `5` | 发起 `/tpa` 或 `/tpahere` 后的请求冷却时间（秒，`0` 表示无冷却） |
| `notify-on-expire` | Boolean | `true` | 请求超时失效时，是否向发起方与接收方发送过期提示消息 |
| `teleport.warmup-seconds` | Integer | `3` | 对方接受请求后，传送方执行传送前的读条预热秒数（`0` 为立即传送） |
| `teleport.cancel-on-move` | Boolean | `true` | 读条期间移动超过 `0.25` 格是否取消传送 |
| `teleport.cancel-on-damage` | Boolean | `true` | 读条期间受伤是否取消传送 |
| `teleport.safe-location` | Boolean | `true` | 落地前是否启用同区块安全落点检查 |
| `sound.override` | Boolean | `false` | `false` 时直接沿用核心 `config.yml` 的 `teleport.sounds.enabled` 与 `teleport.sounds.tpa-request`；设为 `true` 后启用下方模块独立音效覆盖 |
| `sound.enabled` | Boolean | `true` | 仅在 `sound.override: true` 时生效：是否开启收到请求提示音 |
| `sound.sound` | String | `"entity.experience_orb.pickup"` | 仅在 `sound.override: true` 时生效：提示音资源键（支持点分键与旧枚举名兼容，留空静音） |
| `sound.volume` | Float | `0.8` | 仅在 `sound.override: true` 时生效：音量 |
| `sound.pitch` | Float | `1.2` | 仅在 `sound.override: true` 时生效：音调（`0.1 ~ 2.0`） |
| `papi.blocked` | String | `"true"` | 玩家开启免打扰（屏蔽/拒收传送请求）时 `%yess_tptoggle%` 的返回值 |
| `papi.allowed` | String | `"false"` | 玩家未开启免打扰（允许接收传送请求，默认状态）时 `%yess_tptoggle%` 的返回值 |
| `messages.*` | Section | 见模板 | 全部发起、跨服发起、收到请求（含 `[接受]`/`[拒绝]` 点击按钮）、同意、拒绝、过期与免打扰文案 |

> 预热倒计时每秒展示模式（`teleport.warmup-display`）与通用传送音效（`teleport.sounds.warmup-tick` / `complete` / `cancelled` / `tpa-request`）位于核心 `config.yml` 的 `teleport:` 节点，详见 [架构与开发者指南](../architecture.md)。

### 典型 YAML 配置示例

```yaml
request-timeout-seconds: 60
request-cooldown-seconds: 5
notify-on-expire: true

teleport:
  warmup-seconds: 3
  cancel-on-move: true
  cancel-on-damage: true
  safe-location: true

sound:
  override: false
  enabled: true
  sound: "entity.experience_orb.pickup"
  volume: 0.8
  pitch: 1.2

papi:
  blocked: "true"
  allowed: "false"
```

---

## 5. 数据存储与跨服机制

### 数据持久化

本模块不新建独立业务表，直接复用核心表 **`{prefix}player_kv`**：
- `namespace = "tpa"`，`k = "blocked"`，`v = "true" | "false"`：保存玩家的 `/tptoggle` 免打扰状态，登录任何子服时异步自动恢复至内存 `toggleCache`。

### 跨服消息频道（`mod:tpa`）

| 动作（`action`） | 发送方式 | 行为说明 |
| :--- | :--- | :--- |
| `request` | 定向投递至目标服 | 将完整 `TpaRequest`（含 `type`、`bypassToggle`、`expiresAt`）发往目标玩家所在服，在目标服弹出可点击 `[接受]`/`[拒绝]` 按钮 |
| `request_failed` | 定向回传至发起服 | 当目标服发现目标已下线（`offline`）、开启免打扰（`toggled`）或重复请求（`duplicate`）时，回传原因并清理发起者发出记录 |
| `accept_execute` | 定向回传至发起服 | `/tpa` 被远端目标接受时，目标服采集实时 `ServerLocation` 回传给发起服，由发起服对发起者执行读条与跨服传送 |
| `notify_accepted` | 定向回传至发起服 | `/tpahere` 被远端目标接受时，目标服直接调用 `teleportService().teleportToPlayer(...)` 跨服飞向发起者，并通知发起服弹出已接受提示 |
| `deny` | 定向回传至发起服 | 目标拒绝请求后通知远端发起者并清理发起者去重记录 |
| `toggle_sync` | 全网广播 | 玩家执行 `/tptoggle` 后广播新状态，全网各节点实时更新 `toggleCache` |

---

## 6. PlaceholderAPI 变量

启用 `tpa` 模块后自动注册以下 **1 个专属变量**（模块停用时自动注销，零残留）：

| 占位符 | 语义说明 | 默认返回值 | 可自定义配置键 |
| :--- | :--- | :--- | :--- |
| `%yess_tptoggle%` | 反映玩家是否开启传送请求免打扰（屏蔽/拒收其他玩家的 `/tpa` 与 `/tpahere` 请求），跨服通过 `toggle_sync` 实时同步 | • 开启屏蔽（拒收请求）：`true`<br>• 允许接收（默认状态 / 空玩家）：`false` | `papi.blocked` / `papi.allowed`（位于 `modules/tpa.yml`，支持热重载） |

可搭配核心变量 `%yess_player_server%`、`%yess_online_network%` 以及菜单插件条件判断使用（例如判断 `%yess_tptoggle% == "true"` 显示「已禁用传送请求」，否则显示「已启用传送请求」）。

---

## 7. 实用场景示例与常见问题排查

### 实用场景示例

#### 场景 1：跨服生存服联机互传
- 玩家 Alice 在 `survival-1`，玩家 Bob 在 `survival-2`。
- Alice 输入 `/tpa Bob`（输入 `/tpa B` 按 Tab 即可跨服补全 `Bob`）。
- Bob 在 `survival-2` 收到提示：`玩家 Alice (survival-1) 请求传送到你身边（60秒）：[接受] [拒绝]`。
- Bob 直接点击聊天栏中的 `[接受]`（触发 `/tpaccept Alice`）。
- `survival-2` 实时采集 Bob 坐标回传给 `survival-1`，Alice 读条 3 秒后自动切服至 `survival-2` 并安全落地在 Bob 身边。

#### 场景 2：主播或建筑期防打扰
- 玩家输入 `/tptoggle` 开启免打扰，即使切换到其他子服或重登仍保持免打扰状态；管理员（拥有 `yess.tpa.bypass-toggle` 或 `yess.admin`）仍可在必要时向其发起请求。

### 常见问题排查

| 问题 | 排查方向与解决 |
| :--- | :--- |
| `/tpa` 无法 Tab 补全远端服玩家或提示玩家不在线 | 确认两端 `cross-server.enabled: true` 且总线运行正常，执行 `/yess status` 检查全网在线人数是否已同步（心跳默认每 10 秒同步）。 |
| 点击聊天栏 `[接受]` 按钮没反应 | 检查是否超过 `request-timeout-seconds`（默认 60 秒）或发起者中途离线；也可手动输入 `/tpaccept <发起者名>` 确认是否有权限 `yess.tpa.accept`。 |
| 接受跨服 `/tpa` 后发起者没有传送过来 | 检查两服是否连接同一共享 MySQL（跨服落地依赖 `pending_teleports` 表）以及 Velocity 代理 `server-id` 是否与配置一致。 |
