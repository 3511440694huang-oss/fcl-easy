package com.tungsten.fcl.easy

import android.app.Activity
import android.util.Log
import android.widget.Toast
import com.tungsten.fcl.setting.Accounts
import com.tungsten.fcl.setting.ConfigHolder
import com.tungsten.fcl.setting.Profiles
import com.tungsten.fcl.ui.version.Versions

/**
 * 一键启动。
 *
 * 这里不重写启动逻辑，而是复用 FCL 自己的 [Versions.launch]：
 * 它已经包含了「缺文件自动补」「账户检查」「mod 冲突提示」等完整流程，
 * 我们只负责保证前置条件齐备，并把错误翻译成中文人话。
 */
object EasyLauncher {

    private const val TAG = "EasyLauncher"

    /**
     * 启动前自检。
     * @return null 表示可以启动；否则返回一句中文原因
     */
    fun preflight(): String? {
        // v1.13：配置没初始化时给出明确可操作的提示；以前只会落到下面 Profiles 的
        // catch 分支里反复显示「还没准备好」，用户不知道为什么、也不知道怎么办。
        if (!ConfigHolder.isInit()) {
            return "启动器配置没准备好，请彻底关闭应用后重新打开；还不行的话把 FCL/log/fcl.log 发给群主"
        }
        if (!EasyPaths.instanceDir.isDirectory) {
            return "游戏文件还没准备好，请返回首页等它准备完"
        }
        if (Accounts.getAccounts().isEmpty()) {
            return "还没有游戏账户，请返回首页重新准备"
        }
        val selected = Accounts.getSelectedAccount()
        if (selected == null) {
            return "没有选中游戏账户，请返回首页重新准备"
        }
        if (!EasyBootstrap.isValidUsername(selected.username)) {
            return "名字不合法（只能用英文、数字、下划线，3-16 位），请回首页重新起名"
        }
        val profile = try {
            Profiles.getSelectedProfile()
        } catch (e: Throwable) {
            Log.e(TAG, "取配置失败", e)
            return "启动器还没准备好，请稍后再试"
        }
        if (!profile.repository.isLoaded) {
            return "正在读取游戏版本，请等几秒再点"
        }
        if (!profile.repository.hasVersion(EasyContract.TARGET_VERSION)) {
            return "找不到游戏版本，请返回首页重新准备"
        }
        return null
    }

    /**
     * 真正启动。调用前必须先过 [preflight]。
     *
     * @return false 表示启动流程在同步阶段就抛异常（已提示用户），调用方应解除按钮锁；
     *         true 只代表启动任务已交给 FCL，异步失败仍由 FCL 自己的错误界面处理。
     */
    fun launch(activity: Activity): Boolean {
        return try {
            val profile = Profiles.getSelectedProfile()
            profile.selectedVersion = EasyContract.TARGET_VERSION
            Versions.launch(activity, profile, EasyContract.TARGET_VERSION)
            true
        } catch (e: Throwable) {
            Log.e(TAG, "启动失败", e)
            Toast.makeText(activity, "启动失败，请再点一次开始游戏", Toast.LENGTH_LONG).show()
            false
        }
    }
}
