package com.easytouch.mixin;

import com.easytouch.CraftTask;
import com.easytouch.EasyScreenAccess;
import com.easytouch.SortHelper;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.Mouse;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.input.MouseInput;
import net.minecraft.client.util.Window;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.Slot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 统一接管物理鼠标与触屏模拟出来的鼠标左键（1.21.11 里两者最终都进
 * {@code Mouse.onMouseButton(long, MouseInput, int action)}；action 1=按下、0=松开）。
 *
 * <p>原版 {@code HandledScreen.mouseClicked / mouseReleased} 会被 RecipeBookScreen、REI 等
 * 覆盖路径抢先处理，而 {@code Mouse.onMouseButton} 在它们之前，因此在这里做：
 * <ul>
 *   <li>按下时先命中「整理」按钮 → 整理并取消事件；</li>
 *   <li>否则命中合成结果槽且光标为空 → 交给 {@link CraftTask} 做「短按=拿一次 / 长按=渐加速合成」，取消原版点击；</li>
 *   <li>松开时若是被接管的那次按下 → 取消原版松开，防止原版再点一次。</li>
 * </ul>
 * 不读取 Shift/Ctrl 等键盘状态。
 */
@Mixin(Mouse.class)
public abstract class MouseMixin {

    @Inject(method = "onMouseButton", at = @At("HEAD"), cancellable = true)
    private void easytouch$onMouseButton(long window, MouseInput mouseInput, int action, CallbackInfo ci) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null) return;
        if (mouseInput.button() != 0) return; // 只接管鼠标左键，右键原样交给原版

        Window win = client.getWindow();
        if (win == null || window != win.getHandle()) return;

        if (action == 0) {
            // 松开：结束长按/完成短按；被接管的那次按下必须消费掉松开事件。
            if (CraftTask.endPress()) ci.cancel();
            return;
        }
        if (action != 1) return;
        // 仍处在长按状态却收到新的左键按下：说明上一次松开事件丢失（例如切屏/触屏异常）。
        // 先复位旧状态；新的按下按正常流程重新判定，避免旧长按状态继续在 tick 中触发合成点击。
        if (CraftTask.isPressing()) {
            CraftTask.cancel();
        }
        if (client.getOverlay() != null) return;

        Screen screen = client.currentScreen;
        if (!(screen instanceof HandledScreen<?> handled)) return;

        // 注意：1.21.11 的 Mouse.getX()/getY() 是窗口像素坐标（未缩放），
        // 与 onMouseButton 内部构造 Click 时一样用 getScaledX/getScaledY 才拿到 GUI 坐标。
        double mouseX = client.mouse.getScaledX(win);
        double mouseY = client.mouse.getScaledY(win);
        EasyScreenAccess access = (EasyScreenAccess) screen;

        // 1) 「整理」按钮优先于槽位点击。
        if (access.easytouch$hasSortButton() && access.easytouch$isOverSortButton(mouseX, mouseY)) {
            CraftTask.cancel(); // 整理期间不保留任何长按合成状态
            try {
                SortHelper.sort(handled);
            } catch (Throwable t) {
                // v1.3：整理失败不能把异常抛进原版点击链；给玩家一句可理解的提示。
                System.err.println("[easytouch] sort failed: " + t);
                if (client.player != null) {
                    client.player.sendMessage(
                        net.minecraft.text.Text.literal("整理失败，请再点一次"), true
                    );
                }
            }
            ci.cancel();
            return;
        }

        // 2) 结果槽长按 / 短按。
        if (client.player == null || client.interactionManager == null) return;
        ScreenHandler handler = handled.getScreenHandler();
        if (handler == null || !handler.getCursorStack().isEmpty()) return;
        Slot slot = access.easytouch$getSlotAt(mouseX, mouseY);
        if (slot == null || !CraftTask.isResultSlot(slot) || slot.getStack().isEmpty()) return;
        int slotIndex = handler.slots.indexOf(slot);
        if (slotIndex < 0) return;
        if (CraftTask.beginPress(handled, slotIndex)) {
            ci.cancel();
        }
    }
}
