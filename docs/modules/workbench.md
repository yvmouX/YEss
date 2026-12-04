# `workbench` — 便携工作站与容器模块

> 返回总览：[README.md](../../README.md) | 模块索引：[modules/README.md](README.md) | 存储与跨服：[storage-and-cross-server.md](../storage-and-cross-server.md)

---

## 1. 模块概览

- **模块 ID**：`workbench`（所属功能组：`UtilityModuleGroup`）
- **默认状态**：**默认关闭（`enabled: false`）**
- **配置文件**：`plugins/YEss/modules/workbench.yml`
- **核心能力**：
  - 集成 **10 项可独立开关的便携工作站与容器能力**（均由 `features.*` 控制，关闭即完全不注册对应命令与监听器，支持 `/yess reload workbench` 热增删）：
    - **7 种便携功能台**：工作台 `/craft`、铁砧 `/anvil`、锻造台 `/smithing`、砂轮 `/grindstone`、织布机 `/loom`、切石机 `/stonecutter`、制图台 `/cartography`（优先使用 Paper 1.21+ 现代 `MenuType` API 并关闭距离可达校验 `checkReachable(false)`，兼容回退传统接口）。
    - **便携末影箱 `/ec [player]`**：支持打开自己末影箱，或管理员按 `VIEW_TARGET`（查看/编辑或只读查看他人末影箱）与 `OPEN_FOR_TARGET`（为他人弹出末影箱界面）模式操作他人末影箱。
    - **便携垃圾桶 `/trash`**：独立会话容器 `TrashHolder`，关闭界面即自动清空并永久销毁放入物品。
    - **手持潜影盒右键直开（防刷物品锁槽写回）**：打开时写入临时 PDC 会话令牌 `yess:shulker_session` 并锁定原快捷栏槽位，会话期间全面拦截移动/数字热键交换/F 键副手交换/拖放/丢弃/切换手持槽位与潜影盒嵌套；关闭、掉线、死亡或模块停用时严格原子校验令牌写回并清除临时令牌。
- **共存建议**：
  - 若服务器已安装 `OpenInv` 且希望继续用 `OpenInv` 处理他人末影箱检查，可将 `features.enderchest: false`（或改为 `others-mode: OPEN_FOR_TARGET`），保留其他工作站、垃圾桶与潜影盒直开功能。
  - 若已有专业背包插件接管潜影盒直开，只需将 `features.shulker-open: false` 并执行 `/yess reload workbench` 即可完全卸载潜影盒事件监听。

---

## 2. 快速启用

### 方式一：在线热启用（推荐）

```text
/yess module enable workbench
```

启用后自动释放 `plugins/YEss/modules/workbench.yml` 并注册所有 `features.*` 为 `true` 的子命令与监听器。

### 方式二：修改 `config.yml`

```yaml
modules:
  workbench: true
```

保存后执行 `/yess reload`；增删子开关或调整垃圾桶/潜影盒参数后执行 `/yess reload workbench` 立即热生效（热重载前会自动安全写回并关闭所有打开中的便携潜影盒会话）。

---

## 3. 命令与权限清单

> [!NOTE]
> 本模块命令节点未在代码中预设 `default: true`，在未配置权限插件时默认仅 OP（及拥有 `yess.admin` 的管理员）可用。请按需通过 LuckPerms 等权限插件将普通玩家所需的权限节点授予对应玩家组。

| 命令 / 交互方式 | 别名 | 所属子开关 | 功能说明 | 权限节点 | 默认权限 | 支持对象 / 跨服说明 |
| :--- | :--- | :--- | :--- | :--- | :--- | :--- |
| `/craft` | `/wb`, `/workbench` | `features.craft` | 打开便携工作台界面 | `yess.command.craft` | `op`（需授权） | 仅玩家；纯本服容器 |
| `/craft <player>` | `/wb`, `/workbench` | `features.craft` | 为指定本服在线玩家弹出便携工作台 | `yess.command.craft.others` | `op` | 玩家/控制台；本服在线目标 |
| `/ec` | `/enderchest`, `/echest` | `features.enderchest` | 打开自己的便携末影箱 | `yess.command.ec` | `op`（需授权） | 仅玩家；纯本服容器 |
| `/ec <player>` | `/enderchest`, `/echest` | `features.enderchest` | 查看/编辑他人末影箱或为他人打开其末影箱（由 `enderchest.others-mode` 决定） | `yess.command.ec.others` | `op` | 玩家/控制台（控制台自动转为 `OPEN_FOR_TARGET`）；本服在线目标 |
| `/anvil` | — | `features.anvil` | 打开便携铁砧 | `yess.workbench.anvil` | `op`（需授权） | 仅玩家；纯本服容器 |
| `/smithing` | `/smithingtable` | `features.smithing` | 打开便携锻造台 | `yess.workbench.smithing` | `op`（需授权） | 仅玩家；纯本服容器 |
| `/grindstone` | — | `features.grindstone` | 打开便携砂轮 | `yess.workbench.grindstone` | `op`（需授权） | 仅玩家；纯本服容器 |
| `/loom` | — | `features.loom` | 打开便携织布机 | `yess.workbench.loom` | `op`（需授权） | 仅玩家；纯本服容器 |
| `/stonecutter` | — | `features.stonecutter` | 打开便携切石机 | `yess.workbench.stonecutter` | `op`（需授权） | 仅玩家；纯本服容器 |
| `/cartography` | `/cartographytable` | `features.cartography` | 打开便携制图台 | `yess.workbench.cartography` | `op`（需授权） | 仅玩家；纯本服容器 |
| `/trash` | `/trashbin`, `/disposal` | `features.trash` | 打开便携垃圾桶（关闭后清空销毁物品） | `yess.workbench.trash` | `op`（需授权） | 仅玩家；纯本服容器 |
| 主手持潜影盒右键 | — | `features.shulker-open` | 原地打开手持潜影盒（自动锁槽防刷并原子写回） | `yess.workbench.shulker` | `op`（需授权） | 仅玩家；纯本服交互 |

---

## 4. 配置文件详解（`modules/workbench.yml`）

### 子功能独立开关（`features.*`）

| 子开关 | 默认值 | 说明 |
| :--- | :--- | :--- |
| `features.craft` | `true` | 控制 `/craft`（`wb`, `workbench`） |
| `features.enderchest` | `true` | 控制 `/ec`（`enderchest`, `echest`）及只读监听 |
| `features.anvil` | `true` | 控制 `/anvil` |
| `features.smithing` | `true` | 控制 `/smithing`（`smithingtable`） |
| `features.grindstone` | `true` | 控制 `/grindstone` |
| `features.loom` | `true` | 控制 `/loom` |
| `features.stonecutter` | `true` | 控制 `/stonecutter` |
| `features.cartography` | `true` | 控制 `/cartography`（`cartographytable`） |
| `features.trash` | `true` | 控制 `/trash`（`trashbin`, `disposal`）及关闭清空监听 |
| `features.shulker-open` | `true` | 控制手持潜影盒右键直开与防刷会话监听器 |

### 详细参数表

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `enderchest.others-mode` | String | `VIEW_TARGET` | `/ec <他人>` 行为：`VIEW_TARGET`（管理员查看/编辑目标末影箱）或 `OPEN_FOR_TARGET`（替目标弹出其自己的末影箱） |
| `enderchest.allow-edit-others` | Boolean | `true` | 在 `VIEW_TARGET` 模式下是否允许修改他人末影箱；设为 `false` 时自动以只读模式打开并拦截点击与拖拽 |
| `trash.rows` | Integer | `4` | 垃圾桶容器行数（`1~6` 行，每行 9 格） |
| `trash.title` | String | `"<dark_red><bold>垃圾桶</bold></dark_red> <dark_gray>(关闭后清空销毁)"` | 垃圾桶窗口标题（支持 MiniMessage） |
| `shulker.require-sneak` | Boolean | `false` | 对空气右键直开潜影盒时是否必须按住潜行（Shift） |
| `shulker.allow-air-click` | Boolean | `true` | 是否允许主手持潜影盒对着空气右键打开 |
| `shulker.allow-block-click-while-sneaking` | Boolean | `true` | 是否允许潜行状态下对着方块右键直接打开（未潜行对方块右键始终保持原版放置方块行为） |
| `shulker.prevent-nested-shulker` | Boolean | `true` | 是否禁止将其他潜影盒放入打开中的便携潜影盒（点击/Shift/热键/拖拽及写回兜底多层拦截） |
| `shulker.default-title` | String | `"<dark_purple>便携潜影盒"` | 潜影盒无铁砧自定义名称时的默认界面标题 |
| `shulker.open-sound` | String | `"block.shulker_box.open"` | 打开潜影盒时播放的原版音效（使用 Minecraft 资源键格式，同时兼容旧枚举名；留空禁用） |
| `shulker.close-sound` | String | `"block.shulker_box.close"` | 写回关闭潜影盒时播放的原版音效（使用 Minecraft 资源键格式，同时兼容旧枚举名；留空禁用） |
| `messages.*` | Section | 见模板 | 打开提示、只读拦截提示、垃圾桶清空提示及潜影盒防刷锁槽警告文案 |

### 典型 YAML 配置示例（避让 `OpenInv` 且仅开放 VIP 便携工作站）

```yaml
features:
  craft: true
  enderchest: false    # 交由 OpenInv 或其他插件管理
  anvil: true
  smithing: true
  grindstone: true
  loom: true
  stonecutter: true
  cartography: true
  trash: true
  shulker-open: true

trash:
  rows: 4
  title: "<dark_red><bold>垃圾桶</bold></dark_red> <dark_gray>(关闭后清空销毁)"

shulker:
  require-sneak: true
  allow-air-click: true
  allow-block-click-while-sneaking: true
  prevent-nested-shulker: true
  default-title: "<dark_purple>便携潜影盒"
  open-sound: "block.shulker_box.open"
  close-sound: "block.shulker_box.close"
```

---

## 5. 数据存储与跨服机制

- **数据库表**：**无**。所有工作站、末影箱、垃圾桶均为本服原生/内存会话容器；便携潜影盒数据直接持久化在玩家物品自身的原版 `BlockStateMeta` 中（会话期间写入临时 PDC `yess:shulker_session`，关闭写回后自动清除）。
- **跨服消息**：**无**。如需多服共享末影箱与背包内容，请配合专用的跨服背包同步插件（如 HuskSync / MySQLPlayerDataBridge）。

---

## 6. PlaceholderAPI 变量

本模块**不注册额外专属 PlaceholderAPI 变量**。

---

## 7. 实用场景示例与常见问题排查

### 实用场景示例

#### 场景 1：按等级梯度解锁便携工作站特权
```text
# 普通玩家：开放便携垃圾桶与工作台
/lp group default permission set yess.workbench.trash true
/lp group default permission set yess.command.craft true

# VIP 玩家：额外解锁便携末影箱、铁砧、切石机与潜影盒右键直开
/lp group vip permission set yess.command.ec true
/lp group vip permission set yess.workbench.anvil true
/lp group vip permission set yess.workbench.stonecutter true
/lp group vip permission set yess.workbench.shulker true
```

#### 场景 2：巡查员只读审查玩家末影箱
- 在 `modules/workbench.yml` 中保持 `enderchest.others-mode: VIEW_TARGET`，并将 `enderchest.allow-edit-others: false`。
- 为巡查员授予 `yess.command.ec.others`，执行 `/ec <玩家名>` 可安全查看其末影箱内容但无法拿走或修改任何物品。

### 常见问题排查

| 问题 | 排查方向与解决 |
| :--- | :--- |
| 玩家手持潜影盒右键没有打开界面 | 1. 检查玩家是否拥有 `yess.workbench.shulker` 权限；<br>2. 检查是否对准方块且未潜行（未潜行对方块右键默认保持原版放置）；<br>3. 检查 `shulker.require-sneak` 是否开启或潜影盒堆叠数量是否大于 1（堆叠潜影盒会被安全拒绝打开）。 |
| 普通玩家输入 `/craft` 或 `/trash` 提示无权限 | 本模块权限节点默认仅 OP 拥有，请在 LuckPerms 中显式为玩家组添加对应权限节点（如 `yess.command.craft`、`yess.workbench.trash`）。 |
| 使用其他插件或命令强行清除了手持潜影盒，关界面提示「已安全中止写回以防刷物品」 | 这是防刷令牌校验正常工作：打开潜影盒期间目标快捷栏槽位被异常替换或清空，系统主动丢弃本次界面写回以杜绝刷物品漏洞。 |
