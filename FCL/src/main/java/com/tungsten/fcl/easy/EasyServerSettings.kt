package com.tungsten.fcl.easy

import android.util.Log
import com.github.steveice10.opennbt.NBTIO
import com.github.steveice10.opennbt.tag.builtin.ByteTag
import com.github.steveice10.opennbt.tag.builtin.CompoundTag
import com.github.steveice10.opennbt.tag.builtin.ListTag
import com.github.steveice10.opennbt.tag.builtin.StringTag
import com.github.steveice10.opennbt.tag.builtin.Tag
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale

/**
 * `#服务器` 指令的配置状态（`.easy_server.json`）。
 *
 * @param address 群主服务器地址，形如 `frp-sea.com:51609` 或 `[IPv6]:port`
 * @param autoConnect 是否在点「开始游戏」后自动进入该服务器
 * @param configured 配置文件是否存在且可解析；false 时启动器完全不碰 FCL 原有的 serverIp
 */
data class EasyServerState(
    val address: String = "",
    val autoConnect: Boolean = false,
    val configured: Boolean = false
) {
    /**
     * 启动时应该写进 FCL `VersionSetting.serverIp` 的地址。
     * 只有配置文件存在且开启自动进服才非空；空串表示进主菜单（或不改 serverIp）。
     */
    val launchAddress: String
        get() = if (configured && autoConnect) address else ""
}

/**
 * `#服务器` 指令的落盘逻辑：自动进服配置与多人游戏列表 `servers.dat`。
 *
 * 两份文件都在实例目录 [EasyPaths.instanceDir] 下：
 * - `.easy_server.json`：`{"address":"frp-sea.com:51609","autoConnect":true}`，给启动器读；
 * - `servers.dat`：Minecraft 的 NBT 服务器列表（gzip 压缩），给游戏内多人游戏界面看。
 *
 * 所有写入都走「先写同目录 .tmp → 校验 → 原子替换」，中途被杀不会留下半截文件。
 * 所有异常都在这里吞掉并记日志、返回失败，绝不把崩溃带给调用方。
 *
 * 纯 JVM 单测用带 [File] 的重载，不依赖 Android 的 [EasyPaths]。
 */
object EasyServerSettings {

    private const val TAG = "EasyServerSettings"
    private const val DEFAULT_PORT = 25565
    private const val MIN_PORT = 1
    private const val MAX_PORT = 65535

    /** 自动进服配置文件（在实例目录下） */
    const val CONFIG_FILE = ".easy_server.json"

    /** 多人游戏列表文件（在实例目录下） */
    const val SERVERS_FILE = "servers.dat"

    /** 指令新增/更新的服务器条目默认名字 */
    const val DEFAULT_NAME = "群主的服务器"

    private val LOCK = Any()

    /** IPv6 每一组（16 位）的十六进制写法 */
    private val IPV6_PART = Regex("^[0-9A-Fa-f]{1,4}$")

    // ---------------------------------------------------------------- 路径

    fun configFile(): File = File(EasyPaths.instanceDir, CONFIG_FILE)

    fun serversFile(): File = File(EasyPaths.instanceDir, SERVERS_FILE)

    // ------------------------------------------------------------ 配置读写

    fun load(): EasyServerState = load(configFile())

    /**
     * 读自动进服配置。
     *
     * 文件缺失、不是 JSON 对象、JSON 畸形都按「未配置」处理并记日志，不抛异常。
     * 只要文件存在且是合法 JSON 对象，`configured` 就是 true（即使字段缺失）。
     */
    fun load(file: File): EasyServerState {
        if (!file.isFile) return EasyServerState()
        return try {
            val element = JsonParser.parseString(file.readText())
            val root = if (element.isJsonObject) element.asJsonObject else null
            if (root == null) {
                logWarn("自动进服配置格式不对，按未配置处理：${file.name}")
                EasyServerState()
            } else {
                EasyServerState(
                    address = root.string("address"),
                    autoConnect = root.bool("autoConnect"),
                    configured = true
                )
            }
        } catch (e: Exception) {
            logWarn("自动进服配置读不出来，按未配置处理：${file.name}", e)
            EasyServerState()
        }
    }

    fun save(address: String, autoConnect: Boolean): Boolean = save(configFile(), address, autoConnect)

    /**
     * 原子写入 `.easy_server.json`：先写同目录临时文件，再替换目标。
     * @return 是否写成功
     */
    fun save(file: File, address: String, autoConnect: Boolean): Boolean {
        val target = file.absoluteFile
        val temp = File(target.parentFile, target.name + ".tmp")
        return synchronized(LOCK) {
            try {
                ensureParent(target)
                val root = JsonObject()
                root.addProperty("address", address)
                root.addProperty("autoConnect", autoConnect)
                temp.writeText(root.toString())
                replaceAtomically(temp, target)
            } catch (e: Exception) {
                logWarn("自动进服配置写不进去：${target.name}", e)
                false
            } finally {
                if (temp.exists()) temp.delete()
            }
        }
    }

    // -------------------------------------------------------- 地址规范化

    /**
     * 把用户输入/指令里的地址规范成 `host:port` 或 `[IPv6]:port`。
     *
     * - 接受 `host[:port]` 与 `[IPv6][:port]`，没写端口补上 25565；
     * - 主机名统一小写，端口去掉多余前导零；IPv6 保留方括号（内部小写）；
     * - 拒绝空 host、任意空白、斜杠/反斜杠、控制字符、非数字端口、0 或大于 65535 的端口；
     * - 返回 null 表示地址不合法，调用方负责提示用法。
     *
     * 网址/路径红线由 [EasyCommandParser] 在整行层面先查，这里只做地址自身校验，不绕过它。
     */
    fun normalizeAddress(raw: String): String? {
        if (raw.isEmpty()) return null
        for (ch in raw) {
            if (ch.isWhitespace() || ch.isISOControl()) return null
            if (ch == '/' || ch == '\\') return null
        }

        // [IPv6] 或 [IPv6]:port
        if (raw[0] == '[') {
            val close = raw.indexOf(']')
            if (close < 0 || close != raw.lastIndexOf(']')) return null
            val inner = raw.substring(1, close)
            if (!isIpv6Literal(inner)) return null
            val rest = raw.substring(close + 1)
            val port = if (rest.isEmpty()) {
                DEFAULT_PORT
            } else {
                if (!rest.startsWith(":")) return null
                parsePort(rest.substring(1)) ?: return null
            }
            return "[" + inner.lowercase(Locale.ROOT) + "]:" + port
        }
        if (raw.indexOf('[') >= 0 || raw.indexOf(']') >= 0) return null

        // host 或 host:port（未加方括号的 IPv6 有多个冒号，直接拒绝，提示用 [IPv6]:port）
        val firstColon = raw.indexOf(':')
        if (firstColon >= 0 && raw.indexOf(':', firstColon + 1) >= 0) return null
        val host: String
        val port: Int
        if (firstColon < 0) {
            host = raw
            port = DEFAULT_PORT
        } else {
            host = raw.substring(0, firstColon)
            port = parsePort(raw.substring(firstColon + 1)) ?: return null
        }
        if (!isValidHost(host)) return null
        return host.lowercase(Locale.ROOT) + ":" + port
    }

    private fun isValidHost(host: String): Boolean {
        if (host.isEmpty()) return false
        if (host.length > 253) return false
        if (host.startsWith('.') || host.endsWith('.')) return false
        if (host.startsWith('-') || host.endsWith('-')) return false
        if (host.contains("..")) return false
        var previousDot = false
        for (ch in host) {
            val allowed = ch.isLetterOrDigit() || ch == '-' || ch == '.' || ch == '_'
            if (!allowed) return false
            // 每一段不能以 - 开头/结尾（"." 与 ".." 上面已拒绝）
            if (ch == '.' && previousDot) return false
            previousDot = ch == '.'
        }
        val labels = host.split('.')
        for (label in labels) {
            if (label.isEmpty()) return false
            if (label.startsWith('-') || label.endsWith('-')) return false
        }
        return true
    }

    private fun parsePort(text: String): Int? {
        if (text.isEmpty()) return null
        for (ch in text) {
            if (ch !in '0'..'9') return null
        }
        val port = text.toIntOrNull() ?: return null
        return if (port in MIN_PORT..MAX_PORT) port else null
    }

    /** 校验 `[ ]` 里的 IPv6 字面量：十六进制分组 + 最多一个 `::` + 可带内嵌 IPv4 */
    private fun isIpv6Literal(text: String): Boolean {
        if (text.length !in 2..45) return false
        if (text.indexOf(':') < 0) return false
        for (ch in text) {
            if (ch !in "0123456789abcdefABCDEF:.") return false
        }
        if (text.contains(":::")) return false
        val doubleColon = text.indexOf("::")
        if (doubleColon >= 0 && text.indexOf("::", doubleColon + 2) >= 0) return false

        val groups: List<String>
        if (doubleColon >= 0) {
            val head = text.substring(0, doubleColon)
            val tail = text.substring(doubleColon + 2)
            if (head.startsWith(':') || tail.endsWith(':')) return false
            val headParts = if (head.isEmpty()) emptyList() else head.split(':')
            val tailParts = if (tail.isEmpty()) emptyList() else tail.split(':')
            groups = headParts + tailParts
        } else {
            if (text.startsWith(':') || text.endsWith(':')) return false
            groups = text.split(':')
        }
        if (groups.any { it.isEmpty() }) return false

        var count = groups.size
        var hexGroups = groups
        val last = groups.lastOrNull()
        if (last != null && last.contains('.')) {
            if (!isIpv4Literal(last)) return false
            count += 1 // IPv4 后缀占两组
            hexGroups = groups.dropLast(1)
        }
        for (group in hexGroups) {
            if (!IPV6_PART.matches(group)) return false
        }
        return if (doubleColon >= 0) count <= 8 else count == 8
    }

    private fun isIpv4Literal(text: String): Boolean {
        val parts = text.split('.')
        if (parts.size != 4) return false
        for (part in parts) {
            if (part.isEmpty() || part.length > 3) return false
            if (part.any { it !in '0'..'9' }) return false
            val value = part.toIntOrNull() ?: return false
            if (value !in 0..255) return false
        }
        return true
    }

    // ------------------------------------------------------- 多人游戏列表

    fun updateServerList(address: String): Boolean = updateServerList(serversFile(), address)

    /**
     * 把服务器写进 `servers.dat`（Minecraft 的 NBT 服务器列表）。
     *
     * - 先按 gzip 读，失败再按未压缩 NBT 读（兼容旧版预置），都失败按空列表处理并记日志；
     * - 已有相同 ip 的条目：保留名字，确保 ip；
     * - 否则已有名字为 [DEFAULT_NAME] 的条目：改它的 ip；
     * - 否则新增 name/ip/acceptTextures=1/hidden=0 的条目；
     * - 用默认 [NBTIO.writeFile]（gzip）写临时文件，重新读取校验后再原子替换目标文件。
     *
     * @return 是否成功写入并通过校验
     */
    fun updateServerList(file: File, address: String): Boolean {
        val normalized = normalizeAddress(address)
        if (normalized == null) {
            logWarn("服务器地址不合法，不更新多人游戏列表：$address")
            return false
        }
        val target = file.absoluteFile
        val temp = File(target.parentFile, target.name + ".tmp")
        return synchronized(LOCK) {
            try {
                ensureParent(target)
                val root = readServerRoot(target)
                applyServerEntry(root, normalized)
                NBTIO.writeFile(root, temp) // 默认 gzip
                val writable = try {
                    NBTIO.readFile(temp)
                } catch (e: Exception) {
                    logWarn("写入后校验服务器列表失败", e)
                    null
                }
                if (writable == null || !containsServer(writable, normalized)) {
                    logWarn("写入后的服务器列表校验不通过，保留原文件")
                    false
                } else {
                    replaceAtomically(temp, target)
                }
            } catch (e: Exception) {
                logWarn("更新多人游戏列表失败：${target.name}", e)
                false
            } finally {
                if (temp.exists()) temp.delete()
            }
        }
    }

    /** 读服务器列表根标签：先 gzip，再未压缩；都不行按空 root 处理 */
    private fun readServerRoot(file: File): CompoundTag {
        if (!file.isFile) return CompoundTag("")
        try {
            return NBTIO.readFile(file)
        } catch (gzipError: Exception) {
            // 旧版预置写进去的是未压缩 NBT，继续按未压缩试
        }
        try {
            return NBTIO.readFile(file, false, false)
        } catch (plainError: Exception) {
            logWarn("服务器列表读不出来，按空列表处理：${file.name}", plainError)
        }
        return CompoundTag("")
    }

    private fun applyServerEntry(root: CompoundTag, address: String) {
        val existing = root.get<Tag>("servers")
        val usable = existing is ListTag &&
            (existing.elementType == null || existing.elementType == CompoundTag::class.java)
        val servers: ListTag
        if (usable) {
            servers = existing
        } else {
            servers = ListTag("servers", CompoundTag::class.java)
            root.put(servers)
        }

        // 1) 已有相同 ip：保留名称，确保 ip
        var target = servers.firstOrNull { tag ->
            tag is CompoundTag && sameAddress(tag.string("ip"), address)
        } as CompoundTag?
        // 2) 否则找默认名条目：把 ip 改成新地址
        if (target == null) {
            target = servers.firstOrNull { tag ->
                tag is CompoundTag && tag.string("name") == DEFAULT_NAME
            } as CompoundTag?
        }
        if (target != null) {
            target.put(StringTag("ip", address))
            if (target.get<Tag>("name") !is StringTag) {
                target.put(StringTag("name", DEFAULT_NAME))
            }
            return
        }

        // 3) 新增条目
        val entry = CompoundTag("")
        entry.put(StringTag("name", DEFAULT_NAME))
        entry.put(StringTag("ip", address))
        entry.put(ByteTag("acceptTextures", 1.toByte()))
        entry.put(ByteTag("hidden", 0.toByte()))
        servers.add(entry)
    }

    private fun containsServer(root: CompoundTag, address: String): Boolean {
        val servers = root.get<Tag>("servers") as? ListTag ?: return false
        for (tag in servers) {
            if (tag is CompoundTag && sameAddress(tag.string("ip"), address)) return true
        }
        return false
    }

    private fun sameAddress(existing: String, normalized: String): Boolean {
        if (existing.isEmpty()) return false
        if (existing == normalized) return true
        return normalizeAddress(existing) == normalized
    }

    // -------------------------------------------------------------- 工具

    private fun ensureParent(file: File): Boolean {
        val parent = file.parentFile ?: return true
        return parent.isDirectory || parent.mkdirs()
    }

    /**
     * 原子替换：同目录内先尝试 ATOMIC_MOVE（POSIX rename），文件系统不支持时退回普通 move，
     * 再不行退回 renameTo。失败只记日志并返回 false，临时文件由调用方清理。
     */
    private fun replaceAtomically(temp: File, target: File): Boolean {
        return try {
            try {
                Files.move(
                    temp.toPath(),
                    target.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (e: AtomicMoveNotSupportedException) {
                Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            true
        } catch (e: Exception) {
            logWarn("替换文件失败：${target.name}", e)
            try {
                temp.renameTo(target)
            } catch (ignored: Throwable) {
                false
            }
        }
    }

    /** Android 的 Log 在纯 JVM 单测里是桩实现，写日志失败不能影响业务 */
    private fun logWarn(message: String, error: Throwable? = null) {
        try {
            if (error != null) Log.w(TAG, message, error) else Log.w(TAG, message)
        } catch (ignored: Throwable) {
            // 单测环境没有真实 Log
        }
    }

    private fun JsonObject.string(name: String): String {
        val element = get(name) ?: return ""
        if (!element.isJsonPrimitive) return ""
        val primitive = element.asJsonPrimitive
        return if (primitive.isString) primitive.asString else ""
    }

    private fun JsonObject.bool(name: String): Boolean {
        val element = get(name) ?: return false
        if (!element.isJsonPrimitive) return false
        val primitive = element.asJsonPrimitive
        return if (primitive.isBoolean) primitive.asBoolean else false
    }

    private fun CompoundTag.string(name: String): String {
        val tag = get<Tag>(name) ?: return ""
        return if (tag is StringTag) tag.value.orEmpty() else ""
    }
}
