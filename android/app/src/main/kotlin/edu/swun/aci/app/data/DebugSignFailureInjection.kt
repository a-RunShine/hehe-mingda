package edu.swun.aci.app.data

import edu.swun.aci.app.BuildConfig
import edu.swun.aci.signer.SignFailure
import edu.swun.aci.signer.SignFailureReason
import edu.swun.aci.signer.SignFailureSource
import edu.swun.aci.signer.SignFailureStatus

/**
 * debug 构建专用的签到失败注入（#253）。
 *
 * 目的：让提醒链路（首页红卡 → 浮动卡片 / 列表 → 合并通知 → 补签成功 / 活动过期收口）
 * 能在真机上按需重复验收，不必等一次真实提交失败。
 *
 * **release 构建不可达**：每个入口第一行都是 [BuildConfig.DEBUG] 守卫，界面入口
 * 也在 MainActivity 里被同一个常量包住。为什么用运行期常量守卫而不是新增
 * `src/debug` 源码集：本仓库目前没有 debug 源码集，而入口要从既有「测试模拟」页
 * 触发；源码集方案要么让 main 引用只在 debug 存在的符号（release 编译不过），要么
 * 在 main 加一层空实现再靠反射换实现（多一条只在测试时走的分支）。常量守卫只有
 * 一个分支，且能被源码守门钉住。
 */
object DebugSignFailureInjection {

    /** 注入事实的 activityId 前缀；真实活动 ID 不会带它。 */
    const val ACTIVITY_ID_PREFIX: String = DataStoreStateStore.DEBUG_INJECT_ACTIVITY_PREFIX

    /** 注入事实保留时长：留足时间在真机上走完红卡 → 浮动卡片 → 通知。 */
    const val EXPIRES_IN_MILLIS: Long = 30 * 60 * 1000L

    /**
     * 只开放两种原因，覆盖不同的文案与按钮分支：
     * `OUT_OF_SCOPE` → 「位置不在范围」；`UNKNOWN_SERVER_REASON` → 「教务没说原因」。
     */
    val REASONS: List<SignFailureReason> = listOf(
        SignFailureReason.OUT_OF_SCOPE,
        SignFailureReason.UNKNOWN_SERVER_REASON,
    )

    /** 同一原因重复注入落到同一条事实：`recordInjectedSignFailure` 按 activityId 幂等合并。 */
    fun activityIdFor(reason: SignFailureReason): String {
        return ACTIVITY_ID_PREFIX + reason.wire.lowercase()
    }

    /**
     * 写入一条 `AUTO` / `OPEN` / 未弹过、还没到过期时间的注入失败。
     *
     * 来源必须是 [SignFailureSource.AUTO]：`MANUAL_TEST` 会被投影与通知过滤掉，
     * 走了也看不到提醒。release 构建返回 null，不写任何东西。
     */
    suspend fun inject(
        store: DataStoreStateStore,
        reason: SignFailureReason,
        nowEpochMillis: Long = System.currentTimeMillis(),
    ): String? {
        if (!BuildConfig.DEBUG) return null
        if (reason !in REASONS) return null
        val failure = SignFailure(
            activityId = activityIdFor(reason),
            courseName = "调试注入 · " + reason.wire,
            roomName = "BS-241",
            courseTime = "08:30-10:05",
            occurredAtEpochMillis = nowEpochMillis,
            expiresAtEpochMillis = nowEpochMillis + EXPIRES_IN_MILLIS,
            reason = reason,
            detail = "debug injection (#253)",
            status = SignFailureStatus.OPEN,
            prompted = false,
            source = SignFailureSource.AUTO,
        )
        store.recordInjectedSignFailure(failure)
        // 只有事实真的变成可见的 OPEN 才回报成功：写入被终态挡住时不能让 toast 说「已注入」。
        val written = store.signFailureById(failure.activityId)
        val visible = written != null &&
            written.source == SignFailureSource.AUTO &&
            written.status == SignFailureStatus.OPEN &&
            !written.prompted &&
            written.isOpenAt(nowEpochMillis)
        return if (visible) {
            AcceptanceLog.event("injected", "activityId=" + failure.activityId + " reason=" + reason.wire)
            failure.activityId
        } else {
            null
        }
    }

    /** 模拟补签成功收口：只作用在注入事实上，返回实际变更条数。release 构建返回 0。 */
    suspend fun resolveInjected(store: DataStoreStateStore): Int {
        if (!BuildConfig.DEBUG) return 0
        val count = REASONS.count { store.markInjectedSignFailureResolved(activityIdFor(it)) }
        AcceptanceLog.event("resolved", "count=" + count)
        return count
    }

    /** 模拟活动过期收口：只作用在仍 OPEN 的注入事实上，返回实际变更条数。release 构建返回 0。 */
    suspend fun expireInjected(store: DataStoreStateStore): Int {
        if (!BuildConfig.DEBUG) return 0
        val count = REASONS.count { store.markInjectedSignFailureExpired(activityIdFor(it)) }
        AcceptanceLog.event("expired", "count=" + count)
        return count
    }

    /** 清除注入：只删 [ACTIVITY_ID_PREFIX] 前缀的记录，真实失败保留。release 构建返回 0。 */
    suspend fun clear(store: DataStoreStateStore): Int {
        if (!BuildConfig.DEBUG) return 0
        val count = store.clearInjectedSignFailures()
        AcceptanceLog.event("cleared", "count=" + count)
        return count
    }
}
