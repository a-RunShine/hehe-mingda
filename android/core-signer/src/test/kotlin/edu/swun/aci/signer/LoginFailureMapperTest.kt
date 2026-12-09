package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** 同步失败到界面文案的映射契约：只有 CRED_REJECTED 才配说「账号或密码错误」。 */
class LoginFailureMapperTest {

    private fun failed(state: HealthState, reason: SessionLossReason? = null) =
        MorningSyncOutcome.Failed(state = state, detail = "合成失败", sessionLossReason = reason)

    @Test
    @DisplayName("CAS 明确拒绝：才显示「账号或密码错误」并要求重填")
    fun credRejectedIsTheOnlyPasswordError() {
        val f = LoginFailureMapper.of(failed(HealthState.SESSION_EXPIRED, SessionLossReason.CRED_REJECTED))
        assertEquals("账号或密码错误", f.message)
        assertTrue(f.needsReentry)
    }

    @Test
    @DisplayName("瑞数拦截绝不翻译成密码错误，且不要求重填")
    fun rushiBlockedIsNotPasswordError() {
        val f = LoginFailureMapper.of(failed(HealthState.RUSHI_BLOCKED))
        assertFalse(f.message.contains("密码错误"), "人机校验不是密码问题")
        assertFalse(f.needsReentry, "重填密码解决不了人机校验")
        assertTrue(f.message.contains("人机校验"))
    }

    @Test
    @DisplayName("接口故障不要求重填，并明确与密码无关")
    fun apiErrorDoesNotBlamePassword() {
        val f = LoginFailureMapper.of(failed(HealthState.API_ERROR))
        assertTrue(f.message.contains("与你的密码无关"))
        assertFalse(f.needsReentry)
    }

    @Test
    @DisplayName("会话过期的其余原因：要回登录页，但文案各不相同")
    fun sessionExpiredReasonsHaveDistinctMessages() {
        val messages = listOf(
            SessionLossReason.NO_CREDENTIAL,
            SessionLossReason.CREDENTIAL_CORRUPT,
            SessionLossReason.COOKIE_RESIDUAL,
            SessionLossReason.AUTO_RELOGIN_OFF,
            SessionLossReason.TRANSIENT,
        ).map { LoginFailureMapper.of(failed(HealthState.SESSION_EXPIRED, it)) }

        messages.forEach { assertTrue(it.needsReentry) }
        assertEquals(messages.size, messages.map { it.message }.toSet().size, "每种原因文案必须互不相同")
        messages.forEach { assertFalse(it.message == "账号或密码错误", "只有 CAS 拒绝才配这句") }
    }

    @Test
    @DisplayName("原因缺失时兜底为「登录已失效」，不猜成密码错误")
    fun missingReasonIsExplicit() {
        val f = LoginFailureMapper.of(failed(HealthState.SESSION_EXPIRED, null))
        assertTrue(f.needsReentry)
        assertFalse(f.message.contains("账号或密码错误"))
    }

    @Test
    @DisplayName("OK 却返回 Failed 是内部不一致，必须说出来")
    fun okStateFailureIsInternalInconsistency() {
        val f = LoginFailureMapper.of(failed(HealthState.OK))
        assertTrue(f.message.contains("内部状态不一致"))
    }

    // ------------------------------------------------------------------
    // #126：三态失败必须可区分（首页与登录页要据此渲染不同反馈）
    // ------------------------------------------------------------------

    @Test
    @DisplayName("密码错误是 WRONG_CREDENTIALS：标题直说密码，提示核对后重填")
    fun wrongCredentialKindAndTitle() {
        val f = LoginFailureMapper.of(failed(HealthState.SESSION_EXPIRED, SessionLossReason.CRED_REJECTED))
        assertEquals(LoginFailureKind.WRONG_CREDENTIALS, f.kind)
        assertEquals("账号或密码错误", f.title)
        assertTrue(f.message.contains("账号或密码错误"))
        assertTrue(f.needsReentry)
        assertTrue(f.hint.isNotBlank(), "密码错误要给下一步提示")
    }

    @Test
    @DisplayName("瑞数拦截是 RUSHI_BLOCKED：标题不提密码，提示走官方登录页")
    fun rushiKindAndTitle() {
        val f = LoginFailureMapper.of(failed(HealthState.RUSHI_BLOCKED))
        assertEquals(LoginFailureKind.RUSHI_BLOCKED, f.kind)
        assertEquals("需要人机校验", f.title)
        assertFalse(f.title.contains("密码"))
        assertTrue(f.hint.contains("不是密码错误"), "提示要主动排除密码问题：" + f.hint)
        assertFalse(f.hint.contains("重新输入密码"), "瑞数拦截不该让用户改密码")
        assertTrue(f.hint.contains("官方登录页"), f.hint)
        assertFalse(f.needsReentry)
    }

    @Test
    @DisplayName("接口故障是 API_ERROR：标题说明是接口，提示明确与密码无关")
    fun apiErrorKindAndTitle() {
        val f = LoginFailureMapper.of(failed(HealthState.API_ERROR))
        assertEquals(LoginFailureKind.API_ERROR, f.kind)
        assertEquals("教务接口异常", f.title)
        assertTrue(f.hint.contains("与密码无关") || f.hint.contains("不用改密码"), f.hint)
        assertFalse(f.needsReentry)
    }

    @Test
    @DisplayName("三种失败的 kind 两两不同：界面不能把三种原因压成同一种红字")
    fun threeKindsAreDistinct() {
        val kinds = listOf(
            LoginFailureMapper.of(failed(HealthState.SESSION_EXPIRED, SessionLossReason.CRED_REJECTED)).kind,
            LoginFailureMapper.of(failed(HealthState.RUSHI_BLOCKED)).kind,
            LoginFailureMapper.of(failed(HealthState.API_ERROR)).kind,
        )
        assertEquals(3, kinds.toSet().size, "三态 kind 必须互不相同：$kinds")
    }

    @Test
    @DisplayName("旧票据没清干净：说业务会话，不把两层门禁混成一句")
    fun cookieResidualNamesTheBusinessSession() {
        val f = LoginFailureMapper.of(failed(HealthState.SESSION_EXPIRED, SessionLossReason.COOKIE_RESIDUAL))
        assertEquals(LoginFailureKind.COOKIE_RESIDUAL, f.kind)
        assertEquals("业务会话没有清理干净，请重新登录一次", f.message)
    }

    @Test
    @DisplayName("每种会话原因都有自己的 kind，不共用 WRONG_CREDENTIALS")
    fun sessionReasonsHaveOwnKinds() {
        val reasons = listOf(
            SessionLossReason.NO_CREDENTIAL,
            SessionLossReason.CREDENTIAL_CORRUPT,
            SessionLossReason.COOKIE_RESIDUAL,
            SessionLossReason.AUTO_RELOGIN_OFF,
            SessionLossReason.TRANSIENT,
        )
        val kinds = reasons.map { LoginFailureMapper.of(failed(HealthState.SESSION_EXPIRED, it)).kind }
        assertEquals(kinds.size, kinds.toSet().size, "会话原因的 kind 必须互不相同：$kinds")
        assertFalse(kinds.contains(LoginFailureKind.WRONG_CREDENTIALS))
    }

    @Test
    @DisplayName("未分类的同步异常不是密码错误，也不要求回登录页重填")
    fun unexpectedExceptionIsNotAPasswordError() {
        val f = LoginFailureMapper.unexpected("IOException")
        assertEquals(LoginFailureKind.API_ERROR, f.kind)
        assertFalse(f.needsReentry)
        assertFalse(f.message.contains("密码错误"), f.message)
        assertTrue(f.message.contains("IOException"), f.message)
        assertTrue(f.hint.contains("不用改密码"), f.hint)
    }

    @Test
    @DisplayName("kind 的 wire 是小写稳定串：日志与界面共用一份口径")
    fun kindWireIsStable() {
        assertEquals("wrong_credentials", LoginFailureKind.WRONG_CREDENTIALS.wire)
        assertEquals("rushi_blocked", LoginFailureKind.RUSHI_BLOCKED.wire)
        assertEquals("api_error", LoginFailureKind.API_ERROR.wire)
        assertEquals(
            LoginFailureKind.entries.size,
            LoginFailureKind.entries.map { it.wire }.toSet().size,
            "kind 的 wire 必须唯一",
        )
    }
}
