package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** 弱网状态机与 [LeakScanner] 的守门单元校验。 */
class GuardrailSelfProofTest {

    // ------------------------------------------------------------ 弱网计时

    @Test
    @DisplayName("弱网：满 3 分钟才告警，只告警一次，恢复后清零")
    fun weakNetworkThreshold() {
        val watchdog = WeakNetworkWatchdog()
        val base = 1_000_000L

        assertFalse(watchdog.recordFailure(base), "刚断连不该告警")
        assertFalse(watchdog.recordFailure(base + 179_999L), "差 1 毫秒不该告警")
        assertTrue(watchdog.recordFailure(base + 180_000L), "满 3 分钟必须告警")
        assertFalse(watchdog.recordFailure(base + 240_000L), "同一次断连不得重复告警")
        assertEquals(240_000L, watchdog.failingFor(base + 240_000L))
        assertTrue(watchdog.alarming)

        watchdog.recordSuccess()
        assertFalse(watchdog.alarming, "恢复后必须清零")
        assertEquals(0L, watchdog.failingFor(base + 240_000L))

        assertFalse(watchdog.recordFailure(base + 300_000L), "新一次故障重新计时")
        assertTrue(watchdog.recordFailure(base + 480_000L), "恢复后再次满 3 分钟要再告警")
    }

    @Test
    @DisplayName("红证明：阈值不是恒真也不是恒假")
    fun weakNetworkThresholdIsNotConstant() {
        assertFalse(WeakNetworkWatchdog().recordFailure(0L))
        assertTrue(WeakNetworkWatchdog().let { it.recordFailure(0L); it.recordFailure(180_000L) })
        // 阈值常量本身也要钉住：改成 3 秒会让这条用例红。
        assertEquals(180_000L, WeakNetworkWatchdog.WEAK_NETWORK_THRESHOLD_MILLIS)
    }

    // ------------------------------------------------------------ 单轮提交限流

    @Test
    @DisplayName("RecoveryBudget(1)：第 1 次放行、第 2 次拒绝，remaining 可见")
    fun recoveryBudgetIsOne() {
        val budget = RecoveryBudget(maxSubmissions = 1)
        assertEquals(1, budget.remaining)
        assertTrue(budget.tryConsume(), "第 1 次提交必须放行")
        assertFalse(budget.tryConsume(), "第 2 次提交必须被拒绝")
        assertEquals(0, budget.remaining)
    }

    @Test
    @DisplayName("红证明：RecoveryBudget 不是恒真也不是恒假，且上限真的被读")
    fun recoveryBudgetIsNotConstant() {
        // 上限真被读取：maxSubmissions=2 时第 2 次必须放行（否则「恒只放 1 次」也能骗过上面那条）。
        val two = RecoveryBudget(maxSubmissions = 2)
        assertTrue(two.tryConsume())
        assertTrue(two.tryConsume())
        assertFalse(two.tryConsume())
        // 恒真会红：一条永不拒绝的预算在第三次仍然返回 true。
        val one = RecoveryBudget(maxSubmissions = 1)
        assertTrue(one.tryConsume())
        assertFalse(one.tryConsume())
        // 上游硬约束：自动重登的单轮上限就是 1（ADR-0004）。
        assertEquals(1, CasLoginContract.MAX_FORM_SUBMITS)
    }

    // ------------------------------------------------------------ 身份泄漏扫描

    @Test
    @DisplayName("身份泄漏扫描：学号 / 姓名 / 密码 / 原始字段都算泄漏")
    fun leakScannerCatchesIdentity() {
        val texts = listOf(
            "签到成功 高等数学",
            "学员 209900000001 已签到",
            "姓名=测试姓名",
            "password=test-only-password",
            """{"xh":"209900000001","xm":"测试姓名"}""",
        )
        val problems = LeakScanner.scan(
            texts,
            forbiddenValues = listOf("209900000001", "测试姓名", "test-only-password"),
        )
        // 5 处命中：第 5 条同时含学号与姓名，所以它贡献两条。
        assertEquals(5, problems.size, "五处命中都要被抓到：" + problems)
        assertTrue(problems.all { it.isNotBlank() })
    }

    @Test
    @DisplayName("身份泄漏扫描不误伤：干净文案必须放行")
    fun leakScannerAllowsCleanText() {
        val texts = listOf(
            "签到成功 高等数学 · GENERAL · 教室 BW_BX · 考勤状态待同步",
            "今天 3 节课，共 2 个可签时段",
            "本节未发起签到，已停止值守。",
        )
        assertEquals(
            emptyList<String>(),
            LeakScanner.scan(texts, listOf("209900000001", "测试姓名", "test-only-password")),
        )
    }

    @Test
    @DisplayName("红证明：脱敏后的文案通过扫描，未脱敏的同一句必须红")
    fun redactionMakesTheDifference() {
        val raw = """{"code":200,"data":{"xh":"209900000001","xm":"测试姓名"}}"""
        val scrubbed = RedactedSummary.scrub(raw)
        val forbidden = listOf("209900000001", "测试姓名")
        assertTrue(LeakScanner.scan(listOf(raw), forbidden).isNotEmpty(), "未脱敏的原文必须被抓到")
        assertEquals(emptyList<String>(), LeakScanner.scan(listOf(scrubbed), forbidden), scrubbed)
    }

    @Test
    @DisplayName("通知假实现自身不脱敏：脱敏必须由产生文案的地方保证")
    fun notifierDoesNotScrubByItself() {
        // 这一条是刻意的：如果 RecordingNotifier 悄悄做了脱敏，端到端那条
        // 「身份不泄漏」就会变成在测假实现，而不是在测产品代码。
        val notifier = RecordingNotifier()
        notifier.postHighPriorityAlert(AlertKind.SIGN_SUCCESS, "标题", "学员 209900000001 已签到")
        assertTrue(notifier.allText().any { it.contains("209900000001") })
    }
}
