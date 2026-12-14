package com.tungsten.fcl.easy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.BufferedReader
import java.io.File
import java.io.FileInputStream
import java.io.InputStreamReader
import java.nio.charset.StandardCharsets

/**
 * 本地模糊匹配的 JVM 单测（CONTRACT.md 第 8 节：纯逻辑必须有单测）。
 *
 * 直接用仓库里的真实 `assets/addon/mod.csv` 建索引，所以断言的是「用户真会看到什么」，
 * 不是造几条假数据自娱自乐。`ModMatcher` 与 `ModMatchEntry` 都不碰 Android，能在本地跑。
 */
class EasyModMatcherTest {

    private val entries: List<ModMatchEntry> by lazy { loadEntries() }

    // ------------------------------------------------------------ 中文缺字

    /** 用户点名要的：「旅行包」要能找到「旅行者背包」（子序列，缺了「者」） */
    @Test
    fun chineseMissingCharacterFindsTravelerBackpack() {
        val slugs = rank("旅行包")
        assertTrue("子序列没命中，实际：$slugs", slugs.contains("travelersbackpack"))
    }

    /** 完整中文名应当排第一（精确命中优先于模糊命中） */
    @Test
    fun exactChineseNameRanksFirst() {
        val slugs = rank("旅行者背包")
        assertEquals("travelersbackpack", slugs.first())
    }

    /** 单个汉字也是有效查询：「钠」→ sodium */
    @Test
    fun singleChineseCharacterFindsSodium() {
        val slugs = rank("钠")
        assertEquals("sodium", slugs.first())
    }

    /** 部分包含：搜「背包」应该能把名字里带背包的都翻出来 */
    @Test
    fun partialChineseNameMatches() {
        val slugs = rank("背包", limit = 20)
        assertTrue("包含匹配没生效，实际：$slugs", slugs.contains("travelersbackpack"))
    }

    // ------------------------------------------------------------ 英文拼错

    /** 打错一个字（sodum → sodium）也要能找到 */
    @Test
    fun englishTypoFindsSodium() {
        val slugs = rank("sodum")
        assertTrue("拼错没命中，实际：$slugs", slugs.take(3).contains("sodium"))
    }

    /** 字母顺序打反（xaerp → xaero 那种）靠双字母组兜住 */
    @Test
    fun englishTranspositionFindsXaero() {
        val slugs = rank("xearo")
        assertTrue("字母颠倒没命中，实际：$slugs", slugs.take(5).any { it.contains("xaero") })
    }

    /** 大小写、空格、标点都不影响 */
    @Test
    fun englishNormalizedMatch() {
        val slugs = rank("Sodium")
        assertEquals("sodium", slugs.first())
    }

    // ------------------------------------------------------------ 边界

    /** 完全不沾边的词不要硬凑（宁可空，也别给错的） */
    @Test
    fun nonsenseQueryReturnsNothing() {
        assertEquals(emptyList<String>(), rank("zzqqxxvv"))
    }

    /** 单个拉丁字母不搜：会命中几千条，用户看不出区别 */
    @Test
    fun singleLatinCharacterIgnored() {
        assertEquals(emptyList<String>(), rank("s"))
    }

    /** 空查询直接返回空，不抛异常 */
    @Test
    fun blankQueryReturnsNothing() {
        assertEquals(emptyList<String>(), rank("   "))
    }

    // ------------------------------------------------------------ 工具

    private fun rank(query: String, limit: Int = 8): List<String> =
        ModMatcher.rank(query, entries, limit).map { it.entry.slug }

    /** 用真实 CSV 建索引：只留带 Modrinth slug 的行（和 App 里的逻辑一致） */
    private fun loadEntries(): List<ModMatchEntry> {
        val file = listOf(
            File("src/main/assets/addon/mod.csv"),
            File("FCL/src/main/assets/addon/mod.csv")
        ).firstOrNull { it.isFile } ?: error("找不到 addon/mod.csv，单测需要在 FCL 模块目录下跑")

        val entries = ArrayList<ModMatchEntry>(1 shl 14)
        val seen = HashSet<String>(1 shl 14)
        BufferedReader(
            InputStreamReader(FileInputStream(file), StandardCharsets.UTF_8),
            1 shl 16
        ).use { reader ->
            for (line in reader.lineSequence()) {
                val parsed = EasyModIndex.parseRow(line) ?: continue
                if (parsed.slug.isEmpty()) continue
                if (!seen.add(parsed.slug.lowercase())) continue
                entries.add(ModMatchEntry(parsed))
            }
        }
        return entries
    }
}
