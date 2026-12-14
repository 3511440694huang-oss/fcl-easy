package com.easytouch;

import net.minecraft.screen.slot.Slot;

/**
 * HandledScreenMixin 注入到每个 HandledScreen 上的访问接口。
 * MouseMixin 通过它复用原版 private getSlotAt 以及「整理」按钮的矩形判定。
 */
public interface EasyScreenAccess {
    /** 原版 HandledScreen.getSlotAt(double,double) 的代理（GUI 缩放坐标）。 */
    Slot easytouch$getSlotAt(double mouseX, double mouseY);

    /** 当前界面是否应该显示并可点击「整理」按钮。 */
    boolean easytouch$hasSortButton();

    /** GUI 坐标是否落在「整理」按钮矩形内（与绘制使用同一份几何）。 */
    boolean easytouch$isOverSortButton(double mouseX, double mouseY);
}
