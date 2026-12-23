package edu.swun.aci.app.data

import edu.swun.aci.campus.exams.ExamFetch
import edu.swun.aci.campus.exams.JwxtExamPayloadParser
import edu.swun.aci.signer.session.CampusSession
import edu.swun.aci.signer.session.CampusSite
import edu.swun.aci.signer.session.HumanReason
import edu.swun.aci.signer.session.Method
import edu.swun.aci.signer.session.RequestBody
import edu.swun.aci.signer.session.SiteReadiness
import edu.swun.aci.signer.session.SiteRequest
import edu.swun.aci.signer.session.SiteResponse

/**
 * 正方 JWXT 期末考试来源：复用已通 SSO 的 [CampusSite.JWXT] 会话（与 [edu.swun.aci.campus.scores.ZhengfangScoreSource] 同源）。
 *
 * 接口：`POST /jwglxt/kwgl/kscx_cxXsksxxIndex.html?doType=query&gnmkdm=N358105`
 * 表单参数：`xnm`（如 `2026`）、`xqm`（`1 -> "3"`、`2 -> "12"`、`3 -> "16"`）、
 * `queryModel.showCount=100`、`queryModel.currentPage=1`。
 */
class JwxtExamSource(
    private val session: CampusSession,
    private val site: CampusSite = CampusSite.JWXT,
) {

    suspend fun loadTerm(termId: String): ExamFetch {
        val (xnm, xqm) = parseTermParams(termId)
            ?: return ExamFetch.TransportFailed("无效学期标识：$termId")

        when (val readiness = session.ensure(site)) {
            SiteReadiness.Ready -> Unit
            is SiteReadiness.NeedsHuman -> return when (readiness.reason) {
                HumanReason.PAGE_CONTRACT_BROKEN -> ExamFetch.TransportFailed(readiness.detail)
                else -> ExamFetch.SessionExpired(readiness.detail)
            }
        }

        val request = SiteRequest(
            path = PATH_EXAM_SCHEDULE,
            method = Method.POST,
            body = RequestBody.Form(
                linkedMapOf(
                    "xnm" to xnm,
                    "xqm" to xqm,
                    "queryModel.showCount" to "100",
                    "queryModel.currentPage" to "1",
                ),
            ),
            idempotent = true,
        )

        return when (val response = session.call(site, request)) {
            is SiteResponse.Ok -> JwxtExamPayloadParser.parse(termId, response.json)
            is SiteResponse.BusinessError -> ExamFetch.TransportFailed(
                "业务错误 ${response.code}: ${response.message}",
            )
            is SiteResponse.ShieldBlocked -> ExamFetch.SessionExpired(response.detail)
            is SiteResponse.SessionExpired -> ExamFetch.SessionExpired(response.detail)
            is SiteResponse.TransportFailed -> ExamFetch.TransportFailed(response.detail)
            is SiteResponse.SignedRejected -> ExamFetch.TransportFailed(response.detail)
        }
    }

    internal fun parseTermParams(termId: String): Pair<String, String>? {
        val parts = termId.trim().split('-')
        if (parts.size < 3) return null
        val xnm = parts[0].trim()
        if (xnm.length != 4 || !xnm.all { it.isDigit() }) return null
        val xqm = when (parts.last().trim()) {
            "1" -> "3"
            "2" -> "12"
            "3" -> "16"
            else -> return null
        }
        return xnm to xqm
    }

    companion object {
        const val PATH_EXAM_SCHEDULE: String =
            "/jwglxt/kwgl/kscx_cxXsksxxIndex.html?doType=query&gnmkdm=N358105"
    }
}
