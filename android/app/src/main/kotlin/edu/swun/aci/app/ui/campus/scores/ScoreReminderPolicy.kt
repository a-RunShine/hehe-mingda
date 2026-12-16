package edu.swun.aci.app.ui.campus.scores

import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.scores.ScoreBoard

/**
 * 「出分后提醒我」的诚实收口。
 *
 * App 没有后台出分轮询，不能承诺「出分后系统通知」：只能持久化用户关注的学期 id，
 * 等下次打开成绩页真的取到已公布成绩时再提示一次。
 */
object ScoreReminderPolicy {
    const val SUBSCRIBED_MESSAGE = "已记下这个学期：出分后打开成绩页会提示你"
    const val PUBLISHED_MESSAGE = "你关注的学期出分了，成绩已更新"

    fun notice(
        remindedTermId: String,
        loadedTermId: String,
        readout: Readout<ScoreBoard>?,
    ): String? {
        if (remindedTermId.isBlank() || remindedTermId != loadedTermId) return null
        val board = when (readout) {
            is Readout.Fresh -> readout.value
            is Readout.Stale -> readout.value
            else -> null
        } ?: return null
        if (!board.published || board.publishedCourses.isEmpty()) return null
        return PUBLISHED_MESSAGE
    }
}
