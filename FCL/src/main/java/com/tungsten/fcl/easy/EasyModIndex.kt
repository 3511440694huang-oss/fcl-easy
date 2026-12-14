package com.tungsten.fcl.easy

import android.content.Context
import android.util.Log
import java.io.BufferedReader
import java.io.InputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/**
 * `assets/addon/mod.csv` 的中文名索引。
 *
 * 数据源来自 mcmod.cn：31626 行，7 列
 * `mcmcdId, curseforgeId, modrinthId, 中文名, 英文名, 缩写, modIds`。
 * 指令里写「钠」「旅行者背包」时，靠这张表把中文名换成 Modrinth 的 slug，
 * 全程离线，所以弱网下也秒出结果（Modrinth 自己不做中文检索，远程搜中文永远 0 结果）。
 *
 * 纯逻辑部分（[parseRow]、[normalizeName]、[fromLines]）不碰 Android，
 * 单测可以直接读仓库里的 CSV 跑；只有 [load] 需要 Context 去开 assets。
 */
class EasyModIndex private constructor(
    private val byKey: Map<String, EasyModEntry>,
    private val bySlug: Map<String, EasyModEntry>
) {

    /** 精确查找：名字去空格/去括号/小写后命中。查不到返回 null。 */
    fun lookup(name: String): EasyModEntry? = byKey[normalizeName(name)]

    /**
     * 指令里写的名字 → 一个确定的条目。只做「精确 → 口语别名 → 唯一后缀」三种，
     * 多个候选时**宁可返回 null 报找不到**，也不替用户瞎猜（猜错就是装错 mod）。
     */
    fun resolve(name: String): EasyModEntry? {
        lookup(name)?.let { return it }
        val key = normalizeName(name)
        if (key.isEmpty()) return null
        COLLOQUIAL_SLUGS[key]?.let { slug -> bySlug[slug]?.let { return it } }
        val suffixMatches = find(name, 8).filter { candidate ->
            normalizeName(candidate.displayName).endsWith(key) ||
                normalizeName(candidate.englishName).endsWith(key)
        }
        return suffixMatches.singleOrNull()
    }

    /**
     * 模糊查找：先精确，再「包含」匹配，最多返回 [limit] 个候选。
     * 只用于给用户提示「是不是要装 xxx」，不做自动选择（猜错会装错 mod）。
     */
    fun find(name: String, limit: Int = 5): List<EasyModEntry> {
        val key = normalizeName(name)
        if (key.isEmpty()) return emptyList()
        byKey[key]?.let { return listOf(it) }
        val hits = ArrayList<EasyModEntry>(limit)
        val seen = HashSet<String>(limit)
        for ((k, entry) in byKey) {
            if (!k.contains(key) && !key.contains(k)) continue
            if (!seen.add(entry.slug.ifEmpty { entry.displayName })) continue
            hits.add(entry)
            if (hits.size >= limit) break
        }
        return hits.sortedBy { it.displayName.length }
    }

    /** 反向查找：Modrinth slug → 中文条目（用来在结果里显示中文名） */
    fun bySlug(slug: String): EasyModEntry? = bySlug[slug.trim().lowercase()]

    /**
     * 文件名 → 条目。mcd 的 jar 名一般是 `slug-加载器-版本.jar`，
     * 所以按 `-` 逐段截前缀去命中 slug（`sodium-fabric-0.8.15+mc1.21.11` → `sodium`）。
     */
    fun byFileName(fileName: String): EasyModEntry? {
        if (fileName.isEmpty()) return null
        val lower = fileName.lowercase().substringBeforeLast('.')
        bySlug[lower]?.let { return it }
        var cut = lower.indexOf('-')
        while (cut > 1) {
            bySlug[lower.substring(0, cut)]?.let { return it }
            cut = lower.indexOf('-', cut + 1)
        }
        return null
    }

    /** 条目总数，排查用 */
    fun size(): Int = bySlug.size

    companion object {

        private const val TAG = "EasyModIndex"

        /** assets 里的相对路径 */
        const val ASSET = "addon/mod.csv"

        /** CSV 列号（与 AddonProjectInfoRegistry 的 MOD 表一致） */
        private const val COL_CURSEFORGE_ID = 1
        private const val COL_MODRINTH_ID = 2
        private const val COL_MAIN_NAME = 3
        private const val COL_SUB_NAME = 4
        private const val COL_ABBR_NAME = 5

        /** 归一化时丢掉的字符：括号、分隔符、引号。保留中英文与数字。 */
        private const val DROPPED_CHARS =
            "()（）[]【】{}·•・'’\"“”‘`,，.。:：;；!！?？/\\|_—-"

        /**
         * 群里的口语名 → mod.csv 里的正式 slug。
         * mod.csv 里只有「Xaero的小地图」「区块加载小地图」这类正式名，群主习惯写「小地图」，
         * 精确匹配失败时补这一步，避免 CONTRACT 里的示例指令直接报找不到。
         * 只放确定的、无歧义的口语名，不要往这里塞带猜的成分。
         */
        private val COLLOQUIAL_SLUGS = mapOf(
            "小地图" to "xaeros-minimap"
        )

        @Volatile
        private var cached: EasyModIndex? = null

        private val LOCK = Any()

        /** 已经加载过的索引；没加载过返回 null（不触发加载） */
        fun cached(): EasyModIndex? = cached

        /**
         * 用 Application context 读 assets 里的 CSV 建索引，结果缓存起来。
         * 2MB CSV 首次解析约几百毫秒，必须在 IO 线程调用。
         */
        fun load(context: Context): EasyModIndex {
            cached?.let { return it }
            synchronized(LOCK) {
                cached?.let { return it }
                val index = try {
                    context.applicationContext.assets.open(ASSET).use { fromStream(it) }
                } catch (e: Exception) {
                    Log.w(TAG, "读取 $ASSET 失败", e)
                    EasyModIndex(emptyMap(), emptyMap())
                }
                cached = index
                return index
            }
        }

        /** 从流里加载（测试用，也是 [load] 的实现） */
        fun fromStream(input: InputStream): EasyModIndex =
            BufferedReader(InputStreamReader(input, StandardCharsets.UTF_8), 1 shl 16).use { reader ->
                fromLines(reader.lineSequence())
            }

        /** 从多行 CSV 建索引（纯逻辑，可单测） */
        fun fromLines(lines: Sequence<String>): EasyModIndex {
            val byKey = HashMap<String, EasyModEntry>(1 shl 17)
            val bySlug = HashMap<String, EasyModEntry>(1 shl 15)
            for (line in lines) {
                val entry = parseRow(line) ?: continue
                if (entry.slug.isNotEmpty()) bySlug.putIfAbsent(entry.slug.lowercase(), entry)
                register(byKey, entry.chineseName, entry)
                register(byKey, entry.englishName, entry)
                register(byKey, entry.abbr, entry)
                register(byKey, entry.slug, entry)
            }
            return EasyModIndex(byKey, bySlug)
        }

        private fun register(into: HashMap<String, EasyModEntry>, rawName: String, entry: EasyModEntry) {
            val key = normalizeName(rawName)
            if (key.isEmpty()) return
            val old = into[key]
            // 有 Modrinth slug 的条目优先，避免空 slug 的行把好行顶掉
            if (old == null || (old.slug.isEmpty() && entry.slug.isNotEmpty())) {
                into[key] = entry
            }
        }

        /**
         * 解析一行 CSV。第一列是 mcmcmod 数字 id，行首 `#` 是注释。
         * 支持用 `\` 转义的逗号（与 AddonProjectInfoRegistry 的读法一致）。
         */
        fun parseRow(line: String): EasyModEntry? {
            if (line.isEmpty()) return null
            if (line.startsWith("#")) return null
            val fields = splitCsv(line)
            if (fields.size < COL_SUB_NAME + 1) return null
            val slug = fields[COL_MODRINTH_ID].trim()
            val chinese = fields[COL_MAIN_NAME].trim()
            val english = fields[COL_SUB_NAME].trim()
            val abbr = fields[COL_ABBR_NAME].trim()
            if (slug.isEmpty() && chinese.isEmpty() && english.isEmpty()) return null
            // curseforgeId 目前用不到，但保一列占位，避免以后改列号
            if (fields[COL_CURSEFORGE_ID].length > 4096) return null
            return EasyModEntry(slug, chinese, english, abbr)
        }

        /** 手写 CSV 拆分：只在逗号处分列，`\,` 当普通字符 */
        private fun splitCsv(line: String): List<String> {
            val out = ArrayList<String>(7)
            val current = StringBuilder(32)
            var escaped = false
            for (ch in line) {
                when {
                    escaped -> {
                        current.append(ch)
                        escaped = false
                    }

                    ch == '\\' -> escaped = true
                    ch == ',' -> {
                        out.add(current.toString())
                        current.setLength(0)
                    }

                    else -> current.append(ch)
                }
            }
            out.add(current.toString())
            return out
        }

        /**
         * 名称归一化：小写、去空格、去括号、去标点。
         * 「钠 · 扩展」→「钠扩展」，`Sophisticated Backpacks` 与 `sophisticated-backpacks`
         * 归一化后是同一个 key，中英文/缩写/slug 因此可以互相命中。
         */
        fun normalizeName(raw: String): String {
            if (raw.isEmpty()) return ""
            val sb = StringBuilder(raw.length)
            for (ch in raw) {
                if (ch.isWhitespace()) continue
                if (DROPPED_CHARS.indexOf(ch) >= 0) continue
                sb.append(ch.lowercaseChar())
            }
            return sb.toString()
        }
    }
}

/**
 * mod.csv 里的一行（只保留指令系统用得到的字段）。
 *
 * @param slug Modrinth 项目 slug / 项目 id，`/v2/project/{slug}/version` 用它
 * @param chineseName 中文名，可能为空（表里有些老 mod 没有中文）
 * @param englishName 英文名，可能为空
 * @param abbr 缩写，可能为空
 */
data class EasyModEntry(
    val slug: String,
    val chineseName: String,
    val englishName: String,
    val abbr: String = ""
) {

    /** 给用户看的名字：优先中文 */
    val displayName: String
        get() = chineseName.ifEmpty { englishName.ifEmpty { slug } }
}
