package edu.swun.aci.app.ui.app

import edu.swun.aci.app.ui.app.motion.ReflowSlot

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.PagerSnapDistance
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import edu.swun.aci.app.ui.app.hehe.HehePullToRefreshBox
import edu.swun.aci.app.data.BrowsingUiState
import edu.swun.aci.app.ui.app.popup.PopupTrigger
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.app.ui.app.popup.rememberReducedMotion
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.InsightEngine
import edu.swun.aci.signer.ScheduleGridPlan
import edu.swun.aci.signer.ScheduleGridPlanner
import edu.swun.aci.signer.SemesterSchedule
import java.time.LocalDate
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * 课块是否就是失败事实对应的那一段课（#223）。
 *
 * 同一门课一天可能有两段（1-2 节 / 3-4 节），只按课程名会把两段都标成「没签上」。
 * 失败事实记的是 `kssj-jssj`，优先用它区分；任一侧缺时间时退回只比课程名，
 * 宁可多标一段，也不要漏掉真正失败的那一段。
 */
internal fun blockMatchesFailure(
    courseName: String,
    courseTime: String,
    blockCourseName: String,
    blockStart: String,
    blockEnd: String,
): Boolean {
    if (blockCourseName.isBlank() || blockCourseName != courseName) return false
    if (courseTime.isBlank() || blockStart.isBlank() || blockEnd.isBlank()) return true
    return courseTime == blockStart + "-" + blockEnd
}

/**
 * 课表行里的「没签上」入口（#223）。
 *
 * 和首页「去处理」一样是一个可见触发点：打开的是同一个失败浮窗，神奇动画的起点
 * 取这一行（失败课块）此刻的窗口矩形；关闭后焦点回到这个小标签。
 */
@Composable
private fun ScheduleFailureChip(
    onClickWithTrigger: (PopupTrigger) -> Unit,
    fallbackFocus: FocusRequester,
    rowBounds: () -> Rect?,
) {
    val focus = remember { FocusRequester() }
    var morphHidden by remember { mutableStateOf(false) }
    Text(
        "没签上",
        color = AppColors.BadInk,
        fontSize = 8.5.sp,
        lineHeight = 11.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        modifier = Modifier
            .padding(start = 3.dp, top = 1.dp)
            .alpha(if (morphHidden) 0f else 1f)
            .clip(RoundedCornerShape(5.dp))
            .background(AppColors.BadBg)
            .focusRequester(focus)
            .androidClickable {
                onClickWithTrigger(
                    PopupTrigger(
                        returnFocus = focus,
                        // 徽标随切页消失时，焦点退回所在课块。
                        fallback = fallbackFocus,
                        visible = rowBounds() != null,
                        bounds = rowBounds,
                        onMorphVisibility = { morphHidden = it },
                    ),
                )
            }
            .padding(horizontal = 4.dp, vertical = 1.dp),
    )
}

/**
 * 课表页：周次条 + 吸顶表头 + 11 节 × 7 天网格。
 *
 * 几何沿用原型：左列 30、行高 52、表头 34、课块圆角 6。周切换改由原生
 * [HorizontalPager] 承担（预渲染相邻周、1:1 跟手、相邻页轻微景深缩放），
 * 顶部「第 X 周」在固定高度裁剪容器内做方向滚轮翻转。
 *
 * 比起旧版：色盘改由 [AppColors.CourseTones] 提供协调暖色槽，卡片内边距收紧、
 * 标题与落款字号行高分层，避免常见中文课名每 3–4 字硬折行。
 */
@Composable
fun ScheduleScreen(
    semester: SemesterSchedule?,
    week: Int,
    maxWeek: Int,
    todayIndex: Int,
    currentWeek: Int,
    syncing: Boolean,
    termName: String,
    /** 显示几天：7 = 含周末，5 = 「课表配置 · 显示周末」关掉（原型 `daysOn()`）。 */
    days: Int = 7,
    /** 今天未解决、未过期的签到失败行（#223）；课表行据此挂「没签上」入口。 */
    failureRows: List<SignFailureRow> = emptyList(),
    /** 从课表行打开同一个失败浮窗（#223）；和首页「去处理」是同一张卡片。 */
    onOpenSignFailures: (PopupTrigger) -> Unit = {},
    /** 右上角「空教室」胶囊（#351）：打开空闲教室二级页。 */
    onOpenEmptyRooms: () -> Unit = {},
    onWeekChange: (Int) -> Unit,
    onJumpToday: () -> Unit,
    /**
     * 点一个课块：弹出「课程档案」抽屉（原型 lessonSheet 的 arch 档）。
     *
     * 第二个参数是课块的焦点句柄：关闭档案后焦点回到它。
     */
    onOpenCourse: (
        edu.swun.aci.signer.CourseScheduleItem,
        androidx.compose.ui.focus.FocusRequester?,
    ) -> Unit = { _, _ -> },
    /** 是否隐藏非本周的淡化课程（默认显示）。 */
    hideNonCurrentWeek: Boolean = false,
    /** 顶栏一键开关回调；`null` 表示宿主还没接线。 */
    onToggleHideNonCurrentWeek: (() -> Unit)? = null,
    /** 正在预览的学期名（Spec #53 第一期）；只在 [isPreviewingOtherTerm] 为真时有值。 */
    browsingTermName: String? = null,
    /** 是否正在预览非在读学期：为真时隐藏「今天」高亮与实时失败徽标。 */
    isPreviewingOtherTerm: Boolean = false,
    /** 点右上角学期胶囊：打开学期切换弹层（Spec #53 第一期）。 */
    onOpenTermPicker: (() -> Unit)? = null,
    /** 轻提示条「回到本学期」（Spec #53 第一期）。 */
    onReturnActiveTerm: (() -> Unit)? = null,
    /** 下拉刷新是否进行中（由宿主传入；默认 false 兼容旧调用）。 */
    isRefreshing: Boolean = false,
    /** 用户主动下拉刷新课表；null 时不包下拉刷新容器（默认兼容旧调用）。 */
    onRefresh: (() -> Unit)? = null,
    previewStatus: BrowsingUiState = BrowsingUiState.Idle,
) {
    val reducedMotion = rememberReducedMotion()
    val safeMaxWeek = maxOf(1, maxWeek)
    val pageCount = pagerPageCount(safeMaxWeek)
    val pagerState = rememberPagerState(
        initialPage = pagerPageForWeek(week, safeMaxWeek),
        pageCount = { pageCount },
    )
    val popups = LocalPopupController.current

    // 程序滚动的目标页：滚动中间态落回旧页时不能反推 onWeekChange，
    // 否则快速连点箭头会被 pager 的 settle 回推吃掉。
    var programmaticTarget by remember { mutableStateOf<Int?>(null) }
    // 源周（箭头 / 回到今天 / 外部驱动）变化时把 pager 滚到对应页；
    // 手指滑动时由 pager 自身的 settledPage 管周次，不在这里回推。
    LaunchedEffect(week, safeMaxWeek, reducedMotion) {
        val target = pagerPageForWeek(week, safeMaxWeek)
        if (pagerState.currentPage != target || pagerState.targetPage != target) {
            val currentWeekOnScreen = pagerWeekForPage(pagerState.currentPage, safeMaxWeek)
            // 相邻周步进播 240ms 翻页；跨多周跳转（周次索引、回到本周）直接落位，
            // 避免逐页刷过中间周造成闪烁与多余重建。
            val plan = weekTurnPlan(
                fromWeek = currentWeekOnScreen,
                toWeek = week,
                reducedMotion = reducedMotion,
            )
            programmaticTarget = target
            try {
                if (!plan.animated) {
                    pagerState.scrollToPage(target)
                } else {
                    pagerState.animateScrollToPage(
                        page = target,
                        animationSpec = tween(
                            durationMillis = plan.durationMs,
                            easing = androidx.compose.animation.core.FastOutSlowInEasing,
                        ),
                    )
                }
            } finally {
                programmaticTarget = null
            }
        }
    }
    // The collector lives for the pager, not a particular host week or callback.
    val currentHostWeek by rememberUpdatedState(week)
    val currentOnWeekChange by rememberUpdatedState(onWeekChange)
    LaunchedEffect(pagerState, safeMaxWeek) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .collect { settled ->
                if (programmaticTarget != null) return@collect
                // 落位页必须与 pager 自己的目标页一致：动画被打断时的旧 settle 不算。
                if (settled != pagerState.targetPage) return@collect
                val settledWeek = pagerWeekForPage(settled, safeMaxWeek)
                if (settledWeek != currentHostWeek) currentOnWeekChange(settledWeek)
            }
    }

    val headerTerm = if (isPreviewingOtherTerm && !browsingTermName.isNullOrBlank()) {
        browsingTermName!!
    } else {
        termName
    }

    Column(Modifier.fillMaxSize().background(AppColors.Page).statusBarsPadding()) {
        ReflowSlot(visible = isPreviewingOtherTerm, modifier = Modifier.fillMaxWidth()) {
            PreviewOtherTermBanner(
                termLabel = headerTerm,
                onClick = onReturnActiveTerm,
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // 左侧主标题组：上一周 第 X 周（附下拉矢量箭头） 下一周；学期胶囊紧贴在下一行。
            Row(verticalAlignment = Alignment.CenterVertically) {
                WeekArrow(LineIcons.CHEVRON_LEFT, "上一周", week > 1) { onWeekChange(week - 1) }
                Spacer(Modifier.width(6.dp))
                RollingWeekTitle(
                    week = week,
                    pagerState = pagerState,
                    maxWeek = safeMaxWeek,
                    reducedMotion = reducedMotion,
                    onClick = {
                        popups.show(
                            scheduleWeekPickerRequest(
                                maxWeek = safeMaxWeek,
                                viewingWeek = week,
                                currentWeek = if (isPreviewingOtherTerm) -1 else currentWeek,
                                isPreviewingOtherTerm = isPreviewingOtherTerm,
                                onSelect = { picked ->
                                    popups.dismiss(SCHEDULE_WEEK_PICKER_OBJECT_ID)
                                    if (!isPreviewingOtherTerm && picked == currentWeek) {
                                        onJumpToday()
                                    } else {
                                        onWeekChange(picked)
                                    }
                                },
                                onDismiss = { popups.dismiss(SCHEDULE_WEEK_PICKER_OBJECT_ID) },
                            ),
                        )
                    },
                )
                Spacer(Modifier.width(6.dp))
                WeekArrow(LineIcons.CHEVRON_RIGHT, "下一周", week < safeMaxWeek) { onWeekChange(week + 1) }
            }
            Spacer(Modifier.weight(1f))
            EmptyRoomsCapsule(onClick = onOpenEmptyRooms)
        }

        // Primary row is for week navigation; contextual controls have their own row.
        val canReturn = returnToCurrentWeekVisible(
            isPreviewingOtherTerm = isPreviewingOtherTerm,
            week = week,
            currentWeek = currentWeek,
        )
        ReflowSlot(
            visible = headerTerm.isNotBlank() || canReturn || onToggleHideNonCurrentWeek != null,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                    if (headerTerm.isNotBlank()) {
                        if (onOpenTermPicker != null) {
                            TermPill(
                                label = headerTerm,
                                previewing = isPreviewingOtherTerm,
                                onClick = onOpenTermPicker,
                            )
                        } else {
                            Text(
                                headerTerm, color = AppColors.Ink3, fontSize = 12.5.sp,
                                maxLines = 1, overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                if (canReturn) {
                    Spacer(Modifier.width(8.dp))
                    ReturnToCurrentWeekPill(onClick = onJumpToday)
                }
                if (onToggleHideNonCurrentWeek != null) {
                    Spacer(Modifier.width(8.dp))
                    HideNonCurrentWeekToggle(
                        hidden = hideNonCurrentWeek,
                        reducedMotion = reducedMotion,
                        onClick = onToggleHideNonCurrentWeek,
                    )
                }
            }
        }

        val selectedWeekIncomplete = (previewStatus as? BrowsingUiState.Loaded)
            ?.weekFailures?.any { it.week == week } == true
        val showingCachedSync = syncing && semester != null
        ReflowSlot(
            visible = selectedWeekIncomplete || showingCachedSync,
            modifier = Modifier.fillMaxWidth(),
        ) {
            ScheduleStatusBanner(
                text = if (selectedWeekIncomplete) "第 $week 周查询不完整，可能还有未取得的课程"
                else "正在同步 · 暂显示已保存课表",
                warning = selectedWeekIncomplete,
                onRetry = if (selectedWeekIncomplete && !isRefreshing) onRefresh else null,
            )
        }

        Spacer(Modifier.height(10.dp))

        when {
            previewStatus is BrowsingUiState.Loading ->
                ScheduleEmpty("正在读取课表", "请稍候，正在查询所选学期。", loading = true)
            previewStatus is BrowsingUiState.EmptyUnpublished -> {
                if (previewStatus.weekFailures.isNotEmpty()) {
                    ScheduleEmpty("该学期查询不完整", "尚未取得全部周次，不代表没有课程。", onRetry = onRefresh)
                } else {
                    ScheduleEmpty("该学期暂无已排课程", "教务尚未返回课程，可稍后刷新。", onRetry = onRefresh)
                }
            }
            previewStatus is BrowsingUiState.Error ->
                ScheduleEmpty("课表查询失败", previewStatus.message, onRetry = onRefresh)
            syncing && semester == null ->
                ScheduleEmpty("正在同步课表", "同步完成后展示本学期课表。", loading = true)
            semester == null -> ScheduleEmpty("还没有你的课表", "请同步教务课表。", onRetry = onRefresh)
            else -> {
                // 整学期课表的位置与授课周只解析一次；各页按查看周从同一份计划取课时块，
                // 页面因翻周重组时不再重复扫描整学期课程。
                val gridPlan = remember(semester, days) { ScheduleGridPlanner.plan(semester, days) }
                // 只在用户主动下拉时出现「拱顶探头」；onRefresh 为 null 时容器自动直通。
                // 横向翻周仍由 HorizontalPager 优先接管。
                HehePullToRefreshBox(
                    isRefreshing = isRefreshing,
                    onRefresh = onRefresh,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                ) {
                    WeekGrid(
                        gridPlan = gridPlan,
                        maxWeek = safeMaxWeek,
                        todayIndex = todayIndex,
                        currentWeek = currentWeek,
                        days = days,
                        failureRows = if (isPreviewingOtherTerm) emptyList() else failureRows,
                        onOpenSignFailures = onOpenSignFailures,
                        onOpenCourse = onOpenCourse,
                        pagerState = pagerState,
                        hideNonCurrentWeek = hideNonCurrentWeek,
                        isPreviewingOtherTerm = isPreviewingOtherTerm,
                        reducedMotion = reducedMotion,
                    )
                }
            }
        }
    }
}

/**
 * 顶栏「第 X 周」：放在固定高度且裁剪的容器里做方向滚轮翻转。
 *
 * 连续周位置来自 pager 的 `currentPage + currentPageOffsetFraction`；上下两层标题
 * 只在容器内部滚动，容器边界裁掉溢出部分，杜绝双层文字重叠重影。
 * 减弱动画时不做滚轮，直接显示最接近的整数周。
 */
@Composable
private fun RollingWeekTitle(
    week: Int,
    pagerState: PagerState,
    maxWeek: Int,
    reducedMotion: Boolean,
    onClick: () -> Unit,
) {
    // 拖动期间只在跨过整周（低周/高周变化）或进出滚动状态时重组标题；
    // 逐帧位移与透明度由 WeekTitleRollingLayer 的 graphicsLayer 在绘制阶段读取。
    val boundary by remember(pagerState, maxWeek) {
        derivedStateOf {
            weekTurnBoundary(
                position = pagerWeekPosition(
                    currentPage = pagerState.currentPage,
                    pageOffsetFraction = pagerState.currentPageOffsetFraction,
                    minWeek = 1,
                ),
                minWeek = 1,
                maxWeek = maxWeek,
            )
        }
    }
    Box(
        modifier = Modifier
            .height(maxOf(ScheduleWeekMotionTokens.TitleHeightDp.dp, with(LocalDensity.current) { 24.sp.toDp() }))
            .clipToBounds()
            .semantics { contentDescription = "第 ${week} 周，打开周次选择" }
            .androidClickable(onClick)
            .padding(horizontal = 3.dp),
        contentAlignment = Alignment.CenterStart,
    ) {
        if (reducedMotion) {
            WeekTitleText(week = week.coerceIn(1, maxOf(1, maxWeek)))
        } else {
            key(boundary.lowerWeek) {
                WeekTitleRollingLayer(
                    week = boundary.lowerWeek,
                    position = {
                        pagerWeekPosition(
                            currentPage = pagerState.currentPage,
                            pageOffsetFraction = pagerState.currentPageOffsetFraction,
                            minWeek = 1,
                        )
                    },
                    maxWeek = maxWeek,
                    isLower = true,
                )
            }
            if (boundary.rolling) {
                key(boundary.upperWeek) {
                    WeekTitleRollingLayer(
                        week = boundary.upperWeek,
                        position = {
                            pagerWeekPosition(
                                currentPage = pagerState.currentPage,
                                pageOffsetFraction = pagerState.currentPageOffsetFraction,
                                minWeek = 1,
                            )
                        },
                        maxWeek = maxWeek,
                        isLower = false,
                    )
                }
            }
        }
    }
}

@Composable
private fun WeekTitleRollingLayer(
    week: Int,
    position: () -> Float,
    maxWeek: Int,
    isLower: Boolean,
) {
    Box(
        // 只包住标题文字本身：若用 fillMaxSize，标题会在 Row 里吃掉整行宽度，
        // 把右侧的「回到本周」和翻周箭头挤出屏幕。
        modifier = Modifier.graphicsLayer {
            val fraction = weekTurnFraction(position(), minWeek = 1, maxWeek = maxWeek)
            val visual = weekTitleVisual(
                isLowerTitle = isLower,
                fraction = fraction,
                reducedMotion = false,
            )
            translationY = visual.verticalFraction * size.height
            alpha = visual.alpha
        },
        contentAlignment = Alignment.CenterStart,
    ) {
        WeekTitleText(week = week)
    }
}

@Composable
private fun WeekTitleText(week: Int) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Text(
            "第 $week 周",
            color = AppColors.Ink,
            fontSize = 17.sp,
            lineHeight = 22.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            softWrap = false,
        )
        LineSvgIcon(
            pathData = LineIcons.CHEVRON_DOWN,
            color = AppColors.Ink2,
            size = 16.dp,
            strokeWidth = 1.8.dp,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

/** 周次条上的「回到本周」快捷胶囊：仅在读学期且查看周不是本周时出现。 */
@Composable
private fun ReturnToCurrentWeekPill(onClick: () -> Unit) {
    Text(
        "回到本周",
        color = AppColors.PrimaryInk,
        fontSize = 10.5.sp,
        lineHeight = 13.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(AppColors.PrimarySoft)
            .androidClickable(onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
    )
}

/** 顶栏学期胶囊：可点打开学期选择；预览态用主色浅底提示「不是本学期」。 */
@Composable
private fun TermPill(
    label: String,
    previewing: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .widthIn(max = 260.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(if (previewing) AppColors.PrimarySoft else AppColors.Raised)
            .border(
                width = 1.dp,
                color = if (previewing) AppColors.Primary else AppColors.Line,
                shape = RoundedCornerShape(999.dp),
            )
            .semantics { contentDescription = "切换学期：$label" }
            .androidClickable(onClick)
            .padding(start = 9.dp, end = 6.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            label,
            color = if (previewing) AppColors.PrimaryInk else AppColors.Ink2,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            softWrap = false,
            modifier = Modifier.weight(1f, fill = false),
        )
        LineSvgIcon(
            pathData = LineIcons.CHEVRON_DOWN,
            color = if (previewing) AppColors.PrimaryInk else AppColors.Ink2,
            size = 13.dp,
            strokeWidth = 1.8.dp,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

/** 预览非在读学期时的轻提示条：「正在预览 {term} · 回到本学期」。 */
@Composable
private fun PreviewOtherTermBanner(
    termLabel: String,
    onClick: (() -> Unit)?,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 20.dp)
            .padding(top = 10.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(AppColors.PrimarySoft)
            .then(if (onClick != null) Modifier.androidClickable(onClick) else Modifier)
            .padding(horizontal = 10.dp, vertical = 7.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            "正在预览 $termLabel · 回到本学期",
            color = AppColors.PrimaryInk,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** 顶栏「隐藏非本周课程」一键开关：图标随状态柔和淡隐切换。 */
@Composable
private fun HideNonCurrentWeekToggle(
    hidden: Boolean,
    reducedMotion: Boolean,
    onClick: () -> Unit,
) {
    val label = if (hidden) "显示非本周课程" else "隐藏非本周课程"
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.Line, CircleShape)
            .semantics { contentDescription = label }
            .androidClickable(onClick),
        contentAlignment = Alignment.Center,
    ) {
        Crossfade(
            targetState = hidden,
            animationSpec = tween(
                durationMillis = if (reducedMotion) 0 else ScheduleWeekMotionTokens.QuickToggleCrossfadeMs,
            ),
            label = "hideNonCurrentWeekToggle",
        ) { isHidden ->
            LineSvgIcon(
                pathData = if (isHidden) LineIcons.EYE_OFF else LineIcons.EYE,
                color = if (isHidden) AppColors.PrimaryInk else AppColors.Ink2,
                size = 15.dp,
                strokeWidth = 1.6.dp,
            )
        }
    }
}

/** 右上角「空教室」胶囊（#351）：只做入口，不在这里加载数据。 */
@Composable
private fun EmptyRoomsCapsule(onClick: () -> Unit) {
    Text(
        "空教室",
        color = AppColors.Ink2,
        fontSize = 10.5.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        softWrap = false,
        modifier = Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(AppColors.Raised)
            .androidClickable(onClick)
            .padding(horizontal = 9.dp, vertical = 5.dp),
    )
}

@Composable
private fun WeekArrow(pathData: String, label: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.Line, CircleShape)
            .semantics { contentDescription = label }
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        LineSvgIcon(
            pathData = pathData,
            color = if (enabled) AppColors.Ink2 else AppColors.Ink5,
            size = 15.dp,
            strokeWidth = 1.8.dp,
        )
    }
}

@Composable
private fun ScheduleStatusBanner(
    text: String,
    warning: Boolean,
    onRetry: (() -> Unit)?,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 8.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(if (warning) AppColors.WarnBg else AppColors.Raised)
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text,
            color = if (warning) AppColors.WarnInk else AppColors.Ink3,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.weight(1f),
        )
        if (onRetry != null) {
            Spacer(Modifier.width(8.dp))
            Text(
                "刷新课表",
                color = AppColors.PrimaryInk,
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .background(AppColors.Card)
                    .androidClickable(onRetry)
                    .padding(horizontal = 9.dp, vertical = 7.dp),
            )
        }
    }
}

@Composable
private fun ScheduleEmpty(
    title: String,
    detail: String,
    loading: Boolean = false,
    onRetry: (() -> Unit)? = null,
) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 34.dp).padding(bottom = 48.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (loading) {
            CircularProgressIndicator(
                modifier = Modifier.size(28.dp),
                color = AppColors.Primary,
                strokeWidth = 2.5.dp,
            )
            Spacer(Modifier.height(12.dp))
        }
        Text(title, color = AppColors.Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(detail, color = AppColors.Ink3, fontSize = 13.sp, lineHeight = 21.sp, textAlign = TextAlign.Center)
        if (onRetry != null && !loading) {
            Spacer(Modifier.height(18.dp))
            Text(
                "刷新课表",
                color = AppColors.OnPrimary,
                fontSize = 14.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(12.dp))
                    .background(AppColors.Primary)
                    .androidClickable(onRetry)
                    .padding(horizontal = 24.dp, vertical = 12.dp),
            )
        }
    }
}

/** Match the measured rail text: the complete HH:mm is one typographic unit. */
private val PeriodRailTimeStyle = TextStyle(
    fontSize = 9.5.sp,
    fontFamily = MonoFont,
    platformStyle = androidx.compose.ui.text.PlatformTextStyle(includeFontPadding = false),
)

/**
 * 课表表头那一周的周一日期。
 *
 * 只按「今天是周几 + 当前教学周 vs 正在看的周」平移，不读课表本身。
 */
internal fun weekMonday(
    today: LocalDate,
    todayIndex: Int,
    currentWeek: Int,
    displayWeek: Int,
): LocalDate = today.minusDays((todayIndex - 1).toLong())
    .plusWeeks((displayWeek - currentWeek).toLong())

/**
 * 周网格：吸顶日期表头 + 可纵向滚动的 11 节 × 7 天格子。
 *
 * 每一周是一页横向 pager（`beyondViewportPageCount = 1` 预渲染相邻周）；页面之间
 * 按手指位移 1:1 跟随，离落位越远的页做轻微景深缩放（约 0.97f），不再用双层网格
 * 叠加淡出，因此没有重影。
 */
@Composable
private fun WeekGrid(
    gridPlan: ScheduleGridPlan,
    maxWeek: Int,
    todayIndex: Int,
    currentWeek: Int,
    days: Int,
    failureRows: List<SignFailureRow>,
    onOpenSignFailures: (PopupTrigger) -> Unit,
    onOpenCourse: (CourseScheduleItem, FocusRequester?) -> Unit,
    pagerState: PagerState,
    hideNonCurrentWeek: Boolean,
    isPreviewingOtherTerm: Boolean,
    reducedMotion: Boolean,
) {
    val density = LocalDensity.current
    // 首帧只组合当前周；相邻周的预渲染等首屏落位后再补，切到课表那一帧不再把三周网格一起组合。
    var warmAdjacentPages by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        androidx.compose.runtime.withFrameNanos { }
        delay(ScheduleWeekMotionTokens.AdjacentWarmDelayMs)
        warmAdjacentPages = true
    }
    // 每一页的周一日期直接按该页自己的周次算，不依赖顶层正在查看的 week：
    // 手指落位把 week 回写顶栏时，网格与已挂载页的输入不变，不再整树重组。
    // 数学上它与 weekMonday(..., week).plusWeeks(pageWeek - week) 完全等价（见单测）。
    // 日期以宿主给的今天序号/当前周为刷新键：跨天时宿主重算 todayIndex 会带动这里刷新。
    val today = remember(todayIndex, currentWeek) { LocalDate.now() }
    val showLiveBadges = liveBadgesVisible(isPreviewingOtherTerm)

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val timeMeasurer = rememberTextMeasurer()
        val measuredTimeWidth = with(density) {
            timeMeasurer.measure("20:40", style = PeriodRailTimeStyle, maxLines = 1, softWrap = false)
                .size.width.toDp()
        }
        val timeCol = maxOf(40.dp * density.fontScale.coerceAtLeast(1f), measuredTimeWidth + 12.dp)
            .coerceAtMost(maxWidth / 5)
        val colW = (maxWidth - 16.dp - timeCol) / days
        val rowH = 52.dp * density.fontScale.coerceAtLeast(1f)
        val dateHeaderHeight = 34.dp * density.fontScale.coerceAtLeast(1f)

        HorizontalPager(
            state = pagerState,
            beyondViewportPageCount = pagerBeyondViewportCount(warmAdjacentPages),
            // 轻扫短拖即翻一周：位置阈值降到 22%，单次最多翻一页，落位用低回弹硬弹簧。
            flingBehavior = PagerDefaults.flingBehavior(
                state = pagerState,
                pagerSnapDistance = PagerSnapDistance.atMost(
                    ScheduleWeekMotionTokens.PagerSnapDistanceAtMost,
                ),
                snapAnimationSpec = spring(
                    dampingRatio = ScheduleWeekMotionTokens.PagerSnapDampingRatio,
                    stiffness = ScheduleWeekMotionTokens.PagerSnapStiffness,
                ),
                snapPositionalThreshold = ScheduleWeekMotionTokens.PagerSnapPositionalThreshold,
            ),
            modifier = Modifier.fillMaxSize().testTag("schedule-week-pager"),
            key = { page -> page },
        ) { page ->
            val pageWeek = pagerWeekForPage(page, maxWeek)
            val mondayEpochDay = weekMonday(
                today = today,
                todayIndex = todayIndex,
                currentWeek = currentWeek,
                displayWeek = pageWeek,
            ).toEpochDay()
            key(page) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer {
                            // 在绘制阶段读取 pager 偏移并算景深：翻页每一帧都跳过 Composition/Layout。
                            val pageOffset = pagerPageOffset(
                                currentPage = pagerState.currentPage,
                                pageOffsetFraction = pagerState.currentPageOffsetFraction,
                                page = page,
                            )
                            val depthScale = pagerPageDepthScale(pageOffset, reducedMotion)
                            scaleX = depthScale
                            scaleY = depthScale
                            transformOrigin = androidx.compose.ui.graphics.TransformOrigin.Center
                        },
                ) {
                    // 吸顶表头：不随网格滚动；跟随本页一起横向翻动。
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .height(dateHeaderHeight)
                            .padding(horizontal = 8.dp),
                    ) {
                        WeekDatesPage(
                            week = pageWeek,
                            mondayEpochDay = mondayEpochDay,
                            timeCol = timeCol,
                            colW = colW,
                            days = days,
                            todayIndex = todayIndex,
                            currentWeek = currentWeek,
                            showTodayMarks = showLiveBadges,
                            modifier = Modifier.matchParentSize(),
                        )
                    }

                    Column(
                        Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState()),
                    ) {
                        WeekGridPage(
                            week = pageWeek,
                            gridPlan = gridPlan,
                            todayIndex = todayIndex,
                            currentWeek = currentWeek,
                            days = days,
                            failureRows = failureRows,
                            onOpenSignFailures = onOpenSignFailures,
                            onOpenCourse = onOpenCourse,
                            hideNonCurrentWeek = hideNonCurrentWeek,
                            showLiveBadges = showLiveBadges,
                            reducedMotion = reducedMotion,
                            timeCol = timeCol,
                            colW = colW,
                            rowH = rowH,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(rowH * 11),
                        )
                        // 底部：共享的安全内边距，避让悬浮胶囊与系统导航条（Spec #41）。
                        BottomBarSafeSpacer()
                    }
                }
            }
        }
    }
}

/** 一周的日期表头页：日期随该周切换；预览其他学期时不画「今天」高亮与标记点。 */
@Composable
private fun WeekDatesPage(
    week: Int,
    /**
     * 该页周一日期（[LocalDate.toEpochDay] 的 Long）。
     *
     * 不用 `LocalDate` 作参数：Compose 编译器把它判为 unstable，会让整页 skipping 失效。
     */
    mondayEpochDay: Long,
    timeCol: Dp,
    colW: Dp,
    days: Int,
    todayIndex: Int,
    currentWeek: Int,
    showTodayMarks: Boolean,
    modifier: Modifier = Modifier,
) {
    // 浏览学期尚未取得该学期校历，不能拿在读学期的日期推算。
    val monday = LocalDate.ofEpochDay(mondayEpochDay)
    val isThisWeek = week == currentWeek
    Row(modifier = modifier.padding(horizontal = 2.dp)) {
        Box(Modifier.width(timeCol).fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
            if (showTodayMarks) Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(
                    "${monday.monthValue}",
                    color = AppColors.Term,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.8).sp,
                    lineHeight = 20.sp,
                )
                Text("月", color = AppColors.Term.copy(alpha = 0.62f), fontSize = 8.sp, lineHeight = 9.sp)
            }
        }
        (0 until days).forEach { i ->
            val date = monday.plusDays(i.toLong())
            val isToday = showTodayMarks && isThisWeek && (i + 1) == todayIndex
            Box(Modifier.width(colW).fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        InsightEngine.DAY_CN[i],
                        // 小字用加深档：Today 只做下面的标记点，不承载文字（对比度 3.84:1）。
                        color = if (isToday) AppColors.PrimaryDeep else AppColors.Ink3,
                        fontSize = 11.sp,
                        fontWeight = if (isToday) FontWeight.Bold else FontWeight.Medium,
                        lineHeight = 13.sp,
                        letterSpacing = 0.6.sp,
                    )
                    if (showTodayMarks) Text(
                        "${date.dayOfMonth}",
                        color = if (isToday) AppColors.PrimaryDeep else AppColors.Ink4,
                        fontSize = 9.sp,
                        fontFamily = MonoFont,
                        lineHeight = 11.sp,
                    )
                    // 「今天」标记点：只在非预览的其他学期里保留同高透明位，保持各列基线一致。
                    Spacer(Modifier.height(2.dp))
                    Box(
                        Modifier
                            .size(4.dp)
                            .clip(CircleShape)
                            .then(if (isToday) Modifier.background(AppColors.Today) else Modifier),
                    )
                }
            }
        }
    }
}

/** 一周的网格页：背景格 + 课块；非本周淡化块按偏好柔和淡入淡出。 */
@Composable
private fun WeekGridPage(
    week: Int,
    gridPlan: ScheduleGridPlan,
    todayIndex: Int,
    currentWeek: Int,
    days: Int,
    failureRows: List<SignFailureRow>,
    onOpenSignFailures: (PopupTrigger) -> Unit,
    onOpenCourse: (CourseScheduleItem, FocusRequester?) -> Unit,
    hideNonCurrentWeek: Boolean,
    showLiveBadges: Boolean,
    reducedMotion: Boolean,
    timeCol: Dp,
    colW: Dp,
    rowH: Dp,
    modifier: Modifier = Modifier,
) {
    // 全学期都上格子，只有落在这一周的才是实的；非本周默认淡化，
    // 打开「隐藏非本周课程」后淡出收起。每页的课块从同一份整学期计划按周取（带缓存）。
    val blocks = gridPlan.blocks(week)
    val isThisWeek = week == currentWeek
    // 非本周块的淡入淡出由页面级单一动画驱动（以前每块各自一个 AnimatedVisibility）。
    // 打开「隐藏非本周课程」时整组淡化块平滑淡出到 0；到 0 后整组不再渲染、不接收点击。
    val fadedTarget = if (hideNonCurrentWeek) 0f else 1f
    val fadedAlpha = if (reducedMotion) {
        fadedTarget
    } else {
        animateFloatAsState(
            targetValue = fadedTarget,
            animationSpec = tween(ScheduleWeekMotionTokens.HideNonCurrentWeekFadeMs),
            label = "scheduleFadedBlocks",
        ).value
    }

    Box(modifier = modifier.padding(horizontal = 8.dp)) {
        // 背景格：一整张 Canvas 画完，避免每格一个 clip/background 组合节点。
        Canvas(Modifier.fillMaxSize()) {
            val cellColor = AppColors.Cell
            val timeColPx = timeCol.toPx()
            val colWPx = colW.toPx()
            val rowHPx = rowH.toPx()
            val gap = 0.5.dp.toPx()
            val radius = 7.dp.toPx()
            for (section in 0 until 11) {
                for (day in 0 until days) {
                    drawRoundRect(
                        color = cellColor,
                        topLeft = Offset(
                            x = timeColPx + colWPx * day + gap,
                            y = rowHPx * section + gap,
                        ),
                        size = Size(colWPx - gap * 2, rowHPx - gap * 2),
                        cornerRadius = CornerRadius(radius, radius),
                    )
                }
            }
        }
        // 左侧节次与时间刻度
        Column(Modifier.fillMaxSize()) {
            (1..11).forEach { section ->
                Row(Modifier.fillMaxWidth().height(rowH)) {
                    Box(Modifier.width(timeCol).fillMaxSize().padding(end = 3.dp), contentAlignment = Alignment.CenterEnd) {
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                "$section",
                                color = AppColors.Ink3,
                                fontSize = 10.5.sp,
                                fontFamily = MonoFont,
                                fontWeight = FontWeight.SemiBold,
                                lineHeight = 11.6.sp,
                            )
                            val start = InsightEngine.periodStart(section)
                            val end = InsightEngine.periodEnd(section)
                            if (start != null && end != null) {
                                Text(
                                    InsightEngine.fmtClock(start),
                                    color = AppColors.Ink3,
                                    style = PeriodRailTimeStyle,
                                    softWrap = false,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }

        // 课块：整学期都画，非本周默认淡化，开启隐藏后整组柔和淡出并移出点击层。
        // 淡出完成后整组不渲染；动画期间只用一层页级 alpha 图层，而不是每块一个离屏图层。
        val fadedBlocks = blocks.filter { !it.active }
        if (fadedBlocks.isNotEmpty() && fadedAlpha > 0f) {
            val groupModifier = if (fadedAlpha < 1f) {
                Modifier.matchParentSize().graphicsLayer { alpha = fadedAlpha }
            } else {
                Modifier.matchParentSize()
            }
            Box(groupModifier.then(if (hideNonCurrentWeek) Modifier.clearAndSetSemantics {} else Modifier)) {
                fadedBlocks.forEach { block ->
                    val item = block.item
                    val blockKey = "${item.kcm}|${item.skxq}|${item.ksjc}|${item.jsjc}|${block.active}"
                    key(blockKey) {
                        WeekCourseBlock(
                            block = block,
                            modifier = Modifier
                                .offset(
                                    x = timeCol + colW * (item.skxq - 1) + 0.5.dp,
                                    y = rowH * (block.startSection - 1) + 0.5.dp,
                                )
                                .width(colW - 1.dp)
                                .height(rowH * (block.endSection - block.startSection + 1) - 1.dp),
                            colW = colW,
                            rowH = rowH,
                            isThisWeek = isThisWeek,
                            todayIndex = todayIndex,
                            failureRows = failureRows,
                            showLiveBadges = showLiveBadges,
                            onOpenSignFailures = onOpenSignFailures,
                            onOpenCourse = onOpenCourse,
                            interactive = !hideNonCurrentWeek,
                        )
                    }
                }
            }
        }
        blocks.forEach { block ->
            if (!block.active) return@forEach
            val item = block.item
            val blockKey = "${item.kcm}|${item.skxq}|${item.ksjc}|${item.jsjc}|${block.active}"
            key(blockKey) {
                WeekCourseBlock(
                    block = block,
                    modifier = Modifier
                        .offset(
                            x = timeCol + colW * (item.skxq - 1) + 0.5.dp,
                            y = rowH * (block.startSection - 1) + 0.5.dp,
                        )
                        .width(colW - 1.dp)
                        .height(rowH * (block.endSection - block.startSection + 1) - 1.dp),
                    colW = colW,
                    rowH = rowH,
                    isThisWeek = isThisWeek,
                    todayIndex = todayIndex,
                    failureRows = failureRows,
                    showLiveBadges = showLiveBadges,
                    onOpenSignFailures = onOpenSignFailures,
                    onOpenCourse = onOpenCourse,
                )
            }
        }
    }
}

/** 单个课程卡片：新暖色槽 + 收紧的内边距与字号层级。 */
@Composable
private fun WeekCourseBlock(
    block: ScheduleGridPlanner.GridBlock,
    modifier: Modifier,
    colW: Dp,
    rowH: Dp,
    isThisWeek: Boolean,
    todayIndex: Int,
    failureRows: List<SignFailureRow>,
    showLiveBadges: Boolean,
    onOpenSignFailures: (PopupTrigger) -> Unit,
    onOpenCourse: (CourseScheduleItem, FocusRequester?) -> Unit,
    interactive: Boolean = true,
) {
    val item = block.item
    val blockFocus = remember(item.kcm, item.skxq, item.ksjc, item.jsjc) { FocusRequester() }
    // 失败浮窗的神奇动画从这一个课块的矩形长出来（#223）。
    var blockBounds by remember(item.kcm, item.skxq, item.ksjc, item.jsjc) {
        mutableStateOf<Rect?>(null)
    }
    val day = item.skxq
    val span = block.endSection - block.startSection + 1
    val rawTone = AppColors.CourseTones.toneFor(item.kcm)
    // 非本周淡化块直接用预混色（色槽按约定透明度与格子底融合），
    // 不再给每块挂 graphicsLayer { alpha = 0.45f } 的离屏图层。
    val tone = if (block.active) {
        rawTone
    } else {
        fadeCourseTone(
            tone = rawTone,
            base = AppColors.Cell,
            alpha = ScheduleWeekMotionTokens.NonCurrentWeekCardAlpha,
        )
    }
    // 「没签上」只挂在今天、本周、真的有失败的那一行；预览其他学期时隐藏实时徽标。
    val failed = showLiveBadges && isThisWeek && block.active && day == todayIndex &&
        failureRows.any { row ->
            blockMatchesFailure(
                courseName = row.courseName.trim(),
                courseTime = row.courseTime.trim(),
                blockCourseName = item.kcm.trim(),
                blockStart = item.kssj.trim(),
                blockEnd = item.jssj.trim(),
            )
        }
    Box(
        modifier = modifier
            .clip(RoundedCornerShape(6.dp))
            .background(tone.background)
            .then(
                if (block.active) {
                    Modifier
                } else {
                    Modifier.border(1.dp, tone.border, RoundedCornerShape(6.dp))
                },
            )
            .focusRequester(blockFocus)
            .clickable(enabled = interactive) { onOpenCourse(item, blockFocus) }
            // 只有挂「没签上」入口的课块才需要全局坐标回调；滑动期间其余课块不再逐帧回调。
            .then(
                if (failed) {
                    Modifier.onGloballyPositioned { blockBounds = it.boundsInWindow() }
                } else {
                    Modifier
                },
            )
            .padding(top = 2.dp),
    ) {
        Column(Modifier.fillMaxSize()) {
            Text(
                item.kcm,
                color = tone.ink,
                fontSize = 9.sp,
                lineHeight = 10.8.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = (-0.25).sp,
                maxLines = if (span == 1) 2 else 5,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
            if (failed) {
                ScheduleFailureChip(
                    onClickWithTrigger = onOpenSignFailures,
                    fallbackFocus = blockFocus,
                ) { blockBounds }
            }
            Spacer(Modifier.weight(1f))
            // 块底先教师、后教室；哪一行是空的就不占位。
            if (item.jsxm.isNotBlank() || item.jasmc.isNotBlank()) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .background(tone.footer)
                        .padding(horizontal = 1.5.dp, vertical = 1.5.dp),
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        if (item.jsxm.isNotBlank()) {
                            Text(
                                item.jsxm,
                                color = tone.ink,
                                fontSize = 8.5.sp,
                                lineHeight = 10.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                        if (item.jasmc.isNotBlank()) {
                            Text(
                                item.jasmc,
                                color = tone.ink,
                                fontSize = 8.5.sp,
                                lineHeight = 10.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        }
                    }
                }
            }
        }
    }
}
