package edu.swun.aci.app.ui.app

import edu.swun.aci.signer.InsightMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class InsightSceneTimingTest {
    @Test fun staggerHasRealIntermediateStatesAndCompletesWithinHalfASecond() {
        val early = InsightMotion.periodDonut
        val late = InsightMotion.tuitionRow(6).second
        assertTrue(InsightSceneTiming.DurationMs in 1..500)
        assertEquals(0f, InsightSceneTiming.linearProgress(0f, early), 0f)
        assertTrue(InsightSceneTiming.linearProgress(.25f, early) in .01f.. .99f)
        assertEquals(0f, InsightSceneTiming.linearProgress(.25f, late), 0f)
        assertEquals(1f, InsightSceneTiming.linearProgress(.75f, early), 0f)
        assertTrue(InsightSceneTiming.linearProgress(.75f, late) in .01f.. .99f)
        assertEquals(1f, InsightSceneTiming.linearProgress(1f, late), 0f)
    }

    @Test fun everyDayMovesForwardWithoutOvershootingOrMissingAnEndpoint() {
        val beats = (0..6).flatMap {
            listOf(InsightMotion.tuitionRow(it).second, InsightMotion.prisonCalendarCell(it),
                InsightMotion.densityBar(it), InsightMotion.freeTimelineRow(it))
        } + listOf(InsightMotion.typeGold, InsightMotion.healthRing)
        for (beat in beats) {
            val samples = (-5..105).map { InsightSceneTiming.linearProgress(it / 100f, beat) }
            assertEquals(0f, samples.first(), 0f)
            assertEquals(1f, samples.last(), 0f)
            assertTrue("no halfway sample: $beat", samples.any { it in .01f.. .99f })
            assertTrue(samples.all { it in 0f..1f } && samples.zipWithNext().all { (a, b) -> a <= b })
        }
    }
}
