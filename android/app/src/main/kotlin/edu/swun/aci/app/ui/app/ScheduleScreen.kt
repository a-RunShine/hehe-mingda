package edu.swun.aci.app.ui.app

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.popup.PopupTrigger
import edu.swun.aci.signer.InsightEngine
import edu.swun.aci.signer.SemesterSchedule
import java.time.LocalDate
import kotlin.math.absoluteValue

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
            .padding(start = 4.dp, top = 2.dp)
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

/** 一节课块的色相：与原型 COURSE_HUE 同一张表，红/橙留给课时最少的课。 */
private val COURSE_HUE = mapOf(
    "高等数学（上）" to 120, "资源库建设与智能处理实践" to 30, "线性代数" to 210,
    "计算机组成原理" to 60, "软件项目管理" to 240, "计算机组成原理实验" to 270,
    "数字逻辑与数字电路实验" to 90, "软件工程学期实训(二)" to 180,
    "应用程序编程接口开发" to 300, "团队沟通与激励" to 0,
    "软件质量保证与测试" to 150, "计算机科学与技术引论" to 330,
)

/**
 * 色相：先按原型那张表认课名，认不到就按课名散列到同一组色相里。
 *
 * 教务给的课名带课程号后缀（`高等数学Ⅰ（上）(13)`），所以匹配前先削掉尾部 `(13)`、
 * 去掉罗马数字序号，否则整张表都匹配不上，所有块一起掉进 210 的蓝里。
 */
private fun hueFor(name: String): Float {
    COURSE_HUE[name]?.let { return it.toFloat() }
    val clean = name
        .replace(Regex("""\(\d+[A-Za-z]?\)$"""), "")
        .replace("Ⅰ", "")
        .replace("Ⅱ", "")
        .trim()
    COURSE_HUE[clean]?.let { return it.toFloat() }
    val palette = listOf(60, 90, 120, 150, 180, 210, 240, 270, 300, 330)
    return palette[(clean.hashCode().absoluteValue) % palette.size].toFloat()
}

internal fun courseColor(name: String, s: Float, l: Float): Color = courseColorForHue(hueFor(name), s, l)

/** 给定色相的课块颜色；明度由 [AppColors.CourseBlock] 按主题给出，对比度契约按全部色相跑。 */
internal fun courseColorForHue(hue: Float, s: Float, l: Float): Color = hslToColor(hue, s, l)

private fun hslToColor(h: Float, s: Float, l: Float): Color {
    val c = (1f - kotlin.math.abs(2f * l - 1f)) * s
    val hp = h / 60f
    val x = c * (1f - kotlin.math.abs(hp % 2f - 1f))
    val (r1, g1, b1) = when (hp.toInt()) {
        0 -> Triple(c, x, 0f)
        1 -> Triple(x, c, 0f)
        2 -> Triple(0f, c, x)
        3 -> Triple(0f, x, c)
        4 -> Triple(x, 0f, c)
        else -> Triple(c, 0f, x)
    }
    val m = l - c / 2f
    return Color(red = r1 + m, green = g1 + m, blue = b1 + m)
}

/**
 * 课表页：周次条 + 吸顶表头 + 11 节 × 7 天网格。
 *
 * 几何逐项照原型：左列 30、行高 52、表头 34、课块圆角 6、课名 9.5sp 最多 4 行、
 * 块底白 50% 遮罩写教室、今日整列转暖红、左右拖 40dp 切周。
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
) {
    Column(Modifier.fillMaxSize().background(AppColors.Page).statusBarsPadding()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("课表", color = AppColors.Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.weight(1f))
            if (termName.isNotBlank()) {
                Text(termName, color = AppColors.Ink3, fontSize = 12.5.sp, maxLines = 1)
                Spacer(Modifier.width(8.dp))
            }
            EmptyRoomsCapsule(onClick = onOpenEmptyRooms)
        }

        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                "第 $week 周",
                color = AppColors.Ink,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .androidClickable(onJumpToday)
                    .padding(horizontal = 3.dp, vertical = 2.dp),
            )
            Spacer(Modifier.weight(1f))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                WeekArrow("‹", week > 1) { onWeekChange(week - 1) }
                WeekArrow("›", week < maxWeek) { onWeekChange(week + 1) }
            }
        }

        when {
            syncing -> ScheduleEmpty("正在同步课表", "请稍后，同步完成后这里就是本学期课表")
            semester == null -> ScheduleEmpty("还没有你的课表", "到「我的 → 教务账号」登录并同步。")
            else -> WeekGrid(
                semester = semester,
                week = week,
                maxWeek = maxWeek,
                todayIndex = todayIndex,
                currentWeek = currentWeek,
                days = days,
                failureRows = failureRows,
                onOpenSignFailures = onOpenSignFailures,
                onWeekChange = onWeekChange,
                onOpenCourse = onOpenCourse,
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
private fun WeekArrow(symbol: String, enabled: Boolean, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .size(30.dp)
            .clip(CircleShape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.Line, CircleShape)
            .androidClickable { if (enabled) onClick() },
        contentAlignment = Alignment.Center,
    ) {
        Text(
            symbol,
            color = if (enabled) AppColors.Ink2 else AppColors.Ink5,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}

@Composable
private fun ScheduleEmpty(title: String, detail: String) {
    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 34.dp).padding(bottom = 48.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(title, color = AppColors.Ink, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(8.dp))
        Text(detail, color = AppColors.Ink3, fontSize = 13.sp, lineHeight = 21.sp, textAlign = TextAlign.Center)
    }
}

/**
 * 课表表头那一周的周一日期。
 *
 * 只按「今天是周几 + 当前教学周 vs 正在看的周」平移，不读课表本身。
 * 旧实现忽略了 displayWeek，翻到别的周日期仍停在本周。
 */
internal fun weekMonday(
    today: LocalDate,
    todayIndex: Int,
    currentWeek: Int,
    displayWeek: Int,
): LocalDate = today.minusDays((todayIndex - 1).toLong())
    .plusWeeks((displayWeek - currentWeek).toLong())

@Composable
private fun WeekGrid(
    semester: SemesterSchedule,
    week: Int,
    maxWeek: Int,
    todayIndex: Int,
    currentWeek: Int,
    days: Int,
    failureRows: List<SignFailureRow>,
    onOpenSignFailures: (PopupTrigger) -> Unit,
    onWeekChange: (Int) -> Unit,
    onOpenCourse: (
        edu.swun.aci.signer.CourseScheduleItem,
        androidx.compose.ui.focus.FocusRequester?,
    ) -> Unit,
) {
    // 全学期都上格子，只有落在这一周的才是实的；其余淡化（原型 README，已归档于 `prototype-0.1.0`：非本周项降透明）。
    val blocks = edu.swun.aci.signer.ScheduleGridPlanner.blocks(semester, week, days)
    val isThisWeek = week == currentWeek
    val monday = weekMonday(LocalDate.now(), todayIndex, currentWeek, week)
    val density = LocalDensity.current
    val swipeThreshold = with(density) { 40.dp.toPx() }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val timeCol = 30.dp
        val colW = (maxWidth - 20.dp - timeCol) / days
        val rowH = 52.dp

        Column(Modifier.fillMaxSize()) {
            // 吸顶表头：不随网格滚动
            Row(Modifier.fillMaxWidth().height(34.dp).padding(horizontal = 10.dp)) {
                Box(Modifier.width(timeCol).fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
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
                    val isToday = isThisWeek && (i + 1) == todayIndex
                    val otherMonth = date.monthValue != monday.monthValue
                    Box(Modifier.width(colW).fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(
                                InsightEngine.DAY_CN[i],
                                // 小字用加深档：Today 只做下面的标记点，不承载文字（对比度 3.84:1）。
                                color = if (isToday) AppColors.PrimaryDeep else AppColors.Ink3.copy(alpha = if (otherMonth) 0.4f else 1f),
                                fontSize = 11.sp,
                                fontWeight = if (isToday) FontWeight.Bold else FontWeight.Medium,
                                lineHeight = 13.sp,
                                letterSpacing = 0.6.sp,
                            )
                            Text(
                                "${date.dayOfMonth}",
                                color = if (isToday) AppColors.PrimaryDeep else AppColors.Ink4.copy(alpha = if (otherMonth) 0.4f else 1f),
                                fontSize = 9.sp,
                                fontFamily = MonoFont,
                                lineHeight = 11.sp,
                            )
                            // 「今天」标记点：色板 Today（#D95852）只出现在这里；非今天留同高透明位，
                            // 保持各列日期基线一致。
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

            // 网格本体：11 节 × 7 天，课块叠在格子之上
            Column(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .pointerInput(week, currentWeek) {
                        var drag = 0f
                        detectHorizontalDragGestures(
                            onDragStart = { drag = 0f },
                            onHorizontalDrag = { change, amount ->
                                change.consume()
                                drag += amount
                            },
                            onDragEnd = {
                                if (kotlin.math.abs(drag) > swipeThreshold) {
                                    if (drag < 0 && week < maxWeek) onWeekChange(week + 1)
                                    if (drag > 0 && week > 1) onWeekChange(week - 1)
                                }
                            },
                        )
                    },
            ) {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 10.dp)
                        .height(rowH * 11),
                ) {
                    // 背景格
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
                                                color = AppColors.Ink4.copy(alpha = 0.8f),
                                                fontSize = 8.5.sp,
                                                fontFamily = MonoFont,
                                                lineHeight = 9.4.sp,
                                            )
                                        }
                                    }
                                }
                                (1..days).forEach { _ ->
                                    Box(
                                        Modifier
                                            .width(colW)
                                            .fillMaxSize()
                                            .padding(1.dp)
                                            .clip(RoundedCornerShape(7.dp))
                                            .background(AppColors.Cell),
                                    )
                                }
                            }
                        }
                    }

                    // 课块：整学期都画，非本周的淡化（45% 不透明 + 同色描边）
                    blocks.forEach { block ->
                        val item = block.item
                        // 关闭课程档案后，焦点回到被点的那个课块。
                        val blockFocus = remember(item.kcm, item.skxq, item.ksjc, item.jsjc) {
                            FocusRequester()
                        }
                        // 失败浮窗的神奇动画从这一个课块的矩形长出来（#223）。
                        var blockBounds by remember(item.kcm, item.skxq, item.ksjc, item.jsjc) {
                            mutableStateOf<Rect?>(null)
                        }
                        val day = item.skxq
                        val start = block.startSection
                        val end = block.endSection
                        val span = end - start + 1
                        val alpha = if (block.active) 1f else 0.45f
                        val courseTone = AppColors.CourseBlock
                        // 「没签上」只挂在今天、本周、真的有失败的那一行（#223）。
                        val failed = isThisWeek && block.active && day == todayIndex &&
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
                            Modifier
                                .offset(x = timeCol + colW * (day - 1) + 1.dp, y = rowH * (start - 1) + 1.dp)
                                .width(colW - 2.dp)
                                .height(rowH * span - 2.dp)
                                .graphicsLayer { this.alpha = alpha }
                                .clip(RoundedCornerShape(6.dp))
                                .background(courseColor(item.kcm, 0.58f, courseTone.bgLightness))
                                .then(
                                    if (block.active) {
                                        Modifier
                                    } else {
                                        Modifier.border(
                                            1.dp,
                                            courseColor(item.kcm, 0.45f, courseTone.borderLightness),
                                            RoundedCornerShape(6.dp),
                                        )
                                    },
                                )
                                .focusRequester(blockFocus)
                                .androidClickable { onOpenCourse(item, blockFocus) }
                                .onGloballyPositioned { if (failed) blockBounds = it.boundsInWindow() }
                                .padding(top = 4.dp),
                        ) {
                            Column(Modifier.fillMaxSize()) {
                                Text(
                                    item.kcm,
                                    color = courseColor(item.kcm, 0.52f, courseTone.inkLightness),
                                    fontSize = 9.5.sp,
                                    lineHeight = 11.2.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    letterSpacing = (-0.2).sp,
                                    maxLines = if (span == 1) 2 else 4,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.padding(horizontal = 4.dp),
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
                                            .background(courseTone.footer)
                                            .padding(horizontal = 3.dp, vertical = 2.dp),
                                    ) {
                                        Column(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalAlignment = Alignment.CenterHorizontally,
                                        ) {
                                            if (item.jsxm.isNotBlank()) {
                                                Text(
                                                    item.jsxm,
                                                    color = courseColor(item.kcm, 0.52f, courseTone.inkLightness),
                                                    fontSize = 8.5.sp,
                                                    lineHeight = 9.5.sp,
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
                                                    color = courseColor(item.kcm, 0.52f, courseTone.inkLightness),
                                                    fontSize = 8.sp,
                                                    lineHeight = 9.2.sp,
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
                }
                // 底部：系统导航条 + 88dp（落在 84–104dp）。最下一节要从玻璃底栏下面穿过去且不被挡住。
                Spacer(Modifier.navigationBarsPadding().height(88.dp))
            }
        }
    }
}

