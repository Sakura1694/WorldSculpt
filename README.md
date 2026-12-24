# WorldSculpt（塑界工坊）v2.0.0

面向 **Minecraft 1.20.1 + Forge 47.3.0** 的纯原生独立 3D 可视化建筑与雕塑模组（零 WorldEdit 依赖，支持未装本 Mod 的原版联机客户端自由进服，完美兼容 Embeddium + Oculus + ComplementaryReimagined 光影）。

## v2.0.0 核心升级
- **GPU 分块渲染引擎（全预览通用）**：
  - 蓝图投影升级为 `16×16×16` GPU 分块静态 VBO（[`ChunkedProjectionVbo`](src/main/java/com/worldsculpt/client/ChunkedProjectionVbo.java)），搭配 6 向内部贴面剔除、视锥体剔除、分帧烘焙与单块脏标记更新，打破旧版 12,000 格/128 格视距上限，支持 `194×149×146` 级超大教堂全图近距真纹理 + 远距轻量色壳 LOD 流畅满帧显示；
  - 其余全部 3D 预览（蓝图粘贴、移动、几何、样条/放样、树石、圆环、阵列、变形、堆叠、推拉）统一升级为共享静态 GPU VBO（[`GhostMeshVbo`](src/main/java/com/worldsculpt/client/GhostMeshVbo.java)）+ 6 向贴面剔除。
- **蓝图投影 2.0（分区、分阶段、连锁与协同）**：
  - **4 大施工阶段**：`全部` / `仅外壳轮廓`（3D 外部空气泛洪自动隐藏内部隔墙家具）/ `仅主体结构` / `仅装饰细节`；
  - **3 种分区模式**：`全图` / `选区裁剪` / `网格分块` + **单一材质聚焦**；
  - **魔棒式同材连锁补缺**：可设最大数量（1~256）、半径（1~32）、同层/3D 模式并支持长按连续补齐，单次事务结算优先扣背包/PocketPages，不足自动计入贷款；
  - **本地锚点记忆（重登一键恢复）**、**队友共享投影同步**、**独立投影透明度**，以及材料清单内直显 **PocketPages 全分页背包已有 / 还需采购**。
- **多点样条曲线 & 截面放样 + 自然生态树石**：
  - 2~16 点 Catmull-Rom 3D 样条支持贴地自然道路（带边缘过渡撒点）、3D 拱桥/城墙/空心隧道，以及剪贴板横截面自动旋转放样；
  - 程序化自然雪松、阔叶/樱花树、古榕/奇木与自然巨石，树叶自动设为永久不凋落。
- **地形笔刷 2.0 + 刷怪光照检测 + 可视化历史**：
  - 智能笔刷遮罩（陡坡 >45°、仅表层、仅替换同材质）、高度渐变涂刷与选区一键噪点渐变填充、一键注水/一键抽水（含清海带与含水状态）；
  - 周围 16 格刷怪光照检测（红 X 全天刷怪 / 黄 X 夜晚刷怪）；
  - 可视化撤销历史列表，点击任意记录一键回退到该步。
- **展示实体工坊 2.0**：
  - **日常游玩零打扰**：悬停绿框与准星提示仅在展示实体工坊编辑或已选中/粘贴实体时显示；
  - **流畅复制粘贴**：右键落位自动关闭粘贴框（按 `Ctrl+V` 可再次唤出，按住 `Shift+右键` 连续盖章，`Shift+左键` 立即关框）；
  - **逐字富文本编辑器（[`RichTextEditorScreen`](src/main/java/com/worldsculpt/client/gui/RichTextEditorScreen.java)）**：支持单字/范围 RGB 配色、彩虹渐变、双色渐变、粗斜体/下划线/删除线/乱码以及多字体混排（默认 / 纤细 / 附魔符文 / 灾厄符文）；
  - **夜晚满亮度自发光**：新建悬浮文字默认开启 `brightness: {block: 15, sky: 15}`，已有文字/方块/物品实体也可一键点「自发光」点亮；
  - 新增**沿视角等距排列**与 **`.wsent` 实体组模板库**。
- **防遮挡 UI 与全功能悬停百科**：
  - 主面板支持自由调节背景透明度（92% / 72% / 50% / 30%）；
  - 新增**临时隐藏界面透视场景**快捷键（默认 `Left Alt`，支持「按住隐藏/松开恢复」与「单击切换」两种模式），提醒条常驻界面正上方；
  - 所有标签页、按钮与左侧能力开关均配备中文悬停功能介绍与适用场景提示；
  - PocketPages 异常提示全面中文化（如 `Unreadable saved stack 5/9` 精确提示为 `PocketPages 第 6 页第 1 行第 1 格存在无效旧物品...`）。

## PocketPages 兼容版本说明（可选零硬依赖）

WorldSculpt 服务端通过 [`PocketPagesAdapter`](src/main/java/com/worldsculpt/server/PocketPagesAdapter.java) 延迟加载并校验 `dev.pages.PocketPagesAPI`（不打包、不硬依赖 PocketPages，也不访问内部字段或分页 NBT）：

| 服务端环境 | 兼容行为 |
|---|---|
| **未安装 PocketPages** | 自动走原版 `Inventory.items` + 副手 + 随身可写潜影盒/容器路径。 |
| **PocketPages 3.1.0+（API v1）** | **完整支持**。由 `PocketPagesAPI` 作为共享快捷栏与全部分页的唯一来源；自动保护锁定格、冻结页和超堆叠物品；副手单独处理不重叠；PocketPages 内潜影盒仅做只读检测提示。 |
| **PocketPages 3.0.5（无 API）** | 自动识别为库存不完整（INCOMPLETE），暂停结算并保留欠款，提示升级 PocketPages 至 3.1.0+。 |
| **未知未来 API 版本（`getApiVersion() != 1`）** | 同上，暂停结算并保留欠款，等待适配器升级。 |

## 编译方式
需要 **JDK 17** 与 **Gradle 8**：

```bash
gradle clean build
```

编译产物位于 `build/libs/worldsculpt-1.20.1-2.0.0.jar`。
