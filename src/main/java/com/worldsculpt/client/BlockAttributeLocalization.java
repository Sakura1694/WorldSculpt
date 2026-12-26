package com.worldsculpt.client;

import java.util.Map;

/**
 * v4.0.0 Comprehensive Chinese localization dictionary for Minecraft BlockState
 * property names and property values used by BlockAttributeScreen.
 */
public final class BlockAttributeLocalization {
    private static final Map<String, String> PROP_NAMES = Map.ofEntries(
            Map.entry("facing", "朝向"),
            Map.entry("axis", "轴向"),
            Map.entry("half", "半部"),
            Map.entry("type", "类型"),
            Map.entry("shape", "形状"),
            Map.entry("hinge", "铰链"),
            Map.entry("open", "打开"),
            Map.entry("powered", "通电"),
            Map.entry("waterlogged", "含水"),
            Map.entry("lit", "点亮"),
            Map.entry("snowy", "积雪"),
            Map.entry("persistent", "持久(不枯)"),
            Map.entry("distance", "树干距离"),
            Map.entry("layers", "雪层数"),
            Map.entry("candles", "蜡烛数"),
            Map.entry("eggs", "蛋数"),
            Map.entry("pickles", "海泡菜数"),
            Map.entry("age", "生长阶段"),
            Map.entry("stage", "成长段"),
            Map.entry("level", "液位"),
            Map.entry("power", "红石强度"),
            Map.entry("delay", "延迟档"),
            Map.entry("locked", "锁定"),
            Map.entry("part", "部位"),
            Map.entry("occupied", "被占用"),
            Map.entry("in_wall", "嵌入墙"),
            Map.entry("attached", "已连接"),
            Map.entry("hanging", "悬挂"),
            Map.entry("tilt", "倾斜"),
            Map.entry("moisture", "湿润度"),
            Map.entry("signal_fire", "信号高烟"),
            Map.entry("enabled", "启用"),
            Map.entry("triggered", "已触发"),
            Map.entry("conditional", "条件制约"),
            Map.entry("mode", "模式"),
            Map.entry("instrument", "乐器"),
            Map.entry("note", "音高"),
            Map.entry("bites", "已吃口数"),
            Map.entry("honey_level", "蜂蜜量"),
            Map.entry("rotation", "旋转角"),
            Map.entry("face", "附着面"),
            Map.entry("attachment", "挂接方式"),
            Map.entry("north", "北连"),
            Map.entry("south", "南连"),
            Map.entry("east", "东连"),
            Map.entry("west", "西连"),
            Map.entry("up", "上连"),
            Map.entry("down", "下连"),
            Map.entry("bottom", "底部"),
            Map.entry("extended", "伸出"),
            Map.entry("short", "短臂"),
            Map.entry("eye", "镶末影眼"),
            Map.entry("has_record", "含唱片"),
            Map.entry("has_book", "含书"),
            Map.entry("inverted", "反转"),
            Map.entry("unstable", "易爆"),
            Map.entry("charges", "充能数"),
            Map.entry("drag", "气泡流向"),
            Map.entry("berries", "挂果"),
            Map.entry("leaves", "竹叶"),
            Map.entry("thickness", "石笋粗细"),
            Map.entry("vertical_direction", "竖直朝向"),
            Map.entry("orientation", "立体朝向"),
            Map.entry("sculk_sensor_phase", "感测阶段"),
            Map.entry("shrieking", "尖啸中"),
            Map.entry("can_summon", "可召唤"),
            Map.entry("bloom", "催化蔓延"),
            Map.entry("cracked", "裂纹"),
            Map.entry("dusted", "扫刷度"),
            Map.entry("disarmed", "已解除"),
            Map.entry("flower_amount", "花簇数"),
            Map.entry("hatch", "孵化度"),
            Map.entry("has_bottle_0", "药瓶1"),
            Map.entry("has_bottle_1", "药瓶2"),
            Map.entry("has_bottle_2", "药瓶3"),
            Map.entry("slot_0_occupied", "书格1"),
            Map.entry("slot_1_occupied", "书格2"),
            Map.entry("slot_2_occupied", "书格3"),
            Map.entry("slot_3_occupied", "书格4"),
            Map.entry("slot_4_occupied", "书格5"),
            Map.entry("slot_5_occupied", "书格6")
    );

    private static final Map<String, String> PROP_VALUES = Map.ofEntries(
            Map.entry("true", "是"),
            Map.entry("false", "否"),
            Map.entry("north", "北"),
            Map.entry("south", "南"),
            Map.entry("east", "东"),
            Map.entry("west", "西"),
            Map.entry("up", "上"),
            Map.entry("down", "下"),
            Map.entry("x", "X轴"),
            Map.entry("y", "Y轴"),
            Map.entry("z", "Z轴"),
            Map.entry("left", "左"),
            Map.entry("right", "右"),
            Map.entry("single", "单箱"),
            Map.entry("top", "上半"),
            Map.entry("bottom", "下半"),
            Map.entry("upper", "上节"),
            Map.entry("lower", "下节"),
            Map.entry("double", "双层"),
            Map.entry("straight", "直梯"),
            Map.entry("inner_left", "内角左"),
            Map.entry("inner_right", "内角右"),
            Map.entry("outer_left", "外角左"),
            Map.entry("outer_right", "外角右"),
            Map.entry("low", "低墙"),
            Map.entry("tall", "高墙"),
            Map.entry("none", "无"),
            Map.entry("side", "平连"),
            Map.entry("floor", "地面"),
            Map.entry("wall", "墙面"),
            Map.entry("ceiling", "天花板"),
            Map.entry("single_wall", "单墙挂"),
            Map.entry("double_wall", "双墙挂"),
            Map.entry("head", "床头"),
            Map.entry("foot", "床尾"),
            Map.entry("compare", "比较"),
            Map.entry("subtract", "做差"),
            Map.entry("save", "保存"),
            Map.entry("load", "加载"),
            Map.entry("corner", "角落"),
            Map.entry("data", "数据"),
            Map.entry("normal", "普通"),
            Map.entry("sticky", "粘性"),
            Map.entry("small", "小叶"),
            Map.entry("large", "大叶"),
            Map.entry("tip", "尖端"),
            Map.entry("tip_merge", "合尖"),
            Map.entry("frustum", "锥台"),
            Map.entry("middle", "中段"),
            Map.entry("base", "根部"),
            Map.entry("unstable", "微晃"),
            Map.entry("partial", "半倾"),
            Map.entry("full", "全倾"),
            Map.entry("inactive", "待机"),
            Map.entry("active", "激活"),
            Map.entry("cooldown", "冷却"),
            Map.entry("north_south", "南北"),
            Map.entry("east_west", "东西"),
            Map.entry("ascending_east", "东上坡"),
            Map.entry("ascending_west", "西上坡"),
            Map.entry("ascending_north", "北上坡"),
            Map.entry("ascending_south", "南上坡"),
            Map.entry("south_east", "东南弯"),
            Map.entry("south_west", "西南弯"),
            Map.entry("north_west", "西北弯"),
            Map.entry("north_east", "东北弯")
    );

    private BlockAttributeLocalization() {}

    public static String translatePropName(String propName) {
        if (propName == null) return "";
        return PROP_NAMES.getOrDefault(propName, propName);
    }

    public static String translatePropValue(String propName, String value) {
        if (value == null) return "";
        if ("rotation".equals(propName)) {
            try {
                int rot = Integer.parseInt(value);
                return rot + " (" + Math.round(rot * 22.5f) + "°)";
            } catch (NumberFormatException ignored) {}
        }
        return PROP_VALUES.getOrDefault(value, value);
    }

    public static String translate(String raw) {
        if (raw == null) return "";
        String byName = PROP_NAMES.get(raw);
        if (byName != null) return byName;
        return PROP_VALUES.getOrDefault(raw, raw);
    }
}
