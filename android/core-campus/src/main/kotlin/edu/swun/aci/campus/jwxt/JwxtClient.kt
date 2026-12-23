package edu.swun.aci.campus.jwxt

import edu.swun.aci.signer.session.CampusSession
import edu.swun.aci.signer.session.CampusSite
import edu.swun.aci.signer.session.HumanReason
import edu.swun.aci.signer.session.Method
import edu.swun.aci.signer.session.RequestBody
import edu.swun.aci.signer.session.SiteReadiness
import edu.swun.aci.signer.session.SiteRequest
import edu.swun.aci.signer.session.SiteResponse
import kotlinx.serialization.json.JsonObject

/**
 * 正方 JWXT 标准学期参数：`2026-2027-1` -> `xnm = "2026"`, `xqm = "3"`。
 * 映射规则：`1 -> "3"`、`2 -> "12"`、`3 -> "16"`。
 */
data class JwxtTermParams(
    val xnm: String,
    val xqm: String,
) {
    fun toFormFields(): Map<String, String> = linkedMapOf(
        "xnm" to xnm,
        "xqm" to xqm,
    )

    companion object {
        fun fromTermId(termId: String): JwxtTermParams? {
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
            return JwxtTermParams(xnm = xnm, xqm = xqm)
        }
    }
}

/**
 * 正方 JWXT 只读查询结果：集中收口 [SiteReadiness] 与 [SiteResponse] 的 6 分支错误语义。
 */
sealed class JwxtQueryResult {
    data class Ok(val json: JsonObject?) : JwxtQueryResult()
    data class SessionExpired(val detail: String) : JwxtQueryResult()
    data class TransportFailed(val detail: String) : JwxtQueryResult()
}

/**
 * 正方 JWXT 统一只读请求信封：负责 `session.ensure(site)`、表单分页拼装与 6 分支错误映射。
 */
class JwxtClient(
    private val session: CampusSession,
    private val site: CampusSite = CampusSite.JWXT,
) {
    suspend fun queryForm(
        path: String,
        fields: Map<String, String>,
        showCount: Int = 500,
        currentPage: Int = 1,
    ): JwxtQueryResult {
        when (val readiness = session.ensure(site)) {
            SiteReadiness.Ready -> Unit
            is SiteReadiness.NeedsHuman -> return mapReadiness(readiness)
        }
        val bodyFields = linkedMapOf<String, String>()
        bodyFields.putAll(fields)
        bodyFields["queryModel.showCount"] = showCount.toString()
        bodyFields["queryModel.currentPage"] = currentPage.toString()
        val request = SiteRequest(
            path = path,
            method = Method.POST,
            body = RequestBody.Form(bodyFields),
            idempotent = true,
        )
        return mapResponse(session.call(site, request))
    }

    suspend fun queryGet(path: String): JwxtQueryResult {
        when (val readiness = session.ensure(site)) {
            SiteReadiness.Ready -> Unit
            is SiteReadiness.NeedsHuman -> return mapReadiness(readiness)
        }
        val request = SiteRequest(
            path = path,
            idempotent = true,
        )
        return mapResponse(session.call(site, request))
    }

    companion object {
        fun mapReadiness(readiness: SiteReadiness.NeedsHuman): JwxtQueryResult =
            when (readiness.reason) {
                HumanReason.PAGE_CONTRACT_BROKEN ->
                    JwxtQueryResult.TransportFailed("${readiness.reason}: ${readiness.detail}")
                else ->
                    JwxtQueryResult.SessionExpired("${readiness.reason}: ${readiness.detail}")
            }

        fun mapResponse(response: SiteResponse): JwxtQueryResult =
            when (response) {
                is SiteResponse.Ok -> JwxtQueryResult.Ok(response.json)
                is SiteResponse.BusinessError -> JwxtQueryResult.TransportFailed(
                    "业务错误 ${response.code}: ${response.message}",
                )
                is SiteResponse.ShieldBlocked -> JwxtQueryResult.SessionExpired(response.detail)
                is SiteResponse.SessionExpired -> JwxtQueryResult.SessionExpired(response.detail)
                is SiteResponse.TransportFailed -> JwxtQueryResult.TransportFailed(response.detail)
                is SiteResponse.SignedRejected -> JwxtQueryResult.TransportFailed(response.detail)
            }
    }
}
