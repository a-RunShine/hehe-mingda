package edu.swun.aci.clockin

import edu.swun.aci.clockin.home.ClockInStatus
import edu.swun.aci.clockin.home.ClockInStatusMapper
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * 把 `plan` / 账本 / 最近一次结果投影成首页右半卡与详情弹层要的五态。
 *
 * **五态只从 [ClockInStatusMapper.of] 取一次**，本文件只负责给每个状态配细节文案。
 * 这样首页半卡与详情弹层对同一份事实永远不会给出不同结论（#356 评审 STD-7 / STD-8）。
 *
 * 唯一的硬规则：**未核验不得映射成 [LateCheckInUiState.DONE]**。`code == 0` 但核验不到
 * 只能显示「已提交，待核对」（[LateCheckInUiState.VERIFY_REQUIRED]），不能显示「打卡成功」。
 */
object LateCheckInProjector {

    private val HHMM: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")

    fun project(
        now: LocalDateTime,
        plan: ClockInPlan?,
        ledger: ClockInLedgerEntry? = null,
        lastOutcome: ClockInOutcome? = null,
        /**
         * 后台晚打卡轮询是否正在运行。只改变 READY 态的副标题
         * （「正在轮询打卡…」），不新增状态、不压过终态。
         */
        pollingActive: Boolean = false,
        /**
         * 晚打卡开关是否开启。21:30 之前开着开关且尚未拉取当天时段时，
         * 直接展示「未到时段 · 21:30 自动开始」，不再误显示「时段未取到」。
         */
        enabled: Boolean = false,
    ): LateCheckInCard {
        val status = ClockInStatusMapper.of(
            lastOutcome = lastOutcome,
            plan = plan,
            ledger = ledger,
            now = now,
        )
        return when (status) {
            ClockInStatus.DONE -> doneCard(ledger, lastOutcome)
            ClockInStatus.VERIFY_REQUIRED -> verifyRequiredCard(plan, ledger, lastOutcome)
            ClockInStatus.CLOSED -> closedCard(now, plan, lastOutcome)
            ClockInStatus.READY -> readyCard(now, plan, pollingActive)
            ClockInStatus.NOT_YET -> notYetCard(now, plan, lastOutcome, enabled)
        }
    }

    // ------------------------------------------------------------------ DONE

    private fun doneCard(
        ledger: ClockInLedgerEntry?,
        lastOutcome: ClockInOutcome?,
    ): LateCheckInCard {
        val record = (lastOutcome as? ClockInOutcome.Submitted)?.record
        val pointName = record?.pointName ?: ledger?.point?.name.orEmpty()
        val at = record?.clockAt ?: ledger?.verifiedAt ?: ledger?.attemptAt
        val atText = at?.toLocalTime()?.format(HHMM)
        return LateCheckInCard(
            state = LateCheckInUiState.DONE,
            title = ClockInStatusMapper.label(ClockInStatus.DONE),
            subtitle = atText?.let { it + " · 记录已核对" } ?: "记录已核对",
            detail = if (pointName.isBlank()) "记录已核对" else "提交点：$pointName · 记录已核对",
            pointName = pointName,
            actionLabel = null,
            windowText = null,
        )
    }

    // ------------------------------------------------------- VERIFY_REQUIRED

    private fun verifyRequiredCard(
        plan: ClockInPlan?,
        ledger: ClockInLedgerEntry?,
        lastOutcome: ClockInOutcome?,
    ): LateCheckInCard {
        // 账本是最硬的事实：进程重启后 outcome 已经丢了，账本还在。
        when (ledger?.phase) {
            ClockInPhase.SUBMITTED -> return unverifiedCard(ledger.detail)
            ClockInPhase.ATTEMPTING -> return unverifiedCard("上一次提交中断，等待核验")
            ClockInPhase.FAILED -> return failedCard(ledger.detail, ledger)
            ClockInPhase.VERIFIED -> Unit
            null -> Unit
        }
        when (lastOutcome) {
            is ClockInOutcome.SubmittedUnverified -> return unverifiedCard(lastOutcome.detail)
            is ClockInOutcome.NeedsHuman -> return needsHumanCard(lastOutcome)
            is ClockInOutcome.Failed -> return failedCard(lastOutcome.detail, null)
            ClockInOutcome.OutsideFence -> return needsHumanCard(
                ClockInOutcome.NeedsHuman(
                    ClockInHumanReason.OUTSIDE_FENCE_PLACEHOLDER,
                    "提交点不在校园围栏内，请先换点",
                ),
            )
            is ClockInOutcome.Submitted,
            ClockInOutcome.AlreadyDone,
            ClockInOutcome.NotNeeded,
            ClockInOutcome.OutsideWindow,
            null,
            -> Unit
        }
        val reason = (plan as? ClockInPlan.Unavailable)?.reason
        if (reason == ClockInUnavailable.SESSION_UNAVAILABLE) {
            return unavailableCard(reason)
        }
        return LateCheckInCard(
            state = LateCheckInUiState.VERIFY_REQUIRED,
            title = ClockInStatusMapper.label(ClockInStatus.VERIFY_REQUIRED),
            subtitle = "晚打卡需要你看一眼",
            detail = "晚打卡状态暂时查不到，请回首页完成一次校园登录后再看",
            pointName = "",
            actionLabel = "去验证",
            windowText = null,
        )
    }

    // ----------------------------------------------------------------- CLOSED

    private fun closedCard(
        now: LocalDateTime,
        plan: ClockInPlan?,
        lastOutcome: ClockInOutcome?,
    ): LateCheckInCard {
        // 最近一次运行明确说「不在时段内」：即使缓存里还留着旧时段，也以运行结论为准。
        if (lastOutcome == ClockInOutcome.OutsideWindow) {
            return LateCheckInCard(
                state = LateCheckInUiState.CLOSED,
                title = ClockInStatusMapper.label(ClockInStatus.CLOSED),
                subtitle = "今天已过晚打卡时段",
                detail = "今天已过晚打卡时段，可到官方入口补录",
                pointName = "",
                actionLabel = "官方入口",
                windowText = null,
            )
        }
        return when (plan) {
            is ClockInPlan.Ready -> readyCard(now, plan)
            is ClockInPlan.Unavailable -> unavailableCard(plan.reason)
            null -> LateCheckInCard(
                state = LateCheckInUiState.CLOSED,
                title = ClockInStatusMapper.label(ClockInStatus.CLOSED),
                subtitle = "今天已过晚打卡时段",
                detail = "今天已过晚打卡时段，可到官方入口补录",
                pointName = "",
                actionLabel = "官方入口",
                windowText = null,
            )
        }
    }

    // ------------------------------------------------------------------ READY

    private fun readyCard(now: LocalDateTime, plan: ClockInPlan?, pollingActive: Boolean = false): LateCheckInCard {
        val ready = plan as? ClockInPlan.Ready
            ?: return LateCheckInCard(
                state = LateCheckInUiState.NOT_YET,
                title = "时段未取到",
                subtitle = "点一下重试",
                detail = "还没有拿到今天的晚打卡时段",
                pointName = "",
                actionLabel = "重试",
                windowText = null,
            )
        val windowText = windowText(ready.window)
        val pointName = ready.point.name
        // 轮询中复用「可打卡」态：只换副标题，不新增状态。
        val pollingSubtitle: String? = if (pollingActive) "正在轮询打卡…" else null
        return when {
            now.toLocalTime().isBefore(ready.window.start) -> LateCheckInCard(
                state = LateCheckInUiState.NOT_YET,
                title = "未到时段",
                subtitle = ready.window.start.format(HHMM) + " 后可打卡",
                detail = "今晚 " + windowText + " 可打卡",
                pointName = pointName,
                actionLabel = null,
                windowText = windowText,
            )
            ready.window.contains(now) -> LateCheckInCard(
                state = LateCheckInUiState.READY,
                title = ClockInStatusMapper.label(ClockInStatus.READY),
                subtitle = pollingSubtitle ?: ("今晚 " + windowText),
                detail = "提交点：" + pointName,
                pointName = pointName,
                actionLabel = "立即打卡",
                windowText = windowText,
            )
            else -> LateCheckInCard(
                state = LateCheckInUiState.CLOSED,
                title = ClockInStatusMapper.label(ClockInStatus.CLOSED),
                subtitle = "今晚 " + windowText + " 已结束",
                detail = "今天已过晚打卡时段，可到官方入口补录",
                pointName = pointName,
                actionLabel = "官方入口",
                windowText = windowText,
            )
        }
    }

    // ----------------------------------------------------------------- NOT_YET

    private fun notYetCard(
        now: LocalDateTime,
        plan: ClockInPlan?,
        lastOutcome: ClockInOutcome?,
        enabled: Boolean,
    ): LateCheckInCard {
        if (lastOutcome == ClockInOutcome.NotNeeded) {
            return LateCheckInCard(
                state = LateCheckInUiState.NOT_YET,
                title = "今日无需打卡",
                subtitle = "服务端今天不要求晚打卡",
                detail = "今天不要求晚打卡",
                pointName = "",
                actionLabel = null,
                windowText = null,
            )
        }
        return when (plan) {
            is ClockInPlan.Ready -> readyCard(now, plan)
            is ClockInPlan.Unavailable -> unavailableCard(plan.reason)
            // 21:30 之前开着开关且尚未拉取当天时段：直接写「未到时段 · 21:30 自动开始」。
            null -> if (enabled && now.toLocalTime().isBefore(POLLING_START)) {
                LateCheckInCard(
                    state = LateCheckInUiState.NOT_YET,
                    title = "未到时段",
                    subtitle = "21:30 自动开始",
                    detail = "今晚 21:30 自动开始轮询并立即打卡",
                    pointName = "",
                    actionLabel = null,
                    windowText = null,
                )
            } else {
                LateCheckInCard(
                    state = LateCheckInUiState.NOT_YET,
                    title = "时段未取到",
                    subtitle = "点一下重试",
                    detail = "还没有拿到今天的晚打卡时段",
                    pointName = "",
                    actionLabel = "重试",
                    windowText = null,
                )
            }
        }
    }

    private fun unavailableCard(reason: ClockInUnavailable): LateCheckInCard = when (reason) {
        ClockInUnavailable.NOT_NEEDED -> LateCheckInCard(
            state = LateCheckInUiState.NOT_YET,
            title = "今日无需打卡",
            subtitle = "服务端今天不要求晚打卡",
            detail = "今天不要求晚打卡",
            pointName = "",
            actionLabel = null,
            windowText = null,
        )
        ClockInUnavailable.ALREADY_DONE -> LateCheckInCard(
            state = LateCheckInUiState.DONE,
            title = ClockInStatusMapper.label(ClockInStatus.DONE),
            subtitle = "今天已经打过",
            detail = "今天已经完成晚打卡",
            pointName = "",
            actionLabel = null,
            windowText = null,
        )
        ClockInUnavailable.WINDOW_NOT_PUBLISHED -> LateCheckInCard(
            state = LateCheckInUiState.NOT_YET,
            title = "时段未取到",
            subtitle = "点一下重试",
            detail = "还没有拿到今天的晚打卡时段",
            pointName = "",
            actionLabel = "重试",
            windowText = null,
        )
        ClockInUnavailable.WINDOW_ABSENT -> LateCheckInCard(
            state = LateCheckInUiState.NOT_YET,
            title = "今日无晚打卡时段",
            subtitle = "周末或节假日不要求晚打卡",
            detail = "服务端今天没有下发晚打卡时段",
            pointName = "",
            actionLabel = null,
            windowText = null,
        )
        ClockInUnavailable.WINDOW_CLOSED -> LateCheckInCard(
            state = LateCheckInUiState.CLOSED,
            title = ClockInStatusMapper.label(ClockInStatus.CLOSED),
            subtitle = "今天已过晚打卡时段",
            detail = "可到官方入口补录",
            pointName = "",
            actionLabel = "官方入口",
            windowText = null,
        )
        ClockInUnavailable.SESSION_UNAVAILABLE -> LateCheckInCard(
            state = LateCheckInUiState.VERIFY_REQUIRED,
            title = ClockInStatusMapper.label(ClockInStatus.VERIFY_REQUIRED),
            subtitle = "登录过期 · 去验证 ›",
            detail = "完成一次校园登录即可恢复晚打卡",
            pointName = "",
            actionLabel = "去验证",
            windowText = null,
        )
        ClockInUnavailable.UNKNOWN -> LateCheckInCard(
            state = LateCheckInUiState.NOT_YET,
            title = "时段未取到",
            subtitle = "点一下重试",
            detail = "晚打卡状态暂时查不到",
            pointName = "",
            actionLabel = "重试",
            windowText = null,
        )
    }

    private fun unverifiedCard(detail: String): LateCheckInCard = LateCheckInCard(
        state = LateCheckInUiState.VERIFY_REQUIRED,
        title = "已提交，待核对",
        subtitle = "还没有核验到当天记录",
        detail = detail.ifBlank { "提交回包成功，但核验不到记录" },
        pointName = "",
        actionLabel = "查看详情",
        windowText = null,
    )

    private fun needsHumanCard(outcome: ClockInOutcome.NeedsHuman): LateCheckInCard {
        val action = when (outcome.reason) {
            ClockInHumanReason.NO_CREDENTIAL,
            ClockInHumanReason.CREDENTIAL_CORRUPT,
            ClockInHumanReason.CREDENTIAL_REJECTED,
            ClockInHumanReason.SESSION_EXPIRED,
            ClockInHumanReason.SHIELD_BLOCKED,
            -> "去验证"
            ClockInHumanReason.PAGE_CONTRACT_BROKEN,
            ClockInHumanReason.BUSINESS_REJECTED,
            ClockInHumanReason.OUTSIDE_FENCE_PLACEHOLDER,
            ClockInHumanReason.LEDGER_CORRUPT,
            ClockInHumanReason.UNKNOWN,
            -> "去处理"
        }
        val title = when (outcome.reason) {
            ClockInHumanReason.LEDGER_CORRUPT -> "本地账本损坏"
            ClockInHumanReason.PAGE_CONTRACT_BROKEN,
            ClockInHumanReason.BUSINESS_REJECTED,
            ClockInHumanReason.OUTSIDE_FENCE_PLACEHOLDER,
            ClockInHumanReason.UNKNOWN,
            -> "需处理"
            else -> ClockInStatusMapper.label(ClockInStatus.VERIFY_REQUIRED)
        }
        return LateCheckInCard(
            state = LateCheckInUiState.VERIFY_REQUIRED,
            title = title,
            subtitle = "晚打卡需要你看一眼",
            detail = outcome.detail,
            pointName = "",
            actionLabel = action,
            windowText = null,
        )
    }

    private fun failedCard(detail: String, ledger: ClockInLedgerEntry?): LateCheckInCard =
        LateCheckInCard(
            state = LateCheckInUiState.VERIFY_REQUIRED,
            title = "打卡失败",
            subtitle = "需要你看一眼",
            detail = detail.ifBlank { "晚打卡没有完成" },
            pointName = ledger?.point?.name.orEmpty(),
            actionLabel = "查看详情",
            windowText = null,
        )

    private fun windowText(window: ClockInWindow): String =
        window.start.format(HHMM) + "–" + window.end.format(HHMM)

    /** 每天固定 21:30 开始轮询（与平台闹钟同一时刻，界面只做展示）。 */
    private val POLLING_START: java.time.LocalTime = java.time.LocalTime.of(21, 30)
}
