# WorldSculpt（塑界工坊）v1.3.0

面向 **Minecraft 1.20.1 + Forge 47.3.0** 的纯原生独立 3D 可视化建筑与雕塑模组（零 WorldEdit 依赖，支持未装本 Mod 的原版联机客户端自由进服）。

## 核心特性
- **联机兼容**：`displayTest="IGNORE_ALL_VERSION"` + 网络通道 `acceptMissingOr`，服务端与客户端严格物理隔离。
- **实时 3D 方块纹理预览**：Prefab 同款半透明真实纹理渲染 + 3 级防卡 LOD，覆盖蓝图粘贴、移动选区、堆叠、参数化 3D 几何（含圆环与曲线桥）、环形旋转阵列、3D 变形器与破碎工具。
- **原生蓝图库**：同时支持 `.schem` 与 `.litematic`（含多 Region、负 Size、跨 64 位位数组解包、完整方块属性与 TileEntities），自动扫描 `config/worldsculpt/schematics/`、`schematics/`、`config/worldedit/schematics/`。
- **展示实体工坊**：准星悬停高亮提示、快捷键单选/多选/选区全选、无面板 `Alt+方向/滚轮` 微调、`Ctrl+C/X/V` 整组复制与剪切移动、原位换方块/换物品（保持位置大小旋转不变）、联动隐形屏障碰撞箱、全流程撤销/重做。
- **全拼 + 首字母 + 中文 + `@mod` 选块器**与自由可调 HUD。

## 编译方式
需要 **JDK 17** 与 **Gradle 8**：

```bash
gradle clean build
```

编译产物位于 `build/libs/worldsculpt-1.20.1-1.3.0.jar`。
