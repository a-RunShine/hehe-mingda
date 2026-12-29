package edu.swun.aci.app.ui.app

import android.os.Build
import androidx.activity.compose.BackHandler
import edu.swun.aci.app.ui.app.popup.rememberReducedMotion
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.key
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asComposePath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.PathParser
import com.kyant.backdrop.Backdrop
import com.kyant.backdrop.backdrops.layerBackdrop
import com.kyant.backdrop.backdrops.rememberCombinedBackdrop
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import com.kyant.backdrop.drawBackdrop
import com.kyant.backdrop.effects.blur
import com.kyant.backdrop.effects.lens
import com.kyant.backdrop.highlight.Highlight
import com.kyant.backdrop.shadow.Shadow
import com.kyant.shapes.Capsule
import edu.swun.aci.app.ui.glass.GlassElevation
import edu.swun.aci.app.ui.glass.GlassRenderMode
import edu.swun.aci.app.ui.glass.glassRenderMode
import edu.swun.aci.app.ui.glass.liquidGlassSurface
import edu.swun.aci.app.ui.app.pickup.PickupCodeScreen
import edu.swun.aci.app.ui.app.pickup.platform.PickupHubScreen
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import edu.swun.aci.app.data.AcceptanceLog
import edu.swun.aci.app.ui.DutyStatusCardModel
import edu.swun.aci.app.ui.campus.calendar.CalendarScreen
import edu.swun.aci.app.ui.campus.rooms.EmptyRoomsPage
import edu.swun.aci.app.ui.campus.scores.ScoresScreen
import edu.swun.aci.app.ui.clockin.lateCheckInSheetRequest
import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.rooms.EmptyRoomBoard
import edu.swun.aci.campus.rooms.EmptyRoomQuery
import edu.swun.aci.app.ui.PioneerTab
import edu.swun.aci.app.ui.app.popup.FloatingCardRequest
import edu.swun.aci.app.ui.app.popup.FullScreenRequest
import edu.swun.aci.app.ui.app.popup.BottomSheetRequest
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.app.ui.app.popup.PopupController
import edu.swun.aci.app.ui.app.popup.PopupEntry
import edu.swun.aci.app.ui.app.popup.PopupHost
import edu.swun.aci.app.ui.app.popup.SnackbarController
import edu.swun.aci.app.ui.app.popup.SnackbarHost
import edu.swun.aci.app.ui.app.popup.PopupTrigger
import edu.swun.aci.app.ui.app.guide.FunctionGuidePresenter
import edu.swun.aci.app.ui.app.guide.FunctionGuideStore
import edu.swun.aci.app.ui.app.guide.GuideAnchorRegistry
import edu.swun.aci.app.ui.app.guide.GuideFacts
import edu.swun.aci.app.ui.app.guide.GuideNavigator
import edu.swun.aci.app.ui.app.guide.GuidePlan
import edu.swun.aci.app.ui.app.guide.GuideStep
import edu.swun.aci.app.ui.app.guide.InMemoryGuideKeyValue
import edu.swun.aci.app.ui.app.guide.LocalGuideAnchorRegistry
import edu.swun.aci.signer.InsightEngine
import edu.swun.aci.signer.SemesterSchedule
import java.time.Instant
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

enum class MainTab(val label: String) {
    HOME("首页"),
    SCHEDULE("课表"),
    ME("我的"),
}

/** 三页壳需要的全部只读状态：由 MainActivity 组装，这里不碰任何系统服务。 */
data class AppUiState(
    val onboarded: Boolean,
    val loggedIn: Boolean,
    val username: String,
    /** 教务返回的姓名与班级（只给「我的」身份条，取不到就是空串）。 */
    val studentName: String,
    val studentClass: String,
    val syncing: Boolean,
    val loginError: String?,
    /** 登录失败的完整映射（#126）：标题 / 正文 / 下一步 / 种类，登录页据此分色分区。 */
    val loginFailureTitle: String? = null,
    val loginFailureHint: String? = null,
    val loginFailureKind: edu.swun.aci.signer.LoginFailureKind? = null,
    /** 登录页按钮上的过程文案：登录中 / 正在拉取本学期课表。空则用默认。 */
    val loginPhase: String? = null,
    val home: HomeState,
    val semester: SemesterSchedule?,
    val currentWeek: Int,
    val viewWeek: Int,
    val maxWeek: Int,
    val todayIndex: Int,
    val termName: String,
    val lastSyncText: String,
    val versionName: String,
    val buildDate: String,
    /** 「我的 · 权限检查」用：三项系统授权（通知 / 精确闹钟 / 电池白名单）已允许几项。 */
    val permGranted: Int,
    val duty: DutyStatusCardModel?,
    /** 「课表配置 · 显示周末」：关掉后课表页只剩 5 列。 */
    val showWeekend: Boolean = true,
    /** 「课表配置 / 课表顶栏 · 隐藏非本周课程」：默认显示。 */
    val hideNonCurrentWeek: Boolean = false,
    /** 「洞察配置 · 统计天数」（5 / 7）。 */
    val insightDays: Int = 7,
    /** 「洞察配置 · 课程标签与学分」的单门覆盖。 */
    val courseOverrides: Map<String, InsightEngine.CourseLabelOverride> = emptyMap(),
    /** 「我的 › 教学楼位置」的状态值来源：还没扫过 / 扫过的匹配与未匹配计数。 */
    val rooms: MeRoomsFact = MeRoomsFact.Unknown,
    /** 「我的 · 桌面小组件」：四个形态各放了几个、这台设备能不能直接发起固定。 */
    val widgetInventory: edu.swun.aci.app.widget.WidgetInventory =
        edu.swun.aci.app.widget.WidgetInventory.of(emptyList(), emptyList(), false),
    /** 刚请求成功、系统还没回报的形态：入口行与弹层共用这一份乐观值。 */
    val widgetPending: Set<edu.swun.aci.app.widget.WidgetForm> = emptySet(),
    /** 功能引导：是否播放过一次（与「使用须知」的 onboarded 是两件事）。 */
    val guideSeen: Boolean = false,
    /** 功能引导：登录提交成功时写下的待播放标记。 */
    val guidePending: Boolean = false,
    /** 功能引导：已完成的步骤。 */
    val guideCompleted: Set<GuideStep> = emptySet(),
    /** 外观设置（浅色 / 深色 / 跟随系统）：根部与「我的 → 外观」共用同一份。 */
    val appearance: Appearance = Appearance.SYSTEM,
    /** 通知点击 / 「去验证」动作要求打开晚打卡详情（#355 / #356）。 */
    val lateCheckInOpen: Boolean = false,
    /** 多学期课表浏览状态（Spec #53）：Idle = 课表页显示在读学期。 */
    val termBrowser: edu.swun.aci.app.data.TermBrowserState = edu.swun.aci.app.data.TermBrowserState(),
    /**
     * 系统分享进来的取件通知原文（#13）。只存在于本次前台，不写日志、不落盘；
     * 根部消费后由 MainActivity 清空。release 构建恒为 null。
     */
    val pickupSharedText: String? = null,
    /** 检查更新已发现新版本：「我的」页「关于」一行据此显示「有新版本」。 */
    val hasUpdate: Boolean = false,
)

/** 三页壳向外抛的动作；副作用全在 MainActivity（与 Slice 0 的分层一致）。 */
interface AppActions {
    fun onOpenOnboard()
    fun onAcceptOnboard()
    fun onOpenLogin()
    fun onCloseOverlay()
    fun onSubmitLogin(username: String, password: String)
    fun onOpenJwc()
    fun onSelectTab(tab: MainTab)
    fun onWeekChange(week: Int)

    /** 课表顶栏一键开关「隐藏非本周课程」（与「课表配置」共用同一份偏好）。 */
    fun onToggleHideNonCurrentWeek() {}
    fun onToggleDuty(enabled: Boolean)

    /** 首页晚打卡半卡的独立开关（#355 / #356）：只切换晚打卡，不碰课堂值守。 */
    fun onToggleClockIn(enabled: Boolean) {}

    /** 晚打卡详情弹层关闭后重读首页右半卡（切换值守 / 换点 / 手动打卡都可能改了状态）。 */
    fun onRefreshClockInHome() {}

    /** 「出分后提醒我」：持久化关注的学期 id（没有后台轮询，不承诺系统通知）。 */
    fun onSetScoreReminder(termId: String) {}

    /** 晚打卡详情已经由根部打开：调用方清掉 [AppUiState.lateCheckInOpen]，避免重复弹。 */
    fun onLateCheckInOpened() {}

    fun onFixBlocker()

    /** 首页右上角警告槽和待处理清单的一条动作（#163）。 */
    fun onHomeWarning(entry: HomeWarningEntry) {}

    /** 首页同步失败的「去处理」（#126）：按失败种类决定去登录页 / 官方页 / 只提示。 */
    fun onFixSyncFailure()
    fun onOpenPioneer(tab: PioneerTab)
    fun onSaveBasics(maxWeek: Int, annualFee: Int)
    fun onLogout()

    /** 「我的 → 关于 → 重新看功能引导」：从第一步重播四步，不写完成记录。 */
    fun onReplayGuide() {}

    /** 问题上报脱敏预览（#346）。[report] 为失败卡带入的课堂上下文，设置页入口传 null。 */
    fun onReportIssue(report: SignFailureReportContext? = null) {}

    /**
     * 课表里点一门课：弹出「课程档案」抽屉（周次 / 时间 / 教室 / 教师 / 学分）。
     *
     * [triggerFocus] 是那个课块的焦点句柄：弹层关闭后焦点回到它，读屏用户不会
     * 被丢回页面顶部。
     */
    fun onOpenCourse(
        course: edu.swun.aci.signer.CourseScheduleItem,
        triggerFocus: FocusRequester? = null,
    )

    /** 首页点今日课表一行：弹出「这一节的签到进度」抽屉。 */
    fun onOpenTodayCourse(course: TodayCourse)

    /** 首页地点提醒：进「我的 › 教学楼位置」并预选该地点（#152 / #162）。 */
    fun onOpenRoomPicker(roomName: String?) {}

    /** hero 卡内「立即开始值守」（#153）：窗内失守时立刻拉起本段值守，不跳出三页壳。 */
    fun onStartWindowDuty() {}

    /** 首页「本地课表已过期」卡的「去同步」：触发一次联网同步（#154）。 */
    fun onRefreshSemester() {}

    /** 签到失败卡片实际展示后标记 `prompted`，重启 App 不重复弹同一条（#222）。 */
    fun onSignFailurePrompted(activityId: String) {}

    /** 签到失败卡片「去设置」：进「我的 › 守候设置」调整允许的签到方式（#223）。 */
    fun onOpenSignSettings() {}

    /** 「我的 · 桌面小组件」某一行点了「添加」；返回系统是否接受了这次固定请求。 */
    fun onPinWidget(form: edu.swun.aci.app.widget.WidgetForm): Boolean = false

    /** 「我的 → 外观」选了浅色 / 深色 / 跟随系统：写偏好并让根部重组。 */
    fun onSelectAppearance(appearance: Appearance) {}

    /** 系统分享文本已经交给「快递驿站」：调用方清掉一次性状态，避免重复导入。 */
    fun onPickupShareConsumed() {}

    /** 打开学期切换弹层前刷新学期目录（网关学期列表 + 在读学期 + 本地缓存）。 */
    fun onRefreshTermCatalog() {}

    /** 学期切换弹层选中某个学期：在读学期 = 回到 Active，其余走浏览协调器。 */
    fun onSelectTerm(termId: String) {}

    /** 「刷新该学期课表」：强制重拉当前预览的学期。 */
    fun onRefreshScheduleTerm() {}

    /** 浏览学期里翻周：只改浏览周次，不动在读学期的展示周。 */
    fun onBrowsingWeekChange(week: Int) {}
}

/**
 * Slice 1 的三页壳。
 *
 * 未验证 = 独立登录页（不经过门页，也不进空的首页）；
 * 首登引导勾选后直接进入登录页；已验证用户从「我的」重开登录页时才盖一层。
 */
@Composable
fun AppRoot(
    state: AppUiState,
    tab: MainTab,
    overlay: Overlay,
    actions: AppActions,
    meSubContent: @Composable (MeSub, (MeSub) -> Unit, () -> Unit) -> Unit,
    pendingSub: MeSub? = null,
    onPendingSubConsumed: () -> Unit = {},
    /**
     * 「我的 › 取件码（调试）」入口是否可见。由 MainActivity 按 `BuildConfig.DEBUG`
     * 或 `FLAG_DEBUGGABLE` 判定；release 包传 false，入口与页面都不可达。
     */
    pickupCodeEntryVisible: Boolean = false,
    /** 「我的 → 图书馆座位」入口右侧的登录状态；由 MainActivity 按实际探测结果传入。 */
    seatStatus: MeSeatFact = MeSeatFact.UNKNOWN,
    coldStart: Boolean = false,
    /** 调用方（如 MainActivity）需要自己提请求时传入同一个实例；为空则由根部自建。 */
    popupController: PopupController? = null,
    /**
     * 功能引导的持久化。正式 App 由 MainActivity 注入与登录提交共用的实例；
     * 为空时用内存实现（预览 / 截图夹具），只影响本次组合。
     */
    guideStore: FunctionGuideStore? = null,
    /**
     * 功能引导的导航实现。正式 App 由 MainActivity 注入「切标签 + 推二级页」的
     * 真实实现；预览 / 截图默认不导航，只画气泡。
     */
    guideNavigator: GuideNavigator = GuideNavigator.None,
    /**
     * 「我的 → 关于 → 重新看功能引导」每点一次加一。由 MainActivity 持有，
     * 根部只把它转给引导呈现层触发一次重播。
     */
    guideReplayRequest: Int = 0,
    /**
     * 轻提示的唯一入口。Activity 的 `showToast` 在组合之外调用它，因此由
     * MainActivity 持有实例并传进来；为空时根部自建一个（仅用于预览 / 测试）。
     */
    snackbarController: SnackbarController? = null,
    /**
     * 点签到失败通知进来的待办（#224）：失败事实读完后自动展开失败浮窗。
     *
     * 系统通知没有可见起点，所以用 [PopupEntry.NOTIFICATION]（普通淡入）。
     */
    pendingSignFailureOpen: Boolean = false,
    /**
     * 这次待办是谁触发的（#264 评审 P1-1）：验收脚本只认 `popup_opened trigger=debug`，
     * 不能把自动弹窗或通知深链的打开算成 `open_popup` 指令的效果。
     */
    pendingSignFailureOpenSource: SignFailurePopupSource = SignFailurePopupSource.NOTIFICATION,
    /** 待办已处理（展开或提示「已补签成功」），调用方清掉标志，避免反复触发。 */
    onSignFailureOpenConsumed: () -> Unit = {},
    /** 一卡通只读状态与刷新回调（由 MainActivity 注入 EcardReader）。 */
    ecardState: edu.swun.aci.campus.ecard.EcardUiState = edu.swun.aci.campus.ecard.EcardUiState.Idle,
    onRefreshEcard: () -> Unit = {},
    ecardPaymentCodeState: edu.swun.aci.campus.ecard.EcardPaymentCodeState = edu.swun.aci.campus.ecard.EcardPaymentCodeState.Idle,
    onRefreshEcardPaymentCode: () -> Unit = {},
    onTickEcardPaymentCode: () -> Unit = {},
    onCheckEcardPaymentCodeResume: () -> Unit = {},
    /**
     * 空闲教室的只读取数入口（#351）。默认是「还没同步」：没有真实来源时
     * 页面必须诚实空态，不能编造教室。真实装配由后续接线传入同一签名。
     */
    roomsLoader: suspend (EmptyRoomQuery, Instant) -> Readout<EmptyRoomBoard> = { _, _ ->
        Readout.Missing(ReadoutReason.NO_DATA)
    },
    /**
     * 成绩 / 校历的取数缝（#353 / #354）。真实适配器接进来之前，调用方必须显式传
     * 「未连接」（[Readout.Missing] + [ReadoutReason.NO_DATA]），页面显示诚实空态。
     */
    scoresLoader: (String) -> Readout<edu.swun.aci.campus.scores.ScoreBoard> = {
        Readout.Missing(ReadoutReason.NO_DATA)
    },
    calendarBuild: (edu.swun.aci.campus.calendar.CalendarQuery) ->
        Readout<edu.swun.aci.campus.calendar.CalendarBoard> = {
        Readout.Missing(ReadoutReason.NO_DATA)
    },
    scoresLoaderAsync: (suspend (String) -> Readout<edu.swun.aci.campus.scores.ScoreBoard>)? = null,
    scoreTermsLoader: (suspend () -> List<edu.swun.aci.campus.scores.ScoreTerm>)? = null,
    examsLoader: (suspend (String) -> edu.swun.aci.campus.exams.ExamFetch)? = null,
    /** 全部学期学分汇总加载器；默认「没有数据」，由启动层接正方 JWXT 只读来源。 */
    creditSummaryLoader: (suspend () -> Readout<edu.swun.aci.campus.scores.CreditSummary>)? = null,
    /** 用户自设分类目标（本机持久化）。 */
    creditTargets: Map<String, Double> = emptyMap(),
    /** 保存 / 清空某分类目标；target 为 null 表示恢复默认。 */
    onSetCreditTarget: (String, Double?) -> Unit = { _, _ -> },
    calendarBuildAsync: (suspend (edu.swun.aci.campus.calendar.CalendarQuery) ->
        Readout<edu.swun.aci.campus.calendar.CalendarBoard>)? = null,
    /** 「出分后提醒我」持久化的关注学期 id；空串 = 未关注。 */
    scoreReminderTermId: String = "",
    /** 登录事务真正提交成功的次数；空教室「去验证」等它变化来判断验证是否完成。 */
    loginCommittedCount: Int = 0,
) {
    // 「我的」二级页的唯一导航句柄：栈、预测性返回手势与转场全在 SecondaryNavigator 内部，
    // 这里只做动作分发（open / push / clear），不再手动同步目标帧或清理退场。
    val meNav = rememberSecondaryNavigator()
    // 空教室 / 成绩 / 校历（#351 / #353 / #354）与「我的」二级页共用同一个导航句柄，
    // 入口只交出要打开的页；转场、预测性返回与栈都留在 SecondaryNavigator 里。
    val scoresOpen = meNav.scene.target?.page == SecondaryPage.Campus.SCORES
    val ecardOpen = meNav.scene.target?.page == SecondaryPage.Campus.ECARD
    // 一卡通付款码翻面与卡面选择状态由根部统一持有：返回手势先关选卡面页/翻回正面，离开一卡通页自动复位。
    var ecardPaymentCodeFlipped by remember { mutableStateOf(false) }
    var ecardFacePickerOpen by remember { mutableStateOf(false) }
    val ecardContext = androidx.compose.ui.platform.LocalContext.current
    val ecardFaceStore = remember(ecardContext) {
        edu.swun.aci.app.ui.campus.ecard.EcardCardFaceStore(ecardContext)
    }
    var ecardSelectedFace by remember(ecardFaceStore) {
        mutableStateOf(ecardFaceStore.loadSelection())
    }
    var ecardCustomFaceBitmap by remember { mutableStateOf<android.graphics.Bitmap?>(null) }
    LaunchedEffect(ecardSelectedFace) {
        val current = ecardSelectedFace
        if (current is edu.swun.aci.campus.ecard.EcardCardFaceSelection.Custom) {
            val loaded = ecardFaceStore.loadCustomBitmap(current.filename)
            if (loaded == null) {
                ecardFaceStore.saveSelection(edu.swun.aci.campus.ecard.EcardCardFaceSelection.DEFAULT)
                ecardSelectedFace = edu.swun.aci.campus.ecard.EcardCardFaceSelection.DEFAULT
            }
            ecardCustomFaceBitmap = loaded
        } else {
            ecardCustomFaceBitmap = null
        }
    }
    LaunchedEffect(ecardOpen) {
        if (!ecardOpen) {
            ecardPaymentCodeFlipped = false
            ecardFacePickerOpen = false
        }
    }
    // 快递驿站（仅调试包）：全屏盖住底栏，离开页面即销毁 WebView。
    var pickupCodeOpen by remember { mutableStateOf(false) }
    // 驿站页里的「官方身份码」内层页；返回键优先回到驿站页。
    var pickupOfficialOpen by remember { mutableStateOf(false) }
    // 系统分享带进来的文本：交给驿站页导入一次后清空。
    var pendingPickupShare by remember { mutableStateOf<String?>(null) }
    // 外部分享（#13）：入口不可见（release）时直接忽略；可见时直达驿站页。
    // 原文不经过日志，也不进任何持久化；驿站页消费后回调清空。
    LaunchedEffect(state.pickupSharedText, pickupCodeEntryVisible) {
        val text = state.pickupSharedText ?: return@LaunchedEffect
        if (pickupCodeEntryVisible) {
            meNav.clear()
            actions.onSelectTab(MainTab.ME)
            pendingPickupShare = text
            // 分享的落点是聚合页本身；即使刚才停在官方身份码内层页也先退回来。
            pickupOfficialOpen = false
            pickupCodeOpen = true
        }
        // 无论是否可见都消费掉：release 不会把分享原文留在状态里。
        actions.onPickupShareConsumed()
    }
    // 身份码全屏大码页：返回键先关它，再关官方身份码页 / 驿站页。
    var pickupZoomOpen by remember { mutableStateOf(false) }
    // 待处理清单：必须画在底栏之后，否则玻璃底栏会压在清单上面（与二级页同理）。
    var homeWarningSheetOpen by remember { mutableStateOf(false) }
    // 切页就收起清单：清单属于首页，状态留在组合里会盖住课表/我的。
    LaunchedEffect(tab) {
        if (tab != MainTab.HOME) homeWarningSheetOpen = false
    }
    // 「我的 · 桌面小组件」弹层：和待处理清单同一层级，切页收起。
    val widgetInventory = state.widgetInventory.withPending(state.widgetPending)
    var meWidgetSheetOpen by remember { mutableStateOf(false) }
    // 预览状态由根部持有：返回键统一在 AppRoot 处理，不在页面里自挂 BackHandler。
    var meWidgetPreview by remember { mutableStateOf<edu.swun.aci.app.widget.WidgetForm?>(null) }
    LaunchedEffect(tab) {
        if (tab != MainTab.ME) {
            meWidgetSheetOpen = false
            meWidgetPreview = null
            // 切走三页主壳上的「我的」/ 课表时把二级页栈一起清掉，避免值守页或校园页
            // 盖在新标签上；校园页从首页 / 课表打开时本就不在这里触发（标签没变）。
            meNav.clear()
            pickupCodeOpen = false
            pickupOfficialOpen = false
            pendingPickupShare = null
            pickupZoomOpen = false
        }
    }
    // 退出登录 / 登录门接管时，二级页立即清空，不留在登录页后面。
    LaunchedEffect(state.loggedIn) {
        if (!state.loggedIn) meNav.clear()
    }
    BackHandler(enabled = meWidgetSheetOpen || meWidgetPreview != null) {
        if (meWidgetPreview != null) meWidgetPreview = null else meWidgetSheetOpen = false
    }
    // 冷启动只吃第一次组合时传入的值。MainActivity 随后把播放标记消费掉，
    // 这里记住自己的盖层，避免参数变 false 时动画被掐断，也避免重建后再播一遍。
    var splashVisible by remember { mutableStateOf(coldStart) }
    var handoffActive by remember { mutableStateOf(false) }
    var loginLogoBounds by remember { mutableStateOf<Rect?>(null) }
    // 登录 / 首次引导都走同一个全屏页变体；这里只决定「当前该不该有、能不能关」。
    val fullScreen = FullScreenPlanner.plan(
        onboarded = state.onboarded,
        loggedIn = state.loggedIn,
        overlay = overlay,
        syncing = state.syncing,
    )
    val loginMounted = fullScreen is FullScreenSpec.Login
    var wasLoginMounted by remember { mutableStateOf(false) }
    var roomsReloadKey by remember { mutableIntStateOf(0) }
    var scoresReloadSignal by remember { mutableIntStateOf(0) }
    var calendarReloadSignal by remember { mutableIntStateOf(0) }
    LaunchedEffect(loginMounted, state.loggedIn) {
        if (wasLoginMounted && !loginMounted && state.loggedIn) {
            roomsReloadKey++
            scoresReloadSignal++
            calendarReloadSignal++
        }
        wasLoginMounted = loginMounted
    }
    LaunchedEffect(loginMounted, splashVisible) {
        if (!splashVisible && !loginMounted) handoffActive = false
    }
    val reveal = when {
        handoffActive -> LoginReveal.Revealed
        splashVisible -> LoginReveal.Hidden
        else -> LoginReveal.Normal
    }
    LaunchedEffect(pendingSub) {
        val sub = pendingSub ?: return@LaunchedEffect
        meNav.open(sub)
        onPendingSubConsumed()
    }
    val popups = remember { popupController ?: PopupController() }
    val snackbars = remember { snackbarController ?: SnackbarController() }
    // 「去验证」跳登录页后要等真实结果：提交成功计数变化 = 验证完成；登录页关掉 = 用户取消。
    val latestLoginCommitted = rememberUpdatedState(loginCommittedCount)
    val latestOverlay = rememberUpdatedState(overlay)
    // 功能引导的锚点表：页面只挂 Modifier.guideAnchor，聚光灯层按步骤读窗口坐标。
    val guideAnchors = remember { GuideAnchorRegistry() }
    // 功能引导的存储与会话：正式实例由 MainActivity 注入，预览 / 截图用内存实现。
    val functionGuideStore = remember(guideStore) {
        guideStore ?: FunctionGuideStore(InMemoryGuideKeyValue())
    }
    // 引导计划上提到根部：首页要读残留小字，点击后又要让会话续上。
    var guidePlan by remember { mutableStateOf(GuidePlan.Hidden) }
    var guideResumeRequest by remember { mutableIntStateOf(0) }
    // AppRoot 只负责把状态事实装成 GuideFacts；该不该弹、弹到哪一步由会话决定。
    val guideFacts = GuideFacts(
        loggedIn = state.loggedIn,
        seen = state.guideSeen,
        pending = state.guidePending,
        completedSteps = state.guideCompleted,
        // 扫描未知（课表没同步）是 null，不等于「全部匹配」；会话不会把它算完成。
        locationUnmatched = when (val rooms = state.rooms) {
            is MeRoomsFact.Scanned -> rooms.unmatched
            MeRoomsFact.Unknown -> null
        },
        // 权限三项的真值直接来自 AppUiState，引导不另写一套判断。
        permGranted = state.permGranted,
        // 值守总开关只看已落盘的真实状态；用户亲手打开后会话自动前进。
        dutyEnabled = state.home.dutyEnabled,
    )

    // 签到失败投影（#223）：首页 hero 与课表行各自读同一份事实，浮窗的打开与
    // 打开期间的内容更新都在这里统一处理，切换页面也不会留下不更新的卡片。
    //
    // 时间只在「下一条失败到期」的边界上推进：没有待处理失败、或都没到期时协程挂起，
    // 不再每秒更新一次根部状态。以前 AppRoot 每秒重组一次，会把课表页整棵树连根重算
    // （空闲与滑动期间每秒 3 页重组）。到期边界一到仍会立刻重算，过期行照常消失。
    val signFailureNow by produceState(
        initialValue = System.currentTimeMillis(),
        key1 = state.home.signFailures,
    ) {
        while (true) {
            val now = System.currentTimeMillis()
            value = now
            val nextExpiry = nextSignFailureExpiry(state.home.signFailures, now) ?: break
            delay(maxOf(1L, nextExpiry - now))
        }
    }
    val signFailure = remember(state.home.signFailures, signFailureNow, state.home.duty?.blocked) {
        SignFailureProjector.project(
            SignFailureFacts(
                failures = state.home.signFailures,
                nowEpochMillis = signFailureNow,
                dutyBlocked = state.home.duty?.blocked == true,
                isForeground = true,
            ),
        )
    }
    val dispatchSignFailure: (SignFailureAction, String?) -> Unit = remember(actions) {
        { action, roomName ->
            when (action) {
                SignFailureAction.OPEN_JWC -> actions.onOpenJwc()
                SignFailureAction.OPEN_ROOM_PICKER -> actions.onOpenRoomPicker(roomName)
                SignFailureAction.OPEN_SETTINGS -> actions.onOpenSignSettings()
                SignFailureAction.RETRY_DUTY -> actions.onStartWindowDuty()
                SignFailureAction.DISMISS -> Unit
            }
        }
    }
    // 失败列表插入动画的基线（#240）：这张卡片上次展示的行。新行靠它识别，
    // 卡片关掉后清空，下次打开不重播开卡动画。
    val signFailureRowsBaseline = remember { mutableStateOf<List<SignFailureRow>>(emptyList()) }
    // 入口回调读取最新的投影而不是把投影本身当捕获值：回调引用稳定，传给
    // ScheduleScreen 才不会因为父级重组换实例而击穿 skipping。
    val latestSignFailure = rememberUpdatedState(signFailure)
    val latestHomeFailureActions = rememberUpdatedState(actions)
    val showSignFailureEntry: (PopupTrigger?, PopupEntry, SignFailurePopupSource) -> Unit =
        remember(popups, dispatchSignFailure) {
            { trigger, entry, source ->
                // 打开时以当前列表为基线：已经积累的多条直接作为一张列表出现，不自己一行行展开。
                val projection = latestSignFailure.value
                val rows = projection.list.rows
                val homeActions = latestHomeFailureActions.value
                signFailureRowsBaseline.value = rows
                signFailureRequest(
                    projection = projection,
                    trigger = trigger,
                    entry = entry,
                    onAction = dispatchSignFailure,
                    listDiff = SignFailureListDiff.baseline(rows),
                    onReportIssue = { report ->
                        popups.dismiss(SIGN_FAILURE_CARD_ID)
                        homeActions.onReportIssue(report)
                    },
                )?.let { request ->
                    popups.show(request)
                    // #264：事件跟触发来源一起发，验收脚本只认 trigger=debug 证明是指令打开的。
                    AcceptanceLog.event("popup_opened", "trigger=" + source.wire)
                }
            }
        }
    val showSignFailures: (PopupTrigger) -> Unit = remember(showSignFailureEntry) {
        { trigger ->
            showSignFailureEntry(trigger, PopupEntry.VISIBLE_TRIGGER, SignFailurePopupSource.USER)
        }
    }
    // 传给课表的回调在根部就 remember 成稳定引用：AppRoot 因任何无关状态重组时，
    // ScheduleScreen 拿到的回调实例不变，Compose 才能跳过整页重组。
    val latestRootState = rememberUpdatedState(state)
    val onScheduleWeekChange: (Int) -> Unit = remember(actions) {
        { week ->
            val s = latestRootState.value
            if (s.termBrowser.isPreviewing) {
                actions.onBrowsingWeekChange(week)
            } else {
                actions.onWeekChange(week)
            }
        }
    }
    val onScheduleJumpToday: () -> Unit = remember(actions) {
        { actions.onWeekChange(latestRootState.value.currentWeek) }
    }
    val onScheduleOpenEmptyRooms: () -> Unit = remember(meNav) {
        { meNav.open(SecondaryPage.Campus.EMPTY_ROOMS) }
    }
    // 下拉刷新课表：复用既有学期同步动作；remember(actions) 保持引用稳定，不击穿 ScheduleScreen skipping。
    val onScheduleRefresh: () -> Unit = remember(actions) {
        { actions.onRefreshScheduleTerm() }
    }
    val onScheduleOpenCourse: (edu.swun.aci.signer.CourseScheduleItem, FocusRequester?) -> Unit =
        remember(actions) {
            { course, focus -> actions.onOpenCourse(course, focus) }
        }
    val onScheduleOpenTermPicker: () -> Unit = remember(actions, popups) {
        {
            val s = latestRootState.value
            actions.onRefreshTermCatalog()
            popups.show(
                scheduleTermPickerRequest(
                    choices = s.termBrowser.termChoices,
                    browsing = s.termBrowser.browsing,
                    activeTermId = s.termBrowser.activeTermId,
                    onSelect = { termId ->
                        popups.dismiss("schedule.term-picker")
                        actions.onSelectTerm(termId)
                    },
                    onRefresh = {
                        popups.dismiss("schedule.term-picker")
                        actions.onRefreshScheduleTerm()
                    },
                ),
            )
        }
    }
    val onScheduleReturnActiveTerm: () -> Unit = remember(actions) {
        { actions.onSelectTerm(latestRootState.value.termBrowser.activeTermId) }
    }
    val onScheduleToggleHideNonCurrentWeek: () -> Unit = remember(actions) {
        { actions.onToggleHideNonCurrentWeek() }
    }
    // 通知深链（#224）/ debug 指令（#264）：失败事实读完后展开；全部已解决/过期只提示「已补签成功」。
    LaunchedEffect(pendingSignFailureOpen, state.home.signFailuresLoaded) {
        if (!pendingSignFailureOpen || !state.home.signFailuresLoaded) return@LaunchedEffect
        val source = pendingSignFailureOpenSource
        onSignFailureOpenConsumed()
        if (signFailure.list.rows.isEmpty()) {
            snackbars.show(signFailure.list.resolvedMessage)
        } else {
            showSignFailureEntry(null, PopupEntry.NOTIFICATION, source)
        }
    }
    val signFailureCardOpen = popups.current?.objectId == SIGN_FAILURE_CARD_ID
    val signFailureSignature = signFailure.list.rows.map {
        it.activityId + ":" + it.reason.wire + ":" + it.occurredAtEpochMillis + ":" +
            it.expiresAtEpochMillis + ":" + it.detail
    }
    // 卡片实际展示后才记 prompted（而不是在队列里就记）：一次列表展示把每一行都记上。
    // 本地集合同时挡住「刚关窗、落盘还没读回」这段窗口里的重复自动弹窗。
    val promptedFailures = remember { mutableStateOf<Set<String>>(emptySet()) }
    // 自动弹窗（#225 第 6 条）：新失败主动弹；已弹过的失败重启后不重复弹；
    // 大卡被阻塞时暂缓，阻塞解除后同一份事实重新参与。
    val signFailurePromptable = remember(
        state.home.signFailures,
        signFailureNow,
        state.home.duty?.blocked,
        state.home.signFailuresLoaded,
        state.loggedIn,
        promptedFailures.value,
    ) {
        if (!state.home.signFailuresLoaded || !state.loggedIn) {
            emptyList()
        } else {
            SignFailurePromptPolicy
                .pendingActivityIds(
                    failures = state.home.signFailures,
                    nowEpochMillis = signFailureNow,
                    dutyBlocked = state.home.duty?.blocked == true,
                )
                .filterNot { it in promptedFailures.value }
        }
    }
    LaunchedEffect(signFailurePromptable, signFailureCardOpen, pendingSignFailureOpen, state.loggedIn) {
        if (!state.loggedIn) return@LaunchedEffect
        if (signFailurePromptable.isEmpty()) return@LaunchedEffect
        if (signFailureCardOpen || pendingSignFailureOpen) return@LaunchedEffect
        if (signFailure.list.rows.isEmpty()) return@LaunchedEffect
        // 自动弹窗没有可见起点：按系统通知入口普通淡入（#231），不硬找一个形变起点。
        showSignFailureEntry(null, PopupEntry.NOTIFICATION, SignFailurePopupSource.AUTO)
    }
    // 卡片开着时跟着事实走：某条补签成功或过期就从列表里消失；全部消失时
    // 只有「真的补签成功」才提示「已补签成功」，活动到期 / 跨天过滤只静默关窗。
    // 用户自己点关闭不会走到这里（那时 current 已经不是它）。
    LaunchedEffect(signFailureCardOpen, signFailureSignature) {
        // 基线是这张卡片上一次展示的行；用它判断行变空是不是「补签成功」。
        val resolvedSinceShown = SignFailureResolutionNoticePolicy.resolvedSince(
            previousActivityIds = signFailureRowsBaseline.value.map { it.activityId }.toSet(),
            facts = state.home.signFailures,
        )
        when (
            SignFailureListPolicy.transition(
                open = signFailureCardOpen,
                rows = signFailure.list.rows,
                resolvedSinceShown = resolvedSinceShown,
            )
        ) {
            SignFailureListTransition.IGNORE -> Unit
            SignFailureListTransition.ALL_RESOLVED -> {
                popups.dismiss(SIGN_FAILURE_CARD_ID)
                snackbars.show(signFailure.list.resolvedMessage)
            }
            // 活动过期 / 到期过滤：同一件事在卡片没开着的路径上也不提示，这里保持静默。
            SignFailureListTransition.ALL_EXPIRED -> popups.dismiss(SIGN_FAILURE_CARD_ID)
            SignFailureListTransition.UPDATE -> {
                val current = popups.current as? FloatingCardRequest ?: return@LaunchedEffect
                // 与这张卡片上次展示的行对比（#240）：中间插入的新行展开、原行脉冲，
                // 而不是整张卡片重新进场。对比后把当前行记为下一次的基线。
                val rows = signFailure.list.rows
                val diff = SignFailureListDiffPolicy.diff(signFailureRowsBaseline.value, rows)
                signFailureRowsBaseline.value = rows
                signFailureRequest(
                    projection = signFailure,
                    // 保留原触发点：卡片关闭时还要靠它把隐藏的触发控件恢复出来。
                    trigger = current.trigger,
                    entry = PopupEntry.VISIBLE_TRIGGER,
                    onAction = dispatchSignFailure,
                    listDiff = diff,
                    onReportIssue = { report ->
                        popups.dismiss(SIGN_FAILURE_CARD_ID)
                        actions.onReportIssue(report)
                    },
                )?.let { popups.updateSameObject(it) }
            }
        }
    }
    // 卡片关掉后清空基线：下次打开走 showSignFailures 的「全部算本来就在」。
    LaunchedEffect(signFailureCardOpen) {
        if (!signFailureCardOpen) signFailureRowsBaseline.value = emptyList()
    }
    LaunchedEffect(signFailureCardOpen, signFailureSignature) {
        if (!signFailureCardOpen) return@LaunchedEffect
        val fresh = signFailure.list.rows.map { it.activityId }.filterNot { it in promptedFailures.value }
        if (fresh.isEmpty()) return@LaunchedEffect
        promptedFailures.value = promptedFailures.value + fresh
        fresh.forEach { actions.onSignFailurePrompted(it) }
    }
    // 补签成功收口（#225 第 1 条）：卡片没开着时，上一次还能看到的失败变成 RESOLVED，
    // 短暂提示「已补签成功」。活动到期 / 跨天清空不算补签成功，不提示。
    // 卡片开着时由上面的列表收口负责提示，这里跳过，避免同一次收口弹两条。
    var previousVisibleFailureIds by remember { mutableStateOf<Set<String>?>(null) }
    LaunchedEffect(state.home.signFailuresLoaded, signFailureSignature, signFailureCardOpen, state.loggedIn) {
        if (!state.home.signFailuresLoaded || !state.loggedIn) return@LaunchedEffect
        val currentIds = signFailure.list.rows.map { it.activityId }.toSet()
        val previous = previousVisibleFailureIds
        previousVisibleFailureIds = currentIds
        if (previous == null || signFailureCardOpen) return@LaunchedEffect
        if (SignFailureResolutionNoticePolicy.resolvedSince(previous, state.home.signFailures)) {
            snackbars.show(signFailure.list.resolvedMessage)
        }
    }

    // 通知点击 / 「去验证」动作：落点必须是同一张晚打卡详情弹层，而不是只打开 App 当前页。
    val lateCheckInRequest: () -> BottomSheetRequest = {
        lateCheckInSheetRequest(
            onVerify = actions::onOpenLogin,
            onDismiss = actions::onRefreshClockInHome,
        )
    }
    LaunchedEffect(state.lateCheckInOpen) {
        if (!state.lateCheckInOpen) return@LaunchedEffect
        popups.show(lateCheckInRequest())
        actions.onLateCheckInOpened()
    }

    // 已登录后从「我的 · 教务账号」重开登录页，关闭时把焦点还给这一行。
    val accountEntryFocus = remember { FocusRequester() }
    CompositionLocalProvider(
        LocalPopupController provides popups,
        LocalGuideAnchorRegistry provides guideAnchors,
    ) {
        // 引导只跨会话这一个缝：这里交给会话判断该不该弹，由它把聚光灯请求送进宿主。
        FunctionGuidePresenter(
            facts = guideFacts,
            store = functionGuideStore,
            navigator = guideNavigator,
            resumeRequest = guideResumeRequest,
            replayRequest = guideReplayRequest,
            onPlan = { guidePlan = it },
        )
        Box(Modifier.fillMaxSize().background(AppColors.Page)) {
            // 全屏页打开期间背后的页面从读屏树里移除；宿主自己不在这一层里。
            val fullScreenOpen = popups.current is FullScreenRequest
            Box(
                Modifier
                    .fillMaxSize()
                    .then(
                        if (fullScreenOpen) Modifier.semantics { hideFromAccessibility() } else Modifier,
                    ),
            ) {
                when {
                    // 登录 / 引导由根部宿主按全屏页承载，这里只留底色，避免背后再叠一层页面。
                    !state.onboarded || !state.loggedIn -> Box(Modifier.fillMaxSize())
                    else -> {
                        // 液态玻璃底栏压在内容上：内容层登记为折射源，滚动内容从玻璃下穿过。
                        // 冷启动盖在首页上时这一层已经在画，淡出时不再补位移，折射源不用重挂。
                        val contentBackdrop = rememberLayerBackdrop()
                        Box(Modifier.fillMaxSize()) {
                            Box(Modifier.fillMaxSize().layerBackdrop(contentBackdrop)) {
                            val reducedMotion = rememberReducedMotion()
                            TopTabHost(tab = tab, reducedMotion = reducedMotion) { currentTab ->
                                when (currentTab) {
                                    MainTab.HOME -> HomeScreen(
                                        state = state.home,
                                        username = state.username,
                                        onToggleDuty = actions::onToggleDuty,
                                        onOpenSchedule = { actions.onSelectTab(MainTab.SCHEDULE) },
                                        onOpenTodayCourse = actions::onOpenTodayCourse,
                                        onHomeWarning = actions::onHomeWarning,
                                        onWarningSheetChange = { homeWarningSheetOpen = it },
                                        onOpenSignFailures = showSignFailures,
                                        onToggleClockIn = actions::onToggleClockIn,
                                        onRefreshClockInHome = actions::onRefreshClockInHome,
                                        onOpenClockInVerify = actions::onOpenLogin,
                                        onOpenSeat = { meNav.openSeat(fromHome = true, showReservations = state.home.seatSummaries.isNotEmpty()) },
                                        onOpenBus = { meNav.open(MeSub.BUS) },
                                        onOpenEmptyRooms = { meNav.open(SecondaryPage.Campus.EMPTY_ROOMS) },
                                        onOpenScores = { meNav.open(SecondaryPage.Campus.SCORES) },
                                        onOpenCalendar = { meNav.open(SecondaryPage.Campus.CALENDAR) },
                                        onOpenEcard = { meNav.open(SecondaryPage.Campus.ECARD) },
                                        onOpenExams = { meNav.open(SecondaryPage.Campus.EXAMS) },
                                        onDockCardStub = {
                                            snackbars.show("校园卡还没接入：接入后这里会显示余额与消费")
                                        },
                                        guideResidual = guidePlan.residual,
                                        onResumeGuide = { guideResumeRequest++ },
                                    )
                                    MainTab.SCHEDULE -> {
                                        val tb = state.termBrowser
                                        val previewing = tb.isPreviewing
                                        val browsingLoaded = tb.loadedPreview
                                        val screenSemester = if (previewing) {
                                            browsingLoaded?.schedule
                                        } else {
                                            state.semester
                                        }
                                        val screenWeek = if (previewing) tb.browsingWeek else state.viewWeek
                                        val screenMaxWeek = if (previewing) {
                                            browsingLoaded?.maxWeek ?: state.maxWeek
                                        } else {
                                            state.maxWeek
                                        }
                                        val screenTermName = tb.screenTermName(state.termName)
                                        ScheduleScreen(
                                            semester = screenSemester,
                                            week = screenWeek.coerceIn(1, screenMaxWeek.coerceAtLeast(1)),
                                            maxWeek = screenMaxWeek.coerceAtLeast(1),
                                            // 预览别的学期时隐藏「今天」高亮（今天不是那个学期的今天）。
                                            todayIndex = if (previewing) -1 else state.todayIndex,
                                            currentWeek = if (previewing) -1 else state.currentWeek,
                                            syncing = state.syncing && !previewing,
                                            termName = screenTermName,
                                            days = if (state.showWeekend) 7 else 5,
                                            hideNonCurrentWeek = state.hideNonCurrentWeek,
                                            onToggleHideNonCurrentWeek = onScheduleToggleHideNonCurrentWeek,
                                            // 预览别的学期时由 ScheduleScreen 按 isPreviewingOtherTerm 隐藏实时「没签上」徽标。
                                            failureRows = signFailure.list.rows,
                                            onOpenSignFailures = showSignFailures,
                                            onWeekChange = onScheduleWeekChange,
                                            onJumpToday = onScheduleJumpToday,
                                            onOpenCourse = onScheduleOpenCourse,
                                            onOpenEmptyRooms = onScheduleOpenEmptyRooms,
                                            browsingTermName = if (previewing) screenTermName else null,
                                            isPreviewingOtherTerm = previewing,
                                            onOpenTermPicker = onScheduleOpenTermPicker,
                                            onReturnActiveTerm = onScheduleReturnActiveTerm,
                                            isRefreshing = state.syncing || tb.isRefreshingPreview,
                                            onRefresh = onScheduleRefresh,
                                        )
                                    }
                                    MainTab.ME -> MeScreen(
                                        username = state.username,
                                        studentName = state.studentName,
                                        studentClass = state.studentClass,
                                        syncing = state.syncing,
                                        lastSyncText = state.lastSyncText,
                                        termName = state.termName,
                                        maxWeek = state.maxWeek,
                                        versionName = state.versionName,
                                        buildDate = state.buildDate,
                                        permGranted = state.permGranted,
                                        rooms = state.rooms,
                                        widgetCount = widgetInventory.total,
                                        dutyEnabled = state.home.dutyEnabled,
                                        appearance = state.appearance,
                                        onAccount = { meNav.open(MeSub.ACCOUNT) },
                                        accountFocus = accountEntryFocus,
                                        onOpenGuard = { meNav.open(MeSub.GUARD) },
                                        onOpenSeat = { meNav.open(MeSub.SEAT) },
                                        onOpenPerms = { meNav.open(MeSub.PERMS) },
                                        onOpenSim = { meNav.open(MeSub.SIM) },
                                        onOpenRooms = { meNav.open(MeSub.ROOMS) },
                                        onOpenSemesterInsight = { meNav.open(MeSub.SEMESTER_INSIGHT) },
                                        onOpenTConfig = { meNav.open(MeSub.TCONFIG) },
                                        onOpenLog = { meNav.open(MeSub.LOG) },
                                        onOpenWidgets = { meWidgetSheetOpen = true },
                                        onOpenAppearance = { meNav.open(MeSub.APPEARANCE) },
                                        onOpenAbout = { meNav.open(MeSub.ABOUT) },
                                        pickupCodeEntryVisible = pickupCodeEntryVisible,
                                        debugBuild = pickupCodeEntryVisible,
                                        hasUpdate = state.hasUpdate,
                                        seatStatus = seatStatus,
                                        onOpenPickupCode = { pickupCodeOpen = true },
                                    )
                            
                                }
                            }
                            }
                            BottomBar(
                                selected = tab,
                                onSelect = actions::onSelectTab,
                                backdrop = contentBackdrop,
                                modifier = Modifier.align(Alignment.BottomCenter),
                            )
                            // 待处理清单是弹窗系统的底部弹层（#241）：由根部宿主用独立窗口承载，
                            // 不再在页面里自画遮罩；这里只负责「首页、多条时才请求」。
                            if (tab == MainTab.HOME && homeWarningSheetOpen &&
                                state.home.homeWarnings.display.mode == HomeWarningSlotMode.MULTIPLE
                            ) {
                                HomeWarningSheet(
                                    projection = state.home.homeWarnings,
                                    onDismiss = { homeWarningSheetOpen = false },
                                    onEntry = actions::onHomeWarning,
                                )
                            }
                            if (tab == MainTab.ME) {
                                MeWidgetSheet(
                                    open = meWidgetSheetOpen,
                                    inventory = widgetInventory,
                                    previewing = meWidgetPreview,
                                    onPreviewChange = { meWidgetPreview = it },
                                    onPin = actions::onPinWidget,
                                    onDismiss = {
                                        meWidgetSheetOpen = false
                                        meWidgetPreview = null
                                    },
                                )
                            }
                        }
                    }
                }

                // 二级页：导航栈、预测性返回手势、按钮返回与转场清理全部封装在 SecondaryPageHost。
                // 「我的」子页与首页 / 课表触发的校园只读页共用同一宿主，方向与动画不在入口判断。
                // 与旧壳一致：未验证登录时不露出任何二级页（退出登录 / 登录门接管立即隐藏）。
                if (state.loggedIn) {
                    SecondaryPageHost(meNav, Modifier.fillMaxSize()) { page, backLabel, onBack ->
                        when (page) {
                            is SecondaryPage.Me -> MeSubPage(
                                sub = page.sub,
                                backLabel = backLabel,
                                onBack = onBack,
                            ) {
                                meSubContent(
                                    page.sub,
                                    { next -> meNav.push(next) },
                                    {
                                        meNav.clear()
                                        actions.onSelectTab(MainTab.HOME)
                                    },
                                )
                            }
                            is SecondaryPage.Campus -> when (page) {
                                SecondaryPage.Campus.EMPTY_ROOMS -> key(roomsReloadKey) {
                                    EmptyRoomsPage(
                                        load = roomsLoader,
                                        onBack = onBack,
                                        snackbars = snackbars,
                                        onVerify = {
                                            val committedBefore = latestLoginCommitted.value
                                            actions.onOpenLogin()
                                            // 先等登录页真的出现，再等它出结果；跳转瞬间不能立刻返回 false
                                            // 让页面误弹「验证还没完成」。
                                            snapshotFlow { latestOverlay.value }
                                                .first { it == Overlay.LOGIN }
                                            snapshotFlow {
                                                (latestLoginCommitted.value != committedBefore) to latestOverlay.value
                                            }
                                                .first { (committed, current) -> committed || current != Overlay.LOGIN }
                                                .let { (committed, _) -> committed }
                                        },
                                    )
                                }
                                SecondaryPage.Campus.SCORES -> {
                                    var scoreTerms by remember {
                                        mutableStateOf<List<edu.swun.aci.campus.scores.ScoreTerm>>(emptyList())
                                    }
                                    var selectedTermId by remember { mutableStateOf("") }
                                    LaunchedEffect(scoresOpen, scoresReloadSignal, scoreTermsLoader) {
                                        if (scoreTermsLoader != null) {
                                            val loaded = try {
                                                scoreTermsLoader()
                                            } catch (cancelled: CancellationException) {
                                                throw cancelled
                                            } catch (_: Exception) {
                                                emptyList()
                                            }
                                            if (loaded.isNotEmpty()) {
                                                scoreTerms = loaded
                                                if (selectedTermId.isBlank() || loaded.none { it.id == selectedTermId }) {
                                                    selectedTermId = loaded.first().id
                                                }
                                            }
                                        }
                                    }
                                    // 「出分后提醒我」没有后台轮询：打开成绩页时重查关注的学期，真的出分了才提示并清掉。
                                    LaunchedEffect(scoresOpen, scoreReminderTermId, scoresLoaderAsync) {
                                        if (!scoresOpen || scoreReminderTermId.isBlank() || scoresLoaderAsync == null) {
                                            return@LaunchedEffect
                                        }
                                        val readout = try {
                                            scoresLoaderAsync(scoreReminderTermId)
                                        } catch (cancelled: CancellationException) {
                                            throw cancelled
                                        } catch (_: Exception) {
                                            null
                                        }
                                        val notice = edu.swun.aci.app.ui.campus.scores.ScoreReminderPolicy.notice(
                                            remindedTermId = scoreReminderTermId,
                                            loadedTermId = scoreReminderTermId,
                                            readout = readout,
                                        )
                                        if (notice != null) {
                                            snackbars.show(notice)
                                            actions.onSetScoreReminder("")
                                        }
                                    }
                                    ScoresScreen(
                                        terms = scoreTerms,
                                        selectedTermId = selectedTermId,
                                        load = scoresLoader,
                                        loadAsync = scoresLoaderAsync,
                                        loadCreditsAsync = creditSummaryLoader,
                                        creditTargets = creditTargets,
                                        onSetCreditTarget = onSetCreditTarget,
                                        reloadSignal = scoresReloadSignal,
                                        onSelectTerm = { term -> selectedTermId = term.id },
                                        onAction = { kind ->
                                            when (kind) {
                                                edu.swun.aci.app.ui.campus.scores.ScoresActionKind.VERIFY ->
                                                    actions.onOpenLogin()
                                                edu.swun.aci.app.ui.campus.scores.ScoresActionKind.REFRESH,
                                                edu.swun.aci.app.ui.campus.scores.ScoresActionKind.SYNC,
                                                edu.swun.aci.app.ui.campus.scores.ScoresActionKind.RETRY ->
                                                    scoresReloadSignal++
                                                edu.swun.aci.app.ui.campus.scores.ScoresActionKind.REMIND -> {
                                                    actions.onSetScoreReminder(selectedTermId)
                                                    snackbars.show(
                                                        edu.swun.aci.app.ui.campus.scores.ScoreReminderPolicy.SUBSCRIBED_MESSAGE,
                                                    )
                                                }
                                            }
                                        },
                                        onBack = onBack,
                                    )
                                }
                                SecondaryPage.Campus.EXAMS -> {
                                    var examTerms by remember { mutableStateOf<List<String>>(emptyList()) }
                                    var selectedExamTermId by remember { mutableStateOf("") }
                                    var examState by remember {
                                        mutableStateOf<edu.swun.aci.app.ui.campus.exams.ExamScreenState>(
                                            edu.swun.aci.app.ui.campus.exams.ExamScreenState.Loading,
                                        )
                                    }
                                    var examReloadTick by remember { mutableStateOf(0) }
                                    LaunchedEffect(scoreTermsLoader, state.termBrowser.activeTermId) {
                                        val loaded = if (scoreTermsLoader != null) {
                                            try {
                                                scoreTermsLoader().map { it.id }
                                            } catch (cancelled: CancellationException) {
                                                throw cancelled
                                            } catch (_: Exception) {
                                                emptyList()
                                            }
                                        } else {
                                            emptyList()
                                        }
                                        val active = state.termBrowser.activeTermId.trim()
                                        val merged = buildList {
                                            if (active.isNotEmpty()) add(active)
                                            loaded.forEach { if (it.isNotBlank() && it !in this) add(it) }
                                        }
                                        val filtered = edu.swun.aci.signer.filterTermsByAdmissionYear(
                                            terms = merged,
                                            admissionYear = null,
                                            fallbackUsername = state.username,
                                        )
                                        examTerms = filtered
                                        if (selectedExamTermId.isBlank() || selectedExamTermId !in filtered) {
                                            selectedExamTermId = filtered.firstOrNull().orEmpty()
                                        }
                                    }
                                    LaunchedEffect(selectedExamTermId, examReloadTick, examsLoader) {
                                        val termId = selectedExamTermId
                                        if (termId.isBlank()) {
                                            examState = edu.swun.aci.app.ui.campus.exams.ExamScreenState.Loaded(
                                                edu.swun.aci.campus.exams.ExamFetch.NoData,
                                            )
                                            return@LaunchedEffect
                                        }
                                        examState = edu.swun.aci.app.ui.campus.exams.ExamScreenState.Loading
                                        val loader = examsLoader
                                        examState = edu.swun.aci.app.ui.campus.exams.ExamScreenState.Loaded(
                                            if (loader != null) {
                                                try {
                                                    loader(termId)
                                                } catch (cancelled: CancellationException) {
                                                    throw cancelled
                                                } catch (e: Exception) {
                                                    edu.swun.aci.campus.exams.ExamFetch.TransportFailed(
                                                        e.message ?: "获取考试安排失败",
                                                    )
                                                }
                                            } else {
                                                edu.swun.aci.campus.exams.ExamFetch.NoData
                                            },
                                        )
                                    }
                                    edu.swun.aci.app.ui.campus.exams.ExamScheduleScreen(
                                        terms = examTerms,
                                        selectedTermId = selectedExamTermId,
                                        state = examState,
                                        onSelectTerm = { selectedExamTermId = it },
                                        onRetry = { examReloadTick++ },
                                        onBack = onBack,
                                    )
                                }
                                SecondaryPage.Campus.ECARD ->
                                    if (ecardFacePickerOpen) {
                                        edu.swun.aci.app.ui.campus.ecard.EcardFacePickerScreen(
                                            selectedFace = ecardSelectedFace,
                                            customFaceBitmap = ecardCustomFaceBitmap,
                                            onSelectFace = { ecardSelectedFace = it },
                                            onBack = { ecardFacePickerOpen = false },
                                        )
                                    } else {
                                        edu.swun.aci.app.ui.campus.ecard.EcardScreen(
                                            state = ecardState,
                                            paymentCodeState = ecardPaymentCodeState,
                                            paymentCodeFlipped = ecardPaymentCodeFlipped,
                                            onPaymentCodeFlippedChange = { ecardPaymentCodeFlipped = it },
                                            selectedFace = ecardSelectedFace,
                                            customFaceBitmap = ecardCustomFaceBitmap,
                                            onOpenFacePicker = { ecardFacePickerOpen = true },
                                            onRefresh = onRefreshEcard,
                                            onRefreshPaymentCode = onRefreshEcardPaymentCode,
                                            onTickPaymentCode = onTickEcardPaymentCode,
                                            onCheckPaymentCodeResume = onCheckEcardPaymentCodeResume,
                                            onBack = onBack,
                                        )
                                    }
                                SecondaryPage.Campus.CALENDAR -> CalendarScreen(
                                    today = java.time.LocalDate.now(),
                                    build = calendarBuild,
                                    buildAsync = calendarBuildAsync,
                                    reloadSignal = calendarReloadSignal,
                                    onBack = onBack,
                                    onGoToSchedule = { target ->
                                        onBack()
                                        actions.onWeekChange(target.week)
                                        actions.onSelectTab(MainTab.SCHEDULE)
                                    },
                                    onAction = { kind ->
                                        when (kind) {
                                            edu.swun.aci.app.ui.campus.calendar.CalendarActionKind.VERIFY ->
                                                actions.onOpenLogin()
                                            edu.swun.aci.app.ui.campus.calendar.CalendarActionKind.REFRESH,
                                            edu.swun.aci.app.ui.campus.calendar.CalendarActionKind.SYNC,
                                            edu.swun.aci.app.ui.campus.calendar.CalendarActionKind.RETRY ->
                                                calendarReloadSignal++
                                        }
                                    },
                                )
                            }
                        }
                    }
                }
                // 一卡通选卡面页 / 付款码翻面时，系统返回手势只回到上一状态，不退出一卡通页。
                // 放在 SecondaryPageHost 之后，保证在 LIFO 返回分发里优先于二级页出栈。
                if (state.loggedIn && ecardOpen && ecardFacePickerOpen) {
                    BackHandler(enabled = true) {
                        ecardFacePickerOpen = false
                    }
                } else if (state.loggedIn && ecardOpen && ecardPaymentCodeFlipped) {
                    BackHandler(enabled = true) {
                        ecardPaymentCodeFlipped = false
                    }
                }

                // 快递驿站：只有 debuggable 包才会打开；全屏盖住底栏。
                // 返回键优先关掉内层官方身份码页，再关整页；销毁 WebView 由页面自身负责。
                if (pickupCodeOpen && pickupCodeEntryVisible) {
                    BackHandler {
                        when {
                            pickupZoomOpen -> pickupZoomOpen = false
                            pickupOfficialOpen -> pickupOfficialOpen = false
                            else -> pickupCodeOpen = false
                        }
                    }
                    if (pickupOfficialOpen) {
                        PickupCodeScreen(onBack = { pickupOfficialOpen = false })
                    } else {
                        PickupHubScreen(
                            onBack = {
                                pickupOfficialOpen = false
                                pickupZoomOpen = false
                                pickupCodeOpen = false
                                pendingPickupShare = null
                            },
                            onOpenOfficial = {
                                pickupZoomOpen = false
                                pickupOfficialOpen = true
                            },
                            sharedText = pendingPickupShare,
                            onSharedTextConsumed = { pendingPickupShare = null },
                            zoomOpen = pickupZoomOpen,
                            onOpenZoom = { pickupZoomOpen = true },
                            onCloseZoom = { pickupZoomOpen = false },
                        )
                    }
                }
            }

            // 登录 / 首次引导由根部这一份宿主按全屏页承载，进出动效与返回键统一。
            FullScreenPresenter(
                popups = popups,
                spec = fullScreen,
                close = actions::onCloseOverlay,
                returnFocus = accountEntryFocus,
            ) { active ->
                when (active) {
                    is FullScreenSpec.Onboard -> OnboardScreen(
                        onBack = if (active.canClose) actions::onCloseOverlay else null,
                        onLogin = if (active.canClose) actions::onOpenLogin else actions::onAcceptOnboard,
                        alreadyLoggedIn = state.loggedIn,
                    )
                    is FullScreenSpec.Login -> LoginEntryLayer(
                        state = state,
                        actions = actions,
                        onBack = if (active.canClose) actions::onCloseOverlay else null,
                        reveal = reveal,
                        onLogoBounds = { loginLogoBounds = it },
                    )
                }
            }
            // 宿主挂在 App 根部，所有页面共用同一个模态入口与同一套遮罩 / 焦点 / 排队。
            // 冷启动揭幕期间全屏页直接落位：登录页的 Logo 位要先量准，再交给飞行图标。
            AppPopupHost(popups, animateFullScreenEnter = !splashVisible)
            // 冷启动盖在登录页之上，直到 Logo 飞完、揭幕结束；必须晚于宿主绘制。
            if (splashVisible) {
                BackHandler(enabled = true) {}
                ColdStartLayer(
                    targetAt = {
                        ColdStartPolicy.route(
                            onboarded = state.onboarded,
                            admitsHome = state.loggedIn,
                        )
                    },
                    loginLogoAt = { loginLogoBounds },
                    onLoginRevealed = { handoffActive = true },
                    onFinished = { splashVisible = false },
                )
            }
            // 轻提示不抢模态；弹窗是独立窗口，始终盖在它上面。
            SnackbarHost(snackbars)
        }
    }
}

@Composable
private fun LoginEntryLayer(
    state: AppUiState,
    actions: AppActions,
    onBack: (() -> Unit)?,
    reveal: LoginReveal,
    onLogoBounds: (Rect) -> Unit,
) {
    LoginEntryScreen(
        initialUsername = state.username,
        errorMessage = state.loginError,
        submitting = state.syncing,
        onSubmit = actions::onSubmitLogin,
        onOpenJwc = actions::onOpenJwc,
        failureKind = state.loginFailureKind,
        failureTitle = state.loginFailureTitle,
        failureHint = state.loginFailureHint,
        busyLabel = state.loginPhase,
        onBack = onBack,
        reveal = reveal,
        onLogoBounds = onLogoBounds,
    )
}

enum class Overlay { NONE, ONBOARD, LOGIN }

/**
 * 全屏页当前该承载什么。
 *
 * 登录与首次引导是同一个全屏页变体的两个消费者，差别只在「能不能退出」：
 * 首登引导和未登录时的登录页必须走完，已登录后从「我的」或深链重开的
 * 引导 / 登录页可以关。纯数据 + 纯函数，JVM 单测直接断言。
 */
internal sealed interface FullScreenSpec {
    val objectId: String
    val title: String
    val canClose: Boolean
    val busy: Boolean

    data class Onboard(override val canClose: Boolean) : FullScreenSpec {
        override val objectId: String = "full-screen:onboard"
        override val title: String = "使用须知"
        override val busy: Boolean = false
    }

    data class Login(
        override val canClose: Boolean,
        override val busy: Boolean,
    ) : FullScreenSpec {
        override val objectId: String = "full-screen:login"
        override val title: String = "登录"
    }
}

internal object FullScreenPlanner {

    fun plan(
        onboarded: Boolean,
        loggedIn: Boolean,
        overlay: Overlay,
        syncing: Boolean,
    ): FullScreenSpec? = when {
        // 首登必须走完引导：没有退路，也不让登录页把它顶掉。
        !onboarded && overlay == Overlay.NONE -> FullScreenSpec.Onboard(canClose = false)
        // 还没验证登录：登录页就是当前页面，返回键不退出。
        !loggedIn -> FullScreenSpec.Login(canClose = false, busy = syncing)
        // 已登录后从「我的」或深链重开的引导页 / 登录页：可以关闭。
        overlay == Overlay.ONBOARD -> FullScreenSpec.Onboard(canClose = true)
        overlay == Overlay.LOGIN -> FullScreenSpec.Login(canClose = true, busy = syncing)
        else -> null
    }
}

/**
 * 把「当前该有哪个全屏页」同步给根部控制器。
 *
 * 这个 composable 不画东西：真正的渲染在 [PopupHost] 里。切换登录 / 引导时先关旧的、
 * 再开新的，宿主会按统一动效先把旧页退场，再让新页进场。内容槽通过
 * `rememberUpdatedState` 拿最新状态，避免登录页在 form 输入时拿着首帧的旧回调。
 */
@Composable
private fun FullScreenPresenter(
    popups: PopupController,
    spec: FullScreenSpec?,
    close: () -> Unit,
    returnFocus: FocusRequester,
    content: @Composable (FullScreenSpec) -> Unit,
) {
    val latestClose = rememberUpdatedState(close)
    val latestContent = rememberUpdatedState(content)
    var shown by remember { mutableStateOf<FullScreenSpec?>(null) }

    LaunchedEffect(spec) {
        val next = spec
        val previous = shown
        if (next == null) {
            if (previous != null) popups.dismiss(previous.objectId)
            shown = null
            return@LaunchedEffect
        }
        if (previous != null && previous.objectId != next.objectId) {
            popups.dismiss(previous.objectId)
        }
        popups.show(
            FullScreenRequest(
                objectId = next.objectId,
                title = next.title,
                content = { latestContent.value(next) },
                onClose = if (next.canClose) latestClose.value else null,
                busy = next.busy,
                // 关闭后焦点回到「我的 · 教务账号」；首登 / 未登录时背后没有这一行，
                // 请求失败会被宿主的 runCatching 吞掉。
                trigger = if (next.canClose && next is FullScreenSpec.Login) {
                    PopupTrigger(returnFocus = returnFocus)
                } else {
                    null
                },
            ),
        )
        shown = next
    }
}

/** 顶缘、底缘各一道内高光。静态底栏与药丸共用，颜色由 [AppColors.Glass] 给。 */
private fun DrawScope.drawInsetHighlight(bandPx: Float, top: Color, bottom: Color) {
    val h = size.height
    drawRect(
        Brush.verticalGradient(
            listOf(top, Color.Transparent),
            startY = 0f,
            endY = bandPx,
        ),
        size = Size(size.width, bandPx),
    )
    drawRect(
        Brush.verticalGradient(
            listOf(Color.Transparent, bottom),
            startY = h - bandPx,
            endY = h,
        ),
        topLeft = Offset(0f, h - bandPx),
        size = Size(size.width, bandPx),
    )
}

/**
 * 液态玻璃药丸底栏，逐项照原型 `.pillnav`（`index.html` L366–402）与
 * `gnavPaint / gnavTick`（L2668–2703）：
 *
 *  - `.gbar` 玻璃底板：白 42% + 白 55% 描边 + 外投影 `0 10 28 -14 / 10%`，
 *    顶缘 1px 白 95%、底缘 1px 白 55% 的**内高光**（不是四条边一样粗的描边）；
 *  - `.gveil`：左右方向的白色渐变（0 → 14% 在 12% → 14% 在 88% → 0）；
 *  - `.gglint`：顶部 2px 白 15%→0 的高光，左右各留 16；
 *  - `.ghl`：跟着药丸中心走的椭圆高光（140×56，白 22%→0），透明度 = 按压度；
 *  - `.gpill`：**白 5%** + 白 60% 描边 + 上下内高光 —— 几乎是透明的玻璃片，
 *    选中感来自 tint 层与描边，不是一整块白；
 *  - 物理：弹簧刚度 320 / 阻尼 28（ζ≈0.78），按压每帧逼近 25%；
 *  - 形变：`sq=clamp(vel·0.075)`、`sx=(1+0.08p)/(1-sq)`、
 *    `sy=(1+0.08p)(1-clamp(vel·0.025))`，**药丸与 tint 一起被挤压**，整条再放大 `1+0.015p`。
 *
 * API 33+ 的底板和药丸走 [glassRenderMode] 的实时折射；API 26–32 退回下面这套静态白玻璃。
 */
@Composable
internal fun BottomBar(
    selected: MainTab,
    onSelect: (MainTab) -> Unit,
    backdrop: Backdrop,
    modifier: Modifier = Modifier,
) {
    val nav = remember { PillNavState(selected.ordinal.toFloat()) }
    // 系统「移除 / 减弱动画」开启时：胶囊底块直接切到新位置，不跑弹簧（Spec #41）。
    val reducedMotion = rememberReducedMotion()
    val density = LocalDensity.current
    val glass = AppColors.Glass
    val liquid = glassRenderMode(Build.VERSION.SDK_INT) == GlassRenderMode.LIQUID
    val barBackdrop = rememberLayerBackdrop()
    val pillBackdrop = rememberCombinedBackdrop(backdrop, barBackdrop)

    val currentSelected by rememberUpdatedState(selected)
    val currentOnSelect by rememberUpdatedState(onSelect)
    val currentReducedMotion by rememberUpdatedState(reducedMotion)
    // 外部切页（首页点「全部」、返回键等）或当前态漂移时也要把药丸拉回合法整数位
    LaunchedEffect(selected) {
        val want = selected.ordinal.toFloat()
        if (nav.target != want || nav.drag || kotlin.math.abs(nav.v - want) > NavMotionTokens.PillSettlePosition) {
            nav.releaseTo(want)
            if (reducedMotion) nav.jumpTo(want)
        }
    }
    // 一次 kick 跑一段 60fps 物理，静止后自己停，不常驻 rAF
    LaunchedEffect(nav.kick) { runPillFrames(nav) }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp)
            .padding(bottom = 10.dp)
            .height(64.dp),
    ) {
        BoxWithConstraints(Modifier.fillMaxSize()) {
            val tabW = (maxWidth - 8.dp) / 3
            val tabPx = with(density) { tabW.toPx() }
            val barPx = with(density) { maxWidth.toPx() }
            val shape = RoundedCornerShape(999.dp)
            val insetTop = with(density) { 1.dp.toPx() }
            val pillH = with(density) { 56.dp.toPx() }
            val pillTop = with(density) { 4.dp.toPx() }
            val v = nav.v
            val press = nav.press

            // .gwrap：整条按press微放大
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val k = 1f + 0.015f * press
                        scaleX = k
                        scaleY = k
                    },
            ) {
                // .gbar 玻璃底板
                if (liquid) {
                    // API 33+：实时 blur + vibrancy + SDF 折射。白遮罩只提亮，不盖死底下的结构。
                    Box(
                        Modifier
                            .fillMaxSize()
                            .layerBackdrop(barBackdrop)
                            .liquidGlassSurface(
                                backdrop = backdrop,
                                elevation = GlassElevation.Chrome,
                                chromatic = true,
                                edgeColor = glass.liquidEdge,
                                onSurface = {
                                    drawRect(
                                        Brush.horizontalGradient(
                                            0f to Color.Transparent,
                                            0.12f to glass.liquidVeil,
                                            0.88f to glass.liquidVeil,
                                            1f to Color.Transparent,
                                        ),
                                    )
                                    drawRect(
                                        Brush.verticalGradient(
                                            listOf(glass.liquidGlint, Color.Transparent),
                                            startY = 0f,
                                            endY = 2.dp.toPx(),
                                        ),
                                        size = Size(size.width, 2.dp.toPx()),
                                    )
                                },
                            ),
                    )
                } else {
                    // API 26–32：没有 RuntimeShader，退回静态白玻璃。
                    Box(
                        Modifier
                            .fillMaxSize()
                            .shadow(
                                elevation = 10.dp,
                                shape = shape,
                                clip = false,
                                ambientColor = Color.Transparent,
                                spotColor = glass.barShadow,
                            )
                            .clip(shape)
                            .background(glass.barFill)
                            .border(1.dp, glass.barEdge, shape)
                            .drawBehind {
                                drawInsetHighlight(
                                    insetTop,
                                    top = glass.barInsetTop,
                                    bottom = glass.barInsetBottom,
                                )
                            },
                    ) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .clip(shape)
                                .background(
                                    Brush.horizontalGradient(
                                        0f to Color.Transparent,
                                        0.12f to glass.barVeil,
                                        0.88f to glass.barVeil,
                                        1f to Color.Transparent,
                                    ),
                                ),
                        )
                        Box(
                            Modifier
                                .align(Alignment.TopCenter)
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp)
                                .height(2.dp)
                                .background(
                                    Brush.verticalGradient(
                                        listOf(glass.barGlint, Color.Transparent),
                                    ),
                                ),
                        )
                    }
                }

                // .ghl 跟随药丸的按压高光
                Canvas(Modifier.fillMaxSize()) {
                    if (press > 0.01f) {
                        val cx = 4.dp.toPx() + v * tabPx + tabPx / 2f
                        val cy = 32.dp.toPx()
                        val r = 140.dp.toPx()
                        withTransform({ scale(1f, 56f / 140f, pivot = Offset(cx, cy)) }) {
                            drawCircle(
                                brush = Brush.radialGradient(
                                    colorStops = arrayOf(
                                        0f to glass.pressHighlight,
                                        0.7f to Color.Transparent,
                                        1f to Color.Transparent,
                                    ),
                                    center = Offset(cx, cy),
                                    radius = r,
                                ),
                                radius = r,
                                center = Offset(cx, cy),
                                // 色板里是高光的满档透明度，按压度在这里乘上去；
                                // 对半透明色再 `.copy(alpha)` 会覆盖原透明度，被守门拦。
                                alpha = press,
                            )
                        }
                    }
                }

                // 底层：三格全灰
                NavRow(
                    modifier = Modifier.fillMaxSize().padding(4.dp),
                    tint = false,
                    onPressChange = { pressed ->
                        nav.pressTarget = if (pressed) 1f else 0f
                        nav.kick++
                    },
                    onSelect = { tab ->
                        val want = tab.ordinal.toFloat()
                        if (nav.drag || nav.target != want || kotlin.math.abs(nav.v - want) > NavMotionTokens.PillSettlePosition) {
                            nav.releaseTo(want)
                            if (currentReducedMotion) nav.jumpTo(want)
                        }
                        currentOnSelect(tab)
                    },
                )

                // 药丸本体
                Box(
                    Modifier
                        // 水平位置放进布局偏移，drawBackdrop 才能按药丸真实坐标取样。
                        // graphicsLayer 的 translationX 只改绘制，取样仍停在第 0 格。
                        .offset {
                            IntOffset(
                                x = (4.dp.toPx() + nav.v * tabPx).roundToInt(),
                                y = 4.dp.roundToPx(),
                            )
                        }
                        .width(tabW)
                        .height(56.dp)
                        .graphicsLayer {
                            val seg = nav.vel / 60f
                            val sq = (seg * 0.075f).coerceIn(-0.2f, 0.2f)
                            scaleX = (1f + 0.08f * nav.press) / (1f - sq)
                            scaleY = (1f + 0.08f * nav.press) *
                                (1f - (seg * 0.025f).coerceIn(-0.2f, 0.2f))
                        }
                        .then(
                            if (liquid) {
                                Modifier
                                    .drawBackdrop(
                                        backdrop = pillBackdrop,
                                        shape = { Capsule() },
                                        effects = {
                                            blur(2.dp.toPx())
                                            val lensPx = 8.dp.toPx() + 16.dp.toPx() * nav.press
                                            lens(lensPx, lensPx * 1.25f, chromaticAberration = true)
                                        },
                                        highlight = { Highlight.Default.copy(alpha = 0.35f + 0.45f * nav.press) },
                                        shadow = { Shadow(alpha = 0.12f) },
                                        onDrawSurface = {
                                            drawRect(glass.liquidPillFill)
                                            drawInsetHighlight(
                                                insetTop,
                                                top = glass.pillInsetTop,
                                                bottom = glass.pillInsetBottom,
                                            )
                                        },
                                    )
                                    .border(1.dp, glass.liquidPillEdge, shape)
                            } else {
                                Modifier
                                    .shadow(
                                        elevation = 6.dp,
                                        shape = shape,
                                        clip = false,
                                        ambientColor = Color.Transparent,
                                        spotColor = glass.pillShadow,
                                    )
                                    .clip(shape)
                                    .background(
                                        Brush.verticalGradient(
                                            listOf(
                                                glass.pillFillTop,
                                                glass.pillFillBottom,
                                            ),
                                        ),
                                    )
                                    .border(1.dp, glass.pillEdge, shape)
                                    .drawBehind {
                                        drawInsetHighlight(
                                            insetTop,
                                            top = glass.pillInsetTop,
                                            bottom = glass.pillInsetBottom,
                                        )
                                    }
                            },
                        )
                        .pointerInput(tabPx) {
                            try {
                                detectHorizontalDragGestures(
                                    onDragStart = {
                                        nav.pressTarget = 1f
                                        nav.grab(nav.v)
                                        nav.kick++
                                    },
                                    onHorizontalDrag = { change, dragAmount ->
                                        change.consume()
                                        val next = (nav.v + dragAmount / tabPx).coerceIn(0f, 2f)
                                        nav.dragTo(next, dragAmount / tabPx * 60f)
                                    },
                                    onDragEnd = {
                                        val idx = nav.v.roundToInt().coerceIn(0, 2)
                                        val target = idx.toFloat()
                                        nav.releaseTo(target)
                                        if (currentReducedMotion) nav.jumpTo(target)
                                        currentOnSelect(MainTab.entries[idx])
                                    },
                                    onDragCancel = {
                                        val target = currentSelected.ordinal.toFloat()
                                        nav.releaseTo(target)
                                        if (currentReducedMotion) nav.jumpTo(target)
                                    },
                                )
                            } finally {
                                // 手势协程被取消（重组、多指中断、移出等）时，无条件复位拖拽态并吸附回当前 Tab
                                if (nav.drag) {
                                    val target = currentSelected.ordinal.toFloat()
                                    nav.releaseTo(target)
                                    if (currentReducedMotion) nav.jumpTo(target)
                                }
                            }
                        },
                )

                // 上层 tint：同一份内容，被药丸的圆角矩形裁出来再叠药丸的形变
                Box(
                    Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            // 原型 transform-origin: (药丸中心, 32px)，缩放跟着药丸走
                            val cx = 4.dp.toPx() + nav.v * tabPx + tabPx / 2f
                            transformOrigin = TransformOrigin(cx / barPx, 0.5f)
                            val seg = nav.vel / 60f
                            val sq = (seg * 0.075f).coerceIn(-0.2f, 0.2f)
                            scaleX = (1f + 0.08f * nav.press) / (1f - sq)
                            scaleY = (1f + 0.08f * nav.press) *
                                (1f - (seg * 0.025f).coerceIn(-0.2f, 0.2f))
                        }
                        .drawWithContent {
                            val left = 4.dp.toPx() + nav.v * tabPx
                            val path = Path().apply {
                                addRoundRect(
                                    RoundRect(
                                        rect = Rect(left, pillTop, left + tabPx, pillTop + pillH),
                                        cornerRadius = CornerRadius(28.dp.toPx()),
                                    ),
                                )
                            }
                            clipPath(path) { this@drawWithContent.drawContent() }
                        },
                ) {
                    // 这一层只上色，不接手势，否则会把药丸的拖拽吃掉
                    NavRow(Modifier.fillMaxSize().padding(4.dp), tint = true, clickable = false, onSelect = onSelect)
                }
            }
        }
    }
}

/**
 * 药丸的物理状态：值与原型 `GNAV` 对齐（v / target / vel / press），
 * 水平位置读在 `offset` 里，布局坐标跟着药丸走；缩放读在 `graphicsLayer`，裁切读在 `drawWithContent`。
 */
internal class PillNavState(initial: Float) {
    /** 低过冲弹簧的唯一参数来源：[NavMotionTokens]（Spec #41）。 */
    private val spring = PillSpring(initial)
    var v by mutableFloatStateOf(initial)
    /** 档/秒。 */
    var vel by mutableFloatStateOf(0f)
    var press by mutableFloatStateOf(0f)
    var pressTarget by mutableFloatStateOf(0f)
    /** 拖拽态唯一事实来源：[PillSpring.dragging]，避免两份布尔值不同步。 */
    val drag: Boolean get() = spring.dragging

    /** 每次自增就重开一段物理帧循环（静止后循环会自己退出）。 */
    var kick by mutableIntStateOf(0)

    val target: Float get() = spring.target

    /** 目标可随时改写：保留脚下位置与速度，快切无缝打断；若仍在拖拽态则同时释放。 */
    fun to(value: Float) {
        spring.release(value)
        kick++
    }

    /** 释放拖拽并回弹到指定目标档位，同时复位按压高光。 */
    fun releaseTo(value: Float) {
        pressTarget = 0f
        spring.release(value)
        kick++
    }

    /** 减弱动画：直接落到目标，不播任何弹簧帧。 */
    fun jumpTo(value: Float) {
        pressTarget = 0f
        spring.release(value)
        spring.snap()
        v = spring.position
        vel = 0f
    }

    fun grab(position: Float) {
        spring.grab(position)
        spring.dragTo(position, vel)
        v = position
    }

    fun dragTo(position: Float, velocityPerSecond: Float) {
        spring.dragTo(position, velocityPerSecond)
        v = position
        vel = velocityPerSecond
    }

    /** 一帧：低过冲弹簧 + 按压缓动（原型 `s.press += (pressT-press)*.25` 是 60fps 口径）。 */
    fun step(dt: Float) {
        spring.step(dt)
        if (!drag) {
            v = spring.position
            vel = spring.velocity
        }
        val k = 1f - Math.pow(0.75, (dt * 60f).toDouble()).toFloat()
        press += (pressTarget - press) * k
    }

    fun settled(): Boolean =
        !drag &&
            spring.settled() &&
            kotlin.math.abs(pressTarget - press) < 1e-3f

    fun snap() {
        spring.snap()
        v = spring.position
        vel = 0f
        press = pressTarget
    }
}

/** 跑到静止为止；`withFrameNanos` 保证与屏幕刷新同拍。 */
private suspend fun runPillFrames(nav: PillNavState) {
    var last = 0L
    while (true) {
        val done = androidx.compose.runtime.withFrameNanos { now ->
            val dt = if (last == 0L) 1f / 60f
            else ((now - last) / 1_000_000_000f).coerceIn(1f / 240f, 0.05f)
            last = now
            nav.step(dt)
            nav.settled()
        }
        if (done) {
            nav.snap()
            break
        }
    }
}

/** 三个 tab 的一行；[tint] = true 时整行画成品牌蓝（会被上层裁切，只留药丸底下那段）。 */
@Composable
private fun NavRow(
    modifier: Modifier,
    tint: Boolean,
    clickable: Boolean = true,
    onPressChange: ((Boolean) -> Unit)? = null,
    onSelect: (MainTab) -> Unit,
) {
    Row(modifier) {
        MainTab.entries.forEach { t ->
            val interaction = remember { MutableInteractionSource() }
            // 原型 `pointerdown` 挂在整条 nav 上：点格子也会让整条微微放大 + 高光升起，
            // 不只是拖药丸才有反馈。
            if (onPressChange != null) {
                val pressed by interaction.collectIsPressedAsState()
                LaunchedEffect(pressed) { onPressChange(pressed) }
            }
            Box(
                Modifier
                    .weight(1f)
                    .fillMaxSize()
                    .then(
                        if (clickable) {
                            Modifier.clickable(
                                interactionSource = interaction,
                                indication = null,
                            ) { onSelect(t) }
                        } else Modifier,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    NavIcon(t, tint)
                    Spacer(Modifier.width(4.dp))
                    Text(
                        t.label,
                        color = if (tint) AppColors.NavActive else AppColors.NavIdle,
                        fontSize = 12.sp,
                        fontWeight = if (tint) FontWeight.SemiBold else FontWeight.Medium,
                    )
                }
            }
        }
    }
}

/**
 * 根部唯一的弹窗宿主入口。
 *
 * 三页壳（[AppRoot]）与先锋验收面板是两个互斥的根：同一时刻只会有一个在树上。
 * 两者都必须有宿主，否则各自打开的弹窗请求会停在队列里；但宿主实现只能有这一处，
 * 免得「一次只开一张」「关闭后焦点回归」按壳分叉。先锋面板因此也经由这里挂载，
 * 而不是在自己的页面里再写一遍 `PopupHost`。
 */
@Composable
internal fun AppPopupHost(
    controller: PopupController,
    animateFullScreenEnter: Boolean = true,
) {
    PopupHost(controller, animateFullScreenEnter = animateFullScreenEnter)
}

@Composable
private fun NavIcon(tab: MainTab, active: Boolean) {
    val color = if (active) AppColors.NavActive else AppColors.NavIdle
    Canvas(Modifier.size(21.dp)) {
        val k = size.width / 24f
        val sw = 1.7.dp.toPx() / k
        val stroke = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
        withTransform({ scale(k, k, pivot = Offset.Zero) }) {
            drawPath(NavIconPaths.of(tab), color = color, style = stroke)
        }
    }
}

/**
 * 三个图标：路径数据逐字取自原型底栏的 inline `<svg>`（`index.html` L1119–1138），
 * 24 单位画布缩到 21dp、描边 1.7 —— 之前手搓的多边形，圆角与断口都跟原型差一截。
 */
private object NavIconPaths {
    private val cache = mutableMapOf<MainTab, Path>()

    fun of(tab: MainTab): Path = cache.getOrPut(tab) {
        PathParser.createPathFromPathData(
            when (tab) {
                // 房子：屋顶一条折线 + 带 1.7 圆角的墙体 + 门
                MainTab.HOME -> "M3.7 10.6L12 4l8.3 6.6" +
                    "M5.8 9.3v9.5a1.7 1.7 0 0 0 1.7 1.7h9a1.7 1.7 0 0 0 1.7-1.7V9.3" +
                    "M9.9 20.5v-5.4h4.2v5.4"
                // 日历：rx 3.4 的圆角矩形 + 表头横线 + 两根挂钩
                MainTab.SCHEDULE -> "M6.8 5h10.4a3.4 3.4 0 0 1 3.4 3.4v8.8a3.4 3.4 0 0 1-3.4 3.4H6.8" +
                    "a3.4 3.4 0 0 1-3.4-3.4V8.4A3.4 3.4 0 0 1 6.8 5Z" +
                    "M3.4 9.9h17.2M8.2 2.9v3.7M15.8 2.9v3.7"
                // 人像：头 r3.7 + 肩线
                MainTab.ME -> "M8.3 8.2a3.7 3.7 0 1 0 7.4 0a3.7 3.7 0 1 0-7.4 0" +
                    "M4.8 20.6c0-4 3.2-6.3 7.2-6.3s7.2 2.3 7.2 6.3"
            },
        )!!.asComposePath()
    }
}
