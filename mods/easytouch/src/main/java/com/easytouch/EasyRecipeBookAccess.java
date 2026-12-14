package com.easytouch;

/**
 * RecipeBookScreenMixin 注入的访问接口。
 * 窄屏（screen.width &lt; 379 GUI 像素）且配方书打开时，原版 RecipeBookScreen.render
 * 不会调用 HandledScreen.renderMain，而是由配方书整屏接管；此时本模组也不显示「整理」按钮，
 * 避免出现「看不见但能点」的按钮区域。
 */
public interface EasyRecipeBookAccess {
    boolean easytouch$isNarrowRecipeBookOpen();
}
