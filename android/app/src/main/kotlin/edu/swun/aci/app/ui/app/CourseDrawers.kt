package edu.swun.aci.app.ui.app

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.CourseRoomKind
import edu.swun.aci.app.ui.CourseRoomPresentation
import edu.swun.aci.app.ui.app.popup.BottomSheetRequest
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.app.ui.app.popup.PopupTrigger
import edu.swun.aci.app.ui.coursePickFooter
import edu.swun.aci.signer.CourseArchivePlanner
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.InsightEngine
import edu.swun.aci.signer.SemesterSchedule

/**
 * 「课程档案」与「今日进度」两档底部弹层（原型 v3.34.1 lessonSheet 的 prog / arch 两档）。
 *
 * 两档都只描述「弹什么」：外壳、遮罩、滑入滑出、拖拽把手、返回键、焦点与读屏交给
 * [edu.swun.aci.app.ui.app.popup.PopupHost]；原有的旧抽屉宿主（自画遮罩 + BackHandler）
 * 已在 #241 删除。判定仍在 :core-signer 的 CourseArchivePlanner，壳层只负责把值画出来。
 */

// ---------------------------------------------------------------- 课程档案

/**
 * 课表点一个色块：「这门课的档案」（原型 arch 档）。
 *
 * 三行事实（周次 / 时间 / 教室，有值时才加教师与学分）+ 两张统计卡 + 出勤率条。
 * 「已签到 / 出勤率」来自 CourseArchivePlanner.attendance：一条记录都没有时显示破折号，
 * 不把「本机没有账」画成 0 / 11。
 *
 * 本片迁到统一弹窗系统的底部弹层变体：请求只描述内容，遮罩、滑入滑出、拖拽把手、
 * 关闭规则、焦点与读屏全部由 [PopupHost] 负责。原来的课程名 + 色条仍是自定义头部，
 * 固定在弹层顶部；统计信息在下面的滚动区里，内容与迁移前一致。
 */
@Composable
fun CourseArchiveSheet(
    course: CourseScheduleItem,
    schedule: SemesterSchedule?,
    currentWeek: Int,
    today: java.time.LocalDate,
    signed: List<CourseArchivePlanner.SignedOccurrence>,
    credits: Double?,
    onDismiss: () -> Unit,
    /** 关闭后焦点回到触发它的课块；课表以外打开时可以不给。 */
    triggerFocus: FocusRequester? = null,
) {
    val popups = LocalPopupController.current
    val stat = remember(course, schedule, currentWeek, today, signed) {
        CourseArchivePlanner.attendance(course, schedule, currentWeek, today, signed)
    }
    val startSection = InsightEngine.sectionOf(course.ksjc)
    val endSection = InsightEngine.sectionOf(course.jsjc) ?: startSection
    val startClock = startSection?.let { InsightEngine.periodStart(it) }
    val endClock = endSection?.let { InsightEngine.periodEnd(it) }
    val dayCn = InsightEngine.DAY_CN.getOrElse(course.skxq - 1) { "?" }
    val request = BottomSheetRequest(
        objectId = "course-archive:" + course.kcm,
        title = course.kcm,
        header = { CourseArchiveHeader(course) },
        trigger = triggerFocus?.let { PopupTrigger(returnFocus = it) },
        onDismiss = onDismiss,
        content = {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 16.dp)
                    .height(1.dp)
                    .background(AppColors.Line),
            )
            Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                ArchiveMeta(LineIcons.CAL, CourseArchivePlanner.weekText(course))
                val sectionText = if (course.jsjc.isNotBlank() && course.jsjc != course.ksjc) {
                    "周" + dayCn + " 第 " + course.ksjc + "-" + course.jsjc + " 节"
                } else {
                    "周" + dayCn + " 第 " + course.ksjc + " 节"
                }
                val clockText = if (startClock != null && endClock != null) {
                    " " + InsightEngine.fmtClock(startClock) + "-" + InsightEngine.fmtClock(endClock)
                } else {
                    ""
                }
                ArchiveMeta(LineIcons.CLOCK, sectionText + clockText)
                if (course.jasmc.isNotBlank()) ArchiveMeta(LineIcons.PIN, course.jasmc)
                // 教师只在有值时才画：上游没有这个字段时不该出现一行空白标签。
                if (course.jsxm.isNotBlank()) ArchiveMeta(LineIcons.GI_USER, course.jsxm)
                credits?.let { ArchiveMeta(null, it.toString(), label = "学分") }
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 22.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                ArchiveStat(
                    label = "已签到",
                    value = if (stat.hasRecords) stat.done.toString() else "—",
                    unit = if (stat.hasRecords) "/ " + stat.total + " 次" else "共 " + stat.total + " 节",
                    modifier = Modifier.weight(1f),
                )
                ArchiveStat(
                    label = "出勤率",
                    value = if (stat.hasRecords) stat.rate.toString() else "—",
                    unit = if (stat.hasRecords) "%" else "",
                    modifier = Modifier.weight(1f),
                )
            }
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 14.dp)
                    .height(4.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(AppColors.Track),
            ) {
                Box(
                    Modifier
                        .fillMaxHeight()
                        .fillMaxWidth(if (stat.hasRecords) stat.rate / 100f else 0f)
                        .clip(RoundedCornerShape(2.dp))
                        .background(
                            if (!stat.hasRecords) AppColors.TrackFill
                            else if (stat.rate >= 90) AppColors.RateGood else AppColors.RateWarn,
                        ),
                )
            }
            Text(
                if (stat.hasRecords) {
                    "按第 " + currentWeek + " 周前已排课时统计 · 漏签 " + stat.missed + " 次"
                } else {
                    "本机还没有签到记录 · 按第 " + currentWeek + " 周前已排课时共 " + stat.total + " 节"
                },
                color = AppColors.Ink5,
                fontSize = 11.5.sp,
                lineHeight = 18.4.sp,
                modifier = Modifier.padding(top = 10.dp),
            )
        },
    )
    // 每次重组把最新内容写回同一个对象标识；已经关闭时不会再凭空弹一张。
    SideEffect { popups.show(request) }
    DisposableEffect(request.objectId) {
        onDispose { popups.dismiss(request.objectId) }
    }
}

/** 课程档案的固定头部：色条 + 课程名（迁移前那一行原样保留）。 */
@Composable
private fun CourseArchiveHeader(course: CourseScheduleItem) {
    Row(
        Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier
                .padding(top = 4.dp)
                .width(4.dp)
                .height(22.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(courseColor(course.kcm, 0.52f, AppColors.CourseBlock.swatchLightness)),
        )
        Text(
            course.kcm,
            color = AppColors.Ink,
            fontSize = 21.sp,
            lineHeight = 28.sp,
            fontWeight = FontWeight(650),
            letterSpacing = (-0.3).sp,
            modifier = Modifier.padding(start = 10.dp),
        )
    }
}

@Composable
private fun ArchiveMeta(icon: String?, value: String, label: String? = null) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            LineSvgIcon(
                pathData = icon,
                color = AppColors.Ink4,
                size = 20.dp,
                strokeWidth = 1.7.dp,
            )
            Spacer(Modifier.width(10.dp))
        } else if (label != null) {
            Text(label, color = AppColors.Ink4, fontSize = 12.5.sp, modifier = Modifier.width(52.dp))
        }
        Text(value, color = AppColors.Ink2, fontSize = 14.5.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun ArchiveStat(
    label: String,
    value: String,
    unit: String,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .clip(RoundedCornerShape(14.dp))
            .border(1.dp, AppColors.Line, RoundedCornerShape(14.dp))
            .padding(horizontal = 14.dp, vertical = 11.dp),
    ) {
        Text(label, color = AppColors.Ink3, fontSize = 12.sp)
        Row(verticalAlignment = Alignment.Bottom, modifier = Modifier.padding(top = 5.dp)) {
            Text(value, color = AppColors.Ink, fontSize = 21.sp, fontWeight = FontWeight(650))
            Text(
                unit,
                color = AppColors.Ink4,
                fontSize = 12.5.sp,
                modifier = Modifier.padding(start = 3.dp, bottom = 2.dp),
            )
        }
    }
}

// ---------------------------------------------------------------- 今日进度

/**
 * 首页点今日课表一行：「这一节的签到进度」（原型 prog 档）。
 *
 * 状态判定与时间轴文案全部来自 CourseArchivePlanner，这里只做装配。
 * 未匹配地点仍走「签不了」并给「去地图选点」。内置楼栋只展示已自动匹配，不给选点。
 * 手动绑定可以签，另外留一个「更换绑定」（#162）。
 */
@Composable
fun TodayProgressSheet(
    course: TodayCourse,
    week: Int,
    dayIndex: Int,
    guardOn: Boolean,
    room: CourseRoomPresentation,
    signed: Boolean,
    pollSeconds: Int,
    nowMinutes: Int,
    onDismiss: () -> Unit,
    onPickRoom: () -> Unit,
) {
    val startSection = course.startSection
    val endSection = course.endSection
    val startMin = InsightEngine.periodStart(startSection) ?: 0
    val endMin = InsightEngine.periodEnd(endSection) ?: (startMin + 45)
    val dayCn = InsightEngine.DAY_CN.getOrElse(dayIndex - 1) { "?" }
    val roomText = course.room.ifBlank { "这间教室" }
    val sections = if (endSection != startSection) {
        startSection.toString() + "-" + endSection
    } else {
        startSection.toString()
    }

    val state = remember(signed, room.signable, nowMinutes, startMin, endMin, guardOn) {
        CourseArchivePlanner.progressState(
            signed = signed,
            roomConfirmed = room.signable,
            nowMinutes = nowMinutes,
            startMinutes = startMin,
            endMinutes = endMin,
            guardOn = guardOn,
        )
    }
    val steps = remember(state, startMin, endMin, pollSeconds, roomText, guardOn, room.bindingNote) {
        CourseArchivePlanner.progressTimeline(
            state,
            startMin,
            endMin,
            pollSeconds,
            roomText,
            guardOn,
            room.bindingNote,
        )
    }
    val label = CourseArchivePlanner.stateLabel(state)
    val badgeInk = when (state) {
        CourseArchivePlanner.TodayProgressState.SIGNED -> AppColors.OkInk
        CourseArchivePlanner.TodayProgressState.LIVE -> AppColors.LiveInk
        CourseArchivePlanner.TodayProgressState.BLOCKED -> AppColors.WarnInk
        else -> AppColors.Ink3
    }
    val badgeBg = when (state) {
        CourseArchivePlanner.TodayProgressState.SIGNED -> AppColors.OkBg
        CourseArchivePlanner.TodayProgressState.LIVE -> AppColors.LiveBg
        CourseArchivePlanner.TodayProgressState.BLOCKED -> AppColors.WarnBg
        else -> AppColors.BadgeIdle
    }
    val dotColor = when (state) {
        CourseArchivePlanner.TodayProgressState.SIGNED -> AppColors.Ok
        CourseArchivePlanner.TodayProgressState.LIVE -> AppColors.Live
        CourseArchivePlanner.TodayProgressState.BLOCKED -> AppColors.WarnDot
        else -> null
    }

    val popups = LocalPopupController.current
    val request = BottomSheetRequest(
        objectId = "today-progress:" + course.name + ":" + startSection,
        title = course.name,
        // 头部（课程名 / 时间地点 / 状态徽标）固定在弹层顶部；时间轴与动作在下面滚动。
        header = {
            Column(Modifier.fillMaxWidth()) {
                Text(
                    course.name,
                    color = AppColors.Ink,
                    fontSize = 21.sp,
                    lineHeight = 28.sp,
                    fontWeight = FontWeight(650),
                    letterSpacing = (-0.3).sp,
                    modifier = Modifier.padding(end = 44.dp),
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "周" + dayCn + " 第 " + sections + " 节 " +
                            InsightEngine.fmtClock(startMin) + "-" + InsightEngine.fmtClock(endMin),
                        color = AppColors.Ink3,
                        fontSize = 12.5.sp,
                    )
                    MetaDot()
                    Text(roomText, color = AppColors.Ink3, fontSize = 12.5.sp)
                    // 教师有值才占位：上游没回传就不画一个空段。
                    if (course.teacher.isNotBlank()) {
                        MetaDot()
                        Text(course.teacher, color = AppColors.Ink3, fontSize = 12.5.sp)
                    }
                    MetaDot()
                    Text("第 " + week + " 周", color = AppColors.Ink3, fontSize = 12.5.sp)
                }
                Row(
                    Modifier
                        .padding(top = 14.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .background(badgeBg)
                        .padding(horizontal = 12.dp, vertical = 7.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(Modifier.size(7.dp).clip(CircleShape).background(badgeInk))
                    Spacer(Modifier.width(6.dp))
                    Text(label, color = badgeInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                }
            }
        },
        onDismiss = onDismiss,
        content = {
            if (room.statusText.isNotBlank()) {
                Text(
                    room.statusText,
                    color = AppColors.Ink3,
                    fontSize = 12.5.sp,
                    modifier = Modifier.padding(top = 10.dp),
                )
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(start = 22.dp, top = 22.dp)
                    .drawTimelineRail(AppColors.TimelineRail),
            ) {
                steps.forEachIndexed { index, step ->
                    ProgressLine(
                        time = step.time,
                        title = step.title,
                        desc = step.desc,
                        dot = dotColor,
                        last = index == steps.lastIndex,
                    )
                }
            }
            val pickLabel = room.pickButtonLabel
            if (
                pickLabel != null && (
                    room.kind == CourseRoomKind.MANUAL_BOUND ||
                        state == CourseArchivePlanner.TodayProgressState.BLOCKED
                    )
            ) {
                Spacer(Modifier.height(26.dp))
                SheetPrimaryButton(pickLabel, icon = "pin", onClick = onPickRoom)
                Text(
                    coursePickFooter(room.kind),
                    color = AppColors.Ink4,
                    fontSize = 12.sp,
                    lineHeight = 20.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
                )
            } else {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(top = 30.dp)
                        .height(1.dp)
                        .background(AppColors.Line),
                )
                Text(
                    if (guardOn) {
                        "这一节不需要你做什么，到点它自己会签。"
                    } else {
                        "自动值守是关的，这一节不会自动签。在「我的 · 自动值守」里打开。"
                    },
                    color = AppColors.Ink4,
                    fontSize = 12.sp,
                    lineHeight = 20.sp,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                )
            }
        },
    )
    // 每次重组写回同一对象标识：已签记录 / 周次 / 这节课变化时，弹层内容跟着更新。
    SideEffect { popups.show(request) }
    DisposableEffect(request.objectId) {
        onDispose { popups.dismiss(request.objectId) }
    }
}

/** 主按钮（原型 .btn：44 高、14 圆角；#312 起用品牌红，16dp 图标）。 */
@Composable
private fun SheetPrimaryButton(text: String, icon: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 11.dp)
            .height(44.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(AppColors.Primary)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        val onPrimary = AppColors.OnPrimary
        Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(16.dp)) {
                val s = size.width
                if (icon == "pin") {
                    // 原型 .gomap 的定位针：水滴外框 + 中心圆
                    val outline = androidx.compose.ui.graphics.Path().apply {
                        moveTo(s * 0.5f, s * 0.93f)
                        cubicTo(s * 0.2f, s * 0.62f, s * 0.11f, s * 0.48f, s * 0.11f, s * 0.38f)
                        cubicTo(s * 0.11f, s * 0.17f, s * 0.28f, s * 0.06f, s * 0.5f, s * 0.06f)
                        cubicTo(s * 0.72f, s * 0.06f, s * 0.89f, s * 0.17f, s * 0.89f, s * 0.38f)
                        cubicTo(s * 0.89f, s * 0.48f, s * 0.8f, s * 0.62f, s * 0.5f, s * 0.93f)
                        close()
                    }
                    drawPath(
                        outline,
                        onPrimary,
                        style = Stroke(width = s * 0.1f, cap = StrokeCap.Round, join = androidx.compose.ui.graphics.StrokeJoin.Round),
                    )
                    drawCircle(onPrimary, radius = s * 0.13f, center = Offset(s * 0.5f, s * 0.37f))
                } else {
                    val p = androidx.compose.ui.graphics.Path().apply {
                        moveTo(s * 0.18f, s * 0.55f)
                        lineTo(s * 0.4f, s * 0.76f)
                        lineTo(s * 0.83f, s * 0.28f)
                    }
                    drawPath(p, onPrimary, style = Stroke(width = s * 0.108f, cap = StrokeCap.Butt))
                }
            }
            Spacer(Modifier.width(7.dp))
            Text(text, color = onPrimary, fontSize = 14.5.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

/** 时间轴导轨：一根 2dp 竖线（原型 .tl:before，left 4、top 8、bottom 14）。 */
private fun Modifier.drawTimelineRail(color: Color): Modifier = this.then(
    Modifier.drawBehind {
        val top = 8.dp.toPx()
        val bottom = (size.height - 14.dp.toPx()).coerceAtLeast(top)
        drawRect(
            color = color,
            topLeft = Offset((-18).dp.toPx(), top),
            size = Size(2.dp.toPx(), bottom - top),
        )
    },
)

/** .ltitle .lm i：信息之间那个 3dp 小圆点。 */
@Composable
private fun MetaDot() {
    Box(
        Modifier
            .padding(horizontal = 8.dp)
            .size(3.dp)
            .clip(CircleShape)
            .background(AppColors.Ink5),
    )
}

/** 时间轴一项：时间（等宽）/ 发生了什么 / 一句解释；节点在左 22dp 处。 */
@Composable
private fun ProgressLine(
    time: String,
    title: String,
    desc: String,
    dot: Color?,
    last: Boolean,
) {
    Box(Modifier.fillMaxWidth().padding(bottom = if (last) 0.dp else 20.dp)) {
        Box(
            Modifier
                .offset(x = (-22).dp, y = 5.dp)
                .size(9.dp)
                .clip(CircleShape)
                .background(dot ?: AppColors.Card)
                .then(
                    if (dot == null) {
                        Modifier.border(1.5.dp, AppColors.Ink5, CircleShape)
                    } else {
                        Modifier
                    },
                ),
        )
        Column(Modifier.fillMaxWidth()) {
            Text(time, color = AppColors.Ink3, fontSize = 12.sp, fontFamily = MonoFont)
            Text(
                title,
                color = AppColors.Ink,
                fontSize = 14.sp,
                lineHeight = 21.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.padding(top = 3.dp),
            )
            Text(
                desc,
                color = AppColors.Ink3,
                fontSize = 12.sp,
                lineHeight = 19.sp,
                modifier = Modifier.padding(top = 3.dp),
            )
        }
    }
}
