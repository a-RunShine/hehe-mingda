package edu.swun.aci.app.parity

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.kyant.backdrop.backdrops.rememberLayerBackdrop
import edu.swun.aci.app.BuildConfig
import edu.swun.aci.app.data.DutyBlockerKind
import edu.swun.aci.app.probe.DutyRemediationAction
import edu.swun.aci.app.probe.DutyWarningKind
import edu.swun.aci.app.ui.BuildingLocationProjection
import edu.swun.aci.app.ui.DutyBlockerCard
import edu.swun.aci.app.ui.DutyWarningBanner
import edu.swun.aci.app.ui.LocationRowTone
import edu.swun.aci.app.ui.MatchedBuildingRow
import edu.swun.aci.app.ui.PioneerTab
import edu.swun.aci.app.ui.UnexpectedLocationRow
import edu.swun.aci.app.ui.courseRoomPresentation
import edu.swun.aci.app.ui.app.AboutSubContent
import edu.swun.aci.app.ui.app.AppActions
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.AppThemeHost
import edu.swun.aci.app.ui.app.Appearance
import edu.swun.aci.app.ui.app.AppearanceSubContent
import edu.swun.aci.app.ui.app.BuildingLocationSubContent
import edu.swun.aci.app.ui.app.AppRoot
import edu.swun.aci.app.ui.app.AppUiState
import edu.swun.aci.app.ui.app.BottomBar
import edu.swun.aci.app.ui.app.CampusMapSheet
import edu.swun.aci.app.ui.app.CourseArchiveSheet
import edu.swun.aci.app.ui.app.DensityInsight
import edu.swun.aci.app.ui.app.FreeInsight
import edu.swun.aci.app.ui.app.HealthInsight
import edu.swun.aci.app.ui.app.HomeScreen
import edu.swun.aci.app.ui.app.HomeWarningSheet
import edu.swun.aci.app.ui.app.HomeWarningSlotMode
import edu.swun.aci.app.ui.app.HomeState
import edu.swun.aci.app.ui.app.LoginEntryScreen
import edu.swun.aci.app.ui.app.LoginReveal
import edu.swun.aci.app.ui.app.MainTab
import edu.swun.aci.app.ui.app.MeRoomsFact
import edu.swun.aci.app.ui.app.MeScreen
import edu.swun.aci.app.ui.app.MeSub
import edu.swun.aci.app.ui.app.MeSubPage
import edu.swun.aci.app.ui.campus.bus.BusBoardLoader
import edu.swun.aci.app.ui.campus.bus.CampusBusScreen
import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.bus.BusBoardProjector
import edu.swun.aci.app.ui.app.MeWidgetSheet
import edu.swun.aci.app.widget.BaseWidgetProvider
import edu.swun.aci.app.widget.WidgetInventory
import edu.swun.aci.app.ui.app.OnboardScreen
import edu.swun.aci.app.ui.app.Overlay
import edu.swun.aci.app.ui.app.PeriodInsight
import edu.swun.aci.app.ui.app.PrisonInsight
import edu.swun.aci.app.ui.app.guide.GuideAnchorRegistry
import edu.swun.aci.app.ui.app.guide.LocalGuideAnchorRegistry
import edu.swun.aci.app.ui.app.guide.guideAnchor
import edu.swun.aci.app.ui.app.popup.BottomSheetRequest
import edu.swun.aci.app.ui.app.popup.DialogRequest
import edu.swun.aci.app.ui.app.popup.FloatingCardRequest
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.app.ui.app.popup.PopupActionStyle
import edu.swun.aci.app.ui.app.popup.PopupController
import edu.swun.aci.app.ui.app.popup.PopupHost
import edu.swun.aci.app.ui.app.popup.SnackbarController
import edu.swun.aci.app.ui.app.popup.SnackbarHost
import edu.swun.aci.app.ui.app.popup.SpotlightGuideRequest
import edu.swun.aci.app.ui.app.ScheduleScreen
import edu.swun.aci.app.ui.app.SemesterInsight
import edu.swun.aci.app.ui.app.SemesterInsightPage
import edu.swun.aci.app.ui.app.TodayCourse
import edu.swun.aci.app.ui.app.TodayProgressSheet
import edu.swun.aci.app.ui.app.TuitionInsight
import edu.swun.aci.app.ui.app.TypeInsight
import edu.swun.aci.signer.CampusMap
import edu.swun.aci.signer.LocationBindingKind
import edu.swun.aci.signer.LocationRuleSpec
import edu.swun.aci.signer.SignerConfig
import edu.swun.aci.signer.UnmatchedLocation
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.HealthState
import edu.swun.aci.signer.LoginFailureMapper
import edu.swun.aci.signer.MorningSyncOutcome
import edu.swun.aci.signer.SessionLossReason
import edu.swun.aci.signer.SignFailure
import edu.swun.aci.signer.SignFailureReason
import java.time.LocalDateTime
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first

/**
 * 挂到被测应用现成的窗口上，不另做一扇会进安装包的门。
 *
 * [dark] 为真时把同一个组合根切到深色。[AppThemeHost] 就是线上 `MainActivity`
 * 用的那个呼吸口：深浅解析、色板下发、窗口底色与系统栏图标都由它负责，
 * 夹具**不另写一套假主题**，截到的深浅观感与真机一致。
 */
@Composable
fun ParityScreens(screen: String, dark: Boolean = false) {
    ParityAppFrame(dark) { Body(screen) }
}

@Composable
internal fun ParityAppFrame(dark: Boolean = false, content: @Composable () -> Unit) {
    AppThemeHost(appearance = if (dark) Appearance.DARK else Appearance.LIGHT) {
        MaterialTheme {
            val popups = remember { PopupController() }
            CompositionLocalProvider(
                LocalPopupController provides popups,
            ) {
                Surface(Modifier.fillMaxSize(), color = AppColors.Page) {
                    Box(Modifier.fillMaxSize()) {
                        content()
                        // 截图夹具复刻的是真实根部：课程档案、今日进度与待处理清单都走统一
                        // 弹窗系统的底部弹层，这里挂同一个宿主，截到的才是迁移后的真实形态。
                        PopupHost(popups)
                    }
                }
            }
        }
    }
}

@Composable
private fun Body(screen: String) {
    val state = ParityFixture.home
    when (screen) {
        "home" -> HomeParity(state)
        "home-duty-off" -> HomeParity(state.copy(dutyEnabled = false))
        // 真壳：液态玻璃底栏压在内容上，首页 / 课表自己的底部留白才能被截到。
        "shell-home" -> ShellParity(MainTab.HOME)
        "shell-schedule" -> ShellParity(MainTab.SCHEDULE)
        "semester-insight" -> MeSubPage(sub = MeSub.SEMESTER_INSIGHT, onBack = {}) {
            SemesterInsightPage(ParityFixture.home)
        }
        "schedule" -> ScheduleParity(week = ParityFixture.WEEK)
        "schedule-prev-week" -> ScheduleParity(week = (ParityFixture.WEEK - 1).coerceAtLeast(1))
        "drawer-today" -> {
            val course = ParityFixture.today.first()
            TodayProgressSheet(
                course = course,
                week = ParityFixture.WEEK,
                dayIndex = ParityFixture.TODAY_INDEX,
                guardOn = true,
                room = courseRoomPresentation(
                    SignerConfig.builtIn().roomRegistry().verdict(course.room, allowFallback = false),
                ),
                signed = false,
                pollSeconds = 8,
                nowMinutes = 9 * 60,
                onDismiss = {},
                onPickRoom = {},
            )
        }
        "drawer-archive" -> CourseArchiveSheet(
            course = ParityFixture.archiveCourse,
            credits = 4.0,
            onDismiss = {},
        )
        "map" -> {
            val point = CampusMap.points.first { it.name == "博学楼" }
            CampusMapSheet(
                roomName = "BX-202",
                initial = CampusMap.coordsOf(point),
                onDismiss = {},
                onConfirm = {},
            )
        }
        "me" -> MeParity()
        "me-appearance" -> MeParity(appearanceOpen = true)
        "me-widgets-added" -> MeParity(widgetsOpen = true, placed = listOf(1, 0, 0, 2))
        "building-location" -> BuildingLocationParity()
        "bus" -> BusParity(night = false)
        "bus-night" -> BusParity(night = true)
        "guide-spotlight" -> SpotlightGuideParity()
        "home-warning-single" -> HomeParity(warningHome(single = true))
        "home-warning-multi" -> HomeParity(warningHome(single = false))
        "shell-home-warning" -> HomeWarningShellParity(warningHome(single = false))
        // 首页失败态：深砖红卡片 + 错误图标 + 结果文案（#320 验收项）。
        "sign-failure" -> HomeParity(homeWithSignFailure())
        // 弹窗系统三种变体的深色证据：对话框 / 浮动卡片 / 底部弹层。
        "popup-dialog" -> PopupParity("dialog")
        "popup-float" -> PopupParity("float")
        "popup-sheet" -> PopupParity("sheet")
        "snackbar" -> SnackbarParity()
        "onboard" -> OnboardScreen(onLogin = {})
        "onboard-logged-in" -> OnboardScreen(onBack = {}, onLogin = {}, alreadyLoggedIn = true)
        "login-entry" -> LoginEntryIdle()
        "login-wrong" -> login(HealthState.SESSION_EXPIRED, SessionLossReason.CRED_REJECTED)
        "login-rushi" -> login(HealthState.RUSHI_BLOCKED, null)
        "login-api" -> login(HealthState.API_ERROR, null)
        else -> Insight(screen)
    }
}

/** 单条为未匹配体育馆；多条为通知权限、省电、体育馆三条顶部提醒，红色阻塞卡独立。槽位和清单都走首页自己的投影。 */
private fun warningHome(single: Boolean): HomeState {
    val base = ParityFixture.home
    val gym = UnmatchedLocation(
        originalName = "体育馆",
        suggestedRule = LocationRuleSpec(LocationBindingKind.EXACT_NAME, "体育馆"),
    )
    if (single) return base.copy(unmatchedLocations = listOf(gym))
    val duty = requireNotNull(base.duty)
    return base.copy(
        duty = duty.copy(
            blockerCards = listOf(
                DutyBlockerCard(
                    kind = DutyBlockerKind.EXACT_ALARM_DENIED,
                    cause = "系统没有允许精确闹钟，到点可能被推迟。",
                    steps = listOf("打开系统设置", "允许精确闹钟"),
                    action = DutyRemediationAction.OPEN_EXACT_ALARM_SETTINGS,
                ),
            ),
        ),
        dutyWarnings = listOf(
            DutyWarningBanner(
                kind = DutyWarningKind.NOTIFICATION_PERMISSION_MISSING,
                message = "没有通知权限：签到结果与异常告警只能在应用内查看。",
                action = DutyRemediationAction.OPEN_NOTIFICATION_SETTINGS,
                roomName = null,
            ),
            DutyWarningBanner(
                kind = DutyWarningKind.BATTERY_OPTIMIZATION_NOT_IGNORED,
                message = "还在省电名单里，后台可能被停掉。",
                action = DutyRemediationAction.OPEN_BATTERY_OPTIMIZATION,
                roomName = null,
            ),
        ),
        unmatchedLocations = listOf(gym),
    )
}

/**
 * 首页失败态：一条仍在上课窗口内的签到失败事实，由首页自己的投影画成深砖红卡片。
 *
 * 时刻取夹具启动时，有效期留一小时：截图期间不会自己过期，也不会落回日常态。
 */
private fun homeWithSignFailure(): HomeState {
    val now = System.currentTimeMillis()
    return ParityFixture.home.copy(
        signFailures = listOf(
            SignFailure(
                activityId = "PARITY-FAIL-1",
                courseName = "大学物理",
                roomName = "BX-202",
                courseTime = "08:30-10:05",
                occurredAtEpochMillis = now,
                expiresAtEpochMillis = now + 60 * 60 * 1000L,
                reason = SignFailureReason.OUT_OF_SCOPE,
                detail = "提交被拒：当前位置不在活动允许范围内。",
            ),
        ),
        signFailuresLoaded = true,
    )
}

/**
 * 弹窗三种变体：对话框、浮动卡片、底部弹层，都走真实宿主（[ParityScreens] 根部那一个）。
 *
 * 内容只放标题与动作，够看清深浅两套下的面、字、描边与遮罩；动作都是空实现。
 */
@Composable
private fun PopupParity(kind: String) {
    val popups = LocalPopupController.current
    HomeScreen(
        state = ParityFixture.home,
        username = "演示",
        onToggleDuty = {},
        onOpenSchedule = {},
    )
    LaunchedEffect(kind) {
        when (kind) {
            "dialog" -> popups.show(
                DialogRequest(
                    objectId = "parity.dialog",
                    title = "退出登录？",
                    message = "退出后需要重新输入账号和密码。",
                    confirmLabel = "退出登录",
                    dismissLabel = "取消",
                    confirmStyle = PopupActionStyle.DESTRUCTIVE,
                    onConfirm = {},
                ),
            )
            "float" -> popups.show(
                FloatingCardRequest(
                    objectId = "parity.float",
                    kicker = "签到失败 · 1 条",
                    title = "1 节课没签上",
                    subtitle = "大学物理 · 08:30-10:05",
                    confirmLabel = "去处理",
                    dismissLabel = "知道了",
                    onConfirm = {},
                ),
            )
            else -> popups.show(
                BottomSheetRequest(
                    objectId = "parity.sheet",
                    title = "待处理提醒",
                    subtitle = "共 2 项",
                    content = {
                        Text("体育馆 · 本学期 1 节", color = AppColors.Ink, fontSize = 15.sp)
                        Text(
                            "还在省电名单里，后台可能被停掉。",
                            color = AppColors.Ink3,
                            fontSize = 13.sp,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    },
                ),
            )
        }
    }
}

/** 轻提示：与线上同一条渲染路径，只是把自动消失拉长到截图等得起。 */
@Composable
private fun SnackbarParity() {
    val snackbars = remember { SnackbarController() }
    LaunchedEffect(Unit) {
        snackbars.show("已复制日志路径", actionLabel = "查看", durationMs = 60_000)
    }
    Box(Modifier.fillMaxSize()) {
        HomeScreen(
            state = ParityFixture.home,
            username = "演示",
            onToggleDuty = {},
            onOpenSchedule = {},
        )
        SnackbarHost(snackbars)
    }
}

/**
 * 聚光灯引导首屏：目标控件挂锚点修饰符，请求里只放文案与一个假的锚点提供者。
 *
 * 这一票不接真实引导流程；这里只证明「页面挂一个修饰符 → 弹窗模块能画出洞、
 * 高亮圈与气泡」。锚点量到之后才 show，截图不会停在居中退化的那一帧。
 */
@Composable
private fun SpotlightGuideParity() {
    val anchors = remember { GuideAnchorRegistry() }
    val popups = LocalPopupController.current
    CompositionLocalProvider(LocalGuideAnchorRegistry provides anchors) {
        Box(
            Modifier
                .fillMaxSize()
                .background(Color(0xFFF6F4F1))
                .statusBarsPadding()
                .padding(20.dp),
        ) {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    text = "首页",
                    color = Color(0xFF101318),
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 56.dp)
                        // 页面侧唯一的引导接入点：只交出「这是哪一步」。
                        .guideAnchor(SPOTLIGHT_DEMO_STEP)
                        .clip(RoundedCornerShape(24.dp))
                        .background(Color.White)
                        .padding(horizontal = 24.dp, vertical = 20.dp),
                ) {
                    Column {
                        Text(
                            text = "自动值守",
                            color = Color(0xFF101318),
                            fontSize = 17.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "已开启 · 会在可签时段自动签到",
                            color = Color(0xFF626C7C),
                            fontSize = 13.sp,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit) {
        // 等锚点真的量到再弹，截图里的洞才对得上目标控件。
        snapshotFlow { anchors.bounds(SPOTLIGHT_DEMO_STEP) }.filterNotNull().first()
        popups.show(
            SpotlightGuideRequest(
                objectId = "function-guide",
                stepLabel = "第 1 步 / 共 4 步",
                title = "它会替你值守",
                body = "到了可签时段会自动签到。先确认手机允许它在后台运行，否则到点也不会提醒你。",
                anchor = { anchors.bounds(SPOTLIGHT_DEMO_STEP) },
                onContinue = {},
                onSkip = {},
                onExit = {},
            ),
        )
    }
}

private const val SPOTLIGHT_DEMO_STEP = "INTRO"

/**
 * 校车页的浅色 / 深夜两态。用真实二级页外壳与真实 board 推算，只把时刻表换成夹具。
 *
 * `fixedNow` 固定住截图时刻：白天看到下一班高亮，深夜看到收班与明日首班。
 */
@Composable
private fun BusParity(night: Boolean) {
    val now = LocalDateTime.of(
        2026,
        12,
        7,
        if (night) 23 else 14,
        if (night) 0 else 0,
    )
    val loader = BusBoardLoader { query ->
        Readout.Fresh(
            BusBoardProjector.project(
                ParityFixture.busSchedule,
                query.direction,
                query.dayType,
                query.now,
            ),
        )
    }
    MeSubPage(sub = MeSub.BUS, onBack = {}) {
        CampusBusScreen(loader = loader, fixedNow = now)
    }
}

@Composable
private fun BuildingLocationParity() {
    MeSubPage(sub = MeSub.ROOMS, onBack = {}) {
        BuildingLocationSubContent(
            projection = BuildingLocationProjection(
                unexpected = listOf(
                    UnexpectedLocationRow(
                        originalName = "体育馆",
                        tone = LocationRowTone.AMBER,
                        note = "",
                        courseCount = 1,
                        detail = "本学期 1 节",
                    ),
                    UnexpectedLocationRow(
                        originalName = "TY-101",
                        tone = LocationRowTone.GREEN,
                        note = "整栋前缀 TY",
                        courseCount = 2,
                        detail = "整栋前缀 TY · 本学期 2 节",
                    ),
                ),
                matchedBuildings = listOf(
                    MatchedBuildingRow(
                        buildingName = "博学楼",
                        locations = listOf("BX-202"),
                        courseCount = 3,
                        detail = "BX-202 · 3 节",
                    ),
                ),
            ),
            onPick = { _, _ -> },
        )
    }
}

@Composable
private fun HomeParity(state: HomeState) {
    // 清单画在底栏之后：与 AppRoot 保持同一层级，否则截图里看不到真实的遮挡关系。
    var sheetOpen by remember { mutableStateOf(false) }
    LaunchedEffect(state.homeWarnings.display.mode) {
        if (state.homeWarnings.display.mode != HomeWarningSlotMode.MULTIPLE) sheetOpen = false
    }
    Box(Modifier.fillMaxSize()) {
        HomeScreen(
            state = state,
            username = "演示",
            onToggleDuty = {},
            onOpenSchedule = {},
            onWarningSheetChange = { sheetOpen = it },
        )
        if (sheetOpen && state.homeWarnings.display.mode == HomeWarningSlotMode.MULTIPLE) {
            HomeWarningSheet(
                projection = state.homeWarnings,
                onDismiss = { sheetOpen = false },
                onEntry = {},
            )
        }
    }
}

/**
 * 真壳对拍：底栏 + 待处理清单同屏。用来证明清单盖在底栏之上，
 * 而不是像 [HomeParity] 那样根本没有底栏可盖。
 */
@Composable
private fun HomeWarningShellParity(state: HomeState) {
    val backdrop = rememberLayerBackdrop()
    var sheetOpen by remember { mutableStateOf(true) }
    Box(Modifier.fillMaxSize()) {
        HomeScreen(
            state = state,
            username = "演示",
            onToggleDuty = {},
            onOpenSchedule = {},
            onWarningSheetChange = { sheetOpen = it },
        )
        BottomBar(
            selected = MainTab.HOME,
            onSelect = {},
            backdrop = backdrop,
            modifier = Modifier.align(Alignment.BottomCenter),
        )
        if (sheetOpen) {
            HomeWarningSheet(
                projection = state.homeWarnings,
                onDismiss = { sheetOpen = false },
                onEntry = {},
            )
        }
    }
}

@Composable
private fun ScheduleParity(week: Int) {
    ScheduleScreen(
        semester = ParityFixture.semester,
        week = week,
        maxWeek = ParityFixture.MAX_WEEK,
        todayIndex = ParityFixture.TODAY_INDEX,
        currentWeek = ParityFixture.WEEK,
        syncing = false,
        termName = ParityFixture.TERM,
        onWeekChange = {},
        onJumpToday = {},
    )
}

@Composable
private fun ShellParity(tab: MainTab) {
    AppRoot(
        state = shellState(),
        tab = tab,
        overlay = Overlay.NONE,
        actions = ParityActions,
        meSubContent = { _, _, _ -> },
        coldStart = false,
    )
}

/** 已登录、已看过引导、不播冷启动。底栏走 AppRoot 里那条真折射药丸。 */
private fun shellState(): AppUiState {
    val home = ParityFixture.home
    return AppUiState(
        onboarded = true,
        loggedIn = true,
        username = "演示",
        studentName = "演示",
        studentClass = "演示班",
        syncing = false,
        loginError = null,
        home = home,
        semester = ParityFixture.semester,
        currentWeek = ParityFixture.WEEK,
        viewWeek = ParityFixture.WEEK,
        maxWeek = ParityFixture.MAX_WEEK,
        todayIndex = ParityFixture.TODAY_INDEX,
        termName = ParityFixture.TERM,
        lastSyncText = "上次同步 今天 12:00",
        versionName = BuildConfig.VERSION_NAME,
        buildDate = "2026-12-02",
        permGranted = 2,
        duty = home.duty,
        showWeekend = false,
    )
}

private object ParityActions : AppActions {
    override fun onOpenOnboard() = Unit
    override fun onAcceptOnboard() = Unit
    override fun onOpenLogin() = Unit
    override fun onCloseOverlay() = Unit
    override fun onSubmitLogin(username: String, password: String) = Unit
    override fun onOpenJwc() = Unit
    override fun onSelectTab(tab: MainTab) = Unit
    override fun onWeekChange(week: Int) = Unit
    override fun onToggleDuty(enabled: Boolean) = Unit
    override fun onFixBlocker() = Unit
    override fun onFixSyncFailure() = Unit
    override fun onOpenPioneer(tab: PioneerTab) = Unit
    override fun onSaveBasics(maxWeek: Int, annualFee: Int) = Unit
    override fun onLogout() = Unit
    override fun onOpenCourse(
        course: CourseScheduleItem,
        triggerFocus: androidx.compose.ui.focus.FocusRequester?,
    ) = Unit
    override fun onOpenTodayCourse(course: TodayCourse) = Unit
}

@Composable
private fun MeParity(
    widgetsOpen: Boolean = false,
    appearanceOpen: Boolean = false,
    placed: List<Int> = listOf(0, 0, 0, 0),
) {
    var about by remember { mutableStateOf(false) }
    var appearance by remember { mutableStateOf(appearanceOpen) }
    var widgets by remember { mutableStateOf(widgetsOpen) }
    var widgetPreview by remember { mutableStateOf<edu.swun.aci.app.widget.WidgetForm?>(null) }
    // 模拟主壳的乐观值：请求成功先算已添加，和 AppRoot 消费同一条规则。
    var pending by remember { mutableStateOf(emptySet<edu.swun.aci.app.widget.WidgetForm>()) }
    Box(Modifier.fillMaxSize()) {
        if (about) {
            MeSubPage(sub = MeSub.ABOUT, onBack = { about = false }) {
                AboutSubContent(
                    versionName = BuildConfig.VERSION_NAME,
                    termName = ParityFixture.TERM,
                    loggedIn = true,
                    onReadNotice = {},
                    onLogout = {},
                )
            }
        } else if (appearance) {
            MeSubPage(sub = MeSub.APPEARANCE, onBack = { appearance = false }) {
                AppearanceSubContent(appearance = Appearance.SYSTEM, onSelect = {})
            }
        } else {
            MeScreen(
                username = "demo",
                studentName = "演示",
                studentClass = "演示班",
                syncing = false,
                lastSyncText = "上次同步 今天 12:00",
                termName = ParityFixture.TERM,
                maxWeek = ParityFixture.MAX_WEEK,
                versionName = BuildConfig.VERSION_NAME,
                buildDate = "2026-12-02",
                dutyEnabled = true,
                permGranted = 2,
                rooms = MeRoomsFact.Scanned(matched = 1, unmatched = 2),
                widgetCount = 0,
                onAccount = {},
                onOpenGuard = {},
                onOpenSeat = {},
                onOpenPerms = {},
                onOpenSim = {},
                onOpenRooms = {},
                onOpenSemesterInsight = {},
                onOpenTConfig = {},
                onOpenLog = {},
                onOpenWidgets = { widgets = true },
                onOpenAppearance = { appearance = true },
                onOpenAbout = { about = true },
            )
            MeWidgetSheet(
                open = widgets,
                inventory = WidgetInventory.of(BaseWidgetProvider.FORMS, placed, true).withPending(pending),
                previewing = widgetPreview,
                onPreviewChange = { widgetPreview = it },
                onPin = { form ->
                    pending = pending + form
                    true
                },
                onDismiss = {
                    widgets = false
                    widgetPreview = null
                },
            )
        }
    }
}

/** 冷启动落定后的独立登录页：没有报错，也没有返回键。 */
@Composable
private fun LoginEntryIdle() {
    LoginEntryScreen(
        initialUsername = "",
        errorMessage = null,
        submitting = false,
        onSubmit = { _, _ -> },
        reveal = LoginReveal.Normal,
    )
}

@Composable
private fun login(state: HealthState, reason: SessionLossReason?) {
    val failure = LoginFailureMapper.of(MorningSyncOutcome.Failed(state, "parity", reason))
    LoginEntryScreen(
        initialUsername = "demo",
        errorMessage = failure.message,
        submitting = false,
        onBack = {},
        onSubmit = { _, _ -> },
        onOpenJwc = {},
        failureKind = failure.kind,
        failureTitle = failure.title,
        failureHint = failure.hint,
        reveal = LoginReveal.Normal,
    )
}

@Composable
private fun Insight(screen: String) {
    Box(
        Modifier
            .fillMaxSize()
            .background(Color(0xFFF6F4F1))
            .statusBarsPadding()
            .padding(16.dp),
    ) {
        val state = ParityFixture.home
        when (screen) {
            // 逐卡夹具服务于「学期洞察」二级页；首页九卡口径已随 #356 退场。
            "semester-insight-tuition" -> TuitionInsight(state)
            "semester-insight-period" -> PeriodInsight(state)
            "semester-insight-type" -> TypeInsight(state)
            "semester-insight-density" -> DensityInsight(state)
            "semester-insight-health" -> HealthInsight(state)
            "semester-insight-prison" -> PrisonInsight(state)
            "semester-insight-free" -> FreeInsight(state)
            else -> SemesterInsight(state)
        }
    }
}
