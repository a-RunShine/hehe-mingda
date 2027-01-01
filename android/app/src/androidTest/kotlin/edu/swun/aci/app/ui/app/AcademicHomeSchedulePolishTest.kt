package edu.swun.aci.app.ui.app

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import edu.swun.aci.app.data.BrowsingUiState
import edu.swun.aci.app.data.SemesterSyncWeekFailure
import edu.swun.aci.app.parity.ParityAppFrame
import edu.swun.aci.app.parity.ParityFixture
import edu.swun.aci.signer.LocationBindingKind
import edu.swun.aci.signer.LocationRuleSpec
import edu.swun.aci.signer.LoginFailureKind
import edu.swun.aci.signer.SemesterSchedule
import edu.swun.aci.signer.UnmatchedLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Actual academic screens with synthetic fixtures, no account or school writes. */
@RunWith(AndroidJUnit4::class)
class AcademicHomeSchedulePolishTest {
    @get:Rule val compose = createComposeRule()

    private fun textLayouts(node: SemanticsNodeInteraction): List<TextLayoutResult> {
        node.assertIsDisplayed()
        val layouts = mutableListOf<TextLayoutResult>()
        node.performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
        assertTrue("Text must have a measured layout", layouts.isNotEmpty())
        return layouts
    }

    private fun lineProblems(layout: TextLayoutResult): List<String> {
        val text = layout.layoutInput.text.text
        if (layout.lineCount != 1) return listOf("expected one line, got ${layout.lineCount}")
        val problems = mutableListOf<String>()
        if (layout.isLineEllipsized(0)) problems += "ellipsized"
        if (layout.getLineStart(0) != 0 || layout.getLineEnd(0, visibleEnd = true) != text.length) {
            problems += "incomplete visible text"
        }

        // Compose 1.9.2 didOverflowWidth compares the measured size to MultiParagraph's
        // allocated width (Constraints.maxWidth), which can exceed the actual glyph line.
        // Measure what is visibly laid out instead, allowing one physical pixel for rounding.
        val epsilonPx = 1f
        fun inside(left: Float, top: Float, right: Float, bottom: Float) =
            left.isFinite() && top.isFinite() && right.isFinite() && bottom.isFinite() &&
                left >= -epsilonPx && top >= -epsilonPx &&
                right <= layout.size.width + epsilonPx && bottom <= layout.size.height + epsilonPx

        if (!inside(layout.getLineLeft(0), layout.getLineTop(0), layout.getLineRight(0), layout.getLineBottom(0))) {
            problems += "line extends beyond the measured box"
        }
        if (problems.isEmpty()) {
            for (index in text.indices) {
                val bounds = layout.getBoundingBox(index)
                if (!inside(bounds.left, bounds.top, bounds.right, bounds.bottom)) {
                    problems += "character at $index extends beyond the measured box: $bounds"
                }
            }
        }
        return problems
    }

    private fun requireOneReadableLine(node: SemanticsNodeInteraction) {
        for (layout in textLayouts(node)) {
            val problems = lineProblems(layout)
            assertTrue(
                "${layout.layoutInput.text.text}: $problems, size=${layout.size}, " +
                    "constraints=${layout.layoutInput.constraints}, allocatedParagraphWidth=${layout.multiParagraph.width}",
                problems.isEmpty(),
            )
        }
    }

    @Test fun singleLineProbeRejectsNarrowClippedAndEllipsizedClock() {
        compose.setContent {
            ParityAppFrame {
                Column {
                    Text("08:30", modifier = Modifier.width(16.dp), fontSize = 18.sp,
                        fontFamily = MonoFont, maxLines = 1, softWrap = false, overflow = TextOverflow.Clip)
                    Text("09:20", modifier = Modifier.width(16.dp), fontSize = 18.sp,
                        fontFamily = MonoFont, maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                    Text("10:25", modifier = Modifier.width(100.dp), fontSize = 18.sp,
                        fontFamily = MonoFont, maxLines = 1, softWrap = false)
                }
            }
        }
        for (clock in listOf("08:30", "09:20")) {
            val layout = textLayouts(compose.onNodeWithText(clock, useUnmergedTree = true)).single()
            assertEquals("negative control must not rely on wrapping", 1, layout.lineCount)
            assertTrue("probe accepted deliberately clipped $clock", lineProblems(layout).isNotEmpty())
        }
        requireOneReadableLine(compose.onNodeWithText("10:25", useUnmergedTree = true))
    }

    @Test fun compactGreetingAndDisabledStatusRemainReadableWithWarning() {
        val state = ParityFixture.home.copy(
            dutyEnabled = false,
            unmatchedLocations = listOf(UnmatchedLocation(
                originalName = "体育馆",
                suggestedRule = LocationRuleSpec(LocationBindingKind.EXACT_NAME, "体育馆"),
            )),
        )
        val warningTitle = requireNotNull(state.homeWarnings.display.title)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.3f)) {
                Box(Modifier.width(320.dp)) {
                    ParityAppFrame {
                        HomeScreen(state, "演示", onToggleDuty = {}, onOpenSchedule = {})
                    }
                }
            }
        }
        val combined = compose.onAllNodesWithText("下午好，演示", useUnmergedTree = true)
        if (combined.fetchSemanticsNodes().isNotEmpty()) {
            requireOneReadableLine(combined[0])
        } else {
            requireOneReadableLine(compose.onNodeWithText("下午好", useUnmergedTree = true))
            requireOneReadableLine(compose.onNodeWithText("演示", useUnmergedTree = true))
        }
        compose.onNodeWithText(warningTitle, useUnmergedTree = true).assertIsDisplayed()
        val completeOff = compose.onAllNodesWithText("值守已关闭", useUnmergedTree = true)
        if (completeOff.fetchSemanticsNodes().isNotEmpty()) {
            requireOneReadableLine(completeOff[0])
        } else {
            requireOneReadableLine(compose.onNodeWithText("已关闭", useUnmergedTree = true))
            compose.onNodeWithContentDescription("值守已关闭", useUnmergedTree = true).assertExists()
        }
    }

    @Test fun todaysKnownCoursesRemainWhenSyncStartsAndWhenItFails() {
        val state = mutableStateOf(ParityFixture.home)
        val course = ParityFixture.today.first().name
        compose.setContent {
            ParityAppFrame {
                HomeScreen(state.value, "演示", onToggleDuty = {}, onOpenSchedule = {})
            }
        }
        compose.onNodeWithText(course, useUnmergedTree = true).assertExists()
        compose.runOnIdle { state.value = state.value.copy(syncing = true) }
        compose.onNodeWithText(course, useUnmergedTree = true).assertExists()
        compose.onNodeWithText("正在更新 · 暂显示已保存课表").assertExists()
        // The classroom-duty card legitimately still reports it is syncing. The specific
        // former Today empty-state detail must disappear while saved rows remain usable.
        compose.onNodeWithText("请稍后，同步完成后这里就是今天的课。").assertDoesNotExist()
        compose.onNodeWithText("课堂签到").assertExists()
        compose.runOnIdle {
            state.value = state.value.copy(syncing = false, syncFailure = LoginFailureKind.API_ERROR)
        }
        compose.onNodeWithText(course, useUnmergedTree = true).assertExists()
        compose.onNodeWithText("同步失败 · 暂显示已保存课表").assertExists()
    }

    @Test fun homeTodayTimelineShowsCompleteClockAndDoubleDigitPeriodsAtLargeFont() {
        val morning = ParityFixture.today.first().copy(
            name = "早课样本", startSection = 1, endSection = 2, startTime = "08:30", endTime = "10:00",
        )
        val evening = morning.copy(
            name = "晚课样本", startSection = 10, endSection = 11, startTime = "19:55", endTime = "21:30",
        )
        var opened: TodayCourse? = null
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.8f)) {
                Box(Modifier.width(320.dp)) {
                    ParityAppFrame {
                        HomeScreen(ParityFixture.home.copy(todayCourses = listOf(morning, evening)),
                            "演示", onToggleDuty = {}, onOpenSchedule = {}, onOpenTodayCourse = { opened = it })
                    }
                }
            }
        }
        fun readableRight(label: String): Float {
            val node = compose.onNodeWithText(label, useUnmergedTree = true).performScrollTo()
            requireOneReadableLine(node)
            return node.fetchSemanticsNode().boundsInRoot.right
        }
        val morningRight = readableRight("1-2")
        assertEquals(morningRight, readableRight("08:30"), 1f)
        assertEquals(morningRight, readableRight("10-11"), 1f)
        assertEquals(morningRight, readableRight("19:55"), 1f)
        compose.onNodeWithText(evening.name).performScrollTo().performClick()
        compose.runOnIdle { assertEquals(evening, opened) }
    }

    @Test fun compactTimetableClockDoesNotWrapAndPrimaryActionsStillWork() {
        var rooms = 0
        var today = 0
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 1.3f)) {
                Box(Modifier.width(320.dp)) {
                    ParityAppFrame {
                        ScheduleScreen(
                            semester = ParityFixture.semester, week = 2, maxWeek = 20,
                            todayIndex = 3, currentWeek = 3, syncing = false,
                            termName = ParityFixture.TERM,
                            onOpenEmptyRooms = { rooms++ },
                            onWeekChange = {}, onJumpToday = { today++ },
                            onOpenTermPicker = {}, onToggleHideNonCurrentWeek = {},
                        )
                    }
                }
            }
        }
        val clocks = compose.onAllNodesWithText("08:30", useUnmergedTree = true)
        val visibleClocks = clocks.fetchSemanticsNodes().indices.map { clocks[it] }.filter { it.isDisplayed() }
        assertTrue("the first period clock must be visible on the selected pager page", visibleClocks.isNotEmpty())
        visibleClocks.forEach(::requireOneReadableLine)
        compose.onNodeWithText("空教室").assertIsDisplayed().performClick()
        compose.onNodeWithText("回到本周").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, rooms)
            assertEquals(1, today)
        }
    }

    @Test fun incompletePreviewKeepsKnownCourseAndOffersRetryWithoutPretendingEmpty() {
        val term = "2026-2027-2"
        val state = mutableStateOf<BrowsingUiState>(BrowsingUiState.Loaded(
            term, ParityFixture.semester, 20, 1L,
            weekFailures = listOf(SemesterSyncWeekFailure(3, "api-error", "fixture")),
        ))
        var retries = 0
        compose.setContent {
            ParityAppFrame {
                ScheduleScreen(
                    semester = (state.value as? BrowsingUiState.Loaded)?.schedule,
                    week = 3, maxWeek = 20, todayIndex = -1, currentWeek = -1, syncing = false,
                    termName = term, isPreviewingOtherTerm = true, previewStatus = state.value,
                    hideNonCurrentWeek = true, onWeekChange = {}, onJumpToday = {},
                    onRefresh = { retries++ },
                )
            }
        }
        compose.onNodeWithText("第 3 周查询不完整，可能还有未取得的课程").assertIsDisplayed()
        compose.onAllNodesWithText("高等数学", useUnmergedTree = true)[0].assertExists()
        compose.onNodeWithText("刷新课表").assertIsDisplayed().performClick()
        compose.runOnIdle {
            assertEquals(1, retries)
            state.value = BrowsingUiState.Loading(term, refreshing = true)
        }
        compose.onNodeWithText("正在读取课表").assertIsDisplayed()
        compose.onNodeWithText("刷新课表").assertDoesNotExist()
        compose.runOnIdle { state.value = BrowsingUiState.Error(term, "示例网络错误") }
        compose.onNodeWithText("课表查询失败").assertIsDisplayed()
        compose.onNodeWithText("刷新课表").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(2, retries) }
    }

    @Test fun emptySavedScheduleDoesNotInventPercentagesAndChangeOnlyRowsRestoreCharts() {
        val state = mutableStateOf(ParityFixture.home.copy(semester = SemesterSchedule()))
        compose.setContent { ParityAppFrame { SemesterInsightPage(state.value) } }
        compose.onNodeWithText("当前课表没有可统计的课程").assertIsDisplayed()
        compose.onNodeWithText("水课 100%").assertDoesNotExist()
        compose.onNodeWithText("学费换算").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(syncing = true) }
        compose.onNodeWithText("正在同步课表").assertIsDisplayed()
        compose.onNodeWithText("当前课表没有可统计的课程").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(syncing = false, syncFailure = LoginFailureKind.API_ERROR) }
        compose.onNodeWithText("课表同步失败").assertIsDisplayed()
        compose.onNodeWithText("水课 100%").assertDoesNotExist()
        compose.runOnIdle {
            state.value = state.value.copy(
                syncFailure = null, semester = SemesterSchedule(changeSchedule = ParityFixture.semester.theorySchedule.take(1)),
            )
        }
        compose.onNodeWithText("学期进度追踪").assertIsDisplayed()
        compose.onNodeWithText("当前课表没有可统计的课程").assertDoesNotExist()
    }

    @Test fun missingInsightIsOneHonestStateAndThenPopulationRendersCharts() {
        val state = mutableStateOf(ParityFixture.home.copy(
            semester = null, todayCourses = emptyList(), syncing = true,
        ))
        compose.setContent {
            ParityAppFrame { SemesterInsightPage(state.value) }
        }
        compose.onNodeWithText("正在同步课表").assertIsDisplayed()
        compose.onNodeWithText("本周无课", substring = true).assertDoesNotExist()
        compose.onNodeWithText("学期进度追踪").assertDoesNotExist()
        compose.runOnIdle { state.value = state.value.copy(syncing = false, syncFailure = LoginFailureKind.API_ERROR) }
        compose.onNodeWithText("课表同步失败").assertIsDisplayed()
        compose.onNodeWithText("本周无课", substring = true).assertDoesNotExist()
        compose.runOnIdle { state.value = ParityFixture.home }
        compose.onNodeWithText("学期进度追踪").assertIsDisplayed()
        compose.onNodeWithText("课表同步失败").assertDoesNotExist()
    }
}
