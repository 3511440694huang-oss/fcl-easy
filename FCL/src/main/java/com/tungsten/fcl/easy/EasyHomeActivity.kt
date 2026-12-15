package com.tungsten.fcl.easy

import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Bundle
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.lifecycle.lifecycleScope
import com.tungsten.fcl.R
import com.tungsten.fcl.setting.Accounts
import com.tungsten.fcl.setting.ConfigHolder
import com.tungsten.fcllibrary.component.FCLActivity
import com.tungsten.fcllibrary.component.dialog.EditDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 傻瓜首页。
 *
 * 一个 Activity 承担两个状态，靠 [setContentView] 换布局：
 *
 * - 状态 A「准备中 / 失败」：`activity_easy_boot.xml`，跑 [EasyBootstrap.run] 铺预置文件，
 *   进度、百分比、当前动作全部显示出来；失败就展示原因 + 重试按钮，点重试原地重跑。
 * - 状态 B「就绪」：`activity_easy_home.xml`，只有「开始游戏」和「安装新内容」。
 *
 * 入口判断：[EasyBootstrap.isPresetDone] 为 true 直接进 B，否则进 A。
 *
 * 线程模型：[EasyBootstrap.run] 是**同步阻塞**函数，必须放 IO 线程，它会在同一个线程上
 * 同步回调进度；本类在回调里把 UI 更新投递回主线程，所以任何时刻界面都有「正在…」文案，
 * 不会出现点了没反应的空白等待。
 *
 * 返回键：直接退出 App（[finishAffinity]），绝不回落到 FCL 的版本列表等技术界面。
 */
class EasyHomeActivity : FCLActivity() {

    private companion object {
        /** 状态 A：准备中 / 准备失败 */
        const val STATE_BOOT = 1

        /** 状态 B：就绪 */
        const val STATE_HOME = 2
    }

    private var state = STATE_BOOT

    /** 自举是否在跑，防止重试按钮连点重入 */
    private var booting = false

    /** 「开始游戏」是否已触发，防止连点拉起两个启动流程 */
    private var launching = false

    /** 是否处于前台（点开始游戏后 FCL 会自己拉起新界面，本页随即 onPause） */
    private var paused = false

    /** 起名流程连续失败次数：避免配置没准备好时无限弹窗 */
    private var nameFailures = 0

    // ---------- 状态 A 的控件 ----------
    private var bootTitle: TextView? = null
    private var bootBar: ProgressBar? = null
    private var bootPercent: TextView? = null
    private var bootMessage: TextView? = null
    private var bootDetail: TextView? = null
    private var bootRetry: View? = null

    // ---------- 状态 B 的控件 ----------
    private var easyPlay: View? = null
    private var easyInstall: View? = null
    private var easyStatus: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 返回键一律退出 App，不留在任何技术界面里
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                finishAffinity()
            }
        })

        applyRotation()
        // v1.13：Splash 已在 IO 线程算好就绪状态，这里直接用；没有 extra（极少数直接起
        // 本 Activity 的情况）才回退到磁盘判断，避免冷启动主线程读盘。
        val ready = if (intent.hasExtra(EasyContract.EXTRA_PRESET_READY)) {
            intent.getBooleanExtra(EasyContract.EXTRA_PRESET_READY, false)
        } else {
            EasyBootstrap.isPresetDone()
        }
        if (ready) {
            // 已经准备过：直接给首页，不再让用户看进度条
            afterReady()
        } else {
            enterBoot()
        }
    }

    override fun onResume() {
        super.onResume()
        paused = false
        // 从游戏或指令页回来：解除按钮锁，并刷新一次已装内容数
        launching = false
        easyPlay?.isEnabled = true
        if (state == STATE_HOME) {
            refreshStatus()
        }
    }

    override fun onPause() {
        super.onPause()
        paused = true
    }

    // ==================== 状态 A：准备 ====================

    /** 切到准备页并立刻开始自举 */
    private fun enterBoot() {
        state = STATE_BOOT
        setContentView(R.layout.activity_easy_boot)

        bootTitle = findViewById(R.id.bootTitle)
        bootBar = findViewById(R.id.bootBar)
        bootPercent = findViewById(R.id.bootPercent)
        bootMessage = findViewById(R.id.bootMessage)
        bootDetail = findViewById(R.id.bootDetail)
        bootRetry = findViewById(R.id.bootRetry)

        startBootstrap()
    }

    /**
     * 跑一次自举。[EasyBootstrap.run] 是阻塞函数，所以整段放 IO 线程；
     * 进度回调也在 IO 线程上，这里再投递回主线程刷界面。
     */
    private fun startBootstrap() {
        if (booting) return
        booting = true

        // 先把界面重置成「正在准备」，保证不会出现空白等待
        bootTitle?.setText(R.string.easy_boot_title)
        bootDetail?.visibility = View.GONE
        bootRetry?.visibility = View.GONE
        bootRetry?.setOnClickListener(null)
        bootMessage?.setText(R.string.easy_home_preparing)
        bootPercent?.text = "0%"
        bootBar?.progress = 0

        lifecycleScope.launch(Dispatchers.IO) {
            val ok = EasyBootstrap.run(applicationContext) { percent, message ->
                lifecycleScope.launch(Dispatchers.Main) {
                    if (!booting) return@launch
                    // v1.13：运行环境并行安装时进度回调可能乱序到达，只允许前进不允许倒退
                    val current = bootBar?.progress ?: 0
                    if (percent >= current) {
                        bootBar?.progress = percent
                        bootPercent?.text = "$percent%"
                        bootMessage?.text = message
                    }
                }
            }

            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                booting = false
                if (ok) {
                    afterReady()
                } else {
                    showBootFailed(EasyBootstrap.status().detail)
                }
            }
        }
    }

    /** 准备失败：把原因摆出来，并把重试按钮放出来（点重试原地重跑，不重建 Activity） */
    private fun showBootFailed(detail: String?) {
        state = STATE_BOOT
        bootTitle?.setText(R.string.easy_boot_failed)
        bootMessage?.setText(R.string.easy_boot_failed_hint)
        bootDetail?.text = detail ?: getString(R.string.easy_unknown_error)
        bootDetail?.visibility = View.VISIBLE
        bootRetry?.setOnClickListener { startBootstrap() }
        bootRetry?.visibility = View.VISIBLE
    }

    // ==================== 状态 B：就绪 ====================

    private fun showHome() {
        state = STATE_HOME
        booting = false
        setContentView(R.layout.activity_easy_home)

        easyStatus = findViewById(R.id.easyStatus)
        easyPlay = findViewById(R.id.easyPlay)
        easyInstall = findViewById(R.id.easyInstall)

        easyPlay?.setOnClickListener { onPlayClicked() }
        easyInstall?.setOnClickListener {
            startActivity(Intent(this, EasyCommandActivity::class.java))
        }
        findViewById<View?>(R.id.easyBrowse)?.setOnClickListener {
            startActivity(Intent(this, EasyModBrowserActivity::class.java))
        }
        applyRotation()
        findViewById<View?>(R.id.easyRotate)?.setOnClickListener {
            val prefs = getSharedPreferences(EasyContract.PREFS, MODE_PRIVATE)
            val next = (prefs.getInt("rotate_mode", 0) + 1) % 3
            prefs.edit().putInt("rotate_mode", next).apply()
            applyRotation()
        }
        // v1.13：刷新统一交给 onResume（onCreate 后系统必调一次 onResume），
        // 避免刚进首页时并发跑两遍目录统计。
    }

    /** 刷底部状态行：游戏版本 + 已装内容数 */
    private fun refreshStatus() {
        if (easyStatus == null) return
        val versionLine = getString(R.string.easy_home_status, EasyContract.BASE_VERSION)
        lifecycleScope.launch {
            val count = withContext(Dispatchers.IO) { countInstalled() }
            if (state != STATE_HOME) return@launch
            easyStatus?.text = versionLine + " · " +
                    getString(R.string.easy_home_status_mods, count)
        }
    }

    /**
     * 点「开始游戏」：先自检，讲不清前置条件就用 Toast 说人话，绝不点了没反应。
     */
    private fun onPlayClicked() {
        if (launching) return

        val reason = EasyLauncher.preflight()
        if (reason != null) {
            Toast.makeText(this, reason, Toast.LENGTH_LONG).show()
            return
        }

        launching = true
        easyPlay?.isEnabled = false
        if (!EasyLauncher.launch(this)) {
            launching = false
            easyPlay?.isEnabled = true
            return
        }

        // 兜底：万一 FCL 内部把启动流程吞掉了（异常只写日志），别让按钮一直灰着没反应。
        // 不能短于 FCL 真正拉起 JVMActivity 的时间：真机启动日志里点下到 JVMActivity 约 2 秒，
        // 1.2 秒就解锁会让用户在等待期连点出两个 JVM。
        easyPlay?.postDelayed({
            if (!paused && !isFinishing && !isDestroyed) {
                launching = false
                easyPlay?.isEnabled = true
            }
        }, 5000L)
    }

    // ==================== 横竖屏切换 ====================

    /**
     * 方向模式：0=自动（跟随手机重力） 1=锁横屏 2=锁竖屏，存在 easy prefs 里。
     * 点击工具栏右侧的「自动/横屏/竖屏」循环切换。
     */
    private fun applyRotation() {
        val prefs = getSharedPreferences(EasyContract.PREFS, MODE_PRIVATE)
        val mode = prefs.getInt("rotate_mode", 0)
        requestedOrientation = when (mode) {
            1 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            2 -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            else -> ActivityInfo.SCREEN_ORIENTATION_SENSOR
        }
        val label = when (mode) {
            1 -> R.string.easy_rotate_land
            2 -> R.string.easy_rotate_port
            else -> R.string.easy_rotate_auto
        }
        // onCreate 阶段布局还没加载，findViewById 会是 null，这里容错
        findViewById<TextView?>(R.id.easyRotate)?.text = getString(label)
    }

    // ==================== 首次起名 ====================

    /** 准备完成后：先给首页，再按需弹「起名字」 */
    private fun afterReady() {
        showHome()
        if (needAskName()) askName()
    }

    /**
     * 是否需要问用户名字。
     * - 完全没有账户 → 要问
     * - 只有我们预置的占位账户「玩家」且没问过 → 也要问（那是占位名，不是用户选的）
     */
    private fun needAskName(): Boolean {
        if (!EasyBootstrap.hasAccount()) return true
        val account = Accounts.getSelectedAccount()
        // 旧版本没有校验用户名，可能已经存了中文/空格名——服务端会直接拒绝，必须重问
        if (account != null && !EasyBootstrap.isValidUsername(account.username)) return true
        val prefs = getSharedPreferences(EasyContract.PREFS, MODE_PRIVATE)
        if (prefs.getBoolean("name_asked", false)) return false
        return account?.username == EasyContract.DEFAULT_PLAYER
    }

    /** 弹「给自己起个名字」，必须输入才能进游戏；取消则重新弹 */
    private fun askName() {
        val dialog = EditDialog(this, EasyContract.DEFAULT_PLAYER) { raw ->
            val name = raw.trim()
            if (!EasyBootstrap.isValidUsername(name)) {
                // 中文/空格/特殊符号会被服务端拒绝，这里就拦下来，别让他进游戏才崩
                Toast.makeText(this, R.string.easy_name_invalid, Toast.LENGTH_LONG).show()
                askName()
                return@EditDialog
            }
            if (EasyBootstrap.createOfflineAccount(name)) {
                nameFailures = 0
                getSharedPreferences(EasyContract.PREFS, MODE_PRIVATE)
                    .edit().putBoolean("name_asked", true).apply()
                refreshStatus()
                Toast.makeText(this, "名字设好了：$name", Toast.LENGTH_SHORT).show()
            } else if (!ConfigHolder.isInit() || nameFailures >= 3) {
                // v1.13：配置未初始化/连续失败时不再无限递归弹窗，直接给出可操作提示。
                nameFailures = 0
                Toast.makeText(
                    this,
                    "保存名字失败，请彻底关闭应用后重新打开；还不行请把 FCL/log/fcl.log 发给群主",
                    Toast.LENGTH_LONG
                ).show()
            } else {
                nameFailures++
                askName()
            }
        }
        dialog.setTitle(R.string.easy_name_title)
        runCatching {
            dialog.getEditText().hint = getString(R.string.easy_name_hint)
        }
        dialog.onCancelListener = { askName() }
        dialog.show()
    }

    // ==================== 统计 ====================

    /** 已装内容数：mods / 资源包 / 光影 三个目录里的条目总数 */
    private fun countInstalled(): Int {
        return countEntries(EasyPaths.modsDir) +
                countEntries(EasyPaths.resourcePacksDir) +
                countEntries(EasyPaths.shaderPacksDir)
    }

    private fun countEntries(dir: File): Int {
        val children = dir.listFiles() ?: return 0
        var count = 0
        for (child in children) {
            // 隐藏文件（含 FCL 自己的临时文件）不算内容
            if (child.name.startsWith(".")) continue
            // 资源包、光影经常是文件夹，里面空的就不算装上了
            if (child.isDirectory && child.listFiles()?.isEmpty() != false) continue
            count++
        }
        return count
    }
}
