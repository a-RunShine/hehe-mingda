package edu.swun.aci.app.ui.app

import edu.swun.aci.signer.LoginFailureKind

/**
 * 首页今日课表区的**诚实状态**（#126 / #120 评审 M2）。
 *
 * ## 为什么需要它
 *
 * [HomeState.todayCourses] 在三种完全不同的情况下都是空列表：
 *  1. 从来没有同步过（`semester == null`，`syncing == false`）；
 *  2. 正在同步（`syncing == true`）；
 *  3. 这次同步失败了；
 *  4. 确实今天没课。
 *
 * 旧界面只看 `isEmpty()`，于是把前三种都写成「今天没课 / 好好休息」——
 * 用户在一场失败的同步之后被告知「今天没课」，然后错过签到。
 *
 * ## 为什么是纯函数
 *
 * 「该说哪句话」是判定，不是布局；放在 Composable 里就只能靠截图发现，
 * 而这条错误在截图上长得和正常空态一模一样。
 */
enum class HomeTodayPhase {
    /** 从未同步过：没有课表，也没有失败记录。 */
    NOT_SYNCED,

    /** 正在同步：不要下结论。 */
    SYNCING,

    /** 上次同步失败：说失败，说原因，绝不冒充「今天没课」。 */
    SYNC_FAILED,

    /** 课表在、今天确实没课：**只有这一种**能说「今天没课」。 */
    NO_CLASS_TODAY,

    /** 今天有课。 */
    HAS_CLASS,
}

/** 今日课表空态的两行文案。 */
data class HomeEmptyCopy(val title: String, val detail: String)

/** 同步失败的事实：三态都要能区分（密码错 / 人机校验 / 接口异常）。首页右上角警告槽消费它。 */
data class HomeFailureBanner(
    val kind: LoginFailureKind,
    val title: String,
    val message: String,
    val hint: String,
)

/**
 * 首页今日区的判定输入。
 *
 * [syncFailure] 非空代表「最近一次同步失败了」。它必须是**独立字段**而不是从
 * [HomeState] 里猜：登录页的错误文案与首页横幅是两个消费者，猜出来的状态迟早分叉。
 */
data class HomeHonesty(
    val syncing: Boolean,
    val hasSemester: Boolean,
    val todayCourseCount: Int,
    val syncFailure: LoginFailureKind? = null,
    val syncFailureTitle: String? = null,
    val syncFailureMessage: String? = null,
    val syncFailureHint: String? = null,
) {
    /**
     * 状态优先级：同步中 > 失败 > 有课 > 真没课 > 没同步。
     *
     * 为什么失败排在「有课」之前只在**今天没课**时生效：课表是缓存，失败的是这一次
     * 刷新；只要今天还有课可上，先让用户看见课表，失败本身进右上角警告槽（见 [failureBanner]）。
     */
    val phase: HomeTodayPhase
        get() = when {
            syncing -> HomeTodayPhase.SYNCING
            syncFailure != null && (!hasSemester || todayCourseCount == 0) -> HomeTodayPhase.SYNC_FAILED
            todayCourseCount > 0 -> HomeTodayPhase.HAS_CLASS
            hasSemester -> HomeTodayPhase.NO_CLASS_TODAY
            else -> HomeTodayPhase.NOT_SYNCED
        }

    /** 同步失败事实；同步中不给出（那一轮正在跑，给出的是旧结论）。 */
    val failureBanner: HomeFailureBanner?
        get() {
            val kind = syncFailure ?: return null
            if (syncing) return null
            return HomeFailureBanner(
                kind = kind,
                title = syncFailureTitle ?: defaultFailureTitle(kind),
                message = syncFailureMessage ?: "",
                hint = syncFailureHint ?: "",
            )
        }

    /** 今日课表为空时的两行文案；有课时为 null。 */
    val todayEmpty: HomeEmptyCopy?
        get() {
            if (todayCourseCount > 0) return null
            return when (phase) {
                HomeTodayPhase.NOT_SYNCED -> HomeEmptyCopy(
                    title = "还没有你的课表",
                    detail = "登录并同步后，这里就是今天的课。",
                )
                HomeTodayPhase.SYNCING -> HomeEmptyCopy(
                    title = "正在同步课表",
                    detail = "请稍后，同步完成后这里就是今天的课。",
                )
                HomeTodayPhase.SYNC_FAILED -> HomeEmptyCopy(
                    title = "上次同步失败",
                    detail = "没有拿到今天的课表，不代表今天没课。看上面的提示处理后再同步一次。",
                )
                HomeTodayPhase.NO_CLASS_TODAY -> HomeEmptyCopy(
                    title = "今天没课",
                    detail = "好好休息，或者去看看这周的课表。",
                )
                HomeTodayPhase.HAS_CLASS -> null
            }
        }

    /** Known rows remain visible during refresh/failure, with honest cache provenance. */
    val todayCacheNotice: String?
        get() = when {
            todayCourseCount <= 0 -> null
            syncing -> "正在更新 · 暂显示已保存课表"
            syncFailure != null -> "同步失败 · 暂显示已保存课表"
            else -> null
        }

    /** hero 大数字后面的那一小段后缀；有课时返回 null（由 hero 自己按倒计时写）。 */
    val heroSuffix: String?
        get() = when (phase) {
            HomeTodayPhase.NOT_SYNCED -> "还没同步"
            HomeTodayPhase.SYNCING -> "正在同步"
            HomeTodayPhase.SYNC_FAILED -> "同步失败"
            HomeTodayPhase.NO_CLASS_TODAY -> "无课"
            HomeTodayPhase.HAS_CLASS -> null
        }

    /** 本周进度那一行的前缀提示：未同步时不要再展示「0 节」（那是假的）。 */
    val metricHint: String?
        get() = when (phase) {
            HomeTodayPhase.NOT_SYNCED -> "未同步"
            HomeTodayPhase.SYNCING -> "同步中"
            HomeTodayPhase.SYNC_FAILED -> "同步失败"
            else -> null
        }

    private fun defaultFailureTitle(kind: LoginFailureKind): String = when (kind) {
        LoginFailureKind.WRONG_CREDENTIALS -> "账号或密码错误"
        LoginFailureKind.NO_CREDENTIAL -> "没有本机凭据"
        LoginFailureKind.CREDENTIAL_CORRUPT -> "本机凭据失效"
        LoginFailureKind.COOKIE_RESIDUAL -> "旧票据未清干净"
        LoginFailureKind.AUTO_RELOGIN_OFF -> "需要重新登录"
        LoginFailureKind.TRANSIENT -> "登录暂时没成功"
        LoginFailureKind.RUSHI_BLOCKED -> "需要人机校验"
        LoginFailureKind.API_ERROR -> "教务接口异常"
        LoginFailureKind.INTERNAL_INCONSISTENT -> "同步结果异常"
    }
}
