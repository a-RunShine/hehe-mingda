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
    ): DefaultLateCheckInDuty = DefaultLateCheckInDuty(
        gateway = gateway,
        store = store,
        clock = MutableClock(now),
        runLog = RecordingRunLog(),
    )

    private fun ready(planStore: InMemoryClockInStore = InMemoryClockInStore()): ClockInPlan.Ready =
        ClockInPlan.Ready(
            date = date,
            window = window,
            targetAt = LocalDateTime.of(date, LocalTime.of(21, 30)),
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
    @DisplayName("Attempting 中断后核验不到记录：先查服务端确认未打卡，再补提一次")
    fun Attempting后核验不到则补提() = runBlocking {
        val store = InMemoryClockInStore().apply {
            ledgers[date] = ClockInLedgerEntry(
                date = date,
                attemptAt = LocalDateTime.of(date, LocalTime.of(21, 32)),
                point = ClockInPoint.DEFAULT,
                phase = ClockInPhase.ATTEMPTING,
                result = ClockInResult.PENDING,
            )
        }
        // 服务端状态仍说没打过，且记录核验不到：确认未打上，允许补提；
        // 补提成功后，第二次核验能查到记录 → 收口成功。
        val gateway = ScriptedClockInGateway().apply {
            verifyRecordValue = null
            onVerify = {
                if (verifyCalls >= 2) {
                    verifyRecordValue = ClockInRecord(
                        clockAt = LocalDateTime.of(date, LocalTime.of(21, 36)),
                        pointName = "校园安全中心点",
                    )
                }
            }
        }
        val outcome = duty(gateway, store).run(ready())

        assertTrue(outcome is ClockInOutcome.Submitted, "确认未打卡后必须补提：$outcome")
        assertEquals(1, gateway.triggerCalls, "只补提一次，不得重复提交")
        assertEquals(ClockInPhase.VERIFIED, store.ledgers[date]!!.phase)
    }

    @Test
    @DisplayName("传输失败后用户换点：补提使用最新点位并更新账本")
    fun 补提使用最新点位() = runBlocking {
        val oldPoint = ClockInPoint.DEFAULT
        val newPoint = ClockInPoint(30.5638, 103.9715, "新换的点")
        val store = InMemoryClockInStore().apply {
            point = oldPoint
            ledgers[date] = ClockInLedgerEntry(
                date = date,
                attemptAt = LocalDateTime.of(date, LocalTime.of(21, 32)),
                point = oldPoint,
                phase = ClockInPhase.FAILED,
                result = ClockInResult.TRANSPORT_FAILED,
                detail = "timeout",
            )
        }
        val gateway = ScriptedClockInGateway().apply {
            verifyRecordValue = null
            onVerify = {
                if (verifyCalls >= 2) {
                    verifyRecordValue = ClockInRecord(
                        clockAt = LocalDateTime.of(date, LocalTime.of(21, 36)),
                        pointName = newPoint.name,
                    )
                }
            }
        }
        // 上一轮失败之后用户把提交点换成了 newPoint。
        store.point = newPoint
        val outcome = duty(gateway, store).run(ready())
        assertTrue(outcome is ClockInOutcome.Submitted, "确认未打卡后必须补提：$outcome")
        assertEquals(newPoint, gateway.lastPoint, "补提必须使用本轮最新校验通过的点位")
        assertEquals(newPoint, store.ledgers[date]!!.point, "账本要更新为最新点位")
    }

    @Test
    @DisplayName("Attempting 中断后用户换点：补提同样使用最新点位")
    fun Attempting后补提使用最新点位() = runBlocking {
        val oldPoint = ClockInPoint.DEFAULT
        val newPoint = ClockInPoint(30.5638, 103.9715, "新换的点")
        val store = InMemoryClockInStore().apply {
            ledgers[date] = ClockInLedgerEntry(
                date = date,
                attemptAt = LocalDateTime.of(date, LocalTime.of(21, 32)),
                point = oldPoint,
                phase = ClockInPhase.ATTEMPTING,
                result = ClockInResult.PENDING,
            )
            point = newPoint
        }
        val gateway = ScriptedClockInGateway().apply {
            verifyRecordValue = null
            onVerify = {
                if (verifyCalls >= 2) {
                    verifyRecordValue = ClockInRecord(
                        clockAt = LocalDateTime.of(date, LocalTime.of(21, 36)),
                        pointName = newPoint.name,
                    )
                }
            }
        }
        val outcome = duty(gateway, store).run(ready())
        assertTrue(outcome is ClockInOutcome.Submitted, "确认未打卡后必须补提：$outcome")
        assertEquals(newPoint, gateway.lastPoint)
        assertEquals(newPoint, store.ledgers[date]!!.point)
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
    @DisplayName("传输失败：本轮返回 Failed，下一轮先核验再补提")
    fun 传输失败后下一轮先核验再补提() = runBlocking {
        val store = InMemoryClockInStore()
        val gateway = ScriptedClockInGateway().apply {
            triggerResult = ClockInTriggerResult.TransportFailed("timeout")
            verifyRecordValue = null
        }
        val instance = duty(gateway, store)
        val first = instance.run(ready())
        assertTrue(first is ClockInOutcome.Failed)
        assertEquals(1, gateway.triggerCalls)
        assertEquals(ClockInResult.TRANSPORT_FAILED, store.ledgers[date]!!.result)

        // 下一轮：服务端仍未打卡 → 先核验（无记录）再补提，补提成功。
        gateway.triggerResult = ClockInTriggerResult.Accepted
        // 补提前核验（第 1 次）无记录；补提成功后核验（第 2 次）能查到 → 收口成功。
        gateway.onVerify = {
            if (gateway.verifyCalls >= 2) {
                gateway.verifyRecordValue = ClockInRecord(
                    clockAt = LocalDateTime.of(date, LocalTime.of(21, 36)),
                    pointName = "校园安全中心点",
                )
            }
        }
        val second = instance.run(ready())
        assertTrue(second is ClockInOutcome.Submitted, "确认未打卡后必须补提：$second")
        assertEquals(2, gateway.triggerCalls, "只补提一次，不得重复提交")
        assertTrue(gateway.verifyCalls >= 1, "补提前必须先核验")
        assertEquals(ClockInPhase.VERIFIED, store.ledgers[date]!!.phase)
    }

    @Test
    @DisplayName("传输失败后服务端其实已落上：下一轮核验到记录，直接收口不再补提")
    fun 传输失败后已落上则直接收口() = runBlocking {
        val store = InMemoryClockInStore()
        val gateway = ScriptedClockInGateway().apply {
            triggerResult = ClockInTriggerResult.TransportFailed("timeout")
            verifyRecordValue = null
        }
        val instance = duty(gateway, store)
        assertTrue(instance.run(ready()) is ClockInOutcome.Failed)

        // 传输失败那次其实已落上：下一轮核验到记录，直接收口成功，不再提交。
        gateway.verifyRecordValue = ClockInRecord(
            clockAt = LocalDateTime.of(date, LocalTime.of(21, 36)),
            pointName = "校园安全中心点",
        )
        val second = instance.run(ready())
        assertTrue(second is ClockInOutcome.Submitted, "核验到记录就该收口：$second")
        assertEquals(1, gateway.triggerCalls, "已落上时绝不能再提交第二次")
        assertEquals(ClockInPhase.VERIFIED, store.ledgers[date]!!.phase)
    }

    @Test
    @DisplayName("连续传输失败不设次数上限：第 4 次及以后仍可补提")
    fun 传输失败无限次补提() = runBlocking {
        val store = InMemoryClockInStore()
        val gateway = ScriptedClockInGateway().apply {
            triggerResult = ClockInTriggerResult.TransportFailed("timeout")
            verifyRecordValue = null
        }
        val instance = duty(gateway, store)
        repeat(5) { round ->
            val outcome = instance.run(ready())
            assertTrue(outcome is ClockInOutcome.Failed, "第 ${round + 1} 轮仍应可补提：$outcome")
        }
        assertEquals(5, gateway.triggerCalls, "传输失败不设 3 次上限")
    }

    @Test
    @DisplayName("已回包待核对账本：后续轮只核验，绝不重复提交")
    fun 已回包待核对只核验不重提() = runBlocking {
        val store = InMemoryClockInStore().apply {
            ledgers[date] = ClockInLedgerEntry(
                date = date,
                attemptAt = LocalDateTime.of(date, LocalTime.of(21, 32)),
                point = ClockInPoint.DEFAULT,
                phase = ClockInPhase.SUBMITTED,
                result = ClockInResult.SUBMITTED_UNVERIFIED,
                detail = "回包成功，等待核验",
            )
        }
        val gateway = ScriptedClockInGateway().apply { verifyRecordValue = null }
        val outcome = duty(gateway, store).run(ready())
        assertTrue(outcome is ClockInOutcome.SubmittedUnverified)
        assertEquals(0, gateway.triggerCalls, "已回包成功绝不重复提交")
        assertEquals(1, gateway.verifyCalls, "后续轮只做核验")
    }

    @Test
    @DisplayName("plan：targetAt 恒等于时段开始，不再随机延迟")
    fun 计划时刻恒等于时段开始() = runBlocking {
        val first = duty(ScriptedClockInGateway(), InMemoryClockInStore()).plan(date, inWindow)
        assertTrue(first is ClockInPlan.Ready)
        assertEquals(
            LocalDateTime.of(date, LocalTime.of(21, 30)),
            (first as ClockInPlan.Ready).targetAt,
            "取消随机延迟：目标时刻就是时段开始",
        )
    }

    @Test
    @DisplayName("plan：旧配置里的延迟字段被兼容读取但不再参与调度")
    fun 旧延迟配置被忽略() = runBlocking {
        val store = InMemoryClockInStore().apply {
            config = ClockInConfig(enabled = true, maxDelayMinutes = 15)
        }
        val plan = duty(ScriptedClockInGateway(), store).plan(date, inWindow)
        assertTrue(plan is ClockInPlan.Ready)
        assertEquals(
            LocalDateTime.of(date, LocalTime.of(21, 30)),
            (plan as ClockInPlan.Ready).targetAt,
            "存量 15 分钟延迟不得再推迟目标时刻",
        )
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

    @Test
    @DisplayName("plan 时服务端已显示 isClock=true 且本地无账本：落盘 VERIFIED，首页立即可见已打卡")
    fun 规划态看到外部已打卡写入本地账本() = runBlocking {
        val store = InMemoryClockInStore()
        val gateway = ScriptedClockInGateway().apply {
            status = ClockInStatusFacts(isNeedClock = true, isClock = true)
        }
        val plan = duty(gateway, store).plan(date, inWindow)
        assertEquals(ClockInPlan.Unavailable(ClockInUnavailable.ALREADY_DONE), plan)
        assertEquals(ClockInPhase.VERIFIED, store.ledgers[date]?.phase)
        assertEquals(ClockInResult.SUCCESS, store.ledgers[date]?.result)
    }

    @Test
    @DisplayName("plan 时服务端已显示 isClock=true 且本地曾记录 FAILED：覆盖收口为 VERIFIED")
    fun 规划态看到已打卡收口失败账本() = runBlocking {
        val store = InMemoryClockInStore().apply {
            ledgers[date] = ClockInLedgerEntry(
                date = date,
                attemptAt = inWindow.minusMinutes(5),
                point = ClockInPoint.DEFAULT,
                phase = ClockInPhase.FAILED,
                result = ClockInResult.TRANSPORT_FAILED,
                detail = "timeout",
            )
        }
        val gateway = ScriptedClockInGateway().apply {
            status = ClockInStatusFacts(isNeedClock = true, isClock = true)
        }
        val plan = duty(gateway, store).plan(date, inWindow)
        assertEquals(ClockInPlan.Unavailable(ClockInUnavailable.ALREADY_DONE), plan)
        assertEquals(ClockInPhase.VERIFIED, store.ledgers[date]?.phase)
        assertEquals(ClockInResult.SUCCESS, store.ledgers[date]?.result)
    }

    @Test
    @DisplayName("传输失败后核验接口抛异常：绝不吞异常重提，留给下一轮再核验")
    fun 核验异常时不重提() = runBlocking {
        val store = InMemoryClockInStore()
        val gateway = ScriptedClockInGateway().apply {
            triggerResult = ClockInTriggerResult.TransportFailed("SocketTimeoutException")
        }
        val instance = duty(gateway, store)

        val first = instance.run(ready())
        assertTrue(first is ClockInOutcome.Failed)
        assertEquals(1, gateway.triggerCalls)
        assertEquals(ClockInPhase.FAILED, store.ledgers[date]?.phase)
        assertEquals(ClockInResult.TRANSPORT_FAILED, store.ledgers[date]?.result)

        // 第 2 轮：status() 滞后仍返回 isClock=false，且 verifyRecord 抛网络异常。
        gateway.status = ClockInStatusFacts(isNeedClock = true, isClock = false)
        gateway.verifyError = RuntimeException("网络断开")
        val second = instance.run(ready())
        assertTrue(second is ClockInOutcome.Failed, "核验异常应返回 Failed 留给下一轮：$second")
        assertEquals(1, gateway.triggerCalls, "核验失败时绝不能重提")
    }
}
