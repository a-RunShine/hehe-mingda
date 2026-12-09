package edu.swun.aci.app.ui.app.guide

/**
 * 引导收起时写进验收日志的事件名。
 *
 * `guide_done` 只表示**真正完成**：用户点「继续」走完最后一步，或外部事实把最后
 * 一步补齐（例如亲手打开值守总开关）。跳过导致的收起、重播走到尽头都只是「收起」，
 * 记 `guide_closed`——否则验收脚本会把「跳过了最后一步」误当成「四步都完成了」。
 *
 * 判断收成纯函数，日志语义就不只靠 Compose 回调：JVM 单测可以直接钉住「哪种收起
 * 该写哪个事件」。
 */
object GuideEvents {

    /** 真正完成。 */
    const val DONE = "guide_done"

    /** 只是收起，不代表当前步完成。 */
    const val CLOSED = "guide_closed"

    /** 一次收起的原因。 */
    enum class Close {
        /** 点「继续」走完最后一步。 */
        CONTINUE,

        /** 点「跳过这步」结束了播放。 */
        SKIP,

        /** 重播逐页走到尽头。 */
        REPLAY,
    }

    /** 这次收起该记哪个事件。 */
    fun closeEvent(close: Close): String = when (close) {
        Close.CONTINUE -> DONE
        Close.SKIP, Close.REPLAY -> CLOSED
    }
}
