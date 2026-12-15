package com.easytouch;

import net.minecraft.client.font.TextRenderer;
import net.minecraft.text.Text;

/** 触屏按钮的尺寸与布局常量（全部按 GUI 像素）。 */
public final class TouchUi {
    private TouchUi() {
    }

    /** v1.3：「整理」文本宽度缓存，避免每帧排版；默认字体下为常量。 */
    private static int labelWidth = -1;

    /** 返回「整理」按钮文本宽度，首次调用后缓存。 */
    public static int labelWidth(TextRenderer font) {
        int w = labelWidth;
        if (w < 0) {
            w = font.getWidth(SORT_LABEL);
            labelWidth = w;
        }
        return w;
    }

    /** 按钮高度。16 像素可以放进 GUI 顶部标题栏。 */
    public static final int BTN_H = 16;
    /** 「整理」按钮宽度：比 v1.8 的 56 小，但仍能放下两个汉字并方便点中。 */
    public static final int SORT_W = 40;
    /** 按钮与 GUI 右边缘的间距。 */
    public static final int MARGIN_RIGHT = 4;
    /** 按钮与 GUI 下边缘 / 上边缘的间距。 */
    public static final int MARGIN_BOTTOM = 6;
    /** 屏幕四周至少保留的边距，保证按钮不会被窗口裁掉。 */
    public static final int SCREEN_MARGIN = 2;
    /** 「整理」按钮文字。常量复用，避免每帧绘制时 Text.literal 的临时分配。 */
    public static final Text SORT_LABEL = Text.literal("整理");
}
