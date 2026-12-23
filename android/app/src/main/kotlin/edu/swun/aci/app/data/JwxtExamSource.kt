package edu.swun.aci.app.data

import edu.swun.aci.campus.exams.ExamFetch
import edu.swun.aci.campus.exams.JwxtExamPayloadParser
import edu.swun.aci.campus.jwxt.JwxtClient
import edu.swun.aci.campus.jwxt.JwxtQueryResult
import edu.swun.aci.campus.jwxt.JwxtTermParams
import edu.swun.aci.signer.session.CampusSession
import edu.swun.aci.signer.session.CampusSite

/**
 * 正方 JWXT 期末考试来源：复用已通 SSO 的 [CampusSite.JWXT] 会话（与 [edu.swun.aci.campus.scores.ZhengfangScoreSource] 同源）。
 *
 * 接口：`POST /jwglxt/kwgl/kscx_cxXsksxxIndex.html?doType=query&gnmkdm=N358105`
 * 表单参数：`xnm`（如 `2026`）、`xqm`（`1 -> "3"`、`2 -> "12"`、`3 -> "16"`）、
 * `queryModel.showCount=100`、`queryModel.currentPage=1`。
 */
class JwxtExamSource(
    session: CampusSession,
    site: CampusSite = CampusSite.JWXT,
) {

    private val client = JwxtClient(session, site)

    suspend fun loadTerm(termId: String): ExamFetch {
        val params = JwxtTermParams.fromTermId(termId)
            ?: return ExamFetch.TransportFailed("无效学期标识：$termId")

        return when (
            val result = client.queryForm(
                path = PATH_EXAM_SCHEDULE,
                fields = params.toFormFields(),
                showCount = 100,
                currentPage = 1,
            )
        ) {
            is JwxtQueryResult.Ok -> JwxtExamPayloadParser.parse(termId, result.json)
            is JwxtQueryResult.SessionExpired -> ExamFetch.SessionExpired(result.detail)
            is JwxtQueryResult.TransportFailed -> ExamFetch.TransportFailed(result.detail)
        }
    }

    internal fun parseTermParams(termId: String): Pair<String, String>? =
        JwxtTermParams.fromTermId(termId)?.let { it.xnm to it.xqm }

    companion object {
        const val PATH_EXAM_SCHEDULE: String =
            "/jwglxt/kwgl/kscx_cxXsksxxIndex.html?doType=query&gnmkdm=N358105"
    }
}
