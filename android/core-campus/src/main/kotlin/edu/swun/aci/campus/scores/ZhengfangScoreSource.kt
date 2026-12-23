package edu.swun.aci.campus.scores

import edu.swun.aci.campus.jwxt.JwxtClient
import edu.swun.aci.campus.jwxt.JwxtQueryResult
import edu.swun.aci.campus.jwxt.JwxtTermParams
import edu.swun.aci.signer.session.CampusSession
import edu.swun.aci.signer.session.CampusSite
import kotlinx.serialization.json.JsonObject

/**
 * 全部学期成绩的来源返回语义（正方 JWXT 只读）。
 *
 * 四态分开，不把失败压成空数据：[SessionExpired] 要重新验证，[TransportFailed] 可重试，
 * [NoData] 是接口没有返回可用成绩列表，[Ok] 才是可汇总的数据。
 */
sealed class CreditFetch {
    data class Ok(
        val courses: List<ScoreCourse>,
        val requirement: GraduationRequirement = GraduationRequirement(),
    ) : CreditFetch()

    data object NoData : CreditFetch()

    data class SessionExpired(val detail: String) : CreditFetch()

    data class TransportFailed(val detail: String) : CreditFetch()
}

/** 全学期成绩 + 毕业学分要求的只读来源端口。 */
interface CreditSource {
    suspend fun loadAll(gradeYear: String?): CreditFetch
}

/**
 * 正方 JWXT 成绩来源：复用已通 SSO 的 [CampusSite.JWXT] 会话（无瑞数）。
 *
 * - 个人成绩查询：`POST /jwglxt/cjcx/cjcx_cxXsgrcj.html?doType=query&gnmkdm=N305005`，
 *   表单 `xnm=""`、`xqm=""`、`queryModel.showCount=500`、`queryModel.currentPage=1`；
 * - 最低毕业学分：`POST /jwglxt/jxzxjhgl/jxzxjhck_cxJxzxjhckIndex.html?doType=query&gnmkdm=N153540`，
 *   按 `njdm_id` 尝试读取 `zdbyxf` 与可选分类最低要求；读不到就留空（null），不造假数。
 */
class ZhengfangScoreSource(
    session: CampusSession,
    site: CampusSite = CampusSite.JWXT,
) : CreditSource, ScoreSource {

    private val client = JwxtClient(session, site)

    /**
     * 单学期成绩视图：正方可用时优先正方；不可用时由 [FallbackScoreSource] 回退网关。
     */
    override suspend fun load(term: ScoreTerm): ScoreFetch = when (val fetched = loadTerm(term)) {
        is CreditFetch.Ok -> ScoreFetch.Ok(
            published = true,
            courses = fetched.courses,
        )
        CreditFetch.NoData -> ScoreFetch.NoData
        is CreditFetch.SessionExpired -> ScoreFetch.SessionExpired(fetched.detail)
        is CreditFetch.TransportFailed -> ScoreFetch.TransportFailed(fetched.detail)
    }

    override suspend fun loadAll(gradeYear: String?): CreditFetch {
        val scores = queryScores(linkedMapOf("xnm" to "", "xqm" to ""))
        if (scores !is CreditFetch.Ok) return scores

        // requirement 读取失败不影响成绩本身：要求缺失时返回空要求（不造假数）。
        val planFields = linkedMapOf<String, String>()
        val year = gradeYear?.trim().orEmpty()
        if (year.isNotEmpty()) planFields["njdm_id"] = year
        val requirement = when (val result = client.queryForm(PATH_PLAN, planFields)) {
            is JwxtQueryResult.Ok -> parseRequirement(result.json)
            else -> GraduationRequirement()
        }
        return CreditFetch.Ok(scores.courses, requirement)
    }

    /** 单学期正方查询（`xnm` / `xqm` 经 [JwxtTermParams] 从 `YYYY-YYYY-N` 换算）。 */
    suspend fun loadTerm(term: ScoreTerm): CreditFetch {
        val params = JwxtTermParams.fromTermId(term.id) ?: return CreditFetch.NoData
        return queryScores(params.toFormFields())
    }

    private suspend fun queryScores(fields: Map<String, String>): CreditFetch =
        when (val result = client.queryForm(PATH_SCORES, fields)) {
            is JwxtQueryResult.Ok -> parseScores(result.json)
            is JwxtQueryResult.SessionExpired -> CreditFetch.SessionExpired(result.detail)
            is JwxtQueryResult.TransportFailed -> CreditFetch.TransportFailed(result.detail)
        }

    private fun parseScores(json: JsonObject?): CreditFetch =
        when (val parsed = ZhengfangScoreParser.parse(json)) {
            is ZhengfangScoreFetch.Ok -> CreditFetch.Ok(parsed.courses)
            ZhengfangScoreFetch.NoData -> CreditFetch.NoData
            is ZhengfangScoreFetch.SessionExpired -> CreditFetch.SessionExpired(parsed.detail)
            is ZhengfangScoreFetch.TransportFailed -> CreditFetch.TransportFailed(parsed.detail)
        }

    private fun parseRequirement(json: JsonObject?): GraduationRequirement =
        ZhengfangRequirementParser.parse(json)

    companion object {
        const val PATH_SCORES: String =
            "/jwglxt/cjcx/cjcx_cxXsgrcj.html?doType=query&gnmkdm=N305005"
        const val PATH_PLAN: String =
            "/jwglxt/jxzxjhgl/jxzxjhck_cxJxzxjhckIndex.html?doType=query&gnmkdm=N153540"
    }
}

/** 单学期成绩回退：优先正方 JWXT，失败或空数据时回退既有网关来源。 */
class FallbackScoreSource(
    private val primary: ScoreSource,
    private val fallback: ScoreSource,
) : ScoreSource {
    override suspend fun load(term: ScoreTerm): ScoreFetch {
        val first = primary.load(term)
        if (first is ScoreFetch.Ok && first.courses.isNotEmpty()) return first
        val second = fallback.load(term)
        return when {
            second is ScoreFetch.Ok -> second
            // 正方明确说「未公布」（Ok 空表）时保留这个语义，不被网关的 NoData 覆盖。
            first is ScoreFetch.Ok -> first
            second is ScoreFetch.NoData -> first
            else -> second
        }
    }
}

/**
 * 全部学期学分汇总的只读取数：把 [CreditSource] 的四态翻译成 [edu.swun.aci.campus.Readout]。
 *
 * - Ok 且有通过课程 → Fresh(汇总)；
 * - Ok 但没有任何成绩 / NoData → Missing(NO_DATA)（诚实空态，不是失败）；
 * - SessionExpired → Failed(SESSION)；TransportFailed → Failed(TRANSPORT)。
 */
class CreditSummaryReadout(
    private val source: CreditSource,
) {
    suspend fun load(
        gradeYear: String?,
        customTargets: Map<String, Double> = emptyMap(),
    ): edu.swun.aci.campus.Readout<CreditSummary> {
        return when (val fetched = source.loadAll(gradeYear)) {
            is CreditFetch.Ok -> {
                if (fetched.courses.isEmpty()) {
                    edu.swun.aci.campus.Readout.Missing(edu.swun.aci.campus.ReadoutReason.NO_DATA)
                } else {
                    val summary = CreditSummaryCalculator.summarize(
                        courses = fetched.courses,
                        schoolCategoryRequirements = fetched.requirement.categoryMinCredits,
                        customTargets = customTargets,
                        minGraduationCredits = fetched.requirement.minTotalCredits,
                    )
                    if (summary.passedCourseCount == 0) {
                        edu.swun.aci.campus.Readout.Missing(edu.swun.aci.campus.ReadoutReason.NO_DATA)
                    } else {
                        edu.swun.aci.campus.Readout.Fresh(summary)
                    }
                }
            }
            CreditFetch.NoData ->
                edu.swun.aci.campus.Readout.Missing(edu.swun.aci.campus.ReadoutReason.NO_DATA)
            is CreditFetch.SessionExpired ->
                edu.swun.aci.campus.Readout.Failed(edu.swun.aci.campus.ReadoutReason.SESSION)
            is CreditFetch.TransportFailed ->
                edu.swun.aci.campus.Readout.Failed(edu.swun.aci.campus.ReadoutReason.TRANSPORT)
        }
    }
}
