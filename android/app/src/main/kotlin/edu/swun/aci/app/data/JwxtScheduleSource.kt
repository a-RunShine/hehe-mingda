package edu.swun.aci.app.data

import edu.swun.aci.campus.jwxt.JwxtTermParams
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.HealthState
import edu.swun.aci.signer.InsightEngine
import edu.swun.aci.signer.SemesterSchedule
import edu.swun.aci.signer.SemesterSync
import edu.swun.aci.signer.WeekResolver
import edu.swun.aci.signer.session.CampusSession
import edu.swun.aci.signer.session.CampusSite
import edu.swun.aci.signer.session.HumanReason
import edu.swun.aci.signer.session.Method
import edu.swun.aci.signer.session.RequestBody
import edu.swun.aci.signer.session.SiteReadiness
import edu.swun.aci.signer.session.SiteRequest
import edu.swun.aci.signer.session.SiteResponse
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/** 教务「学生个人课表」按学期一次只读查询；不使用考勤系统的逐周查询与合并规则。 */
class JwxtScheduleSource(private val session: CampusSession) {

    suspend fun load(termId: String, maxWeek: Int): SemesterSync.Outcome {
        val weekCount = maxWeek.coerceIn(1, MAX_WEEK)
        fun failure(state: HealthState, detail: String) = SemesterSync.Outcome(
            SemesterSchedule(), weekCount, 0, 0, 0,
            (1..weekCount).map { SemesterSync.WeekFailure(it, state, detail) },
        )

        val term = JwxtTermParams.fromTermId(termId)
            ?: return failure(HealthState.API_ERROR, "无法识别所选学期")
        when (val readiness = session.ensure(CampusSite.JWXT)) {
            SiteReadiness.Ready -> Unit
            is SiteReadiness.NeedsHuman -> return when (readiness.reason) {
                HumanReason.SHIELD_BLOCKED -> failure(HealthState.RUSHI_BLOCKED, "教务系统需要安全验证")
                HumanReason.PAGE_CONTRACT_BROKEN -> failure(HealthState.API_ERROR, "教务系统页面不可用")
                else -> failure(HealthState.SESSION_EXPIRED, "请先登录教务系统")
            }
        }
        val response = session.call(
            CampusSite.JWXT,
            SiteRequest(
                path = "/jwglxt/kbcx/xskbcx_cxXsgrkb.html?gnmkdm=N2151",
                method = Method.POST,
                body = RequestBody.Form(term.toFormFields() + mapOf("kzlx" to "ck", "xsdm" to "", "kclbdm" to "")),
                idempotent = true,
            ),
        )
        val rows = when (response) {
            is SiteResponse.Ok -> {
                val payload = response.json
                if (payload?.get("success") == JsonPrimitive(false)) {
                    return failure(HealthState.API_ERROR, "教务课表查询未成功")
                }
                (payload?.get("kbList") as? JsonArray)?.takeIf { response.status == 200 }
                    ?: return failure(HealthState.API_ERROR, "教务课表返回格式异常")
            }
            is SiteResponse.SessionExpired -> return failure(HealthState.SESSION_EXPIRED, "教务登录已过期")
            is SiteResponse.ShieldBlocked -> return failure(HealthState.RUSHI_BLOCKED, "教务系统需要安全验证")
            is SiteResponse.BusinessError, is SiteResponse.TransportFailed, is SiteResponse.SignedRejected ->
                return failure(HealthState.API_ERROR, "未能从教务系统读取课表")
        }
        val teachingWeeks = mutableSetOf<Int>()
        val blocks = rows.map { element ->
            val row = element as? JsonObject
            val block = row?.let { parseBlock(it, term) }
                ?: return failure(HealthState.API_ERROR, "教务课表记录不完整或不属于所选学期")
            teachingWeeks.addAll(block.second)
            block.first
        }
        return SemesterSync.Outcome(
            SemesterSchedule(theorySchedule = blocks), weekCount,
            teachingWeeks.count { it <= weekCount }, blocks.count { it.jsxm.isNotEmpty() }, 0,
        )
    }

    private fun parseBlock(row: JsonObject, term: JwxtTermParams): Pair<CourseScheduleItem, Set<Int>>? {
        if (row.text("xnm") != term.xnm || row.text("xqm") != term.xqm) return null
        val name = row.text("kcmc") ?: return null
        val day = row.text("xqj")?.toIntOrNull()?.takeIf { it in 1..7 } ?: return null
        val periods = PERIODS.matchEntire(row.text("jcs") ?: row.text("jc") ?: "") ?: return null
        val start = periods.groupValues[1].toInt()
        val end = periods.groupValues[2].ifEmpty { periods.groupValues[1] }.toInt()
        if (start !in 1..end) return null
        val startTime = InsightEngine.periodStart(start) ?: return null
        val endTime = InsightEngine.periodEnd(end) ?: return null
        val rawWeeks = row.text("zcd") ?: return null
        val weeks = sortedSetOf<Int>()
        for (chunk in rawWeeks.split(WEEK_SEPARATORS)) {
            if (NUMBERS.findAll(chunk).any { it.value.toIntOrNull() !in 1..MAX_WEEK }) return null
            val part = WeekResolver.resolve(CourseScheduleItem(zcmc = chunk))
            if (part.warnings.isNotEmpty() || part.weeks.isEmpty()) return null
            weeks.addAll(part.weeks)
        }
        // 正方的单双周后缀只修饰所在的逗号分段；考勤课表解析器会把尾部后缀扩展到前面。
        // 大多数课块保留教务原始文字，只在两种语义不等价时展开，避免错删前一段的课。
        val weekLabel = if (WeekResolver.resolve(CourseScheduleItem(zcmc = rawWeeks)).weeks == weeks) rawWeeks
            else weeks.joinToString("、", postfix = "周")
        return CourseScheduleItem(
            kcm = name, jxbid = row.text("jxb_id").orEmpty(), kch = row.text("kch").orEmpty(),
            skxq = day, ksjc = start.toString(), jsjc = end.toString(),
            kssj = InsightEngine.fmtClock(startTime), jssj = InsightEngine.fmtClock(endTime),
            zcmc = weekLabel, jasmc = row.text("cdmc").orEmpty(), jsxm = row.text("xm").orEmpty(),
        ) to weeks
    }

    private fun JsonObject.text(key: String): String? =
        (get(key) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private companion object {
        const val MAX_WEEK = 30
        val PERIODS = Regex("""(?:第\s*)?(\d{1,2})(?:\s*[-~～–—至]\s*(\d{1,2}))?\s*节?""")
        val WEEK_SEPARATORS = Regex("[,，、;；]")
        val NUMBERS = Regex("""\d+""")
    }
}
