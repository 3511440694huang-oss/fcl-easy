package com.easytouch;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.Generic3x3ContainerScreen;
import net.minecraft.client.gui.screen.ingame.GenericContainerScreen;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.gui.screen.ingame.HopperScreen;
import net.minecraft.client.gui.screen.ingame.ShulkerBoxScreen;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.screen.ScreenHandler;
import net.minecraft.screen.slot.Slot;
import net.minecraft.screen.slot.SlotActionType;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;

import java.util.ArrayList;
import java.util.List;

/**
 * 「整理按钮」：先合并未满堆叠，再排序。
 *
 * <p>整理范围：总是整理玩家主背包（槽位 index 9..35，不含快捷栏/装备/副手），
 * 只有真实存储容器界面（箱子/木桶、潜影盒、发射器/投掷器、漏斗）才额外整理容器槽位。
 * 熔炉、切石机、工作台、铁砧等界面只整理玩家主背包，绝不触碰输入/输出等功能槽。
 * 玩家主背包与容器是两个独立区域：各自合并、各自排序，物品不会在两个区域之间移动。
 *
 * <p>合并：同一区域内，物品与组件都相同（{@link ItemStack#areItemsAndComponentsEqual}，
 * 含附魔、药水、潜影盒内容等全部组件）且未满的堆叠两两合并。
 * 每次合并只用原版左键 PICKUP：拿起来源堆 → 点目标堆 → 光标仍有剩余就点回来源槽。
 * 光标在整理开始前已确认为空，每一步后都检查/清空光标，不会拆分、丢物品、复制物品，
 * 也不会把不同组件的物品合并。单机/多人服务器都走原版槽位点击校验。
 *
 * <p>排序：按物品注册 ID 稳定排序，只交换整组；同物品同组件不互换（否则会被原版点击合并）。
 * 全部移动都使用 {@link SlotActionType#PICKUP}，不依赖键盘修饰键。
 */
public final class SortHelper {
    private SortHelper() {
    }

    /** 是否为「真实存储容器」界面：只有这些界面会整理非玩家背包的容器槽位。 */
    public static boolean isStorageScreen(HandledScreen<?> screen) {
        return screen instanceof GenericContainerScreen
                || screen instanceof ShulkerBoxScreen
                || screen instanceof Generic3x3ContainerScreen
                || screen instanceof HopperScreen;
    }

    public static void sort(HandledScreen<?> screen) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null || client.player == null || client.interactionManager == null || screen == null) return;
        PlayerEntity player = client.player;
        ScreenHandler handler = screen.getScreenHandler();
        if (handler == null) return;

        if (!handler.getCursorStack().isEmpty()) {
            // 光标上有物品时保留原提示，不整理。
            player.sendMessage(Text.literal("先把鼠标上的物品放下，再点整理"), true);
            return;
        }

        boolean sortContainer = isStorageScreen(screen);
        List<Integer> containerSlots = new ArrayList<>();
        List<Integer> playerSlots = new ArrayList<>();
        for (int i = 0; i < handler.slots.size(); i++) {
            Slot slot = handler.slots.get(i);
            if (slot.inventory == player.getInventory()) {
                int index = slot.getIndex();
                if (index >= 9 && index < 36) {
                    playerSlots.add(i);
                }
            } else if (sortContainer) {
                containerSlots.add(i);
            }
        }

        // 两个区域分别「先合并、再排序」；区域之间不搬运物品。
        mergeAndSortRegion(client, handler, playerSlots);
        if (sortContainer) {
            mergeAndSortRegion(client, handler, containerSlots);
        }
    }

    private static void mergeAndSortRegion(MinecraftClient client, ScreenHandler handler, List<Integer> indices) {
        if (indices.size() <= 1) return;
        if (!handler.getCursorStack().isEmpty()) return;
        if (!mergeRegion(client, handler, indices)) return;
        // 兜底：只有光标为空才继续排序，绝不带着光标物品去点别的槽位。
        if (!handler.getCursorStack().isEmpty()) return;
        sortRegion(client, handler, indices);
    }

    /**
     * 把同一区域内「物品 + 组件」完全相同的未满堆叠合并成满堆叠。
     *
     * <p>每次成功配对都会让「未满且非空的堆叠」数量至少减少 1，所以最多 n-1 轮；
     * 若某一轮没有按预期合并（例如模组槽位/服务端拒绝了这次点击），立即停止本区域操作，
     * 避免死循环或继续做无法预判的点击。
     */
    private static boolean mergeRegion(MinecraftClient client, ScreenHandler handler, List<Integer> indices) {
        int n = indices.size();
        if (n <= 1) return true;

        // 每次成功合并都至少减少一个未满堆叠，n 轮足够；循环上限同时是防死循环兜底。
        for (int round = 0; round < n; round++) {
            if (!handler.getCursorStack().isEmpty()) return false;

            // 找一对：position i 作目标（未满），position j > i 作来源（未满、同物品同组件）。
            int targetPos = -1;
            int sourcePos = -1;
            scan:
            for (int i = 0; i < n; i++) {
                Slot targetSlot = handler.getSlot(indices.get(i));
                ItemStack targetStack = targetSlot.getStack();
                if (targetStack.isEmpty()) continue;
                int targetCapacity = capacity(targetSlot, targetStack);
                if (targetStack.getCount() >= targetCapacity) continue;

                for (int j = i + 1; j < n; j++) {
                    Slot sourceSlot = handler.getSlot(indices.get(j));
                    ItemStack sourceStack = sourceSlot.getStack();
                    if (sourceStack.isEmpty()) continue;
                    int sourceCapacity = capacity(sourceSlot, sourceStack);
                    if (sourceStack.getCount() >= sourceCapacity) continue;
                    if (!isSameStack(targetStack, sourceStack)) continue;
                    targetPos = i;
                    sourcePos = j;
                    break scan;
                }
            }
            if (targetPos < 0) return true; // 没有可合并的未满堆叠了

            int targetSlotIndex = indices.get(targetPos);
            int sourceSlotIndex = indices.get(sourcePos);
            Slot targetSlot = handler.getSlot(targetSlotIndex);
            ItemStack targetBefore = targetSlot.getStack().copy();
            int targetCountBefore = targetBefore.getCount();
            int sourceCountBefore = handler.getSlot(sourceSlotIndex).getStack().getCount();
            int totalBefore = targetCountBefore + sourceCountBefore;
            int expectedTargetCount = Math.min(capacity(targetSlot, targetBefore), totalBefore);
            int expectedSourceCount = totalBefore - expectedTargetCount;

            click(client, handler, sourceSlotIndex); // 1) 拿起来源整组
            click(client, handler, targetSlotIndex); // 2) 点目标：同物品同组件会尽量并入
            if (!handler.getCursorStack().isEmpty()) {
                click(client, handler, sourceSlotIndex); // 3) 光标剩余原路放回已空的来源槽
            }
            if (!handler.getCursorStack().isEmpty()) return false; // 兜底：不让光标带物品继续操作

            ItemStack targetAfter = handler.getSlot(targetSlotIndex).getStack();
            ItemStack sourceAfter = handler.getSlot(sourceSlotIndex).getStack();
            // 目标必须仍是原物品/组件，目标+来源的数量必须与点击前一致（总数守恒、不丢不复制）；
            // 任何一项不符就立即停止合并并跳过本区域排序，宁可少整理也不冒险。
            if (targetAfter.isEmpty()
                    || !isSameStack(targetBefore, targetAfter)
                    || targetAfter.getCount() != expectedTargetCount
                    || sourceAfter.getCount() != expectedSourceCount
                    || (!sourceAfter.isEmpty() && !isSameStack(targetBefore, sourceAfter))) {
                return false;
            }
        }
        return true;
    }

    /** 一个槽位对指定堆叠的实际容量：物品最大堆叠数与槽位限制取小。 */
    private static int capacity(Slot slot, ItemStack stack) {
        return Math.min(stack.getMaxCount(), slot.getMaxItemCount(stack));
    }

    private static void sortRegion(MinecraftClient client, ScreenHandler handler, List<Integer> indices) {
        int n = indices.size();
        if (n <= 1) return;
        if (!handler.getCursorStack().isEmpty()) return;

        // 快照：只按物品注册 ID 排序；稳定排序保证同类物品保持原顺序，
        // 这样交换时不会出现「同物品同组件互换」导致被合并的情况。
        // v1.3：预取 Identifier 并按 namespace/path 比较，避免每次比较都 toString() 分配。
        List<ItemStack> original = new ArrayList<>(n);
        List<Identifier> ids = new ArrayList<>(n);
        for (int index : indices) {
            ItemStack stack = handler.getSlot(index).getStack().copy();
            original.add(stack);
            ids.add(stack.isEmpty() ? null : Registries.ITEM.getId(stack.getItem()));
        }
        List<Integer> nonEmpty = new ArrayList<>();
        List<Integer> empty = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            if (original.get(i).isEmpty()) {
                empty.add(i);
            } else {
                nonEmpty.add(i);
            }
        }
        nonEmpty.sort((a, b) -> {
            Identifier ia = ids.get(a);
            Identifier ib = ids.get(b);
            int cmp = ia.getNamespace().compareTo(ib.getNamespace());
            return cmp != 0 ? cmp : ia.getPath().compareTo(ib.getPath());
        });
        List<Integer> order = new ArrayList<>(n);
        order.addAll(nonEmpty);
        order.addAll(empty);

        // cur[p] = 当前占据第 p 个位置的原始堆编号；目标排列是 order。
        int[] cur = new int[n];
        for (int i = 0; i < n; i++) cur[i] = i;

        for (int p = 0; p < n; p++) {
            int want = order.get(p);
            if (cur[p] == want) continue;
            int q = -1;
            for (int k = p + 1; k < n; k++) {
                if (cur[k] == want) {
                    q = k;
                    break;
                }
            }
            if (q < 0) continue;
            ItemStack a = original.get(cur[p]);
            ItemStack b = original.get(want);
            swap(client, handler, indices.get(p), indices.get(q), a, b);
            int tmp = cur[p];
            cur[p] = cur[q];
            cur[q] = tmp;
        }
    }

    private static void swap(MinecraftClient client, ScreenHandler handler, int slotA, int slotB, ItemStack a, ItemStack b) {
        if (!handler.getCursorStack().isEmpty()) return;
        boolean aEmpty = a.isEmpty();
        boolean bEmpty = b.isEmpty();
        if (aEmpty && bEmpty) return;
        if (aEmpty) {
            click(client, handler, slotB);
            click(client, handler, slotA);
        } else if (bEmpty) {
            click(client, handler, slotA);
            click(client, handler, slotB);
        } else {
            // 同物品且同组件时，原版二次点击会合并而不是交换；跳过，避免破坏已合并好的堆叠。
            // 同物品但组件不同则允许交换（原版不会把它们合并）。
            if (isSameStack(a, b)) return;
            click(client, handler, slotA);
            click(client, handler, slotB);
            click(client, handler, slotA);
        }
    }

    private static void click(MinecraftClient client, ScreenHandler handler, int slotIndex) {
        client.interactionManager.clickSlot(handler.syncId, slotIndex, 0, SlotActionType.PICKUP, client.player);
    }

    /**
     * 组件感知的「同一物品」判断。集中在一处，保证合并、排序交换、预期校验用的是同一个标准
     * （1.21.11 Yarn：{@link ItemStack#areItemsAndComponentsEqual(ItemStack, ItemStack)}，
     * 同时比较 item 与非默认组件；空堆叠不能视为可合并）。
     */
    private static boolean isSameStack(ItemStack a, ItemStack b) {
        return a != null && b != null && !a.isEmpty() && !b.isEmpty()
                && ItemStack.areItemsAndComponentsEqual(a, b);
    }
}
