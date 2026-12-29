package com.worldsculpt.client.gui;

/** Secondary controls built by the vanilla button builder share the workbench tooltip renderer. */
final class WorkbenchHelp {
    private WorkbenchHelp() {}

    static String forLabel(String label) {
        String text=label.replaceAll("§.","").replace("[","").replace("]","").trim();
        if (text.startsWith("选区模式") || text.contains("选区模式中"))
            return "进入或退出框选，保留已有选区。长方体用左键和右键分别设置两个角。";
        if (text.startsWith("保留朝向")) return "只继承新旧材质共有的属性。允许更新时，连接形状会按邻居重算。";
        if (text.startsWith("替换全部")) return "未勾选来源，将替换整个选区内的非空气方块。可先点图标限定范围。";
        if (text.startsWith("替换已选")) return "只替换已勾选的类型，目标使用当前画材和混色比例。";
        if (text.startsWith("群系:")) return "打开群系列表。选好后再按「设群系」写入选区。";
        if (text.startsWith("源:")) return "点击轮换方块来源。也可以在搜索框输入 @ 加模组 ID。";
        if (text.startsWith("贴后")) return "切换放置一次后退出预览，或继续粘贴下一份。";
        if (text.startsWith("转(")) return "按 90° 旋转粘贴预览，确认放置后才写入世界。";
        if (text.startsWith("编辑方块属性")) return "查看准星方块的状态。单块点应用后生效（生存模式支持 6 格内安全外观属性，完整属性与选区批量修改需创造模式或 OP）。";
        if (text.startsWith("切换朝向")) return "切换选中文字的朝向方式。";
        if (text.startsWith("空心")) return "在实心与空心之间切换。壁厚会影响内部保留的空间。";
        if (text.startsWith("壁厚")) return "增加一格壳厚，达到上限后重新从最小值开始。";
        if (text.startsWith("封底") || text.startsWith("封顶")) return "控制空心几何体是否生成这一端的封面。";
        if (text.startsWith("预设")) return "将这组参数载入当前几何工具，可在预览前继续调整。";
        if (text.startsWith("随机种子")) return "更换随机分布，保留当前形状参数。";
        if (text.startsWith("模式:连通") || text.startsWith("模式:范围")) return "切换魔棒的连通搜索和限定范围搜索。";
        if (text.matches("[上下东西南北]\\([+-][XYZ]\\)")) return "按所选操作和步长调整选区边界，不移动世界里的方块。";
        return switch (text) {
            case "撤回上点" -> "撤回最近一次选点，不撤销已经放置的方块。";
            case "设群系" -> "将指定群系写入选区，不会重新生成地形。";
            case "批量改属性" -> "按图标选择目标，右键多选。调整属性立即生效，可撤销。\n只修改支持该属性和值的方块，需要创造模式或 OP。";
            case "扩张" -> "沿指定方向向外增加选区范围。";
            case "收缩" -> "向内缩小指定方向的边界。";
            case "平移" -> "只平移选框。移动建筑请用蓝图中的剪切移动。";
            case "重扫选区" -> "重新统计选区，展示数量最多的 64 类。超过 50 万格时按采样估算。";
            case "清空勾选" -> "取消材质筛选。下一次替换将作用于全部非空气方块。";
            case "最近使用","同系联想" -> "切换最近使用的方块与当前主材的同系方块。";
            case "复制选区" -> "将选区复制到剪贴板，原建筑保留。";
            case "剪切移动" -> "先预览目标位置，再确认移动。仅限同维度，包含容器时请先清空并备份。";
            case "保存蓝图" -> "用输入的名称保存剪贴板内容。请先复制选区。";
            case "保存色板" -> "保存当前画材组合及权重，稍后可从色板列表调用。";
            case "滤空","含空" -> "滤空会跳过蓝图内的空气。含空可能清除对应位置的现有建筑。";
            case "X镜","Z镜","X镜✓","Z镜✓" -> "切换该轴的镜像预览，再次点击取消。";
            case "重设起点" -> "清除曲线起点。进入预览后左键重新定点。";
            case "设圆心到脚下" -> "将阵列中心固定到当前位置。";
            case "应用变形","直接生成","对选区应用破碎" -> "立即修改世界。建议先检查选区和预览，需要创造模式或 OP。";
            case "单材质","全非空","白名单" -> "切换魔棒的材质条件。白名单使用当前画材列表。";
            default -> null;
        };
    }
}
