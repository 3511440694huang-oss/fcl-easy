package com.tungsten.fcl.easy

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 指令解析器单测。
 *
 * 这些用例覆盖的都是「QQ 群里复制过来的文字」真实会遇到的情况：
 * 全角标点、整段多行、夹着注释、误粘贴网址。
 */
class EasyCommandParserTest {

    private fun commands(text: String): List<Instruction.Command> =
        EasyCommandParser.parse(text).filterIsInstance<Instruction.Command>()

    private fun invalids(text: String): List<Instruction.Invalid> =
        EasyCommandParser.parse(text).filterIsInstance<Instruction.Invalid>()

    @Test
    fun `解析最基础的一条安装指令`() {
        val list = commands("#装 钠")
        assertEquals(1, list.size)
        val cmd = list[0]
        assertEquals(EasyAction.INSTALL, cmd.action)
        assertEquals(1, cmd.items.size)
        assertEquals("钠", cmd.items[0].name)
        assertEquals(null, cmd.items[0].version)
    }

    @Test
    fun `一行多个条目`() {
        val cmd = commands("#装 钠 小地图 旅行者背包").single()
        assertEquals(3, cmd.items.size)
        assertEquals(listOf("钠", "小地图", "旅行者背包"), cmd.items.map { it.name })
    }

    @Test
    fun `类型前缀与版本约束`() {
        val cmd = commands("#装 模组:钠@1.2.3").single()
        val item = cmd.items.single()
        assertEquals(EasyItemType.MOD, item.type)
        assertEquals("钠", item.name)
        assertEquals("1.2.3", item.version)
    }

    @Test
    fun `资源包与光影类型`() {
        val cmd = commands("#装 资源包:原版高清 光影:MakeUp").single()
        assertEquals(EasyItemType.RESOURCE_PACK, cmd.items[0].type)
        assertEquals(EasyItemType.SHADER, cmd.items[1].type)
    }

    @Test
    fun `全角井号全角空格也要能认`() {
        val cmd = commands("＃装　钠").single()
        assertEquals("钠", cmd.items.single().name)
    }

    @Test
    fun `整段多行逐个解析`() {
        val text = """
            #装 钠
            #查
            #装 旅行者背包
        """.trimIndent()
        val list = commands(text)
        assertEquals(3, list.size)
        assertEquals(EasyAction.LIST, list[1].action)
    }

    @Test
    fun `空行与注释行被跳过且不计入错误`() {
        val text = "#装 钠\n\n// 这行是注释\n   \n#查"
        val list = commands(text)
        assertEquals(2, list.size)
        assertTrue(invalids(text).isEmpty())
    }

    @Test
    fun `网址必须整行拒绝`() {
        for (bad in listOf(
            "#装 http://evil.com/x.jar",
            "#装 https://cdn.example.com/mods/a.jar",
            "#装 C:/Windows/system32",
            "#装 ..\\..\\etc\\passwd",
            "#装 www.example.com"
        )) {
            val bads = invalids(bad)
            assertEquals("应当拒绝：$bad", 1, bads.size)
            assertEquals(Instruction.Invalid.Reason.URL_OR_PATH, bads[0].reason)
        }
    }

    @Test
    fun `未知动作只影响自己那一行`() {
        val text = "#装 钠\n#炸 服务器\n#查"
        val list = EasyCommandParser.parse(text)
        assertEquals(1, invalids(text).size)
        assertEquals(Instruction.Invalid.Reason.UNKNOWN_ACTION, invalids(text)[0].reason)
        // 另外两行仍然可执行
        assertEquals(2, list.filterIsInstance<Instruction.Command>().size)
    }

    @Test
    fun `行号从 1 开始且能对上原始文本`() {
        val text = "#装 钠\n#查"
        val list = commands(text)
        assertEquals(1, list[0].line)
        assertEquals(2, list[1].line)
    }

    @Test
    fun `没有井号的行不算指令`() {
        val text = "装 钠"
        val list = EasyCommandParser.parse(text)
        assertTrue(list.none { it is Instruction.Command })
    }

    @Test
    fun `帮助与查等无参动作`() {
        assertEquals(EasyAction.LIST, commands("#查").single().action)
        assertEquals(EasyAction.HELP, commands("#帮助").single().action)
    }

    @Test
    fun `服务器指令覆盖无参地址开关`() {
        val show = commands("#服务器").single()
        assertEquals(EasyAction.SERVER, show.action)
        assertTrue(show.args.isEmpty())
        assertTrue(show.items.isEmpty())

        val set = commands("#服务器 frp-sea.com:51609").single()
        assertEquals(EasyAction.SERVER, set.action)
        assertEquals(listOf("frp-sea.com:51609"), set.args)
        assertTrue(set.items.isEmpty())

        val off = commands("#服务器 关").single()
        assertEquals(EasyAction.SERVER, off.action)
        assertEquals(listOf("关"), off.args)

        val on = commands("#服务器 开").single()
        assertEquals(EasyAction.SERVER, on.action)
        assertEquals(listOf("开"), on.args)
    }

    @Test
    fun `服务器指令保留 IPv6 方括号`() {
        val cmd = commands("#服务器 [2001:db8::1]:25565").single()
        assertEquals(EasyAction.SERVER, cmd.action)
        assertEquals(listOf("[2001:db8::1]:25565"), cmd.args)
    }

    @Test
    fun `服务器指令仍受网址与路径红线约束`() {
        for (bad in listOf(
            "#服务器 http://frp-sea.com:51609",
            "#服务器 https://frp-sea.com",
            "#服务器 frp-sea.com/abc",
            "#服务器 ..\\server",
            "#服务器 www.frp-sea.com",
            "#服务器 C:/servers"
        )) {
            val bads = invalids(bad)
            assertEquals("应当拒绝：$bad", 1, bads.size)
            assertEquals(Instruction.Invalid.Reason.URL_OR_PATH, bads[0].reason)
        }
    }
}
