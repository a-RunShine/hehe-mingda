package edu.swun.aci.signer

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/**
 * 整学期同步：多周合并 + 教师详情补全。
 *
 * 锁住的行为：同一教学班不同节次不丢块；`zcmc` 并集不丢周次；已有起止时刻不被覆盖；
 * 教师详情失败或连续失败到上限都不把课表弄丢。
 */
class SemesterSyncTest {

    private class FakeTransport(
        val scheduleBody: (Int) -> String = { """{"code":200,"data":{"theorySchedule":[],"changeSchedule":[]}}""" },
        val detailBody: (String) -> String = { """{"code":200,"data":{"teacherInfo":[]}}""" },
        val failDetailFor: Set<String> = emptySet(),
        val scheduleStatus: (Int) -> Int = { 200 },
    ) : PageTransport {
        val bodies = ArrayList<Pair<String, String?>>()

        override suspend fun fetch(path: String, method: String, bodyJson: String?): RawProbeResponse {
            bodies.add(path to bodyJson)
            return when (path) {
                SignerEndpoints.QUERY_SCHEDULE -> {
                    val week = Regex("\"skzc\":(\\d+)").find(bodyJson.orEmpty())?.groupValues?.get(1)?.toInt() ?: 0
                    val status = scheduleStatus(week)
                    val text = scheduleBody(week)
                    val body = Json.parseToJsonElement(text) as? JsonObject
                    if (status !in 200..299) {
                        RawProbeResponse(status, null, raw = "week " + week)
                    } else {
                        RawProbeResponse(status, body, raw = if (body == null) text else null)
                    }
                }
                SignerEndpoints.QUERY_SCHEDULE_DETAIL -> {
                    val jxbid = Regex("\"jxbid\":\"([^\"]*)\"").find(bodyJson.orEmpty())?.groupValues?.get(1).orEmpty()
                    if (jxbid in failDetailFor) {
                        RawProbeResponse(500, null, raw = "detail down")
                    } else {
                        RawProbeResponse(200, Json.parseToJsonElement(detailBody(jxbid)) as JsonObject)
                    }
                }
                else -> RawProbeResponse(404, null)
            }
        }

        override suspend fun reloadJwcIndex(): Boolean = true

        override suspend fun clearAuthSessionPreservingRushi(): CookieClearOutcome = CookieClearOutcome.Clean

        override suspend fun attemptSingleCasRenewLogin(username: String, password: String): ReloginResult =
            ReloginResult.success()
    }

    private fun course(
        name: String = "高等数学",
        jxbid: String = "JX1",
        kch: String = "11124430",
        kxh: String = "13",
        skxq: Int = 1,
        ksjc: String = "1",
        jsjc: String = "2",
        zcmc: String? = "1-16周",
        jsxm: String = "",
        kssj: String = "08:30",
        jssj: String = "10:05",
        jasmc: String = "BX-310",
    ) = CourseScheduleItem(
        kcm = name,
        kbid = "KB-" + jxbid,
        jxbid = jxbid,
        kssj = kssj,
        jssj = jssj,
        jasmc = jasmc,
        skxq = skxq,
        ksjc = ksjc,
        jsjc = jsjc,
        kch = kch,
        kxh = kxh,
        zcmc = zcmc,
        skzc = null,
        jxblx = "1",
        jsxm = jsxm,
    )

    @Test
    @DisplayName("同一教学班不同节次各留一块；空 zcmc 用后面的周补；已有教师不被覆盖")
    fun mergeKeepsSlotsAndDoesNotOverwriteTeacher() {
        val merged = SemesterSync.mergeWeeks(
            listOf(
                listOf(course(zcmc = null)),
                listOf(
                    course(zcmc = "1-16周"),
                    course(jxbid = "JX2", name = "线性代数", skxq = 1, ksjc = "9", jsjc = "10", jsxm = "李四"),
                ),
                listOf(course(zcmc = "1-16周")),
            ),
        )

        assertEquals(2, merged.size)
        assertEquals("1-16周", merged.first().zcmc)
        assertEquals("李四", merged.last().jsxm)
        assertEquals(listOf("高等数学", "线性代数"), merged.map { it.kcm })
    }

    @Test
    @DisplayName("同一 jxbid 一周三块：按教学班去重会压成一块，必须留下三块")
    fun sameTeachingClassDifferentSlotsStaySeparate() {
        val merged = SemesterSync.mergeWeeks(
            listOf(
                listOf(
                    course(jxbid = "GAOSHU", skxq = 1, ksjc = "1", jsjc = "2"),
                    course(jxbid = "GAOSHU", skxq = 2, ksjc = "3", jsjc = "4"),
                    course(jxbid = "GAOSHU", skxq = 4, ksjc = "3", jsjc = "4"),
                ),
                listOf(course(jxbid = "GAOSHU", skxq = 1, ksjc = "1", jsjc = "2")),
            ),
        )

        assertEquals(3, merged.size)
        assertEquals(listOf(1, 2, 4), merged.map { it.skxq })
    }

    @Test
    @DisplayName("zcmc 不同周次用「、」并集，四段也不丢")
    fun zcmcRangesAreJoinedWithoutDropping() {
        val merged = SemesterSync.mergeWeeks(
            listOf(
                listOf(course(zcmc = "1周")),
                listOf(course(zcmc = "2周")),
                listOf(course(zcmc = "3周")),
                listOf(course(zcmc = "4周")),
            ),
        )
        assertEquals("1周、2周、3周、4周", merged.single().zcmc)
    }

    @Test
    @DisplayName("周次串按整段比较：「12周」不能吃掉「2周」，「11-16周」不能吃掉「1-16周」")
    fun zcmcMergeDoesNotDropSubstringWeeks() {
        val twelve = SemesterSync.mergeWeeks(
            listOf(listOf(course(zcmc = "12周")), listOf(course(zcmc = "2周"))),
        )
        assertEquals("12周、2周", twelve.single().zcmc)

        val reversed = SemesterSync.mergeWeeks(
            listOf(listOf(course(zcmc = "2周")), listOf(course(zcmc = "12周"))),
        )
        assertEquals("2周、12周", reversed.single().zcmc)

        val range = SemesterSync.mergeWeeks(
            listOf(listOf(course(zcmc = "11-16周")), listOf(course(zcmc = "1-16周"))),
        )
        assertEquals("11-16周、1-16周", range.single().zcmc)
    }

    @Test
    @DisplayName("已有起止时刻和教室不被后一周覆盖")
    fun existingCourseTimesAreNotOverwritten() {
        val merged = SemesterSync.mergeWeeks(
            listOf(
                listOf(course(kssj = "08:30", jssj = "09:15", jasmc = "BX-109", zcmc = "1-15周")),
                listOf(course(kssj = "07:00", jssj = "10:05", jasmc = "TY-101", zcmc = "16周")),
            ),
        )
        val item = merged.single()
        assertEquals("08:30", item.kssj)
        assertEquals("09:15", item.jssj)
        assertEquals("BX-109", item.jasmc)
        assertEquals("1-15周、16周", item.zcmc)
    }

    @Test
    @DisplayName("当周并进整学期缓存：不覆盖、不丢别的周，重复项只留一条")
    fun mergeWeekIntoKeepsWholeSemester() {
        val cached = SemesterSchedule(
            theorySchedule = listOf(
                course(jxbid = "GAOSHU", skxq = 1, ksjc = "1", jsjc = "2"),
                course(jxbid = "GAOSHU", skxq = 2, ksjc = "3", jsjc = "4"),
                course(jxbid = "GAOSHU", skxq = 4, ksjc = "3", jsjc = "4"),
            ),
            changeSchedule = emptyList(),
        )
        val weekly = SemesterSchedule(
            theorySchedule = listOf(course(jxbid = "GAOSHU", skxq = 2, ksjc = "3", jsjc = "4")),
            changeSchedule = emptyList(),
        )

        val merged = SemesterSync.mergeWeekInto(cached, weekly)

        assertEquals(3, merged.theorySchedule.size)
        assertEquals(listOf(1, 2, 4), merged.theorySchedule.map { it.skxq })
    }

    @Test
    @DisplayName("逐周拉取：有课的周才计数，同一 jxbid 的教师只问一次")
    fun fetchWeeksAndTeachersOncePerTeachingClass() {
        val transport = FakeTransport(
            scheduleBody = { week ->
                if (week in 2..5) {
                    """{"code":200,"data":{"theorySchedule":[
                      {"kcm":"高等数学","kbid":"KB-JX1","jxbid":"JX1","kssj":"08:30","jssj":"10:05",
                       "jasmc":"BX-310","skxq":1,"ksjc":"1","jsjc":"2","kch":"11124430","kxh":"13",
                       "zcmc":"2-5周","jxblx":"1"},
                      {"kcm":"高等数学","kbid":"KB-JX1B","jxbid":"JX1","kssj":"14:00","jssj":"15:35",
                       "jasmc":"BX-310","skxq":3,"ksjc":"5","jsjc":"6","kch":"11124430","kxh":"13",
                       "zcmc":"2-5周","jxblx":"1"}
                    ],"changeSchedule":[]}}"""
                } else {
                    """{"code":200,"data":{"theorySchedule":[],"changeSchedule":[]}}"""
                }
            },
            detailBody = {
                """{"code":200,"data":{"teacherInfo":[{"xm":"张三"},{"xm":"李四"}]}}"""
            },
        )

        val outcome = runBlocking { SemesterSync.fetch(transport, "2026-2027-1", maxWeek = 20) }

        assertEquals(20, outcome.weeksRequested)
        assertEquals(4, outcome.weeksWithData)
        assertEquals(2, outcome.courseCount)
        assertTrue(outcome.schedule.items().all { it.jsxm == "张三、李四" })
        assertEquals(2, outcome.teacherFilled)
        val detailBodies = transport.bodies.filter { it.first == SignerEndpoints.QUERY_SCHEDULE_DETAIL }
        assertEquals(1, detailBodies.size, "同一 jxbid 只能问一次")
        val parsed = Json.parseToJsonElement(detailBodies.single().second!!) as JsonObject
        assertEquals(setOf("jxbid", "kbid", "jxblx", "wid"), parsed.keys)
        assertEquals("JX1", (parsed["jxbid"] as JsonPrimitive).content)
        assertEquals("KB-JX1", (parsed["kbid"] as JsonPrimitive).content)
        assertEquals("1", (parsed["jxblx"] as JsonPrimitive).content)
        assertEquals("", (parsed["wid"] as JsonPrimitive).content)
    }

    @Test
    @DisplayName("教师详情失败不影响课表：姓名留空，课块照常返回")
    fun teacherFailureDoesNotBreakSchedule() {
        val transport = FakeTransport(
            scheduleBody = { week ->
                if (week == 1) {
                    """{"code":200,"data":{"theorySchedule":[
                      {"kcm":"数字逻辑","kbid":"KB-JX9","jxbid":"JX9","kssj":"10:25","jssj":"12:00",
                       "jasmc":"BS-355","skxq":3,"ksjc":"3","jsjc":"4","kch":"56050497","kxh":"04",
                       "zcmc":"1-15周","jxblx":"1"}
                    ],"changeSchedule":[]}}"""
                } else {
                    """{"code":200,"data":{"theorySchedule":[],"changeSchedule":[]}}"""
                }
            },
            failDetailFor = setOf("JX9"),
        )

        val outcome = runBlocking { SemesterSync.fetch(transport, "2026-2027-1", maxWeek = 4) }

        assertEquals(1, outcome.courseCount)
        assertEquals("", outcome.schedule.theorySchedule.single().jsxm)
        assertEquals(0, outcome.teacherFilled)
        assertEquals(1, outcome.teacherFailed)
    }

    @Test
    @DisplayName("教师详情连续失败达到上限就停，后面的教学班不再问，课表仍在")
    fun teacherLookupStopsAfterConsecutiveFailures() {
        val rows = (1..4).joinToString(",") { index ->
            """{"kcm":"课$index","kbid":"KB-$index","jxbid":"JX$index","kssj":"08:30","jssj":"10:05",
               "jasmc":"BX-310","skxq":1,"ksjc":"1","jsjc":"2","zcmc":"1-16周","jxblx":"1"}"""
        }
        val transport = FakeTransport(
            scheduleBody = { week ->
                if (week == 1) {
                    """{"code":200,"data":{"theorySchedule":[$rows],"changeSchedule":[]}}"""
                } else {
                    """{"code":200,"data":{"theorySchedule":[],"changeSchedule":[]}}"""
                }
            },
            failDetailFor = setOf("JX1", "JX2", "JX3", "JX4"),
        )

        val outcome = runBlocking { SemesterSync.fetch(transport, "2026-2027-1", maxWeek = 1) }

        assertEquals(4, outcome.courseCount)
        assertTrue(outcome.schedule.items().all { it.jsxm.isBlank() })
        val asked = transport.bodies
            .filter { it.first == SignerEndpoints.QUERY_SCHEDULE_DETAIL }
            .map { body ->
                Regex("\"jxbid\":\"([^\"]*)\"").find(body.second.orEmpty())?.groupValues?.get(1)
            }
        assertEquals(listOf("JX1", "JX2", "JX3"), asked)
        assertEquals(3, outcome.teacherFailed)
    }

    @Test
    @DisplayName("detailBody 只有 jxbid、kbid、jxblx、wid 四个键")
    fun detailBodyShape() {
        val parsed = Json.parseToJsonElement(SemesterSync.detailBody(course(jxbid = "JX1"))) as JsonObject
        assertEquals(setOf("jxbid", "kbid", "jxblx", "wid"), parsed.keys)
        assertEquals("", (parsed["wid"] as JsonPrimitive).content)
        assertEquals("1", (parsed["jxblx"] as JsonPrimitive).content)
    }

    @Test
    @DisplayName("失败周记健康原因，不把那一周当成没课")
    fun failedWeeksKeepTheirHealthReason() {
        val transport = FakeTransport(
            scheduleStatus = { week ->
                when (week) {
                    2 -> 412
                    3 -> 401
                    4 -> 500
                    else -> 200
                }
            },
            scheduleBody = { week ->
                if (week == 1) {
                    """{"code":200,"data":{"theorySchedule":[
                      {"kcm":"高等数学","kbid":"KB-JX1","jxbid":"JX1","kssj":"08:30","jssj":"10:05",
                       "jasmc":"BX-310","skxq":1,"ksjc":"1","jsjc":"2","zcmc":"1-16周","jxblx":"1"}
                    ],"changeSchedule":[]}}"""
                } else {
                    """{"code":200}"""
                }
            },
            detailBody = { """{"code":200,"data":{"teacherInfo":[{"xm":"张三"}]}}""" },
        )

        val outcome = runBlocking { SemesterSync.fetch(transport, "2026-2027-1", maxWeek = 5) }

        assertEquals(4, outcome.failedWeeks)
        assertEquals(1, outcome.courseCount)
        assertEquals("高等数学", outcome.schedule.theorySchedule.single().kcm)
        assertEquals(
            listOf(
                2 to HealthState.RUSHI_BLOCKED,
                3 to HealthState.SESSION_EXPIRED,
                4 to HealthState.API_ERROR,
                5 to HealthState.API_ERROR,
            ),
            outcome.weekFailures.map { it.week to it.state },
        )
    }

    @Test
    @DisplayName("教师详情返回空姓名不算失败，也不提前停")
    fun blankTeacherIsNotAFailure() {
        val rows = (1..4).joinToString(",") { index ->
            """{"kcm":"课$index","kbid":"KB-$index","jxbid":"JX$index","kssj":"08:30","jssj":"10:05",
               "jasmc":"BX-310","skxq":1,"ksjc":"1","jsjc":"2","zcmc":"1-16周","jxblx":"1"}"""
        }
        val transport = FakeTransport(
            scheduleBody = {
                """{"code":200,"data":{"theorySchedule":[$rows],"changeSchedule":[]}}"""
            },
            detailBody = { jxbid ->
                if (jxbid == "JX4") {
                    """{"code":200,"data":{"teacherInfo":[{"xm":"张三"}]}}"""
                } else {
                    """{"code":200,"data":{"teacherInfo":[]}}"""
                }
            },
        )

        val outcome = runBlocking { SemesterSync.fetch(transport, "2026-2027-1", maxWeek = 1) }

        val asked = transport.bodies
            .filter { it.first == SignerEndpoints.QUERY_SCHEDULE_DETAIL }
            .map { body ->
                Regex("\"jxbid\":\"([^\"]*)\"").find(body.second.orEmpty())?.groupValues?.get(1)
            }
        assertEquals(listOf("JX1", "JX2", "JX3", "JX4"), asked)
        assertEquals(0, outcome.teacherFailed)
        assertEquals("张三", outcome.schedule.items().single { it.jxbid == "JX4" }.jsxm)
        assertTrue(outcome.schedule.items().filter { it.jxbid != "JX4" }.all { it.jsxm.isBlank() })
    }
}
