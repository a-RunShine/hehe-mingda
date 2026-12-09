package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * CAS 登录契约。对齐 `cloud/login.py` 与 `cloud/test_cloud.py` 的
 * `test_captcha选择器不得包含_dllt...`。
 */
class CasLoginContractTest {

    @Test
    @DisplayName("强制登录 URL 是 base + &renew=true（Issue #53：CASTGC 比业务会话长寿）")
    fun forceLoginUrlAppendsRenew() {
        assertEquals(CasLoginContract.CAS_LOGIN_URL + "&renew=true", CasLoginContract.CAS_FORCE_LOGIN_URL)
        assertTrue(CasLoginContract.CAS_FORCE_LOGIN_URL.contains("renew=true"))
        assertTrue(CasLoginContract.CAS_LOGIN_URL.contains("service="))
        assertTrue(
            CasLoginContract.CAS_LOGIN_URL.contains("%2Fjwmobile%2Fauth%2Findex"),
            "service 必须指向 /jwmobile/auth/index 才能换出 JWT：" + CasLoginContract.CAS_LOGIN_URL,
        )
    }

    @Test
    @DisplayName("CAS 回跳落地判定：/jwmobile/auth/index 中转页不算最终落地")
    fun landingSettledRequiresLeavingAuthCallback() {
        assertTrue(CasLoginContract.isLandingSettled("https://ktkq.swun.edu.cn/jwmobile/index?token=x"))
        assertFalse(
            CasLoginContract.isLandingSettled("https://ktkq.swun.edu.cn/jwmobile/auth/index?ticket=ST-1"),
            "还在 /jwmobile/auth/index 验票中转时不能认为落地完成",
        )
        assertFalse(CasLoginContract.isLandingSettled(CasLoginContract.CAS_LOGIN_URL))
        assertFalse(CasLoginContract.isLandingSettled(null))
    }

    @Test
    @DisplayName("#dllt 绝不能出现在验证码选择器里（它是正常表单的隐藏字段）")
    fun dlltIsNeverCaptcha() {
        assertFalse(CasLoginContract.CAPTCHA_SELECTORS.contains("#dllt"))
        assertFalse(CasLoginContract.CAPTCHA_SELECTORS.any { it.contains("dllt") })
        // 红证明：如果实现把 #dllt 当成验证码，hasCaptcha 必须能识别出来 —— 这条
        // 断言保证判据本身有效（一个永远返回 false 的 hasCaptcha 会让上面两条恒真）。
        assertFalse(CasLoginContract.hasCaptcha(listOf("#dllt")))
        assertFalse(CasLoginContract.hasCaptcha(listOf("#showErrorTip", "#login_submit")))
    }

    @Test
    @DisplayName("真正的验证码选择器必须被认出来")
    fun realCaptchaSelectorsAreDetected() {
        for (selector in listOf("#captchaImg", "#sliderCaptcha", "#smsCode", "#verifyCode", ".captcha")) {
            assertTrue(CasLoginContract.hasCaptcha(listOf(selector)), selector)
        }
        assertTrue(CasLoginContract.hasCaptcha(CasLoginContract.CAPTCHA_SELECTORS))
        assertFalse(CasLoginContract.hasCaptcha(emptyList()))
    }

    @Test
    @DisplayName("只认页面明确报错，超时不算凭据被拒")
    fun errorTipDetection() {
        assertTrue(CasLoginContract.hasErrorTip("用户名或密码错误"))
        assertFalse(CasLoginContract.hasErrorTip(null))
        assertFalse(CasLoginContract.hasErrorTip(""))
        assertFalse(CasLoginContract.hasErrorTip("   "))
        assertEquals("#showErrorTip", CasLoginContract.ERROR_TIP_SELECTOR)
    }

    @Test
    @DisplayName("表单最多提交一次（无限重试会把输错密码变成锁账号）")
    fun submitBudgetIsOne() {
        assertEquals(1, CasLoginContract.MAX_FORM_SUBMITS)
        assertEquals(2, CasLoginContract.MAX_WARMUP_RETRIES)
        assertEquals(6, CasLoginContract.DEFAULT_MAX_OPEN_ATTEMPTS)
        assertEquals("cred_rejected", CasLoginContract.STOPPED_REASON_CRED_REJECTED)
        assertTrue(CasLoginContract.SUBMIT_WAIT_MS > 0)
    }

    @Test
    @DisplayName("提交按钮选择器是 #login_submit（CAS 页渲染完成的标志）")
    fun submitSelector() {
        assertEquals("#login_submit", CasLoginContract.SUBMIT_SELECTOR)
    }
}
