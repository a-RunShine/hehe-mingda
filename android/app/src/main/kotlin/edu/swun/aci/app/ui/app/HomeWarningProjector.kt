package edu.swun.aci.app.ui.app

import edu.swun.aci.app.data.DutyBlockerKind
import edu.swun.aci.app.probe.DutyRemediationAction
import edu.swun.aci.app.probe.DutyWarningKind
import edu.swun.aci.signer.UnmatchedLocation

/**
 * 首页右上角统一警告的纯投影（#163）。
 *
 * 输入是已经判定完的事实：同步失败、值守阻塞项、本地提醒、整学期未匹配地点、课表过期。
 * 这里只排序和收成顶部展示，不再看「今天有没有这门课」或自动值守开关。
 * 同一份输入只产出一份结果；处理掉一条就是从列表里拿走它再投影一次。
 *
 * 排序与去重只在这里做一次：停摆类硬故障（淡红）严格排在非致命提醒（琥珀）之前，
 * 同 id 只保留第一次出现。首页看板只消费这份结果，不再另写一套排序。
 */
object HomeWarningProjector {

    fun project(facts: HomeWarningFacts): HomeWarningProjection {
        val drafts = ArrayList<Pair<HomeWarningRank, HomeWarningEntry>>(8)
        val seen = HashSet<String>()
        fun add(rank: HomeWarningRank, id: String, make: (String) -> HomeWarningEntry) {
            // 同 id 去重：保留第一次出现，后面的不再追加。
            if (!seen.add(id)) return
            drafts += rank to make(id)
        }

        for (blocker in facts.blockers) {
            val rank = rankOf(blocker.kind)
            add(rank, "blocker:" + blocker.kind.wire) { id ->
                entry(
                    id = id,
                    rank = rank,
                    title = blockerTitle(blocker.kind),
                    detail = blocker.detail,
                    action = HomeWarningAction.REMEDIATE,
                    remediation = blocker.action,
                )
            }
        }
        val banner = facts.syncFailure
        if (banner != null && !syncCoveredByBlocker(banner, facts.blockers)) {
            val rank = rankOf(banner.kind)
            add(rank, "sync:" + banner.kind.name) { id ->
                entry(
                    id = id,
                    rank = rank,
                    title = banner.title,
                    detail = listOf(banner.message, banner.hint).filter { it.isNotBlank() }.joinToString("\n"),
                    action = HomeWarningAction.FIX_SYNC_FAILURE,
                )
            }
        }
        facts.localSignals.firstOrNull { it.kind == DutyWarningKind.SEMESTER_CACHE_EXPIRED }?.let { cache ->
            add(HomeWarningRank.SEMESTER_CACHE_EXPIRED, "cache:semester") { id ->
                entry(
                    id = id,
                    rank = HomeWarningRank.SEMESTER_CACHE_EXPIRED,
                    title = "本地课表过期",
                    detail = cache.message.ifBlank { "请联网同步一次本学期课表。" },
                    action = HomeWarningAction.REFRESH_SEMESTER,
                )
            }
        }
        val unmatched = facts.unmatchedLocations.filter { it.originalName.trim().isNotEmpty() }
        when (unmatched.size) {
            0 -> Unit
            1 -> {
                val location = unmatched[0]
                val name = location.originalName.trim()
                add(
                    HomeWarningRank.UNMATCHED_LOCATION,
                    "unmatched:" + location.suggestedRule.bindingKey + ":" + name,
                ) { id ->
                    entry(
                        id = id,
                        rank = HomeWarningRank.UNMATCHED_LOCATION,
                        title = name,
                        detail = "未匹配地点",
                        action = HomeWarningAction.OPEN_LOCATIONS,
                        roomName = name,
                    )
                }
            }
            else -> {
                val names = unmatched.map { it.originalName.trim() }
                add(HomeWarningRank.UNMATCHED_LOCATION, "unmatched:grouped") { id ->
                    entry(
                        id = id,
                        rank = HomeWarningRank.UNMATCHED_LOCATION,
                        title = names.size.toString() + " 处地点待选",
                        detail = names.joinToString("、"),
                        action = HomeWarningAction.OPEN_LOCATIONS,
                        roomName = null,
                    )
                }
            }
        }
        facts.localSignals.firstOrNull { it.kind == DutyWarningKind.BATTERY_OPTIMIZATION_NOT_IGNORED }?.let { battery ->
            add(HomeWarningRank.BATTERY_OPTIMIZATION, "local:battery") { id ->
                entry(
                    id = id,
                    rank = HomeWarningRank.BATTERY_OPTIMIZATION,
                    title = "电池优化未忽略",
                    detail = battery.message,
                    action = HomeWarningAction.REMEDIATE,
                    remediation = battery.action ?: DutyRemediationAction.OPEN_BATTERY_OPTIMIZATION,
                )
            }
        }
        facts.localSignals.firstOrNull { it.kind == DutyWarningKind.NOTIFICATION_PERMISSION_MISSING }?.let { notice ->
            add(HomeWarningRank.NOTIFICATION_PERMISSION, "local:notification") { id ->
                entry(
                    id = id,
                    rank = HomeWarningRank.NOTIFICATION_PERMISSION,
                    title = "通知权限未开",
                    detail = notice.message,
                    action = HomeWarningAction.REMEDIATE,
                    remediation = notice.action ?: DutyRemediationAction.OPEN_NOTIFICATION_SETTINGS,
                )
            }
        }
        val entries = drafts.sortedBy { it.first.ordinal }.map { it.second }
        return projectionOf(entries)
    }

    /** 一条已经处理完：从当前列表拿走它，槽位按剩下的最高优先重新收口。 */
    fun without(current: HomeWarningProjection, id: String): HomeWarningProjection {
        if (current.entries.none { it.id == id }) return current
        return projectionOf(current.entries.filter { it.id != id })
    }

    private fun projectionOf(entries: List<HomeWarningEntry>): HomeWarningProjection {
        val head = entries.firstOrNull()
        val display = when (entries.size) {
            0 -> HomeWarningDisplay(
                mode = HomeWarningSlotMode.HIDDEN,
                title = null,
                actionLine = null,
                total = 0,
                sheetTitle = null,
                severity = null,
            )
            1 -> HomeWarningDisplay(
                mode = HomeWarningSlotMode.SINGLE,
                title = head?.title,
                actionLine = "去处理 ›",
                total = 1,
                sheetTitle = null,
                severity = head?.severity,
            )
            else -> HomeWarningDisplay(
                mode = HomeWarningSlotMode.MULTIPLE,
                title = head?.title,
                actionLine = "去处理 › · 共 ${entries.size} 项",
                total = entries.size,
                sheetTitle = "待处理提醒 · 共 ${entries.size} 项",
                severity = head?.severity,
            )
        }
        return HomeWarningProjection(entries = entries, display = display)
    }

    private fun entry(
        id: String,
        rank: HomeWarningRank,
        title: String,
        detail: String,
        action: HomeWarningAction,
        remediation: DutyRemediationAction? = null,
        roomName: String? = null,
    ): HomeWarningEntry = HomeWarningEntry(
        id = id,
        severity = if (rank < HomeWarningRank.UNMATCHED_LOCATION) {
            HomeWarningSeverity.HARD
        } else {
            HomeWarningSeverity.ADVISORY
        },
        title = title,
        detail = detail,
        action = action,
        remediation = remediation,
        roomName = roomName,
    )

    private fun syncCoveredByBlocker(banner: HomeFailureBanner, blockers: List<HomeBlockerFact>): Boolean {
        val ranks = blockers.map { rankOf(it.kind) }.toSet()
        return rankOf(banner.kind) in ranks
    }

    private fun rankOf(kind: DutyBlockerKind): HomeWarningRank = when (kind) {
        DutyBlockerKind.CORRUPT_STATE -> HomeWarningRank.CORRUPT_STATE
        DutyBlockerKind.SESSION_EXPIRED -> HomeWarningRank.SESSION_OR_CREDENTIAL
        DutyBlockerKind.EXACT_ALARM_DENIED -> HomeWarningRank.EXACT_ALARM_DENIED
        DutyBlockerKind.SERVICE_START_REFUSED -> HomeWarningRank.SERVICE_START_REFUSED
        DutyBlockerKind.PROBE_STALLED -> HomeWarningRank.PROBE_STALLED
        DutyBlockerKind.SERVICE_INTERRUPTED -> HomeWarningRank.SERVICE_INTERRUPTED
        DutyBlockerKind.RUSHI_BLOCKED -> HomeWarningRank.RUSHI_BLOCKED
        DutyBlockerKind.SYNC_FAILED -> HomeWarningRank.SYNC_FAILURE
    }

    private fun rankOf(kind: edu.swun.aci.signer.LoginFailureKind): HomeWarningRank = when (kind) {
        edu.swun.aci.signer.LoginFailureKind.WRONG_CREDENTIALS,
        edu.swun.aci.signer.LoginFailureKind.NO_CREDENTIAL,
        edu.swun.aci.signer.LoginFailureKind.CREDENTIAL_CORRUPT,
        edu.swun.aci.signer.LoginFailureKind.AUTO_RELOGIN_OFF,
        edu.swun.aci.signer.LoginFailureKind.COOKIE_RESIDUAL,
        -> HomeWarningRank.SESSION_OR_CREDENTIAL
        edu.swun.aci.signer.LoginFailureKind.RUSHI_BLOCKED -> HomeWarningRank.RUSHI_BLOCKED
        edu.swun.aci.signer.LoginFailureKind.TRANSIENT,
        edu.swun.aci.signer.LoginFailureKind.API_ERROR,
        edu.swun.aci.signer.LoginFailureKind.INTERNAL_INCONSISTENT,
        -> HomeWarningRank.SYNC_FAILURE
    }

    private fun blockerTitle(kind: DutyBlockerKind): String = when (kind) {
        DutyBlockerKind.CORRUPT_STATE -> "本地状态损坏"
        DutyBlockerKind.SESSION_EXPIRED -> "登录已失效"
        DutyBlockerKind.EXACT_ALARM_DENIED -> "精确闹钟被拒"
        DutyBlockerKind.SERVICE_START_REFUSED -> "服务无法启动"
        DutyBlockerKind.PROBE_STALLED -> "探测已卡住"
        DutyBlockerKind.SERVICE_INTERRUPTED -> "窗内服务中断"
        DutyBlockerKind.RUSHI_BLOCKED -> "需要人机校验"
        DutyBlockerKind.SYNC_FAILED -> "同步失败"
    }
}

/**
 * 硬故障在前、非致命在后。顺序就是优先级，改这里等于改首页先给用户看哪一条。
 * 未匹配地点是第一条非致命提醒。
 */
private enum class HomeWarningRank {
    CORRUPT_STATE,
    SESSION_OR_CREDENTIAL,
    EXACT_ALARM_DENIED,
    SEMESTER_CACHE_EXPIRED,
    SERVICE_START_REFUSED,
    PROBE_STALLED,
    SERVICE_INTERRUPTED,
    RUSHI_BLOCKED,
    SYNC_FAILURE,
    UNMATCHED_LOCATION,
    BATTERY_OPTIMIZATION,
    NOTIFICATION_PERMISSION,
}

enum class HomeWarningSeverity { HARD, ADVISORY }

enum class HomeWarningSlotMode { HIDDEN, SINGLE, MULTIPLE }

/** 槽位上的一条点下去要做的事。界面只按这个分发，不再自己猜。 */
enum class HomeWarningAction {
    FIX_SYNC_FAILURE,
    REFRESH_SEMESTER,
    OPEN_LOCATIONS,
    REMEDIATE,
}

data class HomeBlockerFact(
    val kind: DutyBlockerKind,
    val detail: String,
    val action: DutyRemediationAction?,
)

/** 判定层已经给出的本地提醒。地点类不在这里用，整学期未匹配另走 [HomeWarningFacts.unmatchedLocations]。 */
data class HomeLocalSignal(
    val kind: DutyWarningKind,
    val message: String,
    val action: DutyRemediationAction?,
)

data class HomeWarningFacts(
    val syncFailure: HomeFailureBanner? = null,
    val blockers: List<HomeBlockerFact> = emptyList(),
    val localSignals: List<HomeLocalSignal> = emptyList(),
    val unmatchedLocations: List<UnmatchedLocation> = emptyList(),
)

data class HomeWarningEntry(
    val id: String,
    val severity: HomeWarningSeverity,
    val title: String,
    val detail: String,
    val action: HomeWarningAction,
    val remediation: DutyRemediationAction? = null,
    val roomName: String? = null,
)

data class HomeWarningDisplay(
    val mode: HomeWarningSlotMode,
    val title: String?,
    val actionLine: String?,
    val total: Int,
    val sheetTitle: String?,
    val severity: HomeWarningSeverity?,
)

data class HomeWarningProjection(
    val entries: List<HomeWarningEntry>,
    val display: HomeWarningDisplay,
)
