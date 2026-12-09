package edu.swun.aci.signer

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 只读 POST `schedule/querySchedule` 的解释器。
 *
 * 真机背景：全屏教务页把顶部学期蓝条与底部 3 个 Tab 都渲出来了（两个 GET 都通），
 * 中间却空白，而当天确实有课。两个 GET 证明不了 POST + JSON 请求体这条链路，
 * 所以这一关要能回答三件事：发不发得出去（上下文齐没齐）、服务端怎么答、
 * 本周课表到底几条 —— 而且**一个身份字段都不能带出来**。
 */
class ScheduleQueryProbeTest {

    private val fakeName = "测试甲同学"
    private val fakeId = "2024" + "76543210"

    private fun segment(status: Int, json: Map<String, Any?>?) =
        mapOf("status" to status, "json" to json, "raw" to null, "exc" to null)

    private fun calEnvelope(data: Map<String, Any?>) = mapOf<String, Any?>(
        PageProbeScript.SEGMENT_USER to segment(
            200,
            mapOf("code" to 200, "data" to mapOf("usertype" to "1", "xh" to fakeId)),
        ),
        PageProbeScript.SEGMENT_CAL to segment(200, mapOf("code" to 200, "data" to data)),
    )

    private fun qsEnvelope(status: Int, data: Any?, code: Int = 200) = mapOf<String, Any?>(
        PageProbeScript.SEGMENT_SCHEDULE to segment(
            status,
            if (data == null) mapOf("code" to code) else mapOf("code" to code, "data" to data),
        ),
    )

    @Test
    @DisplayName("上下文取 xnxqdm + todayWeekNum（与 cloud/login.py:338-341 同口径）")
    fun contextFromCal() {
        val context = ScheduleQueryProbe.contextOf(
            calEnvelope(mapOf("xnxqdm" to "2026-2027-1", "todayWeekNum" to 13)),
        )
        assertEquals("2026-2027-1", context.term)
        assertEquals(13, context.week)
        assertTrue(context.ready, "学期与周次都齐了却判成不可发")
        assertTrue(context.label.contains("2026-2027-1"), context.label)
        assertTrue(context.label.contains("13"), context.label)
    }

    @Test
    @DisplayName("todayWeekNum 缺失时退化读 dqzc / zc；仍拿不到就是 null，绝不回退第 1 周")
    fun weekFallbacksNeverInventAWeek() {
        assertEquals(9, ScheduleQueryProbe.contextOf(
            calEnvelope(mapOf("xnxqdm" to "2026-2027-1", "dqzc" to "9")),
        ).week)
        assertEquals(4, ScheduleQueryProbe.contextOf(
            calEnvelope(mapOf("xnxqdm" to "2026-2027-1", "zc" to 4)),
        ).week)
        val unknown = ScheduleQueryProbe.contextOf(calEnvelope(mapOf("xnxqdm" to "2026-2027-1")))
        assertNull(unknown.week, "拿不到周次却编了一个值出来：会让「查不到」显示成「本周没课」")
        assertFalse(unknown.ready)
    }

    @Test
    @DisplayName("周次 0 / 负数一律当没拿到（真机响应里出现过 0）")
    fun zeroWeekIsNotAWeek() {
        for (bad in listOf(0, -1, "0")) {
            val context = ScheduleQueryProbe.contextOf(
                calEnvelope(mapOf("xnxqdm" to "2026-2027-1", "todayWeekNum" to bad)),
            )
            assertNull(context.week, "todayWeekNum=$bad 被当成了有效周次")
            assertFalse(context.ready)
        }
    }

    @Test
    @DisplayName("缺 term 也不能发：只有周次不算齐")
    fun missingTermIsNotReady() {
        val context = ScheduleQueryProbe.contextOf(calEnvelope(mapOf("todayWeekNum" to 13)))
        assertNull(context.term)
        assertFalse(context.ready)
    }

    @Test
    @DisplayName("cal 段缺失时上下文为空（不抛异常、不猜）")
    fun missingCalYieldsEmptyContext() {
        val context = ScheduleQueryProbe.contextOf(mapOf<String, Any?>())
        assertNull(context.week)
        assertNull(context.term)
        assertFalse(context.ready)
    }

    @Test
    @DisplayName("正常回传：数 theorySchedule + changeSchedule，一行里带学期/周次/条数")
    fun countsBothScheduleLists() {
        val context = ScheduleQueryProbe.Context("2026-2027-1", 13)
        val outcome = ScheduleQueryProbe.evaluate(
            qsEnvelope(
                200,
                mapOf(
                    "theorySchedule" to listOf(mapOf("kcmc" to "高等数学"), mapOf("kcmc" to "大学英语")),
                    "changeSchedule" to listOf(mapOf("kcmc" to "调课")),
                ),
            ),
            context,
        )
        assertEquals(HealthState.OK, outcome.state, outcome.detail)
        assertTrue(outcome.line.contains("2026-2027-1"), outcome.line)
        assertTrue(outcome.line.contains("第13周"), outcome.line)
        assertTrue(outcome.line.contains("3 条"), "条数没算对：" + outcome.line)
        assertTrue(outcome.line.contains("理论 2"), outcome.line)
        assertTrue(outcome.line.contains("调课 1"), outcome.line)
    }

    @Test
    @DisplayName("课表为空也要显式说 0 条，而不是空白/静默")
    fun emptyScheduleIsExplicitZero() {
        val outcome = ScheduleQueryProbe.evaluate(
            qsEnvelope(200, mapOf("theorySchedule" to emptyList<Any>(), "changeSchedule" to emptyList<Any>())),
            ScheduleQueryProbe.Context("2026-2027-1", 13),
        )
        assertEquals(HealthState.OK, outcome.state)
        assertTrue(outcome.line.contains("0 条"), outcome.line)
    }

    @Test
    @DisplayName("qs 段缺失 -> api_error，且点名缺的是哪一段")
    fun missingSegmentIsExplicitError() {
        val outcome = ScheduleQueryProbe.evaluate(
            mapOf<String, Any?>(),
            ScheduleQueryProbe.Context("2026-2027-1", 13),
        )
        assertEquals(HealthState.API_ERROR, outcome.state)
        assertTrue(outcome.detail.contains("qs"), outcome.detail)
    }

    @Test
    @DisplayName("412 在课表探针上仍按 rushi_blocked 分类（与 GET 同一份分类器）")
    fun rushiBlockedIsClassifiedTheSameWay() {
        val outcome = ScheduleQueryProbe.evaluate(
            qsEnvelope(412, null),
            ScheduleQueryProbe.Context("2026-2027-1", 13),
        )
        assertEquals(HealthState.RUSHI_BLOCKED, outcome.state)
        assertTrue(outcome.line.contains("rushi_blocked"), outcome.line)
    }

    @Test
    @DisplayName("data 不是对象 -> api_error（今天有课却空白时最常见的形态之一）")
    fun nonObjectDataIsApiError() {
        val outcome = ScheduleQueryProbe.evaluate(
            qsEnvelope(200, listOf("不是对象")),
            ScheduleQueryProbe.Context("2026-2027-1", 13),
        )
        assertEquals(HealthState.API_ERROR, outcome.state)
        assertTrue(outcome.line.contains("api_error"), outcome.line)
    }

    @Test
    @DisplayName("上下文的 label 会脱敏：放进学号也不会漏到诊断条上")
    fun labelIsScrubbed() {
        val dirty = ScheduleQueryProbe.Context("2026-2027-1", 13)
        val evidence = ScheduleQueryProbe.evaluate(
            qsEnvelope(
                200,
                mapOf(
                    "theorySchedule" to listOf(mapOf("kcmc" to "课", "xm" to fakeName, "xh" to fakeId)),
                    "changeSchedule" to emptyList<Any>(),
                ),
            ),
            dirty,
        )
        assertFalse(evidence.line.contains(fakeName), "诊断行泄露了姓名：" + evidence.line)
        assertFalse(evidence.line.contains(fakeId), "诊断行泄露了学号：" + evidence.line)
    }

    @Test
    @DisplayName("上下文没齐时是显式 skipped，不发请求也不冒充「本周没课」")
    fun skippedSpeaksPlainly() {
        val outcome = ScheduleQueryProbe.skipped(ScheduleQueryProbe.Context(null, 13))
        assertEquals(HealthState.API_ERROR, outcome.state)
        assertTrue(outcome.line.contains("跳过"), outcome.line)
        assertTrue(outcome.line.contains("缺学期或周次"), outcome.line)
    }

    @Test
    @DisplayName("merge：基础探针已异常时不被课表结论覆盖（412 不能被改写成课表错误）")
    fun mergeKeepsUpstreamFailure() {
        val baseBad = HealthResult(HealthState.RUSHI_BLOCKED, "HTTP 412 瑞数挑战未通过")
        val scheduleBad = ScheduleQueryProbe.Outcome(HealthState.API_ERROR, "课表探针 api_error")
        assertEquals(baseBad, ScheduleQueryProbe.merge(baseBad, scheduleBad))
    }

    @Test
    @DisplayName("merge：基础探针正常但课表失败 -> 整体降级，且说明是课表出的问题")
    fun mergeDowngradesOnScheduleFailure() {
        val baseOk = HealthResult(HealthState.OK, "")
        val scheduleBad = ScheduleQueryProbe.Outcome(
            HealthState.API_ERROR,
            "课表探针 api_error",
            "schedule/querySchedule 返回非对象 data",
        )
        val merged = ScheduleQueryProbe.merge(baseOk, scheduleBad)
        assertEquals(HealthState.API_ERROR, merged.state)
        assertTrue(merged.detail.contains("schedule/querySchedule"), merged.detail)
    }

    @Test
    @DisplayName("merge：课表正常时不动基础结论")
    fun mergeKeepsOkWhenScheduleIsFine() {
        val baseOk = HealthResult(HealthState.OK, "")
        val scheduleOk = ScheduleQueryProbe.Outcome(HealthState.OK, "课表 … 3 条")
        assertEquals(baseOk, ScheduleQueryProbe.merge(baseOk, scheduleOk))
    }
}
