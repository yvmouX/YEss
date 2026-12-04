# `sign-ext` — 彩色木牌与零耦合功能交互木牌

> 返回：[模块总览](./README.md) | [架构与核心命令](../architecture.md) | [存储与跨服机制](../storage-and-cross-server.md) | [YEss 首页](../../README.md)

---

## 1. 模块概览

| 属性 | 说明 |
| :--- | :--- |
| **模块 ID** | `sign-ext` |
| **显示名称** | 木牌扩展 |
| **所属模块组** | `AdminModuleGroup`（管理与扩展组） |
| **默认状态** | **默认关闭（`modules.sign-ext: false`）** |
| **独立配置文件** | `plugins/YEss/modules/sign-ext.yml` |
| **数据持久化** | 无（防抖与冷却为纯内存级，退服/停用自动清理） |
| **跨服支持** | `[Server]` 木牌复用核心代理切服桥；`[Warp]`/`[Kit]`/`[Spawn]` 随对应目标命令支持跨服 |

### 核心功能特性

- **100% 零耦合设计**：代码层面不硬依赖 YEss 任何其他模块（`warp`、`kit`、`spawn`、`workbench` 均无需开启）。`[Warp]`、`[Kit]`、`[Spawn]` 木牌通过标准玩家命令触发，因此既可搭配 YEss 自带模块，也能直接对接 **HuskHomes**、**EssentialsX**、**PlayerKits** 等任意第三方插件！
- **10 组独立子开关 (`features.*`)**：彩色木牌、MiniMessage 木牌以及 8 种功能木牌均可单独开关。
- **权限分级彩色与安全 MiniMessage**：支持 `&` / `&#RRGGBB` 传统色码，以及安全 MiniMessage 视觉样式子集（`color`、`decorations`、`gradient`、`rainbow`、`transition`、`reset`，阻断 `<click>` 等危险标签）。
- **防伪造与防误编辑保护**：
  - 编辑木牌时，系统**先剥离首行所有颜色码与 MiniMessage 标签**再识别功能标签，彻底杜绝普通玩家通过输入颜色码伪造 `[Warp]` / `[Command]` 等功能木牌。
  - 兼容 MC 1.20+ 双面木牌（自动识别玩家正视的 `SignSide`）；非潜行主手右键激活功能木牌时会自动拦截原版木牌编辑界面并施加防手抖冷却；按住潜行（Shift）即可正常编辑或破坏木牌。

### 与其他插件共存建议

- **与 EssentialsX Signs / CMI Signs 共存**：若已有其他插件接管了全部功能木牌，请保持 `modules.sign-ext: false`；若只想使用 YEss 的 `[Server]` 跨服木牌或 MiniMessage 彩色木牌，只需将其他不需要的 `features.*` 项设为 `false` 即可精准共存。
- **高危权限管控**：`[Command]` 木牌支持 `console:` 前缀以控制台身份执行命令，**额外强制校验 `yess.sign.create.command.console`**；请务必仅向核心管理员开放该权限，绝不要授予普通建筑师或玩家。

---

## 2. 快速启用

### 方式一：通过核心配置文件开启

编辑 `plugins/YEss/config.yml`：

```yaml
modules:
  sign-ext: true
```

### 方式二：运行时热启用（推荐）

```text
/yess module enable sign-ext
```

首次启用后会释放独立配置文件：`plugins/YEss/modules/sign-ext.yml`。修改子开关、冷却或表头样式后执行热重载即可即时生效：

```text
/yess reload sign-ext
# 或
/yess module reload sign-ext
```

---

## 3. 命令、木牌语法与权限清单

本模块为纯事件驱动模块，**不注册任何额外命令**。

### 8 种功能交互木牌书写规范

在木牌**第 1 行**输入对应标签（不区分大小写），创建成功后首行会自动渲染为 `headers.<type>` 定义的标准样式：

| 木牌类型 | 子开关 | 第 1 行 | 第 2~4 行参数 | 右键激活效果 |
| :--- | :--- | :--- | :--- | :--- |
| 地标传送 | `features.warp` | `[Warp]` | 第 2 行：地标名称（必填） | 在实体线程引导玩家执行 `/warp <名称>` |
| 礼包领取 | `features.kit` | `[Kit]` | 第 2 行：礼包名称（必填） | 在实体线程引导玩家执行 `/kit get <名称>` |
| 返回主城 | `features.spawn` | `[Spawn]` | 留空或写说明文字 | 在实体线程引导玩家执行 `/spawn` |
| 治疗恢复 | `features.heal` | `[Heal]` | 留空或写说明文字 | 恢复满最大生命值，按配置灭火并清除 16 种负面药水效果（带独立冷却） |
| 饱食恢复 | `features.feed` | `[Feed]` | 留空或写说明文字 | 恢复饱食度至 `20`、饱和度至 `feed.saturation`、清零疲劳度（带独立冷却） |
| 垃圾桶 | `features.trash` | `[Trash]` | 留空或写说明文字 | 打开自定义行数的临时垃圾桶容器，关闭后物品自动销毁 |
| 执行命令 | `features.command` | `[Command]` | 第 2~4 行以空格拼接为完整命令（必填；支持 `%player%`、`%uuid%`；以 `console:` 开头由控制台在全局区域线程执行，否则由玩家执行；第 2~4 行不渲染颜色以防破坏命令） | 控制台或玩家执行拼接后的命令 |
| 跨服切服 | `features.server` | `[Server]` | 第 2 行：代理端子服名称（必填） | 调用 `crossServer().connectPlayer` 将玩家切换至目标子服 |

### 权限节点清单

> [!IMPORTANT]
> 本模块权限未设置 `permissionDefault("true")`，Bukkit 默认仅 OP 与拥有 `yess.admin` 的管理员拥有。**如需让普通玩家能够右键使用功能木牌，请务必在 LuckPerms 等权限插件中为默认玩家组授予相应的 `yess.sign.use.<type>` 权限！**

| 权限节点 | 默认权限 | 说明 |
| :--- | :--- | :--- |
| `yess.sign.color` | `op` | 允许在木牌中使用传统 `&` 与 `&#RRGGBB` 颜色码 |
| `yess.sign.minimessage` | `op` | 允许在木牌中使用 MiniMessage 安全视觉样式标签（颜色、渐变、彩虹、过渡、装饰、重置） |
| `yess.sign.create.<type>` | `op` | 创建指定功能木牌（`<type>` 为 `warp` / `kit` / `spawn` / `heal` / `feed` / `trash` / `command` / `server`） |
| `yess.sign.create.command.console` | `op` | **高危权限**：允许创建带 `console:` 前缀的控制台命令木牌（同时仍需 `yess.sign.create.command`） |
| `yess.sign.use.<type>` | `op` | 非潜行右键激活指定功能木牌（`<type>` 同上；普通玩家需显式授权） |
| `yess.sign.bypass.cooldown` | `op` | 忽略 `[Heal]` 与 `[Feed]` 木牌的冷却时间 |
| `yess.admin` | `op` | YEss 核心管理员权限，自动拥有上述全部权限 |

---

## 4. 配置文件详解 (`modules/sign-ext.yml`)

### 4.1 独立子开关 (`features.*`)

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `features.color-sign` | Boolean | `true` | 是否允许传统 `&` / `&#RRGGBB` 彩色木牌 |
| `features.minimessage-sign` | Boolean | `true` | 是否允许安全 MiniMessage 富文本木牌 |
| `features.warp` | Boolean | `true` | 是否启用 `[Warp]` 木牌的创建与交互 |
| `features.kit` | Boolean | `true` | 是否启用 `[Kit]` 木牌的创建与交互 |
| `features.spawn` | Boolean | `true` | 是否启用 `[Spawn]` 木牌的创建与交互 |
| `features.heal` | Boolean | `true` | 是否启用 `[Heal]` 木牌的创建与交互 |
| `features.feed` | Boolean | `true` | 是否启用 `[Feed]` 木牌的创建与交互 |
| `features.trash` | Boolean | `true` | 是否启用 `[Trash]` 木牌的创建与交互 |
| `features.command` | Boolean | `true` | 是否启用 `[Command]` 木牌的创建与交互 |
| `features.server` | Boolean | `true` | 是否启用 `[Server]` 木牌的创建与交互 |

### 4.2 行为、冷却与样式配置

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `click-cooldown-ms` | Long | `500` | 所有功能木牌的右键防手抖冷却（毫秒，设为 `0` 关闭） |
| `heal.cooldown-seconds` | Int | `30` | `[Heal]` 木牌独立冷却秒数（`0` 为无冷却） |
| `heal.clear-negative-effects` | Boolean | `true` | `[Heal]` 是否同时清除 16 种负面药水效果（中毒/凋零/缓慢/挖掘疲劳/瞬间伤害/反胃/失明/饥饿/虚弱/飘浮/霉运/黑暗/虫蚀/渗浆/盘丝/蓄风） |
| `heal.extinguish-fire` | Boolean | `true` | `[Heal]` 是否扑灭玩家身上的火焰 |
| `feed.cooldown-seconds` | Int | `30` | `[Feed]` 木牌独立冷却秒数（`0` 为无冷却） |
| `feed.saturation` | Double | `5.0` | `[Feed]` 恢复后的饱和度数值 |
| `trash.title` | String | `"<dark_gray>垃圾桶 <gray>- 关闭后物品将销毁"` | `[Trash]` 垃圾桶容器标题（支持 MiniMessage） |
| `trash.rows` | Int | `4` | `[Trash]` 垃圾桶容器行数（源码钳制在 `1 ~ 6` 行，即 9~54 格） |
| `headers.<type>` | String | 见默认配置 | 创建成功后首行渲染样式；**修改颜色样式时，去格式后的纯文本必须保持为对应 `[Tag]`**（如 `[Warp]`），否则右键识别会失效 |

### 4.3 自包含消息 (`messages.*`)

包含 `created`、`create-missing-arg`、`invalid-sign`、`healed`、`fed`、`server-connecting`、`server-connect-failed`。冷却提示统一复用核心语言键 `common.cooldown`。

### 典型配置片段

```yaml
features:
  color-sign: true
  minimessage-sign: true
  warp: true
  kit: true
  spawn: true
  heal: true
  feed: true
  trash: true
  command: true
  server: true

click-cooldown-ms: 500

heal:
  cooldown-seconds: 60
  clear-negative-effects: true
  extinguish-fire: true

feed:
  cooldown-seconds: 60
  saturation: 8.0

trash:
  title: "<dark_gray>主城公共垃圾桶 <red>(关闭销毁)"
  rows: 3
```

---

## 5. 数据存储与跨服机制

- **数据存储**：本模块不创建任何 SQL 表，不写入 `player_kv`。所有木牌数据完全存储在世界方块 NBT（木牌文本行）中；点击防抖与 `[Heal]`/`[Feed]` 冷却仅保存在内存 `ConcurrentHashMap`，重启或停用模块即自动清空。
- **跨服机制**：本模块无独立 `mod:sign-ext` 跨服消息订阅。
  - `[Server]` 木牌直接调用核心 `crossServer().connectPlayer(player, targetServer)`，借助 Velocity / BungeeCord `BungeeCord` 插件消息通道将玩家平滑切往目标子服（单服或无代理环境会提示 `server-connect-failed`）。
  - `[Warp]` / `[Kit]` / `[Spawn]` 分别派发标准命令，若服务器启用了 YEss 对应跨服模块（或 HuskHomes 等跨服地标插件），即可自动完成跨服传送与领取。

---

## 6. PlaceholderAPI 变量

本模块无额外变量，可直接使用核心变量（如 `%yess_server_id%`、`%yess_online_network%`、`%yess_online_local%`）。

---

## 7. 实用场景示例与常见问题排查

### 场景一：大厅服分流大厅木牌墙

1. 在大厅服放置数块木牌，内容书写如下：
   ```text
   第 1 行：[Server]
   第 2 行：survival-1
   第 3 行：&a生存一区
   第 4 行：&7点击进入开荒
   ```
2. 创建后首行自动变为蓝色粗体 `[Server]`，第 3~4 行自动渲染为彩色说明文字。
3. 在 LuckPerms 中授予默认玩家组 `yess.sign.use.server`，玩家主手右键木牌即可直连 `survival-1`。

### 场景二：主城新手补给站与控制台奖励木牌

1. 放置 `[Heal]`、`[Feed]`、`[Trash]` 木牌并向默认玩家组授予：
   ```text
   /lp group default permission set yess.sign.use.heal true
   /lp group default permission set yess.sign.use.feed true
   /lp group default permission set yess.sign.use.trash true
   ```
2. 管理员（拥有 `yess.sign.create.command` 与 `yess.sign.create.command.console`）可创建跨多行命令的 `[Command]` 木牌：
   ```text
   第 1 行：[Command]
   第 2 行：console:give %player%
   第 3 行：minecraft:bread 16
   第 4 行：
   ```
   玩家右键后会在 Folia 全局区域线程自动拼接并执行 `give <玩家名> minecraft:bread 16`。

### 常见问题排查

1. **普通玩家右键功能木牌后提示没有权限**
   - 检查是否已向默认玩家组授予对应的 `yess.sign.use.<type>`（例如 `[Warp]` 需要 `yess.sign.use.warp`，同时玩家本身还需要目标命令权限如 `yess.warp.use`）。
2. **自定义修改了 `headers.warp` 为 `<aqua>[地标]</aqua>` 后，木牌右键失效了**
   - 木牌识别逻辑严格匹配首行纯文本 `[Warp]`（不区分大小写）。你可以自由更改颜色/粗体/渐变（如 `<gradient:#38BDF8:#818CF8>[Warp]</gradient>`），但必须保留方括号与英文标识 `[Warp]`。
3. **MC 1.20+ 玩家右键功能木牌还是弹出了编辑界面**
   - 确认玩家没有按住潜行（Shift），且使用的是主手右键；若木牌挂在双面编辑的背面，请确保创建时是在面向玩家的那一面书写的。
