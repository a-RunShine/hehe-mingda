package edu.swun.aci.app.ui.seat

import android.graphics.Bitmap
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import edu.swun.aci.seat.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate

/** No network, preferences or desk. Tests supply every seat's fictional offer in memory. */
@RunWith(AndroidJUnit4::class)
class SeatAtlasInteractionTest {
    @get:Rule val ui = createComposeRule()
    private val area = SeatAreas.SOUTHB_AREA

    @Test fun fullMapToZoomAndBackAndLocatedSeatNeverTriggerBooking() {
        val key = SeatKey(area.roomId,"399")
        val focus = mutableStateOf<SeatKey?>(null)
        val kinds = area.points.mapIndexedNotNull { i,p ->
            val kind = when (i % 17) { 0 -> TodayCandidateKind.PARTIAL; 1 -> TodayCandidateKind.LATER
                in 7..12 -> TodayCandidateKind.FULL; else -> null }
            kind?.let { SeatKey(area.roomId,p.seatNum) to it }
        }.toMap()
        val selections = mutableListOf<SeatKey>()
        ui.setContent {
            SeatMapView(area,SeatMapMode.TODAY,emptyMap(),kinds,focus.value,if (focus.value == null) 0 else 1,
                onSeatTap = { selections.add(it) }, modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding(),
                todayAreaEvaluated = true, todayMapCaption = "模拟时段")
        }
        ui.onNodeWithText("不可用").assertIsDisplayed()
        ui.onNode(hasStateDescription("地图缩放 100%")).assertIsDisplayed()
        capture("atlas-overview")
        ui.onNodeWithContentDescription("放大地图").performClick()
        ui.onNode(hasStateDescription("地图缩放 180%")).assertExists()
        ui.onNodeWithContentDescription("重置视图").performClick()
        ui.onNode(hasStateDescription("地图缩放 100%")).assertExists()
        ui.runOnIdle { focus.value = key }
        val map = ui.onNodeWithContentDescription("已定位 399 号。",substring = true)
        ui.onNode(hasStateDescription("地图缩放 100%")).assertDoesNotExist()
        capture("atlas-located")
        val point = area.pointsBySeat.getValue("399")
        val density = ui.density.density
        map.performTouchInput {
            val g = SeatAtlasGeometry(area, width.toFloat(), height.toFloat(), density)
            val c = g.centerOn(point.x,point.y,g.detailScale)
            click(Offset(g.project(c, point).x,g.project(c, point).y))
        }
        // A single tap is disambiguated from a double tap before onSeatTap fires.
        ui.waitUntil(3_000) { selections.size == 1 }
        ui.runOnIdle { assertEquals(listOf(key),selections) }
        // TalkBack invokes this action; performClick() would touch the *canvas center* instead.
        map.performSemanticsAction(SemanticsActions.OnClick)
        ui.runOnIdle { assertEquals(listOf(key,key),selections) }
        ui.onNodeWithContentDescription("重置视图").performClick()
        ui.onNode(hasStateDescription("地图缩放 100%")).assertExists()
        map.assertIsDisplayed()
    }

    @Test fun aTouchDuringLensTravelAndAfterDockResizeSelectsTheActuallyCenteredSeat() {
        val cx = (area.minX + area.maxX) / 2f
        val cy = (area.minY + area.maxY) / 2f
        val centerSeat = area.points.minBy { (it.x - cx) * (it.x - cx) + (it.y - cy) * (it.y - cy) }
        val key = SeatKey(area.roomId, centerSeat.seatNum)
        val compact = mutableStateOf(false)
        val selections = mutableListOf<SeatKey>()
        ui.setContent {
            SeatMapView(area, SeatMapMode.TODAY, emptyMap(), emptyMap(), key, 1, { selections.add(it) },
                modifier = Modifier.fillMaxWidth().height(if (compact.value) 230.dp else 310.dp))
        }
        val map = ui.onNodeWithContentDescription("已定位 ${key.seatNum} 号。", substring = true)
        ui.waitForIdle()
        val d = ui.density.density
        val bounds = map.fetchSemanticsNode().boundsInRoot
        val g = SeatAtlasGeometry(area, bounds.width, bounds.height, d)
        val close = g.centerOn(centerSeat.x, centerSeat.y, g.detailScale)
        assertEquals("fixture must be centered", centerSeat.x, close.x, .01f)
        assertEquals("fixture must be centered", centerSeat.y, close.y, .01f)
        ui.mainClock.autoAdvance = false
        ui.onNodeWithContentDescription("放大地图").performSemanticsAction(SemanticsActions.OnClick)
        ui.mainClock.advanceTimeBy(64)
        map.performTouchInput { click(center) }
        ui.mainClock.advanceTimeBy(600)
        ui.mainClock.autoAdvance = true
        ui.waitUntil(3_000) { selections.size == 1 }
        ui.runOnIdle { compact.value = true }
        map.performTouchInput { click(center) }
        ui.waitUntil(3_000) { selections.size == 2 }
        ui.runOnIdle { assertEquals(listOf(key, key), selections) }
    }

    @Test fun growingTheActionDockDoesNotLoseAnUnfocusedMapZoom() {
        val compact = mutableStateOf(false)
        val taps = mutableListOf<SeatKey>()
        ui.setContent {
            SeatMapView(area, SeatMapMode.TODAY, emptyMap(), emptyMap(), null, 0, { taps.add(it) },
                modifier = Modifier.fillMaxWidth().height(if (compact.value) 240.dp else 315.dp))
        }
        ui.onNode(hasStateDescription("地图缩放 100%")).assertExists()
        ui.onNodeWithContentDescription("放大地图").performClick()
        ui.onNode(hasStateDescription("地图缩放 180%")).assertExists()
        ui.runOnIdle { compact.value = true }
        ui.onNode(hasStateDescription("地图缩放 100%")).assertDoesNotExist()
        ui.onNodeWithContentDescription("重置视图").performClick()
        ui.onNode(hasStateDescription("地图缩放 100%")).assertExists()
        ui.runOnIdle { assertTrue(taps.isEmpty()) }
    }

    @Test fun corridorDetailsStayPickableAndUnknownMapDoesNotAdvertiseStaleAvailability() {
        val active = mutableStateOf(SeatAreas.BRIDGE_AREA)
        val focus = mutableStateOf<SeatKey?>(null)
        val tick = mutableStateOf(0)
        val bridgeSeat = active.value.points.first()
        val bridgeKey = SeatKey(active.value.roomId, bridgeSeat.seatNum)
        val picked = mutableListOf<SeatKey>()
        ui.setContent {
            SeatMapView(active.value, SeatMapMode.TODAY, emptyMap(), mapOf(bridgeKey to TodayCandidateKind.FULL),
                focus.value, tick.value, { picked.add(it) }, modifier = Modifier.fillMaxWidth().height(350.dp),
                todayAreaEvaluated = false)
        }
        ui.onNodeWithText("未核实").assertIsDisplayed()
        ui.onNodeWithText("全程").assertDoesNotExist()
        ui.runOnIdle { focus.value = bridgeKey; tick.value++ }
        val map = ui.onNodeWithContentDescription("已定位 ${bridgeKey.seatNum} 号。未核实。", substring = true)
        map.assertIsDisplayed()
        val density = ui.density.density
        map.performTouchInput {
            val g = SeatAtlasGeometry(SeatAreas.BRIDGE_AREA, width.toFloat(), height.toFloat(), density)
            val c = g.centerOn(bridgeSeat.x, bridgeSeat.y, g.detailScale)
            val point = g.project(c, bridgeSeat)
            click(Offset(point.x, point.y))
        }
        ui.waitUntil(3_000) { picked.size == 1 }
        ui.onNodeWithContentDescription("重置视图").performClick()
        ui.onNode(hasStateDescription("地图缩放 100%")).assertExists()
        ui.runOnIdle { active.value = SeatAreas.SOUTHB_AREA }
        map.assertDoesNotExist()
        ui.onNodeWithContentDescription("${SeatAreas.SOUTHB_AREA.shortName}座位图", substring = true).assertIsDisplayed()
        ui.onNodeWithText("未核实").assertIsDisplayed()
        for (name in listOf("重置视图", "放大地图", "缩小地图")) {
            val bounds = ui.onNodeWithContentDescription(name).getUnclippedBoundsInRoot()
            assertTrue("$name touch area: $bounds", bounds.right - bounds.left >= 48.dp && bounds.bottom - bounds.top >= 48.dp)
        }
        ui.runOnIdle { assertEquals(listOf(bridgeKey), picked) }
    }

    @Test fun tomorrowMapAccessibilityInspectsRatherThanPromisingAnAutomaticSaveOrRemoval() {
        val key = SeatKey(area.roomId, area.points.first().seatNum)
        val focused = mutableStateOf(key)
        val ranks = mutableStateOf(emptyMap<SeatKey, Int>())
        val inspected = mutableListOf<SeatKey>()
        ui.setContent {
            SeatMapView(area, SeatMapMode.TOMORROW, ranks.value, emptyMap(), focused.value, 1,
                onSeatTap = { inspected.add(it) }, modifier = Modifier.fillMaxWidth().height(350.dp))
        }
        val map = ui.onNodeWithContentDescription("已定位 ${key.seatNum} 号。", substring = true)
        assertEquals("查看定位座位", map.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        map.performSemanticsAction(SemanticsActions.OnClick)
        ui.runOnIdle { ranks.value = mapOf(key to 1) }
        assertEquals("查看定位座位", map.fetchSemanticsNode().config[SemanticsActions.OnClick].label)
        map.performSemanticsAction(SemanticsActions.OnClick)
        ui.runOnIdle { assertEquals(listOf(key, key), inspected) }
    }

    @Test fun toolbarLooksUpThroughItsOwnerWithoutSelectingOrBooking() {
        val number = mutableStateOf("")
        var changes = 0
        val lookups = mutableListOf<String>()
        ui.setContent {
            SeatMapToolbar(area, number.value, { number.value = it }, { changes++ }, { lookups.add(number.value) })
        }
        val input = ui.onNode(hasSetTextAction())
        input.performTextInput("23")
        ui.onNodeWithContentDescription("定位座位").performClick()
        input.performTextReplacement("1")
        input.performImeAction()
        ui.onNodeWithContentDescription("地图区域，${area.shortName}").performClick()
        ui.runOnIdle { assertEquals(1, changes); assertEquals(listOf("23", "1"), lookups) }
    }

    @Test fun alternativesAcrossAreasKeepTheExactSeatKey() {
        val date = LocalDate.of(2027,1,7)
        fun offer(a: SeatArea, n: String): TodaySeatCandidate {
            val k = SeatKey(a.roomId,n)
            return TodaySeatCandidate(k,TodayCandidateKind.FULL,600,840,
                listOf(ReservationSegment(date,a.room,n,600,840)),emptyList(),false,0)
        }
        val offers = (1..16).map { offer(area,it.toString().padStart(3,'0')) } +
            listOf(offer(SeatAreas.GARDEN_AREA,"002"))
        val r = TodaySearchResult(date,StudyPeriod(600,840),600,offers,emptyList(),emptyList(),
            emptyList(),SeatAreas.ALL.map { it.id },0,4)
        var chosen: TodaySeatCandidate? = null
        ui.setContent { Column(Modifier.fillMaxSize().statusBarsPadding().verticalScroll(rememberScrollState())
            .padding(16.dp)) { TodayRecommendations(r,onLocate = {},onReview = { chosen = it }) } }
        ui.onNodeWithText("002").assertDoesNotExist()
        ui.onNodeWithText("同一时段另有 16 席").performClick()
        ui.onNodeWithText("008").assertDoesNotExist()
        ui.onNodeWithText(SeatAreas.GARDEN_AREA.shortName).performClick()
        ui.onNodeWithText("002").performClick()
        ui.runOnIdle { assertEquals(SeatKey(SeatAreas.GARDEN_AREA.roomId,"002"),chosen?.key) }
    }

    private fun capture(name: String) {
        ui.waitForIdle()
        val bmp = ui.onRoot().captureToImage().asAndroidBitmap()
        val where = File(InstrumentationRegistry.getInstrumentation().targetContext.filesDir,"seat-ux-qa").apply { mkdirs() }
        File(where,"$name.png").outputStream().use { assertTrue(bmp.compress(Bitmap.CompressFormat.PNG,100,it)) }
    }
}
