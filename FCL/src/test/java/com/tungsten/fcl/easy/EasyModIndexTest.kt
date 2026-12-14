package com.tungsten.fcl.easy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 中文名索引单测。
 *
 * 用 mod.csv 里的真实行做样本，验证「群主写中文名 → 拿到 Modrinth slug」这条主链路。
 * 样本取自 assets/addon/mod.csv（31626 行），这里只截取需要的几行。
 */
class EasyModIndexTest {

    private val csv = listOf(
        "# 这是注释行，必须被跳过",
        "2785,sodium,sodium,钠,Sodium,,sodium",
        "1732,travelers-backpack,travelersbackpack,旅行者背包,Traveler's Backpack,,travellersbackpack;travelersbackpack",
        "3739,sophisticated-backpacks,sophisticated-backpacks,精妙背包,Sophisticated Backpacks,SBP,sophisticatedbackpacks",
        "3701,sodium-extra,sodium-extra,钠 · 扩展,Sodium Extra,,sodium-extra;sodium_extra"
    )

    private fun index() = EasyModIndex.fromLines(csv.asSequence())

    @Test
    fun `中文名命中 slug`() {
        val idx = index()
        assertEquals("sodium", idx.lookup("钠")?.slug)
        assertEquals("travelersbackpack", idx.lookup("旅行者背包")?.slug)
        assertEquals("sophisticated-backpacks", idx.lookup("精妙背包")?.slug)
    }

    @Test
    fun `英文名与 slug 也能互相命中`() {
        val idx = index()
        assertEquals("sodium", idx.lookup("Sodium")?.slug)
        assertEquals("sodium", idx.lookup("sodium")?.slug)
    }

    @Test
    fun `带标点的名字归一化后仍可命中`() {
        val idx = index()
        // CSV 里写作「钠 · 扩展」，用户可能写「钠扩展」
        assertNotNull(idx.lookup("钠扩展"))
        assertEquals("sodium-extra", idx.lookup("钠扩展")?.slug)
    }

    @Test
    fun `不存在的名字返回空`() {
        assertNull(index().lookup("完全不存在的模组名"))
    }

    @Test
    fun `注释行不会被当成数据`() {
        val idx = index()
        assertNull(idx.lookup("# 这是注释行，必须被跳过"))
    }

    @Test
    fun `归一化规则`() {
        assertEquals("钠扩展", EasyModIndex.normalizeName("钠 · 扩展"))
        assertEquals("sophisticatedbackpacks", EasyModIndex.normalizeName("Sophisticated Backpacks"))
        assertEquals("", EasyModIndex.normalizeName("   "))
    }
}
