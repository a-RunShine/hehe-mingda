package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** Cookie 残留日志片段的四种组合；事务与宿主共用这一份，输出必须逐字一致。 */
class CookieResidualTextTest {

    @Test
    @DisplayName("名字与位置都空：未注明位置")
    fun emptyResidualFallsBackToPlaceholder() {
        assertEquals(
            "未注明位置",
            CookieResidualText.detail(CookieClearOutcome.Residual(names = emptySet(), locations = emptyList())),
        )
    }

    @Test
    @DisplayName("只有名字：只列出名字")
    fun namesOnly() {
        assertEquals(
            "CASTGC、JSESSIONID",
            CookieResidualText.detail(
                CookieClearOutcome.Residual(
                    names = setOf("JSESSIONID", "CASTGC"),
                    locations = emptyList(),
                ),
            ),
        )
    }

    @Test
    @DisplayName("只有位置：只列出位置")
    fun locationsOnly() {
        assertEquals(
            "ktkq.swun.edu.cn",
            CookieClearOutcome.Residual(names = emptySet(), locations = listOf("ktkq.swun.edu.cn"))
                .let(CookieResidualText::detail),
        )
    }

    @Test
    @DisplayName("名字与位置都有：名字在前，位置放在括号里")
    fun namesAndLocations() {
        assertEquals(
            "CASTGC（ktkq.swun.edu.cn、jwc.swun.edu.cn）",
            CookieResidualText.detail(
                CookieClearOutcome.Residual(
                    names = setOf("CASTGC"),
                    locations = listOf("ktkq.swun.edu.cn", "jwc.swun.edu.cn"),
                ),
            ),
        )
    }
}
