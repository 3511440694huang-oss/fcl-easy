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

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * 「整理按钮」：总是整理玩家主背包（槽位 index 9..35，不含快捷栏/装备），
 * 只有真实存储容器界面（箱子/木桶、潜影盒、发射器/投掷器、漏斗）才额外整理容器槽位。
 * 熔炉、切石机、工作台、铁砧等界面只整理玩家主背包，绝不触碰输入/输出等功能槽。
 *
 * <p>只移动整组，不拆分、不合并；所有移动都用原版槽位点击（PICKUP）完成，单机/多人可用。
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

        sortRegion(client, handler, playerSlots);
        if (sortContainer) {
            sortRegion(client, handler, containerSlots);
        }
    }

    private static void sortRegion(MinecraftClient client, ScreenHandler handler, List<Integer> indices) {
        int n = indices.size();
        if (n <= 1) return;

        // 快照：只按物品注册 ID 排序；稳定排序保证同类物品保持原顺序，
        // 这样交换时永远不会出现「同种物品互换」导致被合并的情况。
        List<ItemStack> original = new ArrayList<>(n);
        for (int index : indices) {
            original.add(handler.getSlot(index).getStack().copy());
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
        nonEmpty.sort(Comparator.comparing(id -> Registries.ITEM.getId(original.get(id).getItem()).toString()));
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
            if (a.getItem() == b.getItem()) return; // 不应该发生；宁可不换也不要合并
            click(client, handler, slotA);
            click(client, handler, slotB);
            click(client, handler, slotA);
        }
    }

    private static void click(MinecraftClient client, ScreenHandler handler, int slotIndex) {
        client.interactionManager.clickSlot(handler.syncId, slotIndex, 0, SlotActionType.PICKUP, client.player);
    }
}
