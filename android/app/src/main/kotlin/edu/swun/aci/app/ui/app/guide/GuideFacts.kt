package edu.swun.aci.app.ui.app.guide

/**
 * 引导做判断所需的全部外部事实，收成一个值对象。
 *
 * planner 只收这一个参数（外加会话当前持有的步骤与完成集合），不自己去读登录标记、
 * 存储或 Android 服务。
 *
 * [seen] / [pending] / [completedSteps] 由 `FunctionGuideStore` 读出后装进来；
 * 它们是**存储快照**，不是会话自己的状态——会话因此可以在同一份快照上继续推进。
 */
data class GuideFacts(
    /** 已验证登录：只有它为真时引导才可能自动播放。 */
    val loggedIn: Boolean,
    /** 已经播放过一次（显示即算播放过）。 */
    val seen: Boolean,
    /** 登录提交成功时写入的待播放标记；老用户没有这个标记。 */
    val pending: Boolean,
    /** 已完成的步骤。 */
    val completedSteps: Set<GuideStep> = emptySet(),
    /**
     * 本学期教学楼还有几个未匹配地点。
     *
     * `null` = 扫描未知（课表还没同步），既不算完成也不是零；`0` = 全部匹配，才算
     * [GuideStep.LOCATION] 完成；`>0` = 还有没绑的楼。
     */
    val locationUnmatched: Int? = null,
    /**
     * 「我的 → 权限检查」三项系统授权的已允许数量（通知 / 精确闹钟 / 电池白名单），
     * `0..3`，直接来自 `AppUiState.permGranted`。
     *
     * 引导不自己判断权限，也不把「应用自启动」算进来：那一项系统不给读，只能手动
     * 放行，属于页面上的第四条引导行，不是完成条件。
     */
    val permGranted: Int = 0,
    /**
     * 自动值守总开关的真实落盘状态，直接来自 `AppUiState.home.dutyEnabled`。
     *
     * 引导只观察这个结果：用户在「我的 → 自动值守」亲手打开总开关后，事实变真、
     * 值守步自动前进；引导自己不调 `saveDutyEnabled`、不代点、不代存。
     */
    val dutyEnabled: Boolean = false,
)
