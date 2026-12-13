package org.lts.litematicaplus.gui;

public final class Theme {
    public static final int BACKGROUND = 0xE614171C;
    public static final int HUD_BACKGROUND = 0xD814171C;
    public static final int HEADER = 0xF01C2028;
    public static final int MENU_BACKGROUND = 0xFF14171C;
    public static final int MENU_PANEL = 0xFF1C2028;
    public static final int MENU_CONTROL = 0xFF252B36;
    public static final int MENU_HOVER = 0xFF313947;
    public static final int MENU_BORDER = 0xFF3A4352;
    public static final int MENU_ACCENT = 0xFF4DA3FF;
    public static final int MENU_ACCENT_HOVER = 0xFF70B8FF;
    public static final int MENU_ACCENT_INK = 0xFF0E141C;
    public static final int MENU_ACCENT_FILL = 0x334DA3FF;
    public static final int TOGGLE_ON_BG = 0xFF1B4532;
    public static final int TOGGLE_ON_BORDER = 0xFF3DD68C;
    public static final int TOGGLE_OFF_BG = 0xFF1B1F27;
    public static final int TOGGLE_OFF_BORDER = 0xFF3A4352;
    public static final int SIDEBAR = 0x80101318;
    public static final int SURFACE = 0x7014171C;
    public static final int SURFACE_RAISED = 0xDC1C2028;
    public static final int SURFACE_HOVER = 0x2AFFFFFF;
    public static final int SURFACE_SELECTED = 0xD8213248;
    public static final int BORDER = 0x489CB4D4;
    public static final int BORDER_STRONG = 0xFF6B7A90;
    public static final int DIVIDER = 0x28FFFFFF;
    public static final int TRACK = 0xFF111419;
    public static final int CHIP = 0x801C2028;
    public static final int SLOT = 0xFF8B8B8B;
    public static final int SLOT_BORDER = 0xFF373737;
    public static final int ACCENT = 0xFF5EB1FF;
    public static final int ACCENT_DARK = 0xFF3B82D6;
    public static final int ACCENT_HOVER = 0xFF8CC8FF;
    public static final int ACCENT_TEXT = 0xFFFFFFFF;
    public static final int AMBER = 0xFFFFAA00;
    public static final int TEXT_BRIGHT = 0xFFF3F6FA;
    public static final int TEXT = 0xFFD4DBE5;
    public static final int TEXT_DIM = 0xFF939FAE;
    public static final int TEXT_DISABLED = 0xFF626C7A;
    public static final int SUCCESS = 0xFF55FF88;
    public static final int DANGER = 0xFFFF6464;
    public static final int DANGER_DARK = 0x45FF5555;
    public static final int WARNING = 0xFFFFB84D;
    public static final int FOCUS = 0xFFFFFFFF;
    public static final int SEPARATOR_DARK = 0xBF000000;
    public static final int SEPARATOR_LIGHT = 0x26FFFFFF;

    public static final int HEADER_HEIGHT = 30;
    public static final int SIDEBAR_WIDTH = 112;
    public static final int PADDING = 12;
    public static final int GAP = 6;
    public static final int CONTROL_HEIGHT = 20;
    public static final int ROW_HEIGHT = 22;

    private Theme() {
    }

    public static int alpha(int color, int alpha) {
        return (alpha & 0xFF) << 24 | color & 0xFFFFFF;
    }
}
