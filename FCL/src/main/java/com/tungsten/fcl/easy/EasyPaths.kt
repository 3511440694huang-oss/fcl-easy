package com.tungsten.fcl.easy

import com.tungsten.fclauncher.utils.FCLPath
import java.io.File

/**
 * 定制版用到的路径。
 *
 * 游戏目录沿用 FCL 原本的共享目录（/storage/emulated/0/FCL/.minecraft），
 * 这样即使哪天用户换成官方 FCL，存档和 mod 也还在原地，卸载重装不丢档。
 */
object EasyPaths {

    /** 游戏根目录，与 FCL 完全一致 */
    val gameDir: File
        get() = File(FCLPath.SHARED_COMMON_DIR)

    /** 预置实例目录 */
    val instanceDir: File
        get() = File(gameDir, "versions/${EasyContract.TARGET_VERSION}")

    /** mods 目录（版本隔离模式下 mods 挂在实例目录里） */
    val modsDir: File
        get() = File(instanceDir, "mods")

    /** 资源包目录 */
    val resourcePacksDir: File
        get() = File(instanceDir, "resourcepacks")

    /** 光影目录 */
    val shaderPacksDir: File
        get() = File(instanceDir, "shaderpacks")

    /** 首次自举完成标记（放游戏目录里，卸载重装还能复用，省一次解压） */
    val markerFile: File
        get() = File(gameDir, ".easy_boot.json")

    /** 自举过程中使用的临时目录，解压完成后再整体改名，避免解压到一半被杀留下半套文件 */
    val stagingDir: File
        get() = File(gameDir, ".easy_staging")

    /** 已安装内容清单（指令系统读写，记录「谁装的、什么版本」，用于 #查 与回滚） */
    val installedManifest: File
        get() = File(gameDir, ".easy_installed.json")
}
