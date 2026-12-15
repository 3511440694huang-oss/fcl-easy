package com.easytouch.mixin;

import com.easytouch.EasyRecipeBookAccess;
import com.easytouch.EasyScreenAccess;
import com.easytouch.TouchUi;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.font.TextRenderer;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.entity.player.PlayerInventory;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 在 HandledScreen 上绘制并暴露「整理」按钮的几何信息。
 *
 * <p>1.21.11 的 {@code InventoryScreen → RecipeBookScreen.render} 会直接调用
 * {@code HandledScreen.renderMain}（不是 {@code super.render}），而原版
 * {@code HandledScreen.render} 也只是先调 renderMain 再画光标/提示。因此注入
 * {@code renderMain} 的 TAIL 才能同时覆盖背包 2×2、工作台、切石机、箱子等所有界面；
 * 注入 {@code HandledScreen.render} 会漏掉背包与工作台。
 *
 * <p>按钮矩形计算全部集中在 {@link #easytouch$sortButtonX()} / {@link #easytouch$sortButtonY()}，
 * 绘制（本类）与鼠标命中（{@code MouseMixin} 通过 {@link EasyScreenAccess}）共用同一份逻辑。
 */
@Mixin(HandledScreen.class)
public abstract class HandledScreenMixin implements EasyScreenAccess {

    @Shadow protected int x;
    @Shadow protected int y;
    @Shadow protected int backgroundWidth;
    @Shadow protected int backgroundHeight;

    @Shadow public abstract ScreenHandler getScreenHandler();

    /** v1.3：每帧都遍历全部槽位判断「有没有玩家主背包槽」没有必要，按 ScreenHandler 缓存结果。 */
    @Unique private ScreenHandler easytouch$cachedHandler;
    @Unique private boolean easytouch$cachedHasPlayerSlots;

    /** 只打印一次渲染异常，避免异常路径每帧刷日志。 */
    @Unique private static boolean easytouch$renderErrorLogged;

    /** 原版 private 方法，暴露给 MouseMixin 复用（体在 Mixin 应用时被丢弃/重定向）。 */
    @Shadow private Slot getSlotAt(double mouseX, double mouseY) {
        throw new AssertionError();
    }

    @Override
    public Slot easytouch$getSlotAt(double mouseX, double mouseY) {
        return this.getSlotAt(mouseX, mouseY);
    }

    /**
     * 是否显示「整理」按钮：玩家存在，且当前界面里有可整理的玩家主背包槽（index 9..35）。
     * 创造模式背包没有主背包槽（只有快捷栏与物品列表），自动不显示。
     * 窄屏且配方书打开时原版用配方书整屏接管、不调用 renderMain，此时也隐藏，避免隐形按钮区域。
     */
    @Override
    public boolean easytouch$hasSortButton() {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.player == null) return false;
        Object self = this;
        if (self instanceof EasyRecipeBookAccess recipeBook && recipeBook.easytouch$isNarrowRecipeBookOpen()) {
            return false;
        }
        ScreenHandler handler = getScreenHandler();
        if (handler == null) return false;
        // 槽位集合在界面生命周期内不变，只算一次；配方书开关状态仍在上面每次检查。
        if (handler == easytouch$cachedHandler) return easytouch$cachedHasPlayerSlots;
        boolean hasPlayerSlots = false;
        PlayerInventory inventory = client.player.getInventory();
        for (Slot slot : handler.slots) {
            if (slot.inventory == inventory) {
                int index = slot.getIndex();
                if (index >= 9 && index < 36) {
                    hasPlayerSlots = true;
                    break;
                }
            }
        }
        easytouch$cachedHandler = handler;
        easytouch$cachedHasPlayerSlots = hasPlayerSlots;
        return hasPlayerSlots;
    }

    @Override
    public boolean easytouch$isOverSortButton(double mouseX, double mouseY) {
        if (!easytouch$hasSortButton()) return false;
        int bx = easytouch$sortButtonX();
        int by = easytouch$sortButtonY();
        return mouseX >= bx && mouseX < bx + TouchUi.SORT_W && mouseY >= by && mouseY < by + TouchUi.BTN_H;
    }

    /** 按钮 X：优先贴 GUI 右下，再夹到屏幕可见范围内（窗口太窄时保证不被裁掉）。 */
    @Unique
    private int easytouch$sortButtonX() {
        Screen screen = (Screen) (Object) this;
        int bx = x + backgroundWidth - TouchUi.SORT_W - TouchUi.MARGIN_RIGHT;
        int min = TouchUi.SCREEN_MARGIN;
        int max = Math.max(min, screen.width - TouchUi.SCREEN_MARGIN - TouchUi.SORT_W);
        if (bx < min) bx = min;
        if (bx > max) bx = max;
        return bx;
    }

    /**
     * 按钮 Y：优先 GUI 正下方（y + backgroundHeight + 6）；
     * 放不下改 GUI 正上方；再放不下放进 GUI 顶部栏右侧（y + 1，高 16 正好占标题栏）；
     * 最后夹到屏幕可见范围。
     */
    @Unique
    private int easytouch$sortButtonY() {
        Screen screen = (Screen) (Object) this;
        int min = TouchUi.SCREEN_MARGIN;
        int max = Math.max(min, screen.height - TouchUi.SCREEN_MARGIN - TouchUi.BTN_H);

        int below = y + backgroundHeight + TouchUi.MARGIN_BOTTOM;
        if (below >= min && below <= max) return below;

        int above = y - TouchUi.BTN_H - TouchUi.MARGIN_BOTTOM;
        if (above >= min && above <= max) return above;

        int header = y + 1;
        if (header < min) header = min;
        if (header > max) header = max;
        return header;
    }

    @Inject(method = "renderMain", at = @At("TAIL"))
    private void easytouch$renderSortButton(DrawContext context, int mouseX, int mouseY, float delta, CallbackInfo ci) {
        try {
            if (!easytouch$hasSortButton()) return;
            MinecraftClient client = MinecraftClient.getInstance();
            if (client == null) return;
            TextRenderer font = client.textRenderer;
            if (font == null) return;

            int bx = easytouch$sortButtonX();
            int by = easytouch$sortButtonY();
            int w = TouchUi.SORT_W;
            int h = TouchUi.BTN_H;
            boolean hovered = mouseX >= bx && mouseX < bx + w && mouseY >= by && mouseY < by + h;

            context.fill(bx, by, bx + w, by + h, 0xFF0B0B0B);
            context.fill(bx + 1, by + 1, bx + w - 1, by + h - 1, hovered ? 0xFF3C4043 : 0xFF28282A);
            context.fill(bx + 1, by + 1, bx + w - 1, by + 2, hovered ? 0xFF5F6368 : 0xFF3C4043);

            // 文本宽度只算一次（默认字体下「整理」宽度固定），不在每帧重复排版。
            int textWidth = TouchUi.labelWidth(font);
            int textX = bx + (w - textWidth) / 2;
            int textY = by + (h - font.fontHeight) / 2;
            context.drawTextWithShadow(font, TouchUi.SORT_LABEL, textX, textY, 0xFFE3E3E3);
        } catch (Throwable t) {
            // v1.3：按钮渲染异常绝不能拖垮整个 GUI 渲染；只记一次日志。
            if (!easytouch$renderErrorLogged) {
                easytouch$renderErrorLogged = true;
                System.err.println("[easytouch] render sort button failed: " + t);
            }
        }
    }
}
