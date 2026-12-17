package com.tungsten.fcl.easy

/**
 * 动作闭集。CONTRACT.md 5.2 只认这 9 个（v1.15 新增 `#服务器`），多一个都不加，未知动作一律拒绝。
 */
enum class EasyAction {
    /** `#装` */
    INSTALL,

    /** `#卸` */
    REMOVE,

    /** `#查` */
    LIST,

    /** `#源` */
    SOURCE,

    /** `#服务器`：设置/查看/开关群主服务器与自动直连 */
    SERVER,

    /** `#修` */
    REPAIR,

    /** `#重置配置` */
    RESET_CONFIG,

    /** `#帮助` */
    HELP,

    /** `#版本` */
    VERSION
}

/**
 * 条目类型闭集，决定落盘目录。
 */
enum class EasyItemType {
    /** 模组 → `mods/` */
    MOD,

    /** 资源包 → `resourcepacks/` */
    RESOURCE_PACK,

    /** 光影 → `shaderpacks/` */
    SHADER
}

/**
 * 一条指令条目：`[类型:]名字[@版本]`。
 *
 * @param type 指令里明确写了类型时非空；省略时执行引擎先看 Modrinth 的 project_type，
 *             拿不到再按「模组 → 资源包 → 光影」探测
 * @param version `@` 后面的版本约束；没写或者写「最新」时为 null
 */
data class EasyItem(
    val type: EasyItemType?,
    val name: String,
    val version: String?
)

/**
 * 一行解析结果。要么是能执行的 [Instruction.Command]，要么是带原因的 [Instruction.Invalid]。
 * 错误原因用枚举表达，具体中文由 UI 按 strings_easy.xml 渲染，解析器不产文案。
 */
sealed class Instruction {

    /** 原始文本里的行号，从 1 开始 */
    abstract val line: Int

    /** 归一化之前的原始行，用于回显给用户 */
    abstract val raw: String

    /** 解析成功、可以执行的一行 */
    data class Command(
        override val line: Int,
        override val raw: String,
        val action: EasyAction,
        val items: List<EasyItem>,
        val args: List<String>
    ) : Instruction()

    /** 解析失败的一行（不影响其它行） */
    data class Invalid(
        override val line: Int,
        override val raw: String,
        val reason: Reason,
        val detail: String = ""
    ) : Instruction() {

        enum class Reason {
            /** 命中红线：网址、路径、盘符 → 文案 easy_cmd_reject_url */
            URL_OR_PATH,

            /** 不认识的动作 → 文案 easy_cmd_reject_unknown */
            UNKNOWN_ACTION,

            /** 语法错误（# 后面没动作、一行两条、条目为空等） → 文案 easy_cmd_reject_unknown */
            MALFORMED
        }
    }
}

/**
 * 「伪命令行」解析器：把用户从 QQ 群整段复制来的文字，拆成一行一条的指令。
 *
 * 这里**只做纯文本处理**，不引用任何 Android API，所以可以直接跑 JVM 单元测试
 * （CONTRACT.md 第 8 节要求：解析器与索引必须有单测）。错误只以 [Instruction.Invalid.Reason]
 * 的形式返回，具体中文文案由指令页用 strings_easy.xml 里的文案渲染，解析器不产文案。
 *
 * 语法（CONTRACT.md 5.1 / 5.3）：
 * ```
 * #动作 [类型:]名字[@版本] ...
 * ```
 * 动作是闭集，见 [EasyAction]；类型是闭集，见 [EasyItemType]。
 */
object EasyCommandParser {

    /** 动作闭集。按词长降序排，保证「重置配置」不会被当成「重置」+「配置」。 */
    private val ACTION_WORDS: List<Pair<String, EasyAction>> = listOf(
        "重置配置" to EasyAction.RESET_CONFIG,
        "服务器" to EasyAction.SERVER,
        "帮助" to EasyAction.HELP,
        "版本" to EasyAction.VERSION,
        "装" to EasyAction.INSTALL,
        "卸" to EasyAction.REMOVE,
        "查" to EasyAction.LIST,
        "源" to EasyAction.SOURCE,
        "修" to EasyAction.REPAIR
    )

    /** 条目类型词（闭集，与 CONTRACT.md 5.3 一致） */
    private val TYPE_WORDS: Map<String, EasyItemType> = mapOf(
        "模组" to EasyItemType.MOD,
        "资源包" to EasyItemType.RESOURCE_PACK,
        "光影" to EasyItemType.SHADER
    )

    /** 不带 `=` 的裸参数词，出现时当成参数而不是条目 */
    private val BARE_ARGS: Set<String> = setOf("彻底", "已安装")

    /** 哪些动作用条目参数 */
    private val ACTION_USES_ITEMS: Set<EasyAction> = setOf(EasyAction.INSTALL, EasyAction.REMOVE)

    /** 哪些动作必须至少有一个条目 */
    private val ACTION_REQUIRES_ITEMS: Set<EasyAction> = setOf(EasyAction.INSTALL, EasyAction.REMOVE)

    /** 连续空白（`\t`、多余空格）折叠成一个半角空格 */
    private val WHITESPACE_RUN = Regex("\\s+")

    /**
     * 盘符样式：`C:`、`D:\\`、`E:/` 这种。
     * 前面必须是行首或非字母数字，后面必须是 `\`、`/`、空白或行尾，
     * 这样 `模组:sodium`、`光影:BSL` 不会被误伤。
     */
    private val DRIVE_PATTERN = Regex("(?i)(^|[^A-Za-z0-9])[A-Za-z]:(\\\\|/|\\s|$)")

    /** 行首的引用/列表装饰字符（QQ 引用、Markdown 列表） */
    private const val LEADING_DECOR = ">|•·-*"

    /** 解析结果：可执行的行 + 被忽略的行数（说明文字、空行） */
    data class Parsed(val instructions: List<Instruction>, val ignoredLines: Int)

    /** 只要指令列表的简化入口 */
    fun parse(text: String): List<Instruction> = parseAll(text).instructions

    /**
     * 解析整段粘贴文本，每一行最多产出一条指令。
     *
     * - 空行、`//` 注释行直接跳过；
     * - 没有 `#` 的行算「说明文字」，计入 [Parsed.ignoredLines]，不产生指令（也不会执行）；
     * - 其余行按「从第一个 `#` 开始」截取，再走 [parseLine]。
     */
    fun parseAll(text: String): Parsed {
        val out = ArrayList<Instruction>()
        var ignored = 0
        val lines = text.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        for (index in lines.indices) {
            val raw = lines[index]
            val normalized = normalizeLine(raw)
            if (normalized.isEmpty()) continue
            if (normalized.startsWith("//")) continue
            val decorated = stripLeadingDecor(normalized)
            if (decorated.indexOf('#') < 0) {
                ignored++
                continue
            }
            out.add(parseLine(index + 1, decorated, raw))
        }
        return Parsed(out, ignored)
    }

    // ---------------------------------------------------------------- 归一化

    /**
     * 清洗 QQ/输入法复制带来的污染字符：全角标点、全角空格、NBSP、零宽字符、弯引号等。
     * 顺序无所谓（逐字符映射），清洗完再折叠空白。
     */
    private fun normalizeLine(line: String): String {
        val sb = StringBuilder(line.length)
        for (ch in line) {
            when (ch) {
                // 零宽/不可见字符：直接丢掉（BOM、ZWSP、软连字符）
                '\uFEFF', '\u200B', '\u200C', '\u200D', '\u00AD' -> Unit
                // 各种空格统一成半角
                '\u3000', '\u00A0' -> sb.append(' ')
                // 全角符号归一化：先把「＃」「：」「／」转成半角，红线检测才能命中
                '＃' -> sb.append('#')
                '：' -> sb.append(':')
                '，' -> sb.append(',')
                '、' -> sb.append(' ')
                '；' -> sb.append(';')
                '＠' -> sb.append('@')
                '＝' -> sb.append('=')
                '／' -> sb.append('/')
                '＼' -> sb.append('\\')
                // 弯引号/书名号/角括号统一成 ASCII 引号，分词时只处理一种引号
                '“', '”', '「', '」', '『', '』', '《', '》' -> sb.append('"')
                '‘', '’' -> sb.append('\'')
                else -> sb.append(ch)
            }
        }
        return sb.toString().replace(WHITESPACE_RUN, " ").trim()
    }

    /** 去掉行首的引用/列表装饰（`>`、`|`、`•`、`·`、`-`、`*`） */
    private fun stripLeadingDecor(text: String): String {
        var start = 0
        while (start < text.length && LEADING_DECOR.indexOf(text[start]) >= 0) {
            start++
        }
        return text.substring(start).trimStart()
    }

    /** 整行红线检测：网址、路径、盘符 —— 命中后整行拒绝，不做任何抢救 */
    private fun containsForbidden(line: String): Boolean {
        val lower = line.lowercase()
        if (lower.contains("http://") || lower.contains("https://")) return true
        if (lower.contains("www.")) return true
        if (line.indexOf('/') >= 0 || line.indexOf('\\') >= 0) return true
        return DRIVE_PATTERN.containsMatchIn(line)
    }

    // ---------------------------------------------------------------- 逐行

    private fun parseLine(lineNo: Int, normalizedLine: String, raw: String): Instruction {
        // 红线：整行先查，命中即拒绝（连 # 前面夹带的网址也算）
        if (containsForbidden(normalizedLine)) {
            return Instruction.Invalid(lineNo, raw, Instruction.Invalid.Reason.URL_OR_PATH)
        }

        var rest = normalizedLine.substring(normalizedLine.indexOf('#') + 1).trim()
        // 一行两条指令：不猜，直接拒绝（避免“粘成一行”被静默截断）
        if (rest.indexOf('#') >= 0) {
            return Instruction.Invalid(lineNo, raw, Instruction.Invalid.Reason.MALFORMED, "#")
        }
        // 可选协议版本标记：#v1 装 钠
        if (rest.length > 2 && rest[0] == 'v' && rest[1].isDigit() && rest[2].isWhitespace()) {
            val version = rest.substring(1, 2)
            if (version == "1") {
                rest = rest.substring(3).trim()
            } else {
                return Instruction.Invalid(lineNo, raw, Instruction.Invalid.Reason.UNKNOWN_ACTION, "v$version")
            }
        }
        if (rest.isEmpty()) {
            return Instruction.Invalid(lineNo, raw, Instruction.Invalid.Reason.MALFORMED, normalizedLine)
        }

        // 最长前缀匹配动作词，允许 "#装钠" 这种忘记空格的写法
        val actionWord = ACTION_WORDS.firstOrNull { rest.startsWith(it.first) }
            ?: return Instruction.Invalid(
                lineNo, raw, Instruction.Invalid.Reason.UNKNOWN_ACTION, rest.take(12)
            )
        val action = actionWord.second
        // 动作后面可能紧跟表情或装饰符号（`#装🧩 钠`），先剥掉再分词。
        // `[` 必须保留：#服务器 支持 [IPv6]:port，不能被当成装饰符号吃掉。
        val tail = rest.substring(actionWord.first.length).trim()
            .dropWhile { !it.isLetterOrDigit() && it != '"' && it != ':' && it != '@' && it != '[' }
        val tokens = tokenize(tail)

        val items = ArrayList<EasyItem>()
        val args = ArrayList<String>()
        for (token in tokens) {
            if (token.indexOf('=') > 0 || token in BARE_ARGS) {
                // 参数（含未知参数）：一律保留，执行时忽略不认识的那些
                args.add(token)
                continue
            }
            if (!ACTION_USES_ITEMS.contains(action)) {
                args.add(token)
                continue
            }
            val item = parseItem(token)
                ?: return Instruction.Invalid(
                    lineNo, raw, Instruction.Invalid.Reason.MALFORMED, token
                )
            items.add(item)
        }

        if (ACTION_REQUIRES_ITEMS.contains(action) && items.isEmpty()) {
            return Instruction.Invalid(lineNo, raw, Instruction.Invalid.Reason.MALFORMED, normalizedLine)
        }

        return Instruction.Command(lineNo, raw, action, items, args)
    }

    /**
     * 拆成条目：`[类型:]名字[@版本]`。
     * 类型不认识（比如 `整合包:x`）算语法错误，不猜；名字为空也算错误。
     */
    private fun parseItem(token: String): EasyItem? {
        var name = token
        var type: EasyItemType? = null

        val colon = name.indexOf(':')
        if (colon > 0) {
            val typeWord = name.substring(0, colon)
            val parsed = TYPE_WORDS[typeWord]
            when {
                parsed != null -> {
                    type = parsed
                    name = name.substring(colon + 1)
                }
                // 「钠：」这种误打的全角冒号（归一化后是半角）：当分隔符丢掉，不当中文类型
                name.length == colon + 1 -> name = name.substring(0, colon)
                else -> return null
            }
        }

        var version: String? = null
        val at = name.lastIndexOf('@')
        if (at > 0) {
            version = name.substring(at + 1).trim().ifEmpty { null }
            name = name.substring(0, at)
            if (version == "最新") version = null
        }

        name = name.trim().trim('"')
        if (name.isEmpty()) return null
        return EasyItem(type, name, version)
    }

    /** 分词：空格分隔，双引号内保留空格（`"Sophisticated Backpacks"`） */
    private fun tokenize(text: String): List<String> {
        val out = ArrayList<String>()
        val current = StringBuilder()
        var quoted = false
        for (ch in text) {
            when {
                ch == '"' -> quoted = !quoted
                ch.isWhitespace() && !quoted -> {
                    if (current.isNotEmpty()) {
                        out.add(current.toString())
                        current.setLength(0)
                    }
                }

                else -> current.append(ch)
            }
        }
        if (current.isNotEmpty()) out.add(current.toString())
        return out
    }
}
