package edu.swun.aci.app.ui.app.motion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SharedMotionSettingTest {
    @Test fun existingSurfacesReactWithoutRestartAndNewSurfacesNeverFlashAStaleFrame() {
        var reduced = false
        var notify: (() -> Unit)? = null
        var starts = 0
        var stops = 0
        val setting = SharedMotionSetting(
            read = { reduced },
            observe = { change ->
                starts++
                notify = change
                val stop = { stops++; notify = null }
                stop
            },
        )
        assertFalse(setting.current())
        val first = mutableListOf<Boolean>()
        val second = mutableListOf<Boolean>()
        val closeFirst = setting.subscribe { first += it }
        val closeSecond = setting.subscribe { second += it }
        assertEquals(1, starts)
        reduced = true
        checkNotNull(notify)()
        checkNotNull(notify)()
        assertEquals(listOf(false, true), first)
        assertEquals(first, second)
        assertTrue(setting.current())
        closeFirst()
        assertEquals(0, stops)
        reduced = false
        checkNotNull(notify)()
        assertEquals(listOf(false, true), first)
        assertEquals(listOf(false, true, false), second)
        closeSecond()
        assertEquals(1, stops)
        assertEquals(null, notify)
        reduced = true  // OS changes while no screen is mounted.
        assertTrue(setting.current())
        val resumed = mutableListOf<Boolean>()
        val close = setting.subscribe { resumed += it }
        assertEquals(listOf(true), resumed)
        assertEquals(2, starts)
        close()
        assertEquals(2, stops)
    }
}
