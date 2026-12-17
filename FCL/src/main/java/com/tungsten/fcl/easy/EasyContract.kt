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
    const val EASY_RELEASE = "v1.15"

    /** 预置实例对应的原版版本号，用于给界面显示和做兼容性判断 */
    const val BASE_VERSION = "1.21.11"

    /** 预置包在 assets 里的路径（不含 assets/ 前缀） */
    const val PRESET_ASSET = "easy/preset.zip"

    /**
     * 预置包内容版本。每次重新生成 preset.zip 时必须 +1，
     * App 发现本地 marker 记录的版本低于此值会重新解压。
     */
    const val PRESET_VERSION = 11   // 11: v1.15 当前 mod 配置（FD/Xaero 等）、#服务器 直连配置、gzip servers.dat；10: v1.14 农夫乐事；9: v1.13 语言精简、EasyTouch 1.3、EasyBoost 1.0

    /** 随预置包分发的自研触屏模组 jar（mods/ 下的文件名） */
    const val EASY_MOD_JAR = "easytouch-1.3.0.jar"

    /** v1.13 起随包的性能补丁模组 jar（mods/ 下的文件名）；旧版本由 EasyBootstrap 清理 */
    const val EASY_BOOST_JAR = "easyboost-1.0.0.jar"

    /** 首次启动自动创建的离线账户名 */
    const val DEFAULT_PLAYER = "玩家"

    /** 定制版自己的 SharedPreferences 文件名（抽屉 conf 走这里，不污染 FCL 原有配置） */
    const val PREFS = "fcl_easy"

    /** prefs key：预置包已解压的版本号 */
    const val KEY_PRESET_DONE = "preset_version"

    /** Splash → EasyHome 的 Intent extra：启动时预置包是否已就绪（由 IO 线程算好） */
    const val EXTRA_PRESET_READY = "easy_preset_ready"

    /**
     * 运行环境（Java 21 / LWJGL / Caciocavallo / JNA）的版本。
     * 只要 APK 里的运行环境资源有变化就 +1；EasyBootstrap 会据此重装，
     * 不再只凭「目录里有 version 文件」判断已就绪。
     */
    const val RUNTIME_VERSION = 1

    /** prefs key：用户是否已经看过首次引导 */
    const val KEY_INTRO_DONE = "intro_done"
}
