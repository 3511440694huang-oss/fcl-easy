package com.tungsten.fcl.activity

import android.Manifest.permission
import android.annotation.SuppressLint
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.app.ActivityOptionsCompat
import androidx.core.content.ContextCompat
import androidx.core.content.edit
import androidx.core.net.toUri
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.lifecycleScope
import com.mio.JavaManager
import com.mio.manager.RendererManager
import com.mio.util.ImageUtil
import com.mio.util.getFileName
import com.mio.util.getSystemDnsServerAddresses
import com.tungsten.fcl.R
import com.tungsten.fcl.databinding.ActivitySplashBinding
import com.tungsten.fcl.easy.EasyBootstrap
import com.tungsten.fcl.easy.EasyContract
import com.tungsten.fcl.easy.EasyHomeActivity
import com.tungsten.fcl.fragment.EulaFragment
import com.tungsten.fcl.setting.ConfigHolder
import com.tungsten.fcl.setting.Controllers
import com.tungsten.fcl.util.LegalAgreement
import com.tungsten.fclauncher.utils.FCLPath
import com.tungsten.fclcore.util.Logging
import com.tungsten.fcllibrary.component.FCLActivity
import com.tungsten.fcllibrary.component.dialog.FCLAlertDialog
import com.tungsten.fcllibrary.component.theme.ThemeEngine
import com.tungsten.fcllibrary.util.LocaleUtils
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Paths
import java.util.Locale
import java.util.logging.Level

@SuppressLint("CustomSplashScreen")
class SplashActivity : FCLActivity() {
    var lwjgl: Boolean = false
    var cacio: Boolean = false
    var cacio17: Boolean = false
    var java8: Boolean = false
    var java17: Boolean = false
    var java21: Boolean = false
    var java25: Boolean = false
    var jna: Boolean = false
    lateinit var binding: ActivitySplashBinding
    private lateinit var sharedPreferences: SharedPreferences

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installSplashScreen()
        binding = ActivitySplashBinding.inflate(layoutInflater)
        sharedPreferences = getSharedPreferences("launcher", MODE_PRIVATE)
        setContentView(binding.root)
        ImageUtil.loadInto(
            binding.background, ThemeEngine.getInstance().getTheme().getBackground(this)
        )
        // 启动流程第一步：确认用户协议与隐私政策。同意前不申请权限、不联网
        if (LegalAgreement.isAccepted(this)) {
            showStorageNotice()
        } else {
            supportFragmentManager.beginTransaction()
                .setCustomAnimations(R.anim.frag_start_anim, R.anim.frag_stop_anim)
                .replace(R.id.fragment, EulaFragment::class.java, null)
                .commitAllowingStateLoss()
        }
    }

    /** 确认页点击同意后由 EulaFragment 回调：移除确认页，继续权限申请与初始化 */
    fun onLegalAgreementAccepted() {
        supportFragmentManager.findFragmentById(R.id.fragment)?.let {
            supportFragmentManager.beginTransaction().remove(it).commitAllowingStateLoss()
        }
        showStorageNotice()
    }

    /** 存储权限说明（仅首次）→ 权限检查 → 初始化 */
    private fun showStorageNotice() {
        if (sharedPreferences.getBoolean("isAgree", false)) {
            checkPermission()
        } else {
            FCLAlertDialog.Builder(this).apply {
                setCancelable(false)
                setAlertLevel(FCLAlertDialog.AlertLevel.ALERT)
                setMessage(getString(R.string.splash_agreement))
                setPositiveButton {
                    sharedPreferences.edit { putBoolean("isAgree", true) }
                    checkPermission()
                }
                setNegativeButton(getString(R.string.crash_reporter_close)) { finish() }
                create().show()
            }
        }
    }

    private fun checkPermission() {
        if (hasPermission()) {
            init()
            return
        }
        FCLAlertDialog.Builder(this).apply {
            setCancelable(false)
            setAlertLevel(FCLAlertDialog.AlertLevel.ALERT)
            setMessage(getString(R.string.splash_permission_msg))
            setPositiveButton { requestPermission() }
            setNegativeButton { finish() }
            create().show()
        }
    }

    private fun init() {
        val perfStart = System.nanoTime()
        lifecycleScope.launch {
            async(Dispatchers.IO) {
                FCLPath.loadPaths(this@SplashActivity)
                Logging.start(Paths.get(FCLPath.LOG_DIR))
                // v1.13: 一次性清掉 v1.12 及以前复制进应用私有缓存的原版资源/库副本。
                // 这些副本游戏不读，只占约 500MB 空间；清完后启动器也不再往里复制。
                cleanupLegacyCacheOnce()
                initState()
                Logging.LOG.info(
                    "EasyPerf splash-init: ${(System.nanoTime() - perfStart) / 1_000_000}ms"
                )
            }.await()
            // Easy 定制版：不再进入 FCL 的「运行库安装」页（它按 8 套运行库判断，而本项目只带
            // Java 21，全新安装会永远停在那一页）。运行库或预置文件缺失时直接进傻瓜首页，
            // 由 EasyHomeActivity 的 EasyBootstrap 全自动安装；这里只需完成 FCL 管理器初始化。
            enterLauncher(perfStart)
        }
    }

    /**
     * v1.13 一次性缓存清理。
     *
     * FCL 原版会把 assets/objects（约 445MB）和 libraries（约 80MB）复制到应用私有
     * cache/fclauncher/cache 与 cache/fclauncher/libraries。游戏只读 /storage 下的
     * 游戏目录，这些副本不参与启动；首次启动却要多拷贝 500MB 并长期占双份空间。
     * v1.13 起不再写入，这里把旧版本留下的副本清掉一次。全部是 disposable cache，
     * 清不掉（例如被占用）就保持标记为未完成，下次冷启动再试。
     */
    private fun cleanupLegacyCacheOnce() {
        if (sharedPreferences.getBoolean("easy_cache_v9_cleaned", false)) return
        try {
            val root = File(FCLPath.CACHE_DIR)
            val targets = listOf(File(root, "cache"), File(root, "libraries"))
            var done = true
            for (dir in targets) {
                if (!dir.exists()) continue
                if (!dir.deleteRecursively() && dir.exists()) done = false
            }
            if (done) {
                sharedPreferences.edit { putBoolean("easy_cache_v9_cleaned", true) }
            }
            Logging.LOG.info("EasyPerf legacy cache cleanup: " + if (done) "done" else "retry next start")
        } catch (e: Exception) {
            Logging.LOG.log(Level.WARNING, "legacy cache cleanup failed", e)
        }
    }

    fun enterLauncher(perfStart: Long = System.nanoTime()) {
        lifecycleScope.launch {
            var presetReady = false
            var homeIntent: Intent? = null
            withContext(Dispatchers.IO) {
                RendererManager.init(this@SplashActivity)
                JavaManager.init()
                Controllers.init()
                runCatching { ConfigHolder.init() }.exceptionOrNull()?.let {
                    Logging.LOG.log(Level.WARNING, "ConfigHolder.init failed", it)
                }
                // v1.13：在 IO 线程顺便判定是否已就绪，把结果通过 Intent 交给首页，
                // 首页 onCreate 就不必在主线程读 .easy_boot.json / 做 10 次 isFile。
                presetReady = EasyBootstrap.isPresetDone()
                // v1.13：整合包 intent 的拷贝也放到 IO，避免「打开方式」导入大文件时卡主线程。
                homeIntent = handleModpack(
                    Intent(this@SplashActivity, EasyHomeActivity::class.java)
                        .putExtra(EasyContract.EXTRA_PRESET_READY, presetReady)
                )
                Logging.LOG.info(
                    "EasyPerf splash-ready: ${(System.nanoTime() - perfStart) / 1_000_000}ms"
                )
            }
            // Easy 定制版：启动后进入傻瓜首页，而不是 FCL 原本的版本列表主界面。
            // MainActivity 仍保留（指令页/启动流程内部还会用到它的部分能力），但不再作为入口。
            startActivity(
                homeIntent!!,
                ActivityOptionsCompat.makeCustomAnimation(this@SplashActivity, 0, 0).toBundle()
            )
            finish()
        }
    }

    private fun handleModpack(newIntent: Intent): Intent {
        val intent = intent
        val action = intent.action
        val data = intent.data

        if (Intent.ACTION_VIEW == action && data != null) {
            try {
                val fileName = getFileName(this, data)
                val cacheFile = File(cacheDir, fileName)
                contentResolver.openInputStream(data)?.use { input ->
                    cacheFile.outputStream().use { output ->
                        input.copyTo(output)
                    }
                }
                newIntent.putExtra("modpack_cache_path", cacheFile.absolutePath)
            } catch (e: Exception) {
                Logging.LOG.log(
                    Level.WARNING, "Failed to handle modpack intent: ${e.message}"
                )
            }
        }
        return newIntent
    }

    private fun requestPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            try {
                Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                    data = "package:$packageName".toUri()
                    startActivityForResult(this) {
                        checkPermission()
                    }
                }
            } catch (_: Exception) {
                startActivityForResult(Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION)) {
                    checkPermission()
                }
            }
        } else {
            if (!ActivityCompat.shouldShowRequestPermissionRationale(
                    this, permission.WRITE_EXTERNAL_STORAGE
                ) || !ActivityCompat.shouldShowRequestPermissionRationale(
                    this, permission.READ_EXTERNAL_STORAGE
                )
            ) {
                requestPermissions(
                    arrayOf(
                        permission.WRITE_EXTERNAL_STORAGE, permission.READ_EXTERNAL_STORAGE
                    )
                ) {
                    checkPermission()
                }
            } else {
                Toast.makeText(this, R.string.splash_permission_settings_msg, Toast.LENGTH_LONG)
                    .show()
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                    data = "package:$packageName".toUri()
                    startActivityForResult(this) {
                        checkPermission()
                    }
                }
            }
        }
    }

    private fun hasPermission(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            return Environment.isExternalStorageManager()
        }
        return ContextCompat.checkSelfPermission(
            this, permission.READ_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED && ContextCompat.checkSelfPermission(
            this, permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun initState() {
        // v1.13：Easy 定制版不再进入 FCL「运行库安装」页，这里原先探测的
        // lwjgl/cacio/java21/jna 结果只被那个页面使用，属于每次冷启动的无效 IO；
        // 而且 RuntimeUtils.isLatest 的 Long.parseLong 遇到损坏的 version 文件会抛
        // NumberFormatException（外层只 catch IOException），会直接崩启动器。
        // 运行库是否完整现在由 EasyBootstrap.runtimeReady（带版本标记）负责。
        // 这里只保留游戏联网所需的 resolv.conf。
        try {
            val resolvFile = File(FCLPath.JAVA_PATH, "resolv.conf")
            val servers = buildSet {
                getSystemDnsServerAddresses()
                    // JNDI DNS 的 nameserver 解析无法处理裸 IPv6 地址，仅保留 IPv4
                    ?.filterNot { it.contains(':') }
                    ?.let { addAll(it) }

                // 按地区获取公共 DNS
                if (LocaleUtils.getSystemLocale().displayName != Locale.CHINA.displayName) {
                    add("1.1.1.1")
                    add("1.0.0.1")
                } else {
                    add("223.5.5.5")
                    add("119.29.29.29")
                }
            }
            Logging.LOG.log(Level.INFO, "Using DNS servers for game: $servers")
            val configText = servers.joinToString(separator = "\n") { "nameserver $it" }
            runCatching {
                // 配置文件不存在或内容不一致时覆写一次
                if (!resolvFile.exists() || resolvFile.readText().trim() != configText.trim()) {
                    resolvFile.writeText(configText)
                }
            }.onFailure {
                Logging.LOG.log(Level.WARNING, "Failed to create resolv.conf", it)
                resolvFile.delete()
            }
        } catch (e: Exception) {
            Logging.LOG.log(Level.WARNING, "Failed to prepare resolv.conf", e)
        }
    }
}
