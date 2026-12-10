package edu.swun.aci.clockin

import edu.swun.aci.campus.fence.CampusFence
import edu.swun.aci.campus.fence.GcjPoint
import edu.swun.aci.signer.session.HumanReason
import edu.swun.aci.signer.session.SiteReadiness
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

class LateCheckInDutyTest {

    private val date: LocalDate = LocalDate.of(2026, 12, 8)
    private val inWindow: LocalDateTime = LocalDateTime.of(date, LocalTime.of(21, 35))
    private val window = ClockInWindow(LocalTime.of(21, 30), LocalTime.of(23, 25))

    private fun duty(
        gateway: ScriptedClockInGateway,
        store: InMemoryClockInStore,
        now: LocalDateTime = inWindow,
        random: Double = 0.5,
    ): DefaultLateCheckInDuty = DefaultLateCheckInDuty(
        gateway = gateway,
        store = store,
        clock = MutableClock(now),
        runLog = RecordingRunLog(),
        randomUnit = fixedRandom(random),
    )

    private fun ready(planStore: InMemoryClockInStore = InMemoryClockInStore()): ClockInPlan.Ready =
        ClockInPlan.Ready(
            date = date,
            window = window,
            targetAt = LocalDateTime.of(date, LocalTime.of(21, 35)),
            point = ClockInPoint.DEFAULT,
        )

    @Test
    @DisplayName("isNeedClock=false：不提交，返回 NotNeeded")
    fun 不用打时不提交() = runBlocking {
        val gateway = ScriptedClockInGateway().apply {
            status = ClockInStatusFacts(isNeedClock = false, isClock = false)
        }
        val outcome = duty(gateway, InMemoryClockInStore()).run(ready())
        assertEquals(ClockInOutcome.NotNeeded, outcome)
        assertEquals(0, gateway.triggerCalls)
    }

    @Test
    @DisplayName("isClock=true：不提交，返回 AlreadyDone")
    fun 已打时不提交() = runBlocking {
        val gateway = ScriptedClockInGateway().apply {
            status = ClockInStatusFacts(isNeedClock = true, isClock = true)
        }
        val outcome = duty(gateway, InMemoryClockInStore()).run(ready())
        assertEquals(ClockInOutcome.AlreadyDone, outcome)
        assertEquals(0, gateway.triggerCalls)
    }

    @Test
    @DisplayName("时段外：不提交，返回 OutsideWindow")
    fun 时段外不提交() = runBlocking {
        val gateway = ScriptedClockInGateway()
        val now = LocalDateTime.of(date, LocalTime.of(22, 0))
        // 服务端下发的窗口与 plan 不同：run 必须重新查，不能拿 plan 当授权。
        gateway.window = ClockInWindow(LocalTime.of(21, 30), LocalTime.of(21, 40))
        val outcome = duty(gateway, InMemoryClockInStore(), now = now).run(ready())
        assertEquals(ClockInOutcome.OutsideWindow, outcome)
        assertEquals(0, gateway.triggerCalls)
    }

    @Test
    @DisplayName("围栏外：不提交，返回 OutsideFence")
    fun 围栏外不提交() = runBlocking {
        val gateway = ScriptedClockInGateway()
        val store = InMemoryClockInStore().apply {
            point = ClockInPoint(30.600000, 104.000000, "校外点")
        }
        val outcome = duty(gateway, store).run(ready())
        assertEquals(ClockInOutcome.OutsideFence, outcome)
        assertEquals(0, gateway.triggerCalls)
    }

    @Test
    @DisplayName("会话失效：不提交，返回 NeedsHuman")
    fun 会话失效不提交() = runBlocking {
        val gateway = ScriptedClockInGateway().apply {
            readiness = SiteReadiness.NeedsHuman(HumanReason.SESSION_EXPIRED, "登录过期")
        }
        val outcome = duty(gateway, InMemoryClockInStore()).run(ready())
        assertTrue(outcome is ClockInOutcome.NeedsHuman)
        assertEquals(ClockInHumanReason.SESSION_EXPIRED, (outcome as ClockInOutcome.NeedsHuman).reason)
        assertEquals(0, gateway.triggerCalls)
    }

    @Test
    @DisplayName("同一天第二次运行不提交：账本已 Verified")
    fun 同一天第二次运行不提交() = runBlocking {
        val gateway = ScriptedClockInGateway()
        val store = InMemoryClockInStore()
        val instance = duty(gateway, store)

        val first = instance.run(ready())
        assertTrue(first is ClockInOutcome.Submitted)
        assertEquals(1, gateway.triggerCalls)

        // 服务端状态故意仍说「没打」，账本必须独立挡住第二次提交。
        gateway.status = ClockInStatusFacts(isNeedClock = true, isClock = false)
        val second = instance.run(ready())
        assertEquals(ClockInOutcome.AlreadyDone, second)
        assertEquals(1, gateway.triggerCalls)
    }

    @Test
    @DisplayName("Attempting 必须在发出提交请求之前已持久化")
    fun Attempting先落盘再提交() = runBlocking {
        val gateway = ScriptedClockInGateway()
        val store = InMemoryClockInStore()
        gateway.onTrigger = {
            val entry = store.loadLedger(date)
            assertNotNull(entry, "提交时账本必须已存在")
            assertEquals(ClockInPhase.ATTEMPTING, entry!!.phase)
        }
        val outcome = duty(gateway, store).run(ready())
        assertTrue(outcome is ClockInOutcome.Submitted)
        assertEquals(1, gateway.triggerCalls)
    }

    @Test
    @DisplayName("进程在 Attempting 后被杀：下一次先核验，确认已提交就不再提交")
    fun 进程重启后先核验() = runBlocking {
        val store = InMemoryClockInStore().apply {
            ledgers[date] = ClockInLedgerEntry(
                date = date,
                attemptAt = LocalDateTime.of(date, LocalTime.of(21, 32)),
                point = ClockInPoint.DEFAULT,
                phase = ClockInPhase.ATTEMPTING,
                result = ClockInResult.PENDING,
            )
        }
        val gateway = ScriptedClockInGateway()
        // 新的 duty 实例 = 进程重启；只有 store 是共享的。
        val outcome = duty(gateway, store).run(ready())
        assertTrue(outcome is ClockInOutcome.Submitted)
        assertEquals(0, gateway.triggerCalls, "Attempting 后不得直接重提")
        assertEquals(1, gateway.verifyCalls)
        assertEquals(ClockInPhase.VERIFIED, store.ledgers[date]!!.phase)
    }

    @Test
    @DisplayName("状态查询显示已打卡：收口未完成账本，不再显示待核对")
    fun 状态查询收口账本() = runBlocking {
        val store = InMemoryClockInStore().apply {
            ledgers[date] = ClockInLedgerEntry(
                date = date,
                attemptAt = LocalDateTime.of(date, LocalTime.of(21, 32)),
                point = ClockInPoint.DEFAULT,
                phase = ClockInPhase.ATTEMPTING,
                result = ClockInResult.PENDING,
            )
        }
        val gateway = ScriptedClockInGateway().apply {
            status = ClockInStatusFacts(isNeedClock = true, isClock = true)
        }
        val outcome = duty(gateway, store).run(ready())
        assertEquals(ClockInOutcome.AlreadyDone, outcome)
        assertEquals(0, gateway.triggerCalls)
        assertEquals(ClockInPhase.VERIFIED, store.ledgers[date]!!.phase)
        assertEquals(ClockInResult.SUCCESS, store.ledgers[date]!!.result)
    }

    @Test
    @DisplayName("Attempting 后核验不到：不重提，返回 SubmittedUnverified")
    fun Attempting后核验不到不重提() = runBlocking {
        val store = InMemoryClockInStore().apply {
            ledgers[date] = ClockInLedgerEntry(
                date = date,
                attemptAt = LocalDateTime.of(date, LocalTime.of(21, 32)),
                point = ClockInPoint.DEFAULT,
                phase = ClockInPhase.ATTEMPTING,
                result = ClockInResult.PENDING,
            )
        }
        val gateway = ScriptedClockInGateway().apply { verifyRecordValue = null }
        val outcome = duty(gateway, store).run(ready())
        assertTrue(outcome is ClockInOutcome.SubmittedUnverified)
        assertEquals(0, gateway.triggerCalls)
    }

    @Test
    @DisplayName("code==0 后必须核验；核验不到返回 SubmittedUnverified，不显示成功")
    fun 核验不到不当作成功() = runBlocking {
        val gateway = ScriptedClockInGateway().apply { verifyRecordValue = null }
        val store = InMemoryClockInStore()
        val outcome = duty(gateway, store).run(ready())
        assertTrue(outcome is ClockInOutcome.SubmittedUnverified)
        assertEquals(1, gateway.verifyCalls)
        assertEquals(ClockInPhase.SUBMITTED, store.ledgers[date]!!.phase)
        assertEquals(ClockInResult.SUBMITTED_UNVERIFIED, store.ledgers[date]!!.result)
    }

    @Test
    @DisplayName("code==0 且核验到记录：Submitted，账本 Verified")
    fun 核验通过才收口成功() = runBlocking {
        val gateway = ScriptedClockInGateway()
        val store = InMemoryClockInStore()
        val outcome = duty(gateway, store).run(ready())
        assertTrue(outcome is ClockInOutcome.Submitted)
        assertEquals(1, gateway.triggerCalls)
        assertEquals(ClockInPhase.VERIFIED, store.ledgers[date]!!.phase)
        assertEquals(ClockInResult.SUCCESS, store.ledgers[date]!!.result)
    }

    @Test
    @DisplayName("code!=0：一律 NeedsHuman，绝不调用核验或异常接口")
    fun 业务拒绝转人工() = runBlocking {
        val gateway = ScriptedClockInGateway().apply {
            triggerResult = ClockInTriggerResult.BusinessRejected(500, "签到失败")
        }
        val store = InMemoryClockInStore()
        val outcome = duty(gateway, store).run(ready())
        assertTrue(outcome is ClockInOutcome.NeedsHuman)
        assertEquals(
            ClockInHumanReason.BUSINESS_REJECTED,
            (outcome as ClockInOutcome.NeedsHuman).reason,
        )
        assertEquals(0, gateway.verifyCalls)
        assertEquals(ClockInPhase.FAILED, store.ledgers[date]!!.phase)
        assertEquals(ClockInResult.BUSINESS_REJECTED, store.ledgers[date]!!.result)
    }

    @Test
    @DisplayName("传输失败：不重试提交、不核验，返回 Failed")
    fun 传输失败不重试() = runBlocking {
        val gateway = ScriptedClockInGateway().apply {
            triggerResult = ClockInTriggerResult.TransportFailed("timeout")
        }
        val store = InMemoryClockInStore()
        val outcome = duty(gateway, store).run(ready())
        assertTrue(outcome is ClockInOutcome.Failed)
        assertEquals(1, gateway.triggerCalls)
        assertEquals(0, gateway.verifyCalls)
        assertEquals(ClockInResult.TRANSPORT_FAILED, store.ledgers[date]!!.result)
    }

    @Test
    @DisplayName("plan：targetAt 在时段开始后、上限内，且至少早于结束 15 分钟")
    fun 计划时刻有上限且留余量() {
        val target = ClockInTiming.targetAt(
            date = date,
            window = ClockInWindow(LocalTime.of(21, 30), LocalTime.of(23, 25)),
            maxDelayMinutes = 10,
            seed = 123456789L,
        )
        val start = LocalDateTime.of(date, LocalTime.of(21, 30))
        assertFalse(target.isBefore(start), "不能早于时段开始：$target")
        assertTrue(
            !target.isAfter(start.plusMinutes(10)),
            "不能超过配置上限 10 分钟：$target",
        )
        assertTrue(
            !target.isAfter(LocalDateTime.of(date, LocalTime.of(23, 10))),
            "必须至少早于结束 15 分钟：$target",
        )
    }

    @Test
    @DisplayName("plan：短窗口也不能把 targetAt 推到结束前 15 分钟之后")
    fun 短窗口留余量() {
        val target = ClockInTiming.targetAt(
            date = date,
            window = ClockInWindow(LocalTime.of(21, 30), LocalTime.of(21, 38)),
            maxDelayMinutes = 10,
            seed = 42L,
        )
        assertFalse(target.isBefore(LocalDateTime.of(date, LocalTime.of(21, 30))))
        assertTrue(!target.isAfter(LocalDateTime.of(date, LocalTime.of(21, 30))))
    }

    @Test
    @DisplayName("plan：同一天重排沿用同一随机种子，目标时刻不变")
    fun 同日重排沿用种子() = runBlocking {
        val gateway = ScriptedClockInGateway()
        val store = InMemoryClockInStore()
        val first = duty(gateway, store, random = 0.1).plan(date, inWindow)
        val second = duty(gateway, store, random = 0.9).plan(date, inWindow)
        assertTrue(first is ClockInPlan.Ready)
        assertTrue(second is ClockInPlan.Ready)
        assertEquals((first as ClockInPlan.Ready).targetAt, (second as ClockInPlan.Ready).targetAt)
    }

    @Test
    @DisplayName("plan：不跨天缓存时段，每天重新查")
    fun 计划不跨天缓存() = runBlocking {
        val gateway = ScriptedClockInGateway()
        val store = InMemoryClockInStore()
        val instance = duty(gateway, store)
        instance.plan(date, inWindow)
        instance.plan(date.plusDays(1), inWindow.plusDays(1))
        assertEquals(2, gateway.windowCalls)
        assertEquals(2, gateway.statusCalls)
    }

    @Test
    @DisplayName("plan：周末 / 节假日明确没有时段返回 WINDOW_ABSENT，不报错")
    fun 无时段显式不可用() = runBlocking {
        val gateway = ScriptedClockInGateway().apply { window = null }
        val plan = duty(gateway, InMemoryClockInStore()).plan(date, inWindow)
        assertEquals(
            ClockInPlan.Unavailable(ClockInUnavailable.WINDOW_ABSENT),
            plan,
        )
    }

    @Test
    @DisplayName("plan：时段查询失败返回 WINDOW_NOT_PUBLISHED，与『今天没有时段』分开")
    fun 时段查询失败可重试() = runBlocking {
        val gateway = ScriptedClockInGateway().apply {
            windowError = ClockInWindowUnavailable("timeout")
        }
        val plan = duty(gateway, InMemoryClockInStore()).plan(date, inWindow)
        assertEquals(
            ClockInPlan.Unavailable(ClockInUnavailable.WINDOW_NOT_PUBLISHED),
            plan,
        )
    }

    @Test
    @DisplayName("plan：会话失效返回 SESSION_UNAVAILABLE")
    fun 计划时会话失效() = runBlocking {
        val gateway = ScriptedClockInGateway().apply {
            readiness = SiteReadiness.NeedsHuman(HumanReason.SHIELD_BLOCKED, "盾")
        }
        val plan = duty(gateway, InMemoryClockInStore()).plan(date, inWindow)
        assertEquals(
            ClockInPlan.Unavailable(ClockInUnavailable.SESSION_UNAVAILABLE),
            plan,
        )
    }

    @Test
    @DisplayName("提交载荷：type=gcj02，imgUrl 为空，location 不作为坐标依据")
    fun 提交载荷契约() {
        val payload = ClockInSubmitPayload(
            clockTime = "2026-12-08 21:35:00",
            latitude = ClockInPoint.DEFAULT.latitude,
            longitude = ClockInPoint.DEFAULT.longitude,
            personId = null,
        )
        assertEquals("gcj02", payload.type)
        assertEquals(null, payload.imgUrl)
        assertEquals("定位成功", payload.location)
    }

    @Test
    @DisplayName("围栏基准：安全中心点在 gcj02 下在内，换成 WGS-84 原值会被判出界")
    fun 围栏基准夹具() {
        assertTrue(CampusFence.contains(CampusFence.SAFE_CENTER), "安全中心点必须在围栏内")
        // 取一个贴近西侧边界、但仍在围栏内的 gcj02 点；它的 WGS-84 原值落在围栏外。
        // 这个夹具的作用是：任何把 WGS-84 直接当 gcj02 的比较都会在这里变红。
        val nearEdge = GcjPoint(30.5640, 103.9640)
        assertTrue(CampusFence.contains(nearEdge), "取样点本身必须在围栏内")
        val wrongDatum = CampusFence.toMapPoint(nearEdge)
        assertFalse(
            CampusFence.contains(GcjPoint(wrongDatum.latitude, wrongDatum.longitude)),
            "把 WGS-84 值当 gcj02 用必须被围栏拒绝（坐标基准夹具）",
        )
        assertTrue(CampusFence.contains(CampusFence.fromMapPoint(wrongDatum)))
    }

    @Test
    @DisplayName("账本损坏：不把它当成没有账本，先核验，核验不到转人工且不提交")
    fun 账本损坏不重提() = runBlocking {
        val store = InMemoryClockInStore().apply { corruptLedger = true }
        val gateway = ScriptedClockInGateway().apply { verifyRecordValue = null }
        val outcome = duty(gateway, store).run(ready())

        assertTrue(outcome is ClockInOutcome.NeedsHuman, "损坏账本必须转人工，而不是重提：$outcome")
        assertEquals(ClockInHumanReason.LEDGER_CORRUPT, (outcome as ClockInOutcome.NeedsHuman).reason)
        assertEquals(1, gateway.verifyCalls, "损坏后必须先核验一次")
        assertEquals(0, gateway.triggerCalls, "账本损坏绝不能再提交第二次")
        assertTrue(store.ledgers.isEmpty(), "核验不到时不得凭空写一条新账本")
    }

    @Test
    @DisplayName("账本损坏但核验到记录：收口为已提交，仍不触发提交")
    fun 账本损坏但核验到记录() = runBlocking {
        val store = InMemoryClockInStore().apply { corruptLedger = true }
        val gateway = ScriptedClockInGateway()
        val outcome = duty(gateway, store).run(ready())

        assertTrue(outcome is ClockInOutcome.Submitted, "核验到记录就该收口为已提交：$outcome")
        assertEquals(0, gateway.triggerCalls)
        assertEquals(ClockInPhase.VERIFIED, store.ledgers[date]?.phase)
    }

    @Test
    @DisplayName("账本脱敏：不落 token / Authorization / Cookie / 完整学号")
    fun 账本脱敏() {
        val scrubbed = ClockInRedaction.scrub(
            "token=abcdef Authorization: Bearer xyz Cookie=JSESSIONID=1 personId=2023123456",
        )
        assertFalse(scrubbed.contains("abcdef"))
        assertFalse(scrubbed.contains("Bearer xyz"))
        assertFalse(scrubbed.contains("2023123456"))
        assertTrue(scrubbed.contains("token=<redacted>"))
    }

    @Test
    @DisplayName("时段查询返回会话失效（401）：plan 返回 SESSION_UNAVAILABLE 且投影为去验证")
    fun 时段查询会话失效() = runBlocking {
        val gateway = ScriptedClockInGateway().apply {
            windowError = ClockInSessionExpired("时段查询返回 401，需要重新登录")
        }
        val plan = duty(gateway, InMemoryClockInStore()).plan(date, inWindow)
        assertEquals(ClockInPlan.Unavailable(ClockInUnavailable.SESSION_UNAVAILABLE), plan)

        val card = LateCheckInProjector.project(now = inWindow, plan = plan)
        assertEquals(LateCheckInUiState.VERIFY_REQUIRED, card.state)
        assertEquals("去验证", card.actionLabel)
    }

    @Test
    @DisplayName("状态查询返回会话失效（401）：plan 返回 SESSION_UNAVAILABLE，run 返回 NeedsHuman")
    fun 状态查询会话失效() = runBlocking {
        val gateway = ScriptedClockInGateway().apply {
            statusError = ClockInSessionExpired("晚打卡状态查询返回 401，需要重新登录")
        }
        val instance = duty(gateway, InMemoryClockInStore())

        val plan = instance.plan(date, inWindow)
        assertEquals(ClockInPlan.Unavailable(ClockInUnavailable.SESSION_UNAVAILABLE), plan)

        val outcome = instance.run(ready())
        assertTrue(outcome is ClockInOutcome.NeedsHuman)
        assertEquals(ClockInHumanReason.SESSION_EXPIRED, (outcome as ClockInOutcome.NeedsHuman).reason)
        assertEquals(0, gateway.triggerCalls)
    }

    @Test
    @DisplayName("run 时段查询返回会话失效（401）：不提交，返回 NeedsHuman(SESSION_EXPIRED)")
    fun 运行时段查询会话失效() = runBlocking {
        val gateway = ScriptedClockInGateway().apply {
            windowError = ClockInSessionExpired("时段查询返回 401，需要重新登录")
        }
        val outcome = duty(gateway, InMemoryClockInStore()).run(ready())
        assertTrue(outcome is ClockInOutcome.NeedsHuman)
        assertEquals(ClockInHumanReason.SESSION_EXPIRED, (outcome as ClockInOutcome.NeedsHuman).reason)
        assertEquals(0, gateway.triggerCalls)
    }

    @Test
    @DisplayName("plan 时服务端已显示 isClock=true：自动收口 SUBMITTED 账本为 VERIFIED")
    fun 规划态看到已打卡收口待核对账本() = runBlocking {
        val store = InMemoryClockInStore().apply {
            ledgers[date] = ClockInLedgerEntry(
                date = date,
                attemptAt = inWindow,
                point = ClockInPoint.DEFAULT,
                phase = ClockInPhase.SUBMITTED,
                result = ClockInResult.SUBMITTED_UNVERIFIED,
                detail = "回包成功，等待核验",
            )
        }
        val gateway = ScriptedClockInGateway().apply {
            status = ClockInStatusFacts(isNeedClock = true, isClock = true)
        }
        val plan = duty(gateway, store).plan(date, inWindow)
        assertEquals(ClockInPlan.Unavailable(ClockInUnavailable.ALREADY_DONE), plan)
        assertEquals(ClockInPhase.VERIFIED, store.ledgers[date]?.phase)
    }
}
