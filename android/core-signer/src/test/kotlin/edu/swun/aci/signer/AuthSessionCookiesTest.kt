package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 业务 Cookie 白名单的契约测试 —— 与 `cloud/login.py:_AUTH_SESSION_COOKIE_NAMES` 逐字对齐。
 *
 * 这是本工程代价最高的一组断言：名单错了会让「选择性清 cookie + renew=true 自动重登」
 * 要么清不掉业务会话（自动重登无效），要么把瑞数通行证一起清掉（下次请求直接 400 空体）。
 */
class AuthSessionCookiesTest {

    @Test
    @DisplayName("名单严格是那 6 个，顺序也一致")
    fun namesAreExactlyTheSix() {
        assertEquals(
            listOf("Authorization", "JSESSIONID", "route", "routes", "CASTGC", "happyVoyage"),
            AuthSessionCookies.NAMES,
        )
        assertEquals(6, AuthSessionCookies.NAMES.size)
        assertEquals(AuthSessionCookies.EXPECTED_SIZE, AuthSessionCookies.NAMES.size)
    }

    @Test
    @DisplayName("名单里不含瑞数通行证（名字未知，所以只能断言「不含任何相似形态」）")
    fun namesDoNotContainRushiPassport() {
        val lower = AuthSessionCookies.NAMES.map { it.lowercase() }
        assertFalse(lower.any { it.contains("rushi") }, AuthSessionCookies.NAMES.toString())
        // 瑞数 cookie 名通常是一串大写字母+数字，名单里不该出现任何「学号/令牌形态」的名字
        assertTrue(AuthSessionCookies.NAMES.all { it.matches(Regex("[A-Za-z]+")) })
    }

    @Test
    @DisplayName("白名单之外的名字一律不得清理（宁可不做，也不能错清）")
    fun onlyWhitelistedNamesMayBeCleared() {
        for (name in AuthSessionCookies.NAMES) {
            assertTrue(AuthSessionCookies.mayClear(name), name)
            assertTrue(AuthSessionCookies.isAuthSessionCookie(name), name)
        }
        for (name in listOf(
            "EM_TOKEN",
            // 瑞数相关的名字一律用无歧义假名（docs/investigation/README.md 要求
            // 写 [COOKIE_NAME] 占位符，不写实名）。
            "TEST_RUSHI_KEY",
            "DEVICE_ID",
            "SESSION",
            "CASTGC_BACKUP",
            "authorization2",
            "JSESSIONID2",
        )) {
            assertFalse(AuthSessionCookies.mayClear(name), name)
        }
        assertFalse(AuthSessionCookies.mayClear(null))
        assertFalse(AuthSessionCookies.mayClear(""))
    }

    @Test
    @DisplayName("判定是精确匹配，不是前缀/包含匹配")
    fun matchingIsExact() {
        assertFalse(AuthSessionCookies.isAuthSessionCookie("route2"))
        assertFalse(AuthSessionCookies.isAuthSessionCookie("Authorization "))
        assertTrue(AuthSessionCookies.isAuthSessionCookie("route"))
        assertTrue(AuthSessionCookies.isAuthSessionCookie("routes"))
    }

    @Test
    @DisplayName("localStorage 需要清的键是 EM_TOKEN（与 Python 侧口径一致）")
    fun localStorageKey() {
        assertEquals("EM_TOKEN", AuthSessionCookies.LOCAL_STORAGE_EM_TOKEN)
    }
}
