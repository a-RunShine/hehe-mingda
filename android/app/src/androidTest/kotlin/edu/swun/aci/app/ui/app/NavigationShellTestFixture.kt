package edu.swun.aci.app.ui.app

import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import org.junit.Assert.assertTrue
import edu.swun.aci.app.BuildConfig
import edu.swun.aci.app.parity.ParityFixture
import edu.swun.aci.app.ui.PioneerTab
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.app.data.TermBrowserState

/** Only the demo snapshot; no real login, reservation, campus, or analytics request. */
internal fun navigationShellState(activeTermId: String = ""): AppUiState {
    val home = ParityFixture.home
    return AppUiState(
        onboarded = true, loggedIn = true, username = "演示用户",
        studentName = "演示同学", studentClass = "演示班", syncing = false,
        loginError = null, home = home, semester = ParityFixture.semester,
        currentWeek = ParityFixture.WEEK, viewWeek = ParityFixture.WEEK,
        maxWeek = ParityFixture.MAX_WEEK, todayIndex = ParityFixture.TODAY_INDEX,
        termName = ParityFixture.TERM, lastSyncText = "测试同步",
        versionName = BuildConfig.VERSION_NAME, buildDate = "测试",
        permGranted = 3, duty = home.duty, showWeekend = false,
        guideSeen = true, guidePending = false,
        termBrowser = TermBrowserState(activeTermId = activeTermId),
    )
}

internal open class NavigationFixtureActions(private val select: (MainTab) -> Unit) : AppActions {
    override fun onOpenOnboard() = Unit
    override fun onAcceptOnboard() = Unit
    override fun onOpenLogin() = Unit
    override fun onCloseOverlay() = Unit
    override fun onSubmitLogin(username: String, password: String) = Unit
    override fun onOpenJwc() = Unit
    override fun onSelectTab(tab: MainTab) = select(tab)
    override fun onWeekChange(week: Int) = Unit
    override fun onToggleDuty(enabled: Boolean) = Unit
    override fun onFixBlocker() = Unit
    override fun onFixSyncFailure() = Unit
    override fun onOpenPioneer(tab: PioneerTab) = Unit
    override fun onSaveBasics(maxWeek: Int, annualFee: Int) = Unit
    override fun onLogout() = Unit
    override fun onOpenCourse(course: CourseScheduleItem, triggerFocus: FocusRequester?) = Unit
    override fun onOpenTodayCourse(course: TodayCourse) = Unit
}

/**
 * Scroll like the user: a node can be in the scroll viewport yet under the floating dock.
 * Always check the physical tap's center clears the dock, rather than invoking hidden semantics.
 */
internal fun ComposeContentTestRule.tapHomeCampusItem(label: String) {
    val item = onNode(hasText(label) and hasClickAction())
    item.performScrollTo()
    val dock = onNode(hasText("首页") and hasClickAction())
    val dockTop = dock.getUnclippedBoundsInRoot().top.value
    fun centerY(): Float {
        val bounds = item.getUnclippedBoundsInRoot()
        return (bounds.top.value + bounds.bottom.value) / 2f
    }
    val before = centerY()
    if (before >= dockTop - 8f) {
        onRoot().performTouchInput {
            swipeUp(startY = height * .68f, endY = height * .24f, durationMillis = 400)
        }
        waitForIdle()
        item.performScrollTo()
    }
    val after = centerY()
    android.util.Log.i("RouteFixtureTap", "$label: before=$before after=$after dockTop=$dockTop")
    assertTrue("$label: target center before=$before after=$after dockTop=$dockTop",
        after < dockTop - 4f)
    item.performTouchInput { click(center) }
    onNode(hasText(label) and !hasClickAction()).assertIsDisplayed()
}
