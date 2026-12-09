package edu.swun.aci.signer

/**
 * 登录落地事务的窄端口。
 *
 * 平台 adapter 包住 Keystore 凭据库、整学期缓存与应用内运行日志；
 * 事务本身不引用 Android、WebView 或 DataStore 类型，整段流程可在 JVM 上跑。
 */

/** 本机凭据库：读取三态，保存布尔结果，清除与「有没有」分开。 */
interface CredentialVault {
    fun load(): CredentialLoad
    fun save(username: String, password: String): Boolean
    fun clear()
    fun hasCredential(): Boolean
}

/** 整学期缓存的读取三态；损坏不跨接缝抛成 Android 异常。 */
sealed class SemesterCacheLoad {
    data object Absent : SemesterCacheLoad()
    data class Present(val snapshot: CachedSemesterSnapshot) : SemesterCacheLoad()
    data class Corrupt(val reason: String) : SemesterCacheLoad()
}

/** 整学期课的缓存端口。[save] 与文件落盘同义，失败直接抛出。 */
interface SemesterCachePort {
    suspend fun load(): SemesterCacheLoad

    suspend fun save(
        plan: SemesterSchedule,
        term: String,
        week: Int,
        nowEpochMillis: Long,
        teacherEnrichmentAttempted: Boolean,
    )

    suspend fun clear()
}

/** 登录页可见的两个阶段。 */
enum class LoginPhase {
    AUTHENTICATING,
    FETCHING_SEMESTER,
}

/** 登录阶段回调；宿主据此更新登录页。 */
fun interface LoginProgress {
    fun onPhase(phase: LoginPhase)
}

/**
 * 事务自己发起的「清业务会话」。
 *
 * 与 [PageTransport.clearAuthSessionPreservingRushi] 分开：传输层那次会
 * `ensureCreatedAndWarmed()`（真打网络并重建 view），而登录前的清理必须用独立 probe
 * 离线完成，否则首次登录会在未登录状态下真打教务首页。宿主仍拥有 probe 生命周期，
 * 只把「清一次」作为回调交给事务。
 */
fun interface SessionScrubber {
    suspend fun clearAuthSessionPreservingRushi(): CookieClearOutcome
}

/**
 * 提交序列的宿主动作：在保存整学期缓存之后、置为已提交之前执行。
 *
 * 它不是端口，而是提交序列的宿主副作用（换号时清理课程元数据与旧身份）。
 * 它抛异常时事务仍算未提交，按统一回滚出口处理——与旧实现里
 * 「清理写在线程标记 `sessionCommitted = true` 之前」一致。
 */
fun interface LoginCommitHook {
    suspend fun beforeCommit()
}
