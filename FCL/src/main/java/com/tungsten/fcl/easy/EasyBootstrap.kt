package com.tungsten.fcl.easy

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.google.gson.Gson
import com.mio.JavaManager
import com.google.gson.GsonBuilder
import com.google.gson.JsonParser
import com.tungsten.fcl.setting.Accounts
import com.tungsten.fcl.setting.Profiles
import com.tungsten.fcl.util.RuntimeUtils
import com.tungsten.fclauncher.utils.FCLPath
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream

/**
 * 首次启动自举。
 *
 * 要做三件事，顺序不能乱：
 * 1. **装运行环境** —— Java 21 / LWJGL / Caciocavallo / JNA 从 APK 的 assets 解压到应用内部存储。
 *    这一步最容易被忽略：assets 里只是压缩包，游戏要的是解压后的目录。
 * 2. **铺游戏文件** —— 把预置包解开到游戏目录（版本、库、mod、配置）。
 * 3. **建账户、选版本** —— 让「开始游戏」按下去就能跑。
 *
 * 设计原则：
 * - 幂等：任何一步中断，下次进来重跑，已完成的跳过。
 * - 不覆盖用户数据：预置包只补空缺，已有配置一律保留。
 * - 全程中文进度：用户只需要知道「还要等多久」。
 */
object EasyBootstrap {

    private const val TAG = "EasyBootstrap"

    enum class Phase {
        /** 还没准备过 */
        NEED_PRESET,

        /** 正在装运行环境 */
        INSTALLING_RUNTIME,

        /** 正在解压游戏文件 */
        EXTRACTING,

        /** 正在校验、建账户、选版本 */
        VERIFYING,

        /** 准备完成 */
        DONE,

        /** 失败 */
        FAILED
    }

    data class Status(
        val phase: Phase,
        val progress: Int,
        val message: String,
        val detail: String? = null
    )

    @Volatile
    private var lastPhase: Phase = Phase.NEED_PRESET

    @Volatile
    private var lastProgress: Int = 0

    @Volatile
    private var lastMessage: String = ""

    @Volatile
    private var lastDetail: String? = null

    private data class Marker(
        val presetVersion: Int = 0,
        val extractedAt: Long = 0L
    )

    private val gson = Gson()

    /** 进度分段：运行环境 0—55，游戏文件 55—92，收尾 92—100 */
    private const val P_RUNTIME_END = 55
    private const val P_PRESET_END = 92

    fun status(): Status {
        return when (lastPhase) {
            Phase.INSTALLING_RUNTIME, Phase.EXTRACTING, Phase.VERIFYING, Phase.FAILED ->
                Status(lastPhase, lastProgress, lastMessage, lastDetail)

            Phase.DONE ->
                Status(Phase.DONE, 100, "准备完成")

            Phase.NEED_PRESET ->
                if (isReady()) Status(Phase.DONE, 100, "准备完成")
                else Status(Phase.NEED_PRESET, 0, "需要准备游戏文件")
        }
    }

    /** 预置包和运行环境是否都已经就位 */
    fun isPresetDone(): Boolean = isReady()

    private fun isReady(): Boolean = runtimeReady() && presetReady()

    private fun presetReady(): Boolean {
        return try {
            if (!EasyPaths.instanceDir.isDirectory) return false
            if (!EasyPaths.markerFile.isFile) return false
            val marker = gson.fromJson(EasyPaths.markerFile.readText(), Marker::class.java)
                ?: return false
            marker.presetVersion >= EasyContract.PRESET_VERSION
        } catch (e: Exception) {
            Log.w(TAG, "读取自举标记失败", e)
            false
        }
    }

    /**
     * 运行环境是否已解压到位。
     *
     * 不用 FCL 自己的 [RuntimeUtils.isLatest]：那个方法靠 classpath 读 assets 里的 version，
     * 而我们是按目录实打实装出来的，直接看磁盘更可靠，也不受 assets 变更影响。
     */
    private fun runtimeReady(): Boolean {
        val filesOk = hasFile(FCLPath.JAVA_21_PATH, "version") &&
                lwjglReady("3.3.3") &&
                lwjglReady("3.4.1") &&
                caciocavallo8Ready() &&
                caciocavallo17Ready() &&
                jnaReady()
        if (!filesOk) return false
        val onDisk = readRuntimeVersion()
        if (onDisk >= EasyContract.RUNTIME_VERSION) return true
        if (onDisk == 0) {
            // 从 v1.12 及更早版本升级：那时只有文件检查没有版本标记，文件齐全就直接迁移。
            writeRuntimeVersion(EasyContract.RUNTIME_VERSION)
            return true
        }
        // 标记存在但版本落后：APK 带了新的运行环境，必须重装。
        return false
    }

    private fun runtimeVersionFile(): File = File(FCLPath.FILES_DIR, ".easy_runtime.json")

    private fun readRuntimeVersion(): Int {
        return try {
            val f = runtimeVersionFile()
            if (!f.isFile) return 0
            JsonParser.parseString(f.readText()).asJsonObject.get("version")?.asInt ?: 0
        } catch (e: Exception) {
            0
        }
    }

    private fun writeRuntimeVersion(version: Int) {
        try {
            val f = runtimeVersionFile()
            val tmp = File(f.parentFile, f.name + ".tmp")
            tmp.writeText("{\"version\":$version}")
            if (f.exists()) f.delete()
            if (!tmp.renameTo(f)) {
                f.writeText("{\"version\":$version}")
                tmp.delete()
            }
        } catch (e: Exception) {
            Log.w(TAG, "写运行环境版本标记失败", e)
        }
    }

    private fun hasFile(dir: String, name: String) = File(dir, name).isFile

    /**
     * 运行库完整性标记。只检查「目录非空」会把上一次被系统杀掉时留下的半个目录
     * 当成已安装完成，结果启动器跳过重装、游戏缺 native 直接崩。
     * 每个组件都要求 version 文件 + 一个实际入口文件。
     */
    private fun lwjglReady(version: String): Boolean {
        val dir = File(FCLPath.LWJGL_DIR, version)
        return hasFile(dir.path, "version") && hasFile(dir.path, "lwjgl.jar")
    }

    private fun caciocavallo8Ready(): Boolean =
        hasFile(FCLPath.CACIOCAVALLO_8_DIR, "version") &&
                hasFile(FCLPath.CACIOCAVALLO_8_DIR, "cacio-shared-1.10-SNAPSHOT.jar")

    private fun caciocavallo17Ready(): Boolean =
        hasFile(FCLPath.CACIOCAVALLO_17_DIR, "version") &&
                hasFile(FCLPath.CACIOCAVALLO_17_DIR, "cacio-agent.jar")

    /** 1.21.11 的 authlib 依赖 JNA 5.17.0；version 文件最先复制，必须再确认 native 已落地。 */
    private fun jnaReady(): Boolean =
        hasFile(FCLPath.JNA_PATH, "version") &&
                hasFile(File(FCLPath.JNA_PATH, "5.17.0").path, "libjnidispatch.so")

    /**
     * 执行自举。内部会读 assets、写大量文件，**必须在 IO 线程调用**。
     * `onProgress` 在调用线程上同步回调。
     *
     * 进程级串行：准备页默认允许旋转，Activity 重建时旧协程可能仍在解压，
     * 新 Activity 又会调一次 run。若并发解压同一预置包，轻则重复写文件，重则写坏版本/配置。
     * 后到的调用会等前一次跑完，再发现已就绪并快速返回；重复准备不会并发。
     */
    @Synchronized
    fun run(context: Context, onProgress: (Int, String) -> Unit): Boolean {
        try {
            // v1.13：每次 run 都从 0 开始。上次失败在 80% 时 lastProgress 仍是 80，
            // 重试时 extractPreset 的「只前进」判断会让新 UI 一直停在 0% 像是卡死。
            lastProgress = 0
            lastMessage = "正在准备"
            lastDetail = null
            onProgress(0, lastMessage)
            // ---------- 1. 运行环境 ----------
            if (!runtimeReady()) {
                lastPhase = Phase.INSTALLING_RUNTIME
                if (!installRuntimes(context, onProgress)) {
                    lastPhase = Phase.FAILED
                    return false
                }
                writeRuntimeVersion(EasyContract.RUNTIME_VERSION)
                // Splash 启动时 JavaManager 已初始化过一次，但那时运行库可能尚未解压；
                // 安装完成后在主线重新扫描一次，确保 jre21 进入 javaList，否则点开始游戏找不到 Java。
                runOnMain { JavaManager.init() }
            }

            // ---------- 2. 游戏文件 ----------
            val presetWasReady = presetReady()
            if (!presetWasReady) {
                lastPhase = Phase.EXTRACTING
                if (!extractPreset(context, onProgress)) {
                    lastPhase = Phase.FAILED
                    return false
                }
                // 版本列表可能早在预置包解压前就被 Profiles.init 刷新过一次（结果为空）；
                // 解压后重扫并等目标版本出现，否则首页会提示「找不到游戏版本」。
                refreshVersionsAndWait()
            }

            // ---------- 3. 版本与内存 ----------
            // 账户不在这里建：名字要让用户自己起（朋友进服务器时名字得认得出来），
            // 由首页在准备完成后引导输入，见 EasyBootstrap.createOfflineAccount。
            lastPhase = Phase.VERIFYING
            lastProgress = 95
            lastMessage = "正在选中游戏版本"
            onProgress(95, lastMessage)

            lastProgress = 97
            lastMessage = "正在选中游戏版本"
            onProgress(97, lastMessage)
            if (!selectVersion()) {
                lastPhase = Phase.FAILED
                lastDetail = lastDetail ?: "找不到预置的游戏版本"
                return false
            }

            if (!writeMarker()) {
                // 标记写失败不阻断启动，但下次启动会重新走一遍准备页；至少要让日志有据可查。
                Log.w(TAG, "自举标记写入失败，下次启动将重新校验预置包")
            }
            lastPhase = Phase.DONE
            lastProgress = 100
            lastMessage = "准备完成"
            lastDetail = null
            onProgress(100, "准备完成")
            return true
        } catch (e: Throwable) {
            Log.e(TAG, "自举失败", e)
            lastPhase = Phase.FAILED
            lastDetail = e.message ?: e.javaClass.simpleName
            lastMessage = "准备失败"
            onProgress(100, "准备失败")
            return false
        }
    }

    // ==================== 运行环境 ====================

    /**
     * 把 assets 里的运行时压缩包解到应用内部存储。
     *
     * 这些是 FCL 原本让用户在「运行库安装页」手动点的东西，定制版必须全自动完成，
     * 否则用户装完 App 打不开游戏（内部存储里根本没有 Java）。
     */
    private fun installRuntimes(context: Context, onProgress: (Int, String) -> Unit): Boolean {
        class Step(val label: String, val skip: Boolean, val action: () -> Unit)

        val steps = listOf(
            Step("游戏运行环境", hasFile(FCLPath.JAVA_21_PATH, "version")) {
                RuntimeUtils.installJava(context, FCLPath.JAVA_21_PATH, "app_runtime/java/jre21", null)
            },
            Step("图形库", lwjglReady("3.3.3") && lwjglReady("3.4.1")) {
                RuntimeUtils.install(context, FCLPath.LWJGL_DIR, "app_runtime/lwjgl", null)
            },
            Step("窗口支持", caciocavallo8Ready()) {
                RuntimeUtils.install(context, FCLPath.CACIOCAVALLO_8_DIR, "app_runtime/caciocavallo", null)
            },
            Step("窗口支持", caciocavallo17Ready()) {
                RuntimeUtils.install(context, FCLPath.CACIOCAVALLO_17_DIR, "app_runtime/caciocavallo17", null)
            },
            Step("系统接口", jnaReady()) {
                RuntimeUtils.installJna(context, FCLPath.JNA_PATH, "app_runtime/jna", null)
            }
        )

        val pending = steps.filter { !it.skip }
        if (pending.isEmpty()) {
            onProgress(P_RUNTIME_END, "运行环境已就绪")
            return true
        }

        // v1.13：五套运行环境互相独立，串行解压要等最慢的 Java 跑完才开始解 LWJGL/JNA。
        // 用 2 个线程重叠「大 Java 解压 + 小运行库解压」，首启壁钟时间明显缩短；
        // 进度按完成步数推进（UI 侧已做单调保护），不会出现百分比倒退。
        lastMessage = "正在准备运行环境"
        onProgress(0, lastMessage)
        val total = pending.size
        val done = AtomicInteger(0)
        val errors = ConcurrentLinkedQueue<String>()
        val pool = Executors.newFixedThreadPool(2) { r ->
            Thread(r, "EasyRuntime").apply { isDaemon = true }
        }
        try {
            val futures = pending.map { step ->
                pool.submit {
                    try {
                        step.action()
                        Log.i(TAG, "${step.label} 安装完成")
                    } catch (t: Throwable) {
                        Log.e(TAG, "${step.label} 安装失败", t)
                        errors.add("${step.label}安装失败：${t.message ?: t.javaClass.simpleName}")
                        return@submit
                    }
                    val n = done.incrementAndGet()
                    val pct = P_RUNTIME_END * n / total
                    lastMessage = "正在准备运行环境（$n/$total）"
                    onProgress(pct, lastMessage)
                }
            }
            futures.forEach { it.get() }
        } catch (t: Throwable) {
            Log.e(TAG, "运行环境安装线程异常", t)
            errors.add("运行环境安装中断：${t.message ?: t.javaClass.simpleName}")
        } finally {
            pool.shutdownNow()
        }
        if (errors.isNotEmpty()) {
            lastDetail = errors.peek()
            return false
        }
        lastMessage = "运行环境已就绪"
        onProgress(P_RUNTIME_END, lastMessage)
        return true
    }

    // ==================== 游戏文件 ====================

    private fun extractPreset(context: Context, onProgress: (Int, String) -> Unit): Boolean {
        val gameDir = EasyPaths.gameDir
        val previousPresetVersion = readMarkerVersion()
        if (!gameDir.exists() && !gameDir.mkdirs()) {
            lastDetail = "无法创建游戏目录"
            return false
        }

        val total: Int = try {
            countEntries(context)
        } catch (e: Exception) {
            Log.e(TAG, "读取预置包失败", e)
            lastDetail = "预置包读不出来：${e.message}"
            return false
        }
        if (total <= 0) {
            lastDetail = "预置包是空的"
            return false
        }

        val gameCanonical = gameDir.canonicalPath + File.separator
        // v1.13：预置包清单里记录「被语言/依赖精简前的 jar 大小」。升级时只有本地 jar
        // 仍等于这个旧大小（未被用户更新）或明显截断时才替换，避免覆盖用户自己升级的 mod。
        val sourceSizes: Map<String, Long> = try {
            context.assets.open("easy/preset-manifest.json").bufferedReader(Charsets.UTF_8).use { reader ->
                val obj = JsonParser.parseReader(reader).asJsonObject
                obj.getAsJsonObject("sourceSizes")?.entrySet()?.associate { it.key to it.value.asLong } ?: emptyMap()
            }
        } catch (e: Exception) {
            Log.w(TAG, "读取预置包 sourceSizes 失败，按缺省规则修复", e)
            emptyMap()
        }
        val span = P_PRESET_END - P_RUNTIME_END
        var index = 0
        var written = 0

        context.assets.open(EasyContract.PRESET_ASSET).use { raw ->
            ZipInputStream(raw.buffered(1 shl 16)).use { zip ->
                var entry = zip.nextEntry
                while (entry != null) {
                    val target = File(gameDir, entry.name)

                    // 防目录穿越
                    if (!target.canonicalPath.startsWith(gameCanonical)) {
                        Log.w(TAG, "跳过可疑路径：${entry.name}")
                        zip.closeEntry()
                        entry = zip.nextEntry
                        continue
                    }

                    if (entry.isDirectory) {
                        target.mkdirs()
                    } else {
                        target.parentFile?.mkdirs()
                        // 只在目标不存在时写入：设备上已有游戏目录（比如先装过官方 FCL）
                        // 的话，用户的配置、存档、mod 一律原样保留，预置包只补空缺。
                        // 例外：libraries/versions 下不可变的 jar/json 如果长度与压缩包不一致，
                        // 说明上次解压被系统杀掉，留下截断文件；必须重解，否则永远修不回来。
                        // v1.15：servers.dat 不是合法 gzip（旧预置写入的是未压缩 NBT）也重解，
                        // 见 [shouldRepairImmutableFile]。
                        val needsWrite = !target.isFile || shouldRepairImmutableFile(target, entry, sourceSizes)
                        if (needsWrite) {
                            // 先写 .part 再原子改名：解压中断只会留下 .part，
                            // 不会留下被当成「已存在」的截断最终文件。
                            val part = File(target.parentFile, target.name + ".part")
                            try {
                                FileOutputStream(part).use { out ->
                                    zip.copyTo(out, 1 shl 16)
                                }
                                if (target.exists() && !target.delete()) {
                                    throw IOException("无法替换损坏文件：${target.absolutePath}")
                                }
                                if (!part.renameTo(target)) {
                                    // 部分 FUSE/SD 卡实现 renameTo 会失败，退化为复制后删除；
                                    // 仍是「临时文件写完才出现在最终路径」，不会留下半截文件。
                                    part.copyTo(target, overwrite = true)
                                    part.delete()
                                }
                                written++
                            } catch (e: Exception) {
                                part.delete()
                                throw e
                            }
                        }
                    }
                    zip.closeEntry()

                    index++
                    val pct = P_RUNTIME_END + (index.toLong() * span / total).toInt()
                    if (pct > lastProgress) {
                        lastProgress = pct
                        onProgress(pct, "正在释放游戏文件 $pct%")
                    }
                    entry = zip.nextEntry
                }
            }
        }

        Log.i(TAG, "预置包解压完成：共 $total 个条目，实际写入 $written 个文件")
        removeObsoleteFiles()
        applyDefaultsForUpgrade(previousPresetVersion)
        return true
    }

    private fun readMarkerVersion(): Int {
        return try {
            if (!EasyPaths.markerFile.isFile) return 0
            gson.fromJson(EasyPaths.markerFile.readText(), Marker::class.java)?.presetVersion ?: 0
        } catch (e: Exception) {
            0
        }
    }

    /**
     * 升级时的一次性默认值修正。
     *
     * v6：旧预置包默认打开了 Iris 光影与 ImmediatelyFast 的 enhanced_batching；这两项都是
     * 「背包/箱子里物品图标偶发不显示」的已知嫌疑（见 docs/icon-issue-report.md，
     * 对应 Iris #3212 等）。预置解压只补空缺、不会覆盖已有配置，所以升级时在这里改一次。
     * 只对旧版 marker（1..5）生效，之后用户自己再开光影不会被反复关掉。
     *
     * v7：旧预置包带了 veinminer-client（只认键盘热键）。没有键盘时永远触发不了热键，
     * 服务端会因为「客户端已注册但未 ready」直接拒绝连锁。这里把服务端的 client.allow
     * 关掉兜底；对应 jar 由 [removeObsoleteFiles] 删除。
     *
     * v8：性能/稳定性默认值。关闭 Xaero 的联网检查与更新提醒、ModMenu 更新检查，
     * 打开 REI 缓存渲染，关闭 Veinminer 统计上报；并把 options.txt 的模拟距离从默认 12
     * 调到 6（渲染距离只有 2 时，12 会白白多 tick 大量不可见区块）。同样只改旧默认值，
     * 用户手动改过的值不会被覆盖。
     */
    private fun applyDefaultsForUpgrade(previousVersion: Int) {
        if (previousVersion <= 0) return
        if (previousVersion < 6) {
            try {
                val iris = File(EasyPaths.instanceDir, "config/iris.properties")
                if (iris.isFile) {
                    val old = iris.readText()
                    val new = old.replace(Regex("(?m)^enableShaders=true\\s*$"), "enableShaders=false")
                    if (new != old) {
                        iris.writeText(new)
                        Log.i(TAG, "v6 默认：已关闭光影（规避 Iris 物品图标不显示）")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "更新 iris.properties 失败", e)
            }
            try {
                val ifp = File(EasyPaths.instanceDir, "config/immediatelyfast.json")
                if (ifp.isFile) {
                    val old = ifp.readText()
                    val new = old.replace(Regex("(\"enhanced_batching\"\\s*:\\s*)true"), "$1false")
                    if (new != old) {
                        ifp.writeText(new)
                        Log.i(TAG, "v6 默认：已关闭 ImmediatelyFast enhanced_batching")
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "更新 immediatelyfast.json 失败", e)
            }
        }
        if (previousVersion < 7) {
            disableVeinminerClientAddon()
        }
        if (previousVersion < 8) {
            applyPerformanceDefaultsV8()
        }
        if (previousVersion < 9) {
            applyPerformanceDefaultsV9()
        }
    }

    /** v9：v1.13 的补刀项，只关闭启动期无用的联网检查/更新暂存。 */
    private fun applyPerformanceDefaultsV9() {
        // Iris 在 1.21.11 没有更新索引，但仍会起一个更新检查任务并打印日志；直接关掉。
        replaceInInstanceFile(
            "config/iris.properties",
            listOf("disableUpdateMessage=false" to "disableUpdateMessage=true"),
            "已关闭 Iris 更新提示"
        )
        // Veinminer 的更新暂存目录可能被旧版再次回填，升级时再清一次。
        try {
            val updateDir = File(EasyPaths.instanceDir, "config/Veinminer/update")
            if (updateDir.isDirectory && updateDir.deleteRecursively()) {
                Log.i(TAG, "v9 默认：已清理 Veinminer 更新暂存目录")
            }
        } catch (e: Exception) {
            Log.w(TAG, "清理 Veinminer update 目录失败", e)
        }
    }

    /** 只替换旧默认值；用户改过的值保持不动。 */
    private fun replaceInInstanceFile(relativePath: String, replacements: List<Pair<String, String>>, label: String) {
        val f = File(EasyPaths.instanceDir, relativePath)
        if (!f.isFile) return
        try {
            val old = f.readText()
            var new = old
            for ((from, to) in replacements) new = new.replace(from, to)
            if (new != old) {
                f.writeText(new)
                Log.i(TAG, "v8 默认：$label")
            }
        } catch (e: Exception) {
            Log.w(TAG, "v8 更新 $relativePath 失败", e)
        }
    }

    /** v8：离线用户不需要的启动期联网检查 / 遥测，以及内存与模拟距离调优。 */
    private fun applyPerformanceDefaultsV8() {
        replaceInInstanceFile(
            "config/xaero/lib/common.cfg",
            listOf("allow_internet_access = true" to "allow_internet_access = false"),
            "已关闭 Xaero 联网检查（版本/Patreon）"
        )
        replaceInInstanceFile(
            "config/xaero/minimap/client.cfg",
            listOf("update_notifications = true" to "update_notifications = false"),
            "已关闭 Xaero 小地图更新提醒"
        )
        replaceInInstanceFile(
            "config/xaero/world-map/client.cfg",
            listOf(
                "update_notifications = true" to "update_notifications = false",
                "max_loaded_regions = 300" to "max_loaded_regions = 128"
            ),
            "已关闭 Xaero 世界地图更新提醒并限制常驻区域缓存为 128"
        )
        replaceInInstanceFile(
            "config/modmenu.json",
            listOf(
                "\"update_checker\": true" to "\"update_checker\": false",
                "\"button_update_badge\": true" to "\"button_update_badge\": false"
            ),
            "已关闭 ModMenu 启动更新检查"
        )
        replaceInInstanceFile(
            "config/roughlyenoughitems/config.json5",
            listOf("\"cachingFastEntryRendering\": false" to "\"cachingFastEntryRendering\": true"),
            "已开启 REI 条目缓存渲染"
        )
        replaceInInstanceFile(
            "config/Veinminer/settings.json",
            listOf("\"metrics\": true" to "\"metrics\": false"),
            "已关闭 Veinminer 统计上报"
        )
        replaceInInstanceFile(
            "config/Veinminer/client_patterns.json",
            listOf("\"metrics\": true" to "\"metrics\": false"),
            "已关闭 Veinminer 客户端模式统计上报"
        )
        replaceInInstanceFile(
            "options.txt",
            listOf("simulationDistance:12" to "simulationDistance:6"),
            "已把模拟距离从 12 调到 6（渲染距离只有 2，减少不可见区块 tick）"
        )
    }

    /** v7：禁止 Veinminer 接收任何客户端附加组件，避免无键盘时连锁失灵。 */
    private fun disableVeinminerClientAddon() {
        val f = File(EasyPaths.instanceDir, "config/Veinminer/settings.json")
        if (f.isFile) {
            try {
                val root = JsonParser.parseString(f.readText()).asJsonObject
                val client = root.getAsJsonObject("client")
                if (client != null && client.get("allow")?.asBoolean == true) {
                    client.addProperty("allow", false)
                    f.writeText(GsonBuilder().setPrettyPrinting().create().toJson(root) + "\n")
                    Log.i(TAG, "v7 默认：已关闭 Veinminer 客户端附加组件注册（修复无键盘时连锁失效）")
                }
            } catch (e: Exception) {
                Log.w(TAG, "更新 Veinminer 配置失败", e)
            }
        }
        // Veinminer 的更新检查器（哪怕 autoUpdate=false）也会把检查到的 jar 暂存在这里，
        // 旧预置包里带的是客户端附庸的 jar。Fabric 不加载该目录，删掉只为不留旧文件、
        // 防止 make-preset 把它再打进下一版预置包；模组下次启动可能回填，但不会生效。
        try {
            val updateDir = File(EasyPaths.instanceDir, "config/Veinminer/update")
            if (updateDir.isDirectory && updateDir.deleteRecursively()) {
                Log.i(TAG, "v7 默认：已清理 Veinminer 更新暂存目录")
            }
        } catch (e: Exception) {
            Log.w(TAG, "清理 Veinminer update 目录失败", e)
        }
    }

    /**
     * 清掉 v4 及之前预置过、现在不再使用的文件。
     *
     * 预置包解压「只补空缺不覆盖」，所以从包里删掉的旧 mod 不会自动消失，
     * 必须在这里按文件名清理，否则用户会同时跑到旧 mod 和新 mod。
     */
    private fun removeObsoleteFiles() {
        val mods = EasyPaths.modsDir
        val obsoleteMods = listOf(
            "fabric-1.21.9_1.21.11.jar",                    // v4 的 ISB 整理按钮（只排容器，整理背包无效）
            "one-click-crafting-2.4.0+1.21.11.jar",         // v4 的一键合成（只对配方书生效，与 REI 冲突）
            "cloth-config-21.11.153-fabric.jar",            // 与 21.11.169 重复的旧版，日志里只加载 169
            "veinminer-client-fabric-2.14.1+1.21.11.jar"    // v6 的 Veinminer 客户端附庸（只认键盘热键，无键盘时导致连锁失效）
        )
        obsoleteMods.forEach { name ->
            val f = File(mods, name)
            if (f.isFile && f.delete()) Log.i(TAG, "已移除旧 mod：$name")
        }
        val oldConfig = File(EasyPaths.instanceDir, "config/oneclickcrafting.json")
        if (oldConfig.isFile && oldConfig.delete()) Log.i(TAG, "已移除旧配置：oneclickcrafting.json")
        // v8：Controlify 在手机上每次启动都会报 HID/libudev 错误，用户只有触屏+鼠标；
        // 唯一依赖它的 YACL 已作为独立 mod 随预置包提供，配置只属于 Controlify，可删。
        val controlifyConfig = File(EasyPaths.instanceDir, "config/controlify.json")
        if (controlifyConfig.isFile && controlifyConfig.delete()) Log.i(TAG, "已移除 Controlify 配置")
        mods.listFiles()?.forEach { f ->
            if (f.isFile && f.name.startsWith("controlify-")) {
                if (f.delete()) Log.i(TAG, "已移除手柄支持（无手柄环境，启动会报 HID 错误）：${f.name}")
            }
        }
        // 自研模组以后升级会换文件名，旧版本的 jar 也一并清掉
        mods.listFiles()?.forEach { f ->
            if (f.isFile && f.name.startsWith("easytouch-") && f.name != EasyContract.EASY_MOD_JAR) {
                if (f.delete()) Log.i(TAG, "已移除旧版触屏助手：${f.name}")
            }
        }
        // v1.13：EasyBoost 也只保留当前随包版本
        mods.listFiles()?.forEach { f ->
            if (f.isFile && f.name.startsWith("easyboost-") && f.name != EasyContract.EASY_BOOST_JAR) {
                if (f.delete()) Log.i(TAG, "已移除旧版 EasyBoost：${f.name}")
            }
        }
        // Veinminer 客户端附庸任何版本都不要：它只认键盘热键，没有键盘时会让连锁挖矿整体失效
        mods.listFiles()?.forEach { f ->
            if (f.isFile && f.name.startsWith("veinminer-client-")) {
                if (f.delete()) Log.i(TAG, "已移除 Veinminer 客户端附庸：${f.name}")
            }
        }
    }

    /**
     * 只修复预置包里「不可变」的游戏文件；config/options 等用户可编辑文件长度变化是正常的，
     * 不能按 zip 里的长度覆盖。jar 与版本 json 被截断则一定是坏文件。
     *
     * v1.15：`servers.dat` 单独处理。旧版（v1.14 及更早）预置包写进去的是未压缩 NBT，
     * 缺少 gzip 魔数，Minecraft 读不了；v1.15 预置包换成了 gzip。本地文件只要不是 gzip
     * 就返回 true 让预置条目覆盖修复；本地已是合法 gzip（包括用户自己添加过服务器）则
     * 返回 false 保留用户列表。该判断必须早于下面的长度相等早退，这样旧坏文件即使与
     * 预置条目碰巧同长度也能被修复。
     *
     * v1.15 同时把 `.easy_server.json` 从「versions 下 .json 按长度修复」中豁免：
     * 它是 `#服务器` 指令会改的用户配置（自动进服地址/开关），已有文件必须保留，
     * 不能被预置包里的预置地址覆盖；文件缺失时仍走正常提取写入预置值。
     */
    private fun shouldRepairImmutableFile(
        target: File,
        entry: java.util.zip.ZipEntry,
        sourceSizes: Map<String, Long> = emptyMap()
    ): Boolean {
        val name = entry.name.replace('\\', '/')
        // v1.15：`.easy_server.json` 是用户配置（#服务器 会改它），已有文件一律保留，
        // 不能因为长度与预置条目不同就被覆盖回预置地址；缺失时由 !target.isFile 正常提取。
        if (name == "versions/${EasyContract.TARGET_VERSION}/.easy_server.json") {
            return false
        }
        // v1.15：旧版预置的 servers.dat 是未压缩 NBT，不是 gzip；必须用预置的 gzip 覆盖修复。
        if (name == "versions/${EasyContract.TARGET_VERSION}/servers.dat") {
            return !isGzipFile(target)
        }
        if (entry.size < 0 || target.length() == entry.size) return false
        // 实例 mods 目录：用户可以通过 App 更新/替换 mod，不能因为预置包长度不同就覆盖。
        // - 清单记录了改造前大小（sourceSizes）的：本地仍是旧版才替换（另含截断修复）；
        // - 没有记录的：只在文件明显小于预置条目（截断）时修复，其余保留用户版本。
        if (name.startsWith("versions/") && name.contains("/mods/")) {
            val originalSize = sourceSizes[name]
            if (originalSize != null && originalSize > 0) {
                return target.length() == originalSize || target.length() < entry.size
            }
            return target.length() < entry.size
        }
        return name.startsWith("libraries/") ||
                (name.startsWith("versions/") &&
                        (name.endsWith(".jar") || name.endsWith(".json") ||
                                name.contains("/.fabric/")))
    }

    /**
     * 文件是否以 gzip 魔数 `1f 8b` 开头。
     *
     * 只读前两个字节；空文件、只有一个字节、读失败（文件消失/无权限/IO 错误）都视为
     * 「不是合法 gzip」，调用方按需要修复处理，重新从预置包释放出已知可用的 gzip。
     * 读失败只记日志，不抛异常。
     */
    private fun isGzipFile(file: File): Boolean {
        return try {
            file.inputStream().buffered().use { input ->
                val b0 = input.read()
                val b1 = input.read()
                b0 == 0x1f && b1 == 0x8b
            }
        } catch (e: Exception) {
            Log.w(TAG, "读取 gzip 魔数失败，按需要修复处理：${file.name}", e)
            false
        }
    }

    /**
     * 预置条目总数：make-preset 会生成 preset-manifest.json，直接读它，
     * 避免为了数数先把 180MB 的 zip 完整解压一遍。manifest 缺失时才回退旧扫描。
     */
    private fun countEntries(context: Context): Int {
        try {
            context.assets.open("easy/preset-manifest.json").bufferedReader(Charsets.UTF_8).use { reader ->
                val files = JsonParser.parseReader(reader).asJsonObject.get("files")?.asInt ?: 0
                if (files > 0) return files
            }
        } catch (e: Exception) {
            Log.w(TAG, "读取预置包清单失败，回退扫描 zip", e)
        }
        var n = 0
        context.assets.open(EasyContract.PRESET_ASSET).use { raw ->
            ZipInputStream(raw.buffered(1 shl 16)).use { zip ->
                while (zip.nextEntry != null) n++
            }
        }
        return n
    }

    // ==================== 账户与版本 ====================

    /** 是否已经有游戏账户 */
    fun hasAccount(): Boolean = Accounts.getAccounts().isNotEmpty()

    /**
     * Minecraft 用户名的合法规则：仅字母、数字、下划线，3—16 位。
     * 中文、空格、特殊符号虽然能被 FCL 存进账户，但集成服务器会直接拒绝：
     * `IllegalStateException: Invalid characters in username`，表现为世界加载失败卡在「保存世界中」。
     * 这是 FCL 原版 CreateAccountDialog 里就有的校验，我们的命名流程必须同样做。
     */
    private val USERNAME_PATTERN = Regex("^[A-Za-z0-9_]{3,16}$")

    fun isValidUsername(name: String): Boolean = USERNAME_PATTERN.matches(name.trim())

    /**
     * 用指定名字创建离线账户并选中。名字由用户在首页输入，不再硬编码。
     * @return 成功返回 true
     */
    fun createOfflineAccount(name: String): Boolean {
        val trimmed = name.trim()
        if (!isValidUsername(trimmed)) {
            Log.w(TAG, "用户名不合法，拒绝创建：$trimmed")
            return false
        }
        return try {
            // 账户列表是 fakefx 的 ObservableList，FCL 只在 UI 线程增删
            runOnMain {
                val accounts = Accounts.getAccounts()
                // 已经有同名账户就直接选中，避免重复添加
                accounts.firstOrNull { it.username == trimmed }?.let {
                    Accounts.setSelectedAccount(it)
                    return@runOnMain true
                }
                val uuid = UUID.nameUUIDFromBytes(
                    "OfflinePlayer:$trimmed".toByteArray(Charsets.UTF_8)
                )
                val account = Accounts.FACTORY_OFFLINE.create(trimmed, uuid)
                Accounts.addAccount(account)
                Accounts.setSelectedAccount(account)
                Log.i(TAG, "已创建离线账户：$trimmed")
                true
            }
        } catch (e: Throwable) {
            Log.e(TAG, "创建离线账户失败", e)
            false
        }
    }

    /** 同线程时直接执行，跨线程时投递到主线程并等待 */
    private fun <T> runOnMain(block: () -> T): T {
        if (Looper.myLooper() == Looper.getMainLooper()) return block()
        return postToMainAndWait(block)
    }

    /** 重新扫描版本目录，最多等 10 秒；目标版本出现后 EasyHome 的「开始游戏」才能立即通过自检。 */
    private fun refreshVersionsAndWait() {
        try {
            val repository = Profiles.getSelectedProfile().repository
            if (repository.hasVersion(EasyContract.TARGET_VERSION)) return
            lastMessage = "正在读取游戏版本"
            repository.refreshVersionsAsync().start()
            val deadline = System.currentTimeMillis() + 10_000L
            while (System.currentTimeMillis() < deadline &&
                !repository.hasVersion(EasyContract.TARGET_VERSION)
            ) {
                Thread.sleep(100)
            }
        } catch (e: Throwable) {
            Log.w(TAG, "刷新版本列表失败", e)
        }
    }

    private fun selectVersion(): Boolean {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            return postToMainAndWait { selectVersion() }
        }
        return try {
            if (!EasyPaths.instanceDir.isDirectory) {
                lastDetail = "预置的游戏版本没有解压出来"
                return false
            }
            val profile = Profiles.getSelectedProfile()
            profile.selectedVersion = EasyContract.TARGET_VERSION
            // 内存分配固定为自动：FCL 会按设备实际 RAM 算出合适值
            // （findBestRAMAllocation：<=6G 给 1G，<=12G 给 2G，更大给 4G）。
            // 用户不该在定制版里看到这个旋钮。
            runCatching {
                profile.getVersionSetting(EasyContract.TARGET_VERSION).isAutoMemory = true
            }.onFailure { Log.w(TAG, "设置自动内存失败", it) }
            true
        } catch (e: Throwable) {
            Log.e(TAG, "选中版本失败", e)
            lastDetail = "选中版本失败：${e.message}"
            false
        }
    }

    private fun <T> postToMainAndWait(block: () -> T): T {
        var result: T? = null
        var error: Throwable? = null
        val latch = CountDownLatch(1)
        Handler(Looper.getMainLooper()).post {
            try {
                result = block()
            } catch (t: Throwable) {
                error = t
            } finally {
                latch.countDown()
            }
        }
        if (!latch.await(15, TimeUnit.SECONDS)) {
            throw IllegalStateException("等待主线程超时")
        }
        error?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }

    private fun writeMarker(): Boolean {
        return try {
            val marker = Marker(
                presetVersion = EasyContract.PRESET_VERSION,
                extractedAt = System.currentTimeMillis()
            )
            val json = gson.toJson(marker)
            val target = EasyPaths.markerFile
            val tmp = File(target.parentFile, target.name + ".tmp")
            // v1.13：先写 .tmp 再原子改名，避免中断留下半截 JSON。
            tmp.writeText(json)
            if (target.exists()) target.delete()
            if (tmp.renameTo(target)) {
                true
            } else {
                // 个别 FUSE 实现 renameTo 失败：退化为覆盖写，但仍以最终可读为准。
                target.writeText(json)
                tmp.delete()
                true
            }
        } catch (e: Exception) {
            Log.w(TAG, "写自举标记失败", e)
            false
        }
    }
}
