package edu.swun.aci.app.data

import android.content.Context
import androidx.datastore.core.CorruptionException
import edu.swun.aci.app.ui.app.LoginEntryPresentation
import edu.swun.aci.app.web.RecentRunLogStore
import edu.swun.aci.signer.CachedSemesterSnapshot
import edu.swun.aci.signer.LoginPhase
import edu.swun.aci.signer.LoginProgress
import edu.swun.aci.signer.RunLog
import edu.swun.aci.signer.SemesterCacheLoad
import edu.swun.aci.signer.SemesterCachePort
import edu.swun.aci.signer.SemesterSchedule

/**
 * 登录落地事务的平台 adapter 层。
 *
 * 事务住在纯 JVM 的 `:core-signer` 里，只认窄端口；这一层把端口接到
 * Keystore 凭据库、整学期文件缓存、应用内运行日志与登录页阶段上。
 * 只做转发与三态翻译，不放任何登录顺序判断。
 */

/** [SemesterCachePort] 的文件实现：损坏跨接缝只报 `Corrupt`，不把 Android 异常抛进事务。 */
class SemesterCacheAdapter(private val cache: SemesterCache) : SemesterCachePort {

    override suspend fun load(): SemesterCacheLoad = try {
        val loaded = cache.load()
        if (loaded == null) {
            SemesterCacheLoad.Absent
        } else {
            SemesterCacheLoad.Present(
                CachedSemesterSnapshot(
                    term = loaded.term,
                    syncedAtEpochMillis = loaded.syncedAtEpochMillis,
                    schedule = loaded.schedule,
                    teacherEnrichmentAttempted = loaded.teacherEnrichmentAttempted,
                ),
            )
        }
    } catch (e: CorruptionException) {
        SemesterCacheLoad.Corrupt(e.message ?: e.javaClass.simpleName)
    }

    override suspend fun save(
        plan: SemesterSchedule,
        term: String,
        week: Int,
        nowEpochMillis: Long,
        teacherEnrichmentAttempted: Boolean,
    ) {
        cache.save(plan, term, week, nowEpochMillis, teacherEnrichmentAttempted)
    }

    override suspend fun clear() {
        cache.clear()
    }
}

/** [RunLog] 的实现：脱敏与裁剪仍由 [RecentRunLogStore] / `RecentRunLog` 负责。 */
class RecentRunLogAdapter(context: Context) : RunLog {

    private val appContext = context.applicationContext

    override fun append(text: String) {
        RecentRunLogStore.append(appContext, text)
    }
}

/** [LoginProgress] 的实现：把事务的两个阶段翻成登录页现有的两句文案。 */
class LoginProgressAdapter(private val update: (String) -> Unit) : LoginProgress {

    override fun onPhase(phase: LoginPhase) {
        update(
            when (phase) {
                LoginPhase.AUTHENTICATING -> LoginEntryPresentation.PHASE_AUTHENTICATING
                LoginPhase.FETCHING_SEMESTER -> LoginEntryPresentation.PHASE_SEMESTER
            },
        )
    }
}
