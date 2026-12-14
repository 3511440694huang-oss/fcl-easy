package com.easytouch.mixin;

import com.easytouch.EasyRecipeBookAccess;
import net.minecraft.client.gui.screen.ingame.RecipeBookScreen;
import net.minecraft.client.gui.screen.recipebook.RecipeBookWidget;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/**
 * 只读暴露 RecipeBookScreen 的窄屏状态，用于隐藏「整理」按钮：
 * 窄屏（width &lt; 379 GUI 像素）且配方书打开时，原版 render 不调用
 * HandledScreen.renderMain，而是由配方书整屏接管，本模组此时不显示按钮。
 * 两个字段都声明在 RecipeBookScreen 自己身上，不是父类成员。
 */
@Mixin(RecipeBookScreen.class)
public abstract class RecipeBookScreenMixin implements EasyRecipeBookAccess {

    @Shadow private boolean narrow;
    @Shadow private RecipeBookWidget<?> recipeBook;

    @Override
    public boolean easytouch$isNarrowRecipeBookOpen() {
        return this.narrow && this.recipeBook != null && this.recipeBook.isOpen();
    }
}
