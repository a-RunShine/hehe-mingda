package edu.swun.aci.app.update

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 15 分钟节流、7 天冷却与版本比较的边界。
 *
 * 每条断言都同时覆盖正反两侧（due / not due、snoozed / not snoozed），
 * 所以实现「永远返回 false」或「永远返回 true」都会红。
 */
class UpdateCheckPolicyTest {

    @Test
    fun newerIsStrictlyGreaterVersionCode() {
        assertTrue(UpdateCheckPolicy.isNewer(remoteVersionCode = 6, currentVersionCode = 5))
        assertFalse(UpdateCheckPolicy.isNewer(remoteVersionCode = 5, currentVersionCode = 5))
        assertFalse(UpdateCheckPolicy.isNewer(remoteVersionCode = 4, currentVersionCode = 5))
    }

    @Test
    fun coldStartIsDueAfterCheckInterval() {
        val now = 10_000_000_000L
        val interval = 15L * 60L * 1000L
        assertTrue(UpdateCheckPolicy.isColdStartDue(now, lastCheckAtMillis = null))
        assertFalse(UpdateCheckPolicy.isColdStartDue(now, now - 1))
        assertFalse(UpdateCheckPolicy.isColdStartDue(now, now - interval + 1))
        assertTrue(UpdateCheckPolicy.isColdStartDue(now, now - interval))
        assertTrue(UpdateCheckPolicy.isColdStartDue(now, now - interval - 1))
    }

    @Test
    fun snoozeOnlyAppliesToSameVersionWithinSevenDays() {
        val now = 10_000_000_000L
        val interval = 7L * 24L * 60L * 60L * 1000L
        assertFalse(UpdateCheckPolicy.isSnoozed(now, 7, null, null))
        assertFalse(UpdateCheckPolicy.isSnoozed(now, 7, 7, null))
        assertFalse(UpdateCheckPolicy.isSnoozed(now, 8, 7, now - 1))
        assertTrue(UpdateCheckPolicy.isSnoozed(now, 7, 7, now - 1))
        assertTrue(UpdateCheckPolicy.isSnoozed(now, 7, 7, now - 2L * 60L * 60L * 1000L))
        assertTrue(UpdateCheckPolicy.isSnoozed(now, 7, 7, now - interval + 1))
        assertFalse(UpdateCheckPolicy.isSnoozed(now, 7, 7, now - interval))
    }
}
