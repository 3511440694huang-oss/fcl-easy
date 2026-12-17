package com.tungsten.fcl.easy

import android.content.Context
import android.util.Log
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.tungsten.fcl.BuildConfig
import com.tungsten.fcl.R
import com.tungsten.fcl.setting.ConfigHolder
import com.tungsten.fcl.setting.DownloadSource
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.ConnectException
import java.net.HttpURLConnection
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.security.MessageDigest
import java.util.zip.ZipInputStream

/**
 * 指令执行引擎：把解析好的 [Instruction.Command] 变成真正的文件。
 *
 * 只做三件事：查 Modrinth 拿版本 → 下文件 → 落盘记清单。所有网络请求都用 JDK 自带的
 * [HttpURLConnection]，JSON 用 FCL 已有的 Gson，不引新依赖（CONTRACT.md 第 2 节）。
 *
 * 几个硬约束（写在这里免得后面改坏）：
 * 1. **版本必须按实例挑**：MC 版本固定 [EasyContract.BASE_VERSION]，模组必须带 fabric 加载器，
 *    否则装了不兼容的 jar 会直接开不了游戏。
 * 2. **依赖要递归**：Modrinth 的 `required` 前置补到深度 [MAX_DEPENDENCY_DEPTH] 为止，已访问的
 *    项目 id 不再下探，避免环形依赖。
 * 3. **下载必须校验 SHA-1**：对了才改名落盘，不对就删掉报错（宁可失败也不装坏文件）。
 *
 * 所有方法都是阻塞的，必须在 IO 线程调用；进度与结果通过回调交给 UI。
 */
object EasyCommandExecutor {

    private const val TAG = "EasyCommandExecutor"

    /** Modrinth 官方接口 */
    private const val API_BASE = "https://api.modrinth.com/v2"

    /** mcimirror 的 API 镜像：只加速元数据，文件还是要回源 cdn.modrinth.com */
    private const val MIRROR_API_BASE = "https://mod.mcimirror.top/modrinth/v2"

    /** 依赖递归深度上限，防环 */
    private const val MAX_DEPENDENCY_DEPTH = 5

    private const val CONNECT_TIMEOUT_MS = 15_000
    private const val READ_TIMEOUT_MS = 30_000
    private const val BUFFER_SIZE = 64 * 1024

    /** Modrinth 要求带 UA，Android 默认 UA 会被回 403 */
    private const val USER_AGENT = "FCL-Easy/" + BuildConfig.VERSION_NAME + " (Android)"

    /**
     * 下面是 strings_easy.xml 里暂时还没有的文案，先集中放这里，等 lead 补 string 后一行替换。
     * 错误类文案（断网/空间不足/找不到…）一律走 R.string，不在这里硬编码。
     */
    private const val MSG_REMOVED = "已卸载：%s"
    private const val MSG_REMOVE_MISSING = "没找到要卸载的东西"
    private const val MSG_SOURCE_USAGE = "用法：#源 自动 / 官方 / 镜像"
    private const val MSG_SOURCE_SET = "下载源已切换：%s"
    private const val MSG_REPAIR_OK = "检查完成，文件都好好的"
    private const val MSG_REPAIR_DONE = "检查完成，修好了 %d 个文件"
    private const val MSG_NO_CONTENT = "现在还没装额外内容"
    private const val MSG_RESET_DONE = "配置已恢复成预置默认"
    private const val MSG_SERVER_USAGE = "用法：#服务器 地址（如 frp-sea.com:51609） / #服务器 开 / #服务器 关"
    private const val MSG_SERVER_CURRENT = "当前服务器：%s"
    private const val MSG_SERVER_NOT_SET = "还没设置过群主服务器地址"
    private const val MSG_SERVER_AUTO_ON = "自动进服：已开启"
    private const val MSG_SERVER_AUTO_OFF = "自动进服：已关闭"
    private const val MSG_SERVER_SET = "已设置群主服务器：%s\n下次点开始游戏会直接进服"
    private const val MSG_SERVER_CLOSED = "自动进服已关闭，下次点开始游戏会先进主菜单"
    private const val MSG_SERVER_REOPENED = "自动进服已开启，下次点开始游戏会直接进服"
    private const val MSG_SERVER_NEED_ADDRESS = "还没设置过服务器地址，请先发：#服务器 地址"
    private const val MSG_SERVER_SAVE_FAILED = "服务器设置没保存成功，请再试一次"
    private const val MSG_SERVER_LIST_FAILED = "服务器列表没更新成功，但自动进服设置已保存"

    private const val MANIFEST_VERSION = 1

    private val MANIFEST_LOCK = Any()
    private val HEX = "0123456789abcdef".toCharArray()

    /** 一次批量执行的结果统计 */
    data class Summary(val okLines: Int, val failedLines: Int)

    // ------------------------------------------------------------------ 入口

    /**
     * 逐行执行指令（阻塞，需要在 IO 线程调用）。
     *
     * 单行失败不影响其它行；每行执行完通过 [onLine] 回一行或多行中文结果，
     * 过程通过 [onProgress] 回百分比 + 中文状态。
     *
     * 进程级串行：模组库允许多行同时安装，若两个任务共享同一前置（例如 fabric-api），
     * 固定 `.part` 临时文件会互相覆盖。整个执行器串行后，UI 仍然可以同时显示多个「安装中」，
     * 实际下载/写清单排队完成。
     *
     * @param onProgress (percent 0..100, 中文状态文案)
     * @param onLine (第几条指令，从 1 开始, 该指令的中文结果，可能含换行)
     */
    @Synchronized
    fun run(
        context: Context,
        instructions: List<Instruction>,
        onProgress: (Int, String) -> Unit,
        onLine: (Int, String) -> Unit
    ): Summary {
        val total = instructions.size.coerceAtLeast(1)
        val index = EasyModIndex.load(context)
        var ok = 0
        var failed = 0

        for ((position, instruction) in instructions.withIndex()) {
            val basePercent = position * 100 / total
            val outcome = try {
                when (instruction) {
                    is Instruction.Invalid -> Outcome(false, listOf(invalidMessage(context, instruction)))
                    is Instruction.Command -> execute(context, instruction, index, basePercent, onProgress)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "指令执行失败：${instruction.raw}", t)
                Outcome(false, listOf(context.getString(t.easyMessageRes())))
            }
            if (outcome.success) ok++ else failed++
            if (outcome.lines.isNotEmpty()) {
                onLine(position + 1, outcome.lines.joinToString("\n"))
            }
            onProgress((position + 1) * 100 / total, context.getString(R.string.easy_cmd_running))
        }
        return Summary(ok, failed)
    }

    /** 把解析错误翻译成中文（文案全部来自 strings_easy.xml） */
    fun invalidMessage(context: Context, invalid: Instruction.Invalid): String =
        when (invalid.reason) {
            Instruction.Invalid.Reason.URL_OR_PATH -> context.getString(R.string.easy_cmd_reject_url)
            Instruction.Invalid.Reason.UNKNOWN_ACTION,
            Instruction.Invalid.Reason.MALFORMED ->
                context.getString(R.string.easy_cmd_reject_unknown, invalid.raw.trim().ifEmpty { invalid.detail })
        }

    // -------------------------------------------------------------- 动作分发

    private class Outcome(val success: Boolean, val lines: List<String>)

    private fun execute(
        context: Context,
        command: Instruction.Command,
        index: EasyModIndex,
        basePercent: Int,
        onProgress: (Int, String) -> Unit
    ): Outcome = when (command.action) {
        EasyAction.INSTALL -> install(context, command, index, basePercent, onProgress)
        EasyAction.REMOVE -> remove(context, command, index)
        EasyAction.LIST -> listInstalled(context, index)
        EasyAction.SOURCE -> setSource(context, command)
        EasyAction.SERVER -> server(command)
        EasyAction.REPAIR -> repair(context, index, basePercent, onProgress)
        EasyAction.RESET_CONFIG -> resetConfig(context, basePercent, onProgress)
        EasyAction.HELP -> Outcome(true, listOf(context.getString(R.string.easy_cmd_help_body)))
        EasyAction.VERSION -> Outcome(
            true,
            listOf(
                context.getString(
                    R.string.easy_version_info,
                    "${EasyContract.EASY_RELEASE} (${BuildConfig.VERSION_NAME})",
                    EasyContract.BASE_VERSION
                )
            )
        )
    }

    // ---------------------------------------------------------------- #装

    private fun install(
        context: Context,
        command: Instruction.Command,
        index: EasyModIndex,
        basePercent: Int,
        onProgress: (Int, String) -> Unit
    ): Outcome {
        val lines = ArrayList<String>()
        var success = true
        val visited = HashSet<String>()
        val reporter: (String) -> Unit = { message -> onProgress(basePercent, message) }
        for (item in command.items) {
            val itemOk = try {
                installItem(context, item, index, visited, lines, reporter)
            } catch (t: Throwable) {
                Log.w(TAG, "安装失败：${item.name}", t)
                lines.add(context.getString(t.easyMessageRes()))
                false
            }
            if (!itemOk) success = false
        }
        return Outcome(success, lines)
    }

    private fun installItem(
        context: Context,
        item: EasyItem,
        index: EasyModIndex,
        visited: MutableSet<String>,
        lines: MutableList<String>,
        reporter: (String) -> Unit
    ): Boolean {
        val project = try {
            resolveProject(item, index)
        } catch (e: NotFoundException) {
            lines.add(context.getString(R.string.easy_err_not_found))
            return false
        }

        // 指令里写死了类型但与项目实际类型不符：不往错目录里塞文件
        if (item.type != null && item.type != project.type) {
            lines.add(context.getString(R.string.easy_err_not_found))
            return false
        }

        return installProject(context, project, item.version, null, 0, visited, lines, reporter)
    }

    /**
     * 安装一个项目（含前置递归）。
     *
     * @param constraint `@版本` 约束；null 表示最新兼容版
     * @param pinnedVersionId 前置里写死的版本 id（优先用，但要重新校验兼容性）
     */
    private fun installProject(
        context: Context,
        project: ProjectRef,
        constraint: String?,
        pinnedVersionId: String?,
        depth: Int,
        visited: MutableSet<String>,
        lines: MutableList<String>,
        reporter: (String) -> Unit
    ): Boolean {
        if (!visited.add(project.projectId.ifEmpty { project.slug })) return true

        val version = try {
            selectVersion(project, constraint, pinnedVersionId)
        } catch (t: Throwable) {
            lines.add(context.getString(t.easyMessageRes()))
            return false
        }
        if (version == null) {
            lines.add(context.getString(R.string.easy_err_no_version))
            return false
        }

        val payload = primaryFile(version)
        if (payload == null) {
            lines.add(context.getString(R.string.easy_err_download))
            return false
        }

        reporter(context.getString(R.string.easy_cmd_running) + "：" + project.displayName)
        try {
            downloadAndRecord(context, project, version, payload, reporter)
        } catch (t: Throwable) {
            Log.w(TAG, "下载失败：${project.slug}", t)
            lines.add(context.getString(t.easyMessageRes()))
            return false
        }
        lines.add(context.getString(R.string.easy_cmd_done) + "：" + project.displayName)

        if (depth >= MAX_DEPENDENCY_DEPTH) return true

        // 前置：只处理 required，optional 不自动装（会越滚越大）
        for (dependency in requiredDependencies(version)) {
            val dependencyId = dependency.first
            if (dependencyId.isEmpty()) continue
            val dependencyRef = projectRefOfDependency(dependencyId)
            val dependencyOk = try {
                installProject(
                    context,
                    dependencyRef,
                    null,
                    dependency.second,
                    depth + 1,
                    visited,
                    lines,
                    reporter
                )
            } catch (t: Throwable) {
                // 前置失败不阻断主内容：记日志，最后汇总里不弹错误（前置缺了游戏会自己报缺 mod）
                Log.w(TAG, "前置安装失败：$dependencyId", t)
                false
            }
            if (!dependencyOk) Log.i(TAG, "前置未装上：$dependencyId")
        }
        return true
    }

    // ------------------------------------------------------- 项目 / 版本解析

    private data class ProjectRef(
        val slug: String,
        val projectId: String,
        val title: String,
        val type: EasyItemType,
        val chineseName: String
    ) {
        val displayName: String
            get() = chineseName.ifEmpty { title.ifEmpty { slug } }
    }

    /**
     * 名字 → 项目。顺序：本地 CSV 的 slug → 名字本身就是 slug → 远程按英文名搜。
     * 全程不做「差不多就装」的猜测：搜不到就报找不到（CONTRACT.md 5.3 / 设计文档 3.4）。
     */
    private fun resolveProject(item: EasyItem, index: EasyModIndex): ProjectRef {
        val entry = index.resolve(item.name)
        val candidates = LinkedHashSet<String>()
        entry?.slug?.takeIf { it.isNotEmpty() }?.let { candidates.add(it) }
        if (item.name.none { it.code > 127 } && item.name.length in 2..64) candidates.add(item.name)

        for (slug in candidates) {
            val project = tryGetProject(slug) ?: continue
            return project.copy(chineseName = entry?.displayName.orEmpty())
        }

        // CSV 里的 slug 过期/为空时，退回 Modrinth 搜索（中文名搜不到，只用英文名）
        val english = entry?.englishName.orEmpty()
        val query = if (english.isNotBlank()) english else item.name
        if (query.any { it.code > 127 }) throw NotFoundException()
        val hitSlug = searchSlug(query, item.type ?: EasyItemType.MOD) ?: throw NotFoundException()
        val project = tryGetProject(hitSlug) ?: throw NotFoundException()
        return project.copy(chineseName = entry?.displayName.orEmpty())
    }

    private fun tryGetProject(slugOrId: String): ProjectRef? {
        val json = try {
            getJson("/project/$slugOrId").asJsonObject
        } catch (e: NotFoundException) {
            return null
        }
        val slug = json.str("slug").ifEmpty { slugOrId }
        val id = json.str("id").ifEmpty { slug }
        val type = projectType(json, slug, id)
        return ProjectRef(slug, id, json.str("title"), type, "")
    }

    private fun projectType(json: JsonObject, slug: String, id: String): EasyItemType =
        when (json.str("project_type")) {
            "mod" -> EasyItemType.MOD
            "resourcepack" -> EasyItemType.RESOURCE_PACK
            "shader" -> EasyItemType.SHADER
            else -> probeType(slug, id)
        }

    /** 镜像返回的 JSON 可能缺字段：按「模组 → 资源包 → 光影」探测 */
    private fun probeType(slug: String, id: String): EasyItemType {
        val key = id.ifEmpty { slug }
        val mods = runCatching { fetchVersions(key, EasyItemType.MOD) }.getOrDefault(emptyList())
        if (mods.isNotEmpty()) return EasyItemType.MOD
        val packs = runCatching { fetchVersions(key, EasyItemType.RESOURCE_PACK) }.getOrDefault(emptyList())
        if (packs.isNotEmpty()) return EasyItemType.RESOURCE_PACK
        return EasyItemType.SHADER
    }

    private fun projectRefOfDependency(projectId: String): ProjectRef {
        val json = runCatching { getJson("/project/$projectId").asJsonObject }.getOrNull()
        val slug = json?.str("slug")?.ifEmpty { projectId } ?: projectId
        val type = json?.let { projectType(it, slug, projectId) } ?: EasyItemType.MOD
        return ProjectRef(slug, projectId, json?.str("title").orEmpty(), type, "")
    }

    private fun searchSlug(query: String, type: EasyItemType): String? {
        val facet = when (type) {
            EasyItemType.MOD -> "mod"
            EasyItemType.RESOURCE_PACK -> "resourcepack"
            EasyItemType.SHADER -> "shader"
        }
        val path = "/search?query=" + encode(query) + "&limit=5&facets=" + encode("[[\"project_type:$facet\"]]")
        // getJson 返回的是 JsonElement，取数组字段前先收窄成对象
        val root = getJson(path)
        val hits = if (root.isJsonObject) root.asJsonObject.arr("hits") else null
        if (hits == null) return null
        val first = hits.firstOrNull { it.isJsonObject }?.asJsonObject ?: return null
        return first.str("slug").ifEmpty { first.str("project_id") }.ifEmpty { null }
    }

    /**
     * 按目标实例挑版本：game_versions 必须含 [EasyContract.BASE_VERSION]，模组必须支持 fabric。
     * 列表按发布日期倒序取第一个（与设计文档约定的 `[0]` 一致），再叠加 `@版本` 前缀约束。
     */
    private fun selectVersion(
        project: ProjectRef,
        constraint: String?,
        pinnedVersionId: String?
    ): JsonObject? {
        if (pinnedVersionId != null) {
            val pinned = try {
                getJson("/version/$pinnedVersionId").asJsonObject
            } catch (e: NotFoundException) {
                null
            }
            if (pinned != null && isCompatible(pinned, project.type)) return pinned
        }
        val versions = fetchVersions(project.slug.ifEmpty { project.projectId }, project.type)
        if (versions.isEmpty()) return null
        val sorted = versions.sortedByDescending { it.str("date_published") }
        if (constraint.isNullOrBlank() || constraint == "最新") return sorted.first()
        return sorted.firstOrNull {
            it.str("version_number").contains(constraint, ignoreCase = true) ||
                it.str("name").contains(constraint, ignoreCase = true)
        }
    }

    private fun isCompatible(version: JsonObject, type: EasyItemType): Boolean {
        val gameVersions = version.arr("game_versions")?.strings().orEmpty()
        if (gameVersions.isNotEmpty() && !gameVersions.contains(EasyContract.BASE_VERSION)) return false
        if (type == EasyItemType.MOD) {
            val loaders = version.arr("loaders")?.strings().orEmpty()
            if (!loaders.contains("fabric")) return false
        }
        return true
    }

    /**
     * 拉版本列表。
     * 模组必须带 `loaders=["fabric"]`；资源包/光影**不能带** loader 过滤
     * （它们的 loaders 是 minecraft/iris，带上 fabric 会返回空数组）。
     */
    private fun fetchVersions(idOrSlug: String, type: EasyItemType): List<JsonObject> {
        val query = StringBuilder()
        query.append("?game_versions=").append(encode("[\"" + EasyContract.BASE_VERSION + "\"]"))
        if (type == EasyItemType.MOD) query.append("&loaders=").append(encode("[\"fabric\"]"))
        val json = getJson("/project/$idOrSlug/version$query")
        if (!json.isJsonArray) throw EasyException(R.string.easy_err_download)
        return json.asJsonArray.mapNotNull { if (it.isJsonObject) it.asJsonObject else null }
    }

    /** `dependencies[]` 里 required 的条目：project_id + 可选 version_id */
    private fun requiredDependencies(version: JsonObject): List<Pair<String, String?>> {
        val dependencies = version.arr("dependencies") ?: return emptyList()
        val result = ArrayList<Pair<String, String?>>(dependencies.size())
        for (element in dependencies) {
            if (!element.isJsonObject) continue
            val dependency = element.asJsonObject
            if (dependency.str("dependency_type") != "required") continue
            val projectId = dependency.str("project_id")
            if (projectId.isEmpty()) continue
            val versionId = dependency.str("version_id").ifEmpty { null }
            result.add(projectId to versionId)
        }
        return result
    }

    // ------------------------------------------------------------------ 下载

    private data class FilePayload(
        val url: String,
        val fileName: String,
        val size: Long,
        val sha1: String
    )

    private fun primaryFile(version: JsonObject): FilePayload? {
        val files = version.arr("files") ?: return null
        val objects = files.mapNotNull { if (it.isJsonObject) it.asJsonObject else null }
        if (objects.isEmpty()) return null
        val primary = objects.firstOrNull { element ->
            element.get("primary")?.let { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean && it.asBoolean } == true
        } ?: objects.first()
        val url = primary.str("url")
        if (url.isEmpty()) return null
        val fileName = primary.str("filename").ifEmpty { url.substringAfterLast('/') }
        val size = primary.get("size")?.takeIf { it.isJsonPrimitive }?.asLong ?: -1L
        val sha1 = primary.obj("hashes")?.str("sha1").orEmpty()
        return FilePayload(url, fileName, size, sha1)
    }

    private fun downloadAndRecord(
        context: Context,
        project: ProjectRef,
        version: JsonObject,
        payload: FilePayload,
        reporter: (String) -> Unit
    ): Boolean {
        val directory = directoryFor(project.type)
        if (!directory.isDirectory && !directory.mkdirs()) throw DiskException()
        val destination = File(directory, safeFileName(payload.fileName))

        // 幂等：同名同大小视为已装，跳过下载（重复粘贴同一串指令不会重复下）
        if (destination.isFile && payload.size > 0 && destination.length() == payload.size) {
            recordInstalled(project, version, destination, payload)
            return false
        }

        val usable = directory.usableSpace
        if (usable > 0 && payload.size > 0 && usable < payload.size + 8L * 1024 * 1024) throw DiskException()

        download(payload, destination)
        recordInstalled(project, version, destination, payload)
        return true
    }

    private fun download(payload: FilePayload, destination: File) {
        val temporary = File(destination.parentFile, destination.name + ".part")
        try {
            val connection = open(payload.url)
            try {
                val code = connection.responseCode
                if (code !in 200..299) throw EasyException(R.string.easy_err_download)
                connection.inputStream.use { input ->
                    BufferedOutputStream(FileOutputStream(temporary), BUFFER_SIZE).use { output ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                        }
                    }
                }
            } finally {
                connection.disconnect()
            }

            if (payload.sha1.isNotEmpty()) {
                val actual = sha1(temporary)
                if (!actual.equals(payload.sha1, ignoreCase = true)) throw HashMismatchException()
            }

            if (destination.exists() && !destination.delete()) throw DiskException()
            if (!temporary.renameTo(destination)) {
                temporary.copyTo(destination, overwrite = true)
                temporary.delete()
            }
        } catch (t: Throwable) {
            temporary.delete()
            throw t
        }
    }

    // ---------------------------------------------------------------- 已装清单

    /**
     * 已装条目。清单落在 [EasyPaths.installedManifest]，`#查` 读它、`#修` 靠它校验、
     * `#卸` 靠它定位文件。手工读写 JSON（不靠反射），字段少、改动可控。
     */
    private data class InstalledEntry(
        val type: String,
        val name: String,
        val slug: String,
        val projectId: String,
        val fileName: String,
        val version: String,
        val size: Long,
        val sha1: String,
        val installedAt: Long
    )

    private fun loadManifest(): MutableList<InstalledEntry> {
        val file = EasyPaths.installedManifest
        val result = ArrayList<InstalledEntry>()
        if (!file.isFile) return result
        try {
            val root = JsonParser.parseString(file.readText()).takeIf { it.isJsonObject }?.asJsonObject ?: return result
            val entries = root.arr("entries") ?: return result
            for (element in entries) {
                if (!element.isJsonObject) continue
                val json = element.asJsonObject
                val fileName = json.str("fileName")
                if (fileName.isEmpty()) continue
                result.add(
                    InstalledEntry(
                        type = json.str("type").ifEmpty { "mod" },
                        name = json.str("name"),
                        slug = json.str("slug"),
                        projectId = json.str("projectId"),
                        fileName = fileName,
                        version = json.str("version"),
                        size = json.get("size")?.takeIf { it.isJsonPrimitive }?.asLong ?: -1L,
                        sha1 = json.str("sha1"),
                        installedAt = json.get("installedAt")?.takeIf { it.isJsonPrimitive }?.asLong ?: 0L
                    )
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "已装清单读不出来，按空清单处理", e)
        }
        return result
    }

    private fun saveManifest(entries: List<InstalledEntry>) {
        synchronized(MANIFEST_LOCK) {
            try {
                val root = JsonObject()
                root.addProperty("version", MANIFEST_VERSION)
                val array = JsonArray()
                for (entry in entries) {
                    val json = JsonObject()
                    json.addProperty("type", entry.type)
                    json.addProperty("name", entry.name)
                    json.addProperty("slug", entry.slug)
                    json.addProperty("projectId", entry.projectId)
                    json.addProperty("fileName", entry.fileName)
                    json.addProperty("version", entry.version)
                    json.addProperty("size", entry.size)
                    json.addProperty("sha1", entry.sha1)
                    json.addProperty("installedAt", entry.installedAt)
                    array.add(json)
                }
                root.add("entries", array)
                val file = EasyPaths.installedManifest
                file.parentFile?.mkdirs()
                val temporary = File(file.parentFile, file.name + ".tmp")
                temporary.writeText(root.toString())
                if (!temporary.renameTo(file)) {
                    temporary.copyTo(file, overwrite = true)
                    temporary.delete()
                }
            } catch (e: Exception) {
                // 清单写不进去不影响游戏，只影响 #查/#修 的显示，记日志即可
                Log.w(TAG, "已装清单写不进去", e)
            }
        }
    }

    private fun recordInstalled(
        project: ProjectRef,
        version: JsonObject,
        file: File,
        payload: FilePayload
    ) {
        synchronized(MANIFEST_LOCK) {
            val entries = loadManifest()
            // 同一个项目换文件名（例如 1.0.jar → 1.1.jar）时，旧 jar 必须一起移除，
            // 否则 Fabric 会同时加载两个版本，轻则 duplicate mod，重则直接崩。
            // 只处理清单里登记过的项目；预置包自带、未登记的项目不动。
            val previous = entries.filter { old ->
                old.type == typeName(project.type) && old.fileName != file.name &&
                        ((project.projectId.isNotEmpty() && old.projectId == project.projectId) ||
                                (project.slug.isNotEmpty() && old.slug == project.slug))
            }
            for (old in previous) {
                val oldFile = File(directoryFor(typeOf(old.type)), old.fileName)
                if (oldFile.isFile) {
                    val disabled = File(oldFile.parentFile, oldFile.name + ".disabled")
                    if (oldFile.renameTo(disabled)) {
                        Log.i(TAG, "已停用旧版本：${old.fileName}")
                    } else if (oldFile.delete()) {
                        Log.i(TAG, "已删除旧版本：${old.fileName}")
                    }
                }
                entries.remove(old)
            }
            entries.removeAll { it.fileName == file.name && it.type == typeName(project.type) }
            entries.add(
                InstalledEntry(
                    type = typeName(project.type),
                    name = project.displayName,
                    slug = project.slug,
                    projectId = project.projectId,
                    fileName = file.name,
                    version = version.str("version_number"),
                    size = if (file.length() > 0) file.length() else payload.size,
                    sha1 = payload.sha1,
                    installedAt = System.currentTimeMillis()
                )
            )
            saveManifest(entries)
        }
    }

    // ------------------------------------------------------------------ #查

    private fun listInstalled(context: Context, index: EasyModIndex): Outcome {
        val entries = loadManifest()
        val lines = ArrayList<String>()
        val known = HashSet<String>()
        for (entry in entries) {
            val file = File(directoryFor(typeOf(entry.type)), entry.fileName)
            known.add(file.absolutePath)
            val name = entry.name.ifEmpty {
                index.bySlug(entry.slug)?.displayName ?: entry.slug.ifEmpty { entry.fileName }
            }
            val version = entry.version
            lines.add("· " + name + if (version.isEmpty()) "" else "  " + version)
        }

        val extras = ArrayList<File>()
        for (type in EasyItemType.values()) {
            val directory = directoryFor(type)
            val children = directory.listFiles() ?: continue
            for (child in children) {
                if (!child.isFile) continue
                if (child.name.endsWith(".part") || child.name.endsWith(".tmp")) continue
                if (child.name.endsWith(".disabled")) continue
                if (known.contains(child.absolutePath)) continue
                extras.add(child)
            }
        }
        extras.forEach { file ->
            // 预置包里的 mod 没登记进清单，靠文件名反查中文名，查不到就显示文件名
            val name = index.byFileName(file.name)?.displayName ?: file.name
            lines.add("· " + name)
        }

        if (lines.isEmpty()) return Outcome(true, listOf(context.getString(R.string.easy_home_status_mods, 0), MSG_NO_CONTENT))

        val header = context.getString(R.string.easy_home_status_mods, entries.size + extras.size)
        lines.add(0, header)
        return Outcome(true, lines)
    }

    // ------------------------------------------------------------------ #卸

    private fun remove(context: Context, command: Instruction.Command, index: EasyModIndex): Outcome {
        val entries = loadManifest()
        val purge = command.args.contains("彻底")
        val lines = ArrayList<String>()
        var success = true

        for (item in command.items) {
            val key = EasyModIndex.normalizeName(item.name)
            val targets = LinkedHashMap<File, String>()

            // 1) 清单里登记过的：按记录的文件名精确定位
            val recorded = entries.firstOrNull { matches(it, key) }
            if (recorded != null) {
                val file = File(directoryFor(typeOf(recorded.type)), recorded.fileName)
                val display = recorded.name.ifEmpty {
                    index.bySlug(recorded.slug)?.displayName ?: recorded.fileName
                }
                targets[file] = display
            } else {
                // 2) 预置包里自带、没登记过的：按 slug 前缀或文件名反查扫描目录
                val entry = index.resolve(item.name)
                if (entry != null && entry.slug.isNotEmpty()) {
                    for (type in EasyItemType.values()) {
                        val children = directoryFor(type).listFiles() ?: continue
                        for (child in children) {
                            if (!child.isFile) continue
                            if (child.name.endsWith(".disabled")) continue
                            val matchedByName = child.name.startsWith(entry.slug, ignoreCase = true)
                            val matchedByIndex = index.byFileName(child.name)?.slug == entry.slug
                            if (matchedByName || matchedByIndex) targets[child] = entry.displayName
                        }
                    }
                }
            }

            if (targets.isEmpty()) {
                success = false
                lines.add(MSG_REMOVE_MISSING)
                continue
            }

            for ((file, display) in targets) {
                val removed = try {
                    when {
                        !file.isFile -> true
                        purge -> file.delete()
                        else -> file.renameTo(File(file.parentFile, file.name + ".disabled"))
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "卸载失败：${file.name}", t)
                    false
                }
                if (removed) {
                    entries.removeAll { it.fileName == file.name }
                    lines.add(MSG_REMOVED.format(display))
                } else {
                    success = false
                    lines.add(context.getString(R.string.easy_err_download))
                }
            }
            saveManifest(entries)
        }
        return Outcome(success, lines)
    }

    private fun matches(entry: InstalledEntry, normalizedName: String): Boolean {
        if (normalizedName.isEmpty()) return false
        val candidates = ArrayList<String>(3)
        candidates.add(entry.name)
        candidates.add(entry.slug)
        candidates.add(entry.fileName.substringBeforeLast('.'))
        return candidates.any { candidate ->
            val normalized = EasyModIndex.normalizeName(candidate)
            normalized.isNotEmpty() && (normalized == normalizedName || normalized.contains(normalizedName))
        }
    }

    // ------------------------------------------------------------------ #源

    private fun setSource(context: Context, command: Instruction.Command): Outcome {
        val argument = command.args.firstOrNull { !it.contains('=') }
            ?: return Outcome(false, listOf(MSG_SOURCE_USAGE))
        val source = when (argument.lowercase()) {
            "自动", "default" -> DownloadSource.DEFAULT
            "官方", "official" -> DownloadSource.OFFICIAL
            "镜像", "mirror" -> DownloadSource.MIRROR
            else -> return Outcome(false, listOf(MSG_SOURCE_USAGE))
        }
        return try {
            ConfigHolder.config().fileDownloadSource = source.name
            Outcome(true, listOf(MSG_SOURCE_SET.format(argument)))
        } catch (t: Throwable) {
            Log.w(TAG, "切换下载源失败", t)
            Outcome(false, listOf(context.getString(R.string.easy_err_download)))
        }
    }

    // -------------------------------------------------------------- #服务器

    /**
     * `#服务器`：把群主服务器写进 `.easy_server.json` 并同步 `servers.dat`。
     *
     * 这些操作只碰本地配置，不联网、不依赖 FCL 配置初始化，所以成功与否都直接给中文结果。
     * 语义见 README / CONTRACT.md 5.2：
     * - 无参数：显示当前地址、自动进服开关与用法；
     * - `<地址>`：规范化后开启自动进服并更新多人游戏列表；
     * - `关`（关闭/off）：保留地址，只关自动进服；
     * - `开`（开启/on）：用已保存的地址重新开启自动进服。
     */
    private fun server(command: Instruction.Command): Outcome {
        val state = EasyServerSettings.load()
        val args = command.args
        if (args.isEmpty()) {
            val lines = ArrayList<String>()
            if (state.configured && state.address.isNotEmpty()) {
                lines.add(MSG_SERVER_CURRENT.format(state.address))
            } else {
                lines.add(MSG_SERVER_NOT_SET)
            }
            lines.add(if (state.launchAddress.isNotEmpty()) MSG_SERVER_AUTO_ON else MSG_SERVER_AUTO_OFF)
            lines.add(MSG_SERVER_USAGE)
            return Outcome(true, lines)
        }
        if (args.size > 1) return Outcome(false, listOf(MSG_SERVER_USAGE))

        val argument = args[0]
        return when (argument.lowercase()) {
            "关", "关闭", "off" -> {
                if (!state.configured || state.address.isEmpty()) {
                    Outcome(false, listOf(MSG_SERVER_NEED_ADDRESS, MSG_SERVER_USAGE))
                } else if (EasyServerSettings.save(state.address, false)) {
                    Outcome(true, listOf(MSG_SERVER_CLOSED))
                } else {
                    Outcome(false, listOf(MSG_SERVER_SAVE_FAILED))
                }
            }

            "开", "开启", "on" -> {
                if (!state.configured || state.address.isEmpty()) {
                    Outcome(false, listOf(MSG_SERVER_NEED_ADDRESS, MSG_SERVER_USAGE))
                } else if (EasyServerSettings.save(state.address, true)) {
                    Outcome(true, listOf(MSG_SERVER_REOPENED))
                } else {
                    Outcome(false, listOf(MSG_SERVER_SAVE_FAILED))
                }
            }

            else -> {
                val address = EasyServerSettings.normalizeAddress(argument)
                if (address == null) {
                    Outcome(false, listOf(MSG_SERVER_USAGE))
                } else if (!EasyServerSettings.save(address, true)) {
                    Outcome(false, listOf(MSG_SERVER_SAVE_FAILED))
                } else {
                    val lines = ArrayList<String>()
                    lines.add(MSG_SERVER_SET.format(address))
                    if (!EasyServerSettings.updateServerList(address)) {
                        lines.add(MSG_SERVER_LIST_FAILED)
                    }
                    Outcome(true, lines)
                }
            }
        }
    }

    // ------------------------------------------------------------------ #修

    private fun repair(
        context: Context,
        index: EasyModIndex,
        basePercent: Int,
        onProgress: (Int, String) -> Unit
    ): Outcome {
        val entries = loadManifest()
        if (entries.isEmpty()) return Outcome(true, listOf(MSG_REPAIR_OK))

        var failed = 0
        var fixed = 0
        for (entry in entries) {
            val directory = directoryFor(typeOf(entry.type))
            val file = File(directory, entry.fileName)
            val healthy = file.isFile &&
                (entry.size <= 0 || file.length() == entry.size) &&
                (entry.sha1.isEmpty() || runCatching { sha1(file) }.getOrDefault("").equals(entry.sha1, true))
            if (healthy) continue

            val display = entry.name.ifEmpty {
                index.bySlug(entry.slug)?.displayName ?: entry.fileName
            }
            onProgress(basePercent, context.getString(R.string.easy_cmd_running) + "：" + display)
            val repaired = try {
                val project = ProjectRef(
                    slug = entry.slug.ifEmpty { entry.projectId },
                    projectId = entry.projectId.ifEmpty { entry.slug },
                    title = entry.name,
                    type = typeOf(entry.type),
                    chineseName = entry.name
                )
                val version = selectVersion(project, entry.version.ifBlank { null }, null)
                val payload = version?.let { primaryFile(it) }
                if (version == null || payload == null) {
                    false
                } else {
                    downloadAndRecord(context, project, version, payload) { }
                    true
                }
            } catch (t: Throwable) {
                Log.w(TAG, "修复失败：${entry.fileName}", t)
                false
            }
            if (repaired) fixed++ else failed++
        }

        if (fixed == 0 && failed == 0) return Outcome(true, listOf(MSG_REPAIR_OK))
        if (failed == 0) return Outcome(true, listOf(MSG_REPAIR_DONE.format(fixed)))
        return Outcome(false, listOf(MSG_REPAIR_DONE.format(fixed), context.getString(R.string.easy_err_download)))
    }

    // ------------------------------------------------------------ #重置配置

    /**
     * 把实例目录里的 `options.txt` 与 `config/` 恢复成预置包里的版本（存档、世界不碰）。
     * options.txt 先备份成 options.txt.bak，改错了还能找回来。
     */
    private fun resetConfig(
        context: Context,
        basePercent: Int,
        onProgress: (Int, String) -> Unit
    ): Outcome {
        val instance = EasyPaths.instanceDir
        if (!instance.isDirectory) return Outcome(false, listOf(context.getString(R.string.easy_err_download)))
        onProgress(basePercent, context.getString(R.string.easy_cmd_running))

        val options = File(instance, "options.txt")
        try {
            if (options.isFile) options.copyTo(File(instance, "options.txt.bak"), overwrite = true)
        } catch (t: Throwable) {
            Log.w(TAG, "备份 options.txt 失败", t)
        }

        val prefix = "versions/" + EasyContract.TARGET_VERSION + "/"
        var restored = 0
        try {
            context.assets.open(EasyContract.PRESET_ASSET).use { raw ->
                ZipInputStream(BufferedInputStream(raw, BUFFER_SIZE)).use { zip ->
                    while (true) {
                        val entry = zip.nextEntry ?: break
                        val name = entry.name
                        val target = if (!entry.isDirectory && name.startsWith(prefix)) {
                            val relative = name.substring(prefix.length)
                            if (relative == "options.txt" || relative.startsWith("config/")) relative else null
                        } else {
                            null
                        }
                        if (target != null) {
                            val destination = File(instance, target)
                            destination.parentFile?.mkdirs()
                            FileOutputStream(destination).use { output ->
                                zip.copyTo(output, BUFFER_SIZE)
                            }
                            restored++
                        }
                        zip.closeEntry()
                    }
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "从预置包恢复配置失败", t)
            return Outcome(false, listOf(context.getString(t.easyMessageRes())))
        }

        if (restored == 0) return Outcome(false, listOf(context.getString(R.string.easy_err_download)))
        return Outcome(true, listOf(MSG_RESET_DONE))
    }

    // -------------------------------------------------------------- 网络与工具

    private fun apiBases(): List<String> {
        val mirror = try {
            ConfigHolder.config().fileDownloadSource == DownloadSource.MIRROR.name
        } catch (t: Throwable) {
            false
        }
        return if (mirror) listOf(MIRROR_API_BASE, API_BASE) else listOf(API_BASE)
    }

    /** 拉一个 JSON 接口，失败时按下载源设置尝试镜像候选（镜像 404 也回落到官方再判） */
    private fun getJson(path: String): JsonElement {
        var last: Throwable? = null
        var notFound = false
        for (base in apiBases()) {
            try {
                return getJsonFrom(base + path)
            } catch (e: NotFoundException) {
                notFound = true
                last = e
            } catch (t: Throwable) {
                last = t
            }
        }
        if (notFound) throw NotFoundException()
        throw last ?: EasyException(R.string.easy_err_download)
    }

    private fun getJsonFrom(url: String): JsonElement {
        val connection = open(url)
        try {
            val code = connection.responseCode
            if (code == HttpURLConnection.HTTP_NOT_FOUND) throw NotFoundException()
            if (code !in 200..299) throw IOException("HTTP $code")
            val body = connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            return JsonParser.parseString(body)
        } finally {
            connection.disconnect()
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

    // ---------------------------------------------------------- 异常 → 中文文案

    private open class EasyException(val messageRes: Int) : Exception()

    private class NotFoundException : EasyException(R.string.easy_err_not_found)

    private class DiskException : EasyException(R.string.easy_err_disk)

    private class HashMismatchException : EasyException(R.string.easy_err_download)

    /** 异常 → strings_easy.xml 里的中文文案（堆栈只进 logcat，不露给用户） */
    private fun Throwable.easyMessageRes(): Int = when (this) {
        is EasyException -> messageRes
        is UnknownHostException,
        is ConnectException,
        is SocketTimeoutException,
        is SocketException -> R.string.easy_err_network

        is IOException -> {
            val message = message.orEmpty()
            if (message.contains("ENOSPC") || message.contains("No space left")) {
                R.string.easy_err_disk
            } else {
                R.string.easy_err_download
            }
        }

        else -> R.string.easy_err_download
    }

    // ------------------------------------------------------------------ 杂项

    private fun directoryFor(type: EasyItemType): File = when (type) {
        EasyItemType.MOD -> EasyPaths.modsDir
        EasyItemType.RESOURCE_PACK -> EasyPaths.resourcePacksDir
        EasyItemType.SHADER -> EasyPaths.shaderPacksDir
    }

    private fun typeName(type: EasyItemType): String = when (type) {
        EasyItemType.MOD -> "mod"
        EasyItemType.RESOURCE_PACK -> "resourcepack"
        EasyItemType.SHADER -> "shader"
    }

    private fun typeOf(name: String): EasyItemType = when (name) {
        "resourcepack", "resource_pack" -> EasyItemType.RESOURCE_PACK
        "shader", "shaderpack" -> EasyItemType.SHADER
        else -> EasyItemType.MOD
    }

    /** 文件名兜底：不允许路径分隔符，避免被指令里的名字穿出目录 */
    private fun safeFileName(name: String): String {
        val cleaned = name
            .replace('/', '_')
            .replace('\\', '_')
            .replace(':', '_')
            .filter { !it.isISOControl() }
        return cleaned.ifEmpty { "download.bin" }
    }

    private fun sha1(file: File): String {
        val digest = MessageDigest.getInstance("SHA-1")
        file.inputStream().use { input ->
            val buffer = ByteArray(BUFFER_SIZE)
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                digest.update(buffer, 0, read)
            }
        }
        val bytes = digest.digest()
        val builder = StringBuilder(bytes.size * 2)
        for (byte in bytes) {
            val value = byte.toInt() and 0xFF
            builder.append(HEX[value ushr 4]).append(HEX[value and 0x0F])
        }
        return builder.toString()
    }

    private fun JsonObject.str(name: String): String =
        get(name)?.let { if (it.isJsonPrimitive) it.asString else "" }.orEmpty()

    private fun JsonObject.obj(name: String): JsonObject? =
        get(name)?.takeIf { it.isJsonArray || it.isJsonObject }?.let { if (it.isJsonObject) it.asJsonObject else null }

    private fun JsonObject.arr(name: String): JsonArray? =
        get(name)?.let { if (it.isJsonArray) it.asJsonArray else null }

    private fun JsonArray.strings(): List<String> =
        mapNotNull { if (it.isJsonPrimitive) it.asString else null }
}
