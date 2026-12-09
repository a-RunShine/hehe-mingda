package edu.swun.aci.app.ui

import edu.swun.aci.signer.CourseArchivePlanner
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.LocationBinding
import edu.swun.aci.signer.LocationBindingKind
import edu.swun.aci.signer.RoomRule
import edu.swun.aci.signer.RoomVerdictSource
import edu.swun.aci.signer.SemesterSchedule
import edu.swun.aci.signer.SignerConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「教学楼位置」页、课程三态和地图选点提示的投影（#162）。
 *
 * 断言打在 [projectBuildingLocationPage] / [courseRoomPresentation] / [mapPickerCopy]
 * 这些界面直接消费的出口上。把未匹配画回逐间「待定位」，或让手动绑定重新变成不可签，这里会红。
 */
class BuildingLocationPageTest {

    @Test
    fun `两段列表只收本学期用到的地点_未匹配在上_内置楼栋按楼去重且不可点`() {
        val schedule = SemesterSchedule(
            theorySchedule = listOf(
                CourseScheduleItem(kcm = "高数", jasmc = "BX-210"),
                CourseScheduleItem(kcm = "线代", jasmc = "BX-202"),
                CourseScheduleItem(kcm = "体育", jasmc = "体育馆"),
                CourseScheduleItem(kcm = "专业", jasmc = "TY-101"),
                CourseScheduleItem(kcm = "代码", jasmc = "ASLX1109"),
            ),
        )
        // 旧单间表里多出来的教室不在本学期课表中，不能再被平铺进这一页。
        val config = SignerConfig.builtIn().copy(
            rooms = listOf(RoomRule.Pending("QQ-999")),
        )
        val page = projectBuildingLocationPage(config.roomRegistry().scanSemesterLocations(schedule))

        assertTrue(page.showUnexpectedCard)
        assertTrue(page.showMatchedCard)
        assertEquals(listOf("ASLX1109", "TY-101", "体育馆"), page.unexpected.map { it.originalName })
        assertTrue(page.unexpected.all { it.tone == LocationRowTone.AMBER })
        assertTrue(page.unexpected.all { it.note.isEmpty() })
        assertEquals(1, page.matchedBuildings.size)
        val building = page.matchedBuildings.single()
        assertEquals("博学楼", building.buildingName)
        assertEquals(listOf("BX-210", "BX-202"), building.locations)
        assertEquals(2, building.courseCount)
        assertEquals("BX-210、BX-202 · 2 节", building.detail)
        assertFalse(building.clickable)
        assertFalse(page.unexpected.any { it.detail.contains("待定位") || it.note.contains("待定位") })
        assertFalse(building.detail.contains("待定位"))
        assertFalse(page.unexpected.any { it.originalName == "QQ-999" })
    }

    @Test
    fun `没有意外地点时上方卡片不出现_没有已匹配楼栋时下方卡片也不出现`() {
        val onlyBuiltIn = SemesterSchedule(
            theorySchedule = listOf(CourseScheduleItem(kcm = "高数", jasmc = "BS-241")),
        )
        val builtInPage = projectBuildingLocationPage(
            SignerConfig.builtIn().roomRegistry().scanSemesterLocations(onlyBuiltIn),
        )
        assertFalse(builtInPage.showUnexpectedCard)
        assertTrue(builtInPage.unexpected.isEmpty())
        assertTrue(builtInPage.showMatchedCard)
        assertEquals(listOf("博识楼"), builtInPage.matchedBuildings.map { it.buildingName })

        val onlyGym = SemesterSchedule(
            theorySchedule = listOf(CourseScheduleItem(kcm = "体育", jasmc = "体育馆")),
        )
        val gymPage = projectBuildingLocationPage(
            SignerConfig.builtIn().roomRegistry().scanSemesterLocations(onlyGym),
        )
        assertTrue(gymPage.showUnexpectedCard)
        assertEquals(LocationRowTone.AMBER, gymPage.unexpected.single().tone)
        assertFalse(gymPage.showMatchedCard)
        assertTrue(gymPage.matchedBuildings.isEmpty())

        assertFalse(projectBuildingLocationPage(null).showUnexpectedCard)
        assertFalse(projectBuildingLocationPage(null).showMatchedCard)
    }

    @Test
    fun `手动绑定用淡绿胶囊并写清粒度_同前缀教室跟着变成可改选`() {
        val schedule = SemesterSchedule(
            theorySchedule = listOf(
                CourseScheduleItem(kcm = "课1", jasmc = "TY-101"),
                CourseScheduleItem(kcm = "课2", jasmc = "TY-203"),
                CourseScheduleItem(kcm = "课3", jasmc = "体育馆"),
                CourseScheduleItem(kcm = "课4", jasmc = "ASLX1109"),
                CourseScheduleItem(kcm = "课5", jasmc = "BX-109"),
            ),
        )
        val config = SignerConfig.builtIn().copy(
            manualBindings = listOf(
                LocationBinding(
                    kind = LocationBindingKind.PREFIX,
                    key = "TY",
                    buildingName = "博才楼",
                    latitude = 30.5691,
                    longitude = 103.9615,
                ),
                LocationBinding(
                    kind = LocationBindingKind.EXACT_NAME,
                    key = "体育馆",
                    buildingName = "风雨球场",
                    latitude = 30.5685,
                    longitude = 103.9685,
                ),
                LocationBinding(
                    kind = LocationBindingKind.EXACT_NAME,
                    key = "ASLX1109",
                    buildingName = "博识楼",
                    latitude = 30.5684,
                    longitude = 103.9708,
                ),
            ),
        )
        val page = projectBuildingLocationPage(config.roomRegistry().scanSemesterLocations(schedule))
        assertEquals(listOf("ASLX1109", "TY-101", "TY-203", "体育馆"), page.unexpected.map { it.originalName })
        assertTrue(page.unexpected.all { it.tone == LocationRowTone.GREEN })
        assertEquals("仅原名 ASLX1109", page.unexpected.first { it.originalName == "ASLX1109" }.note)
        assertEquals("整栋前缀 TY", page.unexpected.first { it.originalName == "TY-101" }.note)
        assertEquals("整栋前缀 TY", page.unexpected.first { it.originalName == "TY-203" }.note)
        assertEquals("仅原名 体育馆", page.unexpected.first { it.originalName == "体育馆" }.note)
        assertTrue(page.unexpected.all { it.detail.contains(it.note) })
        assertEquals(listOf("博学楼"), page.matchedBuildings.map { it.buildingName })
        assertTrue(page.matchedBuildings.all { !it.clickable })
    }

    @Test
    fun `课程三态_内置楼栋可签且无选点_手动绑定可签可改_未匹配才是签不了`() {
        val cold = SignerConfig.builtIn()
        val builtIn = courseRoomPresentation(cold.roomRegistry().verdict("BX-210", allowFallback = false))
        assertEquals(CourseRoomKind.BUILT_IN, builtIn.kind)
        assertEquals("博学楼", builtIn.buildingName)
        assertTrue(builtIn.signable)
        assertNull(builtIn.pickButtonLabel)
        assertEquals("已自动匹配 · 博学楼", builtIn.statusText)
        assertEquals("", builtIn.bindingNote)
        assertFalse(builtIn.editable)
        // 旧的逐间确认标记仍是 false，但不能因此把内置楼栋画成待选点。
        assertFalse(cold.roomRegistry().isConfirmed("BX-210"))

        val alias = courseRoomPresentation(
            cold.roomRegistry().verdict("田径场（南区）", allowFallback = false),
        )
        assertEquals(CourseRoomKind.BUILT_IN, alias.kind)
        assertEquals("南区看台东", alias.buildingName)
        assertNull(alias.pickButtonLabel)

        val gym = courseRoomPresentation(cold.roomRegistry().verdict("体育馆", allowFallback = false))
        assertEquals(CourseRoomKind.UNMATCHED, gym.kind)
        assertFalse(gym.signable)
        assertEquals("去地图选点", gym.pickButtonLabel)
        assertEquals("仅原名 体育馆", gym.bindingNote)
        assertTrue(gym.editable)

        val tyOpen = courseRoomPresentation(cold.roomRegistry().verdict("TY-101", allowFallback = false))
        assertEquals(CourseRoomKind.UNMATCHED, tyOpen.kind)
        assertEquals("整栋前缀 TY", tyOpen.bindingNote)
        val tySteps = CourseArchivePlanner.progressTimeline(
            state = CourseArchivePlanner.TodayProgressState.BLOCKED,
            startMinutes = 625,
            endMinutes = 670,
            pollSeconds = 8,
            roomText = "TY-101",
            guardOn = true,
            bindingNote = tyOpen.bindingNote,
        )
        assertEquals("这个地点还没有绑定", tySteps[0].title)
        assertEquals("签到时教务系统要坐标，TY-101 还没有绑定，所以签不了。", tySteps[0].desc)
        assertEquals("点一次，整栋前缀 TY 的课以后都能签。", tySteps[1].desc)
        val gymSteps = CourseArchivePlanner.progressTimeline(
            state = CourseArchivePlanner.TodayProgressState.BLOCKED,
            startMinutes = 625,
            endMinutes = 670,
            pollSeconds = 8,
            roomText = "体育馆",
            guardOn = true,
            bindingNote = gym.bindingNote,
        )
        assertEquals("点一次，以后只记住「体育馆」这个原名。", gymSteps[1].desc)
        assertEquals(
            "签不上是因为这个地点还没有绑定，和网络、账号都无关。",
            coursePickFooter(CourseRoomKind.UNMATCHED),
        )
        assertEquals(
            "已记住的位置会用于这个地点以后的课。点错了可以再选一次。",
            coursePickFooter(CourseRoomKind.MANUAL_BOUND),
        )
        assertEquals("", coursePickFooter(CourseRoomKind.BUILT_IN))

        val code = courseRoomPresentation(cold.roomRegistry().verdict("ASLX1109", allowFallback = false))
        assertEquals(CourseRoomKind.UNMATCHED, code.kind)
        assertEquals("去地图选点", code.pickButtonLabel)
        assertEquals("仅原名 ASLX1109", code.bindingNote)

        val blank = courseRoomPresentation(cold.roomRegistry().verdict("  ", allowFallback = false))
        assertEquals(CourseRoomKind.UNMATCHED, blank.kind)
        assertFalse(blank.signable)
        assertNull(blank.pickButtonLabel)
        assertFalse(blank.editable)

        val gymBound = (
            applyPickedRoomPoint(cold, "体育馆", 30.5685, 103.9685, buildingName = "风雨球场")
                as ValidationOutcome.Valid
            ).value
        val manualGym = courseRoomPresentation(
            gymBound.roomRegistry().verdict("体育馆", allowFallback = false),
        )
        assertEquals(CourseRoomKind.MANUAL_BOUND, manualGym.kind)
        assertTrue(manualGym.signable)
        assertEquals("更换绑定", manualGym.pickButtonLabel)
        assertEquals("已手动绑定 · 风雨球场 · 仅原名 体育馆", manualGym.statusText)
        assertEquals("", manualGym.bindingNote)
        assertTrue(manualGym.editable)

        val tyBound = (applyPickedRoomPoint(cold, "TY-101", 30.5691, 103.9615) as ValidationOutcome.Valid).value
        val ty101 = courseRoomPresentation(tyBound.roomRegistry().verdict("TY-101", allowFallback = false))
        val ty203 = courseRoomPresentation(tyBound.roomRegistry().verdict("TY-203", allowFallback = false))
        assertEquals(CourseRoomKind.MANUAL_BOUND, ty101.kind)
        assertEquals(CourseRoomKind.MANUAL_BOUND, ty203.kind)
        assertTrue(ty101.signable)
        assertTrue(ty203.signable)
        assertEquals("更换绑定", ty101.pickButtonLabel)
        assertEquals("更换绑定", ty203.pickButtonLabel)
        assertTrue(ty203.statusText.contains("整栋前缀 TY"))
        val stillOpen = courseRoomPresentation(tyBound.roomRegistry().verdict("ASLX1109", allowFallback = false))
        assertEquals(CourseRoomKind.UNMATCHED, stillOpen.kind)
        assertFalse(stillOpen.signable)
    }

    @Test
    fun `旧未确认单间在课程态仍是一条未绑定的选点提示`() {
        // 旧教室表里的单间坐标未确认 -> RoomVerdict 来源是 ROOM_TABLE 且不给 suggestion，
        // 但课程态文案必须与改动前的 Unmatched 分支逐字一致（#206 行为冻结）。
        val config = SignerConfig.builtIn().copy(
            rooms = listOf(RoomRule.Configured(jasmc = "TY-101", latitude = 30.1, longitude = 103.1)),
        )
        val verdict = config.roomRegistry().verdict("TY-101", allowFallback = false)
        assertEquals(RoomVerdictSource.ROOM_TABLE, verdict.source)
        val presentation = courseRoomPresentation(verdict)
        assertEquals(CourseRoomKind.UNMATCHED, presentation.kind)
        assertFalse(presentation.signable)
        assertEquals("去地图选点", presentation.pickButtonLabel)
        assertEquals("整栋前缀 TY", presentation.bindingNote)
        assertEquals("", presentation.statusText)
        assertTrue(presentation.editable)
    }

    @Test
    fun `迁移来的EXACT_NAME绑定TY101仍写仅原名而不是整栋前缀`() {
        // v6->v7 的 migrateConfirmedRoomsToManualBindings 会把已确认的旧单间写成
        // EXACT_NAME / 规范化原名，key 完全可能是 "TY-101"。位置页必须读判定自带的
        // 规则，按名字形状重猜会错误放大成「整栋前缀 TY」，违反 #203 的行为冻结。
        val config = SignerConfig.builtIn().copy(
            manualBindings = listOf(
                LocationBinding(
                    kind = LocationBindingKind.EXACT_NAME,
                    key = "TY-101",
                    buildingName = "博才楼",
                    latitude = 30.5691,
                    longitude = 103.9615,
                ),
            ),
        )
        val verdict = config.roomRegistry().verdict("TY-101", allowFallback = false)
        assertEquals(RoomVerdictSource.MANUAL_BINDING, verdict.source)
        assertEquals(LocationBindingKind.EXACT_NAME, verdict.binding?.kind)
        assertEquals("TY-101", verdict.binding?.key)

        val presentation = courseRoomPresentation(verdict)
        assertEquals(CourseRoomKind.MANUAL_BOUND, presentation.kind)
        assertEquals("已手动绑定 · 博才楼 · 仅原名 TY-101", presentation.statusText)
        assertFalse("不得把迁移来的仅原名绑定放大成整栋前缀", presentation.statusText.contains("整栋前缀"))
    }

    @Test
    fun `地图提示写出绑定粒度_初始坐标只取手动绑定不取旧单间表`() {
        val ty = mapPickerCopy("TY-101")
        assertTrue(ty.title.contains("TY-101"))
        assertTrue(ty.title.contains("整栋前缀 TY"))
        assertTrue(ty.hint.contains("本次会记住整栋前缀 TY"))

        val spaced = mapPickerCopy("ty 203")
        assertTrue(spaced.hint.contains("本次会记住整栋前缀 TY"))

        val gym = mapPickerCopy("体育馆")
        assertTrue(gym.title.contains("仅原名 体育馆"))
        assertTrue(gym.hint.contains("本次只记住原名 体育馆"))

        val code = mapPickerCopy("ASLX1109")
        assertTrue(code.title.contains("仅原名 ASLX1109"))
        assertTrue(code.hint.contains("本次只记住原名 ASLX1109"))

        val lower = mapPickerCopy("aslx1109")
        assertTrue(lower.hint.contains("本次只记住原名 ASLX1109"))

        val config = SignerConfig.builtIn().copy(
            rooms = listOf(
                RoomRule.Configured(jasmc = "体育馆", latitude = 1.0, longitude = 2.0, accuracy = 30),
                RoomRule.Configured(jasmc = "BX-210", latitude = 9.0, longitude = 8.0, accuracy = 30),
            ),
            manualBindings = listOf(
                LocationBinding(
                    kind = LocationBindingKind.EXACT_NAME,
                    key = "体育馆",
                    buildingName = "风雨球场",
                    latitude = 30.11,
                    longitude = 103.22,
                    accuracy = 15,
                ),
            ),
        )
        val initial = mapPickerInitial(config, " 体育馆 ")
        assertEquals(30.11, initial!!.latitude, 0.0)
        assertEquals(103.22, initial.longitude, 0.0)
        assertEquals(15, initial.accuracy)
        assertNull("内置楼栋即使单间表里有旧坐标也不预选", mapPickerInitial(config, "BX-210"))
        assertNull(mapPickerInitial(config, "TY-101"))
        assertNull(mapPickerInitial(SignerConfig.builtIn(), "体育馆"))
    }
}
