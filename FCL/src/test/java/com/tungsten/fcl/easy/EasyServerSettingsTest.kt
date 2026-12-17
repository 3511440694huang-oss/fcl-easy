package com.tungsten.fcl.easy

import com.github.steveice10.opennbt.NBTIO
import com.github.steveice10.opennbt.tag.builtin.ByteTag
import com.github.steveice10.opennbt.tag.builtin.CompoundTag
import com.github.steveice10.opennbt.tag.builtin.ListTag
import com.github.steveice10.opennbt.tag.builtin.StringTag
import com.github.steveice10.opennbt.tag.builtin.Tag
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * `#服务器` 配置与 `servers.dat` 单测。
 *
 * 全部用临时目录 + 带 File 的重载，不碰 Android 的 EasyPaths，也绝不读写真实游戏目录。
 */
class EasyServerSettingsTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun config(): File = File(temp.root, EasyServerSettings.CONFIG_FILE)

    private fun servers(): File = File(temp.root, EasyServerSettings.SERVERS_FILE)

    // -------------------------------------------------------- normalizeAddress

    @Test
    fun `normalizeAddress 接受主机并补默认端口`() {
        assertEquals("frp-sea.com:51609", EasyServerSettings.normalizeAddress("frp-sea.com:51609"))
        assertEquals("frp-sea.com:25565", EasyServerSettings.normalizeAddress("frp-sea.com"))
        assertEquals("192.168.1.10:25565", EasyServerSettings.normalizeAddress("192.168.1.10"))
        assertEquals("localhost:1", EasyServerSettings.normalizeAddress("localhost:1"))
        assertEquals("localhost:65535", EasyServerSettings.normalizeAddress("localhost:65535"))
        assertEquals("example.com:25565", EasyServerSettings.normalizeAddress("Example.COM:25565"))
    }

    @Test
    fun `normalizeAddress 支持 IPv6 并保留方括号`() {
        assertEquals(
            "[2001:db8::1]:25565",
            EasyServerSettings.normalizeAddress("[2001:db8::1]:25565")
        )
        assertEquals(
            "[2001:db8::1]:25565",
            EasyServerSettings.normalizeAddress("[2001:db8::1]")
        )
        assertEquals("[::1]:19132", EasyServerSettings.normalizeAddress("[::1]:19132"))
        assertEquals(
            "[2001:db8::1]:25565",
            EasyServerSettings.normalizeAddress("[2001:DB8::1]")
        )
        assertEquals(
            "[::ffff:192.168.1.1]:25565",
            EasyServerSettings.normalizeAddress("[::ffff:192.168.1.1]")
        )
    }

    @Test
    fun `normalizeAddress 拒绝非法地址`() {
        val bads = listOf(
            "",
            " ",
            "frp-sea.com:abc",
            "frp-sea.com:",
            ":25565",
            "frp-sea.com:0",
            "frp-sea.com:65536",
            "frp-sea.com:-1",
            "frp-sea.com: 25565",
            "frp sea.com:25565",
            "frp-sea.com\n:25565",
            "http://frp-sea.com",
            "https://frp-sea.com:443",
            "frp-sea.com/path",
            "frp-sea.com\\path",
            "frp-sea.com:25565:1",
            "2001:db8::1",
            "[2001:db8::1",
            "[2001:db8::1]extra",
            "[]:25565",
            "[::zz]:25565",
            "[192.168.1.1]:25565",
            "[::1]:",
            "frp-sea.com:25565 ",
            ".frp-sea.com",
            "-frp-sea.com",
            "frp-sea.com..cn"
        )
        for (bad in bads) {
            assertNull("应当拒绝：[$bad]", EasyServerSettings.normalizeAddress(bad))
        }
    }

    // ------------------------------------------------------------ 配置 load/save

    @Test
    fun `load 缺失文件按未配置处理`() {
        val state = EasyServerSettings.load(config())
        assertFalse(state.configured)
        assertEquals("", state.address)
        assertFalse(state.autoConnect)
        assertEquals("", state.launchAddress)
    }

    @Test
    fun `save 与 load 往返并输出 launchAddress`() {
        val file = config()
        assertTrue(EasyServerSettings.save(file, "frp-sea.com:51609", true))
        assertTrue(file.isFile)
        val raw = file.readText()
        assertTrue(raw.contains("\"address\":\"frp-sea.com:51609\""))
        assertTrue(raw.contains("\"autoConnect\":true"))
        assertFalse(File(file.parentFile, file.name + ".tmp").exists())

        val state = EasyServerSettings.load(file)
        assertTrue(state.configured)
        assertEquals("frp-sea.com:51609", state.address)
        assertTrue(state.autoConnect)
        assertEquals("frp-sea.com:51609", state.launchAddress)
    }

    @Test
    fun `关闭自动进服后保留地址但 launchAddress 为空`() {
        val file = config()
        assertTrue(EasyServerSettings.save(file, "frp-sea.com:51609", true))
        assertTrue(EasyServerSettings.save(file, "frp-sea.com:51609", false))

        val state = EasyServerSettings.load(file)
        assertTrue(state.configured)
        assertEquals("frp-sea.com:51609", state.address)
        assertFalse(state.autoConnect)
        assertEquals("", state.launchAddress)
    }

    @Test
    fun `空 JSON 对象算已配置但字段用默认值`() {
        val file = config()
        file.writeText("{}")

        val state = EasyServerSettings.load(file)
        assertTrue(state.configured)
        assertEquals("", state.address)
        assertFalse(state.autoConnect)
        assertEquals("", state.launchAddress)
    }

    @Test
    fun `畸形或非对象 JSON 按未配置处理且不崩溃`() {
        val contents = listOf("not json", "[\"a\"]", "{", "\"text\"", "null")
        for ((index, content) in contents.withIndex()) {
            val file = File(temp.root, "bad-$index.json")
            file.writeText(content)
            val state = EasyServerSettings.load(file)
            assertFalse("应当按未配置处理：$content", state.configured)
            assertEquals("", state.address)
            assertFalse(state.autoConnect)
            assertEquals("", state.launchAddress)
        }
    }

    @Test
    fun `save 自动创建缺失的父目录`() {
        val file = File(File(temp.root, "versions/demo"), EasyServerSettings.CONFIG_FILE)
        assertFalse(file.parentFile.exists())
        assertTrue(EasyServerSettings.save(file, "example.com:25565", true))
        assertTrue(file.isFile)
        assertTrue(EasyServerSettings.load(file).configured)
    }

    // -------------------------------------------------------- updateServerList

    @Test
    fun `updateServerList 新建 gzip 文件并写入默认条目`() {
        val file = servers()
        assertTrue(EasyServerSettings.updateServerList(file, "frp-sea.com:51609"))
        assertTrue(file.isFile)
        assertTrue(isGzip(file))
        assertFalse(File(file.parentFile, file.name + ".tmp").exists())

        val entries = readServers(file)
        assertEquals(1, entries.size)
        val entry = entries.single()
        assertEquals(EasyServerSettings.DEFAULT_NAME, entry.string("name"))
        assertEquals("frp-sea.com:51609", entry.string("ip"))
        assertEquals(1, (entry.get<Tag>("acceptTextures") as ByteTag).value.toInt())
        assertEquals(0, (entry.get<Tag>("hidden") as ByteTag).value.toInt())
    }

    @Test
    fun `updateServerList 能读旧未压缩文件并以 gzip 写回且保留旧条目`() {
        val file = servers()
        val root = CompoundTag("")
        val list = ListTag("servers", CompoundTag::class.java)
        list.add(serverEntry("朋友的服", "old.example.com:25565", acceptTextures = 0, hidden = 0))
        root.put(list)
        NBTIO.writeFile(root, file, false, false) // 旧版预置写的是未压缩 NBT
        assertFalse(isGzip(file))

        assertTrue(EasyServerSettings.updateServerList(file, "new.example.com:19132"))
        assertTrue(isGzip(file))

        val entries = readServers(file)
        assertEquals(2, entries.size)
        val old = entries.first { it.string("name") == "朋友的服" }
        assertEquals("old.example.com:25565", old.string("ip"))
        val added = entries.first { it.string("name") == EasyServerSettings.DEFAULT_NAME }
        assertEquals("new.example.com:19132", added.string("ip"))
    }

    @Test
    fun `updateServerList 相同 ip 保留原名称且不重复`() {
        val file = servers()
        writeGzipRoot(file, listOf(serverEntry("我的生存服", "frp-sea.com:51609")))

        assertTrue(EasyServerSettings.updateServerList(file, "frp-sea.com:51609"))

        val entries = readServers(file)
        assertEquals(1, entries.size)
        assertEquals("我的生存服", entries.single().string("name"))
        assertEquals("frp-sea.com:51609", entries.single().string("ip"))
    }

    @Test
    fun `updateServerList 旧条目简写 ip 也视为同一服务器`() {
        val file = servers()
        writeGzipRoot(file, listOf(serverEntry("我的生存服", "frp-sea.com")))

        assertTrue(EasyServerSettings.updateServerList(file, "frp-sea.com:25565"))

        val entries = readServers(file)
        assertEquals(1, entries.size)
        assertEquals("我的生存服", entries.single().string("name"))
        assertEquals("frp-sea.com:25565", entries.single().string("ip"))
    }

    @Test
    fun `updateServerList 同名条目更新 ip 而不是重复新增`() {
        val file = servers()
        writeGzipRoot(
            file,
            listOf(
                serverEntry("别人的服", "other.example.com:25565"),
                serverEntry(EasyServerSettings.DEFAULT_NAME, "old.example.com:25565")
            )
        )

        assertTrue(EasyServerSettings.updateServerList(file, "new.example.com:19132"))

        val entries = readServers(file)
        assertEquals(2, entries.size)
        val other = entries.first { it.string("name") == "别人的服" }
        assertEquals("other.example.com:25565", other.string("ip"))
        val mine = entries.single { it.string("name") == EasyServerSettings.DEFAULT_NAME }
        assertEquals("new.example.com:19132", mine.string("ip"))
    }

    @Test
    fun `updateServerList 保留根节点其他字段`() {
        val file = servers()
        val root = CompoundTag("")
        root.put(StringTag("note", "keep-me"))
        root.put(ListTag("servers", CompoundTag::class.java))
        NBTIO.writeFile(root, file)

        assertTrue(EasyServerSettings.updateServerList(file, "frp-sea.com:51609"))

        val reread = NBTIO.readFile(file)
        assertEquals("keep-me", reread.string("note"))
        assertEquals(1, readServers(file).size)
    }

    @Test
    fun `updateServerList 坏文件按空列表处理并重写为 gzip`() {
        val file = servers()
        file.writeText("这不是 NBT")
        assertTrue(EasyServerSettings.updateServerList(file, "frp-sea.com:51609"))
        assertTrue(isGzip(file))
        val entries = readServers(file)
        assertEquals(1, entries.size)
        assertEquals("frp-sea.com:51609", entries.single().string("ip"))
    }

    @Test
    fun `updateServerList 非法地址返回失败且不写文件`() {
        val file = servers()
        assertFalse(EasyServerSettings.updateServerList(file, "http://frp-sea.com:51609"))
        assertFalse(EasyServerSettings.updateServerList(file, "frp-sea.com/path"))
        assertFalse(EasyServerSettings.updateServerList(file, "frp-sea.com:0"))
        assertFalse(file.exists())
    }

    @Test
    fun `updateServerList 自动创建缺失的父目录`() {
        val file = File(File(temp.root, "versions/demo"), EasyServerSettings.SERVERS_FILE)
        assertTrue(EasyServerSettings.updateServerList(file, "frp-sea.com:51609"))
        assertTrue(file.isFile)
        assertTrue(isGzip(file))
    }

    // ------------------------------------------------------------------ 工具

    private fun isGzip(file: File): Boolean {
        val bytes = file.readBytes()
        return bytes.size >= 2 && bytes[0] == 0x1f.toByte() && bytes[1] == 0x8b.toByte()
    }

    private fun serverEntry(
        name: String,
        ip: String,
        acceptTextures: Int = 1,
        hidden: Int = 0
    ): CompoundTag {
        val entry = CompoundTag("")
        entry.put(StringTag("name", name))
        entry.put(StringTag("ip", ip))
        entry.put(ByteTag("acceptTextures", acceptTextures.toByte()))
        entry.put(ByteTag("hidden", hidden.toByte()))
        return entry
    }

    private fun writeGzipRoot(file: File, entries: List<CompoundTag>) {
        val root = CompoundTag("")
        val list = ListTag("servers", CompoundTag::class.java)
        for (entry in entries) list.add(entry)
        root.put(list)
        NBTIO.writeFile(root, file)
    }

    private fun readServers(file: File): List<CompoundTag> {
        val root = NBTIO.readFile(file)
        val list = root.get<Tag>("servers") as ListTag
        return list.map { it as CompoundTag }
    }

    private fun CompoundTag.string(name: String): String {
        val tag = get<Tag>(name)
        return if (tag is StringTag) tag.value ?: "" else ""
    }
}
