package edu.swun.aci.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.datastore.core.CorruptionException
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import edu.swun.aci.app.cred.CredentialVault
import edu.swun.aci.app.data.AcceptanceLog
import edu.swun.aci.app.data.AppStateStoreProvider
import edu.swun.aci.app.data.DataStoreStateStore
import edu.swun.aci.app.data.DebugIntentCommand
import edu.swun.aci.app.data.DebugIntentCommands
import edu.swun.aci.app.data.DebugScheduleSeed
import edu.swun.aci.app.data.DebugSignFailureInjection
import edu.swun.aci.app.notify.AppForegroundState
import edu.swun.aci.app.notify.NotificationDeepLinks
import edu.swun.aci.app.notify.NotificationHelper
import edu.swun.aci.app.notify.SignFailureNotificationCenter
import edu.swun.aci.app.probe.DutyInput
import edu.swun.aci.app.probe.DutyRemediationAction
import edu.swun.aci.app.probe.DutyStatus
import edu.swun.aci.app.probe.DutyStatusEngine
import edu.swun.aci.app.probe.ForegroundEntryAction
import edu.swun.aci.app.probe.ProbeForegroundService
import edu.swun.aci.app.probe.ProbeScheduler
import edu.swun.aci.app.probe.RuntimeLedgerRecorder
import edu.swun.aci.app.probe.RuntimeNotifications
import edu.swun.aci.app.probe.ScheduleAlarmPlanner
import edu.swun.aci.app.probe.SemesterCacheExpiryNotice
import edu.swun.aci.app.probe.SemesterFallbackSource
import edu.swun.aci.app.probe.ServiceRuntimeLogic
import edu.swun.aci.app.widget.WidgetClicks
import edu.swun.aci.app.widget.WidgetRefreshSignals
import edu.swun.aci.app.widget.WidgetUpdater
import edu.swun.aci.app.ui.PermissionAction
import edu.swun.aci.app.ui.PioneerTab
import edu.swun.aci.app.ui.ValidationOutcome
import edu.swun.aci.app.ui.actionLabel
import androidx.compose.ui.graphics.toArgb
import edu.swun.aci.app.ui.applyConfigEdit
import androidx.lifecycle.lifecycleScope
import edu.swun.aci.app.update.HttpUpdateManifestPort
import edu.swun.aci.app.update.InAppApkUpdater
import edu.swun.aci.app.update.InAppUpdateState
import edu.swun.aci.app.update.UiPreferencesUpdateCheckStore
import edu.swun.aci.app.update.UpdateChecker
import edu.swun.aci.app.update.UpdateManifest
import edu.swun.aci.app.ui.permissionCard
import edu.swun.aci.app.ui.app.AboutSubContent
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.AppThemeHost
import edu.swun.aci.app.ui.app.Appearance
import edu.swun.aci.app.ui.app.AppearanceSubContent
import edu.swun.aci.app.ui.app.pickup.PickupCodePolicy
import edu.swun.aci.app.ui.app.pickup.SharedTextDecision
import edu.swun.aci.app.ui.app.Palettes
import edu.swun.aci.app.ui.app.ResolvedAppearance
import edu.swun.aci.app.ui.app.resolveAppearance
import edu.swun.aci.app.ui.app.resolveSystemDark
import edu.swun.aci.app.ui.app.popup.DialogRequest
import edu.swun.aci.app.ui.app.popup.PopupController
import edu.swun.aci.app.ui.app.popup.SnackbarController
import edu.swun.aci.app.ui.app.popup.SnackbarHost
import edu.swun.aci.app.ui.app.BuildingLocationSubContent
import edu.swun.aci.app.ui.app.guide.GuideNavigator
import edu.swun.aci.app.ui.app.guide.GuideStep
import edu.swun.aci.app.ui.app.guide.guideAnchor
import edu.swun.aci.app.ui.app.LogPageState
import edu.swun.aci.app.ui.app.LogTimelineProjection
import edu.swun.aci.app.ui.app.MeSub
import edu.swun.aci.app.ui.app.AccountStatusFacts
import edu.swun.aci.app.ui.app.AccountStatusProjector
import edu.swun.aci.app.ui.app.AutoGuardConfigEditor
import edu.swun.aci.app.ui.app.AutoGuardProjector
import edu.swun.aci.app.ui.app.AutoGuardRhythm
import edu.swun.aci.app.ui.app.AutoGuardSwitch
import edu.swun.aci.app.ui.app.MeValueTone
import edu.swun.aci.app.ui.app.popup.PopupActionStyle
import edu.swun.aci.app.clockin.AndroidClockInNotifier
import edu.swun.aci.app.clockin.LateCheckInAlarmPlanner
import edu.swun.aci.app.clockin.LateCheckInRuntime
import edu.swun.aci.app.ui.campus.bus.BusBoardLoaders
import edu.swun.aci.app.ui.campus.bus.CampusBusScreen
import edu.swun.aci.app.ui.app.SignFailureProjector
import edu.swun.aci.app.ui.app.SubButton
import edu.swun.aci.app.ui.app.SubCard
import edu.swun.aci.app.ui.app.SubBadgeArrow
import edu.swun.aci.app.ui.app.SubChevron
import edu.swun.aci.app.ui.app.SubGap
import edu.swun.aci.app.ui.app.SubInfoRow
import edu.swun.aci.app.ui.app.SubInputRow
import edu.swun.aci.app.ui.app.SubSectionAction
import edu.swun.aci.app.ui.app.SubNote
import edu.swun.aci.app.ui.app.SubPickRow
import edu.swun.aci.app.ui.app.SubRow
import edu.swun.aci.app.ui.app.SubSection
import edu.swun.aci.app.ui.app.SubSwitchRow
import edu.swun.aci.app.ui.app.SubValueArrow
import edu.swun.aci.app.ui.app.SignFailureReportContext
import edu.swun.aci.app.ui.app.CampusMapSheet
import edu.swun.aci.app.ui.bindingGranularityNote
import edu.swun.aci.app.ui.courseRoomPresentation
import edu.swun.aci.app.ui.debugRoomLabel
import edu.swun.aci.app.ui.mapPickerInitial
import edu.swun.aci.app.ui.projectBuildingLocationPage
import edu.swun.aci.app.ui.roomConfirmRows
import edu.swun.aci.app.ui.roomConfirmStatusLabel
import edu.swun.aci.app.ui.roomConfirmSummary
import edu.swun.aci.app.ui.app.buildLogTimeline
import edu.swun.aci.app.ui.buildDutyStatusCard
import edu.swun.aci.app.ui.NotifyScreen
import edu.swun.aci.app.ui.deepLinkTargetFromIntent
import edu.swun.aci.app.ui.formatDailyEventLine
import edu.swun.aci.app.ui.formatSignRecordLine
import edu.swun.aci.app.ui.formatSpanSummary
import edu.swun.aci.app.web.ProbeChannel
import edu.swun.aci.app.web.RecentRunLogStore
import edu.swun.aci.app.web.UaMarkerPreference
import edu.swun.aci.app.web.WebViewLifecycle
import edu.swun.aci.app.web.WebViewProfile
import edu.swun.aci.signer.CasLoginContract
import edu.swun.aci.signer.AttendanceOrchestrator
import edu.swun.aci.signer.Clock
import edu.swun.aci.signer.HealthState
import edu.swun.aci.signer.CourseKindResolver
import edu.swun.aci.signer.InsightEngine
import edu.swun.aci.signer.LoginFailureMapper
import edu.swun.aci.signer.MorningSyncOutcome
import edu.swun.aci.signer.SemesterSchedule
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.DailyEvent
import edu.swun.aci.signer.DailyEventFold
import edu.swun.aci.signer.DailyScheduleSnapshot
import edu.swun.aci.signer.DailySummary
import edu.swun.aci.signer.JwcUrl
import edu.swun.aci.signer.RecentRunLog
import edu.swun.aci.signer.RedactedSummary
import edu.swun.aci.signer.LocationBindingKind
import edu.swun.aci.signer.RoomRegistry
import edu.swun.aci.signer.RoomRule
import edu.swun.aci.signer.SignCoordinates
import edu.swun.aci.signer.SignFailure
import edu.swun.aci.signer.RunLogEntry
import edu.swun.aci.signer.loadSignFailuresExpiringOverdue
import edu.swun.aci.signer.SignRecord
import edu.swun.aci.signer.SignerConfig
import edu.swun.aci.signer.WebDiagnostics
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 自动值守的**单一总开关**界面（#91 / P3）。
 *
 * 这一版把「今日控制」从调试面板收成了用户真正会用的东西：
 *  1. 页面上只有 **1 个开关**（自动值守总开关）。没有任何「手动同步 / 手动进窗 /
 *     手动刷新」的入口 —— 那些是把手动操作伪装成功能，用户不知道该点哪个。
 *  2. 开关下面是持续自动刷新的**值守状态 (DutyStatus)** 卡片：六态 + 主阻塞项的
 *     原因 / 步骤 / 一键动作 + 次要阻塞项 + 本机局部告警。它随账本与前台心跳自动更新，
 *     不需要任何刷新按钮（前台 ticker 每 [TICK_MILLIS] 毫秒推进一次 now）。
 *  3. 所有「现在该做什么」的判断都在纯函数层（[DutyStatusEngine] / PioneerUiLogic），
 *     本文件只负责把它们接到系统副作用上。
 *
 * 高阶参数仍留在「教室配置」，手工诊断仍留在「登录探活」——简化主页不等于删掉排障能力。
 */
class MainActivity : ComponentActivity() {

    private val vault by lazy { CredentialVault(applicationContext) }

    /** 三页壳的界面偏好（引导是否看过 / 学费估算 / 总周数），与业务状态分文件。 */
    private val uiPrefs by lazy { edu.swun.aci.app.ui.app.UiPreferences(applicationContext) }

    /**
     * 检查更新（#361）：固定 GitHub 清单 + 轻量偏好记录。
     *
     * 与签到、自动值守、瑞数通行证完全解耦：这里只拉一份版本清单，
     * 失败静默，不写任何业务状态。
     */
    private val updateChecker by lazy {
        UpdateChecker(
            port = HttpUpdateManifestPort(),
            store = UiPreferencesUpdateCheckStore(uiPrefs),
            currentVersionCode = BuildConfig.VERSION_CODE,
        )
    }

    private val inAppApkUpdater by lazy {
        InAppApkUpdater(
            context = applicationContext,
            scope = lifecycleScope,
        )
    }
    /**
     * 功能引导的持久化（待播放 / 已播放 / 已完成步骤）。
     *
     * 与「使用须知」的 `uiPrefs.onboarded` 分文件、分标志：前者是登录后的四步设置
     * 引导，后者只是登录前的知情同意。
     */
    private val functionGuideStore by lazy {
        edu.swun.aci.app.ui.app.guide.FunctionGuideStore(
            edu.swun.aci.app.ui.app.guide.SharedPreferencesGuideKeyValue(applicationContext),
        )
    }
    /** 整学期课表缓存：课表页与首页洞察的数据源（当日快照只有今天）。 */
    private val semesterCache by lazy {
        edu.swun.aci.app.data.SemesterCache(applicationContext)
    }
    /**
     * 浏览学期课表缓存（Spec #53 第一期）：独立目录、按学期分文件，
     * 与在读 / 值守学期的 [semesterCache] 物理隔离。
     */
    private val browsingScheduleStore by lazy {
        edu.swun.aci.app.data.BrowsingScheduleStore(applicationContext)
    }
    /** 课程元数据缓存（真实学分 / 学时）：与课表缓存同目录，坏了大不了退回近似。 */
    private val courseMetaStore by lazy {
        edu.swun.aci.app.data.CourseMetaStore(
            java.io.File(applicationContext.filesDir, edu.swun.aci.app.data.DataStoreStateStore.DIR_NAME)
                .resolve(edu.swun.aci.app.data.CourseMetaStore.FILE_NAME),
        )
    }
    /**
     * 状态存储走**进程单例**（与三个壳层共用同一个 DataStore 实例）。
     *
     * 绝不调用 close()：关掉之后同一进程再也建不出新实例，而下一个闹钟还会来要。
     */
    private val stateStore by lazy { AppStateStoreProvider.get(applicationContext) }

    private val scope = CoroutineScope(Dispatchers.Main)
    /**
     * onCreate 是否已经跑完。onNewIntent 里的演示夹具指令写入后需要 recreate() 重读偏好与
     * 学期缓存；onCreate 内的同一指令必须同步写完后继续首次读取，不能在这里重建自己。
     */
    private var createCompleted = false

    /**
     * 轻提示的唯一入口。`showToast` 是 Activity 方法（不在 Composable 里），
     * 所以实例必须由 Activity 持有，再把同一个实例交给 AppRoot 的宿主渲染。
     */
    private val snackbarController = SnackbarController()

    private var statusText by mutableStateOf("请先完成权限体检，再登录教务。")
    /**
     * 本地文件确实存在但读成损坏时的显式标记（CODING_STANDARDS §3）。
     * null = 没有读到坏数据；非 null = 界面顶部必须显示红色横幅，真实值一律未知。
     * 与「尚未同步所以是空快照」是两件事：后者是正常首次运行，前者必须让人看见。
     */
    private var corruptStateMessage by mutableStateOf<String?>(null)

    /** 损坏细节的完整文本（供 VIEW_CORRUPT_DETAIL 对话框逐字展示）。 */
    private var corruptDetailText by mutableStateOf<String?>(null)

    private var usernameInput by mutableStateOf("")
    private var passwordInput by mutableStateOf("")

    /** 非 null = 正在全屏登录页；值是这一次要打开的入口地址。 */
    private var fullScreenEntry by mutableStateOf<String?>(null)

    private var seatStatusState by mutableStateOf(edu.swun.aci.app.ui.app.MeSeatFact.UNKNOWN); private var seatSummaryTick by mutableIntStateOf(0)

    /**
     * 日志刷新信号。
     *
     * 为什么要一个计数器：用户锁屏跑完测试、解锁回到 App 时，Activity 只是 onResume，
     * 不会重组。靠它每次 onResume 自增，界面才会重读「最近运行日志」。
     */
    private var logRefreshTick by mutableStateOf(0)

    /** 「我的 · 桌面小组件」：四个形态各放了几个、这台设备能不能直接发起固定。 */
    private var widgetInventoryState by mutableStateOf(
        edu.swun.aci.app.widget.WidgetInventory.of(emptyList(), emptyList(), false),
    )

    /**
     * 刚请求成功、系统还没回报的形态。
     *
     * 用户可能取消系统确认框，所以它有一个短超时：到点还没被真实库存证实就撤掉，
     * 界面回到「添加」。入口行与弹层共用这一份，避免两处说法不一致。
     */
    private var widgetPendingState by mutableStateOf(emptySet<edu.swun.aci.app.widget.WidgetForm>())

    /**
     * 系统把组件真正放到桌面后回投的广播。
     *
     * `requestPinAppWidget` 只是「问一下系统」；用户确认后桌面才会出现组件，
     * 有时停在桌面、有时回到应用。两条路都要让入口行立刻报出新数量，
     * 所以既收这个回调，也在 `onResume` 重数一次。
     */
    private val widgetPinReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            refreshWidgetState()
        }
    }

    /** 当前选中的先锋验收分区；通知深链会直接切到「教室配置」或「今日控制」。 */
    private var selectedTab by mutableStateOf(PioneerTab.TODAY)

    /** 今日控制：只读展示用的配置 / 快照 / 权限状态。 */
    private var configState by mutableStateOf(SignerConfig.builtIn())
    private var snapshotState by mutableStateOf<DailyScheduleSnapshot?>(null)
    private var yesterdaySnapshotState by mutableStateOf<DailyScheduleSnapshot?>(null)

    /**
     * 整学期缓存过期的提醒（#154）。
     *
     * 单独一个 state 而不是从 semesterState 推：semesterState 只表示「本地有没有课表」，
     * 而「过期」是**时间**维度的事实（14 天 / 学期总周数），两者不能互相代替。
     * 判定层（[DutyStatusEngine.localWarnings]）读它，首页据此挂红色提醒卡。
     */
    private var semesterExpiryState by mutableStateOf<SemesterCacheExpiryNotice?>(null)

    /** 整学期缓存兜底派生的今日快照（#154）：当日实时快照缺失时，界面与判定都用它。 */
    private var fallbackSnapshotState by mutableStateOf<DailyScheduleSnapshot?>(null)
    private var credentialState by mutableStateOf("未读取")
    private var deviceIdState by mutableStateOf("未读取")
    private var permissionSummary by mutableStateOf("未读取")

    /** 系统权限的三份快照：DutyStatus 判定要用，reconcile 时刷新。 */
    private var exactAlarmGranted by mutableStateOf(false)
    private var notificationGranted by mutableStateOf(false)
    private var batteryOptimizationIgnored by mutableStateOf(false)

    /**
     * 前台 ticker 的「现在」。
     *
     * 为什么是状态而不是每次渲染读墙钟：心跳判活、等待窗口文案、冷却判定都依赖同一个
     * 时刻。让 ticker 推进它，界面才会**自己**从「等待窗口中」变成「轮询中」、
     * 从「轮询中」变成「异常受阻」，不需要用户点刷新。
     */
    private var nowEpochMillis by mutableStateOf(System.currentTimeMillis())

    /**
     * 今天（含跨天仍有效）的签到失败事实（#222）。
     *
     * 界面只把它喂给 [edu.swun.aci.app.ui.app.SignFailureProjector]；过滤、文案与
     * 按钮映射都在投影里完成。
     */
    private var signFailuresState by mutableStateOf<List<SignFailure>>(emptyList())

    /**
     * 点签到失败通知进来的待办（#224）：回首页后由 AppRoot 展开失败浮窗。
     *
     * 记成标志而不是直接开窗：深链到达时失败事实可能还没从存储里读出来，
     * 过早判断「没有失败」会误报「已补签成功」。
     */
    private var pendingSignFailureOpen by mutableStateOf(false)

    /** 这次待办是谁触发的（#264 评审 P1-1）：仅用于验收日志的 `trigger=` 字段。 */
    private var pendingSignFailureOpenSource by
        mutableStateOf(edu.swun.aci.app.ui.app.SignFailurePopupSource.NOTIFICATION)

    /** 失败事实是否至少成功读过一次；未读过时不能把「空列表」当成「全部已解决」。 */
    private var signFailuresLoaded by mutableStateOf(false)

    /** Activity 是否至少到过 STARTED（ticker 只在这里跑，后台不烧电）。 */
    private var lifecycleStarted by mutableStateOf(false)

    private var showCorruptDialog by mutableStateOf(false)

    /** 地图选点：非空就打开底部弹层，值是正在选点的教室名。 */
    private var mapPickerRoom by mutableStateOf<String?>(null)
    private var coordinateOverrideTarget by mutableStateOf<String?>(null)
    private var coordinateOverrideFocus by mutableStateOf<androidx.compose.ui.focus.FocusRequester?>(null)
    private var coordinateOverridePrefill by mutableStateOf<SignCoordinates?>(null)
    private var pendingIssueReport by mutableStateOf<edu.swun.aci.app.report.IssueReportBuilder.IssueReportInput?>(null)
    /** 打开地图的触发控件焦点句柄：关闭后焦点回到它（从另一个弹窗链式打开时为空）。 */
    private var mapPickerFocus by mutableStateOf<androidx.compose.ui.focus.FocusRequester?>(null)

    // Slice 1 三页壳
    /** true = 显示原型三页（首页 / 课表 / 我的）；false = Slice 0 先锋验收面板。 */
    private var pioneerVisible by mutableStateOf(false)
    private var mainTab by mutableStateOf(edu.swun.aci.app.ui.app.MainTab.HOME)
    private var overlay by mutableStateOf(edu.swun.aci.app.ui.app.Overlay.NONE)
    /**
     * 外观设置（浅色 / 深色 / 跟随系统）。根部与「我的 → 外观」共用这一份：
     * 选项一改就写偏好并触发根部重组，不做 Activity 重建（保留二级页与当前标签）。
     */
    private var appearanceState by mutableStateOf(Appearance.SYSTEM)
    private var pendingMeSub by mutableStateOf<MeSub?>(null)

    /**
     * 系统分享进来的取件通知原文（#13）。
     *
     * 只在内存里交给「快递驿站」导入一次；不写日志、不落盘。release 正式包
     * 连设置都不会发生（入口不可见时直接忽略）。
     */
    private var pickupSharedText by mutableStateOf<String?>(null)
    /** 功能引导重播请求计数：关于页每点一次加一，AppRoot 据此从头重播四步。 */
    private var guideReplayRequest by mutableIntStateOf(0)
    private var loggedIn by mutableStateOf(false)
    private var syncing by mutableStateOf(false)
    /** 这一轮是在登录页上校验刚输入的账号，还没放行进首页。 */
    private var pendingVerification by mutableStateOf(false)
    private var loginPhase by mutableStateOf<String?>(null)
    private var loginError by mutableStateOf<String?>(null)
    /**
     * 最近一次同步失败的完整映射（种类 / 标题 / 正文 / 下一步）。
     *
     * 与 [loginError] 分开：后者只在登录页显示（一收层就没了），而 RUSHI_BLOCKED /
     * API_ERROR 这两种失败**不需要重填密码**，必须在首页也能看到（#126）。
     * 同步成功时清空 —— 否则用户会在恢复之后继续看到一条过期红字。
     */
    private var syncFailureState by mutableStateOf<edu.swun.aci.signer.LoginFailure?>(null)
    private var onboardedState by mutableStateOf(false)

    /**
     * 这次 onCreate 要不要播冷启动。只在这里算一次。
     * 第一次组合之后 [coldStartConsumed] 置真，切先锋面板不会重播。
     */
    private var playColdStart: Boolean = false
    private var coldStartConsumed by mutableStateOf(false)
    private var semesterState by mutableStateOf<SemesterSchedule?>(null)
    /**
     * 上次同步成功时的日期，以及**磁盘上的原始周次**。
     *
     * [syncedWeekState] 不能换成已经按今天推进过的 [cachedWeek]：冷启动会先算一次
     * 写进 cachedWeek，再拿它当同步周次又算一次，跨过几个周一就多出几个周。
     */
    private var syncedOnState by mutableStateOf<LocalDate?>(null)
    private var syncedWeekState by mutableStateOf<Int?>(null)
    /** 教务真实学分（课名 → 学分）；空 = 还没抓，洞察类型卡退回按节数近似。 */
    private var creditsByNameState by mutableStateOf<Map<String, Double>>(emptyMap())
    /**
     * 学分同步是否降级（有周没拉到 / 一门都没拉到）。
     *
     * 与 [creditsByNameState] 分开：空表既可能是「第一次还没抓」也可能是「这次全失败」，
     * 用同一个空值表示两件事，界面就只能猜（CODING_STANDARDS 第 2 条）。
     */
    private var creditSyncDegradedState by mutableStateOf(false)
    private var cachedWeek by mutableStateOf(1)
    private var lastSyncText by mutableStateOf("尚未同步")
    private var termNameState by mutableStateOf("本学期")
    private var viewWeek by mutableStateOf(1)
    private var maxWeekState by mutableStateOf(20)
    private var annualFeeState by mutableStateOf(6000)
    /** 课表配置 · 显示周末（关掉就是 5 列，原型 `DCFG.weekend`）。 */
    private var showWeekendState by mutableStateOf(true)
    /** 多学期课表浏览状态（Spec #53）：Idle = 在读学期；其余只影响课表页预览。 */
    private var termBrowserState by mutableStateOf(edu.swun.aci.app.data.TermBrowserState())
    /** 正在拉取的浏览学期协程：切学期 / 刷新时协同取消上一轮。 */
    private var browsingJob: kotlinx.coroutines.Job? = null
    private val termBrowser: edu.swun.aci.app.data.ScheduleTermBrowser by lazy {
        edu.swun.aci.app.data.ScheduleTermBrowser(
            store = browsingScheduleStore,
            fetchSemester = { targetTerm, weeks -> fetchBrowsingSemester(targetTerm, weeks) },
            fetchTermIds = {
                withContext(Dispatchers.IO) {
                    edu.swun.aci.app.data.GatewayScoreSource(
                        session = edu.swun.aci.app.web.NativeGatewayCampusSession(applicationContext),
                    ).fetchTerms().map { it.id }
                }
            },
            onActiveRefresh = { appActions.onRefreshSemester() },
            onStateChange = { termBrowserState = it },
            admissionYearProvider = { admissionYearState },
            usernameProvider = { uiPrefs.savedUsername },
        )
    }
    /** 课表配置 / 课表顶栏 · 隐藏非本周课程（默认显示）。 */
    private var hideNonCurrentWeekState by mutableStateOf(false)
    /** 洞察配置 · 统计天数（5 / 7，原型 `TCFG.days`）。 */
    private var insightDaysState by mutableStateOf(7)
    /** 通知点击 / 「去验证」要求打开晚打卡详情；根部弹层打开后清掉。 */
    private var lateCheckInOpenRequested by mutableStateOf(false)
    /** 晚打卡右半卡的事实；由 [refreshClockInHome] 在启动 / 回前台时刷新。 */
    private var clockInHomeFacts by mutableStateOf(
        edu.swun.aci.clockin.home.ClockInFacts(
            enabled = false,
            status = edu.swun.aci.clockin.home.ClockInStatus.NOT_YET,
        ),
    )

    /** 「出分后提醒我」关注的学期 id；空串 = 未关注。 */
    private var scoreReminderTermIdState by mutableStateOf("")

    /** 登录真正提交成功的次数：AppRoot 用它判断「去验证」跳登录后是否真的验证完成。 */
    private var loginCommittedCountState by mutableStateOf(0)
    /** 洞察配置 · 单门课的类型 / 学分 / 水课覆盖（原型 `TCFG.overrides`）。 */
    private var courseOverridesState by mutableStateOf<Map<String, InsightEngine.CourseLabelOverride>>(emptyMap())
    /** 正在改类型的课程名（null = 没弹框）。 */
    private var pendingCourseType by mutableStateOf<String?>(null)
    /** 课表里被点开的那门课（课程档案抽屉）；null = 抽屉关着。 */
    private var courseSheet by mutableStateOf<edu.swun.aci.signer.CourseScheduleItem?>(null)
    /** 打开课程档案的课块焦点句柄：关闭后焦点回到它。 */
    private var courseSheetFocus by mutableStateOf<androidx.compose.ui.focus.FocusRequester?>(null)
    /** 首页点开的今日某一节（这一节的签到进度抽屉）；null = 抽屉关着。 */
    private var todaySheet by mutableStateOf<edu.swun.aci.app.ui.app.TodayCourse?>(null)
    /** 进度抽屉里点「去地图选点」时的教室（与「我的 · 教室位置」共用同一层地图抽屉）。 */
    private var sheetMapRoom by mutableStateOf<String?>(null)
    /**
     * 身份位的姓名 / 班级：只用于「我的」页显示，不参与任何判定。
     *
     * 来源是 `GET /jwmobile/biz/user/info`（`StudentProfileParser`），同步成功后取一次；
     * 取不到就退回「学号」占位，绝不因为拿不到姓名而让同步失败。
     */
    private var studentNameState by mutableStateOf("")
    private val campusReadout: edu.swun.aci.app.data.CampusReadoutFacade by lazy {
        edu.swun.aci.app.data.CampusReadoutFacade(
            context = applicationContext,
            accountProvider = {
                edu.swun.aci.app.web.EcardAccountContext(
                    userName = when (val loaded = vault.load()) {
                        is edu.swun.aci.signer.CredentialLoad.Present -> loaded.credential.username
                        else -> ""
                    },
                    realName = studentNameState,
                )
            },
        )
    }
    private val ecardReader: edu.swun.aci.campus.ecard.EcardReader
        get() = campusReadout.ecardReader
    private var studentClassState by mutableStateOf("")
    /** 入学年份：过滤入学前学期（成绩页 + 课表学期切换）；取不到为 null。 */
    private var admissionYearState by mutableStateOf<Int?>(null)
    /** 学分汇总里用户自设的分类目标（本机持久化）。 */
    private var creditTargetsState by mutableStateOf<Map<String, Double>>(emptyMap())
    /** 正在前台跑同步的离屏探针：Activity 销毁时必须释放（与 Worker 同一套纪律）。 */
    private var foregroundProbe: edu.swun.aci.app.web.OffscreenWebViewProbe? = null

    /** 策略与调度参数表单：坏输入失焦不丢，Invalid 时不写盘。 */
    private var formDutyEnabled by mutableStateOf(false)
    private var formMorningSync by mutableStateOf("07:30")
    private var formSilentWhenNoClass by mutableStateOf(true)
    /** 「只在有课时运行」（原型自动值守第 2 项）。 */
    private var formOnlyClass by mutableStateOf(true)
    /** 「签上后通知我」（原型自动值守第 4 项）。 */
    private var formNotifyOnResult by mutableStateOf(true)
    /** 测试模拟页「最近一次」：只记探活本身，不串用全局保存文案。 */
    private var probeStatusText by mutableStateOf("")
    private var formAutoRelogin by mutableStateOf(false)
    private var formAcceptGeneral by mutableStateOf(true)
    private var formAcceptNumber by mutableStateOf(true)
    private var formAcceptScan by mutableStateOf(true)
    private var formAllowFallback by mutableStateOf(false)
    private var formFallbackLat by mutableStateOf("30.568142")
    private var formFallbackLng by mutableStateOf("103.969406")
    private var formFallbackAcc by mutableStateOf("30")
    private var formBefore by mutableStateOf("10")
    private var formAfter by mutableStateOf("5")
    private var formWakeLead by mutableStateOf("5")
    private var formMergeGap by mutableStateOf("10")
    private var formPollInterval by mutableStateOf("8000")
    private var formPollJitter by mutableStateOf("3000")

    /**
     * 「教室配置」Tab 有未保存的编辑。
     * 回到前台会重读权威状态，但绝不能因此把用户正在填的表单冲掉。
     */
    private var configFormDirty by mutableStateOf(false)

    /**
     * 记录日志：按日回看已签记录与日事件，外加**后台唤醒与探测轨迹**（#155）。
     *
     * 三个状态各有分工，不要再互相推导：
     *  - [logPageState] 是唯一的（日期 + 版本）来源，翻页与刷新都只改它；
     *  - [logTimelineState] 是两本账合并后的**展示模型**，只由 [reloadLogTimeline] 写入；
     *  - [dailySummaryState] / [dailyRecordsState] 保留给「今日控制」里的旧记录区块。
     */
    private var logPageState by mutableStateOf(LogPageState(LocalDate.now()))
    private var dailySummaryState by mutableStateOf<DailySummary?>(null)
    private var dailyRecordsState by mutableStateOf<List<SignRecord>>(emptyList())

    /** 记录日志页的最新投影；null = 还没读过（界面显示「读取中，点刷新日志」）。 */
    private var logTimelineState by mutableStateOf<LogTimelineProjection?>(null)

    private val requestNotificationPermission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            statusText = if (granted) {
                "通知权限已授予。"
            } else {
                "通知权限被拒绝：签到结果与告警将无法送达，请到系统设置里打开。"
            }
            refreshPermissionFlags()
        }

    /**
     * 生命周期观测：ON_RESUME 是「回到前台」的**唯一**信号源。
     *
     * 为什么挂在 Activity 自己的 Lifecycle 上，而不是在 Composable 里取
     * LocalLifecycleOwner：后者在 Compose 1.7 已被标记废弃（迁到 lifecycle-runtime-compose），
     * 而这里本来就只关心 Activity 的前后台切换 —— 直接订阅自己的 lifecycle 最直白，
     * 也不会随界面重组反复注册 / 注销。
     */
    private val foregroundObserver = LifecycleEventObserver { _, event ->
        when (event) {
            Lifecycle.Event.ON_START -> {
                lifecycleStarted = true
                // 通知「前台静音 / 后台响」的唯一依据（#224）：服务与 Activity 同进程。
                AppForegroundState.isForeground = true
            }
            Lifecycle.Event.ON_STOP -> {
                lifecycleStarted = false
                AppForegroundState.isForeground = false
            }
            Lifecycle.Event.ON_RESUME -> {
                // 从系统设置回来时，首页 /「我的 → 权限检查」必须马上换徽章，
                // 不能等值守开关打开才刷新（关掉值守去授权，回来徽章仍是旧的）。
                // 权限数变化也会经 AppUiState → GuideFacts 让功能引导的权限步自动前进。
                refreshPermissionFlags()
                permissionSummary = buildPermissionSummary()
                scope.launch {
                    LateCheckInRuntime.reconcileOnForeground(this@MainActivity); edu.swun.aci.app.seat.SeatRuntime.reconcileOnForeground(this@MainActivity)
                    refreshClockInHome()
                }
                if (configState.dutyEnabled) {
                    scope.launch { reconcileDutyForeground() }
                }
            }
            else -> Unit
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // 外观必须在 setContent 之前解析：首帧的色板、窗口底色与系统栏图标都靠这一份。
        // 手动选择优先于系统；「跟随系统」读当前配置的夜间位。
        inAppApkUpdater.cleanupCache()
        val appearance = uiPrefs.appearance
        val resolvedAppearance = resolveAppearance(
            appearance,
            resolveSystemDark(resources.configuration.uiMode),
        )
        appearanceState = appearance
        Palettes.current = Palettes.of(resolvedAppearance)
        window.setBackgroundDrawable(
            android.graphics.drawable.ColorDrawable(Palettes.current.surface.page.toArgb()),
        )
        // 浅色底用深色系统栏图标，深色底用浅色图标；返回/切后台再回来重新应用也不闪。
        enableEdgeToEdge(
            statusBarStyle = if (resolvedAppearance == ResolvedAppearance.DARK) {
                SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            } else {
                SystemBarStyle.light(
                    android.graphics.Color.TRANSPARENT,
                    android.graphics.Color.TRANSPARENT,
                )
            },
            navigationBarStyle = if (resolvedAppearance == ResolvedAppearance.DARK) {
                SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
            } else {
                SystemBarStyle.light(
                    android.graphics.Color.TRANSPARENT,
                    android.graphics.Color.TRANSPARENT,
                )
            },
        )
        super.onCreate(savedInstanceState)
        NotificationHelper.ensureChannels(this)
        lifecycle.addObserver(foregroundObserver)
        // 业务会话就是 WebView 的 Cookie + localStorage，进程被杀后靠它恢复。
        CookieManager.getInstance().setAcceptCookie(true)

        applyDeepLink(intent)
        applySharedText(intent)
        refreshWidgetState()
        androidx.core.content.ContextCompat.registerReceiver(
            this,
            widgetPinReceiver,
            IntentFilter(WIDGET_PIN_ACTION),
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        // 三页壳的本地状态：先看引导是否走过、是否已验证登录，再读整学期缓存。
        onboardedState = uiPrefs.onboarded
        loggedIn = edu.swun.aci.signer.LoginPolicy.admitsHome(uiPrefs.loginVerified)
        playColdStart = edu.swun.aci.app.ui.app.ColdStartPolicy.decide(
            isFreshProcessLaunch = savedInstanceState == null,
            // 系统分享（#13）与通知深链一样是「外部带着目的地进来」：不再播冷启动揭幕，
            // 避免用户分享后先看一遍首页动画才到快递驿站。普通冷启动路径不受影响。
            hasNotificationDeepLink = intent?.hasExtra(NotificationDeepLinks.EXTRA_TARGET_KIND) == true ||
                pickupSharedText != null,
            isFromWidget = intent?.hasExtra(WidgetClicks.EXTRA_FROM_WIDGET) == true,
            animatorDurationScale = Settings.Global.getFloat(
                contentResolver,
                Settings.Global.ANIMATOR_DURATION_SCALE,
                1f,
            ),
            onboarded = onboardedState,
            admitsHome = loggedIn,
        ).playColdStartAnimation
        maxWeekState = uiPrefs.maxWeek
        annualFeeState = uiPrefs.annualFee
        studentNameState = uiPrefs.studentName
        studentClassState = uiPrefs.studentClass
        admissionYearState = uiPrefs.admissionYear
        creditTargetsState = edu.swun.aci.campus.scores.CreditTargetsCodec.decode(uiPrefs.creditTargets)
        showWeekendState = uiPrefs.showWeekend
        hideNonCurrentWeekState = uiPrefs.hideNonCurrentWeek
        scoreReminderTermIdState = uiPrefs.scoreReminderTermId
        insightDaysState = uiPrefs.insightDays.takeIf { it == 5 || it == 7 } ?: 7
        courseOverridesState = parseCourseOverrides(uiPrefs.courseOverrides)
        reloadSemesterCache()

        // 冷启动检查更新只给正式包：调试包 applicationId 带 .debug，签名也不同，
        // 弹出正式版更新提示只会误导测试者装不上；调试包仍可在「关于」手动检查。
        // 24 小时内不重复请求，失败静默；不阻塞任何启动路径。
        // 播放冷启动动画时等揭幕结束再查，避免对话框盖在启动页上。
        if (!BuildConfig.DEBUG) {
            scope.launch {
                if (playColdStart) delay(3_000)
                updateChecker.checkOnColdStart()
            }
        }

        setContent {
            // 外观的唯一入口：解析「设置 × 系统深浅」，把当前色板下发给整棵组合树。
            // 首帧色板已在 super.onCreate 之前写好，这里只负责后续切换时重组与系统栏刷新。
            AppThemeHost(appearance = appearanceState) {
                MaterialTheme {
                    // Activity 自己的确认 / 选择框在 AppRoot 之外组合，但必须和根部宿主共用
                    // 同一个控制器，才能满足「一次只开一张」与统一动效。此处建一次，
                    // 传给 AppRoot（宿主与页面共用）和根 Box 上的损坏细节对话框。
                    val popups = remember { PopupController() }
                    androidx.compose.runtime.CompositionLocalProvider(
                        edu.swun.aci.app.ui.app.popup.LocalPopupController provides popups,
                    ) {
                        Surface(modifier = Modifier.fillMaxSize()) {
                            androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                                // 值守账本的**唯一**实时订阅点：hero、今日控制页与先锋面板都从这里取值。
                                // 任何一处自己再取一次 `.value` 快照，账本更新都不会驱动那一处重组
                                // —— 首页 hero 曾因此滞后于真实轮询进度（#120 评审 M4 / B3）。
                                val dutyLedger by stateStore.dutyRuntimeLive.collectAsState()
                                LaunchedEffect(Unit) { coldStartConsumed = true }
                                if (pioneerVisible) {
                                    PoCContent(dutyLedger)
                                    // 先锋面板在 AppRoot 之外：补挂同一个宿主，否则旧面板里的
                                    // 按钮反馈（权限体检、保存参数等）会静默消失。
                                    SnackbarHost(snackbarController)
                                    // 先锋面板里的「教学楼位置 → 地图选点」也归同一个弹窗系统：
                                    // 没有宿主的话请求只会进队列，界面上什么都不会出现。
                                    edu.swun.aci.app.ui.app.AppPopupHost(popups)
                                } else {
                                    AppContent(dutyLedger, popups, snackbarController)
                                }
                                // 损坏细节对话框挂在两套壳共用的根 Box 上：三页壳点
                                // VIEW_CORRUPT_DETAIL 时先锋面板并不在树上，不能只画在 PoCContent 里。
                                CorruptDetailDialog(popups)
                            }
                        }
                    }
                }
            }
        }
        createCompleted = true
    }

    /**
     * 重算「整学期缓存是否过期」（#154）。
     *
     * 只读缓存 + 纯函数推导，**不联网**：它会在每次回到前台时跑一次，
     * 联网必须由用户显式触发（首页「去同步本学期课表」按钮）。
     * 读损坏由 [reloadSemesterCache] 统一报（同一份文件，不重复告警）。
     */
    private suspend fun refreshSemesterExpiry() {
        val now = LocalDateTime.now()
        val config = configState
        // 今日实时快照优先（#150 Spec C1）：它存在时整学期缓存的年龄/周次与今天无关，
        // 绝不能因此判「过期」并清掉已经排好的窗口闹钟。
        if (ServiceRuntimeLogic.selectActiveSnapshot(snapshotState, yesterdaySnapshotState, now) != null) {
            semesterExpiryState = null
            return
        }
        // 走**同一个**兜底入口（[SemesterFallbackSource.derive]，与另外三个壳同源）：
        // 以前这里自己内联 SemesterFallbackPlanner.derive + SemesterCache，
        // 于是护栏参数与「损坏怎么办」又分叉出一份（Standards P1 #4）。
        val outcome = try {
            SemesterFallbackSource.derive(
                context = this,
                today = now.toLocalDate(),
                now = now,
                config = config,
                maxWeek = maxWeekState,
                zoneId = ZoneId.systemDefault(),
            )
        } catch (e: CorruptionException) {
            // 缓存损坏已由 reloadSemesterCache 走统一出口并发告警；这里只清掉提醒。
            semesterExpiryState = null
            return
        }
        semesterExpiryState = SemesterFallbackSource.toExpiryNotice(outcome)
    }

    /** 读整学期缓存；损坏不静默吞掉：告诉用户重新同步，界面回到「还没有课表」。 */
    private fun reloadSemesterCache() {
        try {
            val cached = semesterCache.load()
            semesterState = cached?.schedule
            termNameState = cached?.term?.takeIf { it.isNotBlank() } ?: "本学期"
            termBrowser.syncActiveTerm(cached?.term.orEmpty(), termNameState)
            if (cached != null) {
                // 缓存里的 week 是**同步当天**的原始周次。展示周只在 adoptSyncedWeek 里算一次。
                val syncedOn = java.time.Instant.ofEpochMilli(cached.syncedAtEpochMillis)
                    .atZone(ZoneId.systemDefault()).toLocalDate()
                adoptSyncedWeek(syncedOn, cached.week)
                creditsByNameState = edu.swun.aci.signer.CourseMetaParser
                    .creditsByCourseName(courseMetaStore.load())
                lastSyncText = "上次同步 " + java.time.Instant.ofEpochMilli(cached.syncedAtEpochMillis)
                    .atZone(ZoneId.systemDefault())
                    .format(java.time.format.DateTimeFormatter.ofPattern("MM-dd HH:mm"))
                if (cached.term.isNotBlank()) statusText = "课表已就绪：" + cached.term
            } else {
                clearSyncedWeek()
                lastSyncText = "尚未同步"
            }
        } catch (e: CorruptionException) {
            semesterState = null
            semesterExpiryState = null
            termBrowser.syncActiveTerm("", termNameState)
            clearSyncedWeek()
            lastSyncText = "课表缓存损坏，请重新同步"
            recordCorruption("读取整学期课表缓存", e)
            return
        }
        // 过期是**时间**维度的事实，与「有没有课表」分开算（#154）。
        // reloadSemesterCache 在 onCreate 里是同步调用的，所以这里用 runBlocking 会阻塞主线程，
        // 改为投到 IO：过期提醒晚一拍出现不影响任何排班（排班由壳层各自的兜底路径负责）。
        scope.launch { refreshSemesterExpiry() }
    }

    /**
     * 记下原始同步周次，并把首页 / 课表的展示周算出来。
     *
     * 只在读缓存和同步成功时调用。用户拨周次走 [viewWeek]，不要从这里再推一次。
     */
    private fun adoptSyncedWeek(syncedOn: LocalDate, rawWeek: Int, today: LocalDate = LocalDate.now()) {
        val loaded = edu.swun.aci.signer.TeachingWeek.load(syncedOn, rawWeek, today, maxWeekState)
        syncedOnState = loaded.syncedOn
        syncedWeekState = loaded.syncedWeek
        cachedWeek = loaded.resolvedWeek
        viewWeek = loaded.resolvedWeek
    }

    private fun clearSyncedWeek() {
        syncedOnState = null
        syncedWeekState = null
    }

    // Slice 1 动作

    private val appActions = object : edu.swun.aci.app.ui.app.AppActions {
        override fun onOpenOnboard() {
            overlay = edu.swun.aci.app.ui.app.Overlay.ONBOARD
        }

        override fun onAcceptOnboard() {
            uiPrefs.onboarded = true
            onboardedState = true
            overlay = edu.swun.aci.app.ui.app.Overlay.NONE
        }

        override fun onOpenLogin() {
            loginError = null
            // 用户已经主动来重填了：首页横幅该收起，否则登录页与首页会各挂一条旧红字。
            syncFailureState = null
            overlay = edu.swun.aci.app.ui.app.Overlay.LOGIN
        }

        override fun onCloseOverlay() {
            overlay = edu.swun.aci.app.ui.app.Overlay.NONE
        }

        override fun onSubmitLogin(username: String, password: String) {
            submitLogin(username, password)
        }

        override fun onOpenJwc() {
            // 有人机校验时走官方页面；退出全屏页仍走 WebViewLifecycle.release。
            // 注意：**不**切到先锋面板 —— 用户只是想换一种登录方式，不该被丢进诊断页。
            fullScreenEntry = JwcUrl.JWC_MOBILE_ENTRY
        }

        override fun onSelectTab(tab: edu.swun.aci.app.ui.app.MainTab) {
            mainTab = tab
        }

        /**
         * 「我的 · 桌面小组件」某一行点了「添加」。
         *
         * `requestPinAppWidget` 只负责把系统确认框叫起来；用户确认后桌面才会出现组件。
         * 数量不在这里乐观加一：由成功回调广播和 `onResume` 重读系统真实值。
         *
         * @return 系统是否接受了这次请求。弹层据此决定要不要立刻显示「已添加」。
         */
        override fun onPinWidget(form: edu.swun.aci.app.widget.WidgetForm): Boolean {
            val manager = android.appwidget.AppWidgetManager.getInstance(this@MainActivity)
            val context = this@MainActivity
            if (manager == null || !manager.isRequestPinAppWidgetSupported) {
                showToast("这台设备不支持直接添加，请长按桌面空白处手动添加。")
                return false
            }
            val callback = PendingIntent.getBroadcast(
                context,
                form.provider.hashCode(),
                Intent(WIDGET_PIN_ACTION).setPackage(packageName),
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
            val accepted = manager.requestPinAppWidget(
                android.content.ComponentName(context, form.provider),
                null,
                callback,
            )
            if (!accepted) {
                showToast("系统没有接受这次添加，请长按桌面空白处手动添加。")
                return false
            }
            widgetPendingState = widgetPendingState + form
            scope.launch {
                delay(WIDGET_PENDING_TTL_MILLIS)
                widgetPendingState = widgetPendingState - form
            }
            return true
        }

        override fun onWeekChange(week: Int) {
            viewWeek = week.coerceIn(1, maxWeekState)
        }

        override fun onRefreshTermCatalog() {
            refreshTermCatalog(force = true)
        }

        override fun onSelectTerm(termId: String) {
            selectScheduleTerm(termId)
        }

        override fun onRefreshScheduleTerm() {
            refreshScheduleTerm()
        }

        override fun onBrowsingWeekChange(week: Int) {
            val maxWeek = termBrowserState.loadedPreview?.maxWeek ?: maxWeekState
            termBrowser.setBrowsingWeek(week.coerceIn(1, maxWeek.coerceAtLeast(1)))
        }

        override fun onToggleHideNonCurrentWeek() {
            val next = !hideNonCurrentWeekState
            hideNonCurrentWeekState = next
            uiPrefs.hideNonCurrentWeek = next
        }

        override fun onToggleDuty(enabled: Boolean) {
            saveDutyEnabled(enabled)
        }

        /** 首页晚打卡半卡开关：统一交给 [LateCheckInRuntime.setAutoDutyEnabled]，不碰课堂值守。 */
        override fun onToggleClockIn(enabled: Boolean) {
            scope.launch {
                runCatching {
                    LateCheckInRuntime.setAutoDutyEnabled(
                        context = this@MainActivity,
                        enabled = enabled,
                    )
                }
                refreshClockInHome()
            }
        }

        /** 晚打卡详情弹层关闭后重读首页右半卡，避免还显示旧状态。 */
        override fun onRefreshClockInHome() {
            scope.launch { refreshClockInHome() }
        }

        /** 「出分后提醒我」：只持久化关注学期；没有后台轮询，不承诺系统通知。 */
        override fun onSetScoreReminder(termId: String) {
            scoreReminderTermIdState = termId
            uiPrefs.scoreReminderTermId = termId
        }

        /** 晚打卡详情已由根部打开：清掉一次性标记。 */
        override fun onLateCheckInOpened() {
            lateCheckInOpenRequested = false
        }

        /** 首页 hero 的「立即开始值守」（#153）：与前台自愈走同一条拉起路径，留在三页壳里。 */
        override fun onStartWindowDuty() {
            startActiveWindowNow("首页一键补救")
        }

        /** 失败卡片实际展示后标记已提示（#222）；同一活动重启 App 不再重复弹。 */
        override fun onSignFailurePrompted(activityId: String) {
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { stateStore.markSignFailurePrompted(activityId) }
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (e: CorruptionException) {
                    recordCorruption("标记签到失败已提示", e)
                } catch (_: Exception) {
                    // 标记失败只影响「是否再弹一次」，不改变失败事实本身。
                }
            }
        }

        /** 失败卡片的「去设置」：进「我的 › 守候设置」，那里能调整允许的签到方式（#223）。 */
        override fun onOpenSignSettings() {
            overlay = edu.swun.aci.app.ui.app.Overlay.NONE
            mainTab = edu.swun.aci.app.ui.app.MainTab.ME
            pendingMeSub = MeSub.GUARD
        }

        override fun onFixBlocker() {
            val input = dutyInput(stateStore.dutyRuntimeLive.value)
            val action = dutyCardModel(input, DutyStatusEngine.evaluate(input)).primaryBlocker?.action
                ?: return
            performDutyAction(action, roomNameFromPendingWarnings())
        }

        override fun onHomeWarning(entry: edu.swun.aci.app.ui.app.HomeWarningEntry) {
            when (entry.action) {
                edu.swun.aci.app.ui.app.HomeWarningAction.FIX_SYNC_FAILURE -> onFixSyncFailure()
                edu.swun.aci.app.ui.app.HomeWarningAction.REFRESH_SEMESTER -> onRefreshSemester()
                edu.swun.aci.app.ui.app.HomeWarningAction.OPEN_LOCATIONS -> onOpenRoomPicker(entry.roomName)
                edu.swun.aci.app.ui.app.HomeWarningAction.REMEDIATE -> {
                    val action = entry.remediation ?: return
                    performDutyAction(action, entry.roomName)
                }
            }
        }

        /**
         * 首页「本地课表已过期」卡的「去同步」（#154）。
         *
         * 走与手动重试同一条路径（拉一次早间同步 = 联网 + 落盘 + 重排闹钟）。
         * 只清窗口闹钟、不动早间同步：同步成功后会按最新快照重排全部窗口。
         */
        override fun onRefreshSemester() {
            ScheduleAlarmPlanner.cancelWindowAlarms(this@MainActivity)
            startMorningSyncNow("本地课表已过期，重新同步")
        }

        override fun onOpenCourse(
            course: edu.swun.aci.signer.CourseScheduleItem,
            triggerFocus: androidx.compose.ui.focus.FocusRequester?,
        ) {
            todaySheet = null
            courseSheetFocus = triggerFocus
            courseSheet = course
        }

        override fun onOpenTodayCourse(course: edu.swun.aci.app.ui.app.TodayCourse) {
            courseSheet = null
            todaySheet = course
        }

        /** 首页地点提醒：一处未匹配打开那一间的地图；多处只打开「教学楼位置」。 */
        override fun onOpenRoomPicker(roomName: String?) {
            mainTab = edu.swun.aci.app.ui.app.MainTab.ME
            overlay = edu.swun.aci.app.ui.app.Overlay.NONE
            pendingMeSub = MeSub.ROOMS
            if (roomName != null) openBuildingMap(roomName, fromCourseSheet = false)
        }

        /**
         * 首页失败横幅的「去处理」。
         *
         * 密码错 / 凭据失效 → 回登录页重填（这是唯一有效的动作）；
         * 瑞数拦截 → 打开官方登录页走一次人机校验（**不是**去改密码）；
         * 接口异常 / 暂时失败 → 不打断用户，直接回首页等下一轮，并说明「与密码无关」。
         */
        override fun onFixSyncFailure() {
            val failure = syncFailureState
            if (failure == null) {
                overlay = edu.swun.aci.app.ui.app.Overlay.LOGIN
                return
            }
            when (failure.kind) {
                edu.swun.aci.signer.LoginFailureKind.RUSHI_BLOCKED -> {
                    fullScreenEntry = JwcUrl.JWC_MOBILE_ENTRY
                    showToast("在官方登录页完成人机校验后返回，本机会自动继续同步")
                }
                edu.swun.aci.signer.LoginFailureKind.API_ERROR,
                edu.swun.aci.signer.LoginFailureKind.INTERNAL_INCONSISTENT,
                -> showToast("教务接口暂时异常，与你的密码无关；稍后会自动重试")
                else -> overlay = edu.swun.aci.app.ui.app.Overlay.LOGIN
            }
        }

        override fun onOpenPioneer(tab: edu.swun.aci.app.ui.PioneerTab) {
            // 「我的」里每一项都落到自己那一屏：之前全是无参 onOpenPioneer，
            // 点哪个都停在先锋面板的第一个 Tab，看起来像「点什么都跳同一个地方」。
            selectedTab = tab
            pioneerVisible = true
        }

        override fun onSaveBasics(maxWeek: Int, annualFee: Int) {
            uiPrefs.maxWeek = maxWeek
            uiPrefs.annualFee = annualFee
            maxWeekState = maxWeek
            annualFeeState = annualFee
            viewWeek = viewWeek.coerceIn(1, maxWeek)
            showToast("已保存")
        }

        override fun onLogout() {
            if (syncing) {
                showToast("正在同步，稍后再退出")
                return
            }
            scope.launch {
            applySessionHygiene(edu.swun.aci.signer.SessionHygiene.Reason.LOGOUT)
            // 原生网关 token 与教务 Cookie 是两条会话：退出登录时一并清掉，避免残留可继续调用网关。
            withContext(Dispatchers.IO) {
                edu.swun.aci.app.data.FileScoreCache(applicationContext).clearAll()
                browsingScheduleStore.clearAll()
                applicationContext
                    .getSharedPreferences(
                        edu.swun.aci.app.web.NativeGatewayCampusSession.PREFS_NAME,
                        Context.MODE_PRIVATE,
                    )
                    .edit()
                    .clear()
                    .apply()
            }
            try {
                stateStore.updateDutyRuntime { ledger ->
                    ledger.copy(sync = ledger.sync.copy(lastSyncFailure = null))
                }
            } catch (e: CorruptionException) {
                recordCorruption("退出登录时清同步失败", e)
            }
            try {
                RuntimeNotifications.disableAutoDutyScheduling(applicationContext)
                RuntimeNotifications.clearAccountNotifications(applicationContext)
                    val cfg = stateStore.loadConfig().copy(dutyEnabled = false, autoReloginEnabled = false)
                    withContext(Dispatchers.IO) { stateStore.saveConfig(cfg) }
                } catch (e: CorruptionException) {
                    recordCorruption("退出登录时关闭值守", e)
                }
                formDutyEnabled = false
                syncing = false
                pendingVerification = false
                loginPhase = null
                loginError = null
                syncFailureState = null
                overlay = edu.swun.aci.app.ui.app.Overlay.NONE
                mainTab = edu.swun.aci.app.ui.app.MainTab.HOME
                loadPioneerState()
                showToast("已退出登录，本机凭据与课表缓存已清除")
            }
        }

        /**
         * 「我的 → 关于 → 重新看功能引导」：只提一次重播请求。
         *
         * 重播的推进、完成条件与存储边界都在 FunctionGuideSession 里；这里不碰会话，
         * 也不碰 FunctionGuideStore。
         */
        override fun onReplayGuide() {
            guideReplayRequest++
        }

        override fun onReportIssue(report: SignFailureReportContext?) {
            if (report == null) {
                openIssueReport(
                    errorType = "运行反馈",
                    errorDetail = "用户主动反馈问题",
                )
                return
            }
            // 失败卡入口带真实课堂上下文，标题/摘要不再一律是通用「运行反馈」（#346）。
            val courseName = report.courseName.ifBlank { "签到失败" }
            val detail = buildString {
                append(report.reason.ifBlank { "签到失败" })
                if (report.roomName.isNotBlank()) append("（教室：${report.roomName}）")
            }
            openIssueReport(
                errorType = "签到失败 · $courseName",
                errorDetail = detail,
                optionalRoomName = report.roomName.takeIf { it.isNotBlank() },
            )
        }

        /**
         * 「我的 → 外观」：写偏好并让根部重组，不做 Activity 重建。
         *
         * 重建会丢掉二级页栈与当前标签；[AppThemeHost] 已经把色板做成可观察状态，
         * 改 [appearanceState] 就足够让整棵树换色，窗口与系统栏由副作用同步刷新。
         */
        override fun onSelectAppearance(appearance: Appearance) {
            appearanceState = appearance
            uiPrefs.appearance = appearance
        }

        /** 分享文本已经交给驿站页：清掉一次性状态，重组不会重复导入。 */
        override fun onPickupShareConsumed() {
            pickupSharedText = null
        }
    }

    /**
     * 登录提交：人留在登录页，直到 CAS、当日快照和整学期课表都成功。
     *
     * 先清业务会话，并且必须是 [edu.swun.aci.signer.CookieClearOutcome.Clean]。
     * 没清干净就不跑同步，也不写凭据。凭据、自动重登、课表缓存和 VerifiedLogin
     * 都等这一轮成功再落盘，失败时原来的账号原样留下。
     * 一次显式登录就是用户授权的一次 CAS 提交：成功后才把自动重登打开。
     */
    private fun submitLogin(username: String, password: String) {
        if (syncing) return
        val wasVerified = uiPrefs.loginVerified
        val mode = edu.swun.aci.signer.LoginPolicy.submitMode(
            wasVerified,
            username,
            uiPrefs.savedUsername,
        )
        syncing = true
        pendingVerification = edu.swun.aci.signer.LoginPolicy.verifyingLogin(mode)
        loginPhase = edu.swun.aci.app.ui.app.LoginEntryPresentation.PHASE_AUTHENTICATING
        loginError = null
        syncFailureState = null
        uiPrefs.onboarded = true
        onboardedState = true
        scope.launch {
            val probe = edu.swun.aci.app.web.OffscreenWebViewProbe(applicationContext)
            foregroundProbe = probe
            try {
                val transport = edu.swun.aci.app.web.AndroidPageTransport(probe)
                val transaction = edu.swun.aci.signer.LoginTransaction(
                    transport = transport,
                    clock = edu.swun.aci.signer.Clock.system(),
                    stateStore = stateStore,
                    notifier = edu.swun.aci.app.notify.AndroidNotifier(applicationContext),
                    vault = vault,
                    semesterCache = edu.swun.aci.app.data.SemesterCacheAdapter(semesterCache),
                    runLog = edu.swun.aci.app.data.RecentRunLogAdapter(applicationContext),
                    progress = edu.swun.aci.app.data.LoginProgressAdapter { loginPhase = it },
                    scrubber = edu.swun.aci.signer.SessionScrubber { clearAuthCookiesPreservingRushi() },
                    commitHook = edu.swun.aci.signer.LoginCommitHook {
                        if (mode == edu.swun.aci.signer.SubmitMode.SWITCH_ACCOUNT) {
                            withContext(Dispatchers.IO) { courseMetaStore.clear() }
                            browsingJob?.cancel()
                            browsingJob = null
                            termBrowser.clearOnAccountSwitch(clearActiveTerm = false)
                            campusReadout.resetOnAccountChange()
                            clearScoreAndNativeSessionForAccountChange()
                            uiPrefs.clearIdentity()
                            scoreReminderTermIdState = ""
                            uiPrefs.scoreReminderTermId = ""
                            studentNameState = ""
                            studentClassState = ""
                            admissionYearState = null
                            creditsByNameState = emptyMap()
                            creditSyncDegradedState = false
                        }
                    },
                )
                when (val result = transaction.run(mode, username, password, maxWeekState)) {
                    is edu.swun.aci.signer.LoginTransactionResult.Committed -> {
                        try {
                            applyLoginCommitted(username, transport, result)
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (e: Exception) {
                            RecentRunLogStore.append(
                                applicationContext,
                                "前台登录已完成，收尾中断（" + e.javaClass.simpleName + "）",
                            )
                        }
                    }
                    is edu.swun.aci.signer.LoginTransactionResult.Failed ->
                        applyLoginFailed(mode, wasVerified, result)
                    is edu.swun.aci.signer.LoginTransactionResult.RolledBack ->
                        applyLoginRolledBack(mode, result)
                    is edu.swun.aci.signer.LoginTransactionResult.Unexpected ->
                        applyLoginUnexpected(mode, result.cause)
                }
            } finally {
                probe.destroy()
                foregroundProbe = null
            }
        }
    }

    /**
     * 换号时清掉属于上一个账号的个人成绩缓存与原生网关会话。
     *
     * 原生网关 token 是账号级会话，不清会继续用旧 token 调接口；
     * 成绩缓存不清会让新账号看到旧账号的成绩。
     */
    private suspend fun clearScoreAndNativeSessionForAccountChange() {
        withContext(Dispatchers.IO) {
            edu.swun.aci.app.data.FileScoreCache(applicationContext).clearAll()
            // 浏览学期缓存属于上一个账号：换号一并清掉，避免新账号看到旧账号的课表（Spec #53）。
            browsingScheduleStore.clearAll()
            applicationContext
                .getSharedPreferences(
                    edu.swun.aci.app.web.NativeGatewayCampusSession.PREFS_NAME,
                    Context.MODE_PRIVATE,
                )
                .edit()
                .clear()
                .apply()
        }
        seatStatusState = edu.swun.aci.app.seat.SeatSessionHooks.clearOnAccountChange(applicationContext)
    }

    /** 清理没完成：停在登录界面，不写凭据，也不把 VerifiedLogin 置真。 */
    private fun abortBeforeSync(wasVerified: Boolean, failure: edu.swun.aci.signer.LoginFailure) {
        syncing = false
        pendingVerification = false
        loginPhase = null
        loginError = failure.message
        syncFailureState = failure
        if (!edu.swun.aci.signer.LoginPolicy.loginVerifiedAfterBlockedClear(wasVerified)) {
            uiPrefs.loginVerified = false
            loggedIn = false
            overlay = edu.swun.aci.app.ui.app.Overlay.NONE
        } else {
            overlay = edu.swun.aci.app.ui.app.Overlay.LOGIN
            loggedIn = edu.swun.aci.signer.LoginPolicy.admitsHome(uiPrefs.loginVerified)
        }
    }

    /** 只记名字和位置；格式化与事务共用 [edu.swun.aci.signer.CookieResidualText]。 */
    private fun logCookieResidual(
        prefix: String,
        residual: edu.swun.aci.signer.CookieClearOutcome.Residual,
    ) {
        RecentRunLogStore.append(
            applicationContext,
            prefix + edu.swun.aci.signer.CookieResidualText.detail(residual),
        )
    }

    /**
     * 按 [SessionHygiene] 清派生缓存，并只清业务会话 Cookie。
     * 计划里写明不调用整表清除，瑞数通行证留在 WebView 里。
     */
    private suspend fun applySessionHygiene(reason: edu.swun.aci.signer.SessionHygiene.Reason) {
        val plan = edu.swun.aci.signer.SessionHygiene.plan(reason)
        check(plan.preserveRushiGate && !plan.removeAllCookies)
        if (plan.clearAuthSessionCookies) {
            when (val cleared = clearAuthCookiesPreservingRushi()) {
                is edu.swun.aci.signer.CookieClearOutcome.Residual ->
                    logCookieResidual("退出时业务会话 Cookie 仍有残留：", cleared)
                edu.swun.aci.signer.CookieClearOutcome.Clean -> Unit
            }
        }
        seatStatusState = edu.swun.aci.app.seat.SeatSessionHooks.clearIfAccountWide(applicationContext, reason) ?: seatStatusState
        if (plan.clearDerivedCaches) {
            withContext(Dispatchers.IO) {
                semesterCache.clear()
                browsingScheduleStore.clearAll()
                courseMetaStore.clear()
                edu.swun.aci.app.data.FileScoreCache(applicationContext).clearAll()
                stateStore.clearTodaySnapshot()
            }
            browsingJob?.cancel()
            browsingJob = null
            termBrowser.clearOnAccountSwitch(clearActiveTerm = true)
            campusReadout.resetOnAccountChange()
            semesterState = null
            snapshotState = null
            yesterdaySnapshotState = null
            creditsByNameState = emptyMap()
            creditSyncDegradedState = false
            clearSyncedWeek()
            lastSyncText = "尚未同步"
            uiPrefs.clearIdentity()
            studentNameState = ""
            studentClassState = ""
            admissionYearState = null
            scoreReminderTermIdState = ""
            uiPrefs.scoreReminderTermId = ""
            WidgetUpdater.requestImmediate(applicationContext, WidgetRefreshSignals.SESSION_CLEARED)
        }
        if (plan.clearStoredCredential) {
            withContext(Dispatchers.IO) { vault.clear() }
        }
        uiPrefs.loginVerified = plan.verifiedLogin
        loggedIn = edu.swun.aci.signer.LoginPolicy.admitsHome(uiPrefs.loginVerified)
    }

    private suspend fun clearAuthCookiesPreservingRushi(): edu.swun.aci.signer.CookieClearOutcome {
        val probe = edu.swun.aci.app.web.OffscreenWebViewProbe(applicationContext)
        try {
            probe.ensureCreatedForCookieClear()
            return probe.clearAuthSessionPreservingRushi()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            return edu.swun.aci.signer.CookieClearOutcome.Residual(
                names = emptySet(),
                locations = listOf("清理业务会话失败：" + e.javaClass.simpleName),
            )
        } finally {
            probe.destroy()
        }
    }

    private fun applyFailureRoute(
        route: edu.swun.aci.signer.SyncFailureRoute,
        failure: edu.swun.aci.signer.LoginFailure,
    ) {
        loginError = failure.message
        syncFailureState = failure
        pendingVerification = false
        loginPhase = null
        syncing = false
        when (route) {
            edu.swun.aci.signer.SyncFailureRoute.STAY_ON_LOGIN_UNVERIFIED -> {
                uiPrefs.loginVerified = false
                loggedIn = false
                overlay = edu.swun.aci.app.ui.app.Overlay.NONE
            }
            edu.swun.aci.signer.SyncFailureRoute.REENTER_LOGIN_KEEP_VERIFIED -> {
                overlay = edu.swun.aci.app.ui.app.Overlay.LOGIN
                loggedIn = edu.swun.aci.signer.LoginPolicy.admitsHome(uiPrefs.loginVerified)
            }
            edu.swun.aci.signer.SyncFailureRoute.STAY_ON_HOME_WITH_CARD -> {
                overlay = edu.swun.aci.app.ui.app.Overlay.NONE
                loggedIn = edu.swun.aci.signer.LoginPolicy.admitsHome(uiPrefs.loginVerified)
            }
        }
    }

    /**
     * Committed：事务已经写完凭据、暂存和整学期缓存，之后不再回滚。
     */
    private suspend fun applyLoginCommitted(
        username: String,
        transport: edu.swun.aci.signer.PageTransport,
        result: edu.swun.aci.signer.LoginTransactionResult.Committed,
    ) {
        // 只有「已验证登录」从假变真的那一次提交才写功能引导的待播放标记；
        // 登录失败走不到这里，老用户已经 verified，也不会被补弹一次。
        val firstVerified = !uiPrefs.loginVerified
        configState = result.config
        formAutoRelogin = result.config.autoReloginEnabled
        uiPrefs.savedUsername = username
        uiPrefs.loginVerified = true
        if (firstVerified && !functionGuideStore.seen) {
            functionGuideStore.markPending()
        }
        pendingVerification = false
        loggedIn = edu.swun.aci.signer.LoginPolicy.admitsHome(uiPrefs.loginVerified)
        loginCommittedCountState++
        overlay = edu.swun.aci.app.ui.app.Overlay.NONE
        mainTab = edu.swun.aci.app.ui.app.MainTab.HOME
        syncing = false
        loginPhase = null
        loginError = null
        syncFailureState = null
        // 服务器给的周次是原始值。展示周从它再算一次，不能把 reload 已经
        // 推进过的 cachedWeek 再推进一遍。
        adoptSyncedWeek(result.date, result.week)
        reloadSemesterCache()
        WidgetUpdater.requestImmediate(
            applicationContext,
            WidgetRefreshSignals.SCHEDULE_SYNCED,
        )
        try {
            refreshStudentProfile(transport)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            RecentRunLogStore.append(
                applicationContext,
                "身份信息没取到（" + e.javaClass.simpleName + "），登录结果保留",
            )
        }
        try {
            refreshCourseMeta(transport, result.term, maxWeekState)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: CorruptionException) {
            recordCorruption("同步成功后补学分", e)
        } catch (e: Exception) {
            RecentRunLogStore.append(
                applicationContext,
                "课程学分补拉失败（" + e.javaClass.simpleName + "），登录结果保留",
            )
        }
        try {
            RuntimeLedgerRecorder.onMorningSyncSucceeded(
                stateStore,
                System.currentTimeMillis(),
                result.date,
            )
        } catch (e: CorruptionException) {
            recordCorruption("同步成功后清失败记录", e)
        }
        RecentRunLogStore.append(
            applicationContext,
            "前台登录同步成功：第 " + result.week + " 周",
        )
        val interrupted = result.fetchInterrupted
        if (interrupted != null) {
            RecentRunLogStore.append(applicationContext, interrupted)
        }
        if (result.planNote.isNotBlank()) {
            RecentRunLogStore.append(applicationContext, result.planNote)
        }
        if (result.credentialSaved) {
            showToast("课表同步完成")
        } else {
            // 登录与课表都已成功，只是密码没落进本机加密存储。不能静默，
            // 也不能把整次登录作废：说清代价，让用户自己决定何时去补存。
            showToast("登录成功，但密码没存到本机；自动重登暂不可用")
        }
        loadPioneerState()
        reconcileDutyForeground()
    }

    /**
     * Failed：事务没有提交，也没有替换过凭据。
     * Cookie 残留保留旧「清理失败不置真」语义；凭据保存失败只显示一行 message。
     */
    private fun applyLoginFailed(
        mode: edu.swun.aci.signer.SubmitMode,
        wasVerified: Boolean,
        result: edu.swun.aci.signer.LoginTransactionResult.Failed,
    ) {
        val failure = result.failure
        if (failure.kind == edu.swun.aci.signer.LoginFailureKind.COOKIE_RESIDUAL) {
            abortBeforeSync(wasVerified, failure)
            return
        }
        if (result.messageOnly) {
            syncing = false
            pendingVerification = false
            loginPhase = null
            loginError = failure.message
            syncFailureState = null
            if (mode == edu.swun.aci.signer.SubmitMode.FIRST_LOGIN) {
                uiPrefs.loginVerified = false
                loggedIn = false
                overlay = edu.swun.aci.app.ui.app.Overlay.NONE
            } else {
                overlay = edu.swun.aci.app.ui.app.Overlay.LOGIN
                loggedIn = edu.swun.aci.signer.LoginPolicy.admitsHome(uiPrefs.loginVerified)
            }
            loadPioneerState()
            return
        }
        applyFailureRoute(result.route, failure)
        loadPioneerState()
    }

    /**
     * RolledBack：替换过凭据但没提交。回滚失败时撤销已验证登录并停在登录页；
     */
    private fun applyLoginRolledBack(
        mode: edu.swun.aci.signer.SubmitMode,
        result: edu.swun.aci.signer.LoginTransactionResult.RolledBack,
    ) {
        if (result.restoreFailed) {
            uiPrefs.loginVerified = false
            loggedIn = false
            abortBeforeSync(false, result.reason)
            return
        }
        val cause = result.cause
        if (cause is CorruptionException) {
            val failure = localStateCorruptFailure()
            applyFailureRoute(
                edu.swun.aci.signer.LoginPolicy.routeAfterFailure(mode, failure.kind),
                failure,
            )
            recordCorruption("前台登录同步", cause)
        } else if (cause != null) {
            applyFailureRoute(
                edu.swun.aci.signer.LoginPolicy.routeAfterFailure(mode, result.reason.kind),
                result.reason,
            )
            RecentRunLogStore.append(
                applicationContext,
                "前台登录同步中断（" + result.reason.kind.wire + "）：" + result.reason.title,
            )
        } else {
            applyFailureRoute(
                edu.swun.aci.signer.LoginPolicy.routeAfterFailure(mode, result.reason.kind),
                result.reason,
            )
        }
        loadPioneerState()
    }

    /** Unexpected：非预期异常。本地状态损坏走专用文案，其余走通用映射。 */
    private fun applyLoginUnexpected(
        mode: edu.swun.aci.signer.SubmitMode,
        cause: Throwable,
    ) {
        if (cause is CorruptionException) {
            val failure = localStateCorruptFailure()
            applyFailureRoute(
                edu.swun.aci.signer.LoginPolicy.routeAfterFailure(mode, failure.kind),
                failure,
            )
            recordCorruption("前台登录同步", cause)
        } else {
            val failure = LoginFailureMapper.unexpected(cause.javaClass.simpleName)
            applyFailureRoute(
                edu.swun.aci.signer.LoginPolicy.routeAfterFailure(mode, failure.kind),
                failure,
            )
            RecentRunLogStore.append(
                applicationContext,
                "前台登录同步中断（" + failure.kind.wire + "）：" + failure.title,
            )
        }
        loadPioneerState()
    }

    /** 提交前本地状态损坏：与旧前台同步的专用失败卡片逐字一致。 */
    private fun localStateCorruptFailure(): edu.swun.aci.signer.LoginFailure =
        edu.swun.aci.signer.LoginFailure(
            kind = edu.swun.aci.signer.LoginFailureKind.API_ERROR,
            title = "本地状态损坏",
            message = "登录没完成：本地状态文件损坏，已记录。请重试。",
            hint = "已经保存的凭据没有被这次失败清掉。",
            needsReentry = false,
        )

    // ---- 浏览学期（Spec #53）----

    private fun refreshTermCatalog(force: Boolean = false) {
        scope.launch { termBrowser.refreshCatalog(termNameState, force = force) }
    }

    private fun selectScheduleTerm(termId: String) {
        browsingJob?.cancel()
        val maxWeek = maxWeekState.coerceIn(1, 30)
        browsingJob = scope.launch {
            termBrowser.selectTerm(termId, maxWeek, termNameState)
        }
    }

    private fun refreshScheduleTerm() {
        browsingJob?.cancel()
        val maxWeek = maxWeekState.coerceIn(1, 30)
        browsingJob = scope.launch {
            termBrowser.refreshTerm(maxWeek, termNameState)
        }
    }

    /**
     * 拉取一个浏览学期的整学期课表。
     *
     * 只走 [SemesterSync.fetch] 按指定 `xnxqdm` 拉取：不写 [semesterCache]，不经过
     * `LoginTransaction` / `SemesterRefreshPolicy` / `ScheduleApply` / 小组件刷新。
     */
    private suspend fun fetchBrowsingSemester(
        term: String,
        maxWeek: Int,
    ): edu.swun.aci.signer.SemesterSync.Outcome {
        val probe = edu.swun.aci.app.web.OffscreenWebViewProbe(applicationContext)
        try {
            val transport = edu.swun.aci.app.web.AndroidPageTransport(probe)
            return edu.swun.aci.signer.SemesterSync.fetch(
                transport = transport,
                term = term,
                maxWeek = maxWeek,
            )
        } finally {
            try {
                probe.destroy()
            } catch (_: Exception) {
                // 销毁失败不覆盖拉取结果。
            }
        }
    }

    /**
     * 同步成功后补一次 `GET /jmobile…user/info`，只为「我的」页身份条取姓名/班级。
     *
     * 三条纪律：
     *  1. 任何失败都静默返回（这里失败不影响课表同步，界面退回学号占位）；
     *  2. **不打印原始 body**，日志里只出现「取到 / 没取到」；
     *  3. 姓名/班级只写 UiPreferences，不进日事件、账本、通知。
     */
    private suspend fun refreshStudentProfile(transport: edu.swun.aci.signer.PageTransport) {
        val identity = try {
            val response = transport.fetch(
                edu.swun.aci.signer.PageProbeScript.USER_INFO_PATH,
                "GET",
                null,
            )
            if (response.status !in 200..299) null
            else edu.swun.aci.signer.StudentProfileParser.parse(response.body)
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: Exception) {
            null
        } ?: return

        withContext(Dispatchers.IO) {
            uiPrefs.studentName = identity.name
            uiPrefs.studentClass = identity.className.orEmpty()
            uiPrefs.admissionYear = identity.admissionYear
        }
        studentNameState = identity.name
        studentClassState = identity.className.orEmpty()
        admissionYearState = identity.admissionYear
    }

    /**
     * 当前值守卡片模型（三页壳的 hero 与先锋面板共用同一份判定）。
     *
     * [ledger] 必须由调用方从**同一个**实时订阅里取：之前这里用 `stateStore.dutyRuntimeLive.value`
     * 取一次性快照，而首页 hero 又拿它建界面，账本更新不会驱动重组 —— 值守进展在首页会滞后。
     * 现在唯一的实时订阅点是 `onCreate` 里 `setContent` 的 `collectAsState`（两个分支
     * `AppContent` / `PoCContent` 共用同一份快照），这里只做纯换算。
     */
    private fun dutyCardModel(
        input: DutyInput,
        status: DutyStatus,
    ): edu.swun.aci.app.ui.DutyStatusCardModel = buildDutyStatusCard(
        status = status,
        warnings = DutyStatusEngine.localWarnings(input),
    )

    /**
     * 重读今天的签到失败事实（#222）。
     *
     * 只加载「今天 + 更早但仍 OPEN 且未过期」的记录。读取失败时保留上一次的列表：
     * 读不到不等于没有失败，拿空列表覆盖会让红卡无声消失。
     */
    private suspend fun refreshSignFailures() {
        try {
            val now = System.currentTimeMillis()
            val failures = withContext(Dispatchers.IO) {
                // #225：读的同时把已经到点的 OPEN 记录落成 EXPIRED，卡片 / 通知随之收口；
                // 跨 0 点仍有效的活动仍原样返回，保留到活动真正结束。
                stateStore.loadSignFailuresExpiringOverdue(LocalDate.now(), now)
            }
            signFailuresState = failures
            signFailuresLoaded = true
            // 前台重读也是通知的收敛点（#224）：补签成功 / 过期后计数要跟着变，
            // 归零则撤掉通知。前台只进通知栏，不弹 heads-up。
            SignFailureNotificationCenter.reconcile(
                context = this,
                failures = failures,
                nowEpochMillis = now,
                isForeground = AppForegroundState.isForeground,
            )
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (e: CorruptionException) {
            recordCorruption("读取签到失败记录", e)
        } catch (_: Exception) {
            // 暂时读不到：保留上一次的展示。
        }
    }

    /** 判定层的唯一输入：状态卡片与首页 hero 共用它，不重复算两遍「现在是什么状态」。 */
    private fun dutyInput(ledger: edu.swun.aci.app.data.DutyRuntimeLedger): DutyInput {
        val now = java.time.Instant.ofEpochMilli(nowEpochMillis)
            .atZone(ZoneId.systemDefault()).toLocalDateTime()
        val active = ServiceRuntimeLogic.selectActiveSnapshot(snapshotState, yesterdaySnapshotState, now)
        // 首页 hero / 面板与前台对账用同一份判定输入：整学期缓存过期也必须传进来，
        // 否则首页会把「本地兜底排班已停」说成「今天没课」（#154）。
        val input = DutyInput(
            config = configState,
            snapshot = active ?: fallbackSnapshotState,
            runtime = ledger,
            exactAlarmGranted = exactAlarmGranted,
            notificationPermissionGranted = notificationGranted,
            batteryOptimizationIgnored = batteryOptimizationIgnored,
            isServiceLiveInProcess = ProbeForegroundService.isRunningInProcess,
            now = now,
            nowEpochMillis = nowEpochMillis,
            semesterCacheExpiry = semesterExpiryState,
        )
        return input
    }

    /**
     * 首页用的整学期未匹配地点（#163）。
     *
     * 只看已经同步下来的整学期课表和当前规则，不看今天、当前周、自动值守开关。
     */
    private fun semesterUnmatchedLocations(): List<edu.swun.aci.signer.UnmatchedLocation> {
        val schedule = semesterState ?: return emptyList()
        return configState.roomRegistry().scanSemesterLocations(schedule).unmatched
    }

    /**
     * 首页 hero 需要的运行事实（#153）。
     *
     * 三件事交给 hero（判定本身在 [DutyStatusEngine.heroRuntime] 里做一次）：
     *  - 轮询中：带上课程名 / 最近探测 / 健康 / 已签次数；
     *  - 预热就绪：服务活着但还没开始探测；
     *  - 窗内失守：**只要**在窗内却没有这一段的轮询证据，就交「不活也不轮询」——
     *    与账本里有没有别的阻塞项无关，否则首页会在服务已死时显示绿色「正在轮询」。
     * 其余状态返回 null = 「没有相反的证据」，hero 按正常时间线投影即可（例如精确闹钟
     * 被拒由右上角警告槽说，不该把 hero 也改成「异常未运行」）。
     * [input] / [status] 由调用方算好传进来：同一帧只构造一份输入、只判定一次（P2 #8）。
     */
    private fun heroRuntime(
        input: DutyInput,
        status: DutyStatus,
    ): edu.swun.aci.app.ui.app.HeroDutyRuntime? =
        DutyStatusEngine.heroRuntime(input, status)?.let { facts ->
            edu.swun.aci.app.ui.app.HeroDutyRuntime(
                live = facts.live,
                polling = facts.polling,
                currentCourseName = facts.currentCourseName,
                lastPollAtText = facts.lastPollAtText,
                lastHealthWire = facts.lastHealthWire,
                signedCountInWindow = facts.signedCountInWindow,
                lastServerSignStatus = facts.lastServerSignStatus,
                activityLeftSeconds = facts.activityLeftSeconds,
            )
        }

    @Composable
    private fun AppContent(
        ledger: edu.swun.aci.app.data.DutyRuntimeLedger,
        popups: PopupController,
        snackbars: SnackbarController,
    ) {
        val fullEntry = fullScreenEntry
        if (fullEntry != null) {
            FullScreenWebPage(
                initialUrl = fullEntry,
                onExit = { fullScreenEntry = null },
                onStatus = { statusText = it },
            )
            return
        }
        LaunchedEffect(Unit) {
            try {
                withContext(Dispatchers.IO) { stateStore.syncDutyRuntimeNotifier() }
            } catch (e: CorruptionException) {
                recordCorruption("读取运行时账本", e)
            }
            reconcileDutyForeground()
        }
        LaunchedEffect(formDutyEnabled, lifecycleStarted) {
            if (!formDutyEnabled || !lifecycleStarted) return@LaunchedEffect
            while (true) {
                nowEpochMillis = System.currentTimeMillis()
                delay(TICK_MILLIS)
            }
        }
        LaunchedEffect(logRefreshTick) { loadPioneerState() }
        // 后台同步（含「立即同步课表」）从进行中转为结束：重读课表缓存与「上次同步」时间，
        // 账号状态页与「我的」页的时间行随之原地刷新（Spec #41）。
        var sawSyncInProgress by remember { mutableStateOf(false) }
        LaunchedEffect(ledger.sync.syncInProgress) {
            if (ledger.sync.syncInProgress) {
                sawSyncInProgress = true
            } else if (sawSyncInProgress) {
                sawSyncInProgress = false
                reloadSemesterCache()
            }
        }
        val signedRevision by (stateStore as DataStoreStateStore).signedRevisionLive.collectAsState()
        LaunchedEffect(logRefreshTick, signedRevision) { reloadSignOccurrences() }
        // 晚打卡账本 / 开关 / 时段缓存或后台轮询态任何一处变动，首页右半卡立刻重读本地真相，
        // 无需等切后台再回来（关闭弹层或后台打完卡立即更新）。
        val clockInRevision by edu.swun.aci.app.clockin.ClockInStateNotifier.shared.revision.collectAsState()
        val activeServiceMode by ProbeForegroundService.activeServiceModeFlow.collectAsState()
        LaunchedEffect(clockInRevision, activeServiceMode) { refreshClockInHome() }
        // 失败事实可能由前台值守（另一个协程 / 服务）写入；前台每 5 秒重读一次，
        // 首页红卡才会在后台签成功后自己出现 / 消失，不用等用户手动刷新。
        LaunchedEffect(loggedIn, lifecycleStarted) {
            if (!loggedIn || !lifecycleStarted) return@LaunchedEffect
            while (true) {
                refreshSignFailures()
                delay(SIGN_FAILURE_REFRESH_MILLIS)
            }
        }
        // 检查更新只在发现新版本时弹一次；登录同步中不打断。
        LaunchedEffect(updateChecker.state.prompt, onboardedState, syncing) {
            val manifest = updateChecker.state.prompt ?: return@LaunchedEffect
            if (!onboardedState || syncing) return@LaunchedEffect
            updateChecker.consumePrompt()
            popups.show(updateDialog(manifest))
        }

        val now = java.time.LocalDateTime.now()
        val todayIndex = now.dayOfWeek.value
        val greeting = when (now.hour) {
            in 5..10 -> "早上好"
            in 11..13 -> "中午好"
            in 14..17 -> "下午好"
            else -> "晚上好"
        }
        // 一次重组只构造一份 DutyInput、只判定一次：状态卡 / hero / 今日控制三处共用（P2 #8）。
        val dutyInput = dutyInput(ledger)
        val dutyStatus = DutyStatusEngine.evaluate(dutyInput)
        val dutyModel = dutyCardModel(dutyInput, dutyStatus)
        val homeFailure = syncFailureState ?: if (!syncing && loggedIn) {
            edu.swun.aci.app.ui.app.VerifiedLoginGate.ledgerHomeFailure(ledger.sync.lastSyncFailure)
        } else {
            null
        }
        val homeState = edu.swun.aci.app.ui.app.HomeState(
            greeting = greeting,
            dateLine = now.format(java.time.format.DateTimeFormatter.ofPattern("M月d日 EEEE", java.util.Locale.CHINA)) +
                " · 第 " + currentTeachingWeek() + " 周",
            week = currentTeachingWeek(),
            maxWeek = maxWeekState,
            termName = termNameState,
            dutyEnabled = formDutyEnabled,
            duty = dutyModel,
            syncing = syncing,
            todayCourses = todayCourseRows(todayIndex),
            signedCourseNames = signOccurrences
                .filter { it.date == now.toLocalDate() }
                .map { it.courseName }
                .toSet(),
            semester = semesterState,
            annualFee = annualFeeState,
            todayIndex = todayIndex,
            creditsByName = creditsByNameState,
            insightDays = insightDaysState,
            courseOverrides = courseOverridesState,
            clockIn = clockInHomeFacts,
            dock = edu.swun.aci.clockin.home.HomeDockFacts(calendarWeek = currentTeachingWeek()),
            syncFailure = homeFailure?.kind,
            syncFailureTitle = homeFailure?.title,
            syncFailureMessage = homeFailure?.message,
            syncFailureHint = homeFailure?.hint,
            creditSyncDegraded = creditSyncDegradedState,
            dutyWarnings = dutyModel.warnings,
            dutyRuntime = heroRuntime(dutyInput, dutyStatus),
            beforeMinutes = configState.beforeMinutes,
            afterMinutes = configState.afterMinutes,
            wakeLeadMinutes = configState.wakeLeadMinutes,
            unmatchedLocations = semesterUnmatchedLocations(),
            signFailures = signFailuresState, signFailuresLoaded = signFailuresLoaded,
            seatSummaries = edu.swun.aci.app.seat.rememberSeatHomeSummaries(
                applicationContext, active = loggedIn && lifecycleStarted, revision = seatSummaryTick,
            ),
        )
        val ui = edu.swun.aci.app.ui.app.AppUiState(
                onboarded = onboardedState,
                loggedIn = loggedIn,
                username = uiPrefs.savedUsername,
                studentName = studentNameState,
                studentClass = studentClassState,
                syncing = syncing,
                loginError = loginError,
                loginFailureTitle = syncFailureState?.title,
                loginFailureHint = syncFailureState?.hint,
                loginFailureKind = syncFailureState?.kind,
                loginPhase = loginPhase,
                home = homeState,
                semester = semesterState,
                currentWeek = currentTeachingWeek(),
                viewWeek = viewWeek,
                maxWeek = maxWeekState,
                todayIndex = todayIndex,
                termName = termNameState,
                lastSyncText = lastSyncText,
                versionName = BuildConfig.VERSION_NAME,
                buildDate = BuildConfig.BUILD_DATE,
                permGranted = grantedPermissionCount(),
                duty = dutyModel,
                showWeekend = showWeekendState,
                hideNonCurrentWeek = hideNonCurrentWeekState,
                insightDays = insightDaysState,
                courseOverrides = courseOverridesState,
                widgetInventory = widgetInventoryState,
                widgetPending = widgetPendingState,
                guideSeen = functionGuideStore.seen,
                guidePending = functionGuideStore.pending,
                guideCompleted = functionGuideStore.completedSteps,
                appearance = appearanceState,
                lateCheckInOpen = lateCheckInOpenRequested,
                termBrowser = termBrowserState,
                rooms = semesterState
                    ?.let { configState.roomRegistry().scanSemesterLocations(it) }
                    ?.let { edu.swun.aci.app.ui.app.MeRoomsFact.Scanned(it.matchedBuildings.size, it.unmatched.size) }
                    ?: edu.swun.aci.app.ui.app.MeRoomsFact.Unknown,
                pickupSharedText = pickupSharedText,
                hasUpdate = updateChecker.state.available != null,
            )
        // 成绩 / 校历加载器在宿主重组之间保持同一引用：否则 ScoresScreen / CalendarScreen
        // 的 remember(loadAsync) 会把 asyncReadout 清回 null，闪回「暂未同步」并重发请求。
        val scoreTermsLoader: suspend () -> List<edu.swun.aci.campus.scores.ScoreTerm> =
            remember(applicationContext) {
            val loader: suspend () -> List<edu.swun.aci.campus.scores.ScoreTerm> = {
                val source = edu.swun.aci.app.data.GatewayScoreSource(
                    session = edu.swun.aci.app.web.NativeGatewayCampusSession(applicationContext),
                )
                withContext(Dispatchers.IO) {
                    val all = source.fetchTerms()
                    val visible = edu.swun.aci.signer.filterTermsByAdmissionYear(
                        all.map { it.id },
                        admissionYearState,
                        uiPrefs.savedUsername,
                    ).toSet()
                    all.filter { it.id in visible }
                }
            }
            loader
        }
        // 全部学期学分汇总：走正方 JWXT 只读会话；加载器引用稳定，不随重组重发。
        val examsLoader: suspend (String) -> edu.swun.aci.campus.exams.ExamFetch =
            remember(applicationContext) {
            val loader: suspend (String) -> edu.swun.aci.campus.exams.ExamFetch = { termId ->
                withContext(Dispatchers.IO) {
                    campusReadout.loadExams(termId)
                }
            }
            loader
        }
        val creditSummaryLoader: suspend () -> edu.swun.aci.campus.Readout<edu.swun.aci.campus.scores.CreditSummary> =
            remember(applicationContext) {
            val loader: suspend () -> edu.swun.aci.campus.Readout<edu.swun.aci.campus.scores.CreditSummary> = {
                withContext(Dispatchers.IO) {
                    campusReadout.loadCreditSummary(
                        gradeYear = admissionYearState?.toString(),
                        customTargets = creditTargetsState,
                    )
                }
            }
            loader
        }
        val scoresLoaderAsync: suspend (String) -> edu.swun.aci.campus.Readout<edu.swun.aci.campus.scores.ScoreBoard> =
            remember(applicationContext) {
            val loader: suspend (String) -> edu.swun.aci.campus.Readout<edu.swun.aci.campus.scores.ScoreBoard> = { termId ->
                // 学期 id 为空就如实报「没有数据」：以前这里会回落到展示别名，
                // 于是「课表配置里改的名字」被当成真实学期代号去查成绩（Spec #53 移除别名后一并收口）。
                withContext(Dispatchers.IO) {
                    campusReadout.loadScores(termId)
                }
            }
            loader
        }
        val calendarBuildAsync: suspend (edu.swun.aci.campus.calendar.CalendarQuery) -> edu.swun.aci.campus.Readout<edu.swun.aci.campus.calendar.CalendarBoard> =
            remember(applicationContext) {
            val loader: suspend (edu.swun.aci.campus.calendar.CalendarQuery) -> edu.swun.aci.campus.Readout<edu.swun.aci.campus.calendar.CalendarBoard> = { query ->
                val readout = edu.swun.aci.app.data.GatewayCalendarReadout(
                    context = applicationContext,
                    session = edu.swun.aci.app.web.NativeGatewayCampusSession(applicationContext),
                )
                withContext(Dispatchers.IO) {
                    readout.calendar(query, System.currentTimeMillis())
                }
            }
            loader
        }
        val ecardState by ecardReader.state.collectAsState()
        val ecardPaymentCodeState by ecardReader.paymentCodeState.collectAsState()
        val ecardScope = rememberCoroutineScope()
        edu.swun.aci.app.ui.app.AppRoot(
            state = ui,
            tab = mainTab,
            overlay = overlay,
            actions = appActions,
            ecardState = ecardState,
            onRefreshEcard = {
                ecardScope.launch { ecardReader.refresh() }
            },
            ecardPaymentCodeState = ecardPaymentCodeState,
            onRefreshEcardPaymentCode = {
                ecardScope.launch { ecardReader.refreshPaymentCode() }
            },
            onTickEcardPaymentCode = {
                ecardReader.tickPaymentCode()
            },
            onCheckEcardPaymentCodeResume = {
                if (ecardReader.shouldRefreshPaymentCodeOnResume()) {
                    ecardScope.launch { ecardReader.refreshPaymentCode() }
                } else {
                    ecardReader.tickPaymentCode()
                }
            },
            meSubContent = { sub, open, closeAll ->
                MeSubContents(sub, open, closeAll, ui.versionName, ui.appearance, ui, pickupEntryVisible)
            },
            // 取件码原型只在 debuggable 包出现：debug 构建或手动开了 FLAG_DEBUGGABLE 的测试包。
            pickupCodeEntryVisible = pickupEntryVisible,
            seatStatus = seatStatusState,
            pendingSub = pendingMeSub,
            onPendingSubConsumed = { pendingMeSub = null },
            coldStart = playColdStart && !coldStartConsumed,
            popupController = popups,
            guideStore = functionGuideStore,
            // 引导的跨页细节只藏在这里：页面与弹窗都不知道「这一步在哪个标签」。
            guideNavigator = object : GuideNavigator {
                override fun open(step: GuideStep) {
                    when (step) {
                        GuideStep.INTRO -> {
                            mainTab = edu.swun.aci.app.ui.app.MainTab.HOME
                        }
                        GuideStep.LOCATION -> {
                            mainTab = edu.swun.aci.app.ui.app.MainTab.ME
                            pendingMeSub = MeSub.ROOMS
                        }
                        GuideStep.PERMISSIONS -> {
                            mainTab = edu.swun.aci.app.ui.app.MainTab.ME
                            pendingMeSub = MeSub.PERMS
                        }
                        GuideStep.DUTY -> {
                            mainTab = edu.swun.aci.app.ui.app.MainTab.ME
                            pendingMeSub = MeSub.GUARD
                        }
                    }
                }

                /**
                 * 重播收尾回「我的 → 关于」。
                 *
                 * 必须走 pendingMeSub：重播第一步会切回首页，AppRoot 的「离开我的时
                 * 清空二级页栈」已经把关于页从栈里拿掉，不能指望旧栈还在。
                 */
                override fun openReplayOrigin() {
                    mainTab = edu.swun.aci.app.ui.app.MainTab.ME
                    pendingMeSub = MeSub.ABOUT
                }
            },
            // 关于页每点一次「重新看功能引导」加一；重播逐页走，收尾回关于页。
            guideReplayRequest = guideReplayRequest,
            snackbarController = snackbars,
            pendingSignFailureOpen = pendingSignFailureOpen,
            pendingSignFailureOpenSource = pendingSignFailureOpenSource,
            onSignFailureOpenConsumed = { pendingSignFailureOpen = false },
            // 空闲教室、成绩、校历均已接生产数据源与缓存（#365 / #366）；校车在 MeSub.BUS 装配。
            roomsLoader = { query, now ->
                val readout = edu.swun.aci.campus.rooms.CachedEmptyRoomsReadout(
                    source = edu.swun.aci.campus.rooms.SessionEmptyRoomSource(
                        session = campusReadout.jwxtSession,
                        scrub = edu.swun.aci.signer.RedactedSummary::scrub,
                        weekProvider = { date ->
                            val snap = snapshotState
                            if (snap != null) {
                                edu.swun.aci.signer.TeachingWeek.resolve(
                                    syncedAt = snap.date,
                                    syncedWeek = snap.week,
                                    today = date,
                                    maxWeek = maxWeekState,
                                )
                            } else {
                                1
                            }
                        },
                    ),
                    cache = edu.swun.aci.app.data.FileEmptyRoomCache(applicationContext),
                )
                withContext(Dispatchers.IO) {
                    readout.emptyRooms(query, now)
                }
            },
            // 加载器引用必须稳定：宿主每次重组都新建 lambda 会让 ScoresScreen / CalendarScreen
            // 重置 asyncReadout，闪回「暂未同步」并重发请求。
            scoreTermsLoader = scoreTermsLoader,
            examsLoader = examsLoader,
            scoresLoaderAsync = scoresLoaderAsync,
            creditSummaryLoader = creditSummaryLoader,
            creditTargets = creditTargetsState,
            onSetCreditTarget = { category, target ->
                val next = if (target == null || target <= 0.0) {
                    creditTargetsState - category
                } else {
                    creditTargetsState + (category to target)
                }
                creditTargetsState = next
                uiPrefs.creditTargets = edu.swun.aci.campus.scores.CreditTargetsCodec.encode(next)
            },
            calendarBuildAsync = calendarBuildAsync,
            scoreReminderTermId = scoreReminderTermIdState,
            loginCommittedCount = loginCommittedCountState,
        )
        // 「课程标签与学分」改类型：一项一行的选择框，当前项标「当前」。
        // pendingCourseType 是唯一的状态源：它变化时把请求交给控制器，选值、
        // 取消、点遮罩与返回键都通过同一个 objectId 关闭，不再各自声明一层窗口。
        val courseType = pendingCourseType
        LaunchedEffect(courseType) {
            val course = courseType ?: return@LaunchedEffect
            val resolved = CourseKindResolver.resolve(course, courseOverridesState[course])
            val cur = resolved.kind
            popups.show(
                DialogRequest(
                    objectId = COURSE_TYPE_POPUP,
                    title = course + " · 类型",
                    dismissLabel = "取消",
                    onConfirm = {},
                    onCancel = { pendingCourseType = null },
                    body = {
                        Column(
                            Modifier
                                .heightIn(max = 320.dp)
                                .verticalScroll(rememberScrollState()),
                        ) {
                            InsightEngine.CourseKind.entries.forEach { kind ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clip(RoundedCornerShape(10.dp))
                                        .clickable {
                                            val prev = courseOverridesState[course]
                                            courseOverridesState = courseOverridesState + (
                                                course to (prev ?: InsightEngine.CourseLabelOverride())
                                                    .copy(type = InsightEngine.kindKey(kind))
                                                )
                                            persistCourseOverrides()
                                            pendingCourseType = null
                                            // 选值本身就是关闭动作，不经过底部按钮。
                                            popups.dismiss(COURSE_TYPE_POPUP)
                                        }
                                        .padding(vertical = 12.dp, horizontal = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    val label = if (kind == cur) {
                                        InsightEngine.courseKindLine(kind, resolved.source)
                                    } else {
                                        kind.label
                                    }
                                    Text(label, color = AppColors.Ink, fontSize = 14.sp, modifier = Modifier.weight(1f))
                                    if (kind == cur) {
                                        Text("当前", color = AppColors.NavActive, fontSize = 12.5.sp)
                                    }
                                }
                            }
                        }
                    },
                ),
            )
        }
        // 课表点一门课：「课程档案」底部抽屉（原型 lessonSheet 的 arch 档）。
        courseSheet?.let { course ->
            edu.swun.aci.app.ui.app.CourseArchiveSheet(
                course = course,
                credits = creditsByNameState[course.kcm],
                onDismiss = {
                    courseSheet = null
                    courseSheetFocus = null
                },
                triggerFocus = courseSheetFocus,
            )
        }
        // 首页点今日课表一行：「这一节的签到进度」底部抽屉（原型 prog 档）。
        todaySheet?.let { course ->
            val clock = LocalDateTime.now()
            val today = clock.toLocalDate()
            val room = courseRoomPresentation(
                configState.roomRegistry().verdict(course.room, allowFallback = false),
            )
            edu.swun.aci.app.ui.app.TodayProgressSheet(
                course = course,
                week = cachedWeek,
                dayIndex = todayIndex,
                guardOn = formDutyEnabled,
                room = room,
                signed = signOccurrences.any {
                    it.courseName == course.name && it.date == today
                },
                pollSeconds = pollSecondsText(),
                nowMinutes = clock.hour * 60 + clock.minute,
                onDismiss = { todaySheet = null },
                onPickRoom = {
                    todaySheet = null
                    openBuildingMap(course.room, fromCourseSheet = true)
                },
            )
        }
        // 进度抽屉里的选点：关掉进度抽屉后，打开和「我的 · 教学楼位置」同一张地图。
        // 入口按钮随进度抽屉一起消失，没有可回归的触发控件，焦点交给宿主按程序化入口处理。
        sheetMapRoom?.let { room ->
            BuildingMapSheet(room) {
                sheetMapRoom = null
                mapPickerFocus = null
            }
        }
        CoordinateOverrideHost()
        val reportInput = pendingIssueReport
        if (reportInput != null) {
            edu.swun.aci.app.ui.app.IssueReportDialog(
                baseInput = reportInput,
                onMessage = { msg -> showToast(msg) },
                onDismiss = { pendingIssueReport = null },
            )
        }
        // 损坏横幅在三页壳同样必须出现：真实值读不出来不能装成「空」。
        // 正文可能很长（哪一份状态、哪个字段、原始异常），放进可滚动的内容槽，
        // 保证「知道了」不会被顶出屏幕。
        val corruptMessage = corruptStateMessage
        LaunchedEffect(corruptMessage) {
            val message = corruptMessage ?: return@LaunchedEffect
            popups.show(
                DialogRequest(
                    objectId = CORRUPT_STATE_POPUP,
                    title = "本地状态已损坏",
                    confirmLabel = "知道了",
                    onConfirm = { corruptStateMessage = null },
                    onCancel = { corruptStateMessage = null },
                    body = {
                        Text(
                            text = message,
                            color = AppColors.Ink3,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            modifier = Modifier
                                .heightIn(max = 320.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(start = 24.dp, end = 24.dp, bottom = 4.dp),
                        )
                    },
                ),
            )
        }
    }

    /**
     * 当前教学周：用原始同步周次 [syncedWeekState] 按今天重算。
     *
     * [cachedWeek] 已经是算过一次的展示周。再把它当同步周次会把跨过的周一加第二次，
     * 首页、课表「回到今天」和闹钟就不是同一周（#126 评审 P0）。
     */
    private fun currentTeachingWeek(): Int {
        val syncedOn = syncedOnState
        val rawWeek = syncedWeekState
        if (syncedOn == null || rawWeek == null) return cachedWeek
        return edu.swun.aci.signer.TeachingWeek.current(
            edu.swun.aci.signer.TeachingWeek.LoadedWeek(
                syncedOn = syncedOn,
                syncedWeek = rawWeek,
                resolvedWeek = cachedWeek,
            ),
            LocalDate.now(),
            maxWeekState,
        )
    }

    /** 今日课表行：按当前周过滤、按起始节排序，时间用民大节次表（纯函数在 ui/app/TodayRows.kt）。 */
    private fun todayCourseRows(todayIndex: Int): List<edu.swun.aci.app.ui.app.TodayCourse> =
        edu.swun.aci.app.ui.app.buildTodayRows(semesterState, currentTeachingWeek(), todayIndex)

    /**
     * 本机全部已签记录换算成「哪门课、哪一天」。
     *
     * 今日进度与首页已签计数都用这一份：同一个事实两处各读一次磁盘，迟早会出现
     * 「抽屉说签了、首页说没签」这种自相矛盾。读失败不吞：界面显示为空，
     * 但 `recordCorruption` 已经在别处把损坏横幅挂出来了。
     */
    private var signOccurrences by mutableStateOf<List<edu.swun.aci.signer.CourseArchivePlanner.SignedOccurrence>>(
        emptyList(),
    )

    /** 重读已签记录（签到成功 / 回到前台 / 换日都会调）。 */
    private fun reloadSignOccurrences() {
        scope.launch {
            val records = try {
                withContext(Dispatchers.IO) { (stateStore as DataStoreStateStore).loadAllSignRecords() }
            } catch (e: CorruptionException) {
                recordCorruption("读取已签记录", e)
                return@launch
            }
            val zone = ZoneId.systemDefault()
            signOccurrences = records.map { record ->
                edu.swun.aci.signer.CourseArchivePlanner.SignedOccurrence(
                    courseName = record.courseName,
                    date = java.time.Instant.ofEpochMilli(record.signedAtEpochMillis).atZone(zone).toLocalDate(),
                )
            }
        }
    }

    /**
     * 取消 [scope]。
     *
     * 为什么必须在这里收：多个入口用 scope.launch 触发排程 / 对账，那些协程持有
     * Activity 引用。不取消的话 Activity 被系统回收后仍会被强引用住（还有可能在已
     * 销毁的实例上写 statusText），表现为旋转屏幕 / 反复进出后内存一路涨。
     */
    override fun onDestroy() {
        lifecycle.removeObserver(foregroundObserver)
        unregisterReceiver(widgetPinReceiver)
        // 前台同步的离屏 WebView 也必须收：Activity 没了它不该继续活着。
        foregroundProbe?.destroy()
        foregroundProbe = null
        scope.cancel()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        // 解锁回来重读日志：这就是「没有 adb logcat 也能看到刚才几轮」的入口。
        logRefreshTick++
        // 今日进度与首页已签计数读的也是这份记录：后台签完回到前台，它必须跟着变。
        reloadSignOccurrences()
        // 用户可能刚在桌面上加/删了组件：回到前台重数一次。
        refreshWidgetState()
        // 用户从「允许安装未知应用」设置页返回后，若已授权则继续拉起安装器。
        inAppApkUpdater.onResume()
    }

    /**
     * 「我的 · 桌面小组件」的一份快照：四个形态各放了几个、这台设备支不支持直接固定。
     *
     * 读系统服务，不能放进纯投影；入口行与弹层只消费 [widgetInventoryState]。
     */
    private fun refreshWidgetState() {
        val inventory = edu.swun.aci.app.widget.WidgetInventory.read(this)
        widgetInventoryState = inventory
        // 已经在系统里落地的形态，不用再靠乐观值撑着了。
        widgetPendingState = inventory.unsettledPending(widgetPendingState)
    }

    /**
     * 点通知回到已打开的 Activity 时走这里（清单里 launchMode 是 singleTop）。
     *
     * 必须同时覆写 onCreate 与它：只写 onCreate 时，应用已在后台的情况下点通知
     * **不会**重新走 onCreate，深链就被静默丢弃。
     */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        applyDeepLink(intent)
        applySharedText(intent)
    }

    /**
     * 把通知里的深链 extra 落到界面上。
     *
     * 解析本身是纯函数（[deepLinkTargetFromIntent]），所以三种目标都能在 JVM 单测里
     * 断言，不需要真机点通知。教室类深链还必须**预选**那一条教室（否则用户点进来
     * 还得自己在一堆行里找）。
     */
    private fun applyDeepLink(intent: Intent?) {
        if (intent == null) return
        if (intent.hasExtra(AndroidClockInNotifier.EXTRA_OPEN_LATE_CLOCK_IN)) {
            // 晚打卡通知没有独立的页面，落到首页同一张详情弹层（#355 US 51 / 52）。
            lateCheckInOpenRequested = true
            // 消费掉：配置变更重建 Activity 时不再重复弹。
            intent.removeExtra(AndroidClockInNotifier.EXTRA_OPEN_LATE_CLOCK_IN)
        }
        // debug 指令（#264）与通知深链共用同一个入口，但只有 debug 构建会解析。
        if (BuildConfig.DEBUG) {
            if (handleDebugCommand(intent)) return
        }
        val kind = intent.getStringExtra(NotificationDeepLinks.EXTRA_TARGET_KIND)
        val arg = intent.getStringExtra(NotificationDeepLinks.EXTRA_TARGET_ARG)
        val target = deepLinkTargetFromIntent(kind, arg)
        selectedTab = target.tab
        pioneerVisible = false
        when (target.screen) {
            NotifyScreen.LOGIN -> {
                mainTab = edu.swun.aci.app.ui.app.MainTab.ME
                overlay = edu.swun.aci.app.ui.app.Overlay.LOGIN
                pendingMeSub = null
            }
            NotifyScreen.PERMISSIONS -> {
                mainTab = edu.swun.aci.app.ui.app.MainTab.ME
                overlay = edu.swun.aci.app.ui.app.Overlay.NONE
                pendingMeSub = MeSub.PERMS
            }
            NotifyScreen.SETTINGS -> {
                mainTab = edu.swun.aci.app.ui.app.MainTab.ME
                overlay = edu.swun.aci.app.ui.app.Overlay.NONE
                pendingMeSub = when (target.section) {
                    edu.swun.aci.app.seat.AndroidSeatNotifier.SEAT_RECEIPTS_SECTION -> MeSub.SEAT_RECEIPTS
                    edu.swun.aci.app.seat.AndroidSeatNotifier.SEAT_DEEP_LINK_SECTION -> MeSub.SEAT
                    else -> MeSub.GUARD
                }
            }
            NotifyScreen.ROOMS -> {
                mainTab = edu.swun.aci.app.ui.app.MainTab.ME
                overlay = edu.swun.aci.app.ui.app.Overlay.NONE
                pendingMeSub = MeSub.ROOMS
                val roomName = target.roomName
                if (roomName != null) openBuildingMap(roomName, fromCourseSheet = false)
            }
            NotifyScreen.TODAY -> {
                mainTab = edu.swun.aci.app.ui.app.MainTab.HOME
                overlay = edu.swun.aci.app.ui.app.Overlay.NONE
                pendingMeSub = null
            }
            NotifyScreen.SIGN_FAILURES -> {
                mainTab = edu.swun.aci.app.ui.app.MainTab.HOME
                overlay = edu.swun.aci.app.ui.app.Overlay.NONE
                pendingMeSub = null
                // 失败事实由 AppRoot 在读到之后决定：还有 OPEN 失败就展开浮窗，
                // 全部解决/过期则显示「已补签成功」。
                pendingSignFailureOpenSource = edu.swun.aci.app.ui.app.SignFailurePopupSource.NOTIFICATION
                pendingSignFailureOpen = target.openSignFailures
            }
        }
        statusText = when (target.screen) {
            NotifyScreen.LOGIN -> "来自通知：请到登录页核对账号。"
            NotifyScreen.PERMISSIONS -> "来自通知：请检查权限。"
            NotifyScreen.SETTINGS -> when (target.section) {
                edu.swun.aci.app.seat.AndroidSeatNotifier.SEAT_RECEIPTS_SECTION -> "来自通知：我的图书馆预约。"
                edu.swun.aci.app.seat.AndroidSeatNotifier.SEAT_DEEP_LINK_SECTION -> "来自通知：图书馆座位。"
                else -> "来自通知：请检查自动值守。"
            }
            NotifyScreen.ROOMS -> ServiceRuntimeLogic.roomPickerPrompt(target.roomName ?: "未知教室")
            NotifyScreen.TODAY -> "来自通知：今日值守状态已刷新。"
            NotifyScreen.SIGN_FAILURES -> "来自通知：签到失败列表。"
        }
        logRefreshTick++
    }

    /**
     * 取件码功能是否对当前安装包可见（#13）。
     *
     * debug 构建或手动开了 `FLAG_DEBUGGABLE` 的测试包才为真；release 正式包为假。
     * 「我的」入口、系统分享处理与驿站全屏页共用这一份判定，避免三处各写一套。
     */
    private val pickupEntryVisible: Boolean
        get() = PickupCodePolicy.entryVisible(
            debugBuild = BuildConfig.DEBUG,
            applicationDebuggable = (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0,
        )

    /**
     * 系统分享（`ACTION_SEND` + `text/plain`）到本应用（#13）。
     *
     * 准入判定全在纯函数 [PickupCodePolicy.sharedTextDecision]：入口不可见（release）、
     * 非分享动作、非纯文本、空内容都直接忽略；超长文本明确提示但不解析。
     * 分享原文不写任何日志；消费后从 intent 移除，避免 Activity 重建时再导入一次。
     */
    private fun applySharedText(intent: Intent?) {
        if (intent == null) return
        val text = try {
            // 富文本分享（Spanned）用 getStringExtra 会直接丢掉：读 CharSequence 再转纯文本。
            intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
        } catch (_: Exception) {
            // extra 不是文本（异常调用）：按不可用处理，不让它崩溃。
            null
        }
        when (
            val decision = PickupCodePolicy.sharedTextDecision(
                isSendAction = intent.action == Intent.ACTION_SEND,
                mimeType = intent.type,
                text = text,
                entryVisible = pickupEntryVisible,
            )
        ) {
            is SharedTextDecision.Accept -> {
                pickupSharedText = decision.text
                intent.removeExtra(Intent.EXTRA_TEXT)
            }

            SharedTextDecision.RejectedTooLong -> {
                showToast("分享的内容太长，没有导入。请只分享一条快递通知。")
                intent.removeExtra(Intent.EXTRA_TEXT)
            }

            SharedTextDecision.Ignore -> Unit
        }
    }

    /**
     * adb 直接触发签到失败链路（#264）。
     *
     * 只在 debug 构建生效：调用点在 [applyDeepLink] 的 `if (BuildConfig.DEBUG)` 里，
     * 函数自身再守一次，release 连解析都不会发生。解析是纯函数
     * [DebugIntentCommands.parse]，这里只做动作分发。
     *
     * 副作用全部复用现有接缝：[DebugSignFailureInjection]、`refreshSignFailures`
     * 与通知深链同一条 `pendingSignFailureOpen` 打开路径；指令不进入签到控制流。
     * 返回 true 表示这条 intent 是 debug 指令，已消费，不再走通知深链。
     */
    private fun handleDebugCommand(intent: Intent): Boolean {
        if (!BuildConfig.DEBUG) return false
        val action = intent.getStringExtra(DebugIntentCommands.EXTRA_ACTION)
        val reason = intent.getStringExtra(DebugIntentCommands.EXTRA_REASON)
        val command = DebugIntentCommands.parse(
            action = action,
            reason = reason,
            debugBuild = BuildConfig.DEBUG,
        )
        if (command == null) {
            // 没有 action extra 不是 debug 指令，照常走通知深链。
            if (action == null) return false
            // 有 action 但解析不了：明确报拒绝，脚本才不会把「没执行」当超时。
            AcceptanceLog.event("command_rejected", "action=" + action + " reason=" + (reason ?: "none"))
            consumeDebugExtras(intent)
            return true
        }
        consumeDebugExtras(intent)
        when (command) {
            is DebugIntentCommand.Inject -> launchDebugCommand {
                if (DebugSignFailureInjection.inject(stateStore, command.reason) == null) {
                    AcceptanceLog.event("inject_rejected", "reason=" + command.reason.wire)
                }
            }
            DebugIntentCommand.Resolve -> launchDebugCommand {
                DebugSignFailureInjection.resolveInjected(stateStore)
            }
            DebugIntentCommand.Expire -> launchDebugCommand {
                DebugSignFailureInjection.expireInjected(stateStore)
            }
            DebugIntentCommand.Clear -> launchDebugCommand {
                DebugSignFailureInjection.clear(stateStore)
            }
            // 打开浮窗不另写一套：复用通知深链的待办标志，由 AppRoot 按同一份事实展开。
            // 来源标成 DEBUG，验收脚本只认 `popup_opened trigger=debug`（#264 评审 P1-1）。
            DebugIntentCommand.OpenPopup -> {
                pendingSignFailureOpenSource = edu.swun.aci.app.ui.app.SignFailurePopupSource.DEBUG
                pendingSignFailureOpen = true
            }
            // 演示课表必须同步写完：onCreate 随后就会读偏好与学期缓存，异步写会读到旧状态。
            // 已经在运行时从 onNewIntent 到达，写完重建 Activity 让组合重新加载演示状态。
            DebugIntentCommand.SeedDemo -> {
                if (DebugScheduleSeed.seed(applicationContext)) {
                    DebugScheduleSeed.seedEcard(ecardReader)
                    // 旧安装残留的待播放引导会盖住刚解锁的壳层；启动壳是引导存储的合法持有者。
                    functionGuideStore.clearPending()
                    AcceptanceLog.event("demo_seeded")
                    if (createCompleted) recreate()
                }
            }
        }
        return true
    }

    /**
     * 消费掉本次 intent 里的 debug extras，配置变更重建 Activity 时不会重复执行。
     *
     * 已知限制（#264 评审 P2-4）：`removeExtra` 只改内存里的 Intent。进程被杀后，
     * 系统从最近任务恢复时可能重投 `am start` 的原始 extras，指令会再执行一次；
     * 这是 debug-only 的边角，验收脚本应在每条指令后重新 `am force-stop` 或重新安装。
     */
    private fun consumeDebugExtras(intent: Intent) {
        intent.removeExtra(DebugIntentCommands.EXTRA_ACTION)
        intent.removeExtra(DebugIntentCommands.EXTRA_REASON)
    }

    /** debug 指令的 IO 半段：失败只写一条日志，不让 adb 验收把应用打崩。 */
    private fun launchDebugCommand(block: suspend () -> Unit) {
        scope.launch {
            try {
                withContext(Dispatchers.IO) { block() }
                refreshSignFailures()
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                AcceptanceLog.warning("command_failed", e.message ?: e.javaClass.simpleName)
            }
        }
    }

    @Composable
    private fun PoCContent(ledger: edu.swun.aci.app.data.DutyRuntimeLedger) {
        val entry = fullScreenEntry
        if (entry != null) {
            FullScreenWebPage(initialUrl = entry, onExit = { fullScreenEntry = null }, onStatus = { statusText = it })
            return
        }
        // 冷启动的第一件事：把进程内账本对齐到落盘值，再做一次前台对账。
        LaunchedEffect(Unit) {
            try {
                withContext(Dispatchers.IO) { stateStore.syncDutyRuntimeNotifier() }
            } catch (e: CorruptionException) {
                recordCorruption("读取运行时账本", e)
            }
            reconcileDutyForeground()
        }
        // 前台 ticker：只在开关打开且页面至少到 STARTED 时跑，每 3 秒推进一次 now。
        LaunchedEffect(formDutyEnabled, lifecycleStarted) {
            if (!formDutyEnabled || !lifecycleStarted) return@LaunchedEffect
            while (true) {
                nowEpochMillis = System.currentTimeMillis()
                delay(TICK_MILLIS)
            }
        }
        LaunchedEffect(logRefreshTick) { loadPioneerState() }
        // 先锋面板是一个**独立入口**（从「我的」各项进入），必须有返回：
        // 系统返回键与顶部「‹ 返回」都回到三页壳，而不是退出应用（#126）。
        BackHandler { pioneerVisible = false }
        Column(modifier = Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(
                        onClick = { pioneerVisible = false },
                        modifier = Modifier.height(40.dp),
                    ) { Text("‹ 返回") }
                    Spacer(Modifier.width(4.dp))
                    Text("${AppIdentity.DISPLAY_NAME} · 先锋验收面板", style = MaterialTheme.typography.titleLarge)
                }
                Spacer(Modifier.height(6.dp))
                Text(statusText, style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            }
            // 损坏横幅固定在 TabRow 之上：所有 Tab 都必须显示，且不能滚走。
            val corruption = corruptStateMessage
            if (corruption != null) {
                Surface(color = MaterialTheme.colorScheme.errorContainer) {
                    Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp)) {
                        Text(
                            "本地状态已损坏（未读出真实值）",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                        )
                        Text(corruption, style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer)
                    }
                }
            }
            androidx.compose.material3.HorizontalDivider()
            TabRow(selectedTabIndex = PioneerTab.entries.indexOf(selectedTab)) {
                PioneerTab.entries.forEach { tab ->
                    Tab(selected = selectedTab == tab, onClick = { selectedTab = tab },
                        text = { Text(tab.label, style = MaterialTheme.typography.labelMedium) })
                }
            }
            // 先锋面板与三页壳共用同一份判定输入：同一帧里不再是两套「现在是什么状态」（P2 #8）。
            val dutyInput = dutyInput(ledger)
            val dutyStatus = DutyStatusEngine.evaluate(dutyInput)
            Column(modifier = Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()).padding(16.dp)) {
                when (selectedTab) {
                    PioneerTab.TODAY -> TodaySection(dutyInput, dutyStatus)
                    PioneerTab.ROOMS_CONFIG -> RoomsConfigSection()
                    PioneerTab.RECORDS -> RecordsSection()
                    PioneerTab.AUTH_PROBE -> AuthProbeSection()
                }
            }
        }
    }

    @Composable
    private fun CorruptDetailDialog(popups: PopupController) {
        if (!showCorruptDialog) return
        // 细节正文可能包含整段异常，放进可滚动的内容槽，按钮区始终留在屏幕内。
        LaunchedEffect(Unit) {
            popups.show(
                DialogRequest(
                    objectId = CORRUPT_DETAIL_POPUP,
                    title = "本地状态损坏细节",
                    confirmLabel = "知道了",
                    onConfirm = { showCorruptDialog = false },
                    onCancel = { showCorruptDialog = false },
                    body = {
                        Text(
                            text = corruptDetailText
                                ?: "没有更多细节。建议：先确认当前没有正在值守的时段，" +
                                "再到系统设置里清除本应用数据，然后重新登录并保存凭据。",
                            color = AppColors.Ink3,
                            fontSize = 13.sp,
                            lineHeight = 19.sp,
                            modifier = Modifier
                                .heightIn(max = 320.dp)
                                .verticalScroll(rememberScrollState())
                                .padding(start = 24.dp, end = 24.dp, bottom = 4.dp),
                        )
                    },
                ),
            )
        }
    }

    /**
     * 「今日控制」：**1 个开关** + 值守状态卡片 + 局部告警 + 今日课表。
     *
     * 这里刻意不再有任何手动同步者或刷新按钮：它们把「自动值守」变成了
     * 「用户替自动服务打下手」，而且点了之后状态还得靠人自己判断。
     */
    @Composable
    private fun TodaySection(
        dutyInput: DutyInput,
        dutyStatus: DutyStatus,
    ) {
        val now = dutyInput.now
        val active = ServiceRuntimeLogic.selectActiveSnapshot(
            snapshotState, yesterdaySnapshotState, now,
        ) ?: fallbackSnapshotState
        val card = buildDutyStatusCard(
            status = dutyStatus,
            warnings = DutyStatusEngine.localWarnings(dutyInput),
        )

        SectionTitle("权限与状态总览")
        Text(permissionSummary, style = MaterialTheme.typography.bodySmall)
        Text("已存凭据状态：" + credentialState, style = MaterialTheme.typography.bodySmall)
        Text("设备标识：" + deviceIdState, style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))

        // 唯一的总开关：允许在任何前置条件缺失时打开（开关保持 ON，卡片告诉用户缺什么）。
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("自动值守总开关", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Switch(checked = formDutyEnabled, onCheckedChange = { saveDutyEnabled(it) })
        }
        Text("关闭后立刻停止正在运行的值守并取消全部后台排程。", style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(12.dp))

        SectionTitle("值守状态")
        Surface(
            color = if (card.blocked) MaterialTheme.colorScheme.errorContainer else MaterialTheme.colorScheme.surfaceVariant,
        ) {
            Column(modifier = Modifier.fillMaxWidth().padding(12.dp)) {
                Text(card.statusHeadline, style = MaterialTheme.typography.titleMedium)
                Text(card.statusDetail, style = MaterialTheme.typography.bodySmall)
                card.blockerCards.forEachIndexed { index, blockerCard ->
                    Spacer(Modifier.height(10.dp))
                    Text(
                        (if (index == 0) "需要先处理：" else "同时还有：") + blockerCard.cause,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    blockerCard.steps.forEachIndexed { stepIndex, step ->
                        Text((stepIndex + 1).toString() + ". " + step, style = MaterialTheme.typography.bodySmall)
                    }
                    val action = blockerCard.action
                    if (action != null) {
                        Button(
                            modifier = Modifier.fillMaxWidth(),
                            onClick = { performDutyAction(action) },
                        ) { Text(actionLabel(action)) }
                    }
                }
            }
        }
        Spacer(Modifier.height(8.dp))

        // 局部告警：不阻塞值守，但必须让人看见（通知权限 / 电池白名单 / 待配教室）。
        card.warnings.forEach { banner ->
            Surface(color = MaterialTheme.colorScheme.secondaryContainer) {
                Column(modifier = Modifier.fillMaxWidth().padding(10.dp)) {
                    Text(banner.message, style = MaterialTheme.typography.bodySmall)
                    val action = banner.action
                    if (action != null) {
                        TextButton(onClick = { performDutyAction(action, banner.roomName) }) {
                            Text(actionLabel(action))
                        }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }

        Spacer(Modifier.height(12.dp))
        SectionTitle("今日课表与签到时间快照")
        if (active == null) {
            Text("还没有今日课表：打开自动值守后会立刻在后台同步。", style = MaterialTheme.typography.bodySmall)
        } else {
            Text("日期：" + active.date + " · 学期：" + active.term + " · 周次：" + active.week, style = MaterialTheme.typography.bodySmall)
            active.todayCourses.forEach { course ->
                val registry = configState.roomRegistry()
                val label = debugRoomLabel(registry.verdict(course.jasmc, configState.allowFallback))
                Text("· " + course.kcm + " / " + course.jasmc + " · " + label, style = MaterialTheme.typography.bodySmall)
            }
            active.spans.forEach { span -> Text(formatSpanSummary(span, configState.roomRegistry(), now), style = MaterialTheme.typography.bodySmall) }
        }
        Spacer(Modifier.height(24.dp))
    }

    @Composable
    private fun RoomsConfigSection() {
        val confirmRows = roomConfirmRows(configState, null)
        SectionTitle("地点清单（调试）")
        Text(
            roomConfirmSummary(confirmRows) +
                "行内能否签按当前规则判定；内置楼栋按教学楼位置直接签，手动绑定来自地图选点。",
            style = MaterialTheme.typography.bodySmall,
        )
        confirmRows.forEach { row ->
            Row(verticalAlignment = Alignment.CenterVertically) {
                val bindingNote = row.binding?.let { " · " + bindingGranularityNote(it) }.orEmpty()
                Text(
                    row.roomName + " · " + row.sourceLabel + " · " + row.coordText + bindingNote +
                        " · " + roomConfirmStatusLabel(row),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                // 绑定规则行已经绑好，不再提供选点：它没有具体教室名，重选会把粒度猜错。
                if (!row.isBindingRule) {
                    val roomState = courseRoomPresentation(
                        configState.roomRegistry().verdict(row.roomName, allowFallback = false),
                    )
                    if (roomState.editable) {
                        TextButton(onClick = { openBuildingMap(row.roomName, fromCourseSheet = false) }) { Text("地图选点") }
                    }
                }
            }
        }
        Spacer(Modifier.height(16.dp))
        SectionTitle("策略、自动重登与调度参数")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("自动重登", style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
            Switch(checked = formAutoRelogin, onCheckedChange = { enabled ->
                formAutoRelogin = enabled
                configFormDirty = true
                // 打开自动重登是个**真实修复信号**：专门解除「自动重登没开」这条会话阻塞。
                // 其它原因（没存凭据 / 被拒 / 密文损坏）不归它管，见 RuntimeLedgerRecorder。
                if (enabled) scope.launch { RuntimeLedgerRecorder.onAutoReloginEnabled(stateStore) }
            })
        }
        Text("自动重登只在一次同步 / 一个窗口里最多提交 1 次登录表单；被拒不会清掉本地凭据。", style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(modifier = Modifier.fillMaxWidth(), value = formMorningSync, onValueChange = { formMorningSync = it; configFormDirty = true }, label = { Text("早间同步时刻 HH:mm") }, singleLine = true)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("无课时静默", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            Switch(checked = formSilentWhenNoClass, onCheckedChange = { formSilentWhenNoClass = it; configFormDirty = true })
        }
        Text("允许的签到方式", style = MaterialTheme.typography.bodySmall)
        Row {
            Checkbox(checked = formAcceptGeneral, onCheckedChange = { formAcceptGeneral = it; configFormDirty = true })
            Text("普通", style = MaterialTheme.typography.bodySmall)
            Checkbox(checked = formAcceptNumber, onCheckedChange = { formAcceptNumber = it; configFormDirty = true })
            Text("数字", style = MaterialTheme.typography.bodySmall)
            Checkbox(checked = formAcceptScan, onCheckedChange = { formAcceptScan = it; configFormDirty = true })
            Text("扫码", style = MaterialTheme.typography.bodySmall)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text("允许兜底坐标", style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            Switch(checked = formAllowFallback, onCheckedChange = { formAllowFallback = it; configFormDirty = true })
        }
        OutlinedTextField(modifier = Modifier.fillMaxWidth(), value = formFallbackLat, onValueChange = { formFallbackLat = it; configFormDirty = true }, label = { Text("兜底纬度") }, singleLine = true)
        OutlinedTextField(modifier = Modifier.fillMaxWidth(), value = formFallbackLng, onValueChange = { formFallbackLng = it; configFormDirty = true }, label = { Text("兜底经度") }, singleLine = true)
        OutlinedTextField(modifier = Modifier.fillMaxWidth(), value = formFallbackAcc, onValueChange = { formFallbackAcc = it; configFormDirty = true }, label = { Text("兜底精度（米）") }, singleLine = true)
        NumberField("课前分钟（before）", formBefore) { formBefore = it; configFormDirty = true }
        NumberField("课后分钟（after）", formAfter) { formAfter = it; configFormDirty = true }
        NumberField("唤醒提前量（wakeLead）", formWakeLead) { formWakeLead = it; configFormDirty = true }
        NumberField("合并间隔（mergeGap）", formMergeGap) { formMergeGap = it; configFormDirty = true }
        NumberField("检查间隔 ms（pollInterval）", formPollInterval) { formPollInterval = it; configFormDirty = true }
        NumberField("检查间隔浮动 ms（pollJitter）", formPollJitter) { formPollJitter = it; configFormDirty = true }
        Button(modifier = Modifier.fillMaxWidth(), onClick = { showToast("正在保存全部参数…"); saveAllConfig() }) { Text("保存全部参数") }
        Spacer(Modifier.height(24.dp))

        // 地图选点（底部弹层）：非空即打开。请求交给根部宿主，这里只保留开关状态。
        val pickerRoom = mapPickerRoom
        if (pickerRoom != null) {
            BuildingMapSheet(pickerRoom) {
                mapPickerRoom = null
                mapPickerFocus = null
            }
        }
    }

    @Composable
    private fun NumberField(label: String, value: String, onChange: (String) -> Unit) {
        OutlinedTextField(modifier = Modifier.fillMaxWidth(), value = value, onValueChange = onChange, label = { Text(label) }, singleLine = true)
    }

    @Composable
    private fun RecordsSection() {
        SectionTitle("按日已签记录与事件汇总")
        Row(verticalAlignment = Alignment.CenterVertically) {
            Button(onClick = {
                logPageState = logPageState.previousDay()
                reloadLogTimeline()
            }) { Text("前一天") }
            Text("日期：" + logPageState.selectedDate, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            Button(onClick = {
                logPageState = logPageState.nextDay()
                reloadLogTimeline()
            }) { Text("后一天") }
            TextButton(onClick = {
                logPageState = logPageState.today(LocalDate.now())
                reloadLogTimeline()
            }) { Text("刷新") }
        }
        val summary = dailySummaryState
        // 今日控制旧记录区块同样走共享折叠口（#23）：只做展示变换，不动落盘。
        val foldedRecordEvents = DailyEventFold.fold(summary?.events.orEmpty())
        if (summary == null) {
            Text("尚未读取当日记录，点「刷新」加载。", style = MaterialTheme.typography.bodySmall)
        } else {
            Text("已签活动 " + summary.signedActivityIds.size + " 条 · 事件 " + foldedRecordEvents.size + " 条", style = MaterialTheme.typography.bodySmall)
        }
        dailyRecordsState.forEach { Text(formatSignRecordLine(it), style = MaterialTheme.typography.bodySmall) }
        foldedRecordEvents.forEach { Text(formatDailyEventLine(it), style = MaterialTheme.typography.bodySmall) }
        if (dailyRecordsState.isEmpty() && foldedRecordEvents.isEmpty()) {
            Text("这一天还没有已签记录或事件。", style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.height(16.dp))
        RecentLogSection()
    }

    @Composable
    private fun AuthProbeSection() {
        SectionTitle("1. 权限体检")
        Button(modifier = Modifier.fillMaxWidth(), onClick = {
            openOrRequestNotificationPermission()
        }) { Text("允许发送通知（签到结果要靠它）") }
        Spacer(Modifier.height(8.dp))
        Button(modifier = Modifier.fillMaxWidth(), onClick = { showToast("正在打开精确闹钟设置…"); openExactAlarmSettings() }) { Text("允许精确闹钟（到点唤醒才准）") }
        Spacer(Modifier.height(8.dp))
        Button(modifier = Modifier.fillMaxWidth(), onClick = { showToast("正在打开电池优化设置…"); requestIgnoreBatteryOptimizations() }) { Text("加入电池优化白名单（锁屏不被冻结）") }
        Spacer(Modifier.height(8.dp))
        Button(modifier = Modifier.fillMaxWidth(), onClick = { showToast("正在打开应用详情…"); openAppDetailSettings() }) { Text("打开应用详情（自启动 / 完全后台行为）") }
        Text("ColorOS / MIUI / HarmonyOS 还要在「应用详情 → 电池 → 允许完全后台行为」与「自启动管理」里放行。", style = MaterialTheme.typography.bodySmall)
        Spacer(Modifier.height(16.dp))
        SectionTitle("2. 登录教务（打开全屏页面手动完成登录）")
        Button(modifier = Modifier.fillMaxWidth(), onClick = { showToast("正在打开全屏教务页…"); fullScreenEntry = JwcUrl.JWC_MOBILE_ENTRY }) { Text("打开全屏教务页登录") }
        Spacer(Modifier.height(8.dp))
        Row {
            OutlinedButton(onClick = { showToast("正在打开教务首页…"); fullScreenEntry = JwcUrl.JWC_MOBILE_ENTRY }) { Text("进教务首页") }
            TextButton(onClick = { showToast("正在打开登录页…"); fullScreenEntry = CasLoginContract.CAS_LOGIN_URL }) { Text("直接进登录页") }
        }
        Spacer(Modifier.height(16.dp))
        SectionTitle("3. 可选的测试账密（加密保存在本机）")
        Text("只有需要用「自动重新登录」时才要填。密码加密保存在本机。", style = MaterialTheme.typography.bodySmall)
        OutlinedTextField(modifier = Modifier.fillMaxWidth(), value = usernameInput, onValueChange = { usernameInput = it }, label = { Text("测试账号") }, singleLine = true)
        OutlinedTextField(modifier = Modifier.fillMaxWidth(), value = passwordInput, onValueChange = { passwordInput = it }, label = { Text("测试密码") }, singleLine = true, visualTransformation = PasswordVisualTransformation())
        Row {
            Button(onClick = { showToast("正在加密保存…"); saveCredential() }) { Text("加密保存") }
            OutlinedButton(onClick = { showToast("正在清除已存凭据…"); clearCredential() }) { Text("清除已存凭据") }
        }
        Spacer(Modifier.height(16.dp))
        SectionTitle("4. 连接检查")
        Button(modifier = Modifier.fillMaxWidth(), onClick = {
            showToast("已启动连接检查（4 轮 × 15 秒）")
            statusText = "已启动连接检查（每 15 秒 1 轮，共 4 轮）。"
            ProbeForegroundService.start(this@MainActivity, ProbeForegroundService.MODE_PROBE)
        }) { Text("立即前台校验") }
        Spacer(Modifier.height(8.dp))
        Button(modifier = Modifier.fillMaxWidth(), onClick = {
            showToast("已启动：清登录信息 + 单次自动重新登录")
            statusText = "已启动：清旧登录信息并做一次自动重新登录。"
            ProbeForegroundService.start(this@MainActivity, ProbeForegroundService.MODE_RELOGIN)
        }) { Text("测试清旧登录信息 + 自动重新登录") }
        Spacer(Modifier.height(8.dp))
        Button(modifier = Modifier.fillMaxWidth(), onClick = { showToast("正在预约锁屏检查…"); scheduleLockScreenTest() }) { Text("预约 2 分钟后锁屏检查") }
        Spacer(Modifier.height(24.dp))
    }

    /**
     * 同步成功后补一次 `schedule/queryCourseInfo`，拿真实学分 / 学时。
     *
     * 真机实测（2026-12-01）：响应是 `data:[{kch,kcm,xf,xs,list:[…]}]`，
     * 没有教师字段。这里只落学分、学时；教师姓名由 `queryScheduleDetail` 另补，不在这里编造。
     * 每一轮结果都进 [edu.swun.aci.signer.CourseMetaSync]：**无论成功失败**都落一条可见
     * 运行事件；只有真的拿到数据才覆盖已存学分（#126 / #120 评审 M5 的静默 return）。
     */
    private suspend fun refreshCourseMeta(
        transport: edu.swun.aci.signer.PageTransport,
        term: String,
        maxWeek: Int,
    ) {
        if (term.isBlank()) {
            // 学期代号为空不是「没课」，是这次同步缺字段：同样要留痕。
            RecentRunLogStore.append(applicationContext, "课程元数据跳过：教务没有返回学期代号")
            return
        }
        // 实测：一次 queryCourseInfo 只回**当周有课**的课程组（2026-12-01 抓到 6 门，
        // 而整个学期是 12 门）。所以按周 1..maxWeek 各拉一次再合并，学分按 kch 去重。
        val weeks = edu.swun.aci.signer.CourseMetaSync.boundedWeeks(maxWeek)
        val rounds = ArrayList<edu.swun.aci.signer.CourseMetaSync.Round>(weeks)
        for (week in 1..weeks) {
            val round = try {
                val response = transport.fetch(
                    "schedule/queryCourseInfo",
                    "POST",
                    "{\"xnxqdm\":\"" + term + "\",\"skzc\":" + week + "}",
                )
                if (response.status !in 200..299) {
                    edu.swun.aci.signer.CourseMetaSync.classify(response.status, emptyList(), week)
                } else {
                    // 200 且列表为空 = 这一周没课，不是拉取失败。解析抛错仍走下面的 Failure。
                    val metas = edu.swun.aci.signer.CourseMetaParser.parse(response.body)
                    edu.swun.aci.signer.CourseMetaSync.classify(response.status, metas, week)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                edu.swun.aci.signer.CourseMetaSync.Round.Failure("第 " + week + " 周 " + e.javaClass.simpleName)
            }
            rounds.add(round)
        }
        val merged = edu.swun.aci.signer.CourseMetaSync.merge(rounds)
        if (merged.metas.isNotEmpty()) {
            withContext(Dispatchers.IO) {
                courseMetaStore.save(term, merged.metas, System.currentTimeMillis())
            }
            creditsByNameState = edu.swun.aci.signer.CourseMetaParser.creditsByCourseName(merged.metas)
        } else {
            // 一门都没拿到时不要把空表写进缓存（那会把上一次的好数据一起清掉），
            // 但界面必须知道「学分目前是近似值」，不能假装已就绪。
            creditsByNameState = emptyMap()
        }
        creditSyncDegradedState = merged.degraded
        // 成功与降级**都**落一条：这就是 #126 要求的「至少落盘可见运行事件」。
        RecentRunLogStore.append(applicationContext, merged.event)
        if (merged.degraded) {
            statusText = merged.event
        }
    }


    // 我的 · 二级页内容

    /**
     * 「我的」五个二级页的正文，版式照原型 `SUB`（index.html L2267 起），
     * 每一项都写进先锋版既有的配置 / 权限 / 探活 / 教室 / 账本接口，不做假开关。
     */
    @Composable
    private fun MeSubContents(
        sub: MeSub,
        open: (MeSub) -> Unit,
        closeAll: () -> Unit,
        versionName: String,
        appearance: Appearance,
        ui: edu.swun.aci.app.ui.app.AppUiState,
        debugBuild: Boolean,
    ) {
        when (sub) {
            MeSub.GUARD -> GuardSubContent(debugBuild = debugBuild)
            MeSub.SEAT, MeSub.SEAT_RECEIPTS -> edu.swun.aci.app.ui.seat.SeatSubContent(
                initialReservations = sub == MeSub.SEAT_RECEIPTS,
                onSessionChanged = { seatStatusState = edu.swun.aci.app.seat.SeatSessionHooks.onSessionState(it) },
                onBookingsChanged = { seatSummaryTick++ },
            )
            MeSub.ACCOUNT -> AccountStatusSubContent(ui)
            MeSub.PERMS -> PermsSubContent()
            MeSub.SIM -> SimSubContent()
            MeSub.ROOMS -> RoomsSubContent()
            MeSub.BUS -> CampusBusScreen(
                loader = BusBoardLoaders.from(
                    edu.swun.aci.campus.bus.BusReadouts(
                        source = edu.swun.aci.app.data.GatewayBusScheduleSource(
                            session = edu.swun.aci.app.web.NativeGatewayCampusSession(applicationContext),
                        ),
                        cache = edu.swun.aci.app.data.FileBusCache(applicationContext),
                        clock = edu.swun.aci.signer.Clock.system(),
                    ),
                ),
                onVerify = { appActions.onOpenLogin() },
            )
            MeSub.SEMESTER_INSIGHT -> edu.swun.aci.app.ui.app.SemesterInsightPage(insightHomeState())
            MeSub.TCONFIG -> TConfigSubContent(open)
            MeSub.INSIGHT -> InsightSubContent(open)
            MeSub.LOG -> LogSubContent()
            MeSub.APPEARANCE -> AppearanceSubContent(
                appearance = appearance,
                onSelect = appActions::onSelectAppearance,
            )
            MeSub.ABOUT -> AboutMePage(versionName)
        }
    }

    /**
     * 「我的 › 数据 › 学期洞察」需要的课表事实。
     *
     * 八张卡只读这些字段；首页不再持有洞察轮播状态，这个页面是唯一的消费点。
     */
    private fun insightHomeState(): edu.swun.aci.app.ui.app.HomeState =
        edu.swun.aci.app.ui.app.HomeState(
            greeting = "",
            dateLine = "",
            week = currentTeachingWeek(),
            maxWeek = maxWeekState,
            termName = termNameState,
            dutyEnabled = formDutyEnabled,
            duty = null,
            syncing = syncing,
            todayCourses = emptyList(),
            semester = semesterState,
            annualFee = annualFeeState,
            todayIndex = LocalDate.now().dayOfWeek.value,
            creditsByName = creditsByNameState,
            insightDays = insightDaysState,
            courseOverrides = courseOverridesState,
        )

    /** 「关于」走和其它二级页同一层。版本用壳上已经从 BuildConfig 读好的那一份。 */
    @Composable
    private fun AboutMePage(versionName: String) {
        val popups = edu.swun.aci.app.ui.app.popup.LocalPopupController.current
        AboutSubContent(
            versionName = versionName,
            termName = termNameState,
            loggedIn = loggedIn,
            onReadNotice = appActions::onOpenOnboard,
            onLogout = appActions::onLogout,
            onReplayGuide = appActions::onReplayGuide,
            update = updateChecker.state,
            onCheckUpdate = { scope.launch { updateChecker.checkManually() } },
            // 已知新版本时优先重开缓存弹窗：离线也能看说明、点「去下载」。
            onOpenAvailableUpdate = { manifest -> popups.show(updateDialog(manifest)) },
            onRecheckUpdate = { scope.launch { updateChecker.checkManually() } },
            onReportIssue = {
                openIssueReport(
                    errorType = "运行反馈",
                    errorDetail = "从设置/关于页发起问题反馈",
                )
            },
            onOpenUrl = ::openExternalPage,
        )
    }

    /** 采集脱敏诊断上下文并打开问题上报预览弹窗（#346）。 */
    private fun openIssueReport(
        errorType: String,
        errorDetail: String,
        optionalRoomName: String? = null,
        optionalCoordsText: String? = null,
    ) {
        scope.launch {
            pendingIssueReport = edu.swun.aci.app.report.IssueReportCollector.collect(
                context = this@MainActivity,
                stateStore = stateStore,
                config = configState,
                errorType = errorType,
                errorDetail = errorDetail,
                optionalRoomName = optionalRoomName,
                optionalCoordsText = optionalCoordsText,
            )
        }
    }

    /** 发现新版本对话框：正式包且清单含 APK 与 SHA-256 时支持应用内下载校验安装。 */
    private fun updateDialog(manifest: UpdateManifest): DialogRequest {
        val inAppSupported = inAppApkUpdater.canUseInAppUpdate(manifest)
        if (!inAppSupported) {
            return DialogRequest(
                objectId = "app.update.${manifest.versionCode}",
                title = "发现新版本 ${manifest.versionName}",
                message = manifest.notes.ifBlank { "本次更新没有附说明，请到 Release 页面查看。" },
                confirmLabel = "去下载",
                dismissLabel = "以后再说",
                body = {
                    UpdateDialogExtra(
                        pageUrl = manifest.pageUrl,
                        debugBuild = BuildConfig.DEBUG,
                        onCopy = { copyUpdateLink(manifest.pageUrl) },
                    )
                },
                onConfirm = {
                    openExternalPage(manifest.pageUrl)
                    updateChecker.snooze(manifest)
                },
                onCancel = { updateChecker.snooze(manifest) },
            )
        }
        inAppApkUpdater.reset()
        return DialogRequest(
            objectId = "app.update.${manifest.versionCode}",
            title = "发现新版本 ${manifest.versionName}",
            message = manifest.notes.ifBlank { "本次更新没有附说明，请到 Release 页面查看。" },
            confirmLabel = "立即下载更新",
            dismissLabel = "稍后再说",
            body = {
                InAppUpdateDialogExtra(
                    state = inAppApkUpdater.state,
                    debugBuild = BuildConfig.DEBUG,
                    onCancelDownload = { inAppApkUpdater.cancel() },
                    onOpenPermissionSettings = { inAppApkUpdater.openInstallPermissionSettings() },
                    onOpenBrowser = {
                        inAppApkUpdater.reset()
                        openExternalPage(manifest.pageUrl)
                        updateChecker.snooze(manifest)
                    },
                    onCopy = { copyUpdateLink(manifest.pageUrl) },
                )
            },
            onConfirm = {
                when (val current = inAppApkUpdater.state) {
                    is InAppUpdateState.NeedsInstallPermission -> {
                        inAppApkUpdater.openInstallPermissionSettings()
                    }
                    is InAppUpdateState.Failed -> {
                        openExternalPage(current.fallbackUrl)
                        updateChecker.snooze(manifest)
                    }
                    else -> {
                        inAppApkUpdater.start(manifest)
                    }
                }
            },
            onCancel = {
                inAppApkUpdater.cancel()
                updateChecker.snooze(manifest)
            },
        )
    }

    /** 应用内更新弹窗的进度、校验与权限引导区。 */
    @Composable
    private fun InAppUpdateDialogExtra(
        state: InAppUpdateState,
        debugBuild: Boolean,
        onCancelDownload: () -> Unit,
        onOpenPermissionSettings: () -> Unit,
        onOpenBrowser: () -> Unit,
        onCopy: () -> Unit,
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 4.dp)) {
            when (state) {
                is InAppUpdateState.Downloading -> {
                    val hasTotal = state.totalBytes > 0L
                    val progress = if (hasTotal) {
                        (state.bytesRead.toFloat() / state.totalBytes.toFloat()).coerceIn(0f, 1f)
                    } else {
                        null
                    }
                    if (progress != null) {
                        androidx.compose.material3.LinearProgressIndicator(
                            progress = { progress },
                            modifier = Modifier.fillMaxWidth(),
                            color = AppColors.NavActive,
                            trackColor = AppColors.Line,
                        )
                    } else {
                        androidx.compose.material3.LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = AppColors.NavActive,
                            trackColor = AppColors.Line,
                        )
                    }
                    Spacer(Modifier.height(6.dp))
                    val pctText = if (progress != null) " ${(progress * 100).toInt()}%" else ""
                    Text(
                        "正在下载安装包…$pctText",
                        color = AppColors.Ink2,
                        fontSize = 12.sp,
                    )
                    Text(
                        "取消",
                        color = AppColors.NavActive,
                        fontSize = 13.sp,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                        modifier = Modifier
                            .clickable(onClick = onCancelDownload)
                            .padding(vertical = 8.dp),
                    )
                }
                is InAppUpdateState.Verifying -> {
                    Text(
                        "正在校验安装包…",
                        color = AppColors.Ink2,
                        fontSize = 12.sp,
                    )
                    Spacer(Modifier.height(4.dp))
                }
                is InAppUpdateState.NeedsInstallPermission -> {
                    Text(
                        "安装包已校验通过，请先允许本应用安装未知应用。",
                        color = AppColors.Ink2,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                    Text(
                        "去开启安装权限",
                        color = AppColors.NavActive,
                        fontSize = 13.sp,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                        modifier = Modifier
                            .clickable(onClick = onOpenPermissionSettings)
                            .padding(vertical = 8.dp),
                    )
                }
                is InAppUpdateState.Failed -> {
                    Text(
                        state.message,
                        color = AppColors.BadInk,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                    Text(
                        "改用浏览器下载",
                        color = AppColors.NavActive,
                        fontSize = 13.sp,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                        modifier = Modifier
                            .clickable(onClick = onOpenBrowser)
                            .padding(vertical = 8.dp),
                    )
                }
                else -> {
                    if (debugBuild) {
                        Text(
                            "正式版包名与调试包不同，签名不一致无法直接覆盖安装。",
                            color = AppColors.Ink3,
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                        )
                        Spacer(Modifier.height(4.dp))
                    }
                    Text(
                        "复制下载链接",
                        color = AppColors.NavActive,
                        fontSize = 13.sp,
                        fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                        modifier = Modifier
                            .clickable(onClick = onCopy)
                            .padding(vertical = 8.dp),
                    )
                }
            }
        }
    }

    /**
     * 更新弹窗的备选动作：把 Release 链接复制到剪贴板，手机浏览器打不开 GitHub 时
     * 也能把链接贴到别处打开。调试包另外显示一句安装提示。
     */
    @Composable
    private fun UpdateDialogExtra(
        pageUrl: String,
        debugBuild: Boolean,
        onCopy: () -> Unit,
    ) {
        Column(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 4.dp)) {
            if (debugBuild) {
                Text(
                    "正式版包名与调试包不同，签名不一致无法直接覆盖安装。",
                    color = AppColors.Ink3,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
                Spacer(Modifier.height(4.dp))
            }
            Text(
                "复制下载链接",
                color = AppColors.NavActive,
                fontSize = 13.sp,
                fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
                modifier = Modifier
                    .clickable(onClick = onCopy)
                    .padding(vertical = 8.dp),
            )
        }
    }

    /** 复制 Release 链接并轻提示；剪贴板服务取不到时退回 toast 告知链接。 */
    private fun copyUpdateLink(pageUrl: String) {
        try {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
            if (clipboard != null) {
                clipboard.setPrimaryClip(android.content.ClipData.newPlainText("更新下载链接", pageUrl))
                showToast("已复制下载链接")
                return
            }
        } catch (e: Exception) {
            // 继续走下面的兜底提示
        }
        showToast("复制失败，请手动访问 $pageUrl")
    }

    /** 用系统浏览器打开外部网页（更新页、GitHub 仓库 / 作者主页共用一条入口）。 */
    private fun openExternalPage(url: String) {
        try {
            startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        } catch (e: Exception) {
            showToast("没有可打开网页的应用，请手动访问 $url")
        }
    }

    private fun pollSecondsText(): Int = (formPollInterval.toLongOrNull() ?: 8000L).toInt() / 1000
    private fun jitterSecondsText(): Int = (formPollJitter.toLongOrNull() ?: 3000L).toInt() / 1000

    /**
     * 「自动值守」子页（Spec #41）：正式版只保留 4 个开关，拨动即落盘并触发排程 / 取消；
     * 不再有表单草稿、保存按钮与一致性提示；4 个节奏参数只在调试包可见。
     */
    @Composable
    private fun GuardSubContent(debugBuild: Boolean) {
        val cfg = configState
        val visibility = AutoGuardProjector.visibility(debugBuild)

        SubSection("值守")
        SubCard {
            visibility.switches.forEachIndexed { index, toggle ->
                SubSwitchRow(
                    title = toggle.title,
                    subtitle = if (toggle == AutoGuardSwitch.DUTY && !formDutyEnabled) {
                        "关着：不会自动签到，也不会排定时。"
                    } else {
                        toggle.subtitle
                    },
                    checked = when (toggle) {
                        AutoGuardSwitch.DUTY -> formDutyEnabled
                        AutoGuardSwitch.NOTIFY_ON_RESULT -> formNotifyOnResult
                        AutoGuardSwitch.ACCEPT_NUMBER -> formAcceptNumber
                        AutoGuardSwitch.ACCEPT_SCAN -> formAcceptScan
                    },
                    divider = index > 0,
                    modifier = if (toggle == AutoGuardSwitch.DUTY) {
                        // 功能引导第 4 步的落点：入口行与这里挂同一个锚点。
                        Modifier.guideAnchor(GuideStep.DUTY.id)
                    } else {
                        Modifier
                    },
                ) { value ->
                    // 拨动即生效：走唯一持久化入口，不再等用户按保存。
                    saveGuardToggle(toggle, value)
                }
            }
        }

        AutoGuardProjector.allMethodsOffHint(cfg)?.let { hint ->
            SubNote(hint)
        }

        if (visibility.rhythmParams.isNotEmpty()) {
            SubSection("节奏（仅调试包）")
            SubCard {
                visibility.rhythmParams.forEachIndexed { index, rhythm ->
                    val value = when (rhythm) {
                        AutoGuardRhythm.POLL_INTERVAL -> pollSecondsText().toString() + " 秒"
                        AutoGuardRhythm.POLL_JITTER -> "±" + jitterSecondsText() + " 秒"
                        AutoGuardRhythm.MORNING_SYNC -> formMorningSync
                        AutoGuardRhythm.WAKE_LEAD -> formWakeLead + " 分钟"
                    }
                    val options = when (rhythm) {
                        AutoGuardRhythm.POLL_INTERVAL -> listOf("5", "8", "15", "30").map { it + " 秒" }
                        AutoGuardRhythm.POLL_JITTER -> listOf("3", "5", "8").map { "±" + it + " 秒" }
                        AutoGuardRhythm.MORNING_SYNC -> listOf("06:30", "07:00", "07:30", "08:00")
                        AutoGuardRhythm.WAKE_LEAD -> listOf("5", "10", "15", "20", "30").map { it + " 分钟" }
                    }
                    SubPickRow(
                        rhythm.title,
                        value,
                        options,
                        divider = index > 0,
                    ) { picked ->
                        val text = when (rhythm) {
                            AutoGuardRhythm.POLL_INTERVAL ->
                                picked.dropLast(2).trim().toIntOrNull()?.let { (it * 1000).toString() } ?: picked
                            AutoGuardRhythm.POLL_JITTER ->
                                picked.replace("±", "").dropLast(2).trim().toIntOrNull()?.let { (it * 1000).toString() } ?: picked
                            AutoGuardRhythm.MORNING_SYNC -> picked
                            AutoGuardRhythm.WAKE_LEAD ->
                                picked.dropLast(2).trim().toIntOrNull()?.toString() ?: picked
                        }
                        saveGuardRhythm(rhythm, text)
                    }
                }
            }
            SubNote("这四项只给调试排障用，正式包使用默认节奏。")
        }
        SubGap(24)
    }

    /**
     * 「账号状态页」（Spec #41）：已登录点「教务账号」进入这里，展示四个真实字段，
     * 并抛三个动作：立即同步课表、重新验证密码（才进登录页）、退出登录 / 切换账号（二次确认）。
     */
    @Composable
    private fun AccountStatusSubContent(ui: edu.swun.aci.app.ui.app.AppUiState) {
        val backgroundSyncing = ui.duty?.status == DutyStatus.Syncing
        val projection = AccountStatusProjector.project(
            AccountStatusFacts(
                studentName = ui.studentName,
                studentId = ui.username,
                syncing = ui.syncing || backgroundSyncing,
                dutyEnabled = ui.home.dutyEnabled,
                lastSyncText = ui.lastSyncText,
            ),
        )
        SubSection("账号")
        SubCard {
            projection.fields.forEachIndexed { index, field ->
                SubInfoRow(
                    label = field.label,
                    value = field.value,
                    warn = field.tone == MeValueTone.WARN,
                    divider = index > 0,
                )
            }
        }
        SubGap(8)
        SubButton(
            text = if (projection.syncing) "正在同步课表…" else "立即同步课表",
            primary = true,
        ) {
            appActions.onRefreshSemester()
        }
        SubButton("重新验证密码（去登录）") {
            appActions.onOpenLogin()
        }
        val popups = edu.swun.aci.app.ui.app.popup.LocalPopupController.current
        SubButton("退出登录 / 切换账号") {
            popups.show(logoutConfirmRequest())
        }
        SubNote("重新验证密码才会打开登录页；退出登录会清除本机凭据、课表缓存并取消已排定的值守闹钟。")
        SubGap(24)
    }

    /** 退出登录二次确认：沿用既有对话框系统与既有退出清理路径。 */
    private fun logoutConfirmRequest(): DialogRequest = DialogRequest(
        objectId = "me.account.logout",
        title = "退出登录？",
        message = "会清除本机保存的教务凭据，课表缓存一并删除；已排定的值守闹钟会取消。",
        confirmLabel = "退出登录",
        dismissLabel = "再想想",
        confirmStyle = PopupActionStyle.DESTRUCTIVE,
        onConfirm = { appActions.onLogout() },
    )

    /**
     * 权限检查：原型 4 项；前三项读真值，第四项（自启动）只能引导。
     *
     * 四行的文案与徽标由 [permissionCard] 统一产出（#297）；这里只渲染和分发动作，
     * 不在 Composable 里拼任何徽标。
     */
    @Composable
    private fun PermsSubContent() {
        val card = permissionCard(
            notificationGranted = notificationGranted,
            exactAlarmGranted = exactAlarmGranted,
            batteryOptimizationIgnored = batteryOptimizationIgnored,
        )
        // 功能引导第 3 步在二级页上的落点：正文根节点。入口行与这里都注册锚点，
        // 二级页打开时后挂载的这一处压过入口行，退出后自动回落。
        Column(Modifier.guideAnchor(GuideStep.PERMISSIONS.id)) {
            SubSection("系统授权")
            SubCard {
                card.rows.forEachIndexed { index, row ->
                    SubRow(
                        row.title,
                        row.subtitle,
                        divider = index > 0,
                        onClick = { runPermissionAction(row.action) },
                    ) { SubBadgeArrow(row.badgeText, row.granted) }
                }
            }
            SubNote("这四项都是系统级权限，应用内开不了，点一行跳到系统设置对应页面；前三项回来自动变「已允许」。")
            SubGap(8)
            SubCard {
                SubInfoRow(
                    "已允许（可判定 " + card.grantableCount + " 项）",
                    card.grantedCount.toString() + " / " + card.grantableCount,
                )
            }
            SubGap(24)
        }
    }

    /** 权限行点击去向；与 [permissionCard] 的动作标识一一对应。 */
    private fun runPermissionAction(action: PermissionAction) {
        when (action) {
            PermissionAction.NOTIFICATION -> openOrRequestNotificationPermission()
            PermissionAction.EXACT_ALARM -> openExactAlarmSettings()
            PermissionAction.BATTERY_OPTIMIZATION -> requestIgnoreBatteryOptimizations()
            PermissionAction.AUTOSTART -> openAppDetailSettings()
        }
    }

    /** 测试模拟：原型两项，都是真请求。 */
    @Composable
    private fun SimSubContent() {
        SubSection("连接检查")
        SubCard {
            SubRow(
                "立即检查连接",
                "前台跑 4 轮 × 15 秒，确认能不能连上教务。",
                onClick = {
                    probeStatusText = LocalTime.now().let { t ->
                        String.format("%02d:%02d", t.hour, t.minute)
                    } + " 已启动前台校验（4 轮 × 15 秒）。"
                    ProbeForegroundService.start(this@MainActivity, ProbeForegroundService.MODE_PROBE)
                    showToast("已启动连接检查")
                },
            ) { Text("去 ›", color = AppColors.Ink5, fontSize = 13.sp) }
            SubRow(
                "预约 2 分钟后锁屏检查",
                "锁屏后看定时唤醒能不能真的把请求打出去。",
                divider = true,
                onClick = {
                    probeStatusText = LocalTime.now().let { t ->
                        String.format("%02d:%02d", t.hour, t.minute)
                    } + " 已预约锁屏检查（2 分钟后）。"
                    scheduleLockScreenTest()
                    showToast("已预约 2 分钟后锁屏检查")
                },
            ) { Text("去 ›", color = AppColors.Ink5, fontSize = 13.sp) }
        }
        SubNote("两个动作都会真的发请求、真的写日志，不会替你提交签到。")
        SubSection("最近一次")
        SubCard {
            SubRow("状态", if (probeStatusText.isBlank()) "还没有跑过。" else probeStatusText)
        }
        if (BuildConfig.DEBUG) {
            DebugSignFailureInjectionSection()
        }
        SubGap(24)
    }

    /**
     * debug 构建专用的签到失败注入区块（#253）。
     *
     * 只从 [SimSubContent] 的 `if (BuildConfig.DEBUG)` 里调用；release 构建看不到它。
     * 这里不直接碰 [DataStoreStateStore]：所有写 / 清动作都经过
     * [DebugSignFailureInjection] 的 debug 守卫，界面被误放出去也写不进事实。
     */
    @Composable
    private fun DebugSignFailureInjectionSection() {
        fun runAction(action: suspend () -> String) {
            scope.launch {
                try {
                    val message = withContext(Dispatchers.IO) { action() }
                    refreshSignFailures()
                    showToast(message)
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (e: CorruptionException) {
                    recordCorruption("debug 注入签到失败", e)
                } catch (e: Exception) {
                    showToast("操作失败：" + (e.message ?: e.javaClass.simpleName))
                }
            }
        }

        SubSection("签到失败注入（仅 debug）")
        SubCard {
            DebugSignFailureInjection.REASONS.forEachIndexed { index, reason ->
                SubRow(
                    "注入失败 · " + SignFailureProjector.reasonSummary(reason),
                    "写入一条来源为自动值守、状态未解决的失败，注入事实保留 " +
                        (DebugSignFailureInjection.EXPIRES_IN_MILLIS / 60_000L) + " 分钟。",
                    divider = index > 0,
                    onClick = {
                        runAction {
                            if (DebugSignFailureInjection.inject(stateStore, reason) != null) {
                                "已注入，稍等红卡 / 浮动卡片 / 通知出现"
                            } else {
                                "注入失败：没有写出可显示的失败事实"
                            }
                        }
                    },
                ) { Text("注入 ›", color = AppColors.Ink5, fontSize = 13.sp) }
            }
            SubRow(
                "模拟补签成功",
                "把注入事实标成已解决，走补签成功的收口与提示。",
                divider = true,
                onClick = {
                    runAction {
                        val count = DebugSignFailureInjection.resolveInjected(stateStore)
                        "已模拟补签成功（" + count + " 条）"
                    }
                },
            ) { Text("收口 ›", color = AppColors.Ink5, fontSize = 13.sp) }
            SubRow(
                "模拟活动过期",
                "把注入事实标成已过期，走活动到期的收口（不提示补签成功）。",
                divider = true,
                onClick = {
                    runAction {
                        val count = DebugSignFailureInjection.expireInjected(stateStore)
                        "已模拟活动过期（" + count + " 条）"
                    }
                },
            ) { Text("收口 ›", color = AppColors.Ink5, fontSize = 13.sp) }
            SubRow(
                "清除注入的失败",
                "只删 activityId 以 debug-inject- 开头的记录，真实失败保留。",
                onClick = {
                    runAction {
                        val count = DebugSignFailureInjection.clear(stateStore)
                        "已清除 " + count + " 条注入失败"
                    }
                },
            ) { Text("清除 ›", color = AppColors.Ink5, fontSize = 13.sp) }
        }
        SubNote("这些动作只在 debug 构建可见；注入事实不进入签到控制流。")
    }

    /**
     * 教学楼位置：上方是本学期意外地点（未匹配琥珀、已手动绑定淡绿，都能再选），
     * 下方是课表里实际用到的内置楼栋，只读。某一段没有内容时那张卡不占高度（#162）。
     * 正文在 [BuildingLocationSubContent]，截图夹具画的是同一份。
     */
    @Composable
    private fun RoomsSubContent() {
        val page = projectBuildingLocationPage(
            semesterState?.let { configState.roomRegistry().scanSemesterLocations(it) },
        )
        BuildingLocationSubContent(
            page,
            onPick = { name, triggerFocus ->
                mapPickerFocus = triggerFocus
                openBuildingMap(name, fromCourseSheet = false)
            },
            // 功能引导第 2 步在二级页上的落点：本学期教学楼 / 扫描结果区域。
            modifier = Modifier.guideAnchor(GuideStep.LOCATION.id),
            onPickBuilding = { buildingName, triggerFocus ->
                coordinateOverrideFocus = triggerFocus
                coordinateOverridePrefill = null
                coordinateOverrideTarget = buildingName
            },
            onRestoreBuilding = { buildingName ->
                restoreCoordinateOverridePoint(buildingName)
            },
        )
        val pickerRoom = mapPickerRoom
        if (pickerRoom != null) {
            BuildingMapSheet(
                roomName = pickerRoom,
                triggerFocus = mapPickerFocus,
                onDismiss = {
                    mapPickerRoom = null
                    mapPickerFocus = null
                },
            )
        }
    }

    @Composable
    private fun CoordinateOverrideHost() {
        val overrideTarget = coordinateOverrideTarget ?: return
        val builtIn = edu.swun.aci.signer.BuildingRegistry.match(overrideTarget)
        val currentCoords = edu.swun.aci.app.ui.CoordinateOverrideLogic.currentCoordsForTarget(
            configState,
            overrideTarget,
        )
        val hasOverrideOrBinding = if (builtIn != null) {
            configState.manualBindings.any {
                it.kind == LocationBindingKind.BUILDING && it.normalizedKey == builtIn.name
            }
        } else {
            edu.swun.aci.app.ui.mapPickerInitial(configState, overrideTarget) != null
        }
        edu.swun.aci.app.ui.app.CoordinateOverrideDialog(
            target = overrideTarget,
            currentCoords = currentCoords,
            isBuiltIn = builtIn != null,
            hasOverrideOrBinding = hasOverrideOrBinding,
            onSave = { lat, lon -> saveCoordinateOverridePoint(overrideTarget, lat, lon) },
            onRestoreOrDelete = if (hasOverrideOrBinding) {
                { restoreCoordinateOverridePoint(overrideTarget) }
            } else {
                null
            },
            onDismiss = {
                coordinateOverrideTarget = null
                coordinateOverrideFocus = null
                coordinateOverridePrefill = null
            },
            triggerFocus = coordinateOverrideFocus,
            prefillCoords = coordinateOverridePrefill ?: currentCoords,
        )
    }

    /** 内置 15 栋不打开地图。课程抽屉走 [sheetMapRoom]，教学楼位置页走 [mapPickerRoom]。 */
    private fun openBuildingMap(roomName: String, fromCourseSheet: Boolean) {
        val presentation = courseRoomPresentation(
            configState.roomRegistry().verdict(roomName, allowFallback = false),
        )
        if (!presentation.editable) {
            showToast("这栋教学楼已自动匹配，不用再选点。")
            return
        }
        if (fromCourseSheet) {
            sheetMapRoom = roomName
        } else {
            mapPickerRoom = roomName
        }
    }

    /** 仅展示已校准楼栋与用户覆盖位置；不再直接写入地图原始坐标（#347）。 */
    @Composable
    private fun BuildingMapSheet(
        roomName: String,
        triggerFocus: androidx.compose.ui.focus.FocusRequester? = null,
        onDismiss: () -> Unit,
    ) {
        val presentation = courseRoomPresentation(
            configState.roomRegistry().verdict(roomName, allowFallback = false),
        )
        if (!presentation.editable) {
            LaunchedEffect(roomName) { onDismiss() }
            return
        }
        CampusMapSheet(
            roomName = roomName,
            initial = mapPickerInitial(configState, roomName),
            onDismiss = onDismiss,
            onConfirm = { _ ->
                // #347：地图选点不再直接落盘，统一走手动输入弹层确认保存。
                onDismiss()
                coordinateOverrideFocus = triggerFocus
                coordinateOverridePrefill = edu.swun.aci.app.ui.CoordinateOverrideLogic.resolveMapBuildingPrefill(
                    configState,
                    roomName,
                )
                coordinateOverrideTarget = roomName
            },
            triggerFocus = triggerFocus,
            onManualInput = {
                onDismiss()
                coordinateOverrideFocus = triggerFocus
                coordinateOverridePrefill = null
                coordinateOverrideTarget = roomName
            },
            resolveBuildingSubmitCoords = { buildingName ->
                edu.swun.aci.app.ui.CoordinateOverrideLogic.resolveMapBuildingPrefill(
                    configState,
                    buildingName,
                )
            },
            onConfirmBuildingForInput = { selectedBuilding ->
                onDismiss()
                coordinateOverrideFocus = triggerFocus
                coordinateOverridePrefill = edu.swun.aci.app.ui.CoordinateOverrideLogic.resolveMapBuildingPrefill(
                    configState,
                    selectedBuilding ?: roomName,
                )
                coordinateOverrideTarget = roomName
            },
        )
    }

    /**
     * 「记录日志」：**双账合一**（#155 / Spec #150 第 6 条）。
     *
     * 上半屏是后台唤醒与探测轨迹（闹钟触发 / 服务拉起或被拦 / 进窗收口 / 每轮发现与健康态），
     * 下半屏保留按日的已签记录与诊断事件。两本账的排序、脱敏与空态全部由纯函数
     * [buildLogTimeline] 产出，这里只负责「用户点了什么 -> 改哪个状态 -> 读一次盘」。
     *
     * 两个必须成立的界面行为：
     *  1. **打开就自动读一次**（[LaunchedEffect] 绑在 [LogPageState.loadRequest] 上），
     *     不需要用户先点一下才看得见刚跑完的那几轮；
     *  2. 手动刷新按钮同时重读**两个来源**且不重启应用 —— 见 [reloadLogTimeline]。
     *     按钮文案必须叫「刷新日志」：P3 守门禁用另一句把「状态」与「刷新」拼起来的旧文案
     *     （那句话暗示值守状态需要用户手刷，而它本该由账本流自动推进）。
     */
    @Composable
    private fun LogSubContent() {
        val projection = logTimelineState
        val request = logPageState.loadRequest
        // 打开页面 / 刷新 / 翻页都会让 request 变一次；key 变了就重读，读盘本身在协程里。
        // [logRefreshTick] 也进 key：息屏跑完一轮再解锁回来（ON_RESUME 会 +1）时，
        // 用户看到的必须是**刚发生**的那几轮，而不是离开页面之前的那份快照。
        LaunchedEffect(request, logRefreshTick) { reloadLogTimeline() }

        SubSection("后台唤醒与探测轨迹")
        SubCard {
            SubRow(
                "最近 " + RecentRunLog.MAX_ENTRIES + " 条 · 最新的在最上面",
                if (projection == null) {
                    "正在读取…"
                } else if (projection.traceLines.isEmpty()) {
                    projection.traceEmptyHint
                } else {
                    "共 " + projection.traceLines.size + " 条，全部已脱敏。"
                },
            ) {
                Text(
                    "刷新日志",
                    color = AppColors.NavActive,
                    fontSize = 13.sp,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable {
                            // 刷新同时重读轨迹与当日记录/事件，且**不动日期**。
                            logPageState = logPageState.refresh()
                            showToast("正在重新读取记录日志…")
                        }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
        if (projection != null && projection.traceLines.isNotEmpty()) {
            SubCard {
                projection.traceLines.forEachIndexed { index, line ->
                    SubRow(line.text, divider = index > 0)
                }
            }
        }

        SubSection("已签记录与事件")
        SubCard {
            SubRow(
                projection?.date?.toString() ?: logPageState.selectedDate.toString(),
                if (projection == null) {
                    "正在读取…"
                } else {
                    "已签 " + projection.signedLines.size + " 条 · 事件 " + projection.eventLines.size + " 条"
                },
            )
        }
        SubGap(10)
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SubButton("前一天", modifier = Modifier.weight(1f)) {
                logPageState = logPageState.previousDay()
            }
            SubButton("后一天", modifier = Modifier.weight(1f)) {
                logPageState = logPageState.nextDay()
            }
        }

        SubSection("已签记录")
        if (projection == null || projection.signedLines.isEmpty()) {
            SubCard {
                SubRow(
                    "没有记录",
                    projection?.dailyEmptyHint ?: "正在读取这一天的记录…",
                )
            }
        } else {
            SubCard {
                projection.signedLines.forEachIndexed { index, line ->
                    SubRow(line.text, divider = index > 0)
                }
            }
        }

        SubSection("事件")
        if (projection == null || projection.eventLines.isEmpty()) {
            SubCard { SubRow("没有事件", "活动有效期计算、拒签、自动重登失败都会记在这里。") }
        } else {
            SubCard {
                projection.eventLines.forEachIndexed { index, line ->
                    SubRow(line.text, divider = index > 0)
                }
            }
        }
        SubGap(24)
    }

    /**
     * 课表配置（原型 `SUB.tconfig`，index.html L2384）。
     *
     * 两块：课表显示（显示周末）+ 洞察入口。
     * Spec #53 第一期移除了旧「学期名称」别名输入 —— 改名只是换显示外号，容易误导成
     * 「改个名就能切学期」；切学期改由课表页右上角学期胶囊 + 弹层完成。
     */
    @Composable
    private fun TConfigSubContent(open: (MeSub) -> Unit) {
        val dirty = !showWeekendState || hideNonCurrentWeekState
        SubSection("课表显示") {
            SubSectionAction("恢复默认", active = dirty) {
                showWeekendState = true
                uiPrefs.showWeekend = true
                hideNonCurrentWeekState = false
                uiPrefs.hideNonCurrentWeek = false
            }
        }
        SubCard {
            SubSwitchRow("显示周末", checked = showWeekendState) {
                showWeekendState = it
                uiPrefs.showWeekend = it
            }
            SubSwitchRow(
                title = "隐藏非本周课程",
                subtitle = "默认显示；打开后课表只留下本周要上的课",
                checked = hideNonCurrentWeekState,
                divider = true,
            ) {
                hideNonCurrentWeekState = it
                uiPrefs.hideNonCurrentWeek = it
            }
        }

        SubSection("洞察")
        SubCard {
            SubRow(
                "洞察配置",
                if (credentialState == "有") "课程表洞察 · 统计口径 · 课程标签与学分" else "需要先登录教务账号",
                onClick = { open(MeSub.INSIGHT) },
            ) { SubChevron() }
        }
        SubGap(24)
    }

    /**
     * 洞察配置（原型 `SUB2.insight`，index.html L2456）。
     *
     * 八张卡全部由课表推导，所以没登录就是空态；这里改的每一项都真的喂给 [InsightEngine]
     * 与「学期洞察」二级页（统计天数 / 年学费 / 单门课的类型与学分）。
     */
    @Composable
    private fun InsightSubContent(open: (MeSub) -> Unit) {
        val schedule = semesterState
        if (credentialState != "有" || schedule == null || schedule.items().isEmpty()) {
            SubCard {
                SubRow("还没有可统计的课表", "8 张洞察卡都从课表算出来：学费折算、时段分布、周度密度、坐监指数。登录并同步后才有数可算。")
            }
            SubGap(24)
            return
        }

        SubCard {
            SubRow(
                "课程表洞察",
                "8 张统计卡 · 下面的配置与洞察页同步",
                onClick = { open(MeSub.SEMESTER_INSIGHT) },
            ) { SubValueArrow("打开") }
        }

        SubSection("统计口径")
        SubCard {
            // 编辑态文本缓冲：允许删空最后一位，只有合法非负整数才写回偏好。
            var feeDraft by remember(annualFeeState) { mutableStateOf(annualFeeState.toString()) }
            SubInputRow(
                title = "年学费",
                subtitle = "学费换算卡按它折算每节价值（0–100000）",
                value = feeDraft,
                numeric = true,
            ) { text ->
                if (!edu.swun.aci.app.ui.app.AnnualFeeInput.accepts(text)) return@SubInputRow
                feeDraft = text
                edu.swun.aci.app.ui.app.AnnualFeeInput.parsed(text)?.let { v ->
                    annualFeeState = v
                    uiPrefs.annualFee = v
                }
            }
            SubPickRow(
                label = "统计天数",
                value = "$insightDaysState 天",
                options = listOf("5 天", "7 天"),
                divider = true,
            ) { picked ->
                val days = picked.filter { it.isDigit() }.toIntOrNull()?.takeIf { it == 5 || it == 7 } ?: 7
                insightDaysState = days
                uiPrefs.insightDays = days
            }
        }

        val courses = schedule.items().map { it.kcm }.distinct()
        val overrode = courseOverridesState.isNotEmpty()
        SubSection("课程标签与学分") {
            SubSectionAction("恢复默认", active = overrode) {
                courseOverridesState = emptyMap()
                persistCourseOverrides()
            }
        }
        SubCard {
            courses.forEachIndexed { index, name ->
                CourseLabelRow(name, divider = index > 0)
            }
        }
        SubNote("学分为教务真实值（2026-12-01 抓取）。点一行改类型，右侧数字直接改学分；改动同步到「学期洞察」二级页。")
        SubGap(8)
        SubButton("恢复全部默认") {
            annualFeeState = 5500
            uiPrefs.annualFee = 5500
            insightDaysState = 7
            uiPrefs.insightDays = 7
            courseOverridesState = emptyMap()
            persistCourseOverrides()
            showToast("洞察配置已恢复默认")
        }
        SubGap(24)
    }

    /** 「课程标签与学分」的一行：课名 + 类型（点开改）+ 学分输入。 */
    @Composable
    private fun CourseLabelRow(name: String, divider: Boolean) {
        val override = courseOverridesState[name]
        val resolved = CourseKindResolver.resolve(name, override)
        val kind = resolved.kind
        val credits = override?.credits
            ?: creditsByNameState[name]
            ?: creditsByNameState[InsightEngine.bareCourseName(name)]
        val waterText = override?.water?.let { if (it) " · 计入水课" else " · 不计入水课" } ?: ""
        Column(Modifier.fillMaxWidth()) {
            if (divider) Box(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 12.dp, top = 11.dp, bottom = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { pickCourseType(name) }
                        .padding(vertical = 2.dp),
                ) {
                    Text(name, color = AppColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 2)
                    Spacer(Modifier.height(2.dp))
                    Text(
                        InsightEngine.courseKindLine(kind, resolved.source, waterText),
                        color = AppColors.Ink3,
                        fontSize = 12.sp,
                    )
                }
                Spacer(Modifier.width(10.dp))
                androidx.compose.foundation.text.BasicTextField(
                    value = credits?.let { formatCredits(it) } ?: "",
                    onValueChange = { text ->
                        val v = text.toDoubleOrNull()?.takeIf { it in 0.0..20.0 } ?: return@BasicTextField
                        val prev = courseOverridesState[name]
                        courseOverridesState = courseOverridesState + (
                            name to (prev ?: InsightEngine.CourseLabelOverride()).copy(credits = v)
                            )
                        persistCourseOverrides()
                    },
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(
                        color = AppColors.Ink,
                        fontSize = 14.sp,
                        textAlign = TextAlign.End,
                    ),
                    keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                        keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                    ),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(AppColors.NavActive),
                    modifier = Modifier.width(52.dp),
                )
                SubChevron()
            }
        }
    }

    private fun formatCredits(v: Double): String =
        if (v == v.toInt().toDouble()) v.toInt().toString() else v.toString()

    /** 点一行改类型（原型 `PICK['ct'+i]`：专业课 / 公共课 / 选修课 / 实验课）。 */
    private fun pickCourseType(name: String) {
        pendingCourseType = name
    }

    // 状态读取
    /**
     * 读取一次权威状态（配置 / 快照 / 凭据 / 权限 / 当日记录）。
     *
     * 这个函数**只读不写**：它不决定「现在该做什么」。做决定的是
     * [reconcileDutyForeground]，两者分开是为了让「打开界面看一眼」绝不顺手触发
     * 一次网络同步（那正是旧版最让人意外的副作用）。
     */
    private fun loadPioneerState() {
        scope.launch {
            val cfg = try {
                withContext(Dispatchers.IO) { stateStore.loadConfig() }
            } catch (e: CorruptionException) {
                recordCorruption("读取先锋面板配置", e)
                permissionSummary = buildPermissionSummary()
                loadDailyRecords()
                return@launch
            }
            configState = cfg
            if (!configFormDirty) {
                formDutyEnabled = cfg.dutyEnabled
                formMorningSync = cfg.morningSyncLocalTime
                formSilentWhenNoClass = cfg.silentWhenNoClass
                formOnlyClass = cfg.onlyClass
                formNotifyOnResult = cfg.notifyOnResult
                formAutoRelogin = cfg.autoReloginEnabled
                formAcceptGeneral = cfg.accepts("GENERAL")
                formAcceptNumber = cfg.accepts("NUMBER")
                formAcceptScan = cfg.accepts("SCAN")
                formAllowFallback = cfg.allowFallback
                formFallbackLat = cfg.fallback.latitude.toString()
                formFallbackLng = cfg.fallback.longitude.toString()
                formFallbackAcc = cfg.fallback.accuracy.toString()
                formBefore = cfg.beforeMinutes.toString()
                formAfter = cfg.afterMinutes.toString()
                formWakeLead = cfg.wakeLeadMinutes.toString()
                formMergeGap = cfg.mergeGapMinutes.toString()
                formPollInterval = cfg.pollIntervalMillis.toString()
                formPollJitter = cfg.pollJitterMillis.toString()
            }
            val now = LocalDateTime.now()
            val pair = try {
                withContext(Dispatchers.IO) {
                    Pair(stateStore.loadDailySchedule(now.toLocalDate()), stateStore.loadDailySchedule(now.toLocalDate().minusDays(1)))
                }
            } catch (e: CorruptionException) {
                recordCorruption("读取课表快照", e)
                permissionSummary = buildPermissionSummary()
                loadDailyRecords()
                return@launch
            }
            snapshotState = pair.first
            yesterdaySnapshotState = pair.second
            credentialState = try {
                withContext(Dispatchers.IO) {
                    when (stateStore.loadCredential()) {
                        is edu.swun.aci.signer.CredentialLoad.Present -> "有"
                        is edu.swun.aci.signer.CredentialLoad.Absent -> "无"
                        is edu.swun.aci.signer.CredentialLoad.Corrupt -> "损坏"
                    }
                }
            } catch (e: CorruptionException) {
                recordCorruption("读取凭据状态", e)
                "未知"
            }
            deviceIdState = try {
                withContext(Dispatchers.IO) { stateStore.getOrCreateDeviceId() }
            } catch (e: CorruptionException) {
                recordCorruption("读取设备标识", e)
                "未知"
            }
            refreshPermissionFlags()
            permissionSummary = buildPermissionSummary()
            loadDailyRecords()
        }
    }

    /** 系统权限三件套：DutyStatus 判定与告警条都读这三个值。 */
    private fun refreshPermissionFlags() {
        notificationGranted = NotificationHelper.hasPostNotificationPermission(this)
        exactAlarmGranted = ProbeScheduler.canScheduleExactAlarms(this)
        val power = getSystemService(POWER_SERVICE) as? PowerManager
        batteryOptimizationIgnored = power?.isIgnoringBatteryOptimizations(packageName) == true
    }

    /** 首页晚打卡半卡（#355 / #356）：由 [LateCheckInRuntime.loadHomeFacts] 读取本地事实。 */
    private suspend fun refreshClockInHome() {
        clockInHomeFacts = LateCheckInRuntime.loadHomeFacts(this)
    }

    /** 「我的 · 权限检查」那一行的 n/3：与权限卡同源，只统计真的会挡住值守的三项。 */
    private fun grantedPermissionCount(): Int = permissionCard(
        notificationGranted = notificationGranted,
        exactAlarmGranted = exactAlarmGranted,
        batteryOptimizationIgnored = batteryOptimizationIgnored,
    ).grantedCount

    private fun buildPermissionSummary(): String {
        val notifications = if (notificationGranted) "已授予" else "未授予"
        val exact = if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            "无需授权"
        } else if (exactAlarmGranted) {
            "已授予"
        } else {
            "未授予"
        }
        val battery = if (batteryOptimizationIgnored) "已加入" else "未加入"
        return "通知权限：" + notifications + " · 精确闹钟：" + exact + " · 电池优化白名单：" + battery
    }

    /**
     * 损坏的统一处置：界面横幅 + 完整细节 + 账本阻塞项 + 高优告警。
     *
     * 绝不允许静默回退成默认值：损坏时「真实值未知」，用户唯一可执行的动作往往是
     * 清数据重来，所以细节必须能被完整看到（VIEW_CORRUPT_DETAIL）。
     */
    private fun recordCorruption(where: String, error: CorruptionException) {
        val detail = RedactedSummary.scrub(
            where + "：" + (error.message ?: error.javaClass.simpleName),
        )
        corruptStateMessage = where
        corruptDetailText = detail
        statusText = "本地状态已损坏（未读出真实值）：" + where + "。请查看细节后清除数据重新同步。"
        RuntimeNotifications.reportCorruption(this, where, error)
        scope.launch {
            try {
                RuntimeLedgerRecorder.onCorruptState(
                    store = stateStore,
                    where = where,
                    detail = detail,
                    nowEpochMillis = System.currentTimeMillis(),
                )
            } catch (_: CorruptionException) {
                // 账本自己也坏了：告警已经发出，这里不能再递归记一次损坏。
            }
        }
    }

    // 前台对账

    /**
     * **统一的前台自愈对账**。
     *
     * 触发点（全部在下方各函数里接上）：初始加载、ON_RESUME、打开总开关、改完配置、
     * 保存凭据、以及「全屏登录页落地教务域后退出」。
     *
     * 它做的事严格由 [DutyStatusEngine.decideForegroundEntryAction] 决定 ——
     * 本函数只负责把「那一个动作」翻译成系统副作用。这样「回到前台会不会偷偷打接口」
     * 就不再取决于这里的分支写得多小心，而是取决于一个可被 JVM 单测钉死的纯函数。
     */
    private suspend fun reconcileDutyForeground() {
        val now = LocalDateTime.now()
        val cfg = try {
            withContext(Dispatchers.IO) { stateStore.loadConfig() }
        } catch (e: CorruptionException) {
            recordCorruption("前台对账（读配置）", e)
            return
        }
        configState = cfg
        if (!cfg.dutyEnabled) {
            // 关着的开关不该在回到前台时继续留着任何排程。
            RuntimeNotifications.disableAutoDutyScheduling(this)
            return
        }
        refreshPermissionFlags()
        val ledger = try {
            withContext(Dispatchers.IO) { stateStore.syncDutyRuntimeNotifier() }
        } catch (e: CorruptionException) {
            recordCorruption("前台对账（读运行时账本）", e)
            return
        }
        val pair = try {
            withContext(Dispatchers.IO) {
                Pair(stateStore.loadDailySchedule(now.toLocalDate()), stateStore.loadDailySchedule(now.toLocalDate().minusDays(1)))
            }
        } catch (e: CorruptionException) {
            recordCorruption("前台对账（读课表快照）", e)
            return
        }
        snapshotState = pair.first
        yesterdaySnapshotState = pair.second
        val active = ServiceRuntimeLogic.selectActiveSnapshot(pair.first, pair.second, now)
        loadDailyRecords()

        // 整学期缓存过期时，本地兜底排班已经停了：清掉窗口闹钟，只留明天的早间同步，
        // 并把提醒卡的事实交给判定层（#154）。这一支必须排在「没有快照 -> 触发补同步」之前：
        // 过期数据不能拿来排闹钟，但同步仍然要排上（否则明天依旧什么都排不出来）。
        val fallback = try {
            SemesterFallbackSource.derive(
                context = this,
                today = now.toLocalDate(),
                now = now,
                config = cfg,
                maxWeek = maxWeekState,
            )
        } catch (e: CorruptionException) {
            recordCorruption("前台对账（读整学期缓存）", e)
            null
        }
        // 来源判定只有一个入口（与 BootReceiver / 前台服务同源，Spec C1）：
        // 今日实时快照存在时 source 一定是 Live，过期缓存**不会**误删今天的窗口闹钟。
        val source = fallback?.let {
            ServiceRuntimeLogic.resolveSnapshotSource(
                todaySnapshot = pair.first,
                yesterdaySnapshot = pair.second,
                fallback = it,
                now = now,
            )
        }
        semesterExpiryState = (source as? ServiceRuntimeLogic.SnapshotSource.Expired)?.let { expired ->
            SemesterFallbackSource.noticeFor(
                expired.expiry, expired.ageDays, expired.rawWeek, expired.maxWeek,
            )
        }
        fallbackSnapshotState = (source as? ServiceRuntimeLogic.SnapshotSource.Fallback)?.snapshot
        val activeForDuty = active ?: fallbackSnapshotState
        if (source is ServiceRuntimeLogic.SnapshotSource.Expired) {
            // 过期数据排出来的闹钟会误响：先清干净，再让下面的判定去触发一次补同步。
            ScheduleAlarmPlanner.cancelWindowAlarms(this)
            statusText = "本地课表已过期：已停止本地兜底排班，请联网同步本学期课表。"
        }

        val dutyInput = DutyInput(
            config = cfg,
            snapshot = activeForDuty,
            runtime = ledger,
            exactAlarmGranted = exactAlarmGranted,
            notificationPermissionGranted = notificationGranted,
            batteryOptimizationIgnored = batteryOptimizationIgnored,
            isServiceLiveInProcess = ProbeForegroundService.isRunningInProcess,
            now = now,
            nowEpochMillis = System.currentTimeMillis(),
            semesterCacheExpiry = semesterExpiryState,
        )
        when (val action = DutyStatusEngine.decideForegroundEntryAction(dutyInput)) {
            ForegroundEntryAction.EnsureSchedulesCancelled ->
                RuntimeNotifications.disableAutoDutyScheduling(this)
            ForegroundEntryAction.WaitExistingSync ->
                statusText = "正在值守：本地闹钟与今日快照都已就绪。"
            // #151：人已经在窗内、服务却没在跑这一段 —— 直接拉起，不再等一次 2 秒闹钟。
            // 这一条正是 #149 的「切回前台只空等」死锁出口。
            ForegroundEntryAction.StartActiveWindowNow ->
                startActiveWindowNow("前台自愈：现在可以签到但自动签到没在运行", activeForDuty)
            ForegroundEntryAction.RescheduleLocalAlarmsOnly ->
                if (activeForDuty != null) syncLocalAlarms(cfg, activeForDuty, now, "前台校准闹钟")
            is ForegroundEntryAction.RecordExactAlarmDenied -> {
                // 要不要排这一次、排了之后记不记阻塞项，都由判定层算好（action.shouldPersistBlocker）。
                // 这里只落地：有快照、且判定层要求持久化这条阻塞项时才真的排一次。
                if (activeForDuty != null && action.shouldScheduleNow) {
                    syncLocalAlarms(cfg, activeForDuty, now, "前台记录精确闹钟被拒")
                } else {
                    statusText = "系统没有允许精确闹钟：到点可能不会被唤醒，请按卡片提示授权。"
                }
            }
            is ForegroundEntryAction.StayOnBlocker ->
                statusText = "值守停在一项需要你处理的问题上，请按卡片提示操作。"
            ForegroundEntryAction.TriggerAutoMorningSync ->
                startMorningSyncNow("前台自动补同步")
        }
    }

    /**
     * 只碰本地 AlarmManager 的排程：重排今日剩余时段 + 下次早间同步，**零网络请求**。
     *
     * 必须走 [RuntimeNotifications.reportScheduleSync]：排程被系统拒绝时要让人看见，
     * 否则「一条都没排上」会静默变成「一切正常」。
     */
    private suspend fun syncLocalAlarms(
        cfg: SignerConfig,
        snapshot: DailyScheduleSnapshot,
        now: LocalDateTime,
        where: String,
    ) {
        val sync = ScheduleAlarmPlanner.syncScheduleAlarms(
            this,
            cfg,
            snapshot,
            now,
            ZoneId.systemDefault(),
            maxWeek = maxWeekState,
            preserveActiveWatchdog = ScheduleAlarmPlanner.preserveActiveWatchdog(
                isRunningInProcess = ProbeForegroundService.isRunningInProcess,
                activeServiceMode = ProbeForegroundService.activeServiceMode,
            ),
        )
        val ok = RuntimeNotifications.reportScheduleSync(this, sync, where)
        statusText = if (ok) {
            where + "：已排定 " + sync.windowAlarms.size + " 个窗口闹钟（跳过 " + sync.skippedSpans + " 条过期）。"
        } else {
            where + "：闹钟没能全部排上（被拒 " + sync.failedWindowAlarms + " 条），请检查「闹钟和提醒」权限！"
        }
    }

    /**
     * 触发一次后台早间同步：先落「同步中」，再拉起前台服务。
     *
     * 拉起被系统拒绝时**必须**记一条 [RuntimeLedgerRecorder.onServiceStartRefused]：
     * 那是国产 ROM 后台限制的唯一可操作线索（用户看到的只是「点了没动静」）。
     */
    private fun startMorningSyncNow(where: String) {
        scope.launch {
            try {
                RuntimeLedgerRecorder.onMorningSyncStarted(stateStore, System.currentTimeMillis())
            } catch (e: CorruptionException) {
                recordCorruption("记录同步开始", e)
                return@launch
            }
            try {
                ProbeForegroundService.start(this@MainActivity, ProbeForegroundService.MODE_MORNING_SYNC)
                statusText = where + "：已启动后台同步今日课表。"
            } catch (e: Exception) {
                statusText = where + "：系统拒绝从后台启动值守服务，请到应用详情放行自启动与后台运行。"
                try {
                    RuntimeLedgerRecorder.onServiceStartRefused(
                        store = stateStore,
                        mode = ProbeForegroundService.MODE_MORNING_SYNC,
                        reason = e.javaClass.simpleName,
                        nowEpochMillis = System.currentTimeMillis(),
                    )
                } catch (_: CorruptionException) {
                    // 账本也坏了：上面的文案已经告诉用户该去哪儿改权限。
                }
            }
        }
    }

    /**
     * 直接把**当前**可签时段的值守拉起来（#151 / #149）。
     *
     * 与 [startMorningSyncNow] 的区别：这里不拉网络同步、不重排未来闹钟，只把
     * 「这一刻已经在窗内」的那段值守立刻启动 —— 晚进窗的早间同步、切回前台、
     * 打开总开关都会走到这里。
     *
     * 拉起失败必须落 [RuntimeLedgerRecorder.onServiceStartRefused]：那是国产 ROM
     * 后台限制的唯一可操作线索（用户看到的只是「点了没动静」）。
     */
    private fun startActiveWindowNow(where: String, knownSnapshot: DailyScheduleSnapshot? = null) {
        val now = LocalDateTime.now()
        // 整学期兜底那天没有实时快照（#150 Spec C3）：必须退到兜底快照，
        // 否则 week = 0 / stopAtIso = null，服务会按「当天最后一段」取参数，
        // 与首页正在展示的当前段不是同一段 —— 卡片永远到不了「轮询中」。
        val snapshot = knownSnapshot ?: ServiceRuntimeLogic.selectActiveSnapshot(
            snapshotState, yesterdaySnapshotState, now,
        ) ?: fallbackSnapshotState
        val span = snapshot?.spans?.firstOrNull { !now.isBefore(it.wakeAt) && now.isBefore(it.stopAt) }
        scope.launch {
            try {
                ProbeForegroundService.start(
                    this@MainActivity,
                    ProbeForegroundService.MODE_COURSE_WINDOW,
                    week = snapshot?.week ?: 0,
                    stopAtIso = span?.stopAt?.toString(),
                )
                statusText = where + "：已直接拉起当前时段值守。"
            } catch (e: Exception) {
                statusText = where + "：系统拒绝从后台启动值守服务，请到应用详情放行自启动与后台运行。"
                try {
                    RuntimeLedgerRecorder.onServiceStartRefused(
                        store = stateStore,
                        mode = ProbeForegroundService.MODE_COURSE_WINDOW,
                        reason = e.javaClass.simpleName,
                        nowEpochMillis = System.currentTimeMillis(),
                    )
                } catch (_: CorruptionException) {
                    // 账本也坏了：上面的文案已经告诉用户该去哪儿改权限。
                }
            }
        }
    }

    /**
     * 补救动作的唯一路由点。
     *
     * 10 个枚举值全部在这里落地：新增一个动作时 when 会编译报错，而不是等到真机上
     * 点出一个没反应的按钮。文案来自纯函数 [actionLabel]，两者一一对应。
     */
    private fun performDutyAction(action: DutyRemediationAction, roomName: String? = null) {
        when (action) {
            DutyRemediationAction.OPEN_EXACT_ALARM_SETTINGS -> {
                showToast("正在打开精确闹钟设置…")
                openExactAlarmSettings()
            }
            DutyRemediationAction.OPEN_LOGIN_WEBVIEW -> {
                showToast("正在打开教务登录页…")
                fullScreenEntry = CasLoginContract.CAS_LOGIN_URL
            }
            DutyRemediationAction.OPEN_CREDENTIAL_SETTINGS -> {
                if (pioneerVisible) {
                    showToast("请在本页保存或更新凭据…")
                    selectedTab = PioneerTab.AUTH_PROBE
                } else {
                    loginError = null
                    syncFailureState = null
                    overlay = edu.swun.aci.app.ui.app.Overlay.LOGIN
                }
            }
            DutyRemediationAction.OPEN_JWC_HOME -> {
                showToast("正在打开教务首页…")
                fullScreenEntry = JwcUrl.JWC_MOBILE_ENTRY
            }
            DutyRemediationAction.OPEN_APP_DETAILS_AUTOSTART -> {
                showToast("正在打开应用详情…")
                openAppDetailSettings()
            }
            DutyRemediationAction.OPEN_BATTERY_OPTIMIZATION -> {
                showToast("正在打开电池优化设置…")
                requestIgnoreBatteryOptimizations()
            }
            DutyRemediationAction.OPEN_NOTIFICATION_SETTINGS -> {
                showToast("正在打开通知设置…")
                openNotificationSettings()
            }
            DutyRemediationAction.RETRY_SYNC_NOW -> {
                showToast("正在重试同步…")
                startMorningSyncNow("手动重试同步")
            }
            DutyRemediationAction.VIEW_CORRUPT_DETAIL -> {
                showToast("已打开损坏细节…")
                showCorruptDialog = true
            }
            DutyRemediationAction.OPEN_ROOM_CONFIG -> {
                showToast("已切到教室配置…")
                val target = roomName ?: roomNameFromPendingWarnings()
                if (pioneerVisible) {
                    selectedTab = PioneerTab.ROOMS_CONFIG
                } else {
                    mainTab = edu.swun.aci.app.ui.app.MainTab.ME
                    overlay = edu.swun.aci.app.ui.app.Overlay.NONE
                    pendingMeSub = MeSub.ROOMS
                }
                // 有具体教室就直接开选点页，省掉用户再找一遍那一行。
                if (target != null) openBuildingMap(target, fromCourseSheet = false)
            }
            DutyRemediationAction.START_WINDOW_DUTY_NOW -> {
                showToast("正在拉起当前时段值守…")
                startActiveWindowNow("立即开始值守")
            }
        }
    }

    /** 从当前的教室表里取一条待配教室（横幅点击时用于预选）。 */
    private fun roomNameFromPendingWarnings(): String? = configState.rooms
        .firstOrNull { it is RoomRule.Pending }
        ?.jasmc

    // 开关 / 配置

    /**
     * 总开关：**唯一**的持久化入口。
     *
     * 关掉时走 [RuntimeNotifications.disableAutoDutyScheduling]：取消闹钟 + 撤销
     * WorkManager + 立刻停掉正在跑的那一轮值守。打开时不因为任何前置条件缺失而拒绝 ——
     * 开关保持 ON，卡片告诉用户缺什么、点哪里补。
     */
    private fun saveDutyEnabled(enabled: Boolean) {
        scope.launch {
            val cfg = try {
                withContext(Dispatchers.IO) {
                    val current = stateStore.loadConfig()
                    stateStore.saveConfig(current.copy(dutyEnabled = enabled))
                    current.copy(dutyEnabled = enabled)
                }
            } catch (e: CorruptionException) {
                recordCorruption("保存自动值守开关", e)
                statusText = "本地配置损坏：自动值守开关没能保存。"
                return@launch
            }
            formDutyEnabled = enabled
            configState = cfg
            corruptStateMessage = null
            WidgetUpdater.requestImmediate(applicationContext, WidgetRefreshSignals.DUTY_TOGGLED)
            if (!enabled) {
                RuntimeNotifications.disableAutoDutyScheduling(this@MainActivity)
                statusText = "自动值守已关闭，正在运行的值守已停止，后续后台闹钟已全部取消。"
                showToast("自动值守已关闭")
            } else {
                showToast("自动值守已开启")
                reconcileDutyForeground()
            }
        }
    }

    /**
     * 自动值守页的开关即时生效（Spec #41）：拨动即落盘并触发对应的排程 / 取消副作用。
     * 总开关复用 [saveDutyEnabled]，保持功能引导观察同一份落盘状态。
     */
    private fun saveGuardToggle(toggle: AutoGuardSwitch, value: Boolean) {
        if (toggle == AutoGuardSwitch.DUTY) {
            saveDutyEnabled(value)
            return
        }
        scope.launch {
            val current = try {
                withContext(Dispatchers.IO) { stateStore.loadConfig() }
            } catch (e: CorruptionException) {
                recordCorruption("保存自动值守开关", e)
                showToast("本地配置损坏，设置没能保存")
                return@launch
            }
            val next = AutoGuardConfigEditor.applyToggle(current, toggle, value)
            try {
                withContext(Dispatchers.IO) { stateStore.saveConfig(next) }
            } catch (e: CorruptionException) {
                recordCorruption("保存自动值守开关", e)
                showToast("本地配置损坏，设置没能保存")
                return@launch
            }
            configState = next
            corruptStateMessage = null
            formAcceptNumber = next.accepts("NUMBER")
            formAcceptScan = next.accepts("SCAN")
            formNotifyOnResult = next.notifyOnResult
            afterConfigChanged(next, toggle.title)
            showToast(toggle.title + "已更新")
        }
    }

    /** 调试包改节奏参数：立即生效，只影响调试排障。 */
    private fun saveGuardRhythm(rhythm: AutoGuardRhythm, text: String) {
        scope.launch {
            val current = try {
                withContext(Dispatchers.IO) { stateStore.loadConfig() }
            } catch (e: CorruptionException) {
                recordCorruption("保存值守节奏", e)
                return@launch
            }
            val next = AutoGuardConfigEditor.applyRhythm(current, rhythm, text)
            if (next == current) return@launch
            try {
                withContext(Dispatchers.IO) { stateStore.saveConfig(next) }
            } catch (e: CorruptionException) {
                recordCorruption("保存值守节奏", e)
                return@launch
            }
            configState = next
            formPollInterval = next.pollIntervalMillis.toString()
            formPollJitter = next.pollJitterMillis.toString()
            formMorningSync = next.morningSyncLocalTime
            formWakeLead = next.wakeLeadMinutes.toString()
            afterConfigChanged(next, rhythm.title)
        }
    }

    /** 保存手动输入的坐标覆盖（#345）。 */
    private fun saveCoordinateOverridePoint(target: String, latitude: Double, longitude: Double) {
        scope.launch {
            val base = try {
                withContext(Dispatchers.IO) { stateStore.loadConfig() }
            } catch (e: CorruptionException) {
                recordCorruption("手动改点", e)
                statusText = "本地配置损坏：手动改点没能保存。"
                return@launch
            }
            when (
                val outcome = edu.swun.aci.app.ui.CoordinateOverrideLogic.saveCoordinateOverride(
                    config = base,
                    target = target,
                    latitude = latitude,
                    longitude = longitude,
                )
            ) {
                is ValidationOutcome.Invalid -> {
                    statusText = outcome.message
                    showToast(outcome.message)
                }
                is ValidationOutcome.Valid -> {
                    val cfg = outcome.value
                    try {
                        withContext(Dispatchers.IO) { stateStore.saveConfig(cfg) }
                    } catch (e: CorruptionException) {
                        recordCorruption("手动改点", e)
                        statusText = "本地配置损坏：手动改点没能保存。"
                        return@launch
                    }
                    configState = cfg
                    corruptStateMessage = null
                    afterConfigChanged(cfg, "手动改点")
                    val msg = "已保存「" + target + "」坐标。"
                    statusText = msg
                    showToast(msg)
                }
            }
        }
    }

    /** 恢复内置楼栋默认坐标或删除非内置手动绑定（#345）。 */
    private fun restoreCoordinateOverridePoint(target: String) {
        scope.launch {
            val base = try {
                withContext(Dispatchers.IO) { stateStore.loadConfig() }
            } catch (e: CorruptionException) {
                recordCorruption("恢复默认坐标", e)
                statusText = "本地配置损坏：操作没能保存。"
                return@launch
            }
            val cfg = edu.swun.aci.app.ui.CoordinateOverrideLogic.deleteCoordinateOverrideOrBinding(base, target)
            try {
                withContext(Dispatchers.IO) { stateStore.saveConfig(cfg) }
            } catch (e: CorruptionException) {
                recordCorruption("恢复默认坐标", e)
                statusText = "本地配置损坏：操作没能保存。"
                return@launch
            }
            configState = cfg
            corruptStateMessage = null
            afterConfigChanged(cfg, "恢复默认坐标")
            val msg = if (edu.swun.aci.signer.BuildingRegistry.match(target) != null) {
                "已恢复「" + target + "」默认坐标。"
            } else {
                "已删除「" + target + "」手动绑定。"
            }
            statusText = msg
            showToast(msg)
        }
    }

    /** 解析「洞察配置 · 课程标签与学分」的覆盖 JSON；坏的整份丢掉，不猜半份。 */
    private fun parseCourseOverrides(raw: String): Map<String, InsightEngine.CourseLabelOverride> {
        if (raw.isBlank()) return emptyMap()
        return try {
            val root = org.json.JSONObject(raw)
            val out = LinkedHashMap<String, InsightEngine.CourseLabelOverride>()
            root.keys().forEach { name ->
                val one = root.optJSONObject(name) ?: return@forEach
                out[name] = InsightEngine.CourseLabelOverride(
                    type = one.optString("type").takeIf { s -> s.isNotBlank() },
                    credits = if (one.has("credits")) one.optDouble("credits").takeIf { c -> !c.isNaN() } else null,
                    water = if (one.has("water")) one.optBoolean("water") else null,
                )
            }
            out
        } catch (e: Exception) {
            emptyMap()
        }
    }

    /** 覆盖写回偏好：空表就清掉，不留 `{}` 这种「看着改过」的残留。 */
    private fun persistCourseOverrides() {
        if (courseOverridesState.isEmpty()) {
            uiPrefs.courseOverrides = ""
            return
        }
        val root = org.json.JSONObject()
        courseOverridesState.forEach { (name, o) ->
            val one = org.json.JSONObject()
            o.type?.let { one.put("type", it) }
            o.credits?.let { one.put("credits", it) }
            o.water?.let { one.put("water", it) }
            root.put(name, one)
        }
        uiPrefs.courseOverrides = root.toString()
    }

    private fun saveAllConfig() {        val types = linkedSetOf<String>()
        if (formAcceptGeneral) types.add("GENERAL")
        if (formAcceptNumber) types.add("NUMBER")
        if (formAcceptScan) types.add("SCAN")
        val outcome = applyConfigEdit(configState, formDutyEnabled, formMorningSync, formSilentWhenNoClass,
            formAutoRelogin, types, formAllowFallback, formFallbackLat, formFallbackLng, formFallbackAcc,
            formBefore, formAfter, formWakeLead, formMergeGap, formPollInterval, formPollJitter,
            formOnlyClass, formNotifyOnResult)
        when (outcome) {
            is ValidationOutcome.Invalid -> {
                statusText = "参数未保存：" + outcome.message
                showToast(outcome.message)
            }
            is ValidationOutcome.Valid -> scope.launch {
                val cfg = try {
                    withContext(Dispatchers.IO) { stateStore.saveConfig(outcome.value); outcome.value }
                } catch (e: CorruptionException) {
                    recordCorruption("保存全部参数", e)
                    statusText = "本地配置损坏：参数没能保存。"
                    return@launch
                }
                configState = cfg
                configFormDirty = false
                corruptStateMessage = null
                statusText = "全部参数已保存。"
                showToast("全部参数已保存")
                afterConfigChanged(cfg, "参数保存")
            }
        }
    }

    /** 配置写完之后的统一收口：关着就撤排程，开着就走同一套前台对账。 */
    private fun afterConfigChanged(cfg: SignerConfig, where: String) {
        if (!cfg.dutyEnabled) {
            RuntimeNotifications.disableAutoDutyScheduling(this)
        } else {
            scope.launch { reconcileDutyForeground() }
        }
        statusText = where + "：已按新配置更新。"
    }

    /**
     * 读一屏「记录日志」：**两个来源一次读完，再一次性替换状态**。
     *
     * 为什么不在 Composable 里各读各的：轨迹读 SharedPreferences、记录读 DataStore，
     * 两次读之间用户可能已经翻页。只要各自 setState，就会出现「轨迹属于新日期、记录还是旧日期」
     * 的中间态。这里用 [LogPageState.loadRequest] 做守卫：晚到的旧请求整体丢弃。
     *
     * 读盘之外的判断一条也不做 —— 排序 / 脱敏 / 空态文案全在 [buildLogTimeline]。
     */
    private fun reloadLogTimeline() {
        val request = logPageState.loadRequest
        scope.launch {
            val store = stateStore as DataStoreStateStore
            val result = try {
                withContext(Dispatchers.IO) {
                    Triple(
                        RecentRunLogStore.read(applicationContext),
                        store.loadDailySummary(request.date),
                        store.loadDailySignRecords(request.date),
                    )
                }
            } catch (e: CorruptionException) {
                recordCorruption("读取记录日志", e)
                statusText = "本地记录损坏：记录日志没能读出。"
                return@launch
            }
            // 翻页 / 刷新后再回来的旧结果：整份丢弃，不能让旧日期盖掉新页面。
            if (logPageState.loadRequest != request) return@launch
            val projection = buildLogTimeline(
                entries = result.first,
                date = request.date,
                records = result.third,
                events = result.second.events,
                zone = ZoneId.systemDefault(),
                today = LocalDate.now(),
            )
            logTimelineState = projection
            dailySummaryState = result.second
            dailyRecordsState = result.third
        }
    }

    /** 老入口（今日控制面板）仍按「当前选中日期」重读，语义与刷新一致。 */
    private fun loadDailyRecords() {
        logPageState = logPageState.refresh()
        reloadLogTimeline()
    }

    /**
     * 「最近运行日志（脱敏）」。
     *
     * 存在的理由只有一条：真机测试时用户没有 adb logcat。息屏跑完解锁回来，
     * 这里必须能回答「每轮耗时多久 / 是 ok 还是 rushi_blocked」。
     */
    @Composable
    private fun RecentLogSection() {
        val context = LocalContext.current
        var entries by remember { mutableStateOf<List<RunLogEntry>>(emptyList()) }
        LaunchedEffect(logRefreshTick) {
            entries = withContext(Dispatchers.IO) { RecentRunLogStore.read(context) }
        }
        SectionTitle("最近运行日志（已脱敏，最多 " + RecentRunLog.MAX_ENTRIES + " 条）")
        Row {
            OutlinedButton(onClick = {
                entries = RecentRunLogStore.read(context)
                statusText = "已刷新最近运行日志。"
            }) { Text("刷新") }
            TextButton(onClick = {
                RecentRunLogStore.clear(context)
                entries = emptyList()
                statusText = "已清空最近运行日志。"
            }) { Text("清空") }
        }
        if (entries.isEmpty()) {
            Text("暂无记录。跑一次「立即前台校验」或锁屏测试后回来刷新。", style = MaterialTheme.typography.bodySmall)
        } else {
            Column(modifier = Modifier.fillMaxWidth()) {
                entries.forEach { entry ->
                    Text(RecentRunLog.render(entry), style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }

    /**
     * **独立全屏**的教务登录页。
     *
     * 这里唯一的 P3 改动是 [loginLandedOnJwc]：只有**真的**落到教务域才算「登录成功」，
     * 退出时才清会话阻塞并触发前台对账。否则用户只是打开看了一下又返回，也会被算成
     * 一次成功登录 —— 那张卡会先清空、下一轮同步立刻又失败。
     *
     * 其余诊断（HTTP 错误 / 网络错误 / 控制台 ERROR / 课表探针 / 实时刷新）全部保留：
     * 白屏问题只能靠这几行定位。
     */
    @Composable
    private fun FullScreenWebPage(
        initialUrl: String,
        onExit: () -> Unit,
        onStatus: (String) -> Unit,
    ) {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        var removeWvMarker by remember { mutableStateOf(UaMarkerPreference.isRemoveMarkerEnabled(context)) }
        var currentUrl by remember { mutableStateOf(initialUrl) }
        // 这次的登录是否**落地教务域**（登录成功的唯一判据）。
        var loginLandedOnJwc by remember { mutableStateOf(JwcUrl.isJwcUrl(initialUrl)) }
        var errorLine by remember { mutableStateOf("") }
        var probeLine by remember { mutableStateOf("") }
        var pageLine by remember {
            mutableStateOf(WebDiagnostics.pageLine(initialUrl, JwcUrl.isJwcUrl(initialUrl)))
        }
        var scheduleLine by remember { mutableStateOf("") }
        var consoleLine by remember { mutableStateOf("") }
        val diagnostic = WebDiagnostics.composeLines(
            errorLine = errorLine,
            probeLine = probeLine,
            scheduleLine = scheduleLine,
            consoleLine = consoleLine,
            pageLine = pageLine,
        ).joinToString("\n")
        var probing by remember { mutableStateOf(false) }
        val channel = remember { ProbeChannel() }
        val viewRef = remember { mutableStateOf<WebView?>(null) }

        BackHandler {
            exitFullScreen(viewRef.value, channel, loginLandedOnJwc, onExit, onStatus)
        }

        Column(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 8.dp, end = 8.dp, top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = {
                    exitFullScreen(viewRef.value, channel, loginLandedOnJwc, onExit, onStatus)
                }) {
                    Text("返回")
                }
                Text(
                    JwcUrl.safeOriginLabel(currentUrl),
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
            }
            Row(modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
                OutlinedButton(onClick = {
                    errorLine = ""
                    probeLine = ""
                    scheduleLine = ""
                    consoleLine = ""
                    viewRef.value?.reload()
                }) { Text("刷新") }
                OutlinedButton(onClick = {
                    viewRef.value?.loadUrl(CasLoginContract.CAS_LOGIN_URL)
                }) { Text("去登录页") }
                OutlinedButton(
                    enabled = !probing,
                    onClick = {
                        val view = viewRef.value
                        if (view == null) {
                            probeLine = "探针失败 · 页面还没准备好"
                            return@OutlinedButton
                        }
                        probing = true
                        probeLine = ""
                        scheduleLine = ""
                        scope.launch {
                            val started = System.currentTimeMillis()
                            val report = channel.probeOnce(view, requireUser = false)
                            val elapsed = System.currentTimeMillis() - started
                            probeLine = WebDiagnostics.probeLine(
                                report.result.state.wire,
                                report.result.detail,
                                elapsed,
                            )
                            scheduleLine = report.schedule?.let { WebDiagnostics.scheduleLine(it) } ?: ""
                            probing = false
                        }
                    },
                ) { Text(if (probing) "探针中…" else "用本页测探针") }
            }
            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    if (removeWvMarker) "移除 UA 中的 ; wv)" else "保留 UA 中的 ; wv)",
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f),
                )
                Switch(
                    checked = removeWvMarker,
                    onCheckedChange = { enabled ->
                        removeWvMarker = enabled
                        UaMarkerPreference.setRemoveMarkerEnabled(context, enabled)
                        val view = viewRef.value
                        if (view != null) {
                            WebViewProfile.apply(view)
                            view.reload()
                        }
                    },
                )
            }
            Text(
                diagnostic,
                style = MaterialTheme.typography.bodySmall,
                maxLines = 5,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
            )
            AndroidView(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                factory = { ctx ->
                    @SuppressLint("SetJavaScriptEnabled")
                    val view = WebView(ctx)
                    WebViewProfile.apply(view)
                    channel.install(view)
                    view.webViewClient = object : WebViewClient() {
                        override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                            if (view != null && channel.hasPending()) {
                                channel.abortForRedirect(view, url)
                            }
                            if (url != null) currentUrl = url
                            errorLine = ""
                            probeLine = ""
                            scheduleLine = ""
                            consoleLine = ""
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            if (url != null) currentUrl = url
                            if (JwcUrl.isJwcUrl(url)) {
                                // 落地教务域：这次登录真的成功了。记下来供退出时使用。
                                loginLandedOnJwc = true
                                // 不 flush 的话，进程被系统回收后业务会话会「莫名消失」。
                                CookieManager.getInstance().flush()
                                onStatus("已登录教务，会话已保存。")
                            }
                            pageLine = WebDiagnostics.pageLine(url ?: currentUrl, JwcUrl.isJwcUrl(url))
                        }

                        override fun onReceivedHttpError(
                            view: WebView?,
                            request: android.webkit.WebResourceRequest?,
                            errorResponse: android.webkit.WebResourceResponse?,
                        ) {
                            val url = request?.url?.toString()
                            if (url != null && url.contains("favicon")) return
                            errorLine = WebDiagnostics.httpErrorLine(
                                errorResponse?.statusCode ?: -1,
                                url,
                                errorResponse?.reasonPhrase,
                            )
                        }

                        override fun onReceivedError(
                            view: WebView?,
                            request: android.webkit.WebResourceRequest?,
                            error: android.webkit.WebResourceError?,
                        ) {
                            if (request == null || !request.isForMainFrame) return
                            errorLine = WebDiagnostics.networkErrorLine(
                                error?.errorCode ?: -1,
                                error?.description?.toString(),
                                request.url.toString(),
                            )
                        }
                    }
                    view.webChromeClient = object : WebChromeClient() {
                        override fun onConsoleMessage(message: android.webkit.ConsoleMessage?): Boolean {
                            if (message == null) return true
                            if (message.messageLevel() != android.webkit.ConsoleMessage.MessageLevel.ERROR) {
                                return true
                            }
                            consoleLine = WebDiagnostics.consoleErrorLine(
                                message.message(),
                                message.sourceId(),
                                message.lineNumber(),
                            )
                            return true
                        }
                    }
                    view.loadUrl(initialUrl)
                    viewRef.value = view
                    view
                },
                onRelease = { view ->
                    WebViewLifecycle.release(view)
                    if (viewRef.value === view) viewRef.value = null
                },
            )
        }
    }

    /**
     * 退出全屏页的**唯一**出口：状态复位 + WebView 释放 + （仅在真登录成功时）对账。
     *
     * 为什么把 [loginLandedOnJwc] 作为参数传进来而不是在函数里重新判断一次 URL：
     * 这个值在页面生命周期里可能已经被后续导航改掉（例如登录成功后又跳去别的页），
     * 而在 onPageFinished 那一刻记下的「曾经落地教务域」才是我们要的事实。
     */
    private fun exitFullScreen(
        view: WebView?,
        channel: ProbeChannel,
        loginLandedOnJwc: Boolean,
        onExit: () -> Unit,
        onStatus: (String) -> Unit,
    ) {
        channel.clear()
        if (view != null) WebViewLifecycle.release(view)
        CookieManager.getInstance().flush()
        onStatus("已退出全屏教务页（会话已落盘）。")
        // 只有真的落地过教务域才算成功信号：清会话阻塞 + 触发一次前台对账。
        // 判据就是 loginLandedOnJwc 这一个布尔 —— 它在 onPageFinished 里由
        // JwcUrl.isJwcUrl(url) 置真。绝不因为「打开过登录页」就清阻塞：
        // 那会让卡片先说「已恢复」，下一轮同步立刻又失败。
        val landed = loginLandedOnJwc
        if (landed) {
            scope.launch {
                try {
                    RuntimeLedgerRecorder.onJwcLoginCompleted(stateStore)
                } catch (_: CorruptionException) {
                    // 账本坏了不影响用户已经完成的这次登录；下一次对账会重新记录。
                }
                reconcileDutyForeground()
            }
        }
        onExit()
    }

    @Composable
    private fun SectionTitle(text: String) {
        Text(text, style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
    }

    /**
     * 保存测试凭据 —— 同时**启用自动重登**，并清掉「凭据类」阻塞项。
     *
     * 用户刚刚亲手输入了一份**已知正确**的凭据：这是唯一合理的启用时机，也是一次
     * 真实的修复信号。清阻塞交给 [RuntimeLedgerRecorder.onCredentialsSaved]（它只清
     * 凭据 / 会话类，绝不动 CORRUPT_STATE 这类无关项），是否成功由下一次同步验证。
     *
     * 状态文件损坏（CorruptionException）绝不能伪装成「保存成功」。
     */
    private fun saveCredential() {
        val user = usernameInput.trim()
        val pass = passwordInput
        if (user.isEmpty() || pass.isEmpty()) {
            statusText = "账号或密码为空，未保存。"
            return
        }
        scope.launch {
            val ok = withContext(Dispatchers.IO) { vault.save(user, pass) }
            if (!ok) {
                statusText = "保存失败（可能是 Keystore 不可用）。"
                return@launch
            }
            // 保存成功后立刻清空内存里的明文输入态：Compose 的 state 会一直驻留到
            // 进程结束，留着等于把密码常驻在内存里（也会出现在无障碍树里）。
            passwordInput = ""
            val savedCfg = try {
                withContext(Dispatchers.IO) {
                    val cfg = stateStore.loadConfig()
                    val updated = cfg.copy(autoReloginEnabled = true)
                    stateStore.saveConfig(updated)
                    updated
                }
            } catch (e: CorruptionException) {
                recordCorruption("保存凭据后启用自动重登", e)
                null
            }
            if (savedCfg == null) {
                statusText = "测试账密已加密保存，但本地配置损坏：自动重登没能启用。请清除应用数据后重新设置。"
                return@launch
            }
            configState = savedCfg
            credentialState = "有"
            formAutoRelogin = true
            statusText = "测试账密已加密保存到本机（输入框已清空），自动重登已启用。"
            try {
                withContext(Dispatchers.IO) { RuntimeLedgerRecorder.onCredentialsSaved(stateStore) }
            } catch (e: CorruptionException) {
                recordCorruption("清除凭据类阻塞项", e)
                return@launch
            }
            // 启动一次前台对账去验证这份凭据（仅当总开关开着）。
            if (savedCfg.dutyEnabled) reconcileDutyForeground()
        }
    }

    /**
     * 清除测试凭据 —— 同时**关掉自动重登**。
     *
     * 不关的后果：配置里开关还是 true，而 vault 里已经没有凭据，下一轮自动恢复会
     * 反复走到「尚未保存凭据」并每次弹一条高优告警。
     */
    private fun clearCredential() {
        scope.launch {
            withContext(Dispatchers.IO) { vault.clear() }
            usernameInput = ""
            passwordInput = ""
            credentialState = "无"
            try {
                val updated = withContext(Dispatchers.IO) {
                    val cfg = stateStore.loadConfig()
                    val next = cfg.copy(autoReloginEnabled = false)
                    stateStore.saveConfig(next)
                    next
                }
                configState = updated
                formAutoRelogin = false
                statusText = "已清除本机保存的测试账密，自动重登已关闭。"
            } catch (e: CorruptionException) {
                recordCorruption("清除凭据后关闭自动重登", e)
                statusText = "已清除本机保存的测试账密；但本地配置损坏，自动重登开关没能关闭。"
            }
        }
    }

    /**
     * 预约 2 分钟后的锁屏探活，并把「排上了」变成**三处可见证据**：
     * Toast / 顶部状态文本 / IMPORTANCE_DEFAULT 确认通知（熄屏后唯一的证据）。
     */
    private fun scheduleLockScreenTest() {
        val ok = ProbeScheduler.scheduleLockScreenTest(this)
        if (ok) {
            val text = ProbeScheduler.confirmationText(this)
            statusText = text
            showToast("已预约，2 分钟后锁屏检查")
            RecentRunLogStore.append(this, "已预约锁屏检查：" + text)
            NotificationHelper.notify(
                this,
                NotificationHelper.CHANNEL_SCHEDULE_SUMMARY,
                NotificationHelper.NOTIFICATION_ID_SUMMARY,
                "已预约锁屏检查",
                text,
            )
        } else {
            val text = "没能排上精确闹钟：请先在权限体检里允许「精确闹钟」，再重试。"
            statusText = text
            showToast("预约失败：请允许精确闹钟")
            RecentRunLogStore.append(this, "预约锁屏检查失败：没能排上精确闹钟")
            NotificationHelper.notify(
                this,
                NotificationHelper.CHANNEL_SIGN_RESULT_ALERT,
                NotificationHelper.NOTIFICATION_ID_ALERT,
                "预约锁屏检查失败",
                text,
            )
        }
    }

    /**
     * 任何按钮点击都给一次即时反馈：真机上「点了没反应」是最难自证的一件事。
     *
     * 2026-12-05 起这个出口不再用系统 Toast，改为应用内轻提示（#239）：
     * 调用点与文案都不变，只有底层实现从系统窗口换成了根部宿主的浮层。
     */
    private fun showToast(text: String) {
        snackbarController.show(text)
    }

    /**
     * 跳到本应用的系统详情页 —— 自启动 / 后台行为的唯一入口。
     */
    private fun openAppDetailSettings() {
        try {
            startActivity(
                Intent(
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + packageName),
                ),
            )
            statusText = "请在本页允许「自启动」与「允许完全后台行为」，然后回来预约锁屏测试。"
        } catch (e: Exception) {
            statusText = "打开应用详情失败，请手动到系统设置 → 应用 里找到本应用。"
        }
    }

    /** 精确闹钟在 Android 13+ 默认不授予，必须把用户送到系统设置页。 */
    private fun openExactAlarmSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) {
            statusText = "当前系统版本不需要单独授权精确闹钟。"
            return
        }
        if (!ProbeScheduler.canScheduleExactAlarms(this)) {
            try {
                startActivity(
                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                        data = Uri.parse("package:" + packageName)
                    },
                )
                statusText = "请在系统页里允许「闹钟和提醒」。"
            } catch (e: Exception) {
                statusText = "打开精确闹钟设置失败，请手动到系统设置里允许。"
            }
        } else {
            statusText = "精确闹钟已允许。"
        }
    }

    /** 忽略电池优化：不引导的话，国产 ROM 锁屏后会把前台服务一起冻住。 */
    private fun requestIgnoreBatteryOptimizations() {
        val powerManager = getSystemService(POWER_SERVICE) as? PowerManager
        if (powerManager?.isIgnoringBatteryOptimizations(packageName) == true) {
            statusText = "已在电池优化白名单里。"
            return
        }
        try {
            startActivity(
                Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:" + packageName)
                },
            )
            statusText = "请在系统页里允许本应用后台运行。"
        } catch (e: Exception) {
            statusText = "打开电池优化设置失败，请手动到系统设置里允许后台运行。"
        }
    }

    /**
     * 安卓 13 及以上请求运行时通知权限。更低版本没有这项权限，
     * 点下去打开系统里的应用通知开关。
     */
    private fun openOrRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT >= NotificationHelper.POST_NOTIFICATIONS_SDK) {
            showToast("正在请求通知权限…")
            requestNotificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            openNotificationSettings()
        }
    }

    /** 应用级通知设置页（Android 8+）：关掉通知后所有结果与告警都静默消失。 */
    private fun openNotificationSettings() {
        try {
            startActivity(
                Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                },
            )
            statusText = "请在系统页里允许本应用发送通知。"
        } catch (e: Exception) {
            statusText = "打开通知设置失败，请手动到系统设置 → 应用 → 通知 里允许。"
        }
    }

    private companion object {
        /**
         * 前台 ticker 的节拍。
         *
         * 3 秒：比最长的心跳宽限（60 秒）小一个量级，界面能很快跟上「同步中 -> 轮询中」；
         * 又不至于每秒重组整页（真机上那是可感知的电量与掉帧）。
         */
        const val TICK_MILLIS: Long = 3_000L

        /** 前台重读签到失败事实的间隔（#222）。 */
        const val SIGN_FAILURE_REFRESH_MILLIS: Long = 5_000L

        /** 弹窗对象标识：同一对象的多次请求由控制器就地更新，不叠新窗口。 */
        const val COURSE_TYPE_POPUP = "insight.courseType"
        const val CORRUPT_STATE_POPUP = "app.corruptState"
        const val CORRUPT_DETAIL_POPUP = "pioneer.corruptDetail"

        /** 系统回投「组件已固定」的广播动作；只在应用内收发，所以不需要 exported。 */
        const val WIDGET_PIN_ACTION: String = "edu.swun.aci.app.action.WIDGET_PINNED"

        /** 乐观「已添加」最多撑这么久；用户取消系统确认框后就靠它回退。 */
        const val WIDGET_PENDING_TTL_MILLIS: Long = 6_000L
    }
}
