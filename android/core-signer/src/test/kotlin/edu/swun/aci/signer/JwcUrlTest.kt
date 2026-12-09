package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 教务域精确判定 + URL 脱敏展示。
 *
 * 对齐 `tools/signer.py:is_jwc_url` 与其单测
 * `test_is_jwc_url_精确域判定_不误命中CAS_service查询参数`。
 */
class JwcUrlTest {

    @Test
    @DisplayName("教务域 URL 判定为真")
    fun jwcUrls() {
        assertTrue(JwcUrl.isJwcUrl("https://ktkq.swun.edu.cn/jwmobile/index"))
        assertTrue(JwcUrl.isJwcUrl("https://ktkq.swun.edu.cn/jwmobile/index?x=1"))
        assertTrue(JwcUrl.isJwcUrl(JwcUrl.JWC_MOBILE_ENTRY))
    }

    @Test
    @DisplayName("CAS 登录页的 service 参数里出现教务域，不算落回教务域")
    fun casServiceParamDoesNotCount() {
        assertFalse(JwcUrl.isJwcUrl(CasLoginContract.CAS_LOGIN_URL))
        assertFalse(JwcUrl.isJwcUrl(CasLoginContract.CAS_FORCE_LOGIN_URL))
    }

    @Test
    @DisplayName("伪装域（后缀相同 / 前缀相同）不算教务域")
    fun lookalikeHostsAreRejected() {
        assertFalse(JwcUrl.isJwcUrl("https://ktkq.swun.edu.cn.evil.example/jwmobile/index"))
        assertFalse(JwcUrl.isJwcUrl("https://evilktkq.swun.edu.cn/jwmobile/index"))
        assertFalse(JwcUrl.isJwcUrl("https://ktkq.swun.edu.cn.example.com/"))
    }

    @Test
    @DisplayName("空值与非 URL 一律 false，绝不抛异常")
    fun malformedInputNeverThrows() {
        assertFalse(JwcUrl.isJwcUrl(null))
        assertFalse(JwcUrl.isJwcUrl(""))
        assertFalse(JwcUrl.isJwcUrl("not a url"))
        assertFalse(JwcUrl.isJwcUrl("http://[invalid"))
        assertFalse(JwcUrl.isJwcUrl("javascript:alert(1)"))
    }

    @Test
    @DisplayName("脱敏展示只保留 scheme://netloc，查询串（含 ticket）一律丢掉")
    fun safeOriginLabelDropsQuery() {
        val label = JwcUrl.safeOriginLabel(
            "https://authserver.swun.edu.cn/authserver/login?ticket=ST-1234-abcd&renew=true",
        )
        assertEquals("https://authserver.swun.edu.cn", label)
        assertFalse(label.contains("ST-1234"))
    }

    @Test
    @DisplayName("脱敏展示的边界输入不抛异常")
    fun safeOriginLabelEdgeCases() {
        assertEquals("<empty>", JwcUrl.safeOriginLabel(null))
        assertEquals("<empty>", JwcUrl.safeOriginLabel(""))
        assertTrue(JwcUrl.safeOriginLabel("http://[invalid").isNotEmpty())
        assertTrue(JwcUrl.safeOriginLabel("https://ktkq.swun.edu.cn/jwmobile/index?a=b")
            .startsWith("https://ktkq.swun.edu.cn"))
    }

    @Test
    @DisplayName("入口地址是教务域且指向 /jwmobile/index")
    fun entryPointShape() {
        assertTrue(JwcUrl.isJwcUrl(JwcUrl.JWC_MOBILE_ENTRY))
        assertTrue(JwcUrl.JWC_MOBILE_ENTRY.endsWith("/jwmobile/index"))
    }
}
