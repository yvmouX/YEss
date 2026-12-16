# `kit` — 跨服礼包系统模块

> 返回总览：[README.md](../../README.md) | 模块索引：[modules/README.md](README.md) | 存储与跨服：[storage-and-cross-server.md](../storage-and-cross-server.md)

---

## 1. 模块概览

- **模块 ID**：`kit`（所属功能组：`UtilityModuleGroup`）
- **默认状态**：**默认关闭（`enabled: false`）**
- **配置文件**：`plugins/YEss/modules/kit.yml`
- **核心能力**：
  - **全网数据库共享礼包**：全面替代旧版文件存储 `/gift`（保留 `/gift` 作为主命令 `/kit` 的别名）。礼包定义与物品无损二进制序列化（Paper `ItemStack.serializeItemsAsBytes()` + Base64）统一存储于 `{prefix}kits`，任意节点编辑后自动广播全网即时刷新。
  - **事务级跨服防重领与冷却限次**：领取记录存入 `{prefix}kit_claims`，每次领取均在数据库事务内原子加锁校验（MySQL 使用 `SELECT ... FOR UPDATE` 行锁，SQLite 使用事务序列化）最大领取次数与冷却时间；若发放物品前瞬间掉线还会自动回滚计数防止吞礼包。
  - **独立会话预览与可视化编辑 GUI**：每名玩家预览（`KitPreviewHolder` 只读保护）或编辑（`KitEditorHolder` 关闭自动保存并跨服同步）均创建独立 `InventoryHolder`，彻底杜绝多人并发编辑串数据。
  - **全网去重的新手首登礼包**：支持通过 `/kit setfirstjoin <name> true` 标记新手礼包，依托数据库复合主键 `(player_uuid, kit_name)` 与 `INSERT IGNORE` / `INSERT OR IGNORE` 实现全网严格仅发放一次。
  - **富文本交互列表与 PAPI 冷却变量**：`/kit list` 实时显示每个礼包的权限/冷却/剩余次数状态，并附带可点击 `[预览]` / `[领取]` 按钮，同时提供 `%yess_kit_cooldown_<name>%` 占位符。
- **共存建议**：
  - 可与 `sign-ext` 模块的 `[Kit]` 交互木牌零耦合联动（右键木牌直接执行 `/kit get <name>`）。
  - 若服务器已使用其他礼包插件占用 `/kit`，可保持本模块 `false`。

---

## 2. 快速启用

### 方式一：在线热启用（推荐）

```text
/yess module enable kit
```

启用后自动初始化 `{prefix}kits` 与 `{prefix}kit_claims` 两张表、释放 `plugins/YEss/modules/kit.yml` 并异步预热礼包与在线玩家领取缓存。

### 方式二：修改 `config.yml`

```yaml
modules:
  kit: true
```

保存后执行 `/yess reload`；调整配置或手动修改数据库礼包表后执行 `/yess reload kit` 即刻刷新缓存。

---

## 3. 命令与权限清单

> [!NOTE]
> 本模块命令权限节点未预设 `default: true`，默认仅 OP（及拥有 `yess.admin` 的管理员）可用。请务必通过 LuckPerms 为普通玩家授予 `yess.kit.list`、`yess.kit.use`、`yess.kit.preview`（以及开启按礼包权限时的 `yess.kit.claim.<礼包名>`）。

### 命令表（主命令 `/kit`，别名 `/gift`）

| 命令 / 用法 | 子命令别名 | 功能说明 | 权限节点 | 默认权限 | 支持对象 / 跨服说明 |
| :--- | :--- | :--- | :--- | :--- | :--- |
| `/kit` / `/kit list` | `/gift list` | 列出所有礼包及当前玩家的可领/冷却/领完/无权状态，附带 `[预览]` 与 `[领取]` 按钮 | `yess.kit.list` | `op`（需授权） | 玩家/控制台；数据全网共享 |
| `/kit get <name>` | `/kit claim <name>` | 原子校验权限、冷却与限次后领取指定礼包 | `yess.kit.use`（及可选单礼包权限） | `op`（需授权） | 仅玩家；数据库事务级跨服防重领 |
| `/kit preview <name>` | `/kit look <name>` | 打开只读 GUI 预览指定礼包的全部物品 | `yess.kit.preview` | `op`（需授权） | 仅玩家 |
| `/kit create <name>` | — | 创建新礼包（名称支持 `a-zA-Z0-9_-`，`1~48` 字符）；玩家执行会自动弹出编辑 GUI | `yess.kit.admin` | `op` | 玩家/控制台；自动跨服广播刷新 |
| `/kit edit <name>` | — | 打开可视化编辑 GUI 放入/调整礼包物品，关闭窗口自动保存并跨服同步 | `yess.kit.admin` | `op` | 仅玩家；自动跨服广播刷新 |
| `/kit delete <name>` | — | 删除指定礼包及其全部历史领取记录 | `yess.kit.admin` | `op` | 玩家/控制台；事务级级联删除并广播刷新 |
| `/kit give <player> <name>` | — | 管理员直接向指定本服在线玩家发放一份礼包物品（不校验也不消耗冷却与限次） | `yess.kit.admin` | `op` | 玩家/控制台；本服在线目标 |
| `/kit setcooldown <name> <seconds>` | — | 设置指定礼包的领取冷却秒数（`0` 表示无冷却） | `yess.kit.admin` | `op` | 玩家/控制台；自动跨服广播刷新 |
| `/kit setmax <name> <count>` | — | 设置每名玩家的最大领取总次数（`0` 表示无限制） | `yess.kit.admin` | `op` | 玩家/控制台；自动跨服广播刷新 |
| `/kit setfirstjoin <name> <true\|false>` | — | 切换该礼包是否在玩家全网首次入服时自动发放 | `yess.kit.admin` | `op` | 玩家/控制台；自动跨服广播刷新 |
| `/kit setautoequip <name> <true\|false>` | — | 切换发放该礼包时是否自动穿戴盔甲/鞘翅/自定义装备（支持 `equippable` 组件与可选副手） | `yess.kit.admin` | `op` | 玩家/控制台；自动跨服广播刷新 |

### 单礼包独立领取权限规则

玩家领取礼包时权限校验顺序如下：
1. 必须拥有基础权限 `yess.kit.use`（或 `yess.admin`）。
2. 若数据库中该礼包的 `permission` 列非空，则校验该自定义权限节点。
3. 否则，若 `modules/kit.yml` 中 `require-per-kit-permission: true`，则校验 `yess.kit.claim.<规范小写礼包名>`。
4. 否则直接放行。

---

## 4. 配置文件详解（`modules/kit.yml`）

### 配置项说明表

| 配置键 | 类型 | 默认值 | 说明 |
| :--- | :--- | :--- | :--- |
| `inventory-full-policy` | String | `DROP` | 领取礼包时背包空位不足的兜底处理策略（当 `hooks.sweetmail.enabled: false` 或 SweetMail 不可用时生效）：<br>• `DROP`：多余物品安全自然掉落到玩家脚下<br>• `REJECT`：在扣次数前拒绝领取并提示所需空槽数，不消耗冷却与次数 |
| `require-per-kit-permission` | Boolean | `false` | 是否强制为每个未自定义权限字段的礼包校验 `yess.kit.claim.<礼包名>` |
| `auto-equip.default-enabled` | Boolean | `false` | 是否默认对所有礼包启用自动穿戴（`false` 时仅对经 `/kit setautoequip <name> true` 开启的单个礼包生效） |
| `auto-equip.conflict-policy` | String | `EMPTY_ONLY` | 装备槽已有穿戴时的冲突策略：<br>• `EMPTY_ONLY`：仅空槽自动穿戴，已有装备则礼包装备放入背包（推荐）<br>• `REPLACE`：强制穿戴礼包装备，原槽位装备退回背包（满则掉落） |
| `auto-equip.include-offhand` | Boolean | `false` | 是否同时自动将盾牌或声明为副手的装备放入副手槽（`false` 仅穿戴头/胸/腿/脚 4 个盔甲槽） |
| `gui.rows` | Integer | `6` | 预览与编辑界面的容器行数（`1~6` 行，默认 `6` 行 = `54` 格） |
| `gui.preview-title` | String | `"<dark_aqua>礼包预览：<white>{0}</white>"` | 预览 GUI 标题（支持 MiniMessage，`{0}` 为礼包展示名） |
| `gui.editor-title` | String | `"<dark_green>编辑礼包：<white>{0}</white> <dark_gray>(关闭保存)"` | 编辑 GUI 标题（支持 MiniMessage，`{0}` 为礼包展示名） |
| `first-join.enabled` | Boolean | `true` | 是否启用首次入服自动发放 `first_join = true` 礼包 |
| `first-join.delay-ticks` | Long | `20` | 玩家登录后延迟发放新手礼包的 tick 数（最低 `1`，默认 `20` tick = `1` 秒） |
| `hooks.sweetmail.enabled` | Boolean | `false` | 可选 SweetMail 邮箱联动总开关：开启且服务端已启用 SweetMail 时，`/kit get`、`/kit give` 与首次入服发放的背包溢出物品自动打包为系统邮件寄送至玩家邮箱，发送失败仍自动掉落脚下防丢物 |
| `hooks.sweetmail.sender` | String | `"系统"` | 系统邮件发件人显示名称（支持自定义如 `"系统"`、`"温妮"`，同步传入 `messages.overflow-mailed` 的 `{1}`） |
| `hooks.sweetmail.title` | String | `"【礼包补发】{kit}"` | 系统邮件标题（支持 `{kit}`、`{count}`、`{sender}`） |
| `hooks.sweetmail.icon` | String | `"CHEST"` | SweetMail 邮件图标（支持原版材质、`物品ID#CMD`、`craftengine-ID` 等） |
| `hooks.sweetmail.expire-days` | Integer | `30` | 邮件附件过期天数（`0` 表示永不过期） |
| `hooks.sweetmail.content` | List\<String\> | 见模板 | 系统邮件正文（每项对应一页，支持 `{kit}`、`{count}`、`{sender}`） |
| `messages.*` | Section | 见模板 | 全部领取、冷却、限次、背包满、SweetMail 邮件补发提示（`overflow-mailed`）、管理操作与可点击列表文案；将任意项设为 `""`（空字符串）即可静默禁用该条提示（如 `first-join-granted: ""` 静音关闭新手礼包入服提示，不发前缀也不发空行；**切勿写成 `null` 或删除该键**，缺失键会回退默认值） |

### 典型 YAML 配置示例

```yaml
inventory-full-policy: REJECT
require-per-kit-permission: true

gui:
  rows: 6
  preview-title: "<dark_aqua>礼包预览：<white>{0}</white>"
  editor-title: "<dark_green>编辑礼包：<white>{0}</white> <dark_gray>(关闭保存)"

first-join:
  enabled: true
  delay-ticks: 20
```

---

## 5. 数据存储与跨服机制

### 数据表结构（`SchemaMigration` 命名空间 `yess:kit`）

#### 1. `{prefix}kits`（礼包定义表）

| 字段 | 类型（SQLite / MySQL） | 说明 |
| :--- | :--- | :--- |
| `kit_name` | `TEXT` / `VARCHAR(64) PK` | 规范化小写礼包 ID（`a-z0-9_-`） |
| `display_name` | `TEXT` / `VARCHAR(128)` | 展示名称（创建时保留原始大小写） |
| `permission` | `TEXT` / `VARCHAR(128) NULL` | 可选自定义领取权限节点 |
| `cooldown_seconds` | `INTEGER` / `BIGINT` | 冷却秒数（默认 `0`） |
| `max_claims` | `INTEGER` / `INT` | 每名玩家最大领取次数（`0` 表示无限制） |
| `first_join` | `INTEGER` / `TINYINT(1)` | 是否为首次入服自动发放新手礼包（`0`/`1`） |
| `auto_equip` | `INTEGER` / `TINYINT(1)` | 发放时是否自动穿戴盔甲与自定义装备（`0`/`1`，Schema v2 自动无损迁移） |
| `items_blob` | `TEXT` / `MEDIUMTEXT` | Paper 原生二进制序列化的 Base64 字符串（完整保留 NBT、组件、附魔、CraftEngine 自定义物品数据） |
| `updated_at` | `INTEGER` / `BIGINT` | 最近更新毫秒时间戳 |

#### 2. `{prefix}kit_claims`（玩家领取审计与防重领表）

| 字段 | 类型（SQLite / MySQL） | 说明 |
| :--- | :--- | :--- |
| `player_uuid` | `TEXT` / `VARCHAR(36)` | 玩家 UUID（与 `kit_name` 组成复合主键） |
| `kit_name` | `TEXT` / `VARCHAR(64)` | 礼包名（复合主键，并建独立索引便于按礼包清理） |
| `claim_count` | `INTEGER` / `INT` | 累计已领取次数 |
| `last_claimed_at` | `INTEGER` / `BIGINT` | 最近一次领取毫秒时间戳 |

### 跨服消息频道（`mod:kit`）

| 动作（`action`） | 发送方式 | 行为说明 |
| :--- | :--- | :--- |
| `kits_reload` | 全网广播 | 管理员创建、编辑保存、删除或修改礼包冷却/限次/首登标记后广播，全网所有节点立即异步重载 `{prefix}kits` 缓存 |

---

## 6. PlaceholderAPI 变量

启用 `kit` 模块后自动注册以下前缀占位符（模块停用时自动注销）：

| 占位符 | 返回值说明 | 示例输出 |
| :--- | :--- | :--- |
| `%yess_kit_cooldown_<name>%` | 指定礼包 `<name>` 对当前玩家的剩余冷却秒数（向上取整）；若可领取、无冷却或未领取过则返回 `0` | `3600` / `0` |

---

## 7. 实用场景示例与常见问题排查

### 实用场景示例

#### 场景 1：配置全网仅领一次的新手礼包 + 每日补给礼包
```text
# 1. 创建新手礼包并在弹出的 54 格 GUI 中摆好初始装备，关闭即保存：
/kit create starter
/kit setmax starter 1
/kit setfirstjoin starter true
/kit setautoequip starter true

# 2. 创建每日 VIP 补给礼包（24 小时冷却 = 86400 秒，无总次数上限）：
/kit create vip_daily
/kit setcooldown vip_daily 86400
/kit setmax vip_daily 0
```
开启 `require-per-kit-permission: true` 后，配合 LuckPerms：
```text
/lp group default permission set yess.kit.list true
/lp group default permission set yess.kit.use true
/lp group default permission set yess.kit.preview true
/lp group default permission set yess.kit.claim.starter true
/lp group vip permission set yess.kit.claim.vip_daily true
```
新手玩家首次进入群组内**任意子服** 1 秒后都会自动领取 `starter` 且写入 `kit_claims`，之后切换到其他子服绝不会重复发放。

#### 场景 2：在自定义菜单展示礼包倒计时
- 菜单物品 Lore 中可写入：`剩余冷却：%yess_kit_cooldown_vip_daily% 秒`，并配合点击执行命令 `/kit get vip_daily`、右键执行 `/kit preview vip_daily`。

### 常见问题排查

| 问题 | 排查方向与解决 |
| :--- | :--- |
| 玩家点击聊天栏 `[领取]` 提示无权限，但明明给了 `yess.kit.use` | 检查 `modules/kit.yml` 的 `require-per-kit-permission` 是否为 `true`（或数据库该礼包的 `permission` 列是否有自定义值），若是则还需授予 `yess.kit.claim.<礼包名>` 或对应自定义权限。 |
| 礼包内放了带自定义属性/组件的武器，跨服后属性会丢失吗？ | 不会。生产环境使用 Paper 原生 `ItemStack.serializeItemsAsBytes()` 进行完整数据组件二进制序列化并以 Base64 存入 `MEDIUMTEXT`，可无损保留原版与 CraftEngine / 附魔数据组件。 |
| `REJECT` 模式下背包其实可以堆叠放下，但提示空位不足 | `REJECT` 模式为确保原子预检与性能，按「非空物品组数 vs 玩家存储区空槽数」进行保守校验；若希望支持与背包已有同类物品自动叠放且溢出掉落，请保持 `inventory-full-policy: DROP`。 |
