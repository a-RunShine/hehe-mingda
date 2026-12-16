package edu.swun.aci.app.ui.app

import edu.swun.aci.signer.SignerConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 「自动值守」子页投影与即时生效（Spec #41）。
 *
 * 断言正式版只留 4 个开关、节奏参数仅调试包可见、隐藏项沿用旧值、
 * 开关拨动只改一个字段（注入假配置，不依赖「保存按钮」）。
 */
class AutoGuardConfigTest {

    private fun cfg(): SignerConfig = SignerConfig(
        acceptTypes = setOf("GENERAL", "NUMBER", "SCAN"),
        onlyClass = true,
        silentWhenNoClass = true,
        notifyOnResult = true,
        pollIntervalMillis = 8_000L,
        pollJitterMillis = 3_000L,
        morningSyncLocalTime = "07:30",
        wakeLeadMinutes = 5,
    )

    @Test
    fun `正式版只保留四个开关且顺序固定`() {
        assertEquals(
            listOf(
                AutoGuardSwitch.DUTY,
                AutoGuardSwitch.NOTIFY_ON_RESULT,
                AutoGuardSwitch.ACCEPT_NUMBER,
                AutoGuardSwitch.ACCEPT_SCAN,
            ),
            AutoGuardProjector.switches(debugBuild = false),
        )
        assertEquals(4, AutoGuardProjector.switches(debugBuild = false).size)
    }

    @Test
    fun `节奏参数在正式包不可见_仅调试包可见`() {
        assertEquals(emptyList<AutoGuardRhythm>(), AutoGuardProjector.rhythmParams(debugBuild = false))
        assertEquals(
            listOf(
                AutoGuardRhythm.POLL_INTERVAL,
                AutoGuardRhythm.POLL_JITTER,
                AutoGuardRhythm.MORNING_SYNC,
                AutoGuardRhythm.WAKE_LEAD,
            ),
            AutoGuardProjector.rhythmParams(debugBuild = true),
        )
        assertEquals(4, AutoGuardProjector.visibility(debugBuild = true).rhythmParams.size)
        assertEquals(0, AutoGuardProjector.visibility(debugBuild = false).rhythmParams.size)
    }

    @Test
    fun `只在有课时运行与无课时静默收为合理默认值`() {
        assertEquals(true, AutoGuardProjector.ONLY_CLASS_DEFAULT)
        assertEquals(true, AutoGuardProjector.SILENT_WHEN_NO_CLASS_DEFAULT)
        // 读回旧值：隐藏项仍按配置里的旧值生效。
        val old = cfg().copy(onlyClass = false, silentWhenNoClass = false)
        val kept = AutoGuardConfigEditor.withHiddenDefaults(old)
        assertFalse(kept.onlyClass)
        assertFalse(kept.silentWhenNoClass)
    }

    @Test
    fun `总开关拨动只改 dutyEnabled`() {
        val next = AutoGuardConfigEditor.applyToggle(cfg(), AutoGuardSwitch.DUTY, true)
        assertTrue(next.dutyEnabled)
        // 其余字段原样保留。
        assertEquals(cfg().acceptTypes, next.acceptTypes)
        assertEquals(cfg().pollIntervalMillis, next.pollIntervalMillis)
        assertEquals(cfg().onlyClass, next.onlyClass)
    }

    @Test
    fun `签上后通知我拨动只改 notifyOnResult`() {
        val next = AutoGuardConfigEditor.applyToggle(cfg(), AutoGuardSwitch.NOTIFY_ON_RESULT, false)
        assertFalse(next.notifyOnResult)
        assertEquals(cfg().acceptTypes, next.acceptTypes)
    }

    @Test
    fun `签到方式开关拨动只增删对应方式的 acceptTypes`() {
        val noNumber = AutoGuardConfigEditor.applyToggle(cfg(), AutoGuardSwitch.ACCEPT_NUMBER, false)
        assertEquals(setOf("GENERAL", "SCAN"), noNumber.acceptTypes)
        assertFalse(noNumber.accepts("NUMBER"))
        assertTrue(noNumber.accepts("SCAN"))

        val noScan = AutoGuardConfigEditor.applyToggle(cfg(), AutoGuardSwitch.ACCEPT_SCAN, false)
        assertEquals(setOf("GENERAL", "NUMBER"), noScan.acceptTypes)
        assertFalse(noScan.accepts("SCAN"))

        val bothBack = AutoGuardConfigEditor.applyToggle(noNumber, AutoGuardSwitch.ACCEPT_SCAN, false)
        assertEquals(setOf("GENERAL"), bothBack.acceptTypes)
    }

    @Test
    fun `两种签到方式全关时给一句直白提示_未全关时没有提示`() {
        val bothOff = cfg().copy(acceptTypes = setOf("GENERAL"))
        val hint = AutoGuardProjector.allMethodsOffHint(bothOff)
        assertTrue(hint != null && hint.contains("不会自动签任何一种签到"))
        assertNull(AutoGuardProjector.allMethodsOffHint(cfg()))
        assertNull(AutoGuardProjector.allMethodsOffHint(cfg().copy(acceptTypes = setOf("NUMBER"))))
    }

    @Test
    fun `调试包改节奏参数立即落到对应字段_坏输入原样保留`() {
        val interval = AutoGuardConfigEditor.applyRhythm(cfg(), AutoGuardRhythm.POLL_INTERVAL, "15000")
        assertEquals(15_000L, interval.pollIntervalMillis)
        val jitter = AutoGuardConfigEditor.applyRhythm(cfg(), AutoGuardRhythm.POLL_JITTER, "5000")
        assertEquals(5_000L, jitter.pollJitterMillis)
        val morning = AutoGuardConfigEditor.applyRhythm(cfg(), AutoGuardRhythm.MORNING_SYNC, "06:30")
        assertEquals("06:30", morning.morningSyncLocalTime)
        val lead = AutoGuardConfigEditor.applyRhythm(cfg(), AutoGuardRhythm.WAKE_LEAD, "10")
        assertEquals(10, lead.wakeLeadMinutes)

        // 非法值不写盘：原配置原样返回。
        assertEquals(cfg(), AutoGuardConfigEditor.applyRhythm(cfg(), AutoGuardRhythm.POLL_INTERVAL, "200"))
        assertEquals(cfg(), AutoGuardConfigEditor.applyRhythm(cfg(), AutoGuardRhythm.MORNING_SYNC, "25:99"))
    }

    @Test
    fun `四个开关的标题与副标题都是白话且不再出现原型文案`() {
        val forbidden = listOf("原型", "GENERAL", "先锋版", "今日控制", "探活", "轮询")
        for (toggle in AutoGuardSwitch.entries) {
            for (bad in forbidden) {
                assertFalse("${toggle.title} 仍含 $bad", toggle.title.contains(bad))
                assertFalse("${toggle.subtitle} 仍含 $bad", toggle.subtitle.contains(bad))
            }
            assertTrue(toggle.title.isNotBlank() && toggle.subtitle.isNotBlank())
        }
        assertEquals("自动值守", AutoGuardSwitch.DUTY.title)
        assertEquals("签上后通知我", AutoGuardSwitch.NOTIFY_ON_RESULT.title)
        assertEquals("四位数字签到", AutoGuardSwitch.ACCEPT_NUMBER.title)
        assertEquals("扫码签到", AutoGuardSwitch.ACCEPT_SCAN.title)
    }
}
