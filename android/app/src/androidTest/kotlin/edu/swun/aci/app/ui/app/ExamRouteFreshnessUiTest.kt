package edu.swun.aci.app.ui.app

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.data.ScheduleTermCatalog
import edu.swun.aci.app.parity.ParityAppFrame
import edu.swun.aci.campus.exams.ExamFetch
import edu.swun.aci.campus.exams.ExamItem
import edu.swun.aci.campus.scores.ScoreTerm
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.coroutines.Continuation
import kotlin.coroutines.resume
import kotlin.coroutines.suspendCoroutine
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** An uncancellable fake transport deliberately finishes a superseded query late. */
@RunWith(AndroidJUnit4::class)
class ExamRouteFreshnessUiTest {
    @get:Rule val compose = createComposeRule()

    private data class DeferredExam(val term: String, val reply: Continuation<ExamFetch>)

    @Test fun changedTermImmediatelyHidesOldResultAndIgnoresLateCompletion() {
        val autumn = "2026-2027-1"
        val spring = "2026-2027-2"
        val requests = ConcurrentLinkedQueue<DeferredExam>()
        val terms: suspend () -> List<ScoreTerm> = {
            listOf(ScoreTerm(autumn, "秋季"), ScoreTerm(spring, "春季"))
        }
        val exams: suspend (String) -> ExamFetch = { term ->
            suspendCoroutine { reply -> requests.add(DeferredExam(term, reply)) }
        }
        val state = navigationShellState(activeTermId = autumn)
        val actions = NavigationFixtureActions {}
        fun take(term: String): DeferredExam {
            compose.waitUntil(5_000) { requests.any { it.term == term } }
            return requests.first { it.term == term }.also { requests.remove(it) }
        }
        fun complete(pending: DeferredExam, course: String) {
            compose.runOnIdle {
                pending.reply.resume(ExamFetch.Ok(listOf(ExamItem(course, pending.term, "测试时间"))))
            }
        }
        compose.setContent {
            ParityAppFrame {
                AppRoot(state, MainTab.HOME, Overlay.NONE, actions,
                    meSubContent = { _, _, _ -> }, coldStart = false,
                    scoreTermsLoader = terms, examsLoader = exams)
            }
        }
        compose.tapHomeCampusItem("期末考试")
        complete(take(autumn), "甲初始课程")
        compose.onNodeWithText("甲初始课程").assertIsDisplayed()

        compose.onNodeWithText(ScheduleTermCatalog.labelFor(spring)).performScrollTo().performClick()
        compose.onNodeWithText("甲初始课程").assertDoesNotExist()
        val staleSpring = take(spring)
        compose.onNodeWithText(ScheduleTermCatalog.labelFor(autumn)).performScrollTo().performClick()
        compose.onNodeWithText("甲初始课程").assertDoesNotExist()
        val freshAutumn = take(autumn)
        complete(staleSpring, "过期春季课程")
        compose.onNodeWithText("过期春季课程").assertDoesNotExist()
        complete(freshAutumn, "甲重新加载课程")
        compose.onNodeWithText("甲重新加载课程").assertIsDisplayed()
        compose.onNodeWithText("甲初始课程").assertDoesNotExist()
        compose.onNodeWithText("过期春季课程").assertDoesNotExist()
    }
}
