package edu.swun.aci.app.ui.campus.calendar

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.SecondaryTopBar
import edu.swun.aci.app.ui.app.toneFor
import edu.swun.aci.app.ui.app.cardShadow
import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.requireMatchingScope
import edu.swun.aci.campus.calendar.CalendarBoard
import edu.swun.aci.campus.calendar.CalendarDayDetail
import edu.swun.aci.campus.calendar.CalendarQuery
import edu.swun.aci.campus.calendar.CalendarScheduleTarget
import java.time.LocalDate
import java.time.YearMonth
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/**
 * 校历页的导航入口描述。#356 的首页图标坞打开这一页，标题与返回路径不应各自再写一份。
 */
object CalendarRoute {
    const val TITLE: String = "校历"
}

/**
 * 校历二级页（#354）。
 *
 * 页面只做 `Readout<CalendarBoard>` → 文案的一次映射；周次、距结课天数、有课日
 * 都在 `:core-campus` 算好。入口（首页图标坞）与课表跳转接线由 #356 / merger 收口，
 * 这里只暴露 [onGoToSchedule] 与 [onAction] 两个回调。
 *
 * @param today 今天，由调用方传入；页面不读墙钟
 * @param build 按查询条件构造 board 的入口；没数据时应返回 `Missing(NO_DATA)`
 */
@Composable
fun CalendarScreen(
    today: LocalDate,
    build: (CalendarQuery) -> Readout<CalendarBoard>,
    onBack: () -> Unit,
    onGoToSchedule: (CalendarScheduleTarget) -> Unit,
    onAction: (CalendarActionKind) -> Unit,
    modifier: Modifier = Modifier,
    buildAsync: (suspend (CalendarQuery) -> Readout<CalendarBoard>)? = null,
    reloadSignal: Int = 0,
) {
    var state by remember(today) {
        mutableStateOf(
            CalendarPageState(
                today = today,
                month = YearMonth.from(today),
                selected = today,
            ),
        )
    }
    var reloadToken by remember { mutableIntStateOf(0) }
    val query = state.toQuery()
    var lastVerifiedReadout by remember(today, buildAsync) {
        mutableStateOf<Readout<CalendarBoard>?>(null)
    }
    var asyncReadout by remember(query, reloadToken, reloadSignal, buildAsync) {
        mutableStateOf<Readout<CalendarBoard>?>(null)
    }
    val syncReadout = remember(query, reloadToken, reloadSignal, build) { build(query) }.forQuery(query)
    androidx.compose.runtime.LaunchedEffect(
        state.month,
        state.selected,
        state.termId,
        state.today,
        reloadToken,
        reloadSignal,
        buildAsync,
    ) {
        if (buildAsync != null) {
            val result: Readout<CalendarBoard> = try {
                buildAsync(query)
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (_: Exception) {
                Readout.Failed(ReadoutReason.TRANSPORT)
            }
            currentCoroutineContext().ensureActive()
            val verified = result.forQuery(query)
            asyncReadout = verified
            if (boardOf(verified) != null) lastVerifiedReadout = verified
        }
    }
    val readout = asyncReadout ?: syncReadout
    val refreshing = buildAsync != null && asyncReadout == null
    val currentBoard = boardOf(readout)
    val lastBoard = lastVerifiedReadout?.let(::boardOf)
    val known = currentBoard ?: lastBoard
    val terms = known?.terms.orEmpty()
    val activeTermId = state.termId ?: known?.activeTerm?.id

    // During a date tap, keep the already-verified month grid usable; its detail and navigation
    // target are retired immediately. A different month never reuses old calendar geometry.
    val view = when {
        currentBoard != null -> CalendarPageProjector.project(readout, state)
        refreshing && lastBoard != null && lastBoard.today == query.today &&
            lastBoard.month == query.month &&
            (query.termId == null || lastBoard.activeTerm.id == query.termId) -> {
            val previous = CalendarPageProjector.project(requireNotNull(lastVerifiedReadout), state)
                as CalendarPageView.Content
            previous.copy(
                staleNotice = null,
                weeks = previous.weeks.map { row ->
                    row.copy(days = row.days.map { day -> day.copy(isSelected = day.date == query.selected) })
                },
                detail = CalendarDetailView(
                    title = "${query.selected.monthValue}月${query.selected.dayOfMonth}日",
                    subtitle = "",
                    tag = "",
                    body = CalendarDetailBody.Text("正在读取校历"),
                    goToSchedule = null,
                ),
            )
        }
        refreshing -> null
        else -> CalendarPageProjector.project(readout, state)
    }
    val goTarget = detailOf(readout)?.scheduleTarget

    Column(
        modifier
            .fillMaxSize()
            .background(AppColors.Page)
            .statusBarsPadding(),
    ) {
        val isToday = state.selected == today && state.month == YearMonth.from(today)
        SecondaryTopBar(
            title = CalendarRoute.TITLE,
            backLabel = "首页",
            onBack = onBack,
            trailing = {
                Box(
                    modifier = Modifier
                        .size(width = 40.dp, height = 30.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(if (isToday) AppColors.PrimarySoft else AppColors.Cell)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { state = state.backToToday(terms) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        "今",
                        color = if (isToday) AppColors.PrimaryInk else AppColors.Ink2,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            },
        )
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(bottom = 28.dp),
        ) {
            when (view) {
                is CalendarPageView.Content -> {
                    Spacer(Modifier.height(4.dp))
                    ControlRow(
                        termLabel = view.termLabel,
                        monthLabel = view.monthLabel,
                        onSwitchTerm = { state = state.nextTerm(terms, activeTermId) },
                        onPreviousMonth = { state = state.previousMonth(terms) },
                        onNextMonth = { state = state.nextMonth(terms) },
                    )
                    Spacer(Modifier.height(9.dp))
                    ProgressRow(
                        text = view.progressText,
                        fraction = view.progressFraction,
                    )
                    if (refreshing && currentBoard != null) {
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "正在更新 · 暂显示已保存校历",
                            color = AppColors.Ink3,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 18.dp),
                        )
                    }
                    if (view.staleNotice != null && !refreshing) {
                        Spacer(Modifier.height(10.dp))
                        StaleNotice(
                            notice = view.staleNotice,
                            onAction = {
                                onAction(it)
                                reloadToken++
                            },
                        )
                    }
                    Spacer(Modifier.height(12.dp))
                    MonthGrid(
                        weeks = view.weeks,
                        onSelect = { state = state.select(it) },
                    )
                    Spacer(Modifier.height(12.dp))
                    DetailCard(
                        detail = view.detail,
                        onGoToSchedule = goTarget?.let { target ->
                            { onGoToSchedule(target) }
                        },
                    )
                    Spacer(Modifier.height(12.dp))
                    Footer(view.footer)
                }
                null -> {
                    if (terms.isNotEmpty()) {
                        Spacer(Modifier.height(4.dp))
                        ControlRow(
                            termLabel = terms.firstOrNull { it.id == activeTermId }?.name.orEmpty(),
                            monthLabel = "${query.month.year} 年 ${query.month.monthValue} 月",
                            onSwitchTerm = { state = state.nextTerm(terms, activeTermId) },
                            onPreviousMonth = { state = state.previousMonth(terms) },
                            onNextMonth = { state = state.nextMonth(terms) },
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        CircularProgressIndicator(Modifier.size(20.dp), color = AppColors.Primary, strokeWidth = 2.dp)
                        Text("正在读取校历", color = AppColors.Ink3, fontSize = 13.sp)
                    }
                }
                is CalendarPageView.Notice -> {
                    Spacer(Modifier.height(18.dp))
                    NoticeCard(
                        view = view,
                        onAction = {
                            onAction(it)
                            reloadToken++
                        },
                    )
                    Spacer(Modifier.height(12.dp))
                    Footer(CalendarPageProjector.FOOTER)
                }
            }
        }
    }
}

private fun boardOf(readout: Readout<CalendarBoard>): CalendarBoard? = when (readout) {
    is Readout.Fresh -> readout.value
    is Readout.Stale -> readout.value
    else -> null
}

private fun Readout<CalendarBoard>.forQuery(query: CalendarQuery): Readout<CalendarBoard> =
    requireMatchingScope(ReadoutReason.TRANSPORT) { board ->
        board.today == query.today && board.month == query.month && board.selected == query.selected &&
            (query.termId == null || board.activeTerm.id == query.termId)
    }

private fun detailOf(readout: Readout<CalendarBoard>): CalendarDayDetail? = when (readout) {
    is Readout.Fresh -> (readout.value.detail as? Readout.Fresh)?.value
    is Readout.Stale -> (readout.value.detail as? Readout.Fresh)?.value
    else -> null
}

@Composable
private fun ControlRow(
    termLabel: String,
    monthLabel: String,
    onSwitchTerm: () -> Unit,
    onPreviousMonth: () -> Unit,
    onNextMonth: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val pill = RoundedCornerShape(999.dp)
        Row(
            modifier = Modifier
                .weight(1f)
                .clip(pill)
                .background(AppColors.Card)
                .border(1.dp, AppColors.CardLine, pill)
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onSwitchTerm,
                )
                .padding(horizontal = 9.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                termLabel,
                color = AppColors.Ink2,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            SwapIcon(Modifier.size(11.dp))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            ChevronButton(left = true, onClick = onPreviousMonth)
            Text(
                monthLabel,
                color = AppColors.Ink2,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
                textAlign = TextAlign.Center,
                maxLines = 1,
                modifier = Modifier.width(78.dp),
            )
            ChevronButton(left = false, onClick = onNextMonth)
        }
    }
}

@Composable
private fun ProgressRow(text: String, fraction: Float) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Text(
            text,
            color = AppColors.Ink4,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
        Box(
            Modifier
                .weight(1f)
                .height(4.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(AppColors.Track),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(AppColors.Primary),
            )
        }
    }
}

@Composable
private fun MonthGrid(
    weeks: List<CalendarWeekView>,
    onSelect: (LocalDate) -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .cardShadow(shape, 10.dp)
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .padding(horizontal = 6.dp, vertical = 9.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.width(26.dp), contentAlignment = Alignment.Center) {
                Text(
                    "周",
                    color = AppColors.Ink4,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
            listOf("一", "二", "三", "四", "五", "六", "日").forEachIndexed { index, label ->
                Text(
                    label,
                    color = if (index >= 5) AppColors.Ink4 else AppColors.Ink3,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.weight(1f).padding(bottom = 5.dp),
                )
            }
        }
        weeks.forEachIndexed { index, week ->
            if (index > 0) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(start = 27.dp, end = 3.dp)
                        .height(1.dp)
                        .background(AppColors.Line),
                )
            }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.width(26.dp), contentAlignment = Alignment.Center) {
                    Text(
                        week.label,
                        color = when {
                            week.isCurrent -> AppColors.PrimaryInk
                            week.label == "假" -> AppColors.Ink4
                            else -> AppColors.Ink4
                        },
                        fontSize = if (week.label == "假") 9.5.sp else 10.5.sp,
                        fontWeight = if (week.isCurrent) FontWeight.Bold else FontWeight.SemiBold,
                    )
                }
                week.days.forEach { day ->
                    DayCell(day = day, modifier = Modifier.weight(1f), onSelect = onSelect)
                }
            }
        }
    }
}

@Composable
private fun DayCell(
    day: CalendarDayView,
    modifier: Modifier,
    onSelect: (LocalDate) -> Unit,
) {
    Box(
        modifier
            .height(44.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { onSelect(day.date) },
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Box(Modifier.size(26.dp), contentAlignment = Alignment.Center) {
                when {
                    day.isToday -> Box(
                        Modifier
                            .fillMaxSize()
                            .clip(CircleShape)
                            .background(AppColors.Primary),
                    )
                    day.isSelected -> Box(
                        Modifier
                            .fillMaxSize()
                            .clip(CircleShape)
                            .background(AppColors.PrimarySoft)
                            .border(1.dp, AppColors.PrimarySoft50, CircleShape),
                    )
                }
                Text(
                    day.dayOfMonth.toString(),
                    color = when {
                        day.isToday -> AppColors.OnPrimary
                        day.isSelected -> AppColors.PrimaryInk
                        !day.inDisplayedMonth || day.outOfRange -> AppColors.Ink5
                        else -> AppColors.Ink
                    },
                    fontSize = 12.5.sp,
                    fontWeight = if (day.isToday || day.isSelected) {
                        FontWeight.Bold
                    } else {
                        FontWeight.SemiBold
                    },
                )
                // 今天只在实心圆内画一个白点，圈外不再画第二个。
                val annotation = day.annotation
                if (day.isToday && annotation is CalendarAnnotationView.CourseDot &&
                    annotation.insideTodayCircle
                ) {
                    Box(
                        Modifier
                            .align(Alignment.BottomCenter)
                            .padding(bottom = 3.dp)
                            .size(3.dp)
                            .clip(CircleShape)
                            .background(AppColors.OnPrimary),
                    )
                }
            }
            Box(Modifier.height(9.dp), contentAlignment = Alignment.Center) {
                when (val annotation = day.annotation) {
                    is CalendarAnnotationView.CourseDot -> if (!annotation.insideTodayCircle) {
                        Box(
                            Modifier
                                .size(3.5.dp)
                                .clip(CircleShape)
                                .background(
                                    if (!day.inDisplayedMonth || day.outOfRange) {
                                        AppColors.PrimarySoft50
                                    } else {
                                        AppColors.Primary
                                    },
                                ),
                        )
                    }
                    is CalendarAnnotationView.HolidayLabel -> Text(
                        annotation.text,
                        color = if (!day.inDisplayedMonth || day.outOfRange) {
                            AppColors.Ink5
                        } else {
                            AppColors.Ink4
                        },
                        fontSize = 8.5.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    CalendarAnnotationView.None -> Unit
                }
            }
        }
    }
}

@Composable
private fun DetailCard(
    detail: CalendarDetailView,
    onGoToSchedule: (() -> Unit)?,
) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .cardShadow(shape, 10.dp)
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 15.dp, end = 15.dp, top = 13.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    detail.title,
                    color = AppColors.Ink,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (detail.subtitle.isNotEmpty()) {
                    Text(
                        detail.subtitle,
                        color = AppColors.Ink4,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(top = 3.dp),
                    )
                }
            }
            if (detail.tag.isNotEmpty()) {
                Text(
                    detail.tag,
                    color = AppColors.PrimaryInk,
                    fontSize = 9.5.sp,
                    fontWeight = FontWeight.Bold,
                    lineHeight = 13.sp,
                    textAlign = TextAlign.End,
                    maxLines = 2,
                    modifier = Modifier
                        .widthIn(max = 148.dp)
                        .clip(RoundedCornerShape(8.dp))
                        .background(AppColors.PrimarySoft)
                        .padding(horizontal = 8.dp, vertical = 5.dp),
                )
            }
        }
        when (val body = detail.body) {
            is CalendarDetailBody.Courses -> Column(Modifier.fillMaxWidth()) {
                body.rows.forEachIndexed { index, row ->
                    if (index > 0) {
                        Box(Modifier.fillMaxWidth().padding(horizontal = 15.dp).height(1.dp).background(AppColors.Line))
                    }
                    CourseRow(row)
                }
            }
            is CalendarDetailBody.Text -> Box(
                Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 18.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    body.text,
                    color = AppColors.Ink4,
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    lineHeight = 17.sp,
                )
            }
        }
        if (onGoToSchedule != null && detail.goToSchedule != null) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable(onClick = onGoToSchedule)
                    .padding(horizontal = 12.dp, vertical = 11.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    detail.goToSchedule,
                    color = AppColors.PrimaryInk,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                )
                ForwardChevron()
            }
        }
    }
}

@Composable
private fun CourseRow(row: CalendarCourseView) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 15.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        Text(
            listOf(row.section, row.time).filter { it.isNotEmpty() }.joinToString(" "),
            color = AppColors.Ink4,
            fontSize = 9.5.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.width(68.dp),
        )
        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Box(
                Modifier
                    .size(5.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(AppColors.CourseTones.toneFor(row.name).swatch),
            )
            Text(
                row.name,
                color = AppColors.Ink,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
        if (row.room.isNotEmpty()) {
            Text(
                row.room,
                color = AppColors.Ink4,
                fontSize = 9.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StaleNotice(notice: CalendarNotice, onAction: (CalendarActionKind) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(AppColors.WarnBg)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            notice.text,
            color = AppColors.WarnInk,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
        Text(
            notice.action.label + " ›",
            color = AppColors.WarnInk,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier
                .clip(RoundedCornerShape(7.dp))
                .clickable { onAction(notice.action.kind) }
                .padding(horizontal = 6.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun NoticeCard(
    view: CalendarPageView.Notice,
    onAction: (CalendarActionKind) -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .cardShadow(shape, 10.dp)
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .padding(horizontal = 24.dp, vertical = 34.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(52.dp)
                .clip(RoundedCornerShape(17.dp))
                .background(AppColors.PrimarySoft),
            contentAlignment = Alignment.Center,
        ) {
            CalendarGlyph()
        }
        Text(
            view.title,
            color = AppColors.Ink,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(top = 14.dp),
        )
        Text(
            view.message,
            color = AppColors.Ink4,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
            lineHeight = 18.sp,
            modifier = Modifier.padding(top = 7.dp),
        )
        Box(
            Modifier
                .padding(top = 16.dp)
                .clip(RoundedCornerShape(999.dp))
                .background(AppColors.Primary)
                .clickable { onAction(view.action.kind) }
                .padding(horizontal = 18.dp, vertical = 9.dp),
        ) {
            Text(
                view.action.label,
                color = AppColors.OnPrimary,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}

@Composable
private fun Footer(text: String) {
    Text(
        text,
        color = AppColors.Ink4,
        fontSize = 9.sp,
        fontWeight = FontWeight.Medium,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 24.dp),
    )
}

@Composable
private fun CalendarGlyph() {
    Canvas(Modifier.size(25.dp)) {
        val w = size.width
        val h = size.height
        val stroke = 1.6.dp.toPx()
        val color = AppColors.PrimaryInk
        drawRoundRect(
            color = color,
            topLeft = Offset(w * 0.1f, h * 0.2f),
            size = Size(w * 0.8f, h * 0.68f),
            cornerRadius = CornerRadius(w * 0.12f),
            style = Stroke(width = stroke),
        )
        drawLine(
            color = color,
            start = Offset(w * 0.1f, h * 0.4f),
            end = Offset(w * 0.9f, h * 0.4f),
            strokeWidth = stroke,
        )
        drawLine(
            color = color,
            start = Offset(w * 0.32f, h * 0.1f),
            end = Offset(w * 0.32f, h * 0.28f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = color,
            start = Offset(w * 0.68f, h * 0.1f),
            end = Offset(w * 0.68f, h * 0.28f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}

@Composable
private fun ForwardChevron() {
    Canvas(Modifier.size(13.dp)) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.4f, h * 0.24f)
            lineTo(w * 0.64f, h * 0.5f)
            lineTo(w * 0.4f, h * 0.76f)
        }
        drawPath(
            path,
            color = AppColors.PrimaryInk,
            style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
private fun ChevronButton(left: Boolean, onClick: () -> Unit) {
    Box(
        Modifier
            .size(width = 26.dp, height = 28.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(14.dp)) {
            val w = size.width
            val h = size.height
            val path = Path().apply {
                if (left) {
                    moveTo(w * 0.62f, h * 0.24f)
                    lineTo(w * 0.38f, h * 0.5f)
                    lineTo(w * 0.62f, h * 0.76f)
                } else {
                    moveTo(w * 0.38f, h * 0.24f)
                    lineTo(w * 0.62f, h * 0.5f)
                    lineTo(w * 0.38f, h * 0.76f)
                }
            }
            drawPath(
                path,
                color = AppColors.Ink3,
                style = Stroke(width = 1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
            )
        }
    }
}

@Composable
private fun SwapIcon(modifier: Modifier = Modifier) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        val color = AppColors.Ink5
        val stroke = 1.5.dp.toPx()
        drawLine(
            color = color,
            start = Offset(w * 0.1f, h * 0.36f),
            end = Offset(w * 0.9f, h * 0.36f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = color,
            start = Offset(w * 0.72f, h * 0.18f),
            end = Offset(w * 0.9f, h * 0.36f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = color,
            start = Offset(w * 0.9f, h * 0.64f),
            end = Offset(w * 0.1f, h * 0.64f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
        drawLine(
            color = color,
            start = Offset(w * 0.28f, h * 0.82f),
            end = Offset(w * 0.1f, h * 0.64f),
            strokeWidth = stroke,
            cap = StrokeCap.Round,
        )
    }
}
