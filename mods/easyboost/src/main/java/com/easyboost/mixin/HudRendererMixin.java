package com.easyboost.mixin;

import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ChatScreen;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.screen.SleepingChatScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

/**
 * v1.13：Xaero 小地图的 HudRenderer.render 在原版打开任意界面时仍会执行一整套
 * pushbox/preset/module 预处理，之后 MinimapRenderer 才按 hide_minimap_under_screen
 * 决定是否真正绘制。本 Mixin 在这些界面打开时直接取消整段 HUD 渲染。
 *
 * <p>为了不改变可见功能，取消前做三个判断：
 * <ul>
 *   <li>聊天界面（ChatScreen/SleepingChatScreen）不取消；</li>
 *   <li>Xaero 自己的界面（实现 xaero.lib.client.gui.IScreenBase）不取消——
 *       Xaero 在这些界面里按设计仍会显示小地图；</li>
 *   <li>尊重 Xaero 的 hide_minimap_under_screen 开关；用户关掉它时原版会在
 *       背包等界面继续显示小地图，本 Mixin 不干预。</li>
 * </ul>
 * 配置读取全部反射完成并缓存，Xaero 缺失/更新改名时 fail-soft（不取消、不崩溃）。
 * 本 injection 设置 require=0，目标方法变化时只记录警告，不影响游戏启动。
 */
@Mixin(targets = "xaero.hud.render.HudRenderer", remap = false)
public abstract class HudRendererMixin {

    @Unique private static boolean easyboost$probeDone;
    @Unique private static Class<?> easyboost$screenBase;
    @Unique private static boolean easyboost$configErrorLogged;
    @Unique private static Screen easyboost$cachedScreen;
    @Unique private static boolean easyboost$cachedHideUnderScreen = true;

    @Inject(method = "render", at = @At("HEAD"), cancellable = true, require = 0, remap = false)
    private void easyboost$skipWhenScreenOpen(CallbackInfo ci) {
        MinecraftClient client = MinecraftClient.getInstance();
        if (client == null) return;
        Screen screen = client.currentScreen;
        if (screen == null) {
            // 清掉缓存，避免静态字段一直持有已关闭的界面
            easyboost$cachedScreen = null;
            return;
        }
        if (screen instanceof ChatScreen) return;
        if (screen instanceof SleepingChatScreen) return;
        if (easyboost$isXaeroScreen(screen)) return;
        if (!easyboost$hideUnderScreen(screen)) return;
        ci.cancel();
    }

    /** Xaero 自己的界面实现 xaero.lib.client.gui.IScreenBase，原版在这些界面仍显示小地图。 */
    @Unique
    private static boolean easyboost$isXaeroScreen(Screen screen) {
        if (!easyboost$probeDone) {
            easyboost$probeDone = true;
            try {
                easyboost$screenBase = Class.forName("xaero.lib.client.gui.IScreenBase");
            } catch (Throwable ignored) {
                easyboost$screenBase = null;
            }
        }
        return easyboost$screenBase != null && easyboost$screenBase.isInstance(screen);
    }

    /** 读取 Xaero 的 hide_minimap_under_screen；同一界面只读一次，换界面再读。 */
    @Unique
    private static boolean easyboost$hideUnderScreen(Screen screen) {
        if (screen == easyboost$cachedScreen) return easyboost$cachedHideUnderScreen;
        boolean hide;
        try {
            Class<?> hudModClass = Class.forName("xaero.common.HudMod");
            Field instanceField = hudModClass.getField("INSTANCE");
            Object hudMod = instanceField.get(null);
            hide = true;
            if (hudMod != null) {
                Object channel = hudMod.getClass().getMethod("getHudConfigs").invoke(hudMod);
                Object manager = channel.getClass().getMethod("getClientConfigManager").invoke(channel);
                Class<?> optionClass = Class.forName("xaero.lib.common.config.option.ConfigOption");
                Object hideOption = Class.forName("xaero.hud.minimap.common.config.option.MinimapProfiledConfigOptions")
                        .getField("HIDE_UNDER_SCREEN").get(null);
                Method getEffective = manager.getClass().getMethod("getEffective", optionClass);
                Object value = getEffective.invoke(manager, hideOption);
                if (value instanceof Boolean) {
                    hide = (Boolean) value;
                }
            }
        } catch (Throwable t) {
            if (!easyboost$configErrorLogged) {
                easyboost$configErrorLogged = true;
                System.err.println("[easyboost] cannot read Xaero hide_minimap_under_screen, keeping HUD: " + t);
            }
            hide = true;
        }
        easyboost$cachedScreen = screen;
        easyboost$cachedHideUnderScreen = hide;
        return hide;
    }
}
