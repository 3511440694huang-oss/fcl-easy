package com.easytouch;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.inventory.CraftingResultInventory;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.CraftingResultSlot;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;

/**
 * 长按合成结果槽 → 渐加速连续合成。
 *
 * <p>由 {@code MouseMixin} 在 {@code Mouse.onMouseButton} HEAD 接管左键：
 * <ul>
 *   <li>按下：光标为空、命中结果槽、结果非空时取消原版点击并调用 {@link #beginPress}，
 *       记录界面/槽位/按下时间，等待 300ms；</li>
 *   <li>300ms 内松开：调用 {@link #endPress} 补发一次 PICKUP，相当于普通点击；</li>
 *   <li>按住 ≥300ms：{@link #tick()} 在到点时对结果槽发一次 QUICK_MOVE，
 *       间隔由 {@link SpeedCurve} 从 400ms 渐降到 100ms；</li>
 *   <li>松开、换屏、关界面、结果槽为空或光标不为空时复位。</li>
 * </ul>
 * 只依赖鼠标左键与客户端 tick，不使用 Shift/Ctrl/Alt 等键盘按键，触屏模拟的鼠标点击同样走这里。
 */
public final class CraftTask {
    private static HandledScreen<?> trackedScreen;
    private static int slotIndex = -1;
    private static long pressStartNanos;
    private static long nextActionNanos;
    /** 结果槽/光标进入不可合成状态的起点；超过 1 秒就结束本次按下，防止松开事件丢失后状态挂死 */
    private static long blockedSinceNanos = -1L;

    private CraftTask() {
    }

    /**
     * 是否为「有合成结果」的槽位：
     * 背包 2×2、工作台、切石机以及大多数模组合成站的输出槽底层都是
     * {@link CraftingResultInventory} 或 {@link CraftingResultSlot}。
     * 熔炉、高炉、烟熏炉的输出槽不是，因此不会被长按合成接管。
     */
    public static boolean isResultSlot(Slot slot) {
        return slot != null && (slot.inventory instanceof CraftingResultInventory || slot instanceof CraftingResultSlot);
    }

    /** 当前是否正处于一次被接管的长按/短按流程中。 */
    public static boolean isPressing() {
        return trackedScreen != null;
    }

    /**
     * 记录一次按在结果槽上的左键按下；返回 false 表示不接管（交给原版处理）。
     * 调用方（MouseMixin）已做窗口、界面与按钮判断，这里再做一次完整校验。
     */
    public static boolean beginPress(HandledScreen<?> screen, int index) {
        if (trackedScreen != null) return false;
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.player == null || client.interactionManager == null || screen == null) return false;
        ScreenHandler handler = screen.getScreenHandler();
        if (handler == null || index < 0 || index >= handler.slots.size()) return false;
        Slot slot = handler.getSlot(index);
        if (!isResultSlot(slot) || slot.getStack().isEmpty() || !handler.getCursorStack().isEmpty()) return false;

        trackedScreen = screen;
        slotIndex = index;
        pressStartNanos = System.nanoTime();
        nextActionNanos = pressStartNanos + SpeedCurve.HOLD_DELAY_MS * 1_000_000L;
        blockedSinceNanos = -1L;
        return true;
    }

    /**
     * 左键松开。返回 true 表示这次松开属于本模组接管的那次按下，调用方必须取消原版事件，
     * 不能让原版再对结果槽点一次。300ms 内的短按在这里补发一次 PICKUP（普通拿取）。
     */
    public static boolean endPress() {
        if (trackedScreen == null) return false;
        long heldNanos = System.nanoTime() - pressStartNanos;
        HandledScreen<?> screen = trackedScreen;
        int index = slotIndex;
        reset();

        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null) return true;
        if (heldNanos >= SpeedCurve.HOLD_DELAY_MS * 1_000_000L) {
            // 已经进入长按循环，松开后不再补点；本次松开事件必须消费掉。
            return true;
        }
        // 短按：按普通左键点一下结果槽处理。
        if (client.player == null || client.interactionManager == null || client.currentScreen != screen) return true;
        ScreenHandler handler = screen.getScreenHandler();
        if (handler == null || index < 0 || index >= handler.slots.size()) return true;
        Slot slot = handler.getSlot(index);
        if (!isResultSlot(slot) || slot.getStack().isEmpty() || !handler.getCursorStack().isEmpty()) return true;
        client.interactionManager.clickSlot(handler.syncId, index, 0, SlotActionType.PICKUP, client.player);
        return true;
    }

    /** 客户端 tick 调用（MinecraftClientMixin 注入 MinecraftClient.tick TAIL）。 */
    public static void tick() {
        if (trackedScreen == null) return;
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.player == null || client.interactionManager == null
                || client.currentScreen != trackedScreen) {
            reset();
            return;
        }
        ScreenHandler handler = trackedScreen.getScreenHandler();
        if (handler == null || slotIndex < 0 || slotIndex >= handler.slots.size()) {
            reset();
            return;
        }
        Slot slot = handler.getSlot(slotIndex);
        if (!isResultSlot(slot)) {
            reset();
            return;
        }
        long now = System.nanoTime();
        if (slot.getStack().isEmpty() || !handler.getCursorStack().isEmpty()) {
            // 结果槽暂时为空（材料用完 / 背包满 / 服务器同步的瞬态）或光标状态变化：
            // 先不点，但保留一小会儿长按状态，避免网络稍慢时结果槽一瞬为空就把整次
            // 长按提前结束。超过 1 秒仍不可合成才复位，防止松开事件丢失后一直挂着。
            if (blockedSinceNanos < 0L) {
                blockedSinceNanos = now;
            } else if (now - blockedSinceNanos > 1_000_000_000L) {
                reset();
            }
            return;
        }
        blockedSinceNanos = -1L;
        long heldNanos = now - pressStartNanos;
        if (heldNanos < SpeedCurve.HOLD_DELAY_MS * 1_000_000L) return;
        if (now < nextActionNanos) return;

        client.interactionManager.clickSlot(handler.syncId, slotIndex, 0, SlotActionType.QUICK_MOVE, client.player);
        long intervalNanos = SpeedCurve.intervalMs(heldNanos / 1_000_000L) * 1_000_000L;
        nextActionNanos = now + intervalNanos;
    }

    /**
     * 立即结束当前长按状态，不补发点击。用于界面已处理其他点击（例如点「整理」）或
     * 收到一次新的左键按下时：后者意味着上一次松开事件没有到达，先复位避免旧状态继续生效。
     */
    public static void cancel() {
        reset();
    }

    private static void reset() {
        trackedScreen = null;
        slotIndex = -1;
        pressStartNanos = 0L;
        nextActionNanos = 0L;
        blockedSinceNanos = -1L;
    }
}
