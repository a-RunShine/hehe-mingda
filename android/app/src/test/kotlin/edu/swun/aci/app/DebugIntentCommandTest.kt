package edu.swun.aci.app

import edu.swun.aci.app.data.DebugIntentCommand
import edu.swun.aci.app.data.DebugIntentCommands
import edu.swun.aci.app.data.DebugSignFailureInjection
import edu.swun.aci.signer.SignFailureReason
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * debug 指令解析的 JVM 契约（#264）。
 *
 * 解析不碰 Android：动作、原因与「是不是 debug 构建」都是入参，因此未知动作、
 * 缺原因和 release 分支能在这里逐条断言，不需要真机或 Robolectric。
 */
class DebugIntentCommandTest {

    private fun parse(
        action: String?,
        reason: String? = null,
        debugBuild: Boolean = true,
    ): DebugIntentCommand? = DebugIntentCommands.parse(action, reason, debugBuild)

    @Test
    fun `五个动作都能解析`() {
        assertEquals(
            DebugIntentCommand.Inject(SignFailureReason.OUT_OF_SCOPE),
            parse("inject", "OUT_OF_SCOPE"),
        )
        assertEquals(DebugIntentCommand.Resolve, parse("resolve"))
        assertEquals(DebugIntentCommand.Expire, parse("expire"))
        assertEquals(DebugIntentCommand.Clear, parse("clear"))
        assertEquals(DebugIntentCommand.OpenPopup, parse("open_popup"))
    }

    @Test
    fun `动作与原因的大小写和首尾空白不影响解析`() {
        assertEquals(DebugIntentCommand.Resolve, parse("  Resolve "))
        assertEquals(DebugIntentCommand.OpenPopup, parse("OPEN_POPUP"))
        assertEquals(
            DebugIntentCommand.Inject(SignFailureReason.UNKNOWN_SERVER_REASON),
            parse(" INJECT ", " unknown_server_reason "),
        )
    }

    @Test
    fun `未知动作解析为空`() {
        assertNull(parse("explode"))
        assertNull(parse(null))
        assertNull(parse(""))
        assertNull(parse("   "))
    }

    @Test
    fun `注入缺少或写错原因解析为空`() {
        assertNull(parse("inject"))
        assertNull(parse("inject", ""))
        assertNull(parse("inject", "   "))
        assertNull(parse("inject", "NOT_A_REASON"))
    }

    @Test
    fun `注入模块开放的原因都能解析`() {
        for (reason in DebugSignFailureInjection.REASONS) {
            assertEquals(
                DebugIntentCommand.Inject(reason),
                parse("inject", reason.wire.lowercase()),
            )
        }
    }

    @Test
    fun `非 debug 构建任何动作都不生效`() {
        assertNull(parse("inject", "OUT_OF_SCOPE", debugBuild = false))
        for (action in listOf("resolve", "expire", "clear", "open_popup")) {
            assertNull(parse(action, null, debugBuild = false))
        }
    }
}
