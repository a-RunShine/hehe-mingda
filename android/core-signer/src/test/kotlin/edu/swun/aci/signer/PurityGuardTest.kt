package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.File

/** `:core-signer` 纯模块源码守门（禁 Android Framework、Thread.sleep/delay 及未注入 Clock 的墙钟），含自证红断言。 */
class PurityGuardTest {

    @Test
    @DisplayName(":core-signer 主源码不碰 Android Framework")
    fun noAndroidImports() {
        val problems = scanMainSources { source, name -> purityViolations(source, name) }
        assertTrue(problems.isEmpty(), "主源码违反纯模块纪律：\n" + problems.joinToString("\n"))
    }

    @Test
    @DisplayName("扫描集合不是空的（防止守门在读一棵空树）")
    fun scanIsNotEmpty() {
        val files = mainSources()
        assertTrue(files.size >= 15, "只扫到 " + files.size + " 个主源码文件")
        val names = files.map { it.name }.toSet()
        for (required in listOf("AttendanceOrchestrator.kt", "Seams.kt", "WeekResolver.kt", "SignCode.kt")) {
            assertTrue(required in names, required + " 不在扫描集合里")
        }
    }

    @Test
    @DisplayName("Clock.system() 是唯一允许读系统时间的地方")
    fun onlyClockAdapterReadsWallClock() {
        val offenders = mainSources().flatMap { file ->
            rawClockViolations(file.readText(), file.name)
        }
        assertTrue(offenders.isEmpty(), "裸墙钟只能出现在 Clock.system() 里：\n" + offenders.joinToString("\n"))
    }

    @Test
    @DisplayName("深模块纪律：编排细节（端点表 / JSON 转换 / 弱网计时）保持 internal")
    fun orchestrationDetailsAreInternal() {
        val problems = ArrayList<String>()
        val files = mainSources().associateBy { it.name }
        for (declaration in listOf(
            "object JsonPlain {",
            "object SignerEndpoints {",
            "class WeakNetworkWatchdog(",
            "object ScheduleJson {",
            "class SessionRecoveryCoordinator(",
            "class ActivitySignExecutor(",
        )) {
            val file = files.values.firstOrNull { it.readText().contains(declaration) }
            if (file == null) {
                problems.add("找不到声明：" + declaration)
                continue
            }
            val line = file.readLines().first { it.contains(declaration) }
            if (!isInternalDeclaration(line)) {
                problems.add(file.name + ": 「" + declaration + "」不是 internal（对 :app 暴露了实现细节）")
            }
        }
        assertTrue(problems.isEmpty(), problems.joinToString("\n"))
    }

    @Test
    @DisplayName("红证明：public class 的坏样本会被 internal 判定抓到")
    fun catchesPublicOrchestrationDetail() {
        assertTrue(
            isInternalDeclaration("internal object SignerEndpoints {"),
            "internal 声明必须放行",
        )
        assertTrue(
            !isInternalDeclaration("object SignerEndpoints {"),
            "public object 必须被判红",
        )
        assertTrue(
            !isInternalDeclaration("class ActivitySignExecutor("),
            "public class 必须被判红",
        )
        assertTrue(
            !isInternalDeclaration("private object JsonPlain {"),
            "private 不是 internal —— 测试与同包的协作者都看不到它",
        )
    }

    // ------------------------------------------------------------------ 自证会红

    @Test
    @DisplayName("红证明：import android.* 会被抓到")
    fun catchesAndroidImport() {
        val problems = purityViolations(
            "package edu.swun.aci.signer\n\nimport android.webkit.WebView\n\nobject Bad\n",
            "Bad.kt",
        )
        assertTrue(problems.any { it.contains("android") }, problems.toString())
    }

    @Test
    @DisplayName("红证明：Thread.sleep 与协程 delay 都会被抓到")
    fun catchesRealWaits() {
        val sleep = purityViolations(
            "package edu.swun.aci.signer\n\nfun f() { Thread.sleep(8000) }\n",
            "Bad.kt",
        )
        assertTrue(sleep.any { it.contains("Thread.sleep") }, sleep.toString())

        val delayed = purityViolations(
            "package edu.swun.aci.signer\n\nsuspend fun f() { kotlinx.coroutines.delay(1) }\n",
            "Bad.kt",
        )
        assertTrue(delayed.any { it.contains("delay") }, delayed.toString())
    }

    @Test
    @DisplayName("红证明：行尾注释里的 delay( 不算违规（Spec F24）")
    fun ignoresDelayInTrailingComment() {
        val annotated = purityViolations(
            "package edu.swun.aci.signer\n\n" +
                "fun f() { retrieve() } // 这里不能写 delay(8000)，等待是调用方的职责\n",
            "Annotated.kt",
        )
        assertTrue(annotated.isEmpty(), "行尾注释里的说明文字被误判：" + annotated)

        val blockCommented = purityViolations(
            "package edu.swun.aci.signer\n\n" +
                "/* 说明：delay( ) 是被禁止的 */\nfun f() = 1\n",
            "Block.kt",
        )
        assertTrue(blockCommented.isEmpty(), "块注释里的说明文字被误判：" + blockCommented)

        val real = purityViolations(
            "package edu.swun.aci.signer\n\n" +
                "suspend fun f() { retrieve() /* ok */ ; kotlinx.coroutines.delay(1) }\n",
            "Real.kt",
        )
        assertTrue(real.any { it.contains("delay") }, "代码里的真实 delay 必须报红：" + real)
    }

    @Test
    @DisplayName("红证明：裸 System.currentTimeMillis 会被抓到，Clock.system() 里放行")
    fun catchesBareWallClock() {
        val bad = rawClockViolations(
            "fun f() = System.currentTimeMillis()\n",
            "Bad.kt",
        )
        assertTrue(bad.isNotEmpty(), "裸 System.currentTimeMillis() 居然没被抓到")

        val good = rawClockViolations(
            "fun system(): Clock = object : Clock {\n" +
                "    override fun nowEpochMillis(): Long = System.currentTimeMillis()\n" +
                "}\n",
            "Clock.kt",
        )
        assertEquals(emptyList<String>(), good, "生产适配器里的系统时钟必须放行")
    }

    @Test
    @DisplayName("红证明：Clock.system() 之前、之后、以及同一函数外的裸墙钟都必须报红")
    fun wallClockExemptionIsBraceScoped() {
        val sample = """
            |interface Clock {
            |    companion object {
            |        fun system(): Clock = object : Clock {
            |            override fun nowEpochMillis(): Long = System.currentTimeMillis()
            |            override fun currentLocalDateTime(): java.time.LocalDateTime =
            |                java.time.LocalDateTime.now()
            |        }
            |    }
            |}
            |fun leakAfterAdapter() = System.currentTimeMillis()
        """.trimMargin()
        val problems = rawClockViolations(sample, "Clock.kt")
        assertEquals(1, problems.size, "只有 Clock.system() 之外那一行该报红：" + problems)
        assertTrue(problems[0].contains("leakAfterAdapter"), problems[0])

        // 同一文件里、适配器**之前**的裸墙钟也必须抓到。
        val before = """
            |fun early() = java.time.LocalDateTime.now()
            |interface Clock {
            |    companion object {
            |        fun system(): Clock = object : Clock {
            |            override fun nowEpochMillis(): Long = System.currentTimeMillis()
            |        }
            |    }
            |}
        """.trimMargin()
        assertEquals(1, rawClockViolations(before, "Clock.kt").size, "适配器之前的裸墙钟漏了")

        // 真实 Seams.kt 追加裸墙钟必须报红，且 Seams.kt 自身合法（仅 Clock.system() 内允许）。
        val seams = mainSources().first { it.name == "Seams.kt" }.readText()
        val injected = seams + "\nfun leak() = System.currentTimeMillis()\n"
        assertTrue(
            rawClockViolations(injected, "Seams.kt").isNotEmpty(),
            "在 Seams.kt 末尾注入裸墙钟没有报红 —— 豁免范围又漏到文件尾了",
        )
        assertEquals(emptyList<String>(), rawClockViolations(seams, "Seams.kt"), "Seams.kt 自身被误判")
    }

    @Test
    @DisplayName("红证明：CRLF 检出下豁免区间不偏移，且 CRLF 里的真违规照样报红")
    fun crlfSourcesKeepExemptionAligned() {
        // Windows 检出（core.autocrlf=true）拿到的是 CRLF。旧实现按 lineEnd + 1 累加 offset，
        // 没算进 '\r'，豁免区间逐行往前漂，最后把 Clock.system() 自己判成违规。
        val lf = mainSources().first { it.name == "Seams.kt" }.readText().replace("\r\n", "\n")
        val crlf = lf.replace("\n", "\r\n")

        assertEquals(
            emptyList<String>(),
            rawClockViolations(crlf, "Seams.kt"),
            "CRLF 版 Seams.kt 被误判 —— 行尾没规范化，豁免区间又漂了",
        )

        // 反向证明：CRLF 不是免死金牌，注入裸墙钟仍必须报红。
        val injected = crlf + "fun leak() = System.currentTimeMillis()\r\n"
        val problems = rawClockViolations(injected, "Seams.kt")
        assertTrue(problems.isNotEmpty(), "CRLF 里注入裸墙钟没报红 —— 守门被行尾绕过")
        assertTrue(problems[0].startsWith("Seams.kt:"), problems[0])
    }

    // ------------------------------------------------------------------ 实现

    /** 主源码目录（测试目录不参与：测试里读文件是正常的）。 */
    private fun mainSources(): List<File> {
        var current: File? = File(System.getProperty("user.dir")).absoluteFile
        while (current != null) {
            val candidate = File(current, "src/main/kotlin/edu/swun/aci/signer")
            if (candidate.isDirectory) {
                return candidate.listFiles().orEmpty().filter { it.name.endsWith(".kt") }
            }
            current = current.parentFile
        }
        throw IllegalStateException("找不到 :core-signer 主源码目录（工作目录=" + System.getProperty("user.dir") + "）")
    }

    private fun scanMainSources(rule: (String, String) -> List<String>): List<String> =
        mainSources().flatMap { file -> rule(file.readText(), file.name) }

    companion object {

        /** 允许读系统时间的唯一位置标记。 */
        private const val CLOCK_ADAPTER_MARKER = "fun system(): Clock"

        fun isInternalDeclaration(line: String): Boolean =
            line.trimStart().startsWith("internal ")

        /** 校验源码中是否存在违禁 import、真实等待（跳过行首及行尾注释）。 */
        fun purityViolations(source: String, filename: String): List<String> {
            val problems = ArrayList<String>()
            for ((index, line) in source.lines().withIndex()) {
                val trimmed = line.trim()
                if (trimmed.startsWith("import android.")) {
                    problems.add(filename + ":" + (index + 1) + " 引入了 Android Framework：" + trimmed)
                }
                if (trimmed.startsWith("*") || trimmed.startsWith("//") || trimmed.startsWith("/*")) continue
                val code = stripTrailingComment(trimTrailingBlockComments(line))
                if (code.contains("Thread.sleep")) {
                    problems.add(filename + ":" + (index + 1) + " 出现 Thread.sleep：等待必须由调用方负责")
                }
                if (code.contains("delay(")) {
                    problems.add(filename + ":" + (index + 1) + " 出现协程 delay：等待必须由调用方负责")
                }
            }
            return problems
        }

        /** 去掉行尾 `// ...`（跳过字符串里的 `//`，例如 URL 与 Swift 风格的说明）。 */
        private fun stripTrailingComment(line: String): String {
            var inString = false
            var index = 0
            while (index < line.length - 1) {
                val ch = line[index]
                when {
                    ch == '\\' && inString -> index += 1
                    ch == '"' -> inString = !inString
                    !inString && ch == '/' && line[index + 1] == '/' -> return line.substring(0, index)
                }
                index += 1
            }
            return line
        }

        /** 去掉同一行内的 `/* ... */` 片段（用于 `retrieve() /* ok */; delay(1)`）。 */
        private fun trimTrailingBlockComments(line: String): String {
            var result = line
            while (true) {
                val start = result.indexOf("/*")
                if (start < 0) return result
                val end = result.indexOf("*/", start + 2)
                if (end < 0) return result
                result = result.substring(0, start) + result.substring(end + 2)
            }
        }

        /** 检查 `Clock.system()` 花括号范围之外的裸墙钟调用。 */
        fun rawClockViolations(source: String, filename: String): List<String> {
            // 行尾必须先规范化：Windows 检出（core.autocrlf=true）拿到的是 CRLF，
            // 而下面按行累加 offset 时没有算进 '\r'，会让豁免区间整体偏移一行，
            // 于是 Clock.system() 自己的实现被误判成违规（3.1.0 修）。
            val normalized = source.replace("\r\n", "\n")
            val exempt = clockAdapterBodyRange(normalized)
            val problems = ArrayList<String>()
            var offset = 0
            for ((index, line) in normalized.lines().withIndex()) {
                val lineStart = offset
                val lineEnd = offset + line.length
                offset = lineEnd + 1
                if (exempt != null && lineStart >= exempt.first && lineEnd <= exempt.second) continue
                if (line.contains("System.currentTimeMillis()") || line.contains("LocalDateTime.now()")) {
                    problems.add(filename + ":" + (index + 1) + " 裸墙钟调用（应注入 Clock）：" + line.trim())
                }
            }
            return problems
        }

        /** 返回 `fun system(): Clock { ... }` 的字符区间；找不到或括号不配对时返回 null（零豁免）。 */
        private fun clockAdapterBodyRange(source: String): Pair<Int, Int>? {
            val anchor = source.indexOf(CLOCK_ADAPTER_MARKER)
            if (anchor < 0) return null
            val open = source.indexOf('{', anchor)
            if (open < 0) return null
            var depth = 0
            var index = open
            while (index < source.length) {
                when (source[index]) {
                    '{' -> depth += 1
                    '}' -> {
                        depth -= 1
                        if (depth == 0) return open to index + 1
                    }
                }
                index += 1
            }
            return null
        }
    }
}
