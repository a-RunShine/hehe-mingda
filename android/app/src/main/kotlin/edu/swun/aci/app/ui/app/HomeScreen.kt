package edu.swun.aci.app.ui.app

import androidx.compose.runtime.key

import edu.swun.aci.app.ui.app.motion.ReflowSlot
import edu.swun.aci.app.ui.app.motion.reflowSize
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.data.AcceptanceLog
import edu.swun.aci.app.ui.DutyStatusCardModel
import edu.swun.aci.app.ui.DutyWarningBanner
import edu.swun.aci.app.ui.clockin.lateCheckInSheetRequest
import edu.swun.aci.clockin.home.ClockInFacts
import edu.swun.aci.clockin.home.ClockInStatus
import edu.swun.aci.clockin.home.DockId
import edu.swun.aci.clockin.home.DutyHalfCard
import edu.swun.aci.clockin.home.DutyTone
import edu.swun.aci.clockin.home.HomeDockFacts
import edu.swun.aci.clockin.home.HomeDutyBoard
import edu.swun.aci.clockin.home.HomeDutyProjection
import edu.swun.aci.clockin.home.HomeQuickDock
import edu.swun.aci.app.ui.app.guide.GuideCatalog
import edu.swun.aci.app.ui.app.guide.GuideResidual
import edu.swun.aci.app.ui.app.guide.GuideStep
import edu.swun.aci.app.ui.app.hehe.CoursePeekSpec
import edu.swun.aci.app.ui.app.hehe.HeheCampusRule
import edu.swun.aci.app.ui.app.hehe.HeheCoursePeekContainer
import edu.swun.aci.app.ui.app.hehe.HeheFunCopy
import edu.swun.aci.app.ui.app.hehe.HeheGreetingBadge
import edu.swun.aci.app.ui.app.hehe.HeheSprings
import edu.swun.aci.app.ui.app.hehe.HeheMascot
import edu.swun.aci.app.ui.app.hehe.HeheMascotMapper
import edu.swun.aci.app.ui.app.hehe.HeheWordmark
import edu.swun.aci.app.ui.app.hehe.HeheWordmarkSlot
import edu.swun.aci.app.ui.app.hehe.TodayCoursePeekCandidate
import edu.swun.aci.app.ui.app.guide.guideAnchor
import edu.swun.aci.app.ui.app.popup.BottomSheetRequest
import edu.swun.aci.app.ui.app.popup.FloatingCardRequest
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.app.ui.app.popup.PopupEntry
import edu.swun.aci.app.ui.app.popup.PopupTrigger
import edu.swun.aci.app.ui.app.popup.rememberReducedMotion
import edu.swun.aci.app.ui.app.hehe.pressScale
import edu.swun.aci.signer.CourseSchedulePlanner
import edu.swun.aci.signer.InsightEngine
import edu.swun.aci.signer.SemesterSchedule
import edu.swun.aci.signer.SignFailure
import edu.swun.aci.signer.UnmatchedLocation
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import kotlin.math.absoluteValue
import kotlinx.coroutines.delay

/** 今日课表的一行（已由 AppRoot 按当前周过滤并排序）。 */
data class TodayCourse(
    val name: String,
    val room: String,
    val teacher: String,
    val startSection: Int,
    val endSection: Int,
    val startTime: String,
    val endTime: String,
)

data class HomeState(
    val greeting: String,
    val dateLine: String,
    val week: Int,
    val maxWeek: Int,
    val termName: String,
    val dutyEnabled: Boolean,
    val duty: DutyStatusCardModel?,
    val syncing: Boolean,
    val todayCourses: List<TodayCourse>,
    /** 今天真实签过的课程名（来自已签记录）；课堂半卡用它算已签进度。 */
    val signedCourseNames: Set<String> = emptySet(),
    val semester: SemesterSchedule?,
    val annualFee: Int,
    val todayIndex: Int,
    /** 教务真实学分（课名 → 学分）。空 = 还没抓到，类型卡退回按节数近似。 */
    val creditsByName: Map<String, Double> = emptyMap(),
    /** 洞察统计天数（「洞察配置 · 统计天数」，5 / 7）。 */
    val insightDays: Int = 7,
    /** 单门课的类型 / 学分 / 水课覆盖（「洞察配置 · 课程标签与学分」）。 */
    val courseOverrides: Map<String, InsightEngine.CourseLabelOverride> = emptyMap(),
    /** 晚打卡右半卡的五态事实（#355 / #356）。默认未开启，不伪造时段。 */
    val clockIn: ClockInFacts = ClockInFacts(enabled = false, status = ClockInStatus.NOT_YET),
    /** 五图标坞的两项只读事实：校车 board 与教学周。 */
    val dock: HomeDockFacts = HomeDockFacts(),
    /**
     * 上一次同步失败的**种类**（null = 没有失败 / 已恢复）。
     *
     * 为什么要进 [HomeState] 而不是只留在登录页：RUSHI_BLOCKED 与 API_ERROR 都
     * **不需要重填密码**，登录页一收层就没有地方说这句话了 —— 用户看着空首页
     * 以为自己今天没课（#126 / #120 评审 M2）。
     */
    val syncFailure: edu.swun.aci.signer.LoginFailureKind? = null,
    val syncFailureTitle: String? = null,
    val syncFailureMessage: String? = null,
    val syncFailureHint: String? = null,
    /** 学分同步是否降级（有周没拉到）：类型卡要如实说「这是近似值」。 */
    val creditSyncDegraded: Boolean = false,
    /**
     * 判定层给出的本地告警。
     *
     * 首页警告槽只从这里取通知权限、电池优化和课表过期。今天的地点告警不在这里用：
     * 未匹配地点以整学期扫描结果 [unmatchedLocations] 为准（#163）。
     */
    val dutyWarnings: List<DutyWarningBanner> = emptyList(),
    /**
     * 判定层给出的**当前窗口运行事实**（#153）。
     *
     * 只搬事实（服务是否活着、账本里这一段的课程名与最近探测），四态判断交给
     * [resolveHeroCourseDisplay]。null = 还没判定出来，hero 按正常时间线投影。
     */
    val dutyRuntime: HeroDutyRuntime? = null,
    /** 可签时段的课前 / 课后缓冲分钟（[resolveHeroCourseDisplay] 与进度条共用）。 */
    val beforeMinutes: Int = CourseSchedulePlanner.DEFAULT_BEFORE_MINUTES,
    val afterMinutes: Int = CourseSchedulePlanner.DEFAULT_AFTER_MINUTES,
    /** 预热提前量：可签时段起点再往前推的分钟数。 */
    val wakeLeadMinutes: Int = CourseSchedulePlanner.DEFAULT_WAKE_LEAD_MINUTES,
    /**
     * 已同步整学期课表里的未匹配地点（#163）。
     *
     * 由 MainActivity 用当前规则调用扫描得到。这里不再按今天、当前周或自动值守开关过滤。
     */
    val unmatchedLocations: List<UnmatchedLocation> = emptyList(),
    /**
     * 今天（含跨天仍有效）的签到失败事实（#220 / #222）。
     *
     * 只搬事实：过滤、计数、文案与按钮全部交给 [SignFailureProjector]。
     */
    val signFailures: List<SignFailure> = emptyList(),
    /** 首页「图书馆」快捷入口的已确认预约摘要（只含已订时段）。 */
    val seatSummaries: List<SeatHomeSummary> = emptyList(),
    /**
     * 失败事实是否至少成功读过一次（#224）。深链到达时用它区分「真的没有失败」和
     * 「还没读完」——否则会把一次尚未加载误报成「已补签成功」。
     */
    val signFailuresLoaded: Boolean = false,
) {
    /** 首页今日区与错误透出的判定（纯函数，见 HomeHonesty.kt）。 */
    val honesty: HomeHonesty
        get() = HomeHonesty(
            syncing = syncing,
            hasSemester = semester != null,
            todayCourseCount = todayCourses.size,
            syncFailure = syncFailure,
            syncFailureTitle = syncFailureTitle,
            syncFailureMessage = syncFailureMessage,
            syncFailureHint = syncFailureHint,
        )

    /**
     * 右上角警告槽的唯一出口。
     *
     * #356 起值守类硬故障（课堂没签上、精确闹钟、服务中断）只进对应半卡，
     * 不再从这里长出卡外通栏；这里只剩同步失败与电池 / 通知 / 课表过期这类系统提醒。
     */
    val homeWarnings: HomeWarningProjection
        get() = HomeWarningProjector.project(
            HomeWarningFacts(
                syncFailure = honesty.failureBanner,
                localSignals = dutyWarnings.map { banner ->
                    HomeLocalSignal(kind = banner.kind, message = banner.message, action = banner.action)
                },
                unmatchedLocations = unmatchedLocations,
            ),
        )
}

/** 去掉 Android 字体上下额外 padding（includeFontPadding=false），行盒不再被 CJK 回退字体度量撑开。 */
private val NoPadTextStyle = TextStyle(platformStyle = PlatformTextStyle(includeFontPadding = false))

/**
 * 首页：问候 → 今日双值守卡 → 五图标坞 → 今日课表 → 底部留白。
 *
 * #356 起九卡轮播整体退场：没有 Pager、没有页码点、没有自动翻页，也没有
 * `CARD_TITLES`。异常只进对应半卡内部，卡片外不再长出通栏。
 */
@Composable
fun HomeScreen(
    state: HomeState,
    username: String,
    onToggleDuty: (Boolean) -> Unit,
    onOpenSchedule: () -> Unit,
    /** 点今日课表一行：弹出「这一节的签到进度」抽屉。 */
    onOpenTodayCourse: (TodayCourse) -> Unit = {},
    /** 右上角警告槽和待处理清单的一条动作（#163）。 */
    onHomeWarning: (HomeWarningEntry) -> Unit = {},
    /**
     * 待处理清单的开关（#163 修补：状态由三页壳持有）。
     *
     * 清单必须画在底栏**之后**，真正的 [HomeWarningSheet] 由 [AppRoot] 在底栏之后渲染。
     */
    onWarningSheetChange: (Boolean) -> Unit = {},
    /**
     * 打开签到失败浮窗（#222 / #223）：课堂半卡「去处理」的落地动作。
     */
    onOpenSignFailures: (PopupTrigger) -> Unit = {},
    /** 晚打卡半卡总开关（#355）：只切换晚打卡，不碰课堂值守。 */
    onToggleClockIn: (Boolean) -> Unit = {},
    /** 晚打卡详情弹层关闭后重读首页右半卡：弹层里切值守 / 换点 / 手动打卡都可能改了状态。 */
    onRefreshClockInHome: () -> Unit = {},
    /** 晚打卡半卡「去验证」：走一次人工登录。 */
    onOpenClockInVerify: () -> Unit = {},
    /** 首页快捷入口：打开图书馆座位页（返回首页）。 */
    onOpenSeat: () -> Unit = {},
    /** 六图标坞入口：进入对应二级页。 */
    onOpenBus: () -> Unit = {},
    onOpenEmptyRooms: () -> Unit = {},
    onOpenScores: () -> Unit = {},
    onOpenCalendar: () -> Unit = {},
    onOpenEcard: () -> Unit = {},
    onOpenExams: () -> Unit = {},
    /** 兼容保留：未启用入口占位回调。 */
    onDockCardStub: () -> Unit = {},
    /** 功能引导没收完的步骤；在双栏卡下方留一行小字，不新增清单卡。 */
    guideResidual: GuideResidual = GuideResidual.None,
    /** 点那行小字：从第一个未完成步骤续上，不从头播。 */
    onResumeGuide: () -> Unit = {},
) {
    val warnings = state.homeWarnings
    val displayName = username.takeIf { it.isNotBlank() && it.any { c -> !c.isDigit() } }
    val popups = LocalPopupController.current
    // 失败卡片的过滤只看当前时刻：投影器每秒重算一次，过期记录自己消失。
    val signFailureNow by rememberSignFailureClock()
    val signFailure = remember(state.signFailures, signFailureNow, state.duty?.blocked) {
        SignFailureProjector.project(
            SignFailureFacts(
                failures = state.signFailures,
                nowEpochMillis = signFailureNow,
                dutyBlocked = state.duty?.blocked == true,
                isForeground = true,
            ),
        )
    }
    // #264：红卡真的出现在首页时记一条验收事件，脚本据此断言，不用靠截图识别。
    LaunchedEffect(signFailure.home.visible) {
        if (signFailure.home.visible) {
            AcceptanceLog.event("card_visible", "count=" + signFailure.home.count)
        }
    }
    // 提醒卡缩回后如果触发控件已经不在了（提醒被处理掉），焦点退到问候语这一行。
    val greetingFocus = remember { FocusRequester() }
    LaunchedEffect(warnings.display.mode) {
        if (warnings.display.mode != HomeWarningSlotMode.MULTIPLE) onWarningSheetChange(false)
    }

    Box(Modifier.fillMaxSize().background(AppColors.Page)) {
    // 顶部暖红氛围淡晕：给浅色白底与深色暗底铺一层柔和的「民大,Hehe」纸感，不抢文字对比度。
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(220.dp)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        // 主色纯色派生约 10% 淡晕：浅色约等于 PrimarySoft 的暖白，深色保持克制不糊红条。
                        AppColors.Primary.copy(alpha = 0.10f),
                        Color.Transparent,
                    ),
                ),
            ),
    )
    Column(
        modifier = Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .verticalScroll(rememberScrollState()),
    ) {
        Column(Modifier.fillMaxWidth().reflowSize().padding(start = 22.dp, end = 22.dp, top = 20.dp)) {
            HomeGreetingRow(
                state = state,
                username = username,
                displayName = displayName,
                warnings = warnings,
                greetingFocus = greetingFocus,
                onOpenSheet = { onWarningSheetChange(true) },
                onHomeWarning = onHomeWarning,
                // 单条提醒：卡片从右上角提醒卡的位置长出来（#235 神奇动画的真实入口）。
                // 多条时的待处理清单仍由 #163 的 HomeWarningSheet 负责，本票不接管。
                onOpenWarningCard = { entry, trigger ->
                    popups.show(
                        FloatingCardRequest(
                            objectId = "home.warning:" + entry.id,
                            kicker = "待处理提醒",
                            title = entry.title,
                            subtitle = entry.detail.takeIf { it.isNotBlank() },
                            confirmLabel = "去处理",
                            dismissLabel = "知道了",
                            entry = PopupEntry.VISIBLE_TRIGGER,
                            trigger = trigger,
                            onConfirm = { onHomeWarning(entry) },
                        ),
                    )
                },
            )
        }
        Spacer(Modifier.height(12.dp))

        val dutyFacts = HomeDutyFactsAdapter.of(state, signFailure.home)
        val dutyBoard = HomeDutyBoard.project(dutyFacts)
        DualDutyBoard(
            projection = dutyBoard,
            onToggleClassroom = onToggleDuty,
            onToggleClockIn = onToggleClockIn,
            onOpenDetail = { card ->
                // 晚打卡半卡：五种状态都落到同一张详情弹层（#356），
                // 那里才有时段、立即打卡、地图换点与官方入口说明。
                if (card.id == "clockIn") {
                    popups.show(
                        lateCheckInSheetRequest(
                            onVerify = onOpenClockInVerify,
                            onDismiss = onRefreshClockInHome,
                        ),
                    )
                } else {
                // 课堂半卡：打开对应详情弹层；异常时这里带可执行动作。
                val objectId = "home.duty." + card.id
                popups.show(
                    BottomSheetRequest(
                        objectId = objectId,
                        title = card.title,
                        subtitle = card.statusLabel,
                        content = {
                            val actionInteraction = remember { MutableInteractionSource() }
                            Text(
                                card.bottomLine,
                                color = AppColors.Ink3,
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                            )
                            if (card.actionId != null) {
                                Spacer(Modifier.height(16.dp))
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(44.dp)
                                        .pressScale(actionInteraction, pressedScale = 0.96f)
                                        .clip(RoundedCornerShape(12.dp))
                                        .background(AppColors.Primary)
                                        .clickable(
                                            interactionSource = actionInteraction,
                                            indication = ripple(color = AppColors.PressRipple),
                                        ) {
                                            popups.dismiss(objectId)
                                            when (card.actionId) {
                                                HomeDutyBoard.ACTION_CLASSROOM_FIX ->
                                                    onOpenSignFailures(PopupTrigger())
                                                HomeDutyBoard.ACTION_CLOCK_IN_VERIFY ->
                                                    onOpenClockInVerify()
                                                else -> Unit
                                            }
                                        },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        if (card.actionId == HomeDutyBoard.ACTION_CLOCK_IN_VERIFY) "去验证" else "去处理",
                                        color = AppColors.OnPrimary,
                                        fontSize = 14.sp,
                                        fontWeight = FontWeight.SemiBold,
                                    )
                                }
                            }
                        },
                    ),
                )
                }
            },
        )

        Spacer(Modifier.height(14.dp))
        HomeSeatEntry(
            summaries = state.seatSummaries,
            onOpen = onOpenSeat,
        )
        Spacer(Modifier.height(10.dp))
        CampusDock(
            items = HomeQuickDock.project(state.dock),
            onOpenBus = onOpenBus,
            onOpenEmptyRooms = onOpenEmptyRooms,
            onOpenScores = onOpenScores,
            onOpenCalendar = onOpenCalendar,
            onOpenEcard = onOpenEcard,
            onOpenExams = onOpenExams,
            onDockCardStub = onDockCardStub,
        )
        ReflowSlot {
            Column {
                GuideCatalog.residualText(guideResidual)?.let { residualText ->
                    Spacer(Modifier.height(8.dp))
                    Text(
                        residualText,
                        color = AppColors.PrimaryInk,
                        fontSize = 11.5.sp,
                        lineHeight = 16.6.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        style = NoPadTextStyle,
                        modifier = Modifier
                            .padding(horizontal = 22.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .androidClickable(onResumeGuide)
                            .padding(vertical = 2.dp),
                    )
                }
            }
        }

        Spacer(Modifier.height(14.dp))
        ReflowSlot {
            Column { TodaySection(state, onOpenSchedule, onOpenTodayCourse) }
        }
        // 底部留白小印章：克制收住首页底部。
        HeheWordmark(slot = HeheWordmarkSlot.HOME_STAMP)
        // 底部：共享的安全内边距，避让悬浮胶囊与系统导航条（Spec #41）。
        BottomBarSafeSpacer()
    }
    }
}

/** 当天已过秒数。给 produceState 当初始值，避免首帧倒计时从 0 闪一下。 */
internal fun secondsOfDay(time: LocalTime = LocalTime.now()): Int =
    time.hour * 3600 + time.minute * 60 + time.second

/**
 * 每秒跳一次的「今天第几秒」：倒计时与分段状态都吃它。
 *
 * 首页切走后仍保持组合（见 TopTabHost），但 ticker 暂停，不在后台每秒重组。
 */
@Composable
private fun rememberSecondsOfDay() = produceState(initialValue = secondsOfDay()) {
    while (true) {
        if (TabVisibility.isVisible(MainTab.HOME)) {
            value = secondsOfDay()
            delay(1_000)
        } else {
            delay(150)
        }
    }
}

/** 失败卡片每秒重算一次「现在」，过期记录自己从卡片与计数里消失；隐藏时暂停。 */
@Composable
private fun rememberSignFailureClock() = produceState(initialValue = System.currentTimeMillis()) {
    while (true) {
        if (TabVisibility.isVisible(MainTab.HOME)) {
            value = System.currentTimeMillis()
            delay(1_000)
        } else {
            delay(150)
        }
    }
}

/**
 * 今日双值守卡：左右对半，课堂签到 / 晚打卡各有独立开关、状态与一行底文案。
 *
 * 异常只改对应半卡的底色与文案（浅沉红 / 浅琥珀），卡片外不再长出通栏。
 * 高度只由 [HomeDutyProjection.layout] 决定，正常 / 异常 / 空态切换时页面不跳。
 */
@Composable
private fun DualDutyBoard(
    projection: HomeDutyProjection,
    onToggleClassroom: (Boolean) -> Unit,
    onToggleClockIn: (Boolean) -> Unit,
    onOpenDetail: (DutyHalfCard) -> Unit,
) {
    val layout = projection.layout
    val shape = RoundedCornerShape(22.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .reflowSize()
            .height(layout.halfCardHeightDp.dp)
            // 功能引导第 1 步的目标控件：只挂锚点，遮罩与焦点归弹窗宿主。
            .guideAnchor(GuideStep.INTRO.id)
            .cardShadowLayered(22.dp)
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape),
    ) {
        DutyHalf(
            card = projection.classroom,
            bottomLineHeightDp = layout.bottomLineHeightDp,
            modifier = Modifier.weight(1f),
            onToggle = onToggleClassroom,
            onClick = { onOpenDetail(projection.classroom) },
        )
        Box(Modifier.width(1.dp).fillMaxHeight().padding(vertical = 14.dp).background(AppColors.Line))
        DutyHalf(
            card = projection.clockIn,
            bottomLineHeightDp = layout.bottomLineHeightDp,
            modifier = Modifier.weight(1f),
            onToggle = onToggleClockIn,
            onClick = { onOpenDetail(projection.clockIn) },
        )
    }
}

@Composable
private fun DutyHalf(
    card: DutyHalfCard,
    bottomLineHeightDp: Int,
    modifier: Modifier,
    onToggle: (Boolean) -> Unit,
    onClick: () -> Unit,
) {
    // 底色只表达「这一半出了事」：失败浅沉红、需验证浅琥珀，恢复时平滑回落。
    val background by animateColorAsState(
        targetValue = when (card.tone) {
            DutyTone.BAD -> AppColors.BadBg
            DutyTone.WARN -> AppColors.WarnBg
            else -> Color.Transparent
        },
        animationSpec = tween(durationMillis = if (rememberReducedMotion()) 0 else 260),
        label = "duty-half-bg",
    )
    val interaction = remember { MutableInteractionSource() }
    val statusInk = when (card.tone) {
        DutyTone.BAD -> AppColors.BadInk
        DutyTone.WARN -> AppColors.WarnInk
        DutyTone.IDLE -> AppColors.Ink3
        DutyTone.NORMAL -> AppColors.Ink
    }
    val bottomInk = when (card.tone) {
        DutyTone.BAD -> AppColors.BadInk
        DutyTone.WARN -> AppColors.WarnInk
        else -> AppColors.Ink4
    }
    Column(
        modifier = modifier
            .fillMaxHeight()
            .pressScale(interaction, pressedScale = 0.985f)
            .background(background)
            .clickable(
                interactionSource = interaction,
                indication = ripple(color = AppColors.PressRipple),
                onClick = onClick,
            )
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                card.title,
                color = AppColors.Ink4,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = NoPadTextStyle,
                modifier = Modifier.weight(1f),
            )
            DutySwitch(checked = card.enabled, onCheckedChange = onToggle)
        }
        Spacer(Modifier.height(6.dp))
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val statusStyle = TextStyle(fontSize = 20.sp, fontWeight = FontWeight.Bold).merge(NoPadTextStyle)
            val measurer = rememberTextMeasurer()
            val fullWidth = with(LocalDensity.current) {
                measurer.measure(card.statusLabel, style = statusStyle, maxLines = 1, softWrap = false)
                    .size.width.toDp()
            }
            val shownStatus = if (card.actionId == HomeDutyBoard.ACTION_CLASSROOM_TOGGLE && fullWidth + 4.dp > maxWidth) {
                "已关闭"
            } else card.statusLabel
            Text(
                shownStatus,
                color = statusInk,
                style = statusStyle,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.semantics { contentDescription = card.statusLabel },
            )
        }
        // 把剩余空间让给中间，底行因此始终贴在同一个位置。
        Spacer(Modifier.weight(1f))
        Text(
            card.bottomLine,
            color = bottomInk,
            fontSize = 11.5.sp,
            lineHeight = bottomLineHeightDp.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = NoPadTextStyle,
            modifier = Modifier.height(bottomLineHeightDp.dp),
        )
    }
}

/** Empty entry opens the map; an existing result opens the same receipt shown after booking. */
@Composable
internal fun HomeSeatEntry(
    summaries: List<SeatHomeSummary>,
    onOpen: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    val hasResults = summaries.isNotEmpty()
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .reflowSize()
            .cardShadowLayered(10.dp)
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .clickable(onClickLabel = if (hasResults) "查看我的预约" else "去图书馆找座", onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(AppColors.PrimarySoft),
                contentAlignment = Alignment.Center,
            ) {
                LineSvgIcon(LineIcons.DOOR, AppColors.PrimaryInk, size = 17.dp, strokeWidth = 1.6.dp)
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    if (hasResults) "我的图书馆预约" else "图书馆 · 五区选座",
                    color = AppColors.Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold,
                )
                if (!hasResults) Text("今天找座 / 明天预约", color = AppColors.Ink3, fontSize = 12.sp)
            }
            Text(if (hasResults) "看记录" else "找座", color = AppColors.PrimaryInk, fontSize = 12.sp)
            LineSvgIcon(LineIcons.CHEVRON_RIGHT, AppColors.PrimaryInk, size = 15.dp)
        }
        summaries.forEach { summary ->
            Column(
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp))
                    .background(AppColors.Page).padding(horizontal = 12.dp, vertical = 9.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text("${summary.dateText} · 本机回执", color = AppColors.Ink3, fontSize = 12.sp)
                val item = summary.items.minByOrNull { when (it.tone) {
                    SeatHomeTone.LIVE -> 0
                    SeatHomeTone.ATTENTION -> 1
                    SeatHomeTone.NEUTRAL -> 2
                    SeatHomeTone.DONE -> 3
                } }
                if (item != null) {
                    Text("${item.areaName} · ${item.seat} 号", color = AppColors.Ink,
                        fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    val statusInk = when (item.tone) {
                        SeatHomeTone.ATTENTION -> AppColors.WarnInk
                        SeatHomeTone.LIVE -> AppColors.LiveInk
                        SeatHomeTone.DONE -> AppColors.OkInk
                        SeatHomeTone.NEUTRAL -> AppColors.Ink2
                    }
                    Text("${item.timeRange}  ·  ${item.attendance}", color = statusInk,
                        fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    if (item.instruction.isNotBlank()) Text(item.instruction,
                        color = AppColors.Ink2, fontSize = 12.sp, lineHeight = 17.sp)
                    if (summary.items.size > 1) Text("另有 ${summary.items.size - 1} 个本机时段，点此核对",
                        color = AppColors.PrimaryInk, fontSize = 12.sp)
                }
                if (summary.issue != null) Row(verticalAlignment = Alignment.Top) {
                    LineSvgIcon("M12 3 2.5 20h19ZM12 8.5v5.1M12 16.6v.2",
                        AppColors.WarnInk, size = 15.dp, modifier = Modifier.padding(top = 2.dp))
                    Spacer(Modifier.width(5.dp))
                    Text(summary.issue, color = AppColors.WarnInk, fontSize = 12.sp, lineHeight = 17.sp)
                }
            }
        }
    }
}

/**
 * 对称 2×3 校园图标坞：两排三列、不横向滚动，只保留入口名。
 *
 * 全部入口只负责进二级页，首页不发请求。
 */
@Composable
private fun CampusDock(
    items: List<edu.swun.aci.clockin.home.HomeDockItem>,
    onOpenBus: () -> Unit,
    onOpenEmptyRooms: () -> Unit,
    onOpenScores: () -> Unit,
    onOpenCalendar: () -> Unit,
    onOpenEcard: () -> Unit,
    onOpenExams: () -> Unit,
    onDockCardStub: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    val reducedMotion = rememberReducedMotion()
    val haptics = LocalHapticFeedback.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .cardShadowLayered(14.dp)
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .padding(vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        items.chunked(3).forEach { rowItems ->
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(72.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                rowItems.forEach { item ->
                    val interaction = remember(item.id) { MutableInteractionSource() }
                    val isPressed by interaction.collectIsPressedAsState()
                    val dockScale by animateFloatAsState(
                        targetValue = if (isPressed && item.enabled) 0.94f else 1f,
                        animationSpec = spring(
                            dampingRatio = Spring.DampingRatioMediumBouncy,
                            stiffness = Spring.StiffnessMedium,
                        ),
                        label = "dock-item-scale",
                    )
                    val dockBg by animateColorAsState(
                        targetValue = if (isPressed && item.enabled) {
                            AppColors.Primary.copy(alpha = 0.08f)
                        } else {
                            Color.Transparent
                        },
                        animationSpec = tween(durationMillis = 120),
                        label = "dock-item-bg",
                    )
                    val iconPath = when (item.id) {
                        DockId.BUS -> LineIcons.BUS
                        DockId.ROOMS -> LineIcons.DOOR
                        DockId.SCORES -> LineIcons.CHART
                        DockId.CALENDAR -> LineIcons.CAL
                        DockId.CARD -> LineIcons.CARD
                        DockId.EXAMS -> LineIcons.CLOCK
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .graphicsLayer {
                                scaleX = dockScale
                                scaleY = dockScale
                            }
                            .clip(RoundedCornerShape(14.dp))
                            .background(dockBg)
                            .clickable(
                                interactionSource = interaction,
                                indication = null,
                                onClick = {
                                    if (!item.enabled) {
                                        onDockCardStub()
                                    } else {
                                        if (!reducedMotion) {
                                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                        }
                                        when (item.id) {
                                            DockId.BUS -> onOpenBus()
                                            DockId.ROOMS -> onOpenEmptyRooms()
                                            DockId.SCORES -> onOpenScores()
                                            DockId.CALENDAR -> onOpenCalendar()
                                            DockId.CARD -> onOpenEcard()
                                            DockId.EXAMS -> onOpenExams()
                                        }
                                    }
                                },
                            )
                            .padding(vertical = 8.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(if (item.enabled) 34.dp else 26.dp)
                                .clip(RoundedCornerShape(if (item.enabled) 11.dp else 8.dp))
                                .background(if (item.enabled) AppColors.PrimarySoft else AppColors.Page),
                            contentAlignment = Alignment.Center,
                        ) {
                            LineSvgIcon(
                                pathData = iconPath,
                                color = if (item.enabled) AppColors.PrimaryInk else AppColors.Ink5,
                                size = if (item.enabled) 18.dp else 16.dp,
                                strokeWidth = 1.6.dp,
                            )
                        }
                        Spacer(Modifier.height(4.dp))
                        Text(
                            item.label,
                            color = if (item.enabled) AppColors.Ink else AppColors.Ink4,
                            fontSize = 11.5.sp,
                            lineHeight = 14.sp,
                            fontWeight = if (item.enabled) FontWeight.Medium else FontWeight.Normal,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            style = NoPadTextStyle,
                        )
                        if (!item.enabled) {
                            Text(
                                item.subtitle,
                                color = AppColors.Ink5,
                                fontSize = 10.sp,
                                lineHeight = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = NoPadTextStyle,
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 值守开关：34×20 轨道 + 15 圆点，与原型的 .hsw 同尺寸（不是 Material Switch）。 */
@Composable
private fun DutySwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    showLabel: Boolean = false,
) {
    val reducedMotion = rememberReducedMotion()
    val haptics = LocalHapticFeedback.current
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) 16.5.dp else 2.5.dp,
        animationSpec = if (reducedMotion) tween(durationMillis = 0) else HeheSprings.snap(),
        label = "dutySwitchThumb",
    )
    val trackColor by animateColorAsState(
        targetValue = if (checked) AppColors.SwitchOn else AppColors.SwitchTrackOff,
        animationSpec = if (reducedMotion) tween(durationMillis = 0) else tween(durationMillis = 180),
        label = "dutySwitchTrack",
    )
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(vertical = 3.dp),
    ) {
        if (showLabel) {
            Text(if (checked) "开" else "关", color = AppColors.Ink3, fontSize = 11.sp)
            Spacer(Modifier.width(6.dp))
        }
        Box(
            modifier = Modifier
                .width(34.dp)
                .height(20.dp)
                .clip(CircleShape)
                .background(trackColor)
                .androidClickable {
                    if (!reducedMotion) {
                        haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    }
                    onCheckedChange(!checked)
                },
        ) {
            Box(
                Modifier
                    .offset(x = thumbOffset, y = 2.5.dp)
                    .size(15.dp)
                    .clip(CircleShape)
                    .background(AppColors.SwitchThumb),
            )
        }
    }
}

@Composable
private fun HomeGreetingRow(
    state: HomeState,
    username: String,
    displayName: String?,
    warnings: HomeWarningProjection,
    greetingFocus: FocusRequester,
    onOpenSheet: () -> Unit,
    onHomeWarning: (HomeWarningEntry) -> Unit,
    onOpenWarningCard: (HomeWarningEntry, PopupTrigger) -> Unit,
) {
    val headline = warnings.entries.firstOrNull()
    val reducedMotion = rememberReducedMotion()
    var dateQuote by remember { mutableStateOf<String?>(null) }
    val now = LocalDateTime.now()
    val nowHm = now.toLocalTime().format(DateTimeFormatter.ofPattern("HH:mm"))
    val allDone = state.todayCourses.isNotEmpty() && state.todayCourses.all { course ->
        course.name in state.signedCourseNames || course.endTime <= nowHm
    }
    val hasEarlyClassToday = remember(state.todayCourses) {
        HeheCampusRule.hasMorningEightThirty(
            state.todayCourses.map { it.startSection to it.startTime },
        )
    }
    val isFreshman = remember(username, state.termName) {
        HeheCampusRule.isLikelyFreshman(username, state.termName)
    }
    val hasEarlyClassTomorrow = remember(state.semester, state.week, now.toLocalDate()) {
        val semester = state.semester ?: return@remember false
        val tomorrowDow = now.dayOfWeek.plus(1).value
        val tomorrowWeek = if (now.dayOfWeek == java.time.DayOfWeek.SUNDAY) state.week + 1 else state.week
        HeheCampusRule.hasMorningEightThirty(
            semester.items()
                .filter { item ->
                    val weekMask = item.skzc
                    item.skxq == tomorrowDow &&
                        (weekMask.isNullOrBlank() || weekMask.getOrNull(tomorrowWeek - 1) == '1')
                }
                .map { (it.ksjc.toIntOrNull() ?: 0) to it.kssj },
        )
    }
    val morningQuip = remember(now.toLocalDate(), now.hour, hasEarlyClassToday, hasEarlyClassTomorrow, isFreshman) {
        HeheFunCopy.homeMorningQuip(
            now = now,
            hasEarlyClassToday = hasEarlyClassToday,
            hasEarlyClassTomorrow = hasEarlyClassTomorrow,
            isFreshman = isFreshman,
        )
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val hasWarning = headline != null && warnings.display.mode != HomeWarningSlotMode.HIDDEN
        val measurer = rememberTextMeasurer()
        val measuredGreeting = with(LocalDensity.current) {
            measurer.measure(
                state.greeting, style = HomeGreetingTitleStyle, maxLines = 1, softWrap = false,
            ).size.width.toDp()
        }
        val compactLargeText = displayName != null && LocalDensity.current.fontScale >= 1.15f && maxWidth < 320.dp
        val stackWarning = hasWarning && (compactLargeText || measuredGreeting + 168.dp > maxWidth)
        val warningSlot: @Composable () -> Unit = {
            if (headline != null && warnings.display.mode != HomeWarningSlotMode.HIDDEN) {
                HomeWarningSlot(
                    display = warnings.display,
                    fallbackFocus = greetingFocus,
                    onClickWithTrigger = { trigger ->
                        if (warnings.display.mode == HomeWarningSlotMode.SINGLE) {
                            onOpenWarningCard(headline, trigger)
                        } else {
                            onOpenSheet()
                        }
                    },
                )
            }
        }
        if (stackWarning) {
            // Large system text on a compact display keeps the complete greeting.
            Column {
                HomeGreetingTitle(state.greeting, displayName, greetingFocus, Modifier.fillMaxWidth())
                Spacer(Modifier.height(8.dp))
                Row(Modifier.fillMaxWidth()) {
                    Spacer(Modifier.weight(1f))
                    warningSlot()
                }
            }
        } else {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                HomeGreetingTitle(state.greeting, displayName, greetingFocus, Modifier.weight(1f))
                if (hasWarning) {
                    Spacer(Modifier.width(10.dp))
                    warningSlot()
                }
            }
        }
    }
    Spacer(Modifier.height(8.dp))
    Row(verticalAlignment = Alignment.CenterVertically) {
        HeheGreetingBadge(
            phase = state.honesty.phase,
            allDone = allDone,
            onQuoteChange = { dateQuote = it },
        )
        Spacer(Modifier.width(7.dp))
        Crossfade(
            targetState = dateQuote ?: state.dateLine,
            animationSpec = tween(durationMillis = if (reducedMotion) 0 else 220),
            label = "home-date-line",
        ) { line ->
            Text(line, color = AppColors.Ink4, fontSize = 12.5.sp)
        }
    }
    if (morningQuip != null && dateQuote == null) {
        Spacer(Modifier.height(4.dp))
        Text(
            morningQuip,
            color = AppColors.PrimaryInk,
            fontSize = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

private val HomeGreetingTitleStyle = TextStyle(
    fontSize = 34.sp,
    fontWeight = FontWeight.ExtraBold,
    letterSpacing = (-0.7).sp,
    platformStyle = PlatformTextStyle(includeFontPadding = false),
)

@Composable
private fun HomeGreetingTitle(
    greeting: String,
    displayName: String?,
    focus: FocusRequester,
    modifier: Modifier,
) {
    BoxWithConstraints(modifier.focusRequester(focus).focusable()) {
        val fullGreeting = displayName?.let { "$greeting，$it" } ?: greeting
        val measurer = rememberTextMeasurer()
        val fits = with(LocalDensity.current) {
            measurer.measure(fullGreeting, style = HomeGreetingTitleStyle, maxLines = 1, softWrap = false)
                .size.width.toDp() + 1.dp <= maxWidth
        }
        Column {
            Text(
                if (fits) fullGreeting else greeting,
                color = AppColors.Ink,
                style = HomeGreetingTitleStyle,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
            )
            if (!fits && displayName != null) {
                Text(
                    displayName,
                    color = AppColors.Ink3,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

/**
 * 问候语右侧的固定警告槽。0 条不画；文案和颜色都用投影结果，不再另写一套。
 *
 * 单条提醒时，点它打开一张从本槽矩形长出来的浮动卡片（#235）；多条时保持 #163
 * 的待处理清单。神奇动画期间只把本槽画成透明并保留 150×52 的占位，所以下面的
 * 问候语和今日课表不会因为卡片打开而跳动。
 */
@Composable
private fun HomeWarningSlot(
    display: HomeWarningDisplay,
    fallbackFocus: FocusRequester,
    onClickWithTrigger: (PopupTrigger) -> Unit,
) {
    val hard = display.severity == HomeWarningSeverity.HARD
    val bg = if (hard) AppColors.BadBg else AppColors.WarnBg
    val ink = if (hard) AppColors.BadInk else AppColors.WarnInk
    val shape = RoundedCornerShape(16.dp)
    val triggerFocus = remember { FocusRequester() }
    val interaction = remember { MutableInteractionSource() }
    var windowBounds by remember { mutableStateOf<Rect?>(null) }
    var morphHidden by remember { mutableStateOf(false) }

    fun trigger(): PopupTrigger = PopupTrigger(
        returnFocus = triggerFocus,
        fallback = fallbackFocus,
        // 还没完成第一次布局时没有可用起点，宿主会按淡入处理。
        visible = windowBounds != null,
        bounds = { windowBounds },
        onMorphVisibility = { morphHidden = it },
    )

    Column(
        modifier = Modifier
            .width(150.dp)
            .height(52.dp)
            // 只改绘制透明度，不摘掉节点，占位与点击区域都还在。
            .alpha(if (morphHidden) 0f else 1f)
            .pressScale(interaction, pressedScale = 0.96f)
            .clip(shape)
            .border(1.dp, ink.copy(alpha = 0.16f), shape)
            .background(bg)
            .focusRequester(triggerFocus)
            .clickable(
                interactionSource = interaction,
                indication = ripple(color = AppColors.PressRipple),
                onClick = { onClickWithTrigger(trigger()) },
            )
            .onGloballyPositioned { coordinates ->
                windowBounds = coordinates.boundsInWindow()
            }
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(
            display.title.orEmpty(),
            color = ink,
            fontSize = 12.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = NoPadTextStyle,
        )
        Text(
            display.actionLine.orEmpty(),
            color = ink.copy(alpha = 0.86f),
            fontSize = 10.sp,
            lineHeight = 12.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = NoPadTextStyle,
        )
    }
}

/**
 * 两条及以上时的待处理清单（#163）。
 *
 * 只描述「弹什么」：清单走统一弹窗系统的底部弹层变体，遮罩、滑入滑出、返回键、
 * ×、下拉关闭与焦点全部由 [PopupHost] 负责；这里不再自带遮罩与 `BackHandler`（#241）。
 * 顺序就是投影给出的顺序。
 */
@Composable
internal fun HomeWarningSheet(
    projection: HomeWarningProjection,
    onDismiss: () -> Unit,
    onEntry: (HomeWarningEntry) -> Unit,
) {
    val popups = LocalPopupController.current
    val request = BottomSheetRequest(
        objectId = HOME_WARNING_SHEET_ID,
        title = projection.display.sheetTitle.orEmpty(),
        onDismiss = onDismiss,
        content = {
            projection.entries.forEach { entry ->
                HomeWarningRow(
                    entry = entry,
                    onClick = {
                        // 先关清单再分发（与「今日进度 → 去选点」同一顺序）：否则
                        // 登录页这类新弹窗会排在清单后面，界面看起来点了没反应。
                        onDismiss()
                        onEntry(entry)
                    },
                )
                Spacer(Modifier.height(8.dp))
            }
        },
    )
    SideEffect { popups.show(request) }
    DisposableEffect(request.objectId) {
        onDispose { popups.dismiss(request.objectId) }
    }
}

/** 待处理清单在控制器里的对象标识：同一时间只允许一张。 */
private const val HOME_WARNING_SHEET_ID = "home.warning-sheet"

@Composable
private fun HomeWarningRow(entry: HomeWarningEntry, onClick: () -> Unit) {
    val hard = entry.severity == HomeWarningSeverity.HARD
    val bg = if (hard) AppColors.BadBg else AppColors.WarnBg
    val ink = if (hard) AppColors.BadInk else AppColors.WarnInk
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(bg)
            .androidClickable(onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                entry.title,
                color = ink,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (entry.detail.isNotBlank()) {
                Spacer(Modifier.height(3.dp))
                Text(
                    entry.detail,
                    color = ink.copy(alpha = 0.8f),
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(Modifier.width(8.dp))
        Text("去处理 ›", color = ink, fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
    }
}


// 今日课表

private val TodayTimelineInset = 16.dp
private val TodayNodeWidth = 26.dp
private val TodayLabelGutter = 2.dp
private val TodaySectionStyle = TextStyle(
    fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold, fontFamily = MonoFont,
    lineHeight = 21.sp, letterSpacing = (-0.01).em,
)
private val TodayClockStyle = TextStyle(
    fontSize = 11.sp, fontFamily = MonoFont, lineHeight = 19.sp, letterSpacing = (-0.04).em,
)

@Composable
private fun todayLabelWidth(courses: List<TodayCourse>): Dp {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val base = LocalTextStyle.current
    return remember(courses, measurer, density, base) {
        val sectionStyle = base.merge(TodaySectionStyle)
        val clockStyle = base.merge(TodayClockStyle)
        fun pixels(text: String, style: TextStyle) =
            measurer.measure(text, style = style, softWrap = false, maxLines = 1).size.width
        val widest = courses.maxOfOrNull {
            maxOf(pixels("${it.startSection}-${it.endSection}", sectionStyle), pixels(it.startTime, clockStyle))
        } ?: 0
        maxOf(44.dp, with(density) { widest.toDp() } + TodayLabelGutter)
    }
}

@Composable
private fun TodaySection(
    state: HomeState,
    onOpenSchedule: () -> Unit,
    onOpenTodayCourse: (TodayCourse) -> Unit,
) {
    val allInteraction = remember { MutableInteractionSource() }
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 18.dp, end = 18.dp, top = 16.dp, bottom = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("今日课表", color = AppColors.Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
        if (state.todayCourses.isNotEmpty()) {
            Spacer(Modifier.width(8.dp))
            Text(
                "共 ${state.todayCourses.size} 节",
                color = AppColors.Ink4,
                fontSize = 12.sp,
            )
        }
        Spacer(Modifier.weight(1f))
        Text(
            "全部",
            color = AppColors.PrimaryInk,
            fontSize = 12.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier
                .pressScale(allInteraction, pressedScale = 0.94f)
                .clip(RoundedCornerShape(999.dp))
                .background(AppColors.PrimarySoft)
                .clickable(
                    interactionSource = allInteraction,
                    indication = ripple(color = AppColors.PressRipple),
                    onClick = onOpenSchedule,
                )
                .padding(horizontal = 11.dp, vertical = 5.dp),
        )
    }

    val cachedNotice = state.honesty.todayCacheNotice
    ReflowSlot(visible = cachedNotice != null, modifier = Modifier.fillMaxWidth()) {
        Text(
            cachedNotice.orEmpty(),
            color = AppColors.Ink3,
            fontSize = 12.sp,
            modifier = Modifier.padding(start = 18.dp, end = 18.dp, bottom = 10.dp),
        )
    }

    val emptyCopy = state.honesty.todayEmpty
    if (emptyCopy != null) {
        Column(
            modifier = Modifier
                .padding(horizontal = 16.dp)
                .fillMaxWidth()
                .cardShadowLayered(18.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(AppColors.Card)
                .border(1.dp, AppColors.CardLine, RoundedCornerShape(18.dp))
                .padding(horizontal = 18.dp, vertical = 22.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            HeheMascotMapper.forHomeEmpty(state.honesty.phase)?.let { expression ->
                HeheMascot(
                    expression = expression,
                    modifier = Modifier.size(36.dp),
                )
                Spacer(Modifier.height(10.dp))
            }
            // 标题与说明由 HomeHonesty 决定：只有「课表在、今天 0 节」才是「今天没课」。
            Text(emptyCopy.title, color = AppColors.Ink2, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(5.dp))
            Text(emptyCopy.detail, color = AppColors.Ink4, fontSize = 12.5.sp, lineHeight = 19.sp)
        }
        return
    }

    val nowSec by rememberSecondsOfDay()
    val labelWidth = todayLabelWidth(state.todayCourses)
    var railTop by remember { mutableFloatStateOf(0f) }
    val dotCenterY = remember(state.todayCourses) { mutableStateMapOf<Int, Float>() }
    Box(
        Modifier
            .fillMaxWidth()
            .onGloballyPositioned { coords ->
                val top = coords.positionInRoot().y
                if (railTop != top) railTop = top
            }
            .drawBehind {
                val ys = dotCenterY.entries.sortedBy { it.key }.map { it.value }
                if (ys.size > 1) {
                    val start = (TodayTimelineInset + labelWidth + TodayNodeWidth / 2).toPx()
                    val x = if (layoutDirection == LayoutDirection.Ltr) start else size.width - start
                    drawLine(
                        color = AppColors.TodayRail,
                        start = Offset(x, ys.first()),
                        end = Offset(x, ys.last()),
                        strokeWidth = 2.dp.toPx(),
                    )
                }
            },
    ) {
        val today = LocalDate.now()
        val nowHm = LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
        val peekSpec = remember(state.todayCourses, nowHm, state.signedCourseNames, today) {
            HeheFunCopy.pickTodayCoursePeek(
                courses = state.todayCourses.map { course ->
                    val finished = course.name in state.signedCourseNames || course.endTime <= nowHm
                    TodayCoursePeekCandidate(
                        startSection = course.startSection,
                        startTime = course.startTime,
                        isFinished = finished,
                    )
                },
                dayOfWeek = today.dayOfWeek,
                dayOfYear = today.dayOfYear,
            )
        }
        Column(Modifier.padding(horizontal = TodayTimelineInset)) {
            state.todayCourses.forEachIndexed { index, course ->
                key(course) {
                    TodayRow(
                        course,
                        nowSec,
                        labelWidth,
                        peek = peekSpec?.takeIf { it.courseIndex == index },
                        onClick = { onOpenTodayCourse(course) },
                        onNodeCenterInRoot = { rootY ->
                            val local = rootY - railTop
                            val prev = dotCenterY[index]
                            if (prev == null || (prev - local).absoluteValue > 0.5f) {
                                dotCenterY[index] = local
                            }
                        },
                    )
                }
                if (index != state.todayCourses.lastIndex) Spacer(Modifier.height(13.dp))
            }
        }
    }
}

@Composable
private fun TodayRow(
    course: TodayCourse,
    nowSec: Int,
    labelWidth: Dp,
    peek: CoursePeekSpec? = null,
    onClick: () -> Unit,
    onNodeCenterInRoot: (Float) -> Unit,
) {
    val startSec = (InsightEngine.periodStart(course.startSection) ?: 0) * 60
    val endSec = (InsightEngine.periodEnd(course.endSection) ?: 0) * 60
    val state = todayCourseState(nowSec, startSec, endSec)
    // 非紧急状态（已上 / 待上）只让圆点带颜色，文字用中性灰；
    // 进行中整行用「当前时段」品牌红（#311 颜色修订二 / DESIGN_STANDARDS 第 3 条）。
    val tone = todayRowTone(state, Palettes.current)
    val interaction = remember { MutableInteractionSource() }

    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.width(labelWidth).padding(end = TodayLabelGutter), horizontalAlignment = Alignment.End) {
            Text(
                "${course.startSection}-${course.endSection}",
                color = AppColors.Ink2,
                style = LocalTextStyle.current.merge(TodaySectionStyle),
                maxLines = 1,
                softWrap = false,
            )
            Text(
                course.startTime,
                color = AppColors.Ink4,
                style = LocalTextStyle.current.merge(TodayClockStyle),
                maxLines = 1,
                softWrap = false,
            )
        }
        Box(Modifier.width(TodayNodeWidth), contentAlignment = Alignment.Center) {
            Box(
                Modifier
                    .size(12.dp)
                    .onGloballyPositioned { coords ->
                        onNodeCenterInRoot(coords.positionInRoot().y + coords.size.height / 2f)
                    }
                    .clip(CircleShape)
                    .background(tone.node ?: AppColors.Card)
                    .border(if (tone.node == null) 2.dp else 0.dp, AppColors.TodayNodeRing, CircleShape),
            )
        }
        HeheCoursePeekContainer(
            peek = peek,
            modifier = Modifier.weight(1f),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .pressScale(interaction, pressedScale = 0.98f)
                    .cardShadowLayered(18.dp)
                    .clip(RoundedCornerShape(18.dp))
                    .background(AppColors.Card)
                    .border(
                        1.dp,
                        tone.border,
                        RoundedCornerShape(18.dp),
                    )
                    .clickable(
                        interactionSource = interaction,
                        indication = ripple(color = AppColors.PressRipple),
                        onClick = onClick,
                    )
                    .padding(start = 14.dp, end = 14.dp, top = 13.dp, bottom = 14.dp),
                verticalAlignment = Alignment.Top,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        course.name,
                        color = tone.title,
                        fontSize = 15.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        listOf(course.room, course.teacher).filter { it.isNotBlank() }.joinToString(" · "),
                        color = AppColors.Ink3,
                        fontSize = 12.5.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.width(10.dp))
                Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                    Box(Modifier.size(6.dp).clip(CircleShape).background(tone.dot))
                    Spacer(Modifier.width(5.dp))
                    Text(state.label, color = tone.text, fontSize = 12.sp)
                }
            }
        }
    }
}
