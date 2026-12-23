package edu.swun.aci.campus.scores

import edu.swun.aci.campus.jwxt.JwxtClient
import edu.swun.aci.campus.jwxt.JwxtQueryResult
import edu.swun.aci.signer.session.CampusSession
import edu.swun.aci.signer.session.CampusSite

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
    session: CampusSession,
    private val path: String,
    site: CampusSite = CampusSite.JWXT,
) : ScoreSource {

    private val client = JwxtClient(session, site)

    override suspend fun load(term: ScoreTerm): ScoreFetch {
        val separator = if (path.contains('?')) '&' else '?'
        return when (val result = client.queryGet("$path${separator}xnxqdm=${term.id}")) {
            is JwxtQueryResult.Ok -> result.json?.let { ScorePayloadParser.parse(term, it) }
                ?: ScoreFetch.NoData
            is JwxtQueryResult.SessionExpired -> ScoreFetch.SessionExpired(result.detail)
            is JwxtQueryResult.TransportFailed -> ScoreFetch.TransportFailed(result.detail)
        }
    }
}
