package edu.swun.aci.campus.scores

import edu.swun.aci.signer.session.CampusSession
import edu.swun.aci.signer.session.CampusSite
import edu.swun.aci.signer.session.HumanReason
import edu.swun.aci.signer.session.SiteReadiness
import edu.swun.aci.signer.session.SiteRequest
import edu.swun.aci.signer.session.SiteResponse

/**
 * 生产成绩来源：走 [CampusSession] 的 JWXT 站点，把会话返回值翻译成 [ScoreFetch]。
 *
 * 终点路径由调用方给出（真实成绩接口抓包定稿前不在这里写死），学期作为 `xnxqdm`
 * 查询参数追加。适配器只负责「会话 → 成绩语义」，字段解析交给 [ScorePayloadParser]。
 *
 * 映射口径：
 * - 站点未就绪：凭据 / 会话 / 盾牌问题 → 需要人验证；页面契约破裂 → 可重试的接口失败；
 * - 响应 `Ok` 但没有 JSON → [ScoreFetch.NoData]（不是空成绩）；
 * - 业务错误码 / 传输失败 / 签名被拒 → 可重试失败；
 * - `SessionExpired` / `ShieldBlocked` → 需要重新验证。
 */
class SessionScoreSource(
    private val session: CampusSession,
    private val path: String,
    private val site: CampusSite = CampusSite.JWXT,
) : ScoreSource {

    override suspend fun load(term: ScoreTerm): ScoreFetch {
        when (val readiness = session.ensure(site)) {
            SiteReadiness.Ready -> Unit
            is SiteReadiness.NeedsHuman -> return when (readiness.reason) {
                HumanReason.PAGE_CONTRACT_BROKEN -> ScoreFetch.TransportFailed(
                    "${readiness.reason}: ${readiness.detail}",
                )
                else -> ScoreFetch.SessionExpired("${readiness.reason}: ${readiness.detail}")
            }
        }

        val separator = if (path.contains('?')) '&' else '?'
        val request = SiteRequest(
            path = "$path${separator}xnxqdm=${term.id}",
            idempotent = true,
        )

        return when (val response = session.call(site, request)) {
            is SiteResponse.Ok -> response.json?.let { ScorePayloadParser.parse(term, it) }
                ?: ScoreFetch.NoData
            is SiteResponse.BusinessError -> ScoreFetch.TransportFailed(
                "业务错误 ${response.code}: ${response.message}",
            )
            is SiteResponse.ShieldBlocked -> ScoreFetch.SessionExpired(response.detail)
            is SiteResponse.SessionExpired -> ScoreFetch.SessionExpired(response.detail)
            is SiteResponse.TransportFailed -> ScoreFetch.TransportFailed(response.detail)
            is SiteResponse.SignedRejected -> ScoreFetch.TransportFailed(response.detail)
        }
    }
}
