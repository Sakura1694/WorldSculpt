# WorldSculpt · 塑界工坊

在游戏里框选建筑、预览蓝图、铺设地形和编辑展示实体。生存模式可以按层施工，材料清单会显示库存、缺料和借用数量。

**[下载 worldsculpt-1.20.1-3.3.2.jar](https://github.com/Sakura1694/MCmod1/raw/ce8c6a11f9169e4eee07944d163f3dd854d3d6c1/worldsculpt-1.20.1-3.3.2.jar)** · [版本页](https://github.com/Sakura1694/MCmod1/releases/tag/v3.3.2) · [使用指南](GUIDE.md) · [更新记录](CHANGELOG.md) · [开发与测试](CONTRIBUTING.md)

Minecraft Java 1.20.1 · Forge 47.3.0 · Java 17

## 安装与升级

1. 停服并退出游戏，备份世界、玩家数据、配置和旧 JAR。
2. 下载上面的 JAR，移出同名旧版，客户端和服务器的 `mods` 目录各放一份。保留原配置。
3. 用存档副本测试后再更新正式世界。回退时同时还原旧 JAR 和对应存档。

若下载出现 404，请先用有权限的账号登录 GitHub，再打开[文件页](https://github.com/Sakura1694/MCmod1/blob/ce8c6a11f9169e4eee07944d163f3dd854d3d6c1/worldsculpt-1.20.1-3.3.2.jar)，点击 **Download raw file**。版本页里的 Source code 是源码存档。

## 第一次使用

按 **Tab** 打开塑界工坊。遇到按键冲突，可在游戏的按键设置中搜索 WorldSculpt 并重新绑定。

| 想做什么 | 从哪里开始 |
| --- | --- |
| 按层建造 | 蓝图 → 粘贴与蓝图库 → 投 → 锚定 → 生存一键填充 |
| 核对材料 | 查看投影材料清单，遇到库存异常时输入 `/ws invcheck` |
| 制作可行走的展示模型 | 建造 → 实体工坊 → 变换与碰撞 |
| 修整地形 | 笔刷 → 形状，先在小范围内检查预览 |

## 3.3.2 使用提醒

- 剪切移动限同维度。大型操作请等进度结束。进程异常退出时，内存中的撤销记录无法代替存档备份。
- 生存速建会扣料，只有创造速建支持撤销。抽水预览最多显示 1,200 格，实际最多修改 25,000 格。
- 无需 WorldEdit。可选安装 [PocketPages 3.1.3](https://github.com/Sakura1694/PocketPages/releases/tag/v3.1.3)，施工时可直接使用分页背包里未锁定的材料。共享临时换材需要双方都使用 3.3.2。

已检查 Forge 专用服务端加载和部分模拟世界场景。实际多人联机、光影和第三方领地保护仍需在目标整合包中验证。
