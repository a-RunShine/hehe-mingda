package edu.swun.aci.app.data

import android.content.Context
import edu.swun.aci.app.web.EcardAccountContext
import edu.swun.aci.app.web.EcardWebBridge
import edu.swun.aci.app.web.JwxtCampusSession
import edu.swun.aci.app.web.NativeGatewayCampusSession
import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.ecard.EcardReader
import edu.swun.aci.campus.exams.ExamFetch
import edu.swun.aci.campus.scores.CreditSummary
import edu.swun.aci.campus.scores.CreditSummaryReadout
import edu.swun.aci.campus.scores.FallbackScoreSource
import edu.swun.aci.campus.scores.ScoreBoard
import edu.swun.aci.campus.scores.ScoreQuery
import edu.swun.aci.campus.scores.ScoreTerm
import edu.swun.aci.campus.scores.ScoresReadout
import edu.swun.aci.campus.scores.ZhengfangScoreSource

/**
 * 校园只读数据门面：统一持有复用的 [JwxtCampusSession]、[EcardReader]、
 * 成绩 / 学分 / 考试只读数据源与 [FallbackScoreSource] 组合，并收口账号切换清理。
 *
 * `MainActivity` 通过这一层读取校园数据，不再各处重复构造会话与手写清理三连。
 */
class CampusReadoutFacade(
    private val context: Context,
    accountProvider: () -> EcardAccountContext,
) {
    val jwxtSession: JwxtCampusSession = JwxtCampusSession()

    private val nativeSession: NativeGatewayCampusSession by lazy {
        NativeGatewayCampusSession(context)
    }

    val ecardReader: EcardReader by lazy {
        EcardReader(
            source = EcardWebBridge(
                context = context,
                nativeSession = nativeSession,
                accountProvider = accountProvider,
            ),
        ).also { DebugScheduleSeed.applyPendingEcard(it) }
    }

    val examSource: JwxtExamSource by lazy {
        JwxtExamSource(session = jwxtSession)
    }

    val zhengfangScoreSource: ZhengfangScoreSource by lazy {
        ZhengfangScoreSource(session = jwxtSession)
    }

    val creditSummaryReadout: CreditSummaryReadout by lazy {
        CreditSummaryReadout(source = zhengfangScoreSource)
    }

    val scoresReadout: ScoresReadout by lazy {
        ScoresReadout(
            source = FallbackScoreSource(
                primary = zhengfangScoreSource,
                fallback = GatewayScoreSource(session = nativeSession),
            ),
            cache = FileScoreCache(context),
        )
    }

    private val academicScheduleSource by lazy { JwxtScheduleSource(jwxtSession) }

    fun scheduleBrowsingSource(
        activeTerm: () -> String,
        attendance: suspend (String, Int) -> edu.swun.aci.signer.SemesterSync.Outcome,
    ) = ScheduleBrowsingSource(activeTerm, academicScheduleSource::load, attendance)

    suspend fun loadExams(termId: String): ExamFetch = examSource.loadTerm(termId)

    suspend fun loadCreditSummary(
        gradeYear: String?,
        customTargets: Map<String, Double>,
    ): Readout<CreditSummary> = creditSummaryReadout.load(
        gradeYear = gradeYear,
        customTargets = customTargets,
    )

    suspend fun loadScores(
        termId: String,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): Readout<ScoreBoard> {
        val effectiveTermId = termId.trim()
        if (effectiveTermId.isEmpty()) {
            return Readout.Missing(ReadoutReason.NO_DATA)
        }
        return scoresReadout.scores(
            ScoreQuery(
                term = ScoreTerm(id = effectiveTermId, name = effectiveTermId),
                nowEpochMillis = nowEpochMillis,
            ),
        )
    }

    /** 账号切换或退出时一次性清理一卡通内存态、会话缓存与 Cookie。 */
    fun resetOnAccountChange() {
        ecardReader.reset()
        EcardWebBridge.clearSessionCache()
        EcardWebBridge.clearEcardCookies()
    }
}
