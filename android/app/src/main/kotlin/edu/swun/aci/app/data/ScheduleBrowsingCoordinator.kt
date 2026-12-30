package edu.swun.aci.app.data

import androidx.datastore.core.CorruptionException
import edu.swun.aci.signer.HealthState
import edu.swun.aci.signer.SemesterSchedule
import edu.swun.aci.signer.SemesterSync

/**
 * 浏览学期的界面状态（Spec #53 第一期）。
 *
 * 「浏览中」只影响课表页：在读 / 值守学期（[SemesterCache]）的状态完全不在这里。
 */
sealed interface BrowsingUiState {
    /** 没有浏览别的学期：课表页显示在读学期。 */
    data object Idle : BrowsingUiState

    data class Loading(val termId: String, val refreshing: Boolean) : BrowsingUiState

    data class Loaded(
        val termId: String,
        val schedule: SemesterSchedule,
        val maxWeek: Int,
        val syncedAtEpochMillis: Long,
        val weekFailures: List<SemesterSyncWeekFailure> = emptyList(),
    ) : BrowsingUiState

    /**
     * 教务返回了 200 但整学期没有任何课：[detail] 用大白话说明「可能尚未开放」。
     * 这也涵盖真机实测过的未开放下学期返回（HTTP 200 + 空数组）。
     */
    data class EmptyUnpublished(
        val termId: String,
        val weekFailures: List<SemesterSyncWeekFailure> = emptyList(),
    ) : BrowsingUiState

    data class Error(
        val termId: String,
        val message: String,
        val weekFailures: List<SemesterSyncWeekFailure> = emptyList(),
    ) : BrowsingUiState
}

/**
 * 浏览学期拉取协调器（Spec #53 第一期）。
 *
 * 只做三件事：按学期读浏览缓存、未命中或手动刷新时调 [SemesterSync.fetch] 按指定
 * `xnxqdm` 拉取、把结果写进 [BrowsingScheduleStore]。
 *
 * **绝不触碰**：`LoginTransaction`、`SemesterRefreshPolicy`、`DailyScheduleSnapshot`、
 * `ScheduleApply`、桌面小组件刷新信号，以及 [SemesterCache] 本身。
 */
class ScheduleBrowsingCoordinator(
    private val store: BrowsingScheduleStore,
    private val fetch: suspend (term: String, maxWeek: Int) -> SemesterSync.Outcome,
    private val nowEpochMillis: () -> Long = { System.currentTimeMillis() },
    private val publish: (BrowsingUiState) -> Unit = {},
    private val fromAcademicSystem: Boolean = false,
    private val isCurrent: () -> Boolean = { true },
) {

    var state: BrowsingUiState = BrowsingUiState.Idle
        private set

    /**
     * 选择并展示某个浏览学期。
     *
     * @param forceRefresh true = 手动「刷新该学期课表」，跳过缓存强制重拉。
     */
    suspend fun select(termId: String, maxWeek: Int, forceRefresh: Boolean = false): BrowsingUiState {
        val term = termId.trim()
        if (term.isEmpty()) return selectActive()
        if (!forceRefresh) {
            val cached = try {
                store.load(term)
            } catch (e: CorruptionException) {
                return emit(
                    BrowsingUiState.Error(term, "浏览学期课表缓存损坏，请点「刷新该学期课表」重新拉取。"),
                )
            }
            // 空结果只是上次查询时的发布状态，不能阻止后来已发布的课表被再次查询。
            if (cached != null && cached.schedule.items().isNotEmpty() &&
                (!fromAcademicSystem || cached.fromAcademicSystem)) {
                return emit(
                    BrowsingUiState.Loaded(
                        termId = term,
                        schedule = cached.schedule,
                        maxWeek = cached.maxWeek,
                        syncedAtEpochMillis = cached.syncedAtEpochMillis,
                        weekFailures = cached.weekFailures,
                    ),
                )
            }
        }
        emit(BrowsingUiState.Loading(term, refreshing = forceRefresh))
        return loadFromNetwork(term, maxWeek)
    }

    /** 回到在读学期：丢弃浏览态，不动任何缓存。 */
    fun selectActive(): BrowsingUiState = emit(BrowsingUiState.Idle)

    /** 退出登录 / 切换账号：清空全部浏览缓存并把状态复位。 */
    fun clearAll(): BrowsingUiState {
        store.clearAll()
        return emit(BrowsingUiState.Idle)
    }

    private suspend fun loadFromNetwork(
        term: String,
        maxWeek: Int,
    ): BrowsingUiState {
        val outcome = try {
            fetch(term, maxWeek)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            return emit(
                BrowsingUiState.Error(
                    term,
                    "拉取失败：" + e.javaClass.simpleName + "，请稍后重试。",
                ),
            )
        }
        // 账号切换或新查询后，旧请求即使不响应取消也不能把旧账号数据写回磁盘。
        if (!isCurrent()) return state
        val failures = outcome.weekFailures.map {
            SemesterSyncWeekFailure(it.week, it.state.wire, it.detail)
        }
        val courseCount = outcome.courseCount
        // 整轮所有周都失败：不能把旧缓存覆盖成空，明确报错并列出失败周。
        if (outcome.weeksRequested > 0 && outcome.failedWeeks >= outcome.weeksRequested) {
            return emit(
                BrowsingUiState.Error(
                    term,
                    if (outcome.weekFailures.all { it.state == HealthState.SESSION_EXPIRED }) {
                        "教务登录已失效，请重新登录校园账号后刷新该学期课表。"
                    } else {
                        "拉取失败：第 " + failedWeeksText(outcome.weekFailures.map { it.week }) +
                            " 周都没拿到教务数据。请稍后刷新。"
                    },
                    failures,
                ),
            )
        }
        // 有数据但部分周失败：保存已拿到的数据，同时保留失败周明细让界面如实说明。
        if (courseCount > 0) {
            val saved = try {
                store.save(
                    schedule = outcome.schedule,
                    term = term,
                    maxWeek = maxWeek,
                    nowEpochMillis = nowEpochMillis(),
                    weekFailures = failures,
                    fromAcademicSystem = fromAcademicSystem,
                )
                true
            } catch (e: Exception) {
                false
            }
            if (!saved) {
                return emit(
                    BrowsingUiState.Error(term, "浏览学期课表保存失败，请重试。", failures),
                )
            }
            return emit(
                BrowsingUiState.Loaded(
                    termId = term,
                    schedule = outcome.schedule,
                    maxWeek = maxWeek,
                    syncedAtEpochMillis = nowEpochMillis(),
                    weekFailures = failures,
                ),
            )
        }
        // 没有课：全部周成功 = 教务暂无排课 / 尚未开放；有失败周 = 失败，不能冒充空。
        if (failures.isNotEmpty()) {
            return emit(
                BrowsingUiState.Error(
                    term,
                    "拉取不完整：第 " + failedWeeksText(outcome.weekFailures.map { it.week }) +
                        " 周没拿到教务数据。",
                    failures,
                ),
            )
        }
        try {
            store.save(
                schedule = outcome.schedule,
                term = term,
                maxWeek = maxWeek,
                nowEpochMillis = nowEpochMillis(),
                weekFailures = emptyList(),
                fromAcademicSystem = fromAcademicSystem,
            )
        } catch (_: Exception) {
            // 空结果写不进去不影响本次展示；下次再选会重新拉一次。
        }
        return emit(
            BrowsingUiState.EmptyUnpublished(term),
        )
    }

    private fun emit(next: BrowsingUiState): BrowsingUiState {
        state = next
        publish(next)
        return next
    }

    private fun failedWeeksText(weeks: List<Int>): String =
        weeks.sorted().joinToString("、")

    companion object {
        /** 把 [SemesterSync.Outcome] 的周失败状态码转成界面可读的短句。 */
        fun failureLabel(wire: String): String = when (wire) {
            HealthState.RUSHI_BLOCKED.wire -> "人机校验拦截"
            HealthState.SESSION_EXPIRED.wire -> "登录已失效"
            else -> "接口异常"
        }
    }
}

/** 学期目录来源：校园网关已有学期列表。接口收窄成只返回学期代号。 */
fun interface ScheduleTermSource {
    suspend fun fetchTermIds(): List<String>
}
