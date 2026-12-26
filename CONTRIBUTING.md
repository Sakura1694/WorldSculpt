# 开发与测试

## 选择分支

| 入口 | 用途 |
| --- | --- |
| [发布版本](https://github.com/Sakura1694/WorldSculpt/releases) | 已发布的 JAR 和版本说明 |
| `main` | 已发布代码、文档与构建配置 |
| `dev` | 下一版开发、重构与联调 |

小改动从 `dev` 开始，独立功能可从 `dev` 新建短期分支。发布前核对构建版本、模组元数据和更新记录，验证通过后合入 `main`。为每个新版本创建独立标签，发布对应 JAR 和 SHA-256，保留历史下载地址。不要移动已发布的标签。

历史开发分支 `feature/worldsculpt-3.0` 和下载分支 `downloads/worldsculpt-3.3.2` 保留供追溯。后续开发从 `dev` 开始。维护 4.0.x 时保留协议 7 和操作枚举顺序，服务端包避免引用客户端类，继续通过可选适配器接入 PocketPages。

## 编译方式
需要 **JDK 17** 与 **Gradle 8.8**：

```bash
gradle clean build -x downloadAssets
```

编译产物位于 `build/libs/worldsculpt-1.20.1-<版本号>.jar`。

构建会运行 PocketPagesAdapterTest、WorldSculptV2Test 和 WorldSculptV3Test，覆盖库存扣款和退款、贷款限额、分层范围、欠款持久化、双开门布局、圆环截面和体素描边。另用以下命令验证 Forge 加载及踏步行为。

```bash
gradle stepTest -x downloadAssets
```

WorldSculptV3Test 使用本地原版钻石剑材质，逐个检查像素中心的碰撞结果，并测试逐字编辑和旧色码。stepTest 通过 Forge 启动器加载 Mixin 并使用真实注册表检查物品展示的保存与重载，再在模拟的玩家和世界上调用变换后的 Entity.collide，覆盖踏步高度上限、头顶遮挡、悬空、清除碰撞、剑刃与剑旁空隙。多人延迟、第三方移动模组、光影和实际界面仍需在目标整合包内验收。

跳过资源下载时，`runData` 会为 Forge 创建所需的空资源目录。完整验证可运行 `gradle clean build stepTest -x downloadAssets`。

### 4.0.0 客户端复测

- 将 GUI 宽度调到 320 和 480，逐个点击 HUD 编辑器的 15 个按钮，检查换行、文字与点击区域。
- 先让展示实体面向玩家，再对包含它的整组开启碰撞。检查整组保持原状。反过来先开碰撞，再切换朝向，也应阻止。
- 将门缩放两倍并旋转 45°，分别选中上半和下半，切换双开门并应用，比较预览和实际位置。再测试镜像和非等比缩放。
- 在展示实体编辑期间关闭、切换界面或由另一名玩家修改方块状态。确认旧预览消失，过期修改被拒绝，重新打开时显示服务器状态。
