package edu.swun.aci.signer

import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.time.LocalDate
import java.time.LocalDateTime

/** 基于内存接缝的端到端行为测试（按外部可观察状态与通知断言）。 */
class AttendanceOrchestrationTest {


    @Test
    @DisplayName("07:30 早间同步：解析课表、周次与待配教室，发非静默摘要")
    fun morningSyncOnClassDay() = runBlocking {
        val harness = Harness.classDay()
        val outcome = harness.orchestrator.morningSync()

        val success = outcome as MorningSyncOutcome.Success
        assertTrue(success.classDay, "今天是周三且有课，必须是上课日")
        assertFalse(success.silent, "有课日的摘要不能静默")
        assertEquals("2026-2027-1", success.term)
        assertEquals(13, success.week)
        assertEquals(3, success.todayCourses.size)

        val summary = harness.notifier.summaries().single()
        assertEquals("今日课表已就绪", summary.title)
        assertTrue(summary.body.contains("3 节课"), summary.body)
        // 首节 08:30 - beforeMinutes 10 = 08:20 窗口起点，再提前 wakeLead 5 分钟 = 08:15。
        assertTrue(summary.body.contains("08:15"), "首节要按 wakeLead 提前提示：" + summary.body)

        assertEquals(listOf("TY-101", "体育馆"), success.pendingRooms)
        val pendingAlert = harness.notifier.alerts(AlertKind.UNCONFIGURED_ROOM).single()
        assertEquals(DeepLinkTarget.RoomPicker("TY-101"), pendingAlert.deepLink)
        assertTrue(harness.store.config.rooms.any { it.jasmc == "TY-101" }, "待配教室要落进配置")
    }

    @Test
    @DisplayName("无课日：摘要静默（silent=true），且仍然发一条「今日无课」")
    fun morningSyncOnNoClassDayIsSilent() = runBlocking {
        val harness = Harness.noClassDay()
        val outcome = harness.orchestrator.morningSync()

        val success = outcome as MorningSyncOutcome.Success
        assertFalse(success.classDay)
        assertTrue(success.silent, "无课日默认静默")
        val summary = harness.notifier.summaries().single()
        assertEquals("今日无课", summary.title)
        assertTrue(summary.silent)
        assertTrue(harness.notifier.alerts(AlertKind.UNCONFIGURED_ROOM).isEmpty())
    }

    @Test
    @DisplayName("早间同步失败绝不伪装成「今天没课」：返回 Failed 且带四态")
    fun morningSyncFailureIsExplicit() = runBlocking {
        val harness = Harness.classDay()
        harness.transport.respond(
            SignerEndpoints.QUERY_SCHEDULE,
            RawProbeResponse(412, null, raw = "<html>412</html>"),
        )
        harness.transport.respond(
            SignerEndpoints.USER_INFO,
            RawProbeResponse(412, null, raw = "<html>412</html>"),
        )
        val outcome = harness.orchestrator.morningSync()
        val failed = outcome as MorningSyncOutcome.Failed
        assertTrue(failed.state != HealthState.OK)
        assertTrue(
            harness.notifier.summaries().none { it.title == "今日无课" },
            "失败时不能发「今日无课」摘要",
        )
    }

    @Test
    @DisplayName("200 但缺 data：必须 Failed（API_ERROR），绝不退化成「今日无课」")
    fun morningSyncMissingDataIsFailed() = runBlocking {
        val harness = Harness.classDay()
        harness.transport.respondOk(SignerEndpoints.QUERY_SCHEDULE, """{"code":200}""")
        val outcome = harness.orchestrator.morningSync()

        val failed = outcome as MorningSyncOutcome.Failed
        assertEquals(HealthState.API_ERROR, failed.state)
        assertTrue(failed.detail.contains("data"), failed.detail)
        assertTrue(harness.notifier.summaries().none { it.title == "今日无课" }, "不能伪装成无课日")
    }

    @Test
    @DisplayName("theorySchedule 不是数组：必须 Failed，不能当空课表")
    fun morningSyncMalformedScheduleIsFailed() = runBlocking {
        val harness = Harness.classDay()
        harness.transport.respondOk(
            SignerEndpoints.QUERY_SCHEDULE,
            """{"code":200,"data":{"theorySchedule":{"kcm":"坏形态"},"changeSchedule":[]}}""",
        )
        val failed = harness.orchestrator.morningSync() as MorningSyncOutcome.Failed
        assertEquals(HealthState.API_ERROR, failed.state)
        assertTrue(failed.detail.contains("theorySchedule"), failed.detail)
    }

    @Test
    @DisplayName("todayWeekNum 写成 \"13.0\" 也接受（Kotlin 有意比 Python int(\"13.0\") 宽松的超集）")
    fun todayWeekNumAcceptsFloatString() = runBlocking {
        for (raw in listOf("13", "13.0", " 13 ", "\"13\"", "\"13.0\"")) {
            val harness = Harness.classDay()
            val literal = raw.removeSurrounding("\"")
            harness.transport.respondOk(
                SignerEndpoints.SCHOOL_TIME,
                """{"code":200,"data":{"todayWeekNum":$literal,"xnxqdm":"2026-2027-1"}}""",
            )
            val outcome = harness.orchestrator.morningSync()
            assertTrue(outcome is MorningSyncOutcome.Success, "todayWeekNum=$raw 被误判为非法：" + outcome)
            assertEquals(13, (outcome as MorningSyncOutcome.Success).week)
        }
    }

    @Test
    @DisplayName("todayWeekNum <= 0 / 缺失：显式 Failed（绝不静默回退第 1 周）")
    fun todayWeekNumInvalidIsFailed() = runBlocking {
        for (raw in listOf("0", "-3", "null")) {
            val harness = Harness.classDay()
            harness.transport.respondOk(
                SignerEndpoints.SCHOOL_TIME,
                """{"code":200,"data":{"todayWeekNum":$raw,"xnxqdm":"2026-2027-1"}}""",
            )
            val outcome = harness.orchestrator.morningSync()
            assertTrue(outcome is MorningSyncOutcome.Failed, "todayWeekNum=$raw 居然是成功：" + outcome)
        }
        val harness = Harness.classDay()
        harness.transport.respondOk(
            SignerEndpoints.SCHOOL_TIME,
            """{"code":200,"data":{"xnxqdm":"2026-2027-1"}}""",
        )
        assertTrue(harness.orchestrator.morningSync() is MorningSyncOutcome.Failed)
    }

    @Test
    @DisplayName("今天有课但起止时间全非法：Failed + 高优告警，绝不抛 NoSuchElementException")
    fun classDayWithUnparsableTimesIsFailed() = runBlocking {
        val harness = Harness.classDay(
            schedule = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"坏时间","kbid":"KB-B","jxbid":"JXB-B","kssj":"","jssj":"",
                 "jasmc":"BX-109","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"}
            ],"changeSchedule":[]}}""",
        )
        val outcome = harness.orchestrator.morningSync()

        val failed = outcome as MorningSyncOutcome.Failed
        assertEquals(HealthState.API_ERROR, failed.state)
        assertTrue(harness.notifier.alerts(AlertKind.SYNC_FAILED).isNotEmpty(), "必须发高优告警")
        assertTrue(harness.notifier.summaries().none { it.title == "今日无课" })
    }


    @Test
    @DisplayName("今天 3 门课其中 1 门时间非法：有效段照排 + unparsable_course_time 事件与告警（Std B1）")
    fun partiallyUnparsableTimesKeepValidSpansAndWarn() = runBlocking {
        val harness = Harness.classDay(
            schedule = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"好课一","kbid":"KB-G1","jxbid":"JXB-G1","kssj":"08:30","jssj":"10:05",
                 "jasmc":"BX-109","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"},
                {"kcm":"坏时间","kbid":"KB-G2","jxbid":"JXB-G2","kssj":"25:99","jssj":"",
                 "jasmc":"BX-109","skxq":4,"ksjc":"3","jsjc":"4","zcmc":"1-16周"},
                {"kcm":"好课二","kbid":"KB-G3","jxbid":"JXB-G3","kssj":"10:25","jssj":"12:00",
                 "jasmc":"TY-101","skxq":4,"ksjc":"5","jsjc":"6","zcmc":"1-16周"}
            ],"changeSchedule":[]}}""",
        )
        val outcome = harness.orchestrator.morningSync()

        val success = outcome as MorningSyncOutcome.Success
        assertTrue(success.classDay, "有课日")
        assertEquals(3, success.todayCourses.size)
        // 两门合法课（08:30-10:05 与 10:25-12:00，含缓冲后首尾相接，按 mergeGap 合并成一段）
        // ——关键是**它们都在**，不是被 1 门坏课整锅端掉。
        assertEquals(1, success.spans.size, "两门合法课合并成一段：" + success.spans)
        assertEquals(
            listOf("好课一", "好课二"),
            success.spans.single().courses.map { it.kcm },
            "两门合法课都必须留在排期里：" + success.spans,
        )

        val events = harness.store.eventsOf("unparsable_course_time")
        assertEquals(1, events.size, "必须记一条 unparsable_course_time 事件")
        assertTrue(events[0].detail.contains("1/3"), "事件必须点名比例 M/N：" + events[0].detail)
        assertTrue(events[0].detail.contains("坏时间"), "事件必须点名是哪门课：" + events[0].detail)

        val alert = harness.notifier.alerts(AlertKind.SYNC_FAILED).single()
        assertTrue(alert.body.contains("1/3"), alert.body)
        assertTrue(alert.body.contains("坏时间"), alert.body)
        // 有效段照常排，摘要仍然是「今日课表已就绪」。
        assertEquals("今日课表已就绪", harness.notifier.summaries().last().title)
    }

    @Test
    @DisplayName("全部课程时间非法：Failed + 高优告警（与部分非法严格区分）")
    fun allUnparsableIsFailedNotWarned() = runBlocking {
        val harness = Harness.classDay(
            schedule = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"坏一","kbid":"KB-A1","jxbid":"JXB-A1","kssj":"","jssj":"",
                 "jasmc":"BX-109","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"},
                {"kcm":"坏二","kbid":"KB-A2","jxbid":"JXB-A2","kssj":"aa","jssj":"bb",
                 "jasmc":"BX-109","skxq":4,"ksjc":"3","jsjc":"4","zcmc":"1-16周"}
            ],"changeSchedule":[]}}""",
        )
        val failed = harness.orchestrator.morningSync() as MorningSyncOutcome.Failed
        assertEquals(HealthState.API_ERROR, failed.state)
        assertTrue(
            harness.store.eventsOf("unparsable_course_time").isEmpty(),
            "全量非法走 Failed 分支，不该再走部分分支",
        )
        assertTrue(harness.notifier.summaries().isEmpty(), "失败时不能发「今日课表已就绪」")
    }

    @Test
    @DisplayName("saveDailySchedule 抛错：Failed + PERSIST_FAILED，且绝不发「今日课表已就绪」（Spec R-3）")
    fun snapshotFailureFailsBeforeSummary() = runBlocking {
        val harness = Harness.classDay()
        harness.store.failOnSaveSchedule = true

        val outcome = harness.orchestrator.morningSync()

        val failed = outcome as MorningSyncOutcome.Failed
        assertEquals(HealthState.API_ERROR, failed.state)
        assertTrue(
            harness.notifier.summaries().none { it.title == "今日课表已就绪" },
            "快照没写成之前绝不能先告诉用户「已就绪」",
        )
        assertTrue(harness.notifier.alerts(AlertKind.PERSIST_FAILED).isNotEmpty(), "必须发 PERSIST_FAILED 告警")
        assertTrue(harness.store.eventsOf("persist_failed").isNotEmpty())
        assertNull(harness.store.snapshots[LocalDate.of(2026, 11, 26)], "快照确实没写成")
    }

    @Test
    @DisplayName("queryCourseInfo 失败 / 未匹配：必须留下日事件诊断线索")
    fun enrichDiagnosticsAreRecorded() = runBlocking {
        val failedInfo = Harness.classDay()
        failedInfo.transport.respond(
            SignerEndpoints.QUERY_COURSE_INFO,
            RawProbeResponse(500, null, raw = "boom"),
        )
        failedInfo.orchestrator.morningSync()
        assertTrue(
            failedInfo.store.eventsOf("course_info_failed").isNotEmpty(),
            "queryCourseInfo 失败必须记事件：" + failedInfo.store.events,
        )

        val unmatched = Harness.classDay(
            courseInfo = """{"code":200,"data":[{"jxbid":"OTHER","kssj":"09:00","jssj":"11:00"}]}""",
        )
        unmatched.orchestrator.morningSync()
        assertTrue(
            unmatched.store.eventsOf("course_info_unmatched").isNotEmpty(),
            "未匹配必须记事件：" + unmatched.store.events,
        )
    }

    @Test
    @DisplayName("连堂课 querySchedule 截断 jssj、queryCourseInfo 有完整下课时间：值班到 10:10，学期课表仍是 09:15")
    fun consecutiveCourseInfoEnrichesDutyWindowWithoutRewritingSchedule() = runBlocking {
        val harness = Harness.classDay(
            schedule = Harness.TRUNCATED_PERIODS_1_2,
            courseInfo = """{"code":200,"data":[{"jxbid":"JXB-C","kbid":"KB-C","skxq":4,"ksjc":"1","jsjc":"2","kssj":"08:30","jssj":"10:05"}]}""",
        )
        val outcome = harness.orchestrator.morningSync()
        val success = outcome as MorningSyncOutcome.Success

        val scheduled = success.schedule.items().single { it.kbid == "KB-C" }
        assertEquals("08:30", scheduled.kssj, "学期课表 kssj 保持 querySchedule 原文")
        assertEquals("09:15", scheduled.jssj, "unionWithCourseInfo 不得改写已有 jssj")

        assertEquals("08:30", success.todayCourses.single().kssj)
        assertEquals("10:05", success.todayCourses.single().jssj, "值班课表要用 queryCourseInfo 的完整下课时间")
        assertEquals(
            LocalDateTime.of(2026, 11, 26, 10, 10),
            success.spans.single().stopAt,
            "10:05 + afterMinutes 5 = 10:10：" + success.spans,
        )

        val snapshot = harness.store.loadDailySchedule(LocalDate.of(2026, 11, 26))
        assertNotNull(snapshot)
        assertEquals("10:05", snapshot!!.todayCourses.single().jssj, "快照里的今日课必须是值班用的完整时段")
        assertEquals(success.spans.single().stopAt, snapshot.spans.single().stopAt)

        harness.clock.setLocal(LocalDateTime.of(2026, 11, 26, 9, 30))
        harness.respondSigning(activityId = "activity_consec")
        val duty = harness.orchestrator.beginWindow(success.week, success.todayCourses)
        val step = duty.step()
        assertTrue(step is DutyStep.Signed, "09:30 仍在第 2 节窗口内，必须还能提交：" + step)
        assertEquals("activity_consec", (step as DutyStep.Signed).activityId)
        assertTrue(
            harness.transport.callsTo(SignerEndpoints.SIGN).isNotEmpty(),
            "09:30 必须真正打到 signin/sign",
        )
    }

    @Test
    @DisplayName("例行早间同步发 0 条 queryScheduleDetail：教师姓名留给首登与手动全学期拉取")
    fun morningSyncMakesNoQueryScheduleDetailCalls() = runBlocking {
        val courses = (1..40).joinToString(",") { index ->
            """{"kcm":"课$index","kbid":"KB-$index","jxbid":"JXB-$index","kssj":"08:30","jssj":"10:05",
               "jasmc":"BX-109","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周","jxblx":"1"}"""
        }
        val harness = Harness.classDay(
            schedule = """{"code":200,"data":{"theorySchedule":[$courses],"changeSchedule":[]}}""",
        )
        // 预置了详情响应也不该被问：这条断言证明的是「不发起请求」，不是「响应坏了」。
        harness.transport.respondOk(
            SignerEndpoints.QUERY_SCHEDULE_DETAIL,
            """{"code":200,"data":{"teacherInfo":[{"xm":"张三"}]}}""",
        )

        val outcome = harness.orchestrator.morningSync()
        val success = outcome as MorningSyncOutcome.Success
        assertEquals(
            0,
            harness.transport.callsTo(SignerEndpoints.QUERY_SCHEDULE_DETAIL).size,
            "例行早间同步必须发 0 条 schedule/queryScheduleDetail",
        )
        assertTrue(
            success.schedule.items().all { it.jsxm.isBlank() },
            "例行早间同步不再补教师姓名，姓名统一由首登 / 手动全学期拉取负责",
        )
        // 关键路径一个都不能少：业务会话保活、校历真实周次、本周课表、连堂下课时间。
        assertTrue(harness.transport.callsTo(SignerEndpoints.USER_INFO).isNotEmpty(), "业务会话保活被删了")
        assertTrue(harness.transport.callsTo(SignerEndpoints.SCHOOL_TIME).isNotEmpty(), "校历周次被删了")
        assertTrue(harness.transport.callsTo(SignerEndpoints.QUERY_SCHEDULE).isNotEmpty(), "本周课表被删了")
        assertTrue(harness.transport.callsTo(SignerEndpoints.QUERY_COURSE_INFO).isNotEmpty(), "queryCourseInfo 被删了")
    }

    @Test
    @DisplayName("早间同步不覆盖课表里已有的教师姓名（只读 querySchedule 原文）")
    fun morningSyncKeepsTeacherNamesComingFromQuerySchedule() = runBlocking {
        val harness = Harness.classDay(
            schedule = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"高等数学","kbid":"KB-1","jxbid":"JXB-1","kssj":"08:30","jssj":"10:05",
                 "jasmc":"BX-109","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周","jsxm":"王五"}
            ],"changeSchedule":[]}}""",
        )
        harness.transport.respondOk(
            SignerEndpoints.QUERY_SCHEDULE_DETAIL,
            """{"code":200,"data":{"teacherInfo":[{"xm":"张三"}]}}""",
        )

        val success = harness.orchestrator.morningSync() as MorningSyncOutcome.Success
        assertEquals("王五", success.schedule.items().single { it.jxbid == "JXB-1" }.jsxm)
        assertEquals(
            0,
            harness.transport.callsTo(SignerEndpoints.QUERY_SCHEDULE_DETAIL).size,
            "已有姓名的教学班也不该在例行早间同步里再问一次详情",
        )
    }

    @Test
    @DisplayName("queryCourseInfo 失败或未给出下课时间：连堂课仍按 jsjc 把值班窗口拉到第 2 节结束")
    fun consecutivePeriodEndFallbackWhenCourseInfoMissing() = runBlocking {
        data class Case(val name: String, val setup: () -> Harness)
        val cases = listOf(
            Case("HTTP 500") {
                val harness = Harness.classDay(schedule = Harness.TRUNCATED_PERIODS_1_2)
                harness.transport.respond(
                    SignerEndpoints.QUERY_COURSE_INFO,
                    RawProbeResponse(500, null, raw = "boom"),
                )
                harness
            },
            Case("未匹配") {
                Harness.classDay(
                    schedule = Harness.TRUNCATED_PERIODS_1_2,
                    courseInfo = """{"code":200,"data":[{"jxbid":"OTHER","kssj":"09:00","jssj":"11:00"}]}""",
                )
            },
            Case("缺 jssj") {
                Harness.classDay(
                    schedule = Harness.TRUNCATED_PERIODS_1_2,
                    courseInfo = """{"code":200,"data":[{"jxbid":"JXB-C","kbid":"KB-C","skxq":4,"ksjc":"1","jsjc":"2","kssj":"08:30"}]}""",
                )
            },
        )
        for (case in cases) {
            val harness = case.setup()
            val success = harness.orchestrator.morningSync() as MorningSyncOutcome.Success
            val scheduled = success.schedule.items().single { it.kbid == "KB-C" }
            assertEquals("09:15", scheduled.jssj, case.name + "：学期课表必须保留截断的 jssj")
            assertEquals(
                "10:05",
                success.todayCourses.single().jssj,
                case.name + "：值班课表应按第 2 节下课 10:05 延长",
            )
            assertEquals(
                LocalDateTime.of(2026, 11, 26, 10, 10),
                success.spans.single().stopAt,
                case.name + "：stopAt = 10:05 + 5min",
            )
        }
    }

    @Test
    @DisplayName("值班窗口兜底不改坏非法时间、跨零点、缺节次、单节课或更长的下课时间")
    fun dutyWindowFallbackDoesNotCorruptEdges() = runBlocking {
        val badTimes = Harness.classDay(
            schedule = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"坏时间","kbid":"KB-BAD","jxbid":"JXB-BAD","kssj":"bad","jssj":"bad",
                 "jasmc":"BX-109","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"}
            ],"changeSchedule":[]}}""",
        )
        assertTrue(
            badTimes.orchestrator.morningSync() is MorningSyncOutcome.Failed,
            "kssj/jssj 为 bad 时不得靠 jsjc 合成窗口",
        )

        val midnight = Harness.classDay(
            schedule = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"跨夜","kbid":"KB-N","jxbid":"JXB-N","kssj":"22:30","jssj":"00:30",
                 "jasmc":"BX-109","skxq":4,"ksjc":"10","jsjc":"11","zcmc":"1-16周"}
            ],"changeSchedule":[]}}""",
        )
        val midnightOk = midnight.orchestrator.morningSync() as MorningSyncOutcome.Success
        assertEquals("00:30", midnightOk.todayCourses.single().jssj, "跨零点窗口不得改写 jssj")
        assertEquals(
            LocalDateTime.of(2026, 11, 27, 0, 35),
            midnightOk.spans.single().stopAt,
            "跨零点 stopAt 仍是次日 00:35：" + midnightOk.spans,
        )

        val missingSections = Harness.classDay(
            schedule = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"无节次","kbid":"KB-M","jxbid":"JXB-M","kssj":"08:30","jssj":"09:15",
                 "jasmc":"BX-109","skxq":4,"ksjc":"","jsjc":"","zcmc":"1-16周"}
            ],"changeSchedule":[]}}""",
        )
        val missingOk = missingSections.orchestrator.morningSync() as MorningSyncOutcome.Success
        assertEquals("09:15", missingOk.todayCourses.single().jssj, "缺 ksjc/jsjc 时不得猜下课时间")
        assertEquals(LocalDateTime.of(2026, 11, 26, 9, 20), missingOk.spans.single().stopAt)

        val singlePeriod = Harness.classDay(
            schedule = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"单节","kbid":"KB-S","jxbid":"JXB-S","kssj":"08:30","jssj":"09:00",
                 "jasmc":"BX-109","skxq":4,"ksjc":"1","jsjc":"1","zcmc":"1-16周"}
            ],"changeSchedule":[]}}""",
        )
        val singleOk = singlePeriod.orchestrator.morningSync() as MorningSyncOutcome.Success
        assertEquals("09:00", singleOk.todayCourses.single().jssj, "单节课不得被拉到第 1 节标准下课 09:15")
        assertEquals(LocalDateTime.of(2026, 11, 26, 9, 5), singleOk.spans.single().stopAt)

        val longer = Harness.classDay(
            schedule = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"更长","kbid":"KB-L","jxbid":"JXB-L","kssj":"10:25","jssj":"12:15",
                 "jasmc":"BX-109","skxq":4,"ksjc":"3","jsjc":"4","zcmc":"1-16周"}
            ],"changeSchedule":[]}}""",
        )
        val longerOk = longer.orchestrator.morningSync() as MorningSyncOutcome.Success
        assertEquals("12:15", longerOk.todayCourses.single().jssj, "已有更长的 jssj 不得被缩成第 4 节 12:00")
        assertEquals(LocalDateTime.of(2026, 11, 26, 12, 20), longerOk.spans.single().stopAt)
    }

    @Test
    @DisplayName("并集把 future 教学班带进课表时，它们的教室不进活跃待配清单（#123 M6）")
    fun futureTermClassroomsStayOutOfPendingRooms() = runBlocking {
        // 本周（第 13 周）只有上午一节在 BX-109；info 侧追加一条第 20 周才上的课，
        // 教室是一间全新教室。它可以用「课表」看，但不该被写进本轮的待配清单。
        val harness = Harness.classDay(
            courseInfo = """{"code":200,"data":[{"list":[
                {"kbid":"KB-FUTURE","jxbid":"JXB-FUTURE","kcm":"远期课","jasmc":"QQ-909",
                 "skxq":2,"ksjc":"1","jsjc":"2","kssj":"08:30","jssj":"09:15","zcmc":"20周"}
            ]}]}""",
        )
        val outcome = harness.orchestrator.morningSync() as MorningSyncOutcome.Success

        assertTrue(
            outcome.schedule.items().any { it.kcm == "远期课" },
            "全学期并集要把它留在课表里：" + outcome.schedule.items().map { it.kcm },
        )
        assertTrue(
            outcome.pendingRooms.none { it == "QQ-909" },
            "远期教室不该进活跃待配清单：" + outcome.pendingRooms,
        )
        assertTrue(
            harness.store.config.rooms.none { it.jasmc == "QQ-909" },
            "远期教室更不该被写进用户配置",
        )
    }

    @Test
    @DisplayName("全学期并集：info 侧独有的本周教学班进课表，教师姓名一并带上并落进快照")
    fun unionAddsInfoOnlySlotWithTeacher() = runBlocking {
        val harness = Harness.classDay(
            courseInfo = """{"code":200,"data":[{"kch":"56050565","kxh":"01","kcm":"接口开发","list":[
                {"kbid":"KB-API","jxbid":"JXB-API","skxq":4,"ksjc":"9","jsjc":"11",
                 "kssj":"19:00","jssj":"21:25","jasmc":"BX-109","jsxm":"张三"}
            ]}]}""",
        )
        val outcome = harness.orchestrator.morningSync() as MorningSyncOutcome.Success

        val added = outcome.schedule.items().single { it.kbid == "KB-API" }
        assertEquals("接口开发", added.kcm)
        assertEquals("张三", added.jsxm)
        assertEquals("56050565", added.kch, "组级课号回退要生效")
        assertTrue(
            outcome.schedule.items().any { it.kbid == "KB-1" && it.jssj == "10:05" },
            "原有课表的时段不能被并集改写",
        )
        // #23 / Spec #21：内部拼数据过程行只留 logcat，不记日事件。
        // 真机屏内日志、记录页事件列与上报文本均不再展示，升级前存量由展示侧过滤。
        assertTrue(harness.store.eventsOf("course_info_merged").isEmpty())
        assertTrue(harness.store.eventsOf("course_info_teacher").isEmpty())
    }

    @Test
    @DisplayName("待配教室先并进 config 再排期：本轮的 window span 就带上 room=null 之外的信息")
    fun pendingRoomMergedBeforeSpans() = runBlocking {
        val harness = Harness.classDay(unknownLocation = true)
        val outcome = harness.orchestrator.morningSync() as MorningSyncOutcome.Success
        // 新发现 TY 后 config 里必须有它，且本轮 span 的 jasmc 是原始教室名。
        assertTrue(harness.store.config.rooms.any { it.jasmc == "TY-101" && it is RoomRule.Pending })
        assertEquals("TY-101", outcome.spans.first().courses.first().jasmc)
        assertNull(outcome.spans.first().courses.first().room, "待配教室还没有坐标，room 仍为 null")
    }

    @Test
    @DisplayName("无课日不因旧的待配教室弹高优横幅（Spec F25）")
    fun quietDayDoesNotSpamOldPendingRooms() = runBlocking {
        val harness = Harness.noClassDay()
        // 预置一条「昨天就扫到」的待配教室。
        harness.store.config = harness.store.config.copy(
            rooms = harness.store.config.rooms + RoomRule.Pending(jasmc = "TY-101"),
        )
        val before = harness.store.configSaves
        harness.orchestrator.morningSync()

        assertTrue(harness.notifier.alerts(AlertKind.UNCONFIGURED_ROOM).isEmpty(), "无课日不该弹待配横幅")
        assertEquals(before, harness.store.configSaves, "没有新增待配教室时不得重写配置")
    }

    @Test
    @DisplayName("跨进程冷唤醒：morningSync 写快照 -> 新实例读快照 + beginWindow 重载配置后仍能签")
    fun coldWakeupReadsSnapshotAndConfig() = runBlocking {
        val harness = Harness.classDay()
        val sync = harness.orchestrator.morningSync() as MorningSyncOutcome.Success
        val snapshot = harness.store.loadDailySchedule(LocalDate.of(2026, 11, 26))
        assertNotNull(snapshot, "早间同步成功必须写当日快照")
        assertEquals(13, snapshot!!.week)
        assertEquals(3, snapshot.todayCourses.size)

        // 模拟进程被杀：全新编排器，只有持久化状态。
        harness.store.config = harness.store.config.copy(acceptTypes = setOf("GENERAL"))
        harness.transport.respondOk(
            SignerEndpoints.CURRENT_LESSON,
            activityJson(activityId = "activity_cold", isEnd = false),
        )
        harness.transport.respondOk(
            SignerEndpoints.QUERY_SIGNIN_DETAIL,
            """{"code":200,"data":{"signStatus":0}}""",
        )
        harness.transport.respondOk(
            SignerEndpoints.SIGNIN_DETAIL,
            """{"code":200,"data":{"signinType":"GENERAL"}}""",
        )
        harness.transport.respondOk(SignerEndpoints.SIGN, """{"code":200}""")

        val revived = AttendanceOrchestrator(harness.transport, harness.clock, harness.store, harness.notifier)
        val loaded = harness.store.loadDailySchedule(LocalDate.of(2026, 11, 26))!!
        val duty = revived.beginWindow(loaded.week, loaded.todayCourses)
        val step = duty.step()
        assertTrue(step is DutyStep.Signed, "冷唤醒后必须还能签：" + step)
        assertEquals(13, harness.transport.callsTo(SignerEndpoints.CURRENT_LESSON).first().bodyField("week")?.toInt())
    }

    @Test
    @DisplayName("beginWindow 拒绝 week <= 0（静默漏签的根源）")
    fun beginWindowRequiresPositiveWeek() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        val error = runCatching { harness.orchestrator.beginWindow(0, emptyList()) }.exceptionOrNull()
        assertNotNull(error, "week=0 必须被拒绝")
        assertTrue(error is IllegalArgumentException, error.toString())
    }


    @Test
    @DisplayName("完整一轮：发现 -> 去重 -> 提交 -> 落盘 -> 高优成功告警")
    fun signsOneActivity() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        harness.respondSigning(activityId = "activity_1")

        val duty = harness.orchestrator.beginWindow(13, emptyList())
        val step = duty.step()

        assertEquals("activity_1", (step as DutyStep.Signed).activityId)
        assertTrue(harness.store.signed.containsKey("activity_1"), "签成功后必须落盘")
        val alert = harness.notifier.alerts(AlertKind.SIGN_SUCCESS).single()
        assertTrue(alert.body.contains("普通签到成功"), alert.body)
        assertTrue(alert.body.contains("BX-109"), alert.body)

        val submitted = harness.transport.callsTo(SignerEndpoints.SIGN).single()
        assertEquals("activity_1", submitted.bodyField("activityId"))
        assertEquals("", submitted.bodyField("code"), "GENERAL 的 code 必须是空串")
        assertEquals("30", submitted.bodyField("accuracy"))

        // checkAllowSign 必须在提交前发出，且带上坐标与 activityId。
        val probe = harness.transport.callsTo(SignerEndpoints.CHECK_ALLOW_SIGN).single()
        assertTrue(probe.path.contains("teachClassId=JXB-1"), probe.path)
        assertTrue(probe.path.contains("activityId=activity_1"), probe.path)
        assertTrue(probe.path.contains("latitude="), probe.path)
    }

    @Test
    @DisplayName("签上后通知我关闭：不发签到成功，但异常告警照发")
    fun notifyOnResultOffSuppressesSuccessOnly() = runBlocking {
        val harness = Harness.classDay(
            config = SignerConfig.builtIn().withRoomsConfirmed().copy(notifyOnResult = false),
        )
        harness.orchestrator.morningSync()
        harness.respondSigning(activityId = "activity_quiet", signinType = "SCAN")

        val duty = harness.orchestrator.beginWindow(13, emptyList())
        val step = duty.step()

        assertEquals("activity_quiet", (step as DutyStep.Signed).activityId)
        assertTrue(
            harness.notifier.alerts(AlertKind.SIGN_SUCCESS).isEmpty(),
            "关闭「签上后通知我」后不应发签到成功通知",
        )
        // 异常 / 需要处理的通知不受该开关影响：另起一轮让落盘失败，PERSIST_FAILED 仍要发。
        val failing = Harness.classDay(
            config = SignerConfig.builtIn().withRoomsConfirmed().copy(notifyOnResult = false),
        )
        failing.store.failOnMarkSigned = true
        failing.orchestrator.morningSync()
        failing.respondSigning(activityId = "activity_persist_quiet", signinType = "SCAN")
        failing.orchestrator.beginWindow(13, emptyList()).step()
        assertTrue(
            failing.notifier.alerts(AlertKind.PERSIST_FAILED).isNotEmpty(),
            "异常与需处理提醒必须始终可发",
        )
    }

    @Test
    @DisplayName("签到成功文案写清课程、教室与签到方式（扫码签到成功）")
    fun signSuccessCopyNamesCourseRoomAndMethod() = runBlocking {
        val harness = Harness.classDay(
            config = SignerConfig.builtIn().withRoomsConfirmed().copy(
                acceptTypes = setOf("GENERAL", "NUMBER", "SCAN"),
                notifyOnResult = true,
            ),
        )
        harness.orchestrator.morningSync()
        harness.respondSigning(activityId = "activity_scan", signinType = "SCAN")

        val duty = harness.orchestrator.beginWindow(13, emptyList())
        duty.step()

        val alert = harness.notifier.alerts(AlertKind.SIGN_SUCCESS).single()
        assertTrue(alert.body.contains("高等数学"), alert.body)
        assertTrue(alert.body.contains("BX-109"), alert.body)
        assertTrue(alert.body.contains("扫码签到成功"), alert.body)
        assertFalse(alert.body.contains("SCAN"), alert.body)
        assertFalse(alert.body.contains("考勤状态待同步"), alert.body)
    }

    @Test
    @DisplayName("服务端说不在时间仍照常发现与提交；状态与活动剩余秒只作为界面事实（#296）")
    fun serverNotInTimeDoesNotGatePolling() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        harness.respondSigning(activityId = "activity_1", leftSeconds = 540)
        harness.transport.respondOk(
            SignerEndpoints.CHECK_ALLOW_SIGN,
            """{"code":200,"data":{"status":"NOT_IN_TIME"}}""",
        )

        val duty = harness.orchestrator.beginWindow(13, emptyList())
        val step = duty.step()

        assertEquals("activity_1", (step as DutyStep.Signed).activityId, "状态不得门禁提交")
        assertEquals(ServerSignStatus.NOT_IN_TIME, duty.lastServerSignStatus)
        assertEquals(harness.clock.nowEpochMillis() + 540_000L, duty.lastActivityEndsAtEpochMillis, "到期时刻取自本次 signin/detail")
        assertEquals(1, harness.transport.callsTo(SignerEndpoints.SIGNIN_DETAIL).size, "不得另发请求取剩余时间")
    }

    @Test
    @DisplayName("没有进行中活动时不调用 checkAllowSign，也不留下服务端事实（#296 无活动不探测）")
    fun noActivityMeansNoAllowSignProbe() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        harness.transport.respondOk(
            SignerEndpoints.CURRENT_LESSON,
            """{"code":200,"data":{"activityList":[]}}""",
        )

        val duty = harness.orchestrator.beginWindow(13, emptyList())
        assertEquals(DutyStep.Idle(), duty.step())

        assertTrue(harness.transport.callsTo(SignerEndpoints.CHECK_ALLOW_SIGN).isEmpty(), "无活动不得新增探测")
        assertNull(duty.lastServerSignStatus)
        assertNull(duty.lastActivityEndsAtEpochMillis)
    }

    @Test
    @DisplayName("签到成功后跨轮仍保留活动事实；活动结束才清空（#296）")
    fun activityFactsSurviveAfterSigningUntilActivityEnds() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        harness.respondSigning(activityId = "activity_1", leftSeconds = 540)
        harness.transport.respondOk(
            SignerEndpoints.CHECK_ALLOW_SIGN,
            """{"code":200,"data":{"status":"NOT_IN_TIME"}}""",
        )

        val duty = harness.orchestrator.beginWindow(13, emptyList())
        assertEquals("activity_1", (duty.step() as DutyStep.Signed).activityId)
        val endsAt = duty.lastActivityEndsAtEpochMillis
        assertNotNull(endsAt)
        assertEquals(ServerSignStatus.NOT_IN_TIME, duty.lastServerSignStatus)

        // 第 2 轮：同一活动仍在进行、本地已签 —— 不再探测，但事实必须原样保留。
        assertEquals(DutyStep.Idle(), duty.step())
        assertEquals(ServerSignStatus.NOT_IN_TIME, duty.lastServerSignStatus, "已签轮次不得丢掉服务端状态")
        assertEquals(endsAt, duty.lastActivityEndsAtEpochMillis, "已签轮次不得丢掉活动到期时刻")
        assertEquals(
            1,
            harness.transport.callsTo(SignerEndpoints.CHECK_ALLOW_SIGN).size,
            "已签轮次不得为展示重新探测",
        )

        // 第 3 轮：活动自然结束（选择不到活动）—— 清空，账本随后写 null，首页回退本地倒计时。
        harness.transport.respondOk(
            SignerEndpoints.CURRENT_LESSON,
            """{"code":200,"data":{"activityList":[]}}""",
        )
        assertEquals(DutyStep.Idle(), duty.step())
        assertNull(duty.lastServerSignStatus)
        assertNull(duty.lastActivityEndsAtEpochMillis)
    }

    @Test
    @DisplayName("失败轮次（没问到）不得清掉已签活动事实；恢复后仍保留（#296）")
    fun failedRoundKeepsSignedActivityFacts() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        harness.respondSigning(activityId = "activity_1", leftSeconds = 540)
        harness.transport.respondOk(
            SignerEndpoints.CHECK_ALLOW_SIGN,
            """{"code":200,"data":{"status":"NOT_IN_TIME"}}""",
        )
        val duty = harness.orchestrator.beginWindow(13, emptyList())
        assertEquals("activity_1", (duty.step() as DutyStep.Signed).activityId)
        val endsAt = duty.lastActivityEndsAtEpochMillis

        // 第 2 轮：所有 queryCurrentLesson 传输失败 —— 「没问到」不等于「没有活动」。
        harness.transport.respondTransportError(SignerEndpoints.CURRENT_LESSON)
        assertEquals(DutyStep.Idle(), duty.step())
        assertEquals(ServerSignStatus.NOT_IN_TIME, duty.lastServerSignStatus, "失败轮次必须保留上一轮事实")
        assertEquals(endsAt, duty.lastActivityEndsAtEpochMillis)

        // 第 3 轮：网络恢复，同一活动仍在且本地已签 —— 不会重跑执行器，事实必须仍在。
        harness.transport.respondOk(
            SignerEndpoints.CURRENT_LESSON,
            activityJson(activityId = "activity_1", isEnd = false),
        )
        assertEquals(DutyStep.Idle(), duty.step())
        assertEquals(ServerSignStatus.NOT_IN_TIME, duty.lastServerSignStatus)
        assertEquals(endsAt, duty.lastActivityEndsAtEpochMillis)
    }

    @Test
    @DisplayName("换活动 A→B 时事实换成 B；服务器已签的新活动不得沿用 B 的到期时刻（#296）")
    fun newActivityRebindsFacts() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        harness.respondSigning(activityId = "activity_A", leftSeconds = 540)
        harness.transport.respondOk(
            SignerEndpoints.CHECK_ALLOW_SIGN,
            """{"code":200,"data":{"status":"NOT_IN_TIME"}}""",
        )
        val duty = harness.orchestrator.beginWindow(13, emptyList())
        assertEquals("activity_A", (duty.step() as DutyStep.Signed).activityId)

        // 第 2 轮：换成 B，B 未签，探到 IS_ALLOW / 剩 300 秒。
        harness.transport.respondOk(
            SignerEndpoints.CURRENT_LESSON,
            activityJson(activityId = "activity_B", isEnd = false),
        )
        harness.transport.respondOk(SignerEndpoints.QUERY_SIGNIN_DETAIL, """{"code":200,"data":{"signStatus":0}}""")
        harness.transport.respondOk(
            SignerEndpoints.SIGNIN_DETAIL,
            """{"code":200,"data":{"signinType":"GENERAL","leftSeconds":300}}""",
        )
        harness.transport.respondOk(
            SignerEndpoints.CHECK_ALLOW_SIGN,
            """{"code":200,"data":{"status":"IS_ALLOW"}}""",
        )
        harness.transport.respondOk(SignerEndpoints.SIGN, """{"code":200}""")
        assertEquals("activity_B", (duty.step() as DutyStep.Signed).activityId)
        assertEquals(ServerSignStatus.ALLOW, duty.lastServerSignStatus, "事实必须换成 B 的状态")
        assertEquals(
            harness.clock.nowEpochMillis() + 300_000L,
            duty.lastActivityEndsAtEpochMillis,
            "事实必须换成 B 的到期时刻",
        )

        // 第 3 轮：换成服务器已签的 C。执行器在 signin/detail 之前就返回，
        // B 的到期时刻不得残留：换活动必须清空并改绑。
        harness.transport.respondOk(
            SignerEndpoints.CURRENT_LESSON,
            activityJson(activityId = "activity_C", isEnd = false),
        )
        harness.transport.respondOk(
            SignerEndpoints.CHECK_ALLOW_SIGN,
            """{"code":200,"data":{"status":"SIGN_LIMIT_OVER"}}""",
        )
        harness.transport.respondOk(SignerEndpoints.QUERY_SIGNIN_DETAIL, """{"code":200,"data":{"signStatus":1}}""")
        assertEquals(DutyStep.Idle(), duty.step())
        assertEquals(ServerSignStatus.LIMIT_OVER, duty.lastServerSignStatus)
        assertNull(duty.lastActivityEndsAtEpochMillis, "换活动后不得沿用上一个活动的到期时刻")
    }

    @Test
    @DisplayName("checkAllowSign 在 querySigninDetail 之前发出（Spec F15）")
    fun checkAllowSignRunsBeforeDedupProbe() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        harness.respondSigning(activityId = "activity_1")
        harness.orchestrator.beginWindow(13, emptyList()).step()

        val paths = harness.transport.calls.map { it.path }
        val allowIndex = paths.indexOfFirst { it.contains("checkAllowSign") }
        val dedupIndex = paths.indexOfFirst { it.startsWith(SignerEndpoints.QUERY_SIGNIN_DETAIL) }
        assertTrue(allowIndex >= 0 && dedupIndex >= 0, paths.toString())
        assertTrue(allowIndex < dedupIndex, "checkAllowSign 必须在 querySigninDetail 之前：" + paths)
    }

    @Test
    @DisplayName("本地已签或服务端已签都必须跳过，不重复提交")
    fun skipsAlreadySigned() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        harness.store.signed["activity_local"] = SignRecord("activity_local", 0L)

        harness.transport.respondOk(
            SignerEndpoints.CURRENT_LESSON,
            activityJson(activityId = "activity_local", isEnd = false),
        )
        val duty = harness.orchestrator.beginWindow(13, emptyList())
        assertEquals(DutyStep.Idle(), duty.step())
        assertTrue(harness.transport.callsTo(SignerEndpoints.SIGN).isEmpty(), "本地已签不该再提交")

        harness.transport.respondOk(
            SignerEndpoints.CURRENT_LESSON,
            activityJson(activityId = "activity_server", isEnd = false),
        )
        harness.transport.respondOk(
            SignerEndpoints.QUERY_SIGNIN_DETAIL,
            """{"code":200,"data":{"signStatus":1}}""",
        )
        assertEquals(DutyStep.Idle(), duty.step())
        assertTrue(harness.transport.callsTo(SignerEndpoints.SIGN).isEmpty(), "服务端已签不该再提交")
    }

    @Test
    @DisplayName("服务端已签走到收口：记成已签，摘要不说未发起，不发漏签")
    fun serverAlreadySignedClosesWithoutMissedAlert() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        harness.transport.respondOk(
            SignerEndpoints.CURRENT_LESSON,
            activityJson(activityId = "activity_server", isEnd = false),
        )
        harness.transport.respondOk(
            SignerEndpoints.QUERY_SIGNIN_DETAIL,
            """{"code":200,"data":{"signStatus":1}}""",
        )
        val duty = harness.orchestrator.beginWindow(13, emptyList())
        assertEquals(DutyStep.Idle(), duty.step())
        assertTrue(harness.store.signed.containsKey("activity_server"), "服务端已签必须落进本地已签")
        assertEquals("SERVER", harness.store.signed.getValue("activity_server").signType)
        assertTrue(harness.store.eventsOf("server_already_signed").isNotEmpty())
        assertTrue(harness.transport.callsTo(SignerEndpoints.SIGN).isEmpty())

        val closed = duty.close()
        assertTrue(closed.activityDiscovered)
        assertTrue(closed.signedSuccess, "服务端已签必须算成功，否则收口会响漏签")
        val summary = harness.notifier.summaries().last()
        assertTrue(summary.body.contains("服务端已经签过"), summary.body)
        assertFalse(summary.body.contains("未发起签到"))
        assertTrue(harness.notifier.allText().none { it.contains("漏签") })
    }

    @Test
    @DisplayName("去重未知（INVALID）时 fail closed：跳过提交，绝不标记已签")
    fun dedupInvalidFailsClosed() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        harness.transport.respondOk(
            SignerEndpoints.CURRENT_LESSON,
            activityJson(activityId = "activity_unknown", isEnd = false),
        )
        harness.transport.respondOk(
            SignerEndpoints.QUERY_SIGNIN_DETAIL,
            """{"code":200,"data":{"signStatus":true}}""",
        )
        val duty = harness.orchestrator.beginWindow(13, emptyList())
        val step = duty.step()

        assertTrue(step is DutyStep.Skipped, "去重未知必须跳过，实际：" + step)
        assertTrue(harness.transport.callsTo(SignerEndpoints.SIGN).isEmpty(), "不得提交")
        assertFalse(harness.store.signed.containsKey("activity_unknown"), "不得标记已签")
        assertTrue(
            harness.notifier.alerts(AlertKind.DEDUP_UNKNOWN).isEmpty(),
            "六类失败已由日级合并通知承载，不能再单独发旧告警",
        )
        assertEquals(
            SignFailureReason.UNKNOWN_STATUS,
            harness.store.failures.getValue("activity_unknown").reason,
        )
    }

    @Test
    @DisplayName("signStatus 是浮点 1.0 / 0.0：INVALID（对齐 Python 的 isinstance(int)）")
    fun floatSignStatusIsInvalid() {
        assertEquals(
            "INVALID",
            SigninDetail.stateNameOf(SigninDetail.normalize(mapOf("signStatus" to 1.0))),
        )
        assertEquals(
            "INVALID",
            SigninDetail.stateNameOf(SigninDetail.normalize(mapOf("signStatus" to 0.0))),
        )
    }

    @Test
    @DisplayName("签到方式不在白名单：拒绝提交 + 失败事实（旧高优告警不再单独发）")
    fun refusesUnacceptedSignType() = runBlocking {
        val harness = Harness.classDay(
            config = SignerConfig.builtIn().withRoomsConfirmed().copy(acceptTypes = setOf("GENERAL")),
        )
        harness.orchestrator.morningSync()
        harness.transport.respondOk(
            SignerEndpoints.CURRENT_LESSON,
            activityJson(activityId = "activity_number", isEnd = false),
        )
        harness.transport.respondOk(
            SignerEndpoints.QUERY_SIGNIN_DETAIL,
            """{"code":200,"data":{"signStatus":0}}""",
        )
        harness.transport.respondOk(
            SignerEndpoints.SIGNIN_DETAIL,
            """{"code":200,"data":{"signinType":"NUMBER","numcode":"1234"}}""",
        )
        val duty = harness.orchestrator.beginWindow(13, emptyList())
        val step = duty.step()

        assertTrue(step is DutyStep.Skipped)
        assertTrue(harness.transport.callsTo(SignerEndpoints.SIGN).isEmpty())
        assertTrue(
            harness.notifier.alerts(AlertKind.UNSUPPORTED_SIGN_TYPE).isEmpty(),
            "六类失败已由日级合并通知承载，不能再单独发旧告警",
        )
        val failure = harness.store.failures.getValue("activity_number")
        assertEquals(SignFailureReason.UNSUPPORTED_SIGN_TYPE, failure.reason)
        assertTrue(failure.detail.contains("signinType=NUMBER"), failure.detail)
    }

    @Test
    @DisplayName("未配置教室：拒绝盲签 + 失败事实（旧高优告警不再单独发）")
    fun refusesUnconfiguredRoom() = runBlocking {
        // TY-101 的课是 10:25-12:00，时钟要落在它的可签时段内。
        val harness = Harness.classDay(
            unknownLocation = true,
            clockLocal = LocalDateTime.of(2026, 11, 26, 10, 30),
        )
        harness.orchestrator.morningSync()
        // 早间同步自己会为待配教室发一条横幅；这里只验本轮拒签路径，先清空。
        harness.notifier.notifications.clear()
        harness.respondSigning(activityId = "activity_ty", signinType = "GENERAL")
        val duty = harness.orchestrator.beginWindow(13, emptyList())
        val step = duty.step()

        assertTrue(step is DutyStep.Skipped, "实际：" + step)
        assertTrue(harness.transport.callsTo(SignerEndpoints.SIGN).isEmpty(), "兜底默认关闭，绝不盲签")
        assertTrue(
            harness.notifier.alerts(AlertKind.UNCONFIGURED_ROOM).isEmpty(),
            "六类失败已由日级合并通知承载，不能再单独发旧告警",
        )
        val failure = harness.store.failures.values.single()
        assertEquals(SignFailureReason.UNCONFIGURED_ROOM, failure.reason)
        assertEquals("TY-101", failure.roomName)
    }

    @Test
    @DisplayName("#152 冷启动空配置：已知楼栋的课无需先确认教室即可发现并实签")
    fun coldStartSignsKnownBuildingCourse() = runBlocking {
        // 真正的冷启动：教室表为空、没有兜底点、一间都没确认。
        val coldStart = SignerConfig(dutyEnabled = true, rooms = emptyList(), allowFallback = false)
        val harness = Harness.classDay(config = coldStart)
        val outcome = harness.orchestrator.morningSync() as MorningSyncOutcome.Success
        // 这份课表里另有 TY-101 / 体育馆（确实未知），它们该进待配；BX-109 不该。
        assertEquals(listOf("TY-101", "体育馆"), outcome.pendingRooms)
        val pendingBodies = harness.notifier.alerts(AlertKind.UNCONFIGURED_ROOM).joinToString(" ") { it.body }
        assertFalse(pendingBodies.contains("BX-109"), "已知楼栋的课（BX-109）不该被报教室未配：" + pendingBodies)
        assertTrue(pendingBodies.contains("教学楼位置"), pendingBodies)
        assertFalse(pendingBodies.contains("确认位置"))

        harness.respondSigning(activityId = "activity_cold")
        val step = harness.orchestrator.beginWindow(13, emptyList()).step()
        assertTrue(step is DutyStep.Signed, "冷启动必须能签上，实际：" + step)
        val submitted = harness.transport.callsTo(SignerEndpoints.SIGN).single()
        // 红证明：提交坐标必须是楼栋的 WGS-84 纠偏点，不是 buildings.js 的 GCJ-02 标注点。
        val bx = BuildingRegistry.all.first { it.name == "博学楼" }
        assertEquals(bx.submitLatitude, submitted.bodyField("latitude")!!.toDouble(), 1e-9)
        assertEquals(bx.submitLongitude, submitted.bodyField("longitude")!!.toDouble(), 1e-9)
        assertTrue(harness.store.eventsOf("room_building_estimate").isNotEmpty(), "必须留下楼栋估算事件")
    }

    @Test
    @DisplayName("#152 认不出楼栋的课仍然拒签并留下清晰事件，不影响同窗口的已知楼栋课")
    fun unknownLocationStillBlocksWhileKnownBuildingSigns() = runBlocking {
        val harness = Harness.classDay(
            config = SignerConfig(dutyEnabled = true, rooms = emptyList(), allowFallback = false),
            schedule = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"新楼课程","kbid":"KB-9","jxbid":"JXB-9","kssj":"08:30","jssj":"10:05",
                 "jasmc":"TY-101","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"},
                {"kcm":"高等数学","kbid":"KB-1","jxbid":"JXB-1","kssj":"08:30","jssj":"10:05",
                 "jasmc":"BX-109","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"}
            ],"changeSchedule":[]}}""",
        )
        val outcome = harness.orchestrator.morningSync() as MorningSyncOutcome.Success
        assertEquals(listOf("TY-101"), outcome.pendingRooms, "只有认不出楼栋的那门进待配")
        harness.respondSigning(activityId = "activity_mixed")
        val duty = harness.orchestrator.beginWindow(13, emptyList())
        val steps = listOf(duty.step(), duty.step())
        assertTrue(steps.any { it is DutyStep.Signed }, "已知楼栋必须签上：" + steps)
        val blocked = harness.notifier.alerts(AlertKind.UNCONFIGURED_ROOM)
        assertTrue(blocked.isNotEmpty(), "拒签必须留告警")
        assertEquals(
            DeepLinkTarget.RoomPicker("TY-101"),
            blocked.first().deepLink,
            "拒签必须给到地图选点入口",
        )
    }

    @Test
    @DisplayName("#160 编排签到模拟：内置 BS-241 忽略旧单间坐标并提交楼栋 WGS-84 坐标；未匹配课程拒签并带 RoomPicker 目标")
    fun buildingCoordsSubmittedAndUnmatchedRefuseWithRoomPicker() = runBlocking {
        val bs = BuildingRegistry.all.first { it.name == "博识楼" }
        val legacyOverrideConfig = SignerConfig(
            dutyEnabled = true,
            rooms = listOf(
                RoomRule.Configured("BS-241", latitude = 30.1111, longitude = 103.1111, accuracy = 20, verified = true),
            ),
            confirmedRooms = setOf("BS-241"),
            allowFallback = false,
        )
        val harness = Harness.classDay(
            config = legacyOverrideConfig,
            schedule = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"组成原理","kbid":"KB-BS","jxbid":"JXB-BS","kssj":"08:30","jssj":"10:05",
                 "jasmc":"BS-241","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"},
                {"kcm":"体育课","kbid":"KB-GYM","jxbid":"JXB-GYM","kssj":"10:25","jssj":"12:00",
                 "jasmc":"体育馆","skxq":4,"ksjc":"3","jsjc":"4","zcmc":"1-16周"},
                {"kcm":"工程训练","kbid":"KB-CODE","jxbid":"JXB-CODE","kssj":"14:00","jssj":"15:35",
                 "jasmc":"ASLX1109","skxq":4,"ksjc":"5","jsjc":"6","zcmc":"1-16周"}
            ],"changeSchedule":[]}}""",
        )
        harness.orchestrator.morningSync()
        harness.notifier.notifications.clear()

        harness.clock.setLocal(LocalDateTime.of(2026, 11, 26, 8, 40))
        harness.respondSigning(activityId = "activity_bs241")
        val step1 = harness.orchestrator.beginWindow(13, emptyList()).step()
        assertTrue(step1 is DutyStep.Signed, "BS-241 必须走预设博识楼坐标直接签上，实际：$step1")
        val submitted = harness.transport.callsTo(SignerEndpoints.SIGN).single()
        assertEquals(bs.submitLatitude, submitted.bodyField("latitude")!!.toDouble(), 1e-9)
        assertEquals(bs.submitLongitude, submitted.bodyField("longitude")!!.toDouble(), 1e-9)

        harness.clock.setLocal(LocalDateTime.of(2026, 11, 26, 10, 35))
        harness.respondSigning(activityId = "activity_gym")
        val step2 = harness.orchestrator.beginWindow(13, emptyList()).step()
        assertTrue(step2 is DutyStep.Skipped, "体育馆未绑定必须拒签，实际：$step2")

        harness.clock.setLocal(LocalDateTime.of(2026, 11, 26, 14, 10))
        harness.respondSigning(activityId = "activity_aslx")
        val step3 = harness.orchestrator.beginWindow(13, emptyList()).step()
        assertTrue(step3 is DutyStep.Skipped, "ASLX1109 未绑定必须拒签，实际：$step3")

        assertTrue(
            harness.notifier.alerts(AlertKind.UNCONFIGURED_ROOM).isEmpty(),
            "六类失败已由日级合并通知承载，不能再单独发旧告警",
        )
        assertEquals(
            setOf("体育馆", "ASLX1109"),
            harness.store.failures.values
                .filter { it.reason == SignFailureReason.UNCONFIGURED_ROOM }
                .map { it.roomName }
                .toSet(),
            "未匹配课程拒签后要留下对应的失败事实",
        )
    }

    @Test
    @DisplayName("#160 编排签到模拟：绑定 TY 前缀后 TY-203 通过；绑定 ASLX1109 后只放行 ASLX1109 而非 ASLX1108")
    fun manualPrefixAndExactNameRulesDriveOrchestratorSigning() = runBlocking {
        val manualConfig = SignerConfig(
            dutyEnabled = true,
            allowFallback = false,
            manualBindings = listOf(
                LocationBinding(
                    kind = LocationBindingKind.PREFIX,
                    key = "TY",
                    buildingName = "体育馆",
                    latitude = 30.5691,
                    longitude = 103.9615,
                    verified = true,
                ),
                LocationBinding(
                    kind = LocationBindingKind.EXACT_NAME,
                    key = "ASLX1109",
                    buildingName = "博识楼",
                    latitude = 30.5684,
                    longitude = 103.9708,
                    verified = true,
                ),
            ),
        )
        val harness = Harness.classDay(
            config = manualConfig,
            schedule = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"新楼实验","kbid":"KB-TY","jxbid":"JXB-TY","kssj":"08:30","jssj":"10:05",
                 "jasmc":"TY-203","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"},
                {"kcm":"代码课甲","kbid":"KB-A9","jxbid":"JXB-A9","kssj":"10:25","jssj":"12:00",
                 "jasmc":"ASLX1109","skxq":4,"ksjc":"3","jsjc":"4","zcmc":"1-16周"},
                {"kcm":"代码课乙","kbid":"KB-A8","jxbid":"JXB-A8","kssj":"14:00","jssj":"15:35",
                 "jasmc":"ASLX1108","skxq":4,"ksjc":"5","jsjc":"6","zcmc":"1-16周"}
            ],"changeSchedule":[]}}""",
        )
        harness.orchestrator.morningSync()
        harness.notifier.notifications.clear()

        harness.clock.setLocal(LocalDateTime.of(2026, 11, 26, 8, 40))
        harness.respondSigning(activityId = "activity_ty203")
        val step1 = harness.orchestrator.beginWindow(13, emptyList()).step()
        assertTrue(step1 is DutyStep.Signed, "TY-203 必须命中 TY 前缀规则签上，实际：$step1")

        harness.clock.setLocal(LocalDateTime.of(2026, 11, 26, 10, 35))
        harness.respondSigning(activityId = "activity_aslx1109")
        val step2 = harness.orchestrator.beginWindow(13, emptyList()).step()
        assertTrue(step2 is DutyStep.Signed, "ASLX1109 必须命中原名规则签上，实际：$step2")

        harness.clock.setLocal(LocalDateTime.of(2026, 11, 26, 14, 10))
        harness.respondSigning(activityId = "activity_aslx1108")
        val step3 = harness.orchestrator.beginWindow(13, emptyList()).step()
        assertTrue(step3 is DutyStep.Skipped, "ASLX1108 未绑定必须继续拒签，实际：$step3")

        val submitted = harness.transport.callsTo(SignerEndpoints.SIGN)
        assertEquals(2, submitted.size)
        assertEquals(30.5691, submitted[0].bodyField("latitude")!!.toDouble(), 1e-9)
        assertEquals(30.5684, submitted[1].bodyField("latitude")!!.toDouble(), 1e-9)
        assertTrue(
            harness.notifier.alerts(AlertKind.UNCONFIGURED_ROOM).isEmpty(),
            "六类失败已由日级合并通知承载，不能再单独发旧告警",
        )
        assertEquals(
            "ASLX1108",
            harness.store.failures.getValue("activity_aslx1108").roomName,
        )
    }

    @Test
    @DisplayName("jasmc == jasdm：永久数据缺陷阻断 + 高优告警")
    fun sameRoomNameAndCodeIsBlocked() = runBlocking {
        val harness = Harness.classDay(
            schedule = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"缺陷课","kbid":"KB-D","jxbid":"JXB-D","kssj":"08:30","jssj":"10:05",
                 "jasmc":"BSJK0012","jasdm":"BSJK0012","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"}
            ],"changeSchedule":[]}}""",
        )
        harness.orchestrator.morningSync()
        harness.respondSigning(activityId = "activity_defect", signinType = "GENERAL")

        val step = harness.orchestrator.beginWindow(13, emptyList()).step()
        assertTrue(step is DutyStep.Skipped, "实际：" + step)
        assertTrue(harness.transport.callsTo(SignerEndpoints.SIGN).isEmpty(), "不得用不可信坐标提交")
        assertTrue(harness.notifier.alerts(AlertKind.DATA_DEFECT).isNotEmpty(), "必须有永久缺陷告警")
        assertTrue(harness.store.eventsOf("jasmc_jasdm_equal").isNotEmpty())
    }

    @Test
    @DisplayName("leftSeconds <= 0：跳过过期活动，不发提交")
    fun expiredActivityIsSkipped() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        harness.transport.respondOk(
            SignerEndpoints.CURRENT_LESSON,
            activityJson(activityId = "activity_expired", isEnd = false),
        )
        harness.transport.respondOk(
            SignerEndpoints.QUERY_SIGNIN_DETAIL,
            """{"code":200,"data":{"signStatus":0}}""",
        )
        harness.transport.respondOk(
            SignerEndpoints.SIGNIN_DETAIL,
            """{"code":200,"data":{"signinType":"GENERAL","leftSeconds":0}}""",
        )
        val step = harness.orchestrator.beginWindow(13, emptyList()).step()

        assertTrue(step is DutyStep.Skipped, "实际：" + step)
        assertTrue(harness.transport.callsTo(SignerEndpoints.SIGN).isEmpty(), "过期活动不得提交")
        assertTrue(harness.store.eventsOf("activity_expired").isNotEmpty())
    }

    @Test
    @DisplayName("多课窗口：第一门被永久阻断时，第二门仍然能签上（Spec F1）")
    fun blockedFirstCourseDoesNotStarveSecond() = runBlocking {
        val harness = Harness.classDay(
            schedule = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"被挡住的课","kbid":"KB-B1","jxbid":"JXB-B1","kssj":"08:30","jssj":"10:05",
                 "jasmc":"TY-101","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"},
                {"kcm":"能签的课","kbid":"KB-B2","jxbid":"JXB-B2","kssj":"08:30","jssj":"10:05",
                 "jasmc":"BX-109","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"}
            ],"changeSchedule":[]}}""",
        )
        harness.orchestrator.morningSync()
        // 两门课都返回同一个活动；第一门（TY-101）会被「待配教室」挡住。
        harness.transport.respond(
            SignerEndpoints.CURRENT_LESSON,
            harness.transport.ok(activityJson(activityId = "activity_multi", isEnd = false)),
        )
        harness.transport.respondOk(
            SignerEndpoints.QUERY_SIGNIN_DETAIL,
            """{"code":200,"data":{"signStatus":0}}""",
        )
        harness.transport.respondOk(
            SignerEndpoints.SIGNIN_DETAIL,
            """{"code":200,"data":{"signinType":"GENERAL"}}""",
        )
        harness.transport.respondOk(SignerEndpoints.SIGN, """{"code":200}""")

        val duty = harness.orchestrator.beginWindow(13, emptyList())
        val step = duty.step()
        assertTrue(step is DutyStep.Signed, "第二门课必须还能签，实际：" + step)
        assertEquals("activity_multi", (step as DutyStep.Signed).activityId)
        assertEquals(2, harness.transport.callsTo(SignerEndpoints.CURRENT_LESSON).size, "两门课都该被轮询到")
    }

    @Test
    @DisplayName("同一阻断在窗口内只告警一次（8 秒轮询不刷屏）")
    fun repeatedBlocksAlertOnce() = runBlocking {
        val harness = Harness.classDay(unknownLocation = true)
        harness.orchestrator.morningSync()
        harness.respondSigning(activityId = "activity_spam", signinType = "GENERAL")
        val duty = harness.orchestrator.beginWindow(13, emptyList())

        duty.step()
        duty.step()
        duty.step()
        assertEquals(
            1,
            harness.notifier.alerts(AlertKind.UNCONFIGURED_ROOM).size,
            "同一个 (活动, 阻断类别) 只该告警一次",
        )
    }

    @Test
    @DisplayName("落盘失败：本轮中止 + PERSIST_FAILED 告警；后续 step 直接 Idle")
    fun persistFailureAbortsWindow() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        harness.store.failOnMarkSigned = true
        harness.respondSigning(activityId = "activity_persist")

        val duty = harness.orchestrator.beginWindow(13, emptyList())
        val step = duty.step()

        assertTrue(step is DutyStep.PersistFailed, "实际：" + step)
        assertTrue((step as DutyStep.PersistFailed).shouldHaltWindow, "落盘失败必须终止窗口")
        assertFalse(harness.store.signed.containsKey("activity_persist"))
        assertTrue(harness.notifier.alerts(AlertKind.SIGN_SUCCESS).isEmpty(), "落盘失败不得发成功横幅")
        assertTrue(harness.notifier.alerts(AlertKind.PERSIST_FAILED).isNotEmpty(), "必须发 PERSIST_FAILED 告警")
        assertEquals(DutyStep.Idle(), duty.step(), "落盘失败后该窗口必须停止推进")
    }

    @Test
    @DisplayName("日事件写入失败不得吞掉 PersistFailed / Signed（Spec P0-8）")
    fun eventWriteFailureDoesNotHideOutcome() = runBlocking {
        val persistHarness = Harness.classDay()
        persistHarness.orchestrator.morningSync()
        persistHarness.store.failOnMarkSigned = true
        persistHarness.store.failOnAppendEvent = true
        persistHarness.respondSigning(activityId = "activity_persist2")
        val failedStep = persistHarness.orchestrator.beginWindow(13, emptyList()).step()
        assertTrue(failedStep is DutyStep.PersistFailed, "实际：" + failedStep)

        val signedHarness = Harness.classDay()
        signedHarness.orchestrator.morningSync()
        signedHarness.store.failOnAppendEvent = true
        signedHarness.respondSigning(activityId = "activity_signed2")
        val signedStep = signedHarness.orchestrator.beginWindow(13, emptyList()).step()
        assertTrue(signedStep is DutyStep.Signed, "实际：" + signedStep)
    }

    @Test
    @DisplayName("同一节课值守到窗口关闭：第二次点名（activity_2）也能签上")
    fun signsSecondRollCallInSameWindow() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()

        harness.transport.respond(
            SignerEndpoints.CURRENT_LESSON,
            harness.transport.ok(activityJson(activityId = "activity_1", isEnd = false)),
            harness.transport.ok(activityJson(activityId = "activity_2", isEnd = false)),
        )
        harness.transport.respondOk(
            SignerEndpoints.QUERY_SIGNIN_DETAIL,
            """{"code":200,"data":{"signStatus":0}}""",
        )
        harness.transport.respondOk(
            SignerEndpoints.SIGNIN_DETAIL,
            """{"code":200,"data":{"signinType":"GENERAL"}}""",
        )
        harness.transport.respondOk(SignerEndpoints.SIGN, """{"code":200}""")

        val duty = harness.orchestrator.beginWindow(13, emptyList())
        assertEquals("activity_1", (duty.step() as DutyStep.Signed).activityId)
        assertEquals("activity_2", (duty.step() as DutyStep.Signed).activityId)
        assertEquals(listOf("activity_1", "activity_2"), duty.signedActivityIds.toList())
        assertEquals(2, harness.notifier.alerts(AlertKind.SIGN_SUCCESS).size)
    }

    @Test
    @DisplayName("窗口过滤：不在可签时段内的课程不会被轮询（Spec P0-7）")
    fun outOfWindowCoursesAreNotPolled() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        harness.clock.setLocal(LocalDateTime.of(2026, 11, 26, 23, 30))
        harness.transport.respondOk(SignerEndpoints.CURRENT_LESSON, """{"code":200,"data":{"activityList":[]}}""")

        val duty = harness.orchestrator.beginWindow(13, emptyList())
        assertEquals(DutyStep.Idle(), duty.step())
        assertTrue(
            harness.transport.callsTo(SignerEndpoints.CURRENT_LESSON).isEmpty(),
            "深夜没有课在窗口内，不该发 queryCurrentLesson",
        )
    }

    @Test
    @DisplayName("进窗发一条 DEFAULT（非静默）摘要 + 常驻条（Spec F4）")
    fun beginWindowPostsDefaultSummary() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        val duty = harness.orchestrator.beginWindow(13, emptyList())

        val entry = harness.notifier.summaries().last()
        assertEquals("到时间了 · 开始自动签到", entry.title)
        assertFalse(entry.silent, "进窗摘要必须是 DEFAULT 档（silent=false）")
        assertNotNull(harness.notifier.foregroundStatus, "进窗要挂常驻条")
        assertTrue(harness.notifier.lastForegroundAt!!.matches(Regex("\\d{2}:\\d{2}:\\d{2}")), harness.notifier.lastForegroundAt!!)
        duty.close()
    }

    @Test
    @DisplayName("静默常驻条显示的是**当前窗口内**的课程，不是第一节")
    fun foregroundShowsActiveCourse() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        // 10:20 处于第二门课（10:25 起，含 10 分钟前置缓冲）的窗口内。
        harness.clock.setLocal(LocalDateTime.of(2026, 11, 26, 10, 20))
        harness.transport.respondOk(SignerEndpoints.CURRENT_LESSON, """{"code":200,"data":{"activityList":[]}}""")
        harness.orchestrator.beginWindow(13, emptyList()).step()
        assertEquals("大学物理", harness.notifier.foregroundStatus?.first)
    }


    @Test
    @DisplayName("弱网 3 分钟只告警一次；恢复后再次断连要能再告警")
    fun weakNetworkAlertsOncePerOutage() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        harness.transport.offline = true
        val duty = harness.orchestrator.beginWindow(13, emptyList())

        duty.step()
        assertEquals(0, harness.notifier.alerts(AlertKind.WEAK_NETWORK).size, "刚开始断连不该告警")

        harness.clock.advanceMillis(179_000L)
        duty.step()
        assertEquals(0, harness.notifier.alerts(AlertKind.WEAK_NETWORK).size, "未满 3 分钟不该告警")

        harness.clock.advanceMillis(1_000L)
        duty.step()
        assertEquals(1, harness.notifier.alerts(AlertKind.WEAK_NETWORK).size, "满 3 分钟必须告警")

        harness.clock.advanceMillis(60_000L)
        duty.step()
        assertEquals(1, harness.notifier.alerts(AlertKind.WEAK_NETWORK).size, "同一次断连不重复告警")

        // 恢复一轮：计时清零
        harness.transport.offline = false
        harness.transport.respondOk(
            SignerEndpoints.CURRENT_LESSON,
            """{"code":200,"data":{"activityList":[]}}""",
        )
        duty.step()

        // 再次断连 3 分钟：必须再告警一次
        harness.transport.offline = true
        duty.step()
        harness.clock.advanceMillis(180_000L)
        duty.step()
        assertEquals(2, harness.notifier.alerts(AlertKind.WEAK_NETWORK).size, "恢复后再次断连要重新告警")
    }

    @Test
    @DisplayName("成功记录不被后续课程失败覆写：已成功一轮不该误报弱网")
    fun successIsNotOverwrittenByLaterFailure() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        harness.clock.setLocal(LocalDateTime.of(2026, 11, 26, 8, 30))
        // 第一门课健康（无活动），第二门课传输层失败。
        harness.transport.respond(
            SignerEndpoints.CURRENT_LESSON,
            harness.transport.ok("""{"code":200,"data":{"activityList":[]}}"""),
            RawProbeResponse(-1, null, raw = "EXC: boom"),
        )
        val duty = harness.orchestrator.beginWindow(13, emptyList())
        harness.clock.advanceMillis(180_000L)
        duty.step()
        assertEquals(0, harness.notifier.alerts(AlertKind.WEAK_NETWORK).size, "有健康轮就不该判弱网")
    }


    @Test
    @DisplayName("瑞数拦截：重载预热后恢复，不告警")
    fun rushiRecoversWithinRetries() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        harness.transport.respond(
            SignerEndpoints.CURRENT_LESSON,
            RawProbeResponse(412, null, raw = "<html>412</html>"),
        )
        harness.transport.respondOk(SignerEndpoints.USER_INFO, userInfoJson())
        harness.transport.reloadSucceeds = true

        harness.orchestrator.beginWindow(13, emptyList()).step()

        assertEquals(1, harness.transport.reloadCount)
        assertTrue(harness.notifier.alerts(AlertKind.RUSHI_BLOCKED).isEmpty(), "自愈后不该告警")
    }

    @Test
    @DisplayName("瑞数拦截重试耗尽：最多 2 次预热 + 高优告警")
    fun rushiExhaustsAndAlerts() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        harness.transport.respond(
            SignerEndpoints.CURRENT_LESSON,
            RawProbeResponse(412, null, raw = "<html>412</html>"),
        )
        harness.transport.respond(
            SignerEndpoints.USER_INFO,
            RawProbeResponse(412, null, raw = "<html>412</html>"),
        )

        val duty = harness.orchestrator.beginWindow(13, emptyList())
        val step = duty.step()

        assertEquals(DutyStep.RushiBlocked, step)
        assertEquals(2, harness.transport.reloadCount, "重试上限是 2 次")
        assertEquals(1, harness.notifier.alerts(AlertKind.RUSHI_BLOCKED).size)
        assertEquals(2, harness.notifier.publishedAttempts, "预热次数要交给通知文案")
        assertTrue(duty.isClosed, "瑞数耗尽必须终止窗口")
        assertEquals(DutyStep.Idle(), duty.step(), "终止后不得继续轮询")
    }

    @Test
    @DisplayName("瑞数预算是每次拦截独立的：第二次 412 仍会重试 2 次")
    fun rushiBudgetIsPerIncident() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        harness.transport.respond(
            SignerEndpoints.CURRENT_LESSON,
            RawProbeResponse(412, null, raw = "<html>412</html>"),
        )
        harness.transport.respond(
            SignerEndpoints.USER_INFO,
            RawProbeResponse(412, null, raw = "<html>412</html>"),
        )
        // 第一次拦截：耗尽 2 次后终止窗口。
        harness.orchestrator.beginWindow(13, emptyList()).step()
        assertEquals(2, harness.transport.reloadCount)

        // 新窗口（= 新的一次拦截）必须重新拿到完整的 2 次预算。
        val second = harness.orchestrator.beginWindow(13, emptyList())
        second.step()
        assertEquals(4, harness.transport.reloadCount, "第二个窗口必须重新获得 2 次预热预算")
    }

    @Test
    @DisplayName("复探必须 requireUser=true：200 + 空 data 不能被判成 OK")
    fun rushiReprobeRequiresUser() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        harness.transport.respond(
            SignerEndpoints.CURRENT_LESSON,
            RawProbeResponse(412, null, raw = "<html>412</html>"),
        )
        harness.transport.respondOk(SignerEndpoints.USER_INFO, """{"code":200,"data":{}}""")
        harness.transport.reloadSucceeds = true

        val step = harness.orchestrator.beginWindow(13, emptyList()).step()
        // 200 + 空 data 在 requireUser=true 下是 SESSION_EXPIRED：它必须转交会话恢复，
        // 而不是被当成「瑞数已通、自愈成功」。手动模式下结局是 SessionLost + 会话告警。
        assertTrue(step is DutyStep.SessionLost, "实际：" + step)
        assertTrue(
            harness.notifier.alerts(AlertKind.SESSION_EXPIRED).isNotEmpty(),
            "必须报会话失效，不能假装自愈成功",
        )
        assertTrue(harness.notifier.alerts(AlertKind.RUSHI_BLOCKED).isEmpty())
    }


    @Test
    @DisplayName("手动模式：业务会话失效直接告警，不动清除与自动重登")
    fun sessionExpiredManualModeAlertsOnly() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        harness.transport.respond(
            SignerEndpoints.CURRENT_LESSON,
            RawProbeResponse(302, null, raw = ""),
        )

        val duty = harness.orchestrator.beginWindow(13, emptyList())
        val step = duty.step()

        assertTrue(step is DutyStep.SessionLost)
        assertEquals(0, harness.transport.clearCount, "手动模式不该清 Cookie")
        assertEquals(0, harness.transport.reloginCount, "手动模式不该尝试自动重登")
        assertEquals(1, harness.notifier.alerts(AlertKind.SESSION_EXPIRED).size)
        assertTrue(duty.isClosed, "会话丢失必须终止窗口")
    }

    @Test
    @DisplayName("自动重登：清票据 + 单次提交成功，恢复后本轮继续")
    fun autoReloginRecovers() = runBlocking {
        val harness = Harness.classDay(
            config = SignerConfig.builtIn().withRoomsConfirmed().copy(autoReloginEnabled = true),
        )
        harness.store.credential = CredentialLoad.Present(StoredCredential("200000000001", "test-only-password"))
        harness.orchestrator.morningSync()
        harness.transport.respond(
            SignerEndpoints.CURRENT_LESSON,
            RawProbeResponse(302, null, raw = ""),
        )
        harness.transport.reloginResult = ReloginResult.success()

        val duty = harness.orchestrator.beginWindow(13, emptyList())
        duty.step()

        assertEquals(1, harness.transport.clearCount)
        assertEquals(1, harness.transport.reloginCount, "只允许一次表单提交")
        assertEquals("200000000001", harness.transport.lastReloginUsername)
        // 熔断标志已随 #91 删除：这里要守的是「成功恢复之后本地凭据仍然在」。
        assertTrue(
            harness.store.credential is CredentialLoad.Present,
            "自动重登成功不该动本地凭据",
        )
    }

    @Test
    @DisplayName("RecoveryBudget(1)：同一窗口第二次会话失效不再提交 CAS 表单")
    fun reloginBudgetIsOnePerWindow() = runBlocking {
        val harness = Harness.classDay(
            config = SignerConfig.builtIn().withRoomsConfirmed().copy(autoReloginEnabled = true),
        )
        harness.store.credential = CredentialLoad.Present(StoredCredential("200000000001", "test-only-password"))
        harness.orchestrator.morningSync()
        harness.transport.respond(
            SignerEndpoints.CURRENT_LESSON,
            RawProbeResponse(302, null, raw = ""),
        )
        harness.transport.reloginResult = ReloginResult(ReloginOutcome.NOT_READY, "页面还没建好")

        val duty = harness.orchestrator.beginWindow(13, emptyList())
        duty.step()
        assertEquals(1, harness.transport.reloginCount)
        // 第二个窗口是新的预算（一次同步 / 一个窗口 = 1）。
        val second = harness.orchestrator.beginWindow(13, emptyList())
        second.step()
        assertEquals(2, harness.transport.reloginCount)
    }

    @Test
    @DisplayName("CookieClearOutcome.Residual：中止，绝不提交 CAS 表单")
    fun cookieResidualAbortsRelogin() = runBlocking {
        val harness = Harness.classDay(
            config = SignerConfig.builtIn().withRoomsConfirmed().copy(autoReloginEnabled = true),
        )
        harness.store.credential = CredentialLoad.Present(StoredCredential("200000000001", "test-only-password"))
        harness.orchestrator.morningSync()
        harness.transport.respond(
            SignerEndpoints.CURRENT_LESSON,
            RawProbeResponse(302, null, raw = ""),
        )
        harness.transport.clearOutcome = CookieClearOutcome.Residual(
            names = setOf("CASTGC", "Authorization"),
            locations = listOf("CASTGC@ktkq.swun.edu.cn/"),
        )

        val step = harness.orchestrator.beginWindow(13, emptyList()).step()
        assertTrue(step is DutyStep.SessionLost, "实际：" + step)
        assertEquals(0, harness.transport.reloginCount, "残留时绝不允许提交 CAS 表单")
        assertTrue(harness.store.eventsOf("cookie_residual").isNotEmpty())
        val alert = harness.notifier.alerts(AlertKind.SESSION_EXPIRED).single()
        assertTrue(alert.body.contains("CASTGC"), alert.body)
    }

    @Test
    @DisplayName("CRED_REJECTED：保留本地凭据、不做持久化熔断、只报一次可执行告警（#91）")
    fun credRejectedPreservesCredential() = runBlocking {
        val harness = Harness.classDay(
            config = SignerConfig.builtIn().withRoomsConfirmed().copy(autoReloginEnabled = true),
        )
        harness.store.credential = CredentialLoad.Present(StoredCredential("200000000001", "test-only-password"))
        harness.orchestrator.morningSync()
        harness.transport.respond(
            SignerEndpoints.CURRENT_LESSON,
            RawProbeResponse(302, null, raw = ""),
        )
        harness.transport.reloginResult = ReloginResult(
            ReloginOutcome.CRED_REJECTED,
            "CAS 页面提示凭据错误",
        )

        val step = harness.orchestrator.beginWindow(13, emptyList()).step()

        val lost = step as DutyStep.SessionLost
        assertEquals(SessionLossReason.CRED_REJECTED, lost.reason, "原因必须结构化，不能只是一句话")
        assertTrue(lost.shouldHaltWindow, "本轮必须中止")
        assertEquals(1, harness.transport.reloginCount, "本窗口只允许 1 次 CAS 表单提交")
        assertEquals(
            emptyList<String>(),
            harness.store.credentialInvalidations,
            "CAS 拒绝绝不允许清掉本地凭据",
        )
        assertTrue(
            harness.store.credential is CredentialLoad.Present,
            "CAS 拒绝绝不允许清掉本地凭据（持久化熔断标志已在 #91 删除）",
        )
        val alert = harness.notifier.alerts(AlertKind.CRED_REJECTED).single()
        assertTrue(alert.body.contains("已保留"), alert.body)
        assertTrue(alert.body.contains("人机校验"), alert.body)
        assertTrue(alert.body.contains("1 次"), alert.body)
    }

    @Test
    @DisplayName("PAGE_CONTRACT_BROKEN：与 CAS 拒绝同处置 —— 保留凭据、不熔断（#91）")
    fun pageContractBrokenPreservesCredential() = runBlocking {
        val harness = Harness.classDay(
            config = SignerConfig.builtIn().withRoomsConfirmed().copy(autoReloginEnabled = true),
        )
        harness.store.credential = CredentialLoad.Present(StoredCredential("200000000001", "test-only-password"))
        harness.orchestrator.morningSync()
        harness.transport.respond(
            SignerEndpoints.CURRENT_LESSON,
            RawProbeResponse(302, null, raw = ""),
        )
        harness.transport.reloginResult = ReloginResult(ReloginOutcome.PAGE_CONTRACT_BROKEN, "登录表单没渲染出来")

        val step = harness.orchestrator.beginWindow(13, emptyList()).step()

        assertEquals(SessionLossReason.CRED_REJECTED, (step as DutyStep.SessionLost).reason)
        assertEquals(emptyList<String>(), harness.store.credentialInvalidations)
        assertTrue(
            harness.store.credential is CredentialLoad.Present,
            "页面契约破裂同样必须保留本地凭据",
        )
        assertEquals(1, harness.notifier.alerts(AlertKind.CRED_REJECTED).size)
        assertEquals(1, harness.transport.reloginCount)
    }

    @Test
    @DisplayName("RecoveryBudget(1)：同一协调器内第二次会话失效不再提交 CAS 表单")
    fun recoveryBudgetBlocksSecondSubmission() = runBlocking {
        val transport = FakePageTransport()
        val store = InMemoryStateStore(SignerConfig.builtIn().withRoomsConfirmed().copy(autoReloginEnabled = true))
        store.credential = CredentialLoad.Present(StoredCredential("200000000001", "test-only-password"))
        val notifier = RecordingNotifier()
        val coordinator = SessionRecoveryCoordinator(transport, store, notifier, FakeClock()) { store.config }
        transport.reloginResult = ReloginResult(ReloginOutcome.CRED_REJECTED, "CAS 页面提示凭据错误")
        val expired = HealthResult(HealthState.SESSION_EXPIRED, "302 跳登录")

        coordinator.recover(expired)
        assertEquals(1, transport.reloginCount, "第一次会话失效应当提交 1 次")

        val second = coordinator.recover(expired)
        assertEquals(1, transport.reloginCount, "同一预算内的第二次会话失效绝不允许再提交")
        val secondStep = (second as SessionRecoveryCoordinator.Outcome.Halted).step as DutyStep.SessionLost
        assertEquals(SessionLossReason.TRANSIENT, secondStep.reason, "预算用尽属于「等下一轮」")
        // 不熔断不等于放开重试：两次都失败后凭据仍然在。
        assertEquals(emptyList<String>(), store.credentialInvalidations)
        assertTrue(store.config.autoReloginEnabled, "预算用尽不该顺手改用户的自动重登开关")
    }

    @Test
    @DisplayName("CredentialLoad.Corrupt：只清废密文，不设熔断标志、不提交 CAS（#91）")
    fun corruptCredentialClearsOnlyCiphertext() = runBlocking {
        val harness = Harness.classDay(
            config = SignerConfig.builtIn().withRoomsConfirmed().copy(autoReloginEnabled = true),
        )
        harness.store.credential = CredentialLoad.Corrupt("密文无法解密")
        harness.orchestrator.morningSync()
        harness.transport.respond(
            SignerEndpoints.CURRENT_LESSON,
            RawProbeResponse(302, null, raw = ""),
        )

        val step = harness.orchestrator.beginWindow(13, emptyList()).step()

        assertEquals(SessionLossReason.CREDENTIAL_CORRUPT, (step as DutyStep.SessionLost).reason)
        assertEquals(listOf("credential_corrupt"), harness.store.credentialInvalidations)
        assertTrue(
            harness.store.config.autoReloginEnabled,
            "密文损坏也不该关掉自动重登：用户重存凭据后要能立刻恢复",
        )
        assertEquals(0, harness.transport.reloginCount, "凭据损坏时不得尝试登录")
        assertTrue(harness.notifier.alerts(AlertKind.CRED_REJECTED).isNotEmpty())
    }

    @Test
    @DisplayName("早间同步把 RUSHI_BLOCKED 原样透出，不折成 API_ERROR（#91）")
    fun morningSyncPropagatesRushiBlocked() = runBlocking {
        val harness = Harness.classDay()
        harness.transport.respond(
            SignerEndpoints.USER_INFO,
            RawProbeResponse(412, null, raw = "<html>412</html>"),
        )
        harness.transport.respond(
            SignerEndpoints.SCHOOL_TIME,
            RawProbeResponse(412, null, raw = "<html>412</html>"),
        )

        val failed = harness.orchestrator.morningSync() as MorningSyncOutcome.Failed
        assertEquals(HealthState.RUSHI_BLOCKED, failed.state, "瑞数拦截必须有自己的四态，不能被抹平成 API_ERROR")
        assertNull(failed.sessionLossReason, "瑞数拦截不是会话丢失")
    }

    @Test
    @DisplayName("早间同步把 SESSION_EXPIRED + 结构化原因原样透出（#91）")
    fun morningSyncPropagatesSessionLossReason() = runBlocking {
        for (expected in listOf(
            SessionLossReason.AUTO_RELOGIN_OFF,
            SessionLossReason.CRED_REJECTED,
        )) {
            val autoRelogin = expected == SessionLossReason.CRED_REJECTED
            val harness = Harness.classDay(
                config = SignerConfig.builtIn().withRoomsConfirmed().copy(autoReloginEnabled = autoRelogin),
            )
            if (autoRelogin) {
                harness.store.credential = CredentialLoad.Present(
                    StoredCredential("200000000001", "test-only-password"),
                )
                harness.transport.reloginResult = ReloginResult(ReloginOutcome.CRED_REJECTED, "被拒")
            }
            harness.transport.respond(
                SignerEndpoints.USER_INFO,
                RawProbeResponse(302, null, raw = ""),
            )

            val failed = harness.orchestrator.morningSync() as MorningSyncOutcome.Failed
            assertEquals(HealthState.SESSION_EXPIRED, failed.state, expected.name)
            assertEquals(expected, failed.sessionLossReason, expected.name)
        }
    }


    @Test
    @DisplayName("早间同步走统一恢复链：Rushi 预热 + 自动重登都能救回 07:30")
    fun morningSyncRunsRecovery() = runBlocking {
        val harness = Harness.classDay(
            config = SignerConfig.builtIn().withRoomsConfirmed().copy(autoReloginEnabled = true),
        )
        harness.store.credential = CredentialLoad.Present(StoredCredential("200000000001", "test-only-password"))
        harness.transport.respond(
            SignerEndpoints.USER_INFO,
            RawProbeResponse(412, null, raw = "<html>412</html>"),
            harness.transport.ok(userInfoJson()),
        )
        harness.transport.reloadSucceeds = true

        val outcome = harness.orchestrator.morningSync()
        assertTrue(outcome is MorningSyncOutcome.Success, "实际：" + outcome)
        assertEquals(1, harness.transport.reloadCount, "早间同步必须走瑞数预热")
    }

    @Test
    @DisplayName("早间同步会话过期：自动重登一次后可继续")
    fun morningSyncAutoRelogin() = runBlocking {
        val harness = Harness.classDay(
            config = SignerConfig.builtIn().withRoomsConfirmed().copy(autoReloginEnabled = true),
        )
        harness.store.credential = CredentialLoad.Present(StoredCredential("200000000001", "test-only-password"))
        harness.transport.respond(
            SignerEndpoints.USER_INFO,
            RawProbeResponse(302, null, raw = ""),
            harness.transport.ok(userInfoJson()),
        )
        harness.transport.reloginResult = ReloginResult.success()

        val outcome = harness.orchestrator.morningSync()
        assertTrue(outcome is MorningSyncOutcome.Success, "实际：" + outcome)
        assertEquals(1, harness.transport.reloginCount)
    }


    @Test
    @DisplayName("窗口关闭：发收口小结 + 撤掉常驻条；重复 close 幂等")
    fun windowClosePostsSummaryAndClearsForeground() = runBlocking {
        val harness = Harness.classDay()
        harness.orchestrator.morningSync()
        val duty = harness.orchestrator.beginWindow(13, emptyList())
        assertNotNull(harness.notifier.foregroundStatus, "进窗时应挂出常驻条")
        val result = duty.close()

        assertNull(harness.notifier.foregroundStatus, "收口后常驻条必须被撤掉")
        assertEquals(1, harness.notifier.foregroundClears)
        assertEquals(emptyList<String>(), result.signedActivityIds)
        val closing = harness.notifier.summaries().last()
        assertEquals("本节值守结束", closing.title)
        assertTrue(closing.body.contains("未发起签到"), closing.body)
        assertFalse(closing.silent, "收口小结要留一条可回看的常规通知")

        // 幂等：第二次 close 不得再发通知、再清一次常驻条，并返回同一份结果。
        val notificationsBefore = harness.notifier.notifications.size
        val again = duty.close()
        assertEquals(result, again, "重复 close 必须返回缓存结果")
        assertEquals(notificationsBefore, harness.notifier.notifications.size, "重复 close 不得再发通知")
        assertEquals(1, harness.notifier.foregroundClears, "重复 close 不得再清一次常驻条")
    }


    @Test
    @DisplayName("全链路身份不泄漏：通知 / 日事件里没有学号、姓名、密码与原始 JSON")
    fun noIdentityLeaksAnywhere() = runBlocking {
        val harness = Harness.classDay(
            config = SignerConfig.builtIn().withRoomsConfirmed().copy(autoReloginEnabled = true),
        )
        harness.store.credential = CredentialLoad.Present(StoredCredential(FAKE_STUDENT_ID, FAKE_PASSWORD))
        harness.orchestrator.morningSync()
        harness.respondSigning(activityId = "activity_1")

        val duty = harness.orchestrator.beginWindow(13, emptyList())
        duty.step()
        duty.close()

        val forbidden = listOf(FAKE_STUDENT_ID, FAKE_NAME, FAKE_PASSWORD, "\"xh\"", "\"xm\"")
        val texts = harness.notifier.allText() + harness.store.events.map { it.detail }
        val problems = LeakScanner.scan(texts, forbidden)
        assertTrue(problems.isEmpty(), "通知/事件里出现了身份信息：\n" + problems.joinToString("\n"))
        assertTrue(texts.isNotEmpty(), "扫描集合不能是空的（否则这条断言永远通过）")
    }

    @Test
    @DisplayName("#151 时段标识确定且与墙钟无关：同一份计划永远同一个键，跨零点不撞车")
    fun spanKeyIsDeterministicAndCrossMidnightSafe() = runBlocking {
        val planned = CourseSchedulePlanner.buildWindowSpans(
            listOf(courseItem("高等数学", kssj = "23:50", jssj = "00:30")),
            LocalDateTime.of(2026, 11, 26, 12, 0),
        )
        val span = planned.single()
        // 同一份计划重复构造必须得到同一个键（判定层靠它认「是不是同一段」）。
        assertEquals(span.spanKey, WindowSpan.spanKeyOf(span.wakeAt, span.stopAt))
        // 跨零点：起止日期不同，键必须仍然把两天分开写进去（否则昨天那段会冒充今天）。
        assertTrue(span.spanKey.contains("2026-11-26T23:35:00"), span.spanKey)
        assertTrue(span.spanKey.contains("2026-11-27T00:35:00"), span.spanKey)
        // 红证明：只改收口时刻，键必须真的变（不是恒等）。
        assertFalse(span.spanKey == WindowSpan.spanKeyOf(span.wakeAt, span.stopAt.plusMinutes(1)))
    }

    @Test
    @DisplayName("#108 合并窗口推进到第二节：先查第二节的 jxbid，再单独提交")
    fun mergedWindowAdvancesToSecondCourse() = runBlocking {
        val harness = Harness.classDay(
            clockLocal = LocalDateTime.of(2026, 11, 26, 8, 40),
            schedule = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"线性代数","kbid":"KB-A","jxbid":"JXB-A","kssj":"08:30","jssj":"09:15",
                 "jasmc":"BX-109","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"},
                {"kcm":"高等数学","kbid":"KB-B","jxbid":"JXB-B","kssj":"10:25","jssj":"11:10",
                 "jasmc":"BX-210","skxq":4,"ksjc":"3","jsjc":"4","zcmc":"1-16周"}
            ],"changeSchedule":[]}}""",
        )
        val outcome = harness.orchestrator.morningSync() as MorningSyncOutcome.Success
        assertEquals(1, outcome.spans.size, "两门课必须合并成同一段值守窗口")

        harness.respondSigning(activityId = "activity_linear")
        val duty = harness.orchestrator.beginWindow(outcome.week, outcome.todayCourses)
        val first = duty.step()
        assertTrue(first is DutyStep.Signed, "08:40 必须先签第一节：$first")
        assertTrue(harness.transport.callsTo(SignerEndpoints.CURRENT_LESSON).last().bodyJson!!.contains("JXB-A"))

        // 推进到 10:40：第二节已经在自己的可签时段里，必须单独走发现与提交。
        harness.clock.setLocal(LocalDateTime.of(2026, 11, 26, 10, 40))
        harness.transport.calls.clear()
        harness.respondSigning(activityId = "activity_math")
        val second = duty.step()
        assertEquals(
            listOf("JXB-B"),
            harness.transport.calls
                .filter { it.path == SignerEndpoints.CURRENT_LESSON }
                .map { call -> if (call.bodyJson!!.contains("JXB-B")) "JXB-B" else "OTHER" },
            "第二节必须单独发起一次 lesson 探测",
        )
        assertTrue(second is DutyStep.Signed, "第二节必须被签上：$second")
        assertEquals("activity_math", (second as DutyStep.Signed).activityId)
    }

    @Test
    @DisplayName("#108 当前课程跟随时刻：合并窗口内 11 点取高数而不是第一门线代")
    fun currentCourseFollowsClockInsideMergedWindow() = runBlocking {
        val harness = Harness.classDay()
        val outcome = harness.orchestrator.morningSync() as MorningSyncOutcome.Success
        val courses = outcome.todayCourses
        // 08:40 命中第一门（08:30-10:05），10:40 命中第二门（10:25-12:00）。
        assertEquals(
            "高等数学",
            harness.orchestrator.currentCourse(courses, LocalDateTime.of(2026, 11, 26, 8, 40))?.kcm,
        )
        assertEquals(
            "大学物理",
            harness.orchestrator.currentCourse(courses, LocalDateTime.of(2026, 11, 26, 10, 40))?.kcm,
        )
        // 两节课之间的空档没有任何课程命中：调用方据此保留上一轮的名字，而不是写回第一门。
        // 10:12 落在两段可签时段之间（第一节 10:10 收口，第二节 10:15 才开），
        // 两门都不命中 —— 调用方据此保留上一轮的名字，而不是写回第一门。
        assertNull(harness.orchestrator.currentCourse(courses, LocalDateTime.of(2026, 11, 26, 10, 12)))
        // 红证明：第一门必须真的被算在「可签时段内」（不是恒返回 null）。
        assertTrue(
            harness.orchestrator.activeCourses(courses, LocalDateTime.of(2026, 11, 26, 8, 40)).isNotEmpty(),
        )
    }

    private fun courseItem(name: String, kssj: String, jssj: String) = CourseScheduleItem(
        kcm = name, kbid = "KB-X", jxbid = "JXB-X", kssj = kssj, jssj = jssj,
        jasmc = "BX-109", skxq = 4, ksjc = "1", jsjc = "2", kch = "C1", kxh = "01",
    )


    /** 一套内存接缝 + 两份预置响应的装配。 */
    class Harness(
        val transport: FakePageTransport = FakePageTransport(),
        val clock: FakeClock = FakeClock(),
        val store: InMemoryStateStore,
        val notifier: RecordingNotifier = RecordingNotifier(),
        val orchestrator: AttendanceOrchestrator,
    ) {

        /** 预置一条「发现 -> 未签 -> detail -> 提交成功」的完整响应链。 */
        fun respondSigning(
            activityId: String,
            signinType: String = "GENERAL",
            leftSeconds: Int = 600,
            detailExtra: String = "",
        ) {
            transport.respondOk(
                SignerEndpoints.CURRENT_LESSON,
                activityJson(activityId = activityId, isEnd = false),
            )
            transport.respondOk(
                SignerEndpoints.QUERY_SIGNIN_DETAIL,
                """{"code":200,"data":{"signStatus":0}}""",
            )
            transport.respondOk(
                SignerEndpoints.SIGNIN_DETAIL,
                """{"code":200,"data":{"signinType":"$signinType","leftSeconds":$leftSeconds$detailExtra}}""",
            )
            transport.respondOk(SignerEndpoints.SIGN, """{"code":200}""")
        }

        companion object {

            fun classDay(
                config: SignerConfig = SignerConfig.builtIn().withRoomsConfirmed(),
                unknownLocation: Boolean = false,
                schedule: String? = null,
                courseInfo: String = """{"code":200,"data":[]}""",
                store: InMemoryStateStore? = null,
                // 默认 08:40 —— 第一节（08:30-10:05）的可签时段内，窗口过滤不会把课滤掉。
                clockLocal: LocalDateTime = LocalDateTime.of(2026, 11, 26, 8, 40),
            ): Harness {
                val transport = FakePageTransport()
                transport.respondOk(SignerEndpoints.USER_INFO, userInfoJson())
                transport.respondOk(
                    SignerEndpoints.SCHOOL_TIME,
                    """{"code":200,"data":{"todayWeekNum":13,"xnxqdm":"2026-2027-1"}}""",
                )
                val body = schedule ?: if (unknownLocation) UNKNOWN_LOCATION_SCHEDULE else CLASS_DAY_SCHEDULE
                transport.respondOk(SignerEndpoints.QUERY_SCHEDULE, body)
                transport.respondOk(SignerEndpoints.QUERY_COURSE_INFO, courseInfo)
                val stateStore = store ?: InMemoryStateStore(config)
                val notifier = RecordingNotifier()
                val clock = FakeClock()
                clock.setLocal(clockLocal)
                val orchestrator = AttendanceOrchestrator(transport, clock, stateStore, notifier)
                return Harness(transport, clock, stateStore, notifier, orchestrator)
            }

            fun noClassDay(
                store: InMemoryStateStore? = null,
                clockLocal: LocalDateTime = LocalDateTime.of(2026, 11, 26, 8, 40),
            ): Harness {
                val transport = FakePageTransport()
                transport.respondOk(SignerEndpoints.USER_INFO, userInfoJson())
                transport.respondOk(
                    SignerEndpoints.SCHOOL_TIME,
                    """{"code":200,"data":{"todayWeekNum":13,"xnxqdm":"2026-2027-1"}}""",
                )
                transport.respondOk(SignerEndpoints.QUERY_SCHEDULE, NO_CLASS_SCHEDULE)
                transport.respondOk(SignerEndpoints.QUERY_COURSE_INFO, """{"code":200,"data":[]}""")
                val stateStore = store ?: InMemoryStateStore(SignerConfig.builtIn().withRoomsConfirmed())
                val notifier = RecordingNotifier()
                val clock = FakeClock()
                clock.setLocal(clockLocal)
                val orchestrator = AttendanceOrchestrator(transport, clock, stateStore, notifier)
                return Harness(transport, clock, stateStore, notifier, orchestrator)
            }

            const val TRUNCATED_PERIODS_1_2 = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"连堂课","kbid":"KB-C","jxbid":"JXB-C","kssj":"08:30","jssj":"09:15",
                 "jasmc":"BX-109","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"}
            ],"changeSchedule":[]}}"""

            private const val CLASS_DAY_SCHEDULE = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"高等数学","kbid":"KB-1","jxbid":"JXB-1","kssj":"08:30","jssj":"10:05",
                 "jasmc":"BX-109","skxq":4,"ksjc":"1","jsjc":"2","zcmc":"1-16周"},
                {"kcm":"大学物理","kbid":"KB-2","jxbid":"JXB-2","kssj":"10:25","jssj":"12:00",
                 "jasmc":"TY-101","skxq":4,"ksjc":"3","jsjc":"4","zcmc":"1-16周"}
            ],"changeSchedule":[
                {"kcm":"体育","kbid":"KB-3","jxbid":"JXB-3","kssj":"14:00","jssj":"15:35",
                 "jasmc":"体育馆","skxq":4,"ksjc":"5","jsjc":"6","zcmc":"1-16周"}
            ]}}"""

            private const val UNKNOWN_LOCATION_SCHEDULE = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"新楼课程","kbid":"KB-9","jxbid":"JXB-9","kssj":"10:25","jssj":"12:00",
                 "jasmc":"TY-101","skxq":4,"ksjc":"3","jsjc":"4","zcmc":"1-16周"}
            ],"changeSchedule":[]}}"""

            private const val NO_CLASS_SCHEDULE = """{"code":200,"data":{"theorySchedule":[
                {"kcm":"高等数学","kbid":"KB-1","jxbid":"JXB-1","kssj":"08:30","jssj":"10:05",
                 "jasmc":"BX-109","skxq":1,"ksjc":"1","jsjc":"2","zcmc":"1-16周"}
            ],"changeSchedule":[]}}"""
        }
    }
}
