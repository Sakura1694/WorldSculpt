# 塑界工坊更新记录

[返回首页](README.md) · [操作说明](GUIDE.md)

## 4.6.0（中文 / English）

### 新增功能（中文）
- **「合法化」结构修复引擎（原“物理沉降”）**：新增 `BlockLegalityUtil`，自动修复选区内错位的多格结构（双格植物如高草丛/大型蕨/双格花、门、床、不匹配双箱、活塞/活塞头、海带/各类藤蔓/大型垂滴叶）；默认完整保留玩家手动装饰属性（如积雪草方块、断开栅栏），需要按邻居重算外观时可手动勾选重连选项。
- **投影明细全面升级**：`ProjectionListScreen` 重做为四分类图标视图（容器 / 物品汇总 / 放置实体 / 生物），默认开启「仅看有物品」过滤，支持实时搜索、真实方块/物品/刷怪蛋图标、容器及容器载具（箱子矿车、箱子船、漏斗矿车）可视化槽位格布局、长列表滚轮/翻页及一键 3D 透视定位。
- **生存模式安全外观微调与只读选区**：新增 `SurvivalBlockTinkerPolicy`，生存模式开放 6 格内安全外观微调（朝向、轴向、单半砖上下切换、楼梯形状、栅栏/墙连接、草方块积雪外观等，严格禁止单半砖变双半砖、含水、作物生长、积雪层数、铁门开关、末地传送门之眼等刷物或越权属性），并开放生存只读选区、测距与扫描。
- **创造粘贴非 Boss 生物与宠物自动认主**：创造模式粘贴蓝图时支持生成非 Boss 生物（末影龙、凋灵、监守者、远古守卫者仍拦截）；对含主人字段的宠物/坐骑（狼、猫、鹦鹉、马及含 `Owner`/`OwnerUUID` 的模组宠物）自动认主为当前粘贴玩家，野生生物保持未驯服状态；生存模式绝不凭空刷怪。
- **中文 Tooltip 禁则换行引擎**：新增 `ChineseTooltipWrap`，支持中文避头/避尾标点禁则、连续标点（如 `……`、`）。`、`”！`）、英文/数字单位词块不拆断，以及窄宽/高 GUI 缩放下超长物品 ID 自动硬换行。
- **大型蓝图独立预算与实体容量提升**：`ProjectionInventory` 改为四分类独立扫描预算（容器与实体上限均提升至 16,384，有物品容器优先展示，避免空容器挤占物品汇总、放置实体或生物列表）；`SculptClipboard` 实体保留上限同步提升至 `16,384`。

### 修复与安全加固（中文）
- **选区越界与未加载区块保护**：多格结构合法化与积雪/沙砾沉降均严格限制在选区内，未加载区块不再被当作空气，防止越界修改门/床/双格植物或误拆区块边界的正常双箱与活塞；积雪或沙砾无法在选区内正常落底时保留原方块。
- **蓝图实体撤销状态保护**：所有蓝图粘贴生成的实体（含创造模式生物）均纳入 `BlueprintEntities.checkReplay` 保护，覆盖物品栏、装备、鞍、箱子、命名、项圈、归属、村民交易、拴绳及模组数据，并校验离位（> 4 格）、骑乘或消失状态；无法安全撤销时中止操作并明确提示，避免丢失玩家后续修改。
- **大型蓝图清单/保存/重载一致性与超限告知**：移除只统计不保存的溢出分支，上限内蓝图在清单统计、`.schem` 写入与重新加载之间结果完全一致；超出 16,384 实体上限时，在复制、保存、加载反馈及投影明细 `[清单说明]` 中明确提示未载入/未保存数量，不静默丢弃数据。
- **镜像定位精度与界面细节修正**：统一实体粘贴、移动与 3D 定位的坐标换算（`TransformUtil.transformEntityPos`）并使用无损浮点坐标序列化，消除边界坐标镜像时的 1 格偏移；修正投影明细搜索无结果时的提示文案；同步更新「方块微调」与「编辑方块属性」生存提示；合并 `ServerSculptEngine` 重复选区处理分支。

### 仍待游戏内实测验证（中文）
- 客户端高 GUI 缩放（3x/4x）及不同字体/资源包下中文 Tooltip 的实际排版观感。
- 真实游戏内投影明细界面（容器与载具槽位格、长列表分页/滚轮、旋转+镜像蓝图下的 3D 透视定位高亮位置）。
- 真实游戏内创造粘贴有主宠物/坐骑后的归属显示、玩家二次修改（上鞍/命名/放物）后的撤销拦截提示，以及第三方模组宠物的实机兼容。
- 生存模式 6 格内方块微调手感、领地插件交互，以及含未加载区块边界的大型选区执行「合法化」时的实机表现。
- 真实多人联机、光影与第三方科技/容器模组整合包中的综合兼容性。

### New Features (English)
- **Structural Legalization Engine (renamed from "Physics Settle")**: Added `BlockLegalityUtil` to repair misaligned multi-block structures inside the selection (double plants such as tall grass/large ferns/tall flowers, doors, beds, unmatched double chests, pistons/piston heads, and multi-segment kelp/vines/big dripleaf) while preserving intentional cosmetic block states (e.g., snowy grass blocks, disconnected fences) unless cosmetic reconnection is explicitly enabled.
- **Redesigned Icon-Based Projection Details**: Rebuilt `ProjectionListScreen` with 4 independent tabs (Containers / Item Totals / Placeable Entities / Mobs), default-ON stocked-container filter, live search, real block/item/spawn-egg icons, visual slot grids for containers and container vehicles (`chest_minecart`, `chest_boat`, `hopper_minecart`), paginated/scrollable long detail lists, and 1-click 3D X-ray Locator.
- **Survival-Safe Cosmetic Block Tweaking & Read-Only Selection**: Added `SurvivalBlockTinkerPolicy` allowing cosmetic-only block tweaks within 6 blocks in Survival (facing, axis, single-slab bottom/top flip, stair shape, fence/wall connections, snowy grass surface, etc.) while strictly blocking exploits (single-to-double slab, waterlogging, crop age, snow layers, iron door open, end portal frame eye), alongside read-only Survival selection/measurement/scanning.
- **Creative Non-Boss Mob Paste & Automatic Pet Claim**: Creative blueprint paste now spawns non-boss mobs (blocking Ender Dragon, Wither, Warden, Elder Guardian) and automatically rewrites existing `Owner`/`OwnerUUID` tags on tamed pets/mounts to the pasting player while leaving wild mobs untouched; Survival projections never mint mobs.
- **CJK Kinsoku Tooltip Wrapping**: Added `ChineseTooltipWrap` enforcing Chinese line-start/line-end punctuation rules (including consecutive punctuation such as `……`, `）。`, `”！`), preserving ASCII word/unit tokens, and hard-wrapping overlong item IDs at narrow widths / high GUI scales.
- **Independent Projection Budgets & Expanded Entity Capacity**: Upgraded `ProjectionInventory` to independent per-section scan budgets (up to 16,384 containers and 16,384 entities, prioritizing stocked containers) and raised `SculptClipboard.MAX_SAVED_ENTITIES` to `16,384`.

### Fixes & Hardening (English)
- **Strict Selection Bounds & Unloaded Chunk Safety**: Confined structural legalization and snow/gravel settling strictly to `inRegion`, returning `null` instead of `AIR` for unloaded chunks so healthy chunk-border double chests/pistons are never dismantled; un-settleable snow/gravel preserves the original block instead of deleting it.
- **Blueprint Entity Undo Protection**: Enabled `BlueprintEntities.checkReplay` for all blueprint-spawned entities including Creative mobs, guarding player-modified inventory, armor/hand items, saddles, chests, custom names, collars, ownership, trades, leashes, and mod data as well as > 4-block displacement, riding, or missing entities, aborting unsafe undos with explicit messages.
- **Large Blueprint Save/Reload Consistency & Explicit Limit Warnings**: Removed split-brain unsaved overflow counting so projection summaries match saved and reloaded `.schem` files exactly within `16,384` entities; blueprints exceeding the cap explicitly warn the player across copy, save, load, and `[清单说明]` notices without silent data loss.
- **Mirror Locator Precision & UI Polish**: Unified entity paste, cut-move, and 3D locator transforms via `TransformUtil.transformEntityPos` with lossless double coordinate serialization (eliminating 1-block mirror drift on boundary decimals like `3.004`), fixed empty-search hint copy in `ProjectionListScreen`, synced Survival block-tinker tooltips, and deduplicated read-only selection handling in `ServerSculptEngine`.

### Pending In-Game Verification (English)
- Visual CJK tooltip wrapping across high GUI scales (3x/4x) and custom fonts/resource packs in a live client.
- Live client rendering and interaction of Projection Details (slot grids, scrolling/pagination, and 3D X-ray locator alignment under combined rotation + mirror transforms).
- Live in-game verification of Creative pet ownership claim (replacing `???`), undo refusal messages after equipping/renaming/saddling pasted mobs, and third-party modded pet compatibility.
- Survival 6-block cosmetic tweaking ergonomics, third-party land-claim plugin interaction, and chunk-border legalization behavior on large live worlds.
- Full multiplayer, shader, and third-party tech/storage modpack compatibility.

## 4.5.0 正式版

- **大型分帧建造恢复与并发保护**：新增 `LargeEditJournalStorage` 崩溃恢复日志（`/ws recovery`）与 `RegionLease` 跨玩家区域写锁；在区块卸载、切维度、断线、中途异常或停服时安全中止并回滚，防止重叠并发编辑损坏建筑或撤销栈。
- **动态红石时序与 16 变换铁轨修正**：同步/分帧粘贴升级为两阶段放置（先支撑方块，后附着与红石元件）+ 确定性 4 步收尾，抑制观察者初始误脉冲并锁定 `RailShape`；修复原版 1.20.1 探测铁轨 180° 旋转方向错误。
- **第三方科技模组库存兼容**：新增 `SafeItemHandler`（`ForgeCapabilities.ITEM_HANDLER` + `simulate=true` 预检 + 写后增量校验 + 多槽回滚），兼容超 64 抽屉、过滤槽、只读槽与虚拟/黑洞槽防御并保留完整 NBT。
- **生存模式安全自动装填**：新增 `SurvivalAutoStocking` 事务引擎（零跨 tick 扣料、严格来源权限/距离/上锁校验、尊重 PocketPages 锁定槽/冻结页、异常自动精确 NBT 回滚，缺料或 `LootTable`/`ForgeCaps` 自动安全降级手动清单）。
- **专服多人限流与防线加固**：新增 `ServerPacketGuard`（每玩家双令牌桶限流、防放大提示冷却、NBT 体积/深度校验与非 OP 权限矩阵）；保持 `PROTOCOL_VERSION = "7"` 与 `C2SActionPacket.ActionType` 枚举顺序不变，服务端零客户端类泄漏。
- **包含 4.1.0 / 4.1.1 全部功能**：长方体测距与 12 棱中点、独立测距尺、批量属性搜索多选、光照范围调节、方块微调四向轮换与新版原版像素风图标。

## 4.1.1 开发版（已合并入 4.5.0）

- 微调改为按属性名同步，支持四向组合、单边选择和反向轮换。防止长按或副手重复触发，校验目标和对称位置。保留协议 7。
- 同类容器属性编辑、对称微调和相关撤销只修改方块状态。限制单独改动结构配对字段。
- 整理工作台开关、标题、数字输入、色板、历史滚动和操作说明。HUD 拖动与实际绘制共用尺寸和缩放规则。
- 重扫导致替换目标减少时暂停执行，避免意外替换整个选区。

## 4.1.0 开发版

- 长方体选区与测距尺共用读数，显示含端点尺寸、底面积、体积、直线和水平距离、三轴差值、中心坐标及格心或格缝。金色十字和 12 个青色菱形分别标出整体中心与每条棱的中点。
- 测距尺支持双点锁定、退回上一步及转换为长方体选区，沿用服务端权限。
- 批量属性改用可搜索的方块图标列表，支持多选、重扫和单步撤销。取消前 32 类截断，超出传输限制时提示缩小范围。保留协议 7 与原单选格式。
- 光照检测新增范围滑块，优先刷新近处并缓存已加载区块的检测结果，避免每帧重新遍历。

## 4.0.0 极简统一界面重构、自由指南针与实时属性预览

### 发布前修复

- 整组校验碰撞与跟随朝向，避免部分修改。旧存档中已存在冲突的实体可通过切换朝向恢复固定。
- 展示属性预览仅在当前编辑器绘制。服务端检查目标身份和编辑前的方块状态，防止覆盖其他玩家最新的属性修改。
- 展示实体双开门预览跟随实体的局部坐标变换，支持旋转、缩放和选中上半扇。
- HUD 控制栏按可用宽度换行。修复跳过资源下载时全新构建环境缺少资源目录导致的错误。

### 1. 指南针全面升级 & 暗色玻璃 HUD 编辑器
- **指南针自由拖拽定位**：新增独立 [`CompassHudRenderer`](src/main/java/com/worldsculpt/client/CompassHudRenderer.java)，在 HUD 编辑器内直接按住拖拽指南针到屏幕任意位置避开 Jade 等信息框，靠近水平居中自动吸附并显示青色参考线。
- **双视觉款式 & 三档内容配置**：支持在 **经典卡片** 与 **极简一线（无底框）** 款式间切换；内容支持 **方向+XYZ**、**仅方向**、**仅XYZ** 三种模式独立配置（含仰俯角 `↑上/+Y` 徽标同步适配）。
- **极简 HUD 模式 & 统一暗色玻璃风格**：`HudEditorScreen` 全面切换至暗色玻璃风格并新增「极简 HUD」开关，开启后隐藏主 HUD 卡片底部快捷键提示行并收紧高度。

### 2. 方块/实体属性编辑器重做（所见即所得实时预览）
- **去掉全屏暗幕 & 自由拖动/透明度调节**：`BlockAttributeScreen` 不再遮暗 3D 世界背景；拖动标题栏可自由移动并记忆位置（含一键「居中」），左下新增 **0%–100% 透明度滑条**，全套升级暗色玻璃样式。
- **世界内实时预览（WYSIWYG）**：修改属性或切换双开门时，世界中的真实方块实时渲染半透明修改预览（含含水蓝框与双开门副扇预览），展示实体实时刷新当前世界中的实体模型，点击「应用修改」才正式写入，关闭或重置自动无痕还原。
- **特殊状态 3D 预览修复 & 完整中文化**：新增 [`BlockAttributeLocalization`](src/main/java/com/worldsculpt/client/BlockAttributeLocalization.java) 覆盖原版常见属性与取值中译；3D 转盘修复含水方块蓝色水体覆盖与角标、箱子/潜影盒/床/告示牌等动态方块实体图标兜底、树叶/草/红石粉能量着色与炼药锅水位显示；展示实体模式自动置灰原版不支持的 `waterlogged` 属性并附提示；支持 **左键下一项 / 右键上一项 / 悬停滚轮切换**。

### 3. 展示实体朝向保护与极简等宽网格重构
- **修复展示实体 `billboard` 朝向偏移冲突**：开启碰撞或双格门配对的展示实体禁止切换为跟随玩家朝向（仍允许复位回 `fixed`），并给出清晰提示「开启碰撞的实体或双格门仅支持固定朝向，请先「清碰撞」后再切换」；清空选中实体时同步关闭实体螺旋预览。
- **极简等宽网格与文案统一**：
  - `实体工坊 → 变换与碰撞` 重构为严格 4 列 / 6 列等宽网格，手动局部碰撞箱默认折叠为「▸ 手动碰撞箱设置」，底部两行读数微抬彻底杜绝贴边裁切。
  - 左侧快捷栏按功能分为 3 组（移动与建造 / 放置控制 / 辅助显示）并加入极细分隔线；`无限手长` 统一更名为 **远距触及**（8~256 格），`Y上下镜` 统一更名为 **Y镜像**；移除「对称与速度」页冗余的生存/创造/冒险/旁观游戏模式切换行并拉齐底部按钮宽度。

---

## 3.3.2 稳定性维护版

- 连通抽水只改变含水状态，保留箱子等方块实体。尚未还清贷款的方块实体须先还款再拆除。其他贷款方块在拆除成功后才核销。
- 修正负坐标偶数宽选区镜像偏移。原地变换会检查选区外的占用和方块实体数据。剪切移动限同维度，越界或超出撤销容量时拒绝执行。遇到已变化的来源、目标容器或任务中断时尝试回退。剪切优先移动仍在原地的实体，离开原位、载客或骑乘中的实体跳过，不从副本生成。
- 历史列表读取实际撤销栈。原维度未加载时暂停撤销。连续撤销遇到分帧任务会停在该步，等任务完成后再选后续步骤。
- 生存速建、单格投影和连锁补齐加入权限检查和 Forge 放置事件。速建异常结算会保留待对账记录。同类方块修正不能免费增加材料。生存速建不支持撤销，创造速建支持。
- 快捷铺面把跨度最短的轴固定在第一点，平局优先固定高度；螺旋阵列按整组限制为最多 256 个实体。注水抽水提示区分 1,200 格预览和 25,000 格实际修改上限。
- 队友在同维度内接受共享时复制当前投影的方块状态和缺失方块替换，排除容器数据和实体。邀请有效期为 5 分钟，发送者须在线并保持原投影，刷新后需重新共享。双方均需使用 3.3.2 才能使用新版接收流程。

已在 Forge 47.3.0 上完成专用服务端模组加载、分页背包联调和部分模拟世界测试。请先在存档副本验证多人联机、保护区、模组容器和大型移动。中断回退使用内存记录，无法保证断电、进程被终止后的恢复。

## 3.3.1 隐藏边界修复（螺旋居中防偏心、双格对称预览与生存速建防卡人）
- **展示实体螺旋阵列居中防偏心 & 同帧即时编组同步**：统一客户端 3D 预览与服务端生成使用真实几何中心 [`QuickBuildUtil.computeDisplayVisualCenter`](src/main/java/com/worldsculpt/common/QuickBuildUtil.java)，自动补偿 `BlockDisplay` 左下角 `(0,0,0)` 锚点与自定义 `translation` 偏移，彻底消除旋转半格偏心；生成后立刻向触发玩家直发分组与碰撞快照，彻底消除多人首帧编组同步延迟；单实体原地 0 径偏时底部新增醒目提示。
- **双格方块对称预览 & 第二格实体碰撞校验**：对称镜像副位置现已完整渲染门上半截、高花上半截与床头（含合法性红框检测）；主位置放置合法性校验补齐床头/门上半格的实体阻挡检测（`第二格有实体阻挡`）。
- **生存快捷建造安全与预览一致性修复**：生存模式拉线/铺面/同面延展魔棒服务端与客户端统一受 64 格距离上限约束，且新增 `isUnobstructed` 实体防卡人校验（不再把玩家或生物埋进刚铺出的实心方块），生存预览严格以主手方块为准不再误读创造混色池。
- **非长方体选区原地旋转提示**：对非长方体（多边形/圆柱/魔棒）执行原地 `旋90°` 时，提示语明确告知选区框保持原位。

---

## 3.3.0 展示实体螺旋阵列、潜行碰撞修复、放置合法性预览与速建工具组

### 1. 关键修复与界面精修
- **彻底修复展示实体开启碰撞后按住 Shift 潜行无法移动**：新增 [`EntityGetterCollisionMixin`](src/main/java/com/worldsculpt/mixin/EntityGetterCollisionMixin.java) 将展示实体碰撞箱注入 `EntityGetter.getEntityCollisions`（并搭配 [`DisplayIndex`](src/main/java/com/worldsculpt/common/DisplayIndex.java) 去重），修复 `Player.maybeBackOffFromEdge` 误判悬空锁死，同时原汁原味支持展示实体边缘防坠与低矮空间保持潜行。
- **彻底修复「实体工坊 → 变换与碰撞」底部文字与按钮重叠**：紧凑重排 7 行功能区 + 3 行手动碰撞箱编辑器并增加分隔线，留足清晰底部间距，彻底告别遮挡。
- **顶部指南针开关提示**：工作台顶部 `HUD` 按钮悬停提示现已明确标注可开关顶部方向罗盘（默认开启）。

### 2. 方块放置预览合法性校验（方案 B）+ 双格方块预览 + 交互提示
- **合法性校验与红色警示**：关闭「强制放置」时，若准星指向花盆/栅栏/火把等已占格，方案 B 自动隐藏冗余幽灵块；若目标空位缺少承托面、实体挡路、超建筑高度或门/床第二格被挡，预览立即切换为 **红色线框 + 红色半透明虚影**，并在塑界 HUD 卡片底部红字提示：`位置不合法（原因），若有需求请打开操作优化的强制放置功能`。
- **双格完整预览 & 交互方块 Shift 提醒**：手持门、床、高花时实时完整预览主格与第二格；未按 Shift 对准箱子/木桶/活板门/门/工作台等可交互方块时，预览自动淡化并在准星下方显示 `对准可交互方块 | 按住 Shift 贴放方块`。

### 3. 展示实体工坊重磅升级：螺旋上升几何阵列 & 多选排版
- **全新「实体螺旋阵列」子页**（`实体工坊 → 螺旋`）：支持对单个或多个已选展示实体按 Y/X/Z 轴生成 2~64 份螺旋上升阵列，自由设置总角度（15°~1440°）、小数步升、额外径偏、随公转转向，以及 **可选局部扭转**（切线/径向/主轴，-90°~+90°），内置 **3D 实时预览**（金色中心轴 + 青色轨迹 + 旋转 OBB 线框）与一键预设（旋转阶梯 / 麻花柱 / 莫比乌斯环）；**生成后自动将母体与全部副本绑定为同一组、自动同步碰撞箱、自动全选并支持一键撤销**。
- **多选对齐 / 等距 / 常亮 / 去影 / 可调缩放步长**：`变换与碰撞` 新增 `齐X / 齐Y / 齐Z`、`等距`、`常亮`（15 级亮度防嵌墙发黑）、`去影`（关闭地面黑影），缩放步长可在 `0.05 / 0.1 / 0.2 / 0.5 / 1.0` 间切换并与 `Alt + 滚轮` 实时同步。

### 4. 统一 128–256 格超远准星距离、选区 Alt+滚轮扩缩与就地旋转镜像
- **统一超远工具准星**：移除各工具 24/32/48/64 格硬编码上限，统一按 `ClientState.getToolReach()` 动态联动（最低 128 格，开启无限触及最高可达 **256 格**），展示实体选中与悬浮、选区、笔刷、注水抽水与模板生成全面受益。
- **选区 `Alt + 滚轮` 沿视角扩张/收缩**：与 `Shift + 滚轮` 整体平移完美互补，按住 `Alt` 实时显示 3D 方向箭头与当前选区尺寸及 **奇偶中心提示**（如 `奇(中心)` / `偶(接缝)`），一键呼应中心对称轴设置。
- **选区就地旋转 90° / 镜像 X / 镜像 Z**：无需复制粘贴，在「选区」页直接对框选区域原地翻转（自动保留完整撤销记录）。

### 5. 速建工具组、风化做旧笔刷、投影 0–100% 透明度与自动跟层
- **速建工具组**（`建造 → 对称与速度` 底部，创造/生存通用，生存自动对接 PocketPages 3.1.2 原子扣料）：**拉线（Line）**、**铺面（Plane）**、**同面延展魔棒（Builder's Wand）** 与 **3D 测距尺（Ruler）**，均带实时 3D 预览与准星尺寸/斜距读数。
- **风化做旧笔刷**（`笔刷 → 风化做旧`）：内置石砖→裂砖→苔砖→圆石、深板岩、红砖、铜块逐级氧化、剥皮原木等自然退化链，完整保留楼梯/半砖/墙/柱子朝向与含水状态。
- **投影 0%–100% 连续透明度滑条 + 自动跟层**：新增连续滑动条（0% 隐藏虚影但保留错漏高亮框，100% 全不透明）；单层/底层至本层模式新增「跟层」开关，随玩家脚下高度自动切换显示层。
- **创造原版撤销 450ms 连放/连拆合并**：快速连续原版放块或拆块自动合并为单步撤销，100 步历史更耐用。

---

## 3.2.0 跨版本缺失方块平替器、放置预览修复、指南针与 Shift 3D 方向指引

### 1. 跨版本 / 缺模组蓝图「缺失方块管理器」
- **彻底修复跳过/替换缺失方块后异常弹出色块 `[蓝图预览]` 的 Bug**：蓝图投影生效时跳过或替换缺失方块改为就地 `repaint` 刷新当前投影，不再错误发送剪贴板粘贴包。
- **独立双栏「缺失方块管理器」**（点击底部 `缺 N 种` 进入）：
  - **离线中文翻译库**：完整内置 MC 1.20.3–1.21.5+（试炼密室、苍白之园、春意盎然如 `firefly_bush` 萤火虫灌木丛、铜器时代等）160+ 原版新增方块中文译名 + 常见模组词根自动翻译。
  - **同类别平替推荐网格**：自动按原版/模组 `BlockTags` 列出同类全部方块（如木板列出含模组在内的全部木板、灌木列出花草灌木等），支持每种缺失方块独立选择不同替换目标、单独跳过、中文/拼音搜索、自动记忆个人替换偏好，以及「一键推荐平替」与「另存为 1.20.1 蓝图」。
  - **穿墙洋红定位**：支持单类定位（指引最近坐标与方位 + 30 秒穿墙洋红高亮）与全局「透视缺失位」开关。

### 2. 放置预览渲染修复 & 大型剪贴板真纹理上限提升
- **修复放置/对称预览「空心透底桶」视觉 Bug**：[`GhostMeshVbo.renderSingleGhosts`](src/main/java/com/worldsculpt/client/GhostMeshVbo.java) 全面采用双 Pass 深度预写 + `GL_LEQUAL` 混合与六面自然方向明暗（完全兼容光影与无光影），外框同步升级为贴合真实 `VoxelShape`（半砖/活板门/栅栏/地毯/楼梯紧贴模型轮廓）。
- **大型 `[蓝图预览]`（复制粘贴 / 剪切移动）真纹理上限 ×3**：先剔除内部全遮挡方块再判定上限，满纹理上限从 8,000 总方块提升至 **24,000 暴露表面方块**，中型/大型建筑不再轻易退化为纯色方块。

### 3. 顶部指南针横条、Shift 3D 方向箭头与群系 HUD 整合
- **顶部平滑滚动指南针横条**（默认开启，可在 HUD 编辑器开关）：屏幕正上方居中显示 `北(-Z) · 东(+X) · 南(+Z) · 西(-X)` 坐标轴与 15° 刻度，抬头/低头超过 52° 自动亮出 `↑上(+Y)` / `↓下(-Y)` 徽标；塑界工坊 HUD 卡片标题同步显示当前朝向轴。
- **Shift+滚轮实时 3D 方向箭头 + 准星提示条**：在蓝图投影、蓝图粘贴、选区、展示实体微调场景按住 `Shift` 时，目标处实时渲染穿墙 3D 双向箭头（青色箭头 = 滚轮上推，橙色箭头 = 滚轮下拉）并在准星下方显示精确方向与步长；同时将上下仰角切换阈值优化至 **52°**，低头看地面建筑微调时稳稳锁定水平轴不再乱跳 Y 轴。
- **群系 HUD 整合**：将原本在屏幕右上角被药水图标挡住的群系文字移入塑界工坊主 HUD 卡片底部独立行，开启「群系边界」时自动保持 HUD 可见，清晰展示脚下与准星所指群系。

### 4. 投影材料按实耗物品合并、对照提示、智能中键吸取与多项顺手优化
- **材料清单「按物合并 / 按块拆开」**（默认按物合并）：火把+墙上火把、缠怨藤+植株等自动合并为同一真实采购物品，双层半砖按 2 计、蜡烛/积雪按堆叠数计、门上半截与床头不重复计件，且点击「聚焦」自动联动高亮所有关联变体。
- **投影准星增强对比 & 智能中键吸取**：朝向/状态错同时列出 `需` 与 `实景` 属性对比；中键吸取墙上火把、缠怨藤植株、洞穴藤蔓植株、红石线等投影方块时自动换取对应真实物品。
- **创造原版撤销补充工具修改**：新增 `BlockToolModificationEvent` 监听，创造模式下误扒树皮、锄地、铲草径、铜块打蜡/刮蜡同样可一键撤回。
- **展示实体工坊实时变换读数 + 复制/套用变换**：`变换与碰撞` 子页底部实时显示主选中实体的精确缩放比例、XYZ 旋转角度与坐标，新增 **「存主实体变换」 / 「套用已存变换」** 一键跨实体复刻比例与旋转（支持撤销）。

---

## 3.1.2 贷款物品映射修复、清空欠款与创造原版撤销

- **修复植株/墙挂/红石等特殊方块无法还款的死账漏洞**：新增统一解析器 [`BlockItemResolver`](src/main/java/com/worldsculpt/common/BlockItemResolver.java)，自动将 `twisting_vines_plant`（缠怨藤植株）→ `twisting_vines`、`weeping_vines_plant` → `weeping_vines`、`kelp_plant` → `kelp`、`cave_vines_plant` → `glow_berries`、`big_dripleaf_stem` → `big_dripleaf`、`bamboo_sapling` → `bamboo`、`tall_seagrass` → `seagrass`、`redstone_wire` → `redstone`、`tripwire` → `string` 及墙上火把/告示牌/旗帜/头颅/珊瑚扇统一映射到真实可获取物品，贯通材料清单库存、单格/连锁补缺、生存一键填充、账本还款与拆除核销；**旧存档残留的 `twisting_vines_plant` 等历史欠款也可直接用对应物品还清**。
- **同类生存防刷与防死账加固**：单格/连锁补缺现已拦截基岩/命令方块/屏障/刷怪笼/液体/盆栽等不可直接获取方块，补齐双层台阶/蜡烛/积雪的数量计费与含水去除保护，并提示门/床/高花使用「生存一键填充」或手放。
- **清空投影贷款（OP / 管理员 / 创造模式可用）**：贷款账本新增二次确认的 **「清空欠款」** 按钮，并新增 `/ws loan clear [玩家]` 命令（清零欠款、释放锁定方块标记并解除未结事务）。
- **创造模式原版撤销（默认开启，鼠标侧键 / Ctrl+Z 全通用）**：自动按时间顺序将创造模式下的原版拆方块（完整保留箱子/告示牌等 NBT 与门/床双格）、放方块（含双格合并）及水/岩浆/细雪桶倒收纳入统一 100 步历史栈，与模组操作自由交叉撤回重做；左侧「操作优化」新增「原版撤销」开关可随时启停。
- **修复 `mods.toml` 版本号显示**：改为 `${file.jarVersion}` 动态同步，启动器与模组列表准确显示版本号。

---

## 3.1.1 稳定性修复与交互体验升级

### 1. PocketPages 异常物品隔离与诊断（修复多人生存蓝图填充报错）
- 配合 **PocketPages 3.1.2** 彻底修复 `IllegalStateException: Pending item recovery` 导致整个背包被锁死无法施工/刷新库存的问题：已卸载模组物品或异常堆叠会被单条隔离并保留完整原始 NBT（绝不删除玩家数据），其余正常背包物品照常参与统计、扣料、还款与生存填充。
- 新增只读诊断命令 `/ws invcheck [玩家]`（或 `/worldsculpt invcheck [玩家]`），可列出待恢复/隔离物品的页码、格子号、原始物品 ID、原因与恢复指引（兼容 PocketPages 3.1.2 新 API 及旧版只读 NBT 降级检查）。
- 优先接入 PocketPages 3.1.1+ `countBatch` 批量统计接口，大型分页背包刷新更流畅。

### 2. 错误提示与材料清单界面修复
- 修复材料清单顶部黄色异常提示与第一行材料重叠、长报错超出屏幕的问题，改为动态多行自动换行；新增 **「排序: 多→少 / 少→多」** 按钮。
- 修复生存填充界面仅显示「库存读取失败」且同时误显示「本次没有缺料或新增贷款记录」的问题：现在完整多行展示失败原因，并新增 **「去还款」** 入口与点击材料行一键聚焦。
- HUD Toast 通知支持超长中文自动换行，不再超出屏幕边界。

### 3. 蓝图投影纠错、渲染与记忆优化
- **穿墙透视错误定位**：支持「定位错漏」循环穿墙金框定位（第 1→2→3 个最近错漏），新增 **「透视全显」** 模式隔墙总览所有错放（红）/朝向错（橙）/缺块（蓝）。
- **宽松状态校验（默认开启，可切换）**：自动忽略门/活板门/栅栏门的开关状态、树叶距离、床占用、农作物生长阶段及栅栏/墙/玻璃板自动连接，不再把已打开的门误报为朝向错误。
- **几何线框渲染顺序修复**：圆环等参数几何线框现在绘制于半透明幽灵方块之后，不再被虚影切碎遮挡。
- **子页记忆**：蓝图投影的「施工控制 / 定位与分区」子页现已记忆，重开界面不再跳回施工控制。

### 4. 笔刷实时预览、安全注水/连通抽水与 100 步撤销
- **地形笔刷 3D 实时预览**：12 种地形笔刷、破碎与群系笔刷现已实时展示实际受影响网格轮廓。
- **安全注水与连通抽水（3D 预览）**：从旧版盲目一键注水/抽水升级为先预览再左键确认（支持可调最大深度、红边漏水警示、6 邻域 BFS 连通域抽水防误抽隔壁水体、独立控制清海草与保护含水方块）。
- **100 步智能压缩撤销 + 连续笔刷合并**：撤销上限提升至 **100 步**，旧记录自动压缩省内存，按住左键连续涂刷同一笔自动合并为单次撤销。

### 5. 工作台界面顺手化重构
- 「光照检测」与「群系边界」移至左侧「操作优化」快捷栏，随时一键开关。
- 实体工坊「创建与文字」页将单独的「开碰撞」改为 **「批量删除」**，「变换与碰撞」页保留成对的「开碰撞 / 清碰撞」。
- 「替换」与「蓝图 → 全局换材」全面改为 **7 列 3D 方块图标网格**，支持滚轮丝滑翻页（全局换材支持中文/拼音搜索、左键直换、右键加入批量预设）。
- 右侧混色池去掉「权-/权+」，改为 **可调滚轮步长（0.1 / 0.5 / 1 / 5 / 10，最低 0.1 精细配比）**，并将按钮优化为「删除选中」与「单选 / 混合」。

---

## 3.1.0

新增分层生存施工、双开门布局预览、圆环几何预览与文字编辑。详见[使用指南](GUIDE.md)。

## 3.0.1

调整物品轮廓、工坊界面与自然笔刷预览。

## 3.0.0

更新展示实体工坊、台阶碰撞与笔刷预览。

## v2.3.0 跨版本蓝图替换、双端精准实体碰撞、满盒、0-100%全透明玻璃UI与变形线框升级
- **跨版本蓝图 3 项优化**：
  - `.schem` / `.litematic` 多余属性容错解析 + 1.20.3+/1.21 常见改名方块映射（如 `short_grass → grass`），方块存在时不再因新版本属性整块变空气；
  - 保留不支持方块的原始 ID、数量与位置，加载/投影时自动预警；
  - 蓝图面板新增一键替换缺失方块（单种替换 / 全部统一替换为右侧选定方块 / 恢复跳过），实时同步粘贴预览与投影。
- **双端精准展示实体碰撞箱（方案 B）**：[`DisplayCollisionPhysics`](src/main/java/com/worldsculpt/common/DisplayCollisionPhysics.java) 直接读取真实 `BlockState.getCollisionShape()` × 缩放/旋转/平移并在客户端+服务端缓存运行（微秒级开销、不再往地图塞屏障块）；放大玻璃板/半砖/栅栏严丝合缝贴合视觉，Billboard 面向玩家模式固定按基础静态盒判定防多人卡模。
- **0–100% 全透明玻璃化 UI & 左侧快捷栏「满盒」+ 可折叠**：
  - 顶部改为可拖动 `0%–100%` 透明度滑块，面板、全部按钮与右侧物品/画材格子底色全部联动透明（拉到 0% 仅留清晰文字与细框，悬停自动发光）；
  - 左侧快捷栏新增「满盒（Full Hitbox）」智能扩展玻璃板/栅栏/火把等非完整装饰方块选框为 `1×1×1`（自动排除箱子/工作台/门/拉杆等交互方块），并支持顶部 `◀收/▶展` 一键折叠；
  - 全面补齐选区页、笔刷页与阵列页细分功能的中文悬停介绍。
- **群系边界修复 + 放置预览替换判定 + 统一 6 方向 `Shift+滚轮`**：
  - 修复客户端 `WORLD_SURFACE` 高度图使 `±48` 格 3D 群系边界光幕与分界线清晰可见；
  - 放置预览接入 `BlockPlaceContext`，准确处理单层积雪、草丛、藤蔓与半砖叠加落点；
  - `Shift + 滚轮` 按面朝 6 方向逐格推拉全面统一至「蓝图投影」「复制/粘贴/剪切移动」「已框选选区」三大场景；
  - 蓝图投影新增「定位」按钮，一键点亮最近错/漏方块的 12 秒金色光柱并提示方位距离。
- **变形 3D 扭曲线框预览 + 螺旋叠加扭转**：
  - 3D 变形器（扭转/锥化/弯曲/错切/任意转）实时绘制 12 条细分的青色弯曲/扭曲包围盒线框；
  - 环形螺旋阵列新增「螺旋扭转(°)」参数，可在螺旋上升与自旋基础上叠加内部扭转。

## v2.2.4 蓝图粘贴防中断容错修复
- **修复外部蓝图粘贴中途触发 `NullPointerException` 导致只贴了一两层的问题**：下载的跨版本（1.19 / 1.20.4 / 1.21）或含模组方块实体的蓝图（告示牌、箱子、头颅、旗帜、饰纹陶罐等）在 `BlockEntity.load(nbt)` 时可能因 NBT 字段格式差异抛出 `NullPointerException`，此前会直接中断整次粘贴且丢失撤销记录。现已在 [`SculptHistory.setBlockRaw`](src/main/java/com/worldsculpt/server/SculptHistory.java)、[`TransformUtil.transformBlockState`](src/main/java/com/worldsculpt/common/TransformUtil.java)、[`SculptClipboard`](src/main/java/com/worldsculpt/server/SculptClipboard.java) 与 [`LargeEditScheduler`](src/main/java/com/worldsculpt/server/LargeEditScheduler.java) 中加入逐方块 / 逐方块实体 / 逐实体容错保护，遇到不兼容 NBT 时保留方块并跳过异常 NBT，确保整栋建筑完整粘贴且 100% 可撤销。

## v2.2.3 透视遮挡排序（Z-Prepass）与远景 LOD 修复
- **彻底修复半透明投影前后错乱透视（底层穿到屋顶前面）**：[`ChunkedProjectionVbo`](src/main/java/com/worldsculpt/client/ChunkedProjectionVbo.java) 与 [`GhostMeshVbo`](src/main/java/com/worldsculpt/client/GhostMeshVbo.java) 新增 **GPU 深度预通道（Depth Pre-Pass + `GL_LEQUAL` 单次透明混合）**。前表面先写入精确深度，再只对最近的前表面做单次半透明混合——彻底消除内部墙体/地板透过屋顶反穿、多层半透明叠加发白的问题，同时保留真实世界方块的正常遮挡。
- **扩大近景真纹理默认距离**：默认近景真纹理半径由 `56` 格提升至 `96` 格（自动升级旧配置），拉远视角俯瞰整栋建筑时不再半截切换成无贴图色块；超大型建筑超出 96 格仍平滑启用远景省帧外壳（亦可在投影设置中随时关闭远景 LOD）。

## v2.2.2 关光影纯白雾效彻底修复
- **根因彻底修复**：Minecraft 1.20.1 原版圆柱形雾效（`FogShape.CYLINDER`）在着色器中按 `distY = length((ModelViewMat * vec4(0, pos.y, 0, 1)).xyz)` 计算纵向雾距。之前 [`ChunkedProjectionVbo`](src/main/java/com/worldsculpt/client/ChunkedProjectionVbo.java) 与 [`GhostMeshVbo`](src/main/java/com/worldsculpt/client/GhostMeshVbo.java)（实时预览）使用绝对世界坐标烘焙 VBO、同时 `ModelViewMat` 携带 `-camPos`，一旦玩家离开世界原点 `(0, 0)` 超过视距，`-camX/-camZ` 在 `distY` 中无法抵消，导致原版关闭光影时误判距离为数千格并 100% 糊上天蓝色纯白雾（开光影时因光影包按真实视空间距离算雾所以正常）。现已全部改为 **区块局部坐标 `(0..15)` / 网格局部坐标烘焙 + 绘制时按区块原点平移 `ModelViewMat`**，无论开关光影、无论距离世界原点多远，纹理均清晰正常且彻底消除远坐标浮点抖动。

## v2.2.1 紧急渲染修复
- **修复蓝图投影/预览真纹理变白蓝纯色块的问题**：将 [`ChunkedProjectionVbo`](src/main/java/com/worldsculpt/client/ChunkedProjectionVbo.java) 与 [`GhostMeshVbo`](src/main/java/com/worldsculpt/client/GhostMeshVbo.java) 的真纹理通道从受 `ChunkOffset`/Embeddium 影响的 `RenderType.translucent()` (`BLOCK`) 切换为显式绑定 `InventoryMenu.BLOCK_ATLAS` 与光照/覆层的 `Sheets.translucentCullBlockSheet()` (`NEW_ENTITY` + `EntityTranslucentCull`)，彻底恢复原版、Embeddium、Oculus 与光影下的清晰方块真纹理。

## v2.2.0 群系笔刷、色卡选择器与 3D 群系边界
- **可视化色卡群系选择器（[`BiomePickerScreen`](src/main/java/com/worldsculpt/client/gui/BiomePickerScreen.java)）**：
  - 升级为 **2 列色卡卡片网格**，自动读取原版及全部已安装模组群系的真实 **草色 / 叶色 / 水色** 3 色卡与天气图标（`❄雪 / 🌧雨 / ☀旱`），无需逐个试色；
  - 顶部支持 **8 大分类一键筛选**（全部 / 常用 / 花海森林 / 雪地高山 / 水域海岸 / 荒漠恶地 / 地下·维度 / 模组）、**最近常用 8 个群系快捷栏**、**「吸脚下群系」** 以及中文/拼音/首字母/模组名实时搜索。
- **群系笔刷（Biome Brush）**：
  - 新增第 14 把笔刷「群系笔刷」（半径 2~32 格），支持 **整柱模式（默认，地底到天空无断层）** 与 **3D 球体模式（地下洞穴专用）**；
  - 左键长按连续涂刷实时刷新草色/水色/树叶色，右键一键撤销，**`Shift + 中键` 直接吸取准星处群系**，HUD 实时显示 `当前群系 → 目标群系`。
- **3D 群系边界可视化显示**：
  - 开启「群系边界显示」后，在周围 `±32` 格范围内沿 `4×4` 群系格接缝绘制青绿色 3D 发光分界幕线（地下洞穴自动贴合玩家高度），极低开销且完美兼容光影。

## v2.1.0 建筑手感与投影全面升级
- **非法 / 悬空方块三档处理（笔刷 + 选区，全程支持撤销）**：
  - 笔刷新增独立三档「非法处理」：**不生成（默认）**（自动清悬空雪片/草花/液体，平滑雪山时薄雪不再算整格台阶）、**物理沉降叠雪**（悬空积雪自动落底并与下方积雪叠加层数、唤醒液体流动、沙砾落底）、**允许非法**；
  - 选区新增「清理非法方块」：可选 **清空** 或 **物理沉降与邻块重连**（围栏/楼梯/玻璃板/铁栏杆/红石线），并可选 **仅自然地表与液体（默认）** 或 **全部非法方块**；
  - 地形笔刷新增 **「仅地形方块」防误伤遮罩**，贴着建筑刷山绝不误伤屋顶墙角。
- **对称真实朝向 + 主位放置预览 + 偶数接缝对称**：
  - 对称预览改用 `getStateForPlacement` 实时计算真实朝向（楼梯正倒、台阶上下、原木轴向等所见即所得），并修复凌空放置瞄准空气时首块不显示对称预览的问题；
  - 左侧「操作优化」新增 **「放置预览」开关（默认关闭）**，开启后常规/凌空/替换均以暖金线框实时预览主手落位方块；
  - 对称面板新增 **「轴心：方块中心 / 方块接缝」** 切换，2/4/6 格偶数宽建筑与偶数旋转塔也能严丝合缝。
- **流体交互 & 推土机同材过滤**：
  - 左侧「操作优化」新增 **「流体」开关（默认关闭）**，开启后左键可像普通方块一样单格破坏水/岩浆（支持长按、对称与撤销，配合禁更防倒灌），右键可直接贴水面放块；
  - 推土机新增 **「仅拆同材质」** 过滤，拆脚手架/临时方块绝不误伤主体建筑。
- **蓝图投影 2.1（穿虚影、6 锚点、面朝推拉、多建筑书签）**：
  - 新增 **「贴实景优先（默认）」** 选点策略，多层投影自动穿透前方悬空虚影，精准锁定准星所指真实方块面；
  - 接入与普通蓝图相同的 **6 种锚点切换**、**精确 `(X,Y,Z)` 输入框**、**「落脚下」** 及 `X±/Y±/Z±` `Shift+点击` 挪 10 格；
  - **定位中与定完位（未锁定时）统一用 `Shift + 滚轮`** 沿面朝 6 方向（`±X/±Y/±Z`）推拉 1 格，并新增 **「🔓可微调 / 🔒已锁定」** 位置锁防施工误碰；
  - 支持 **最近 10 座蓝图自动锚点书签**，切换建筑自动回到各自上次位置；顺手修复「共享队友」坐标键名 bug。
- **大选区防手滑保护**：选区填充/清空/替换超过 50 万格时需 3 秒内二次点击确认，小操作零打扰；网络协议升级至 `"3"`。

## v2.0.1 稳定性与兼容性修复
- **材料清单可用/锁定分离 + 单次扫描提速**：材料清单服务端改为通过 `PocketPagesAPI.snapshot()` 单次 O(slots) 遍历汇总（不再对每种材料重复全页扫描），并严格区分「背包总量 / 可用数量 / 锁定数量 / 仍需采购」，彻底杜绝冻结页/锁定格显示“包够”却在建造时触发贷款的问题；悬停任意材料行即可查看完整明细。
- **突破 256 种材料限制**：材料清单自动分批请求与合并统计，支持超大型模组建筑（>256 种乃至数千种方块）完整统计。
- **方块放置结果校验与自动防损**：单格快捷放置与同材质连锁补齐均严格检查 `level.setBlock()` 返回值及区块加载状态；若因保护区/权限限制导致放置失败，自动退还已扣材料且绝不记入虚假贷款，账本与实际放置数量完全一致。
- **网络协议升级为 v2**：`PROTOCOL_VERSION` 升级至 `"2"`，在继续保留未装 Mod 原版客户端自由进服的同时，明确拦截不兼容的旧版 WorldSculpt 混连。
- **显式实体编辑模式**：新增显式 `displayEditMode` 状态与实体工坊内「●编辑:开 / ○编辑:关」开关，切换标签页或主动关闭后彻底恢复日常纯净视野，不再因记忆上次页签残留绿框。
- **精准队友共享**：蓝图投影共享改为优先仅推送给同维度同队伍（`/team`）队友；未组队时仅限周围 64 格内未入队玩家，不再广播全维度。
- **安全异常物品提示**：优化 PocketPages 无法读取旧物品的中文提示，提醒玩家先备份存档并检查缺失模组，避免误导盲目清理导致物品永久丢失。
- **修复上次投影恢复键名**：修复 `requestRestoreSavedAnchor` 发送的 NBT 键名（`"name"`）。

## v2.0.0 核心升级
- **GPU 分块渲染引擎（全预览通用）**：
  - 蓝图投影升级为 `16×16×16` GPU 分块静态 VBO（[`ChunkedProjectionVbo`](src/main/java/com/worldsculpt/client/ChunkedProjectionVbo.java)），搭配 6 向内部贴面剔除、视锥体剔除、分帧烘焙与单块脏标记更新，打破旧版 12,000 格/128 格视距上限，支持 `194×149×146` 级超大教堂全图近距真纹理 + 远距轻量色壳 LOD 流畅满帧显示；
  - 其余全部 3D 预览（蓝图粘贴、移动、几何、样条/放样、树石、圆环、阵列、变形、堆叠、推拉）统一升级为共享静态 GPU VBO（[`GhostMeshVbo`](src/main/java/com/worldsculpt/client/GhostMeshVbo.java)）+ 6 向贴面剔除。
- **蓝图投影 2.0（分区、分阶段、连锁与协同）**：
  - **4 大施工阶段**：`全部` / `仅外壳轮廓`（3D 外部空气泛洪自动隐藏内部隔墙家具）/ `仅主体结构` / `仅装饰细节`；
  - **3 种分区模式**：`全图` / `选区裁剪` / `网格分块` + **单一材质聚焦**；
  - **魔棒式同材连锁补缺**：可设最大数量（1~256）、半径（1~32）、同层/3D 模式并支持长按连续补齐，单次事务结算优先扣背包/PocketPages，不足自动计入贷款；
  - **本地锚点记忆（重登一键恢复）**、**队友共享投影同步**、**独立投影透明度**，以及材料清单内直显 **PocketPages 全分页背包可用 / 锁定 / 仍需采购**。
- **多点样条曲线 & 截面放样 + 自然生态树石**：
  - 2~16 点 Catmull-Rom 3D 样条支持贴地自然道路（带边缘过渡撒点）、3D 拱桥/城墙/空心隧道，以及剪贴板横截面自动旋转放样；
  - 程序化自然雪松、阔叶/樱花树、古榕/奇木与自然巨石，树叶自动设为永久不凋落。
- **地形笔刷 2.0 + 刷怪光照检测 + 可视化历史**：
  - 智能笔刷遮罩（陡坡 >45°、仅表层、仅替换同材质）、高度渐变涂刷与选区一键噪点渐变填充、一键注水/一键抽水（含清海带与含水状态）；
  - 周围 16 格刷怪光照检测（红 X 全天刷怪 / 黄 X 夜晚刷怪）；
  - 可视化撤销历史列表，点击任意记录一键回退到该步。
- **实体工坊 2.0**：
  - **日常游玩零打扰**：悬停绿框与准星提示仅在显式开启实体编辑模式或已选中/粘贴实体时显示；
  - **流畅复制粘贴**：右键落位自动关闭粘贴框（按 `Ctrl+V` 可再次唤出，按住 `Shift+右键` 连续盖章，`Shift+左键` 立即关框）；
  - **逐字富文本编辑器（[`RichTextDraft`](src/main/java/com/worldsculpt/client/RichTextDraft.java)）**：支持单字/范围 RGB 配色、彩虹渐变、双色渐变、粗斜体/下划线/删除线/乱码以及多字体混排（默认 / 纤细 / 附魔符文 / 灾厄符文）；
  - **夜晚满亮度自发光**：新建悬浮文字默认开启 `brightness: {block: 15, sky: 15}`，已有文字/方块/物品实体也可一键点「自发光」点亮；
  - 新增**沿视角等距排列**与 **`.wsent` 实体组模板库**。
- **防遮挡 UI 与全功能悬停百科**：
  - 主面板支持自由调节背景透明度（92% / 72% / 50% / 30%）；
  - 新增**临时隐藏界面透视场景**快捷键（默认 `Left Alt`，支持「按住隐藏/松开恢复」与「单击切换」两种模式），提醒条常驻界面正上方；
  - 所有标签页、按钮与左侧能力开关均配备中文悬停功能介绍与适用场景提示；
  - PocketPages 异常提示全面中文化，优先提醒先备份存档并排查缺失模组。
