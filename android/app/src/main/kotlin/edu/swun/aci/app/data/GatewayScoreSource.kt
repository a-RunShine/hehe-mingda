package edu.swun.aci.app.data

import edu.swun.aci.campus.scores.ScoreFetch
import edu.swun.aci.campus.scores.ScorePayloadParser
import edu.swun.aci.campus.scores.ScoreSource
import edu.swun.aci.campus.scores.ScoreTerm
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
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put

/**
 * 原生网关成绩来源（#366）：通过 `app.swun.edu.cn` 免盾牌查询学期列表
 * （`/jwCampus/score/getXnXq.do`）与单学期成绩（`/jwCampus/score/getScore.do`）。
 */
class GatewayScoreSource(
    private val session: CampusSession,
) : ScoreSource {

    suspend fun fetchTerms(): List<ScoreTerm> {
        if (session.ensure(CampusSite.NATIVE_GATEWAY) !is SiteReadiness.Ready) return emptyList()
        val resp = session.call(
            CampusSite.NATIVE_GATEWAY,
            SiteRequest(path = PATH_SCORE_TERMS, method = Method.POST, idempotent = true),
        )
        val json = (resp as? SiteResponse.Ok)?.json ?: return emptyList()
        val list = (json["list"] as? JsonArray) ?: return emptyList()
        return list.mapNotNull { elem ->
            val obj = runCatching { elem.jsonObject }.getOrNull() ?: return@mapNotNull null
            val xn = (obj["xn"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
                ?: return@mapNotNull null
            val xq = (obj["xq"] as? JsonPrimitive)?.intOrNull
                ?: (obj["xq"] as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull()
                ?: return@mapNotNull null
            ScoreTerm(id = "$xn-$xq", name = "$xn 第${xq}学期")
        }
    }

    override suspend fun load(term: ScoreTerm): ScoreFetch {
        when (val readiness = session.ensure(CampusSite.NATIVE_GATEWAY)) {
            SiteReadiness.Ready -> Unit
            is SiteReadiness.NeedsHuman -> return when (readiness.reason) {
                HumanReason.PAGE_CONTRACT_BROKEN -> ScoreFetch.TransportFailed(readiness.detail)
                else -> ScoreFetch.SessionExpired(readiness.detail)
            }
        }

        val (year, xq) = parseYearAndXq(term.id) ?: return ScoreFetch.NoData
        val body = buildJsonObject {
            put("year", year)
            put("xq", xq)
            put("trainTypeCode", kotlinx.serialization.json.JsonNull)
            put("offset", 1)
        }.toString()

        val resp = session.call(
            CampusSite.NATIVE_GATEWAY,
            SiteRequest(
                path = PATH_SCORE_LIST,
                method = Method.POST,
                body = RequestBody.Json(body),
                idempotent = true,
            ),
        )
        return when (resp) {
            is SiteResponse.Ok -> {
                val json = resp.json ?: return ScoreFetch.NoData
                val parsed = ScorePayloadParser.parse(term, json)
                if (parsed is ScoreFetch.NoData && (json["list"] as? JsonArray)?.isEmpty() == true) {
                    ScoreFetch.Ok(published = false, courses = emptyList())
                } else {
                    parsed
                }
            }
            is SiteResponse.SessionExpired,
            is SiteResponse.ShieldBlocked,
            -> ScoreFetch.SessionExpired("需要重新验证校园账号")
            is SiteResponse.BusinessError -> ScoreFetch.TransportFailed("业务错误 ${resp.code}: ${resp.message}")
            is SiteResponse.TransportFailed -> ScoreFetch.TransportFailed(resp.detail)
            is SiteResponse.SignedRejected -> ScoreFetch.TransportFailed(resp.detail)
        }
    }

    private fun parseYearAndXq(termId: String): Pair<String, Int>? {
        val parts = termId.split('-')
        if (parts.size < 3) return null
        val xq = parts.last().toIntOrNull() ?: return null
        val year = parts.dropLast(1).joinToString("-")
        if (year.isBlank()) return null
        return year to xq
    }

    companion object {
        const val PATH_SCORE_TERMS: String = "/jwCampus/score/getXnXq.do"
        const val PATH_SCORE_LIST: String = "/jwCampus/score/getScore.do"
    }
}
