package com.tungsten.fcl.easy

import android.content.Context
import android.util.Log
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.google.gson.JsonPrimitive
import com.google.gson.JsonSyntaxException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.nio.charset.StandardCharsets
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * 模组浏览页的数据层：Modrinth 搜索/排行 + 本地中文名索引模糊匹配。
 *
 * 三条设计线：
 *
 * 1. **只读不装**。这一层不下载、不落盘、不校验文件，所有「装」的动作都由
 *    [EasyCommandExecutor] 负责（版本兼容筛选、SHA-1 校验、前置依赖递归都在那边）。
 *    本层只回答「有哪些 mod、叫什么、多少下载量、装没装」。
 * 2. **错误不外抛**。网络/解析失败一律翻译成 [CatalogError] 放进 [ModPage]，
 *    UI 只需要按枚举出中文，不需要 try/catch，也不会出现崩到用户脸上的堆栈。
 * 3. **中文优先**。Modrinth 自己不做中文检索（实测「旅行者背包」永远 0 结果），
 *    所以中文名一律走本地 `assets/addon/mod.csv`，命中 slug 后再回 Modrinth 取详情。
 *
 * 线程模型：所有 `suspend` 函数内部自带线程切换，可以**直接在主线程调用**；
 * 页面退出时调 [cancelAll] 断开还在飞的连接。
 */
object EasyModCatalog {

    private const val TAG = "EasyModCatalog"

    /** 一页 20 条，滚到底再拉下一页 */
    const val PAGE_SIZE = 20

    /** Modrinth 官方接口（国内实测直连可用，不需要代理） */
    private const val API_BASE = "https://api.modrinth.com/v2"

    /** Modrinth 要求带 UA，Android 默认 UA 会被回 403 */
    private const val USER_AGENT = "FCL-Easy/1.0"

    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val READ_TIMEOUT_MS = 20_000

    /** 一次搜索最多补几条本地命中（本地命中要回 Modrinth 查下载量，不能太多） */
    private const val LOCAL_MATCH_LIMIT = 8

    /** 一次批量查项目最多带多少个 id */
    private const val PROJECT_BATCH_LIMIT = 12

    // ------------------------------------------------------------ 分类中文名

    /**
     * Modrinth 的 19 个模组分类（`GET /v2/tag/category` 里 `project_type == "mod"` 的那批）
     * → 中文名。顺序就是页面上 chips 的顺序。「热门」不放这里，它是「不带分类过滤」。
     *
     * 中文名尽量用 MC 圈内的叫法（optimization=优化、library=前置库），不用直译。
     */
    val CATEGORIES: List<Pair<String, String>> = listOf(
        "optimization" to "优化",
        "technology" to "科技",
        "magic" to "魔法",
        "adventure" to "冒险",
        "decoration" to "装饰",
        "worldgen" to "世界生成",
        "mobs" to "生物",
        "storage" to "存储",
        "equipment" to "装备",
        "food" to "食物",
        "library" to "前置库",
        "utility" to "实用",
        "management" to "管理",
        "transportation" to "交通",
        "game-mechanics" to "机制",
        "minigame" to "小游戏",
        "economy" to "经济",
        "social" to "社交",
        "cursed" to "整活"
    )

    /** 分类 id → 中文名（chips 之外的场景用） */
    val CATEGORY_LABELS: Map<String, String> = LinkedHashMap<String, String>(32).apply {
        for ((id, label) in CATEGORIES) put(id, label)
    }

    /** 分类 id 的中文名；不认识的 id 原样返回 */
    fun categoryLabel(id: String): String = CATEGORY_LABELS[id] ?: id

    // ---------------------------------------------------------------- 对外数据

    /**
     * 列表里的一行。
     *
     * @param title 优先显示中文别名（本地 CSV 有中文名时），没有就显示 Modrinth 的英文原名
     * @param installed 该 mod 现在是否已经在 mods/ 目录里
     */
    data class ModSummary(
        val slug: String,
        val title: String,
        val description: String,
        val downloads: Long,
        val iconUrl: String?,
        val installed: Boolean
    )

    /** 一页结果。[error] 非空表示这一页是失败的，[items] 可能是空也可能是本地命中。 */
    data class ModPage(
        val items: List<ModSummary>,
        val total: Int,
        val hasMore: Boolean,
        val error: CatalogError?
    )

    /** 失败原因，UI 按枚举出中文，不展示技术细节 */
    enum class CatalogError {
        /** 断网、DNS 失败、超时 */
        NETWORK,

        /** 服务端回非 2xx */
        SERVER,

        /** 返回的 JSON 不是预期结构 */
        PARSE,

        /** 页面退出导致的主动取消 */
        CANCELLED
    }

    // ---------------------------------------------------------------- 生命周期

    @Volatile
    private var appContext: Context? = null

    /** 页面 onCreate 里调一次，之后所有 API 都不再需要 Context 参数 */
    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun requireContext(): Context = appContext
        ?: throw IllegalStateException("EasyModCatalog.init(context) 还没调用")

    /** 正在飞的连接，页面退出时逐个断开（HttpURLConnection 不认协程取消，只能 disconnect） */
    private val liveConnections: MutableSet<HttpURLConnection> =
        Collections.newSetFromMap(ConcurrentHashMap<HttpURLConnection, Boolean>())

    /**
     * 断开本层所有进行中的请求。
     * 页面 [android.app.Activity.onDestroy] 里调用；之后本层仍可继续正常使用。
     */
    fun cancelAll() {
        // 先拷一份再断，避免遍历时集合被 finally 修改
        for (connection in liveConnections.toList()) {
            try {
                connection.disconnect()
            } catch (t: Throwable) {
                Log.w(TAG, "断开连接失败", t)
            }
        }
        liveConnections.clear()
    }

    // ---------------------------------------------------------------- 对外 API

    /**
     * 热门排行（按下载量倒序）。
     *
     * @param category Modrinth 分类 id，null 表示全部分类
     * @param page 从 0 开始
     * @return 失败时是空列表（要区分「没结果」和「网络失败」请用 [hotPage]）
     */
    suspend fun hot(category: String?, page: Int): List<ModSummary> = hotPage(category, page).items

    /** 热门排行，带总数/还有没有下一页/失败原因 */
    suspend fun hotPage(category: String?, page: Int): ModPage {
        val context = requireContext()
        val safePage = page.coerceAtLeast(0)
        val remote = fetchPage(query = "", index = INDEX_DOWNLOADS, category = category, page = safePage)
        return ModPage(
            items = decorate(context, remote.items),
            total = remote.total,
            hasMore = remote.error == null && (safePage + 1) * PAGE_SIZE < remote.total,
            error = remote.error
        )
    }

    /**
     * 关键词搜索。[keyword] 为空时退回 [hot]。
     *
     * 结果 = 本地中文/英文名模糊命中（回查 Modrinth 详情）∪ Modrinth 远程搜索，去重后按下载量降序。
     */
    suspend fun search(keyword: String, page: Int): List<ModSummary> = searchPage(keyword, page).items

    /** 关键词搜索，带分页与失败原因 */
    suspend fun searchPage(keyword: String, page: Int): ModPage {
        val context = requireContext()
        val query = keyword.trim()
        if (query.isEmpty()) return hotPage(null, page)

        val safePage = page.coerceAtLeast(0)
        val remote = fetchPage(query = query, index = INDEX_RELEVANCE, category = null, page = safePage)
        // 本地命中只在第一页补，翻页靠远程继续
        val local = if (safePage == 0) localProjects(context, query) else emptyList()
        return ModPage(
            items = decorate(context, merge(local, remote.items)),
            total = remote.total,
            hasMore = remote.error == null && (safePage + 1) * PAGE_SIZE < remote.total,
            error = remote.error
        )
    }

    /**
     * 本地索引是否已经就绪（页面可据此提前预热，避免第一次搜索卡一下）。
     * 想在后台线程调用。
     */
    fun warmUp(context: Context) {
        localIndex(context)
    }

    // ---------------------------------------------------------------- 远程请求

    /** 远程一页的中间结果 */
    private class RemotePage(val items: List<ModSummary>, val total: Int, val error: CatalogError?)

    private suspend fun fetchPage(
        query: String,
        index: String,
        category: String?,
        page: Int
    ): RemotePage = withContext(Dispatchers.IO) {
        val url = searchUrl(query, index, category, page)
        try {
            parseSearch(getJson(url))
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "拉 Modrinth 列表失败：$url", t)
            RemotePage(emptyList(), 0, errorOf(t))
        }
    }

    private fun searchUrl(query: String, index: String, category: String?, page: Int): String =
        StringBuilder(256)
            .append(API_BASE)
            .append("/search?query=").append(encode(query))
            .append("&limit=").append(PAGE_SIZE)
            .append("&offset=").append(page * PAGE_SIZE)
            .append("&index=").append(index)
            .append("&facets=").append(encode(facets(category)))
            .toString()

    /**
     * 组 facets。外层数组是 AND，内层数组是 OR。
     * 固定三个面：只要模组、只要 [EasyContract.BASE_VERSION]、只要 fabric 加载器；
     * 选了分类再加一个 `categories:<id>`。
     */
    private fun facets(category: String?): String {
        val outer = JsonArray()
        outer.add(facetGroup("project_type:mod"))
        outer.add(facetGroup("versions:" + EasyContract.BASE_VERSION))
        outer.add(facetGroup("categories:fabric"))
        if (!category.isNullOrBlank()) {
            outer.add(facetGroup("categories:" + category))
        }
        return outer.toString()
    }

    private fun facetGroup(value: String): JsonArray = JsonArray().apply { add(JsonPrimitive(value)) }

    private fun parseSearch(json: JsonElement): RemotePage {
        val root = json.takeIf { it.isJsonObject }?.asJsonObject
            ?: return RemotePage(emptyList(), 0, CatalogError.PARSE)
        val hits = root.arr("hits") ?: return RemotePage(emptyList(), 0, CatalogError.PARSE)
        val total = root.get("total_hits")
            ?.takeIf { it.isJsonPrimitive }
            ?.let { runCatching { it.asInt }.getOrNull() }
            ?: 0
        return RemotePage(hits.mapNotNull { toSummary(it) }, total, null)
    }

    /** 批量按 slug 取项目详情（本地中文名命中后用这个补下载量、图标、简介） */
    private suspend fun fetchProjects(slugs: List<String>): List<ModSummary> =
        withContext(Dispatchers.IO) {
            if (slugs.isEmpty()) return@withContext emptyList()
            val ids = JsonArray()
            for (slug in slugs.distinct().take(PROJECT_BATCH_LIMIT)) ids.add(JsonPrimitive(slug))
            val json = getJson(API_BASE + "/projects?ids=" + encode(ids.toString()))
            if (!json.isJsonArray) return@withContext emptyList()
            json.asJsonArray.mapNotNull { toSummary(it) }
        }

    private fun toSummary(element: JsonElement): ModSummary? {
        if (!element.isJsonObject) return null
        val json = element.asJsonObject
        val slug = json.str("slug").ifEmpty { json.str("project_id") }
        if (slug.isEmpty()) return null
        val downloads = json.get("downloads")
            ?.takeIf { it.isJsonPrimitive }
            ?.let { runCatching { it.asLong }.getOrNull() }
            ?: 0L
        return ModSummary(
            slug = slug,
            title = json.str("title").ifEmpty { slug },
            description = json.str("description"),
            downloads = downloads,
            iconUrl = json.get("icon_url")?.takeIf { it.isJsonPrimitive }?.asString?.ifEmpty { null },
            installed = false
        )
    }

    // ---------------------------------------------------------- 本地索引与融合

    /**
     * 本地模糊命中：先本地排名，再回 Modrinth 拿详情。
     *
     * 拿不到详情也要把本地结果摆出来（标题用 CSV 里的中文名），这样断网时
     * 中文搜索依然能用，只是没有简介/图标/下载量。
     */
    private suspend fun localProjects(context: Context, keyword: String): List<ModSummary> {
        val matches: List<ModMatchEntry> = withContext(Dispatchers.IO) {
            val index = localIndex(context)
            if (index.entries.isEmpty()) return@withContext emptyList<ModMatchEntry>()
            ModMatcher.rank(keyword, index.entries, LOCAL_MATCH_LIMIT)
        }
        if (matches.isEmpty()) return emptyList()

        val remote = try {
            fetchProjects(matches.map { it.entry.slug })
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            Log.w(TAG, "本地命中回查 Modrinth 失败，先用本地信息顶上", t)
            emptyList()
        }
        val bySlug = HashMap<String, ModSummary>(remote.size)
        for (item in remote) bySlug[item.slug.lowercase()] = item

        return matches.map { match ->
            bySlug[match.entry.slug.lowercase()] ?: ModSummary(
                slug = match.entry.slug,
                title = match.entry.displayName,
                description = match.entry.englishName,
                downloads = 0L,
                iconUrl = null,
                installed = false
            )
        }
    }

    /** 本地命中与远程结果合并去重（slug 为准，本地优先），按下载量降序 */
    private fun merge(local: List<ModSummary>, remote: List<ModSummary>): List<ModSummary> {
        if (local.isEmpty()) return remote
        val bySlug = LinkedHashMap<String, ModSummary>(remote.size + local.size)
        for (item in local) bySlug[item.slug.lowercase()] = item
        for (item in remote) bySlug.putIfAbsent(item.slug.lowercase(), item)
        return bySlug.values.sortedByDescending { it.downloads }
    }

    /**
     * 补两件事：中文别名 + 是否已装。
     * 中文别名来自本地 CSV；已装状态来自 `.easy_installed.json` 清单 + mods/ 目录里的文件名。
     */
    private suspend fun decorate(context: Context, items: List<ModSummary>): List<ModSummary> =
        withContext(Dispatchers.IO) {
            if (items.isEmpty()) return@withContext items
            val alias = localIndex(context).bySlug
            val installed = installedKeys()
            items.map { item ->
                val chinese = alias[item.slug.lowercase()]?.entry?.chineseName.orEmpty()
                item.copy(
                    title = chinese.ifEmpty { item.title },
                    installed = isInstalled(item.slug, installed)
                )
            }
        }

    // ------------------------------------------------------------ 已装状态

    /** 已装判定用的两个集合：清单里的 slug、mods/ 目录里的文件名（已归一化） */
    private class InstalledKeys(val slugs: Set<String>, val fileNames: Set<String>)

    private fun installedKeys(): InstalledKeys {
        val slugs = HashSet<String>(64)
        val manifest = EasyPaths.installedManifest
        if (manifest.isFile) {
            try {
                val root = JsonParser.parseString(manifest.readText())
                val entries = if (root.isJsonObject) root.asJsonObject.arr("entries") else null
                if (entries != null) {
                    for (element in entries) {
                        if (!element.isJsonObject) continue
                        val json = element.asJsonObject
                        if (json.str("type") != "mod") continue
                        val slug = json.str("slug")
                        if (slug.isNotEmpty()) slugs.add(slug.lowercase())
                    }
                }
            } catch (t: Throwable) {
                // 清单坏了不影响浏览，退化成只看文件名
                Log.w(TAG, "已装清单读不出来", t)
            }
        }

        val fileNames = HashSet<String>(32)
        val children = EasyPaths.modsDir.listFiles()
        if (children != null) {
            for (child in children) {
                if (!child.isFile) continue
                val name = child.name
                if (name.startsWith(".")) continue
                if (name.endsWith(".part") || name.endsWith(".tmp")) continue
                // `.disabled` 是 #卸 卸下来的，不算装了
                if (name.endsWith(".disabled")) continue
                fileNames.add(normalizeFileName(name))
            }
        }
        return InstalledKeys(slugs, fileNames)
    }

    /**
     * 文件名归一化：只留字母数字并小写。
     * `travelers-backpack-2.0.1.jar` 与 slug `travelersbackpack` 能对上。
     */
    private fun normalizeFileName(name: String): String {
        val builder = StringBuilder(name.length)
        for (ch in name) {
            if (ch.isLetterOrDigit()) builder.append(ch.lowercaseChar())
        }
        return builder.toString()
    }

    private fun isInstalled(slug: String, keys: InstalledKeys): Boolean {
        if (slug.isEmpty()) return false
        if (keys.slugs.contains(slug.lowercase())) return true
        val normalized = normalizeFileName(slug)
        if (normalized.isEmpty()) return false
        for (fileName in keys.fileNames) {
            if (fileName == normalized) return true
            // 太短的 slug 用前缀匹配容易误判（比如 `ja` 命中 `jade`），只做精确
            if (normalized.length >= 4 && fileName.startsWith(normalized)) return true
        }
        return false
    }

    // ------------------------------------------------------------ 本地索引

    private class LocalIndex(val entries: List<ModMatchEntry>, val bySlug: Map<String, ModMatchEntry>)

    @Volatile
    private var localIndexCache: LocalIndex? = null

    private val LOCAL_INDEX_LOCK = Any()

    /**
     * 读 `assets/addon/mod.csv`（31626 行，14831 个带 Modrinth slug）建模糊匹配索引。
     * 首次约几百毫秒，之后一直缓存。
     *
     * 解析复用 cmd-agent 的 [EasyModIndex.parseRow]（它已经处理了 `#` 注释、`\,` 转义、列号），
     * 这里只额外缓存「归一化后的匹配键」，避免每次搜索重复 normalize。
     */
    private fun localIndex(context: Context): LocalIndex {
        localIndexCache?.let { return it }
        synchronized(LOCAL_INDEX_LOCK) {
            localIndexCache?.let { return it }
            val entries = ArrayList<ModMatchEntry>(1 shl 14)
            val bySlug = HashMap<String, ModMatchEntry>(1 shl 14)
            try {
                context.applicationContext.assets.open(EasyModIndex.ASSET).use { stream ->
                    BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8), 1 shl 16).use { reader ->
                        for (line in reader.lineSequence()) {
                            val parsed = EasyModIndex.parseRow(line) ?: continue
                            // 没有 Modrinth slug 的行（只有 curseforge id）没法回查，直接跳过
                            if (parsed.slug.isEmpty()) continue
                            val key = parsed.slug.lowercase()
                            if (bySlug.containsKey(key)) continue
                            val entry = ModMatchEntry(parsed)
                            bySlug[key] = entry
                            entries.add(entry)
                        }
                    }
                }
            } catch (t: Throwable) {
                Log.w(TAG, "读不到本地中文名索引，只能靠远程搜索", t)
            }
            val built = LocalIndex(entries, bySlug)
            localIndexCache = built
            return built
        }
    }

    // -------------------------------------------------------------- 网络与工具

    private fun getJson(url: String): JsonElement {
        val connection = open(url)
        liveConnections.add(connection)
        try {
            val code = connection.responseCode
            if (code == HttpURLConnection.HTTP_NOT_FOUND) throw NotFoundException()
            if (code !in 200..299) throw ServerException(code)
            val body = connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            return try {
                JsonParser.parseString(body)
            } catch (e: JsonSyntaxException) {
                throw ParseException()
            } catch (e: IllegalStateException) {
                throw ParseException()
            }
        } finally {
            liveConnections.remove(connection)
            try {
                connection.disconnect()
            } catch (t: Throwable) {
                Log.w(TAG, "断开连接失败", t)
            }
        }
    }

    private fun open(url: String): HttpURLConnection {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = CONNECT_TIMEOUT_MS
        connection.readTimeout = READ_TIMEOUT_MS
        connection.instanceFollowRedirects = true
        connection.setRequestProperty("User-Agent", USER_AGENT)
        connection.setRequestProperty("Accept", "application/json")
        return connection
    }

    private fun encode(value: String): String =
        try {
            URLEncoder.encode(value, "UTF-8").replace("+", "%20")
        } catch (e: Exception) {
            value
        }

    private fun errorOf(t: Throwable): CatalogError = when (t) {
        is ParseException -> CatalogError.PARSE
        is ServerException, is NotFoundException -> CatalogError.SERVER
        is UnknownHostException,
        is ConnectException,
        is SocketTimeoutException,
        is SocketException -> CatalogError.NETWORK

        is IOException -> CatalogError.NETWORK
        else -> CatalogError.SERVER
    }

    private class ServerException(val code: Int) : IOException("HTTP $code")

    private class NotFoundException : IOException("HTTP 404")

    private class ParseException : IOException("返回的 JSON 解析失败")

    private fun JsonObject.str(name: String): String =
        get(name)?.let { if (it.isJsonPrimitive) it.asString else "" }.orEmpty()

    private fun JsonObject.arr(name: String): JsonArray? =
        get(name)?.let { if (it.isJsonArray) it.asJsonArray else null }

    /** 搜索用「下载量排序」，即热门 */
    private const val INDEX_DOWNLOADS = "downloads"

    /** 搜索用「相关度排序」（Modrinth 默认） */
    private const val INDEX_RELEVANCE = "relevance"
}

/**
 * 本地索引里的一条：条目本体 + 归一化后的匹配键（含英文名的每个词）。
 *
 * 单独拎出来是为了让 [ModMatcher] 不依赖 Android，可以纯 JVM 单测。
 */
internal class ModMatchEntry(val entry: EasyModEntry) {

    /** 归一化后的匹配键：中文名、英文名、缩写、英文名的每个词 */
    val keys: Array<String> = buildKeys(entry)

    internal companion object {

        /** 英文名按字母切词：`Traveler's Backpack` → `travelers` / `backpack` */
        private val WORDS = Regex("[A-Za-z][A-Za-z0-9]{2,}")

        fun buildKeys(entry: EasyModEntry): Array<String> {
            val keys = LinkedHashSet<String>(8)
            add(keys, EasyModIndex.normalizeName(entry.chineseName))
            add(keys, EasyModIndex.normalizeName(entry.englishName))
            add(keys, EasyModIndex.normalizeName(entry.abbr))
            for (word in WORDS.findAll(entry.englishName)) {
                add(keys, word.value.lowercase())
            }
            return keys.toTypedArray()
        }

        private fun add(into: MutableSet<String>, key: String) {
            // 单字键也必须留：「钠」这种中文名就一个字，丢了用户就搜不到
            if (key.isNotEmpty()) into.add(key)
        }
    }
}

/**
 * 本地模糊匹配（纯逻辑，不碰 Android）。
 *
 * 用户点名要「打错字也能找到」，所以这里叠了四种匹配，分数从高到低：
 *
 * | 匹配方式 | 分数 | 典型场景 |
 * |---|---|---|
 * | 完全相等 | 1000 | 「钠」 |
 * | 前缀 | 800 | 「旅行」→「旅行者背包」 |
 * | 包含 | 600 | 「背包」→「旅行者背包」 |
 * | 子序列（缺字） | 400+ | 「旅行包」→「旅行者**背包**」 |
 * | 双字母组 / 字符集合相似（打错字） | 200+ | 「sodum」→「sodium」、「xearo」→「xaero」 |
 *
 * 子序列负责中文缺字，双字母组（Dice 系数）负责英文拼错和字母顺序颠倒；
 * 两者都算不出来就返回 0，宁可少给也别给错的。
 */
internal object ModMatcher {

    /** 拉丁字母查询少于两个字不搜：会命中几千条，用户也看不出区别 */
    private const val MIN_QUERY_LENGTH = 2

    private const val SCORE_EXACT = 1000
    private const val SCORE_PREFIX = 800
    private const val SCORE_CONTAINS = 600
    private const val SCORE_SUBSEQUENCE = 400
    private const val SCORE_FUZZY = 200

    /** 同档位内的细微差别（越紧凑越高），不会跨档位 */
    private const val TIGHT_BONUS = 90

    /** 双字母组阈值的分界：短词容忍度高一点 */
    private const val FUZZY_SHORT_THRESHOLD = 0.5
    private const val FUZZY_LONG_THRESHOLD = 0.6

    /** 排名：返回最多 [limit] 条，按命中强度、名字长度（短的更像）、slug 稳定排序 */
    fun rank(query: String, entries: List<ModMatchEntry>, limit: Int): List<ModMatchEntry> {
        if (limit <= 0) return emptyList()
        val normalized = EasyModIndex.normalizeName(query)
        // 单个汉字是有效查询（「钠」「钴」），单个拉丁字母不是
        if (normalized.length < MIN_QUERY_LENGTH && !(normalized.length == 1 && normalized[0].code > 127)) {
            return emptyList()
        }

        val queryBigrams = bigramsOf(normalized)
        val queryBigramCount = (normalized.length - 1).coerceAtLeast(1)
        val queryMask = maskOf(normalized)
        val hits = ArrayList<Scored>()
        for (entry in entries) {
            val score = score(normalized, entry.keys, queryBigrams, queryBigramCount, queryMask)
            if (score > 0) hits.add(Scored(entry, score))
        }
        if (hits.isEmpty()) return emptyList()

        hits.sortWith(
            compareByDescending<Scored> { it.score }
                .thenBy { it.entry.entry.displayName.length }
                .thenBy { it.entry.entry.slug }
        )
        return hits.take(limit).map { it.entry }
    }

    /** 单条打分（单测直接调这个） */
    fun score(
        query: String,
        keys: Array<String>,
        queryBigrams: Set<Int>,
        queryBigramCount: Int,
        queryMask: Long
    ): Int {
        var best = 0
        for (key in keys) {
            if (key.isEmpty()) continue
            val current = when {
                key == query -> SCORE_EXACT
                key.length > query.length && key.startsWith(query) ->
                    SCORE_PREFIX - (key.length - query.length).coerceAtMost(TIGHT_BONUS)

                key.length > query.length && key.contains(query) -> SCORE_CONTAINS
                key.length > query.length && isSubsequence(query, key) ->
                    SCORE_SUBSEQUENCE + tightness(query, key)

                else -> fuzzyScore(query, key, queryBigrams, queryBigramCount, queryMask)
            }
            if (current > best) best = current
        }
        return best
    }

    /**
     * 模糊相似度：两种算法取高的那个。
     * - 双字母组（Dice 系数）：扛「sodum / sodium」这种少一个字母的错；
     * - 字符集合交集（Jaccard）：扛「xearo / xaero」这种字母顺序颠倒的错。
     */
    private fun fuzzyScore(
        query: String,
        key: String,
        queryBigrams: Set<Int>,
        queryBigramCount: Int,
        queryMask: Long
    ): Int {
        if (query.length < 3 || key.length < 3) return 0
        // 长度差超过查询词长度就没救了，先挡掉，省得白算
        if (abs(key.length - query.length) > query.length) return 0

        var keyBigramCount = 0
        var shared = 0
        var index = 0
        while (index + 1 < key.length) {
            keyBigramCount++
            if (queryBigrams.contains(bigramCode(key, index))) shared++
            index++
        }
        if (keyBigramCount == 0) return 0
        if (shared > queryBigramCount) shared = queryBigramCount

        val dice = 2.0 * shared / (queryBigramCount + keyBigramCount)
        // 字符集合掩码只对纯 ASCII 生效：汉字在 64 位掩码里会撞车（山/花 都会落到 'q' 位上），
        // 中文缺字靠子序列匹配就够了，不能让掩码造出假命中
        val similarity = if (isAsciiOnly(query) && isAsciiOnly(key)) {
            maxOf(dice, jaccard(queryMask, maskOf(key)))
        } else {
            dice
        }
        val threshold = if (query.length <= 6) FUZZY_SHORT_THRESHOLD else FUZZY_LONG_THRESHOLD
        if (similarity < threshold) return 0
        return SCORE_FUZZY + (similarity * TIGHT_BONUS).toInt()
    }

    /**
     * 字符集合掩码：`1L shl (ch % 64)`。
     * ASCII 小写字母的 64 取模互不冲突，中文偶尔撞车也只是「多算一次相似」，不影响排序档位。
     */
    private fun maskOf(text: String): Long {
        var mask = 0L
        for (ch in text) mask = mask or (1L shl (ch.code and 63))
        return mask
    }

    private fun isAsciiOnly(text: String): Boolean {
        for (ch in text) {
            if (ch.code > 127) return false
        }
        return true
    }

    private fun jaccard(a: Long, b: Long): Double {
        val union = java.lang.Long.bitCount(a or b)
        if (union == 0) return 0.0
        return java.lang.Long.bitCount(a and b).toDouble() / union
    }

    /** 「旅行包」是否按顺序出现在「旅行者背包」里（缺字命中） */
    private fun isSubsequence(query: String, key: String): Boolean {
        if (query.isEmpty()) return false
        var matched = 0
        for (ch in key) {
            if (ch == query[matched]) {
                matched++
                if (matched == query.length) return true
            }
        }
        return false
    }

    /** 缺字命中里，词越短说明贴得越紧 */
    private fun tightness(query: String, key: String): Int {
        if (key.isEmpty()) return 0
        return (query.length * TIGHT_BONUS / key.length).coerceIn(0, TIGHT_BONUS)
    }

    private fun bigramsOf(text: String): Set<Int> {
        if (text.length < 2) return emptySet()
        val set = HashSet<Int>(text.length * 2)
        for (index in 0 until text.length - 1) set.add(bigramCode(text, index))
        return set
    }

    private fun bigramCode(text: String, index: Int): Int =
        (text[index].code shl 16) or text[index + 1].code

    private class Scored(val entry: ModMatchEntry, val score: Int)
}
