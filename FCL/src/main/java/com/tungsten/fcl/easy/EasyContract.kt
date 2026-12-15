package com.tungsten.fcl.easy

/**
 * FCL-Easy 全局常量。
 *
 * 这些值是整个定制版的单一事实来源：预置包里的实例 id、assets 里的预置包路径、
 * 默认离线账户名都从这里取。改预置包版本前先读 README 的构建/版本说明与 EasyBootstrap 的迁移逻辑。
 */
object EasyContract {

    /** 预置实例的版本 id（预置包解压后必须存在这个目录） */
    const val TARGET_VERSION = "fabric-loader-0.20.1-1.21.11"

    /** 对外发行版号（文件名/README/关于里使用；与 Android versionName 分开维护） */
    const val EASY_RELEASE = "v1.12"

    /** 预置实例对应的原版版本号，用于给界面显示和做兼容性判断 */
    const val BASE_VERSION = "1.21.11"

    /** 预置包在 assets 里的路径（不含 assets/ 前缀） */
    const val PRESET_ASSET = "easy/preset.zip"

    /**
     * 预置包内容版本。每次重新生成 preset.zip 时必须 +1，
     * App 发现本地 marker 记录的版本低于此值会重新解压。
     */
    const val PRESET_VERSION = 8   // 8: 移除 Controlify（无手柄防 HID 报错）+ 独立 YACL；关闭启动更新检查/遥测；REI 缓存渲染；模拟距离 12→6

    /** 随预置包分发的自研触屏模组 jar（mods/ 下的文件名） */
    const val EASY_MOD_JAR = "easytouch-1.2.0.jar"

    /** 首次启动自动创建的离线账户名 */
    const val DEFAULT_PLAYER = "玩家"

    /** 定制版自己的 SharedPreferences 文件名（抽屉 conf 走这里，不污染 FCL 原有配置） */
    const val PREFS = "fcl_easy"

    /** prefs key：预置包已解压的版本号 */
    const val KEY_PRESET_DONE = "preset_version"

    /** prefs key：用户是否已经看过首次引导 */
    const val KEY_INTRO_DONE = "intro_done"
}
