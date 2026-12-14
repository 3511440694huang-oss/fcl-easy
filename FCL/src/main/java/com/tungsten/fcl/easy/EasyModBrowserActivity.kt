package com.tungsten.fcl.easy

import android.content.Context
import android.graphics.Rect
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.tungsten.fcl.R
import com.tungsten.fcl.easy.EasyModCatalog.CatalogError
import com.tungsten.fcl.easy.EasyModCatalog.ModPage
import com.tungsten.fcl.easy.EasyModCatalog.ModSummary
import com.tungsten.fcllibrary.component.FCLActivity
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference

/**
 * 「模组浏览」页：朋友不用记 mod 名，按分类逛、看热门、搜中文，点一下装上。
 *
 * 分工：
 * - 查什么、怎么排序、怎么模糊匹配 → [EasyModCatalog]（含本地中文名索引）
 * - 装（版本筛选 / SHA-1 校验 / 前置依赖递归） → [EasyCommandExecutor]，本页只负责
 *   拼一条等价的 `#装 <slug>` 指令丢给它，不自己下载、不自己落盘
 * - 本页只做三件事：拉数据、画列表、把「装」的结果翻译成按钮状态
 *
 * 线程模型：[EasyModCatalog] 的 suspend 函数内部自带线程切换，可以直接在主线程调；
 * [EasyCommandExecutor.run] 是阻塞的，必须放 IO 线程。页面销毁时 [EasyModCatalog.cancelAll]
 * 会断开还在飞的连接（HttpURLConnection 不认协程取消）。
 */
class EasyModBrowserActivity : FCLActivity() {

    private companion object {
        private const val TAG = "EasyModBrowser"

        /** 输入防抖：打字过程中不要每个字都发一次请求 */
        private const val SEARCH_DEBOUNCE_MS = 320L

        /** 距列表底部还有几个 item 时提前拉下一页 */
        private const val PRELOAD_DISTANCE = 4


    }

    private lateinit var search: EditText
    private lateinit var list: RecyclerView
    private lateinit var stateView: TextView
    private lateinit var retryView: TextView
    private lateinit var chipRow: LinearLayout
    // Google 深色色板：统一从 colors_easy.xml 取，别在这里写死十六进制
    private val colorAccent: Int by lazy { getColor(R.color.easy_accent) }
    private val colorOnAccent: Int by lazy { getColor(R.color.easy_on_accent) }
    private val colorTextSecondary: Int by lazy { getColor(R.color.easy_text_secondary) }

    private lateinit var adapter: ModAdapter

    /** 与 [EasyModCatalog.CATEGORIES] 一一对应的 chip，第 0 个是「热门」 */
    private val chipViews = ArrayList<TextView>()

    /** 当前分类 id；null = 热门（不过滤） */
    private var category: String? = null

    /** 当前输入框里的关键词（已 trim 之前的原样文本） */
    private var searchKeyword = ""

    private var page = 0
    private var hasMore = true
    private var loading = false

    /** 每次「重新查询」自增，旧请求回来时对不上就丢掉，避免结果串台 */
    private var requestToken = 0

    /** 清空输入框时代码自己触发的变化，不要再当成用户输入 */
    private var ignoreTextChange = false

    private var loadJob: Job? = null
    private var debounceJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        EasyModCatalog.init(this)
        setContentView(R.layout.activity_easy_mod_browser)

        search = findViewById(R.id.easySearch)
        list = findViewById(R.id.easyList)
        stateView = findViewById(R.id.easyState)
        retryView = findViewById(R.id.easyRetry)
        chipRow = findViewById(R.id.easyChipRow)

        search.hint = getString(R.string.easy_mod_search_hint)
        search.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                hideKeyboard()
                reload()
                true
            } else {
                false
            }
        }
        search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(text: CharSequence?, start: Int, count: Int, after: Int) = Unit
            override fun onTextChanged(text: CharSequence?, start: Int, before: Int, count: Int) = Unit
            override fun afterTextChanged(text: Editable?) {
                if (ignoreTextChange) return
                val current = text?.toString().orEmpty()
                if (current == searchKeyword) return
                searchKeyword = current
                // 一旦开始打关键词，就按「全站搜索」处理，把分类过滤让出来
                if (current.isNotEmpty() && category != null) {
                    category = null
                    updateChipStyles(0)
                }
                scheduleSearch()
            }
        })

        findViewById<View>(R.id.easyBack).setOnClickListener { finish() }
        retryView.setOnClickListener { reload() }

        adapter = ModAdapter { item -> install(item) }
        list.layoutManager = LinearLayoutManager(this)
        list.adapter = adapter
        list.setHasFixedSize(true)
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                if (dy <= 0) return
                val manager = recyclerView.layoutManager as? LinearLayoutManager ?: return
                if (manager.findLastVisibleItemPosition() >= adapter.itemCount - PRELOAD_DISTANCE) {
                    loadPage()
                }
            }
        })

        buildChips()
        // 中文名索引第一次读要几百毫秒，趁列表还在加载先把它塞进内存，
        // 朋友打出第一个字时就不会卡一下
        lifecycleScope.launch(Dispatchers.IO) { EasyModCatalog.warmUp(applicationContext) }
        reload()
    }

    override fun onDestroy() {
        // 页面没了就不再等这些请求，直接断开（否则协程取消后连接还会吊到超时）
        EasyModCatalog.cancelAll()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ 分类

    private fun buildChips() {
        chipRow.removeAllViews()
        chipViews.clear()
        addChip(getString(R.string.easy_mod_hot))
        for ((_, label) in EasyModCatalog.CATEGORIES) addChip(label)
        updateChipStyles(0)
    }

    private fun addChip(label: String) {
        val index = chipViews.size
        val chip = TextView(this)
        // 40dp 触摸热区；easy_chip*.xml 背景上下各缩 4dp，可视胶囊 32dp（Chrome 规范）
        val params = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            dp(40)
        )
        if (index > 0) params.marginStart = dp(8)
        chip.layoutParams = params
        chip.text = label
        chip.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        chip.gravity = Gravity.CENTER
        chip.setPadding(dp(16), 0, dp(16), 0)
        chip.isClickable = true
        chip.isFocusable = true
        chip.setBackgroundResource(R.drawable.easy_chip)
        chip.setTextColor(colorTextSecondary)
        chip.setOnClickListener { onChipClicked(index) }
        chipViews.add(chip)
        chipRow.addView(chip)
    }

    private fun onChipClicked(index: Int) {
        hideKeyboard()
        val next = if (index == 0) null else EasyModCatalog.CATEGORIES.getOrNull(index - 1)?.first
        val changed = next != category
        val wasSearching = searchKeyword.isNotEmpty()
        category = next
        updateChipStyles(index)
        if (search.text.isNotEmpty()) {
            ignoreTextChange = true
            search.setText("")
            ignoreTextChange = false
            searchKeyword = ""
        }
        if (changed || wasSearching || adapter.itemCount == 0) reload()
    }

    /** 选中态：强调色底 + on-accent 字；未选中：深灰底浅灰字。顺手把选中项滚进可视区。 */
    private fun updateChipStyles(selected: Int) {
        for ((index, chip) in chipViews.withIndex()) {
            val on = index == selected
            chip.setBackgroundResource(if (on) R.drawable.easy_chip_on else R.drawable.easy_chip)
            chip.setTextColor(if (on) colorOnAccent else colorTextSecondary)
        }
        chipViews.getOrNull(selected)?.let { chip ->
            chip.post {
                val rect = Rect(0, 0, chip.width, chip.height)
                chip.requestRectangleOnScreen(rect, true)
            }
        }
    }

    // ------------------------------------------------------------------ 加载

    private fun scheduleSearch() {
        debounceJob?.cancel()
        debounceJob = lifecycleScope.launch {
            delay(SEARCH_DEBOUNCE_MS)
            reload()
        }
    }

    /** 从头查一次：清列表、回到第一页 */
    private fun reload() {
        if (isFinishingOrDestroyed()) return
        debounceJob?.cancel()
        loadJob?.cancel()
        // 旧请求的连接直接断开，不然它要卡到读超时才退出
        EasyModCatalog.cancelAll()
        requestToken++
        loading = false
        page = 0
        hasMore = true
        adapter.clear()
        showState(getString(R.string.easy_mod_loading), showRetry = false)
        loadPage()
    }

    /**
     * 拉一页。[reload] 之后调就是第一页，滚动到底调就是下一页。
     * 结果回来时用 [requestToken] 对一下，过期就丢（用户已经换了关键词/分类）。
     */
    private fun loadPage() {
        if (loading || !hasMore || isFinishingOrDestroyed()) return
        loading = true
        val token = requestToken
        val keyword = searchKeyword.trim()
        val selected = category
        val target = page

        loadJob = lifecycleScope.launch {
            val result: ModPage? = try {
                if (keyword.isEmpty()) {
                    EasyModCatalog.hotPage(selected, target)
                } else {
                    EasyModCatalog.searchPage(keyword, target)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "加载列表失败", t)
                null
            }

            // 用户已经换了条件、页面已经关了：结果作废
            if (token != requestToken || isFinishingOrDestroyed()) return@launch
            loading = false

            if (result == null) {
                hasMore = false
                if (adapter.itemCount == 0) showState(getString(R.string.easy_unknown_error), true)
                return@launch
            }

            val error = result.error
            if (error != null && result.items.isEmpty()) {
                hasMore = false
                // 第一页就失败：整页给错误态；翻页失败：列表留着，只弹个提示
                if (adapter.itemCount == 0) {
                    showState(errorText(error), true)
                } else {
                    toast(errorText(error))
                }
                return@launch
            }

            adapter.append(result.items)
            page = target + 1
            hasMore = result.hasMore
            if (adapter.itemCount == 0) {
                showState(getString(R.string.easy_mod_empty), showRetry = false)
            } else {
                showState(null, showRetry = false)
            }
            if (error != null) {
                // 翻页时网络断了：已有内容留在屏幕上，只提示一下
                toast(errorText(error))
                hasMore = false
            }
        }
    }

    private fun errorText(error: CatalogError): String = when (error) {
        CatalogError.NETWORK -> getString(R.string.easy_err_network)
        CatalogError.SERVER, CatalogError.PARSE -> getString(R.string.easy_err_download)
        CatalogError.CANCELLED -> getString(R.string.easy_loading)
    }

    private fun showState(text: String?, showRetry: Boolean) {
        if (isFinishingOrDestroyed()) return
        if (text == null) {
            stateView.visibility = View.GONE
            retryView.visibility = View.GONE
        } else {
            stateView.text = text
            stateView.visibility = View.VISIBLE
            retryView.visibility = if (showRetry) View.VISIBLE else View.GONE
        }
    }

    // ------------------------------------------------------------------ 安装

    /**
     * 点「安装」：把这一条拼成 `#装 <slug>` 交给 [EasyCommandExecutor]。
     *
     * 走 executor 而不是自己下载的原因：
     * 1. 它会按实例的 MC 版本 + fabric 加载器筛兼容版本（装错版本会开不了游戏）；
     * 2. 它下载完校验 SHA-1（坏文件不落盘）；
     * 3. 它会递归装 required 前置（装了模组缺前置会崩）。
     */
    private fun install(item: ModSummary) {
        val slug = item.slug
        if (slug.isEmpty()) return
        if (adapter.isInstalling(slug) || adapter.isInstalled(slug)) return

        adapter.setInstalling(slug, true)
        val lastMessage = AtomicReference("")

        lifecycleScope.launch {
            val summary = try {
                withContext(Dispatchers.IO) {
                    EasyCommandExecutor.run(
                        context = applicationContext,
                        instructions = listOf(installInstruction(slug)),
                        onProgress = { _, message ->
                            if (message.isNotEmpty()) lastMessage.set(message)
                        },
                        onLine = { _, line ->
                            if (line.isNotEmpty()) lastMessage.set(line)
                        }
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "安装异常：$slug", t)
                null
            }

            adapter.setInstalling(slug, false)
            if (isFinishingOrDestroyed()) return@launch

            if (summary != null && summary.okLines > 0) {
                adapter.markInstalled(slug)
                toast(getString(R.string.easy_mod_install_done))
            } else {
                val reason = lastMessage.get()
                toast(reason.ifEmpty { getString(R.string.easy_unknown_error) })
            }
        }
    }

    /** 等价于用户在指令页粘一行 `#装 <slug>`，只是不经过文本解析 */
    private fun installInstruction(slug: String): Instruction.Command = Instruction.Command(
        line = 1,
        raw = "#装 $slug",
        action = EasyAction.INSTALL,
        items = listOf(EasyItem(EasyItemType.MOD, slug, null)),
        args = emptyList()
    )

    // ------------------------------------------------------------------ 适配器

    /**
     * 列表适配器。三件事：绑定一行、记住「安装中/已装」、挡住重复点击。
     * 每次 [RecyclerView.Adapter.onBindViewHolder] 都按状态集重画按钮，复用行不会串状态。
     */
    private inner class ModAdapter(
        private val onInstall: (ModSummary) -> Unit
    ) : RecyclerView.Adapter<ModAdapter.Holder>() {

        private val items = ArrayList<ModSummary>()
        private val slugs = LinkedHashSet<String>()
        private val installing = HashSet<String>()
        private val installedNow = HashSet<String>()

        fun clear() {
            if (items.isEmpty()) return
            items.clear()
            slugs.clear()
            notifyDataSetChanged()
        }

        fun append(newItems: List<ModSummary>) {
            if (newItems.isEmpty()) return
            val start = items.size
            var added = 0
            for (item in newItems) {
                if (!slugs.add(item.slug)) continue
                items.add(item)
                added++
            }
            if (added > 0) notifyItemRangeInserted(start, added)
        }

        fun isInstalling(slug: String): Boolean = installing.contains(slug)

        fun isInstalled(slug: String): Boolean =
            installedNow.contains(slug) || items.any { it.slug == slug && it.installed }

        fun setInstalling(slug: String, value: Boolean) {
            if (value) installing.add(slug) else installing.remove(slug)
            notifyBySlug(slug)
        }

        fun markInstalled(slug: String) {
            installing.remove(slug)
            installedNow.add(slug)
            notifyBySlug(slug)
        }

        private fun notifyBySlug(slug: String) {
            val index = items.indexOfFirst { it.slug == slug }
            if (index >= 0) notifyItemChanged(index)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val view = layoutInflater.inflate(R.layout.item_easy_mod, parent, false)
            return Holder(view)
        }

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: Holder, position: Int) {
            val item = items[position]
            holder.title.text = item.title
            holder.description.text = item.description
            holder.downloads.text = downloadsText(item.downloads)

            val installingNow = installing.contains(item.slug)
            val done = item.installed || installedNow.contains(item.slug)
            when {
                installingNow -> {
                    holder.action.text = getString(R.string.easy_mod_installing)
                    holder.action.setTextColor(colorTextSecondary)
                    holder.action.isEnabled = false
                }

                done -> {
                    holder.action.text = getString(R.string.easy_mod_installed)
                    holder.action.setTextColor(colorTextSecondary)
                    holder.action.isEnabled = false
                }

                else -> {
                    holder.action.text = getString(R.string.easy_mod_install)
                    holder.action.setTextColor(colorAccent)
                    holder.action.isEnabled = true
                }
            }

            val iconUrl = item.iconUrl
            if (iconUrl.isNullOrEmpty()) {
                Glide.with(holder.icon).clear(holder.icon)
            } else {
                Glide.with(holder.icon).load(iconUrl).centerCrop().into(holder.icon)
            }

            // 整行也能点：手机上点 64dp 的整行比点 40dp 的小按钮容易
            holder.itemView.setOnClickListener {
                if (holder.action.isEnabled) onInstall(item)
            }
            holder.action.setOnClickListener {
                if (holder.action.isEnabled) onInstall(item)
            }
        }

        inner class Holder(view: View) : RecyclerView.ViewHolder(view) {
            val icon: ImageView = view.findViewById(R.id.modIcon)
            val title: TextView = view.findViewById(R.id.modTitle)
            val description: TextView = view.findViewById(R.id.modDesc)
            val downloads: TextView = view.findViewById(R.id.modDownloads)
            val action: TextView = view.findViewById(R.id.modAction)
        }
    }

    /** 下载量按中文习惯缩写：264402617 → 2.6亿 */
    private fun downloadsText(value: Long): String {
        val text = when {
            value >= 100_000_000L -> String.format(Locale.CHINA, "%.1f亿", value / 100_000_000.0)
            value >= 10_000L -> String.format(Locale.CHINA, "%.1f万", value / 10_000.0)
            value <= 0L -> "0"
            else -> value.toString()
        }
        return getString(R.string.easy_mod_downloads, text)
    }

    // ------------------------------------------------------------------ 杂项

    private fun dp(value: Int): Int =
        (value * resources.displayMetrics.density + 0.5f).toInt()

    private fun toast(text: String) {
        if (isFinishingOrDestroyed() || text.isEmpty()) return
        Toast.makeText(this, text, Toast.LENGTH_LONG).show()
    }

    private fun hideKeyboard() {
        try {
            val manager = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
            manager?.hideSoftInputFromWindow(search.windowToken, 0)
        } catch (t: Throwable) {
            Log.w(TAG, "收起键盘失败", t)
        }
    }

    private fun isFinishingOrDestroyed(): Boolean = isFinishing || isDestroyed
}
