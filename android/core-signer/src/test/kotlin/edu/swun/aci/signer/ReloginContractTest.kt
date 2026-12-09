package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 自动重登的结果分类（评审 P1-3 / P1-4：处置口径必须统一）。
 *
 * 判据：**同一类失败不许有两个结论**。CAS 表单缺失、填进去被回填、提交后被拒 ——
 * 三者的处置完全一样（本轮不再提交 + 高优告警 + 保留凭据），
 * 所以它们必须映射到同一个 [SessionLossReason.CRED_REJECTED]。
 *
 * 2026-11-30 / `#91` 之后 Android 不再据此清凭据或停用自动重登；
 * [ReloginOutcome.isCircuitBreaker] 只表示「这次不值得重试」，`cloud/` 侧语义不变。
 */
class ReloginContractTest {

    @Test
    @DisplayName("被拒与页面契约破裂都属于熔断")
    fun bothRejectionKindsAreCircuitBreakers() {
        assertTrue(ReloginOutcome.CRED_REJECTED.isCircuitBreaker)
        assertTrue(ReloginOutcome.PAGE_CONTRACT_BROKEN.isCircuitBreaker)
        assertEquals(CasLoginContract.STOPPED_REASON_CRED_REJECTED, ReloginOutcome.CRED_REJECTED.wire)
        assertEquals(
            CasLoginContract.STOPPED_REASON_PAGE_CONTRACT_BROKEN,
            ReloginOutcome.PAGE_CONTRACT_BROKEN.wire,
        )
        // 契约层的判据与枚举必须一致：两处口径分叉时下面这条会红。
        for (outcome in ReloginOutcome.entries) {
            assertEquals(
                outcome.isCircuitBreaker,
                CasLoginContract.isCircuitBreaker(outcome.wire),
                outcome.name,
            )
        }
    }

    @Test
    @DisplayName("清不干净 / 凭据损坏 / 没凭据都不是熔断，但都必须告警")
    fun nonBreakerOutcomesStillAlert() {
        for (outcome in listOf(
            ReloginOutcome.COOKIE_RESIDUAL,
            ReloginOutcome.CREDENTIAL_CORRUPT,
            ReloginOutcome.NO_CREDENTIAL,
            ReloginOutcome.NOT_READY,
        )) {
            assertFalse(outcome.isCircuitBreaker, outcome.name)
            assertTrue(outcome.needsAlert, outcome.name)
        }
        assertFalse(ReloginOutcome.OK.needsAlert)
    }

    @Test
    @DisplayName("红证明：isCircuitBreaker 不是恒真也不是恒假")
    fun breakerPredicateIsNotConstant() {
        assertTrue(CasLoginContract.isCircuitBreaker("cred_rejected"))
        assertTrue(CasLoginContract.isCircuitBreaker("page_contract_broken"))
        assertFalse(CasLoginContract.isCircuitBreaker("ok"))
        assertFalse(CasLoginContract.isCircuitBreaker(null))
        assertFalse(CasLoginContract.isCircuitBreaker(""))
    }

    @Test
    @DisplayName("自动重登开关有落点：Slice 0 恒开，且熔断后说得出「已停用」")
    fun autoReloginPolicyHasALandingSpot() {
        assertTrue(AutoReloginPolicy.ENABLED)
        val notice = AutoReloginPolicy.stoppedNotice()
        assertTrue(notice.contains("停用"), notice)
        assertTrue(notice.contains("人工"), notice)
    }

    @Test
    @DisplayName("每种失败都映射到唯一一个可处置的 SessionLossReason（#91）")
    fun outcomesMapToOneSessionLossReason() {
        assertEquals(SessionLossReason.CRED_REJECTED, ReloginOutcome.CRED_REJECTED.toSessionLossReason())
        assertEquals(
            SessionLossReason.CRED_REJECTED,
            ReloginOutcome.PAGE_CONTRACT_BROKEN.toSessionLossReason(),
            "页面契约破裂与被拒同处置，原因分类也必须同一条",
        )
        assertEquals(SessionLossReason.COOKIE_RESIDUAL, ReloginOutcome.COOKIE_RESIDUAL.toSessionLossReason())
        assertEquals(SessionLossReason.NO_CREDENTIAL, ReloginOutcome.NO_CREDENTIAL.toSessionLossReason())
        assertEquals(
            SessionLossReason.CREDENTIAL_CORRUPT,
            ReloginOutcome.CREDENTIAL_CORRUPT.toSessionLossReason(),
        )
        assertEquals(SessionLossReason.TRANSIENT, ReloginOutcome.NOT_READY.toSessionLossReason())
        // 红证明：映射不是「恒返回同一个值」。7 种结局收敛到 5 种处置原因
        // （AUTO_RELOGIN_OFF 不是登录结果，它由「开关没开」直接给出）。
        assertEquals(
            5,
            ReloginOutcome.entries.map { it.toSessionLossReason() }.toSet().size,
            "结局必须映射到多个不同的处置原因，实际：" +
                ReloginOutcome.entries.map { it.name + "->" + it.toSessionLossReason().name },
        )
    }

    @Test
    @DisplayName("红证明：SessionLossReason 六个取值互不重复且 wire 稳定")
    fun sessionLossReasonsAreDistinct() {
        val wires = SessionLossReason.entries.map { it.wire }
        assertEquals(wires.size, wires.toSet().size, "wire 重复会让跨进程判定失准：" + wires)
        assertEquals("cred_rejected", SessionLossReason.CRED_REJECTED.wire)
        assertEquals("credential_corrupt", SessionLossReason.CREDENTIAL_CORRUPT.wire)
    }

    @Test
    @DisplayName("fromWire 把 wire 读回枚举，未知 wire 显式返回 null（#91 / H4）")
    fun fromWireRoundTripsAndRejectsUnknown() {
        // 每一个 wire 都必须能读回来：落盘字段读不回来时界面会给错处置。
        for (reason in SessionLossReason.entries) {
            assertEquals(reason, SessionLossReason.fromWire(reason.wire))
        }
        // 红证明：未知 wire **不能**兜底成某个「看起来正常」的原因。
        assertNull(SessionLossReason.fromWire("no_such_reason"), "未知 wire 必须返回 null，由调用方显式处置")
        assertNull(SessionLossReason.fromWire(null), "空/缺省同样不能猜")
        // 大小写不匹配也不算命中：wire 是契约，不做模糊匹配。
        assertNull(SessionLossReason.fromWire("CRED_REJECTED"), "wire 不做大小写归一")
    }
}
