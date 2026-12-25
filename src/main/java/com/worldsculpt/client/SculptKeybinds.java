package com.worldsculpt.client;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import org.lwjgl.glfw.GLFW;

/**
 * Full customizable Forge KeyMappings (supporting keyboard keys and mouse buttons/side buttons).
 * Includes dynamic shortName() helper so HUD and tooltips always stay synced after rebinding!
 */
public final class SculptKeybinds {
    public static final String CATEGORY = "key.categories.worldsculpt";

    public static final KeyMapping OPEN_GUI        = makeKey("open_gui", GLFW.GLFW_KEY_TAB);
    public static final KeyMapping UNDO            = makeMouse("undo", GLFW.GLFW_MOUSE_BUTTON_4);
    public static final KeyMapping REDO            = makeMouse("redo", GLFW.GLFW_MOUSE_BUTTON_5);

    public static final KeyMapping MODE_SELECT     = makeMouse("mode_select", GLFW.GLFW_MOUSE_BUTTON_MIDDLE);
    public static final KeyMapping MODE_BLUEPRINT  = makeKey("mode_blueprint", GLFW.GLFW_KEY_CAPS_LOCK);
    public static final KeyMapping MODE_BRUSH      = makeUnbound("mode_brush");
    public static final KeyMapping MODE_GEOMETRY   = makeKey("mode_geometry", GLFW.GLFW_KEY_KP_DECIMAL);

    public static final KeyMapping TOGGLE_REPLACE  = makeUnbound("toggle_replace");
    public static final KeyMapping TOGGLE_NOCLIP   = makeUnbound("toggle_noclip");

    public static final KeyMapping PREVIEW_ROT_CCW = makeKey("preview_rot_ccw", GLFW.GLFW_KEY_LEFT);
    public static final KeyMapping PREVIEW_LOCK    = makeUnbound("preview_lock");
    public static final KeyMapping PREVIEW_ROT_CW  = makeKey("preview_rot_cw", GLFW.GLFW_KEY_RIGHT);
    public static final KeyMapping PREVIEW_FLIP_X  = makeUnbound("preview_flip_x");
    public static final KeyMapping PREVIEW_FLIP_Z  = makeUnbound("preview_flip_z");

    public static final KeyMapping VALUE_PLUS      = makeKey("value_plus", GLFW.GLFW_KEY_UP);
    public static final KeyMapping VALUE_MINUS     = makeKey("value_minus", GLFW.GLFW_KEY_DOWN);
    public static final KeyMapping DISPLAY_DELETE = makeKey("display_delete", GLFW.GLFW_KEY_DELETE);
    public static final KeyMapping DISPLAY_COLLISION = makeKey("display_collision", GLFW.GLFW_KEY_K);
    public static final KeyMapping EDIT_ATTRIBUTES = makeKey("edit_attributes", GLFW.GLFW_KEY_KP_0);
    public static final KeyMapping TOGGLE_SYMMETRY   = makeUnbound("toggle_symmetry");
    public static final KeyMapping SET_SYMMETRY_AXIS = makeUnbound("set_symmetry_axis");

    public static final KeyMapping QUICK_FILL      = makeKey("quick_fill", GLFW.GLFW_KEY_KP_ADD);
    public static final KeyMapping QUICK_CLEAR     = makeKey("quick_clear", GLFW.GLFW_KEY_KP_SUBTRACT);
    public static final KeyMapping EXIT_MODE       = makeUnbound("exit_mode");
    public static final KeyMapping DESELECT        = makeUnbound("deselect");
    public static final KeyMapping SELECT_DISPLAY_ENTITY = makeUnbound("select_display_entity");
    public static final KeyMapping PROJECTION_LAYER_UP   = makeUnbound("projection_layer_up");
    public static final KeyMapping PROJECTION_LAYER_DOWN = makeUnbound("projection_layer_down");
    public static final KeyMapping PROJECTION_TOGGLE     = makeUnbound("projection_toggle");
    public static final KeyMapping PROJECTION_LOAN_PLACE = makeUnbound("projection_loan_place");
    public static final KeyMapping PEEK_HIDE_UI          = makeKey("peek_hide_ui", GLFW.GLFW_KEY_LEFT_ALT);
    public static final KeyMapping TOGGLE_LIGHT_OVERLAY  = makeUnbound("toggle_light_overlay");

    private SculptKeybinds() {}

    private static KeyMapping makeKey(String id, int glfwKey) {
        return new KeyMapping("key.worldsculpt." + id, InputConstants.Type.KEYSYM, glfwKey, CATEGORY);
    }

    private static KeyMapping makeMouse(String id, int glfwMouseBtn) {
        return new KeyMapping("key.worldsculpt." + id, InputConstants.Type.MOUSE, glfwMouseBtn, CATEGORY);
    }

    private static KeyMapping makeUnbound(String id) {
        return new KeyMapping("key.worldsculpt." + id, InputConstants.Type.KEYSYM, InputConstants.UNKNOWN.getValue(), CATEGORY);
    }

    public static void register(RegisterKeyMappingsEvent event) {
        event.register(OPEN_GUI);
        event.register(UNDO);
        event.register(REDO);
        event.register(MODE_SELECT);
        event.register(MODE_BLUEPRINT);
        event.register(MODE_BRUSH);
        event.register(MODE_GEOMETRY);
        event.register(TOGGLE_REPLACE);
        event.register(TOGGLE_NOCLIP);
        event.register(PREVIEW_ROT_CCW);
        event.register(PREVIEW_LOCK);
        event.register(PREVIEW_ROT_CW);
        event.register(PREVIEW_FLIP_X);
        event.register(PREVIEW_FLIP_Z);
        event.register(VALUE_PLUS);
        event.register(VALUE_MINUS);
        event.register(DISPLAY_DELETE);
        event.register(DISPLAY_COLLISION);
        event.register(EDIT_ATTRIBUTES);
        event.register(TOGGLE_SYMMETRY);
        event.register(SET_SYMMETRY_AXIS);
        event.register(QUICK_FILL);
        event.register(QUICK_CLEAR);
        event.register(DESELECT);
        event.register(EXIT_MODE);
        event.register(SELECT_DISPLAY_ENTITY);
        event.register(PROJECTION_LAYER_UP);
        event.register(PROJECTION_LAYER_DOWN);
        event.register(PROJECTION_TOGGLE);
        event.register(PROJECTION_LOAN_PLACE);
        event.register(PEEK_HIDE_UI);
        event.register(TOGGLE_LIGHT_OVERLAY);
    }

    public static boolean isBoundToMiddleMouse(KeyMapping km) {
        InputConstants.Key key = km.getKey();
        return key.getType() == InputConstants.Type.MOUSE && key.getValue() == GLFW.GLFW_MOUSE_BUTTON_MIDDLE;
    }

    /**
     * Dynamically formats the player's currently bound key or mouse button (including side buttons)
     * into a crisp compact label for HUD hints, Toasts, and GUI tooltips!
     */
    public static String shortName(KeyMapping km) {
        if (km == null || km.isUnbound()) return "";
        InputConstants.Key key = km.getKey();
        if (key.getType() == InputConstants.Type.MOUSE) {
            return switch (key.getValue()) {
                case GLFW.GLFW_MOUSE_BUTTON_LEFT -> "左键";
                case GLFW.GLFW_MOUSE_BUTTON_RIGHT -> "右键";
                case GLFW.GLFW_MOUSE_BUTTON_MIDDLE -> "中键";
                case GLFW.GLFW_MOUSE_BUTTON_4 -> "侧键1";
                case GLFW.GLFW_MOUSE_BUTTON_5 -> "侧键2";
                default -> "鼠标" + (key.getValue() + 1);
            };
        }
        return switch (key.getValue()) {
            case GLFW.GLFW_KEY_LEFT -> "←";
            case GLFW.GLFW_KEY_RIGHT -> "→";
            case GLFW.GLFW_KEY_UP -> "↑";
            case GLFW.GLFW_KEY_DOWN -> "↓";
            case GLFW.GLFW_KEY_TAB -> "Tab";
            case GLFW.GLFW_KEY_CAPS_LOCK -> "Caps";
            case GLFW.GLFW_KEY_LEFT_ALT -> "Left Alt";
            case GLFW.GLFW_KEY_RIGHT_ALT -> "Right Alt";
            case GLFW.GLFW_KEY_LEFT_CONTROL -> "Left Ctrl";
            case GLFW.GLFW_KEY_RIGHT_CONTROL -> "Right Ctrl";
            case GLFW.GLFW_KEY_LEFT_SHIFT -> "Left Shift";
            case GLFW.GLFW_KEY_RIGHT_SHIFT -> "Right Shift";
            case GLFW.GLFW_KEY_SPACE -> "Space";
            case GLFW.GLFW_KEY_ENTER -> "Enter";
            case GLFW.GLFW_KEY_KP_ENTER -> "小Enter";
            case GLFW.GLFW_KEY_KP_ADD -> "小+";
            case GLFW.GLFW_KEY_KP_SUBTRACT -> "小-";
            case GLFW.GLFW_KEY_KP_MULTIPLY -> "小*";
            case GLFW.GLFW_KEY_KP_DIVIDE -> "小/";
            case GLFW.GLFW_KEY_KP_DECIMAL -> "小.";
            case GLFW.GLFW_KEY_KP_0 -> "小0";
            case GLFW.GLFW_KEY_KP_1 -> "小1";
            case GLFW.GLFW_KEY_KP_2 -> "小2";
            case GLFW.GLFW_KEY_KP_3 -> "小3";
            case GLFW.GLFW_KEY_KP_4 -> "小4";
            case GLFW.GLFW_KEY_KP_5 -> "小5";
            case GLFW.GLFW_KEY_KP_6 -> "小6";
            case GLFW.GLFW_KEY_KP_7 -> "小7";
            case GLFW.GLFW_KEY_KP_8 -> "小8";
            case GLFW.GLFW_KEY_KP_9 -> "小9";
            default -> {
                String raw = km.getTranslatedKeyMessage().getString();
                if (raw.length() > 12) yield raw.substring(0, 12);
                yield raw;
            }
        };
    }

    public static String shortNameOr(KeyMapping km, String fallback) {
        String s = shortName(km);
        return s.isEmpty() ? fallback : s;
    }
}
