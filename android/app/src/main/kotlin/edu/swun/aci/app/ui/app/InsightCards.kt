package edu.swun.aci.app.ui.app

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.InsightEngine
import edu.swun.aci.signer.InsightMotion
import edu.swun.aci.signer.SemesterSchedule
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * 首页八张洞察卡，逐卡照 `prototype-0.1.0` 标签里的 `insight.html`（**v1.15.7**）的
 * `?embed=<key>` 单卡模式还原。
 *
 * v1.14.7 → v1.15.7 的差异（#128）：
 *  - 课程类型画像卡重画：双环环心是「总节数 / 总学分」（498 / 26），
 *    环下小字是「课时占比 / 学分占比」，双环等分居中；
 *  - 颜色映射按原型 `typeColor`：专业课靛蓝 / 公共课绿 / **选修课紫** / **实验课琥珀**；
 *  - 对比条改成「两块同时向分界处聚合」，灰轨与滑块各自补出场动画；
 *  - 八卡共用的一张出场时序表 [InsightMotion]，每次换周 / 换天数 / 改学费 / 改标签
 *    都重播一遍（原型行为），而不是只在首次组合时播一次。
 *
 * 洞察页的分类色（靛蓝/绿/琥珀/紫/红 + soft/deep）保持独立：这是图表分类色，不是交互色，
 * 因此不套用品牌红（见 `DESIGN_STANDARDS.md` 的主色边界）。#312 只把旧导航蓝
 * 换成一支不参与交互的靛蓝，避免和导航选中混成同一个蓝。
 * 进度条 [GradBar] 属于「进程强调」，按主色规则改用品牌红。
 * 数据一律走 :core-signer 的 `InsightEngine` 纯函数，与课表页/洞察页同口径。
 */
internal object Ic {
    /**
     * 图表分类色全部来自语义色板（#316）：这里是**图表分类色**，不是交互色，
     * 所以深色下走提亮版，而不是并进品牌红。
     *
     * 必须是 getter：`Ic` 是进程级单例，切外观后 `Palettes.current` 已经换了，
     * 对象初始化时求值会永远停在一套色板上。
     */
    private val c: ChartPalette get() = AppColors.Chart

    val Indigo: Color get() = c.indigo
    val IndigoSoft: Color get() = c.indigoSoft
    val IndigoDeep: Color get() = c.indigoDeep

    /**
     * 进度 / 比例条的强调色：主色只用于可操作控件、选中态和进程强调。
     */
    val Progress: Color get() = AppColors.Primary
    val Green: Color get() = c.green
    val GreenSoft: Color get() = c.greenSoft
    val GreenDeep: Color get() = c.greenDeep
    val Amber: Color get() = c.amber
    val AmberSoft: Color get() = c.amberSoft
    val AmberDeep: Color get() = c.amberDeep
    val Purple: Color get() = c.purple
    val PurpleSoft: Color get() = c.purpleSoft
    val PurpleDeep: Color get() = c.purpleDeep
    val Red: Color get() = c.red
    val RedSoft: Color get() = c.redSoft
    val RedDeep: Color get() = c.redDeep
    val Ink: Color get() = c.ink
    val Sub: Color get() = c.sub
    val Weak: Color get() = c.weak
    val Track: Color get() = c.track
    val Zero: Color get() = c.zero
    val Alt: Color get() = c.alt
    val LegendOff: Color get() = c.legendOff
    val Busy: Color get() = c.busy
    val FreeBig: Color get() = c.freeBig
    val FreeShort: Color get() = c.freeShort
    val FreeFrag: Color get() = c.freeFrag
    val Ramp0: Color get() = c.indigoRamp0
    val Ramp1: Color get() = c.indigoRamp1
    val HeatStart: Color get() = c.heatStart
    val HeatEnd: Color get() = c.heatEnd
    val Knob: Color get() = c.knob
    val OnBlock: Color get() = c.onBlock
    val CellEmpty: Color get() = c.cellEmpty
    val TimelineBg: Color get() = c.timelineBg
    val Border: Color get() = c.border

    fun deep(color: Color): Color = when (color) {
        Green -> GreenDeep
        Amber -> AmberDeep
        Red -> RedDeep
        Purple -> PurpleDeep
        else -> IndigoDeep
    }

    fun soft(color: Color): Color = when (color) {
        Green -> GreenSoft
        Amber -> AmberSoft
        Red -> RedSoft
        Purple -> PurpleSoft
        else -> IndigoSoft
    }

    /** 原型 `degree`：≤40 绿、≤70 琥珀、其余红。 */
    fun degree(score: Int): Color = when {
        score <= 40 -> Green
        score <= 70 -> Amber
        else -> Red
    }

    /** 原型 `health`：≥70 绿、≥40 琥珀、其余红（与头衔档位独立）。 */
    fun health(score: Int): Color = when {
        score >= 70 -> Green
        score >= 40 -> Amber
        else -> Red
    }

    /** 原型 `typeColor`：专业课靛蓝 / 公共课绿 / 选修课紫 / 其余（实验课）琥珀。 */
    fun typeColor(kind: InsightEngine.CourseKind): Color = when (kind) {
        InsightEngine.CourseKind.MAJOR -> Indigo
        InsightEngine.CourseKind.PUB -> Green
        InsightEngine.CourseKind.ELE -> Purple
        InsightEngine.CourseKind.EXP -> Amber
    }
}

internal enum class InsightGlyph { TREND, WALLET, SUN, BOOK, EQ, ECO, SEAT, CLOCK, FLAME }

private val CardShape = RoundedCornerShape(22.dp)

/** 原型全部动画都用这条曲线（cubic-bezier(.2,.8,.25,1)）。 */
private val SoftEase = CubicBezierEasing(0.2f, 0.8f, 0.25f, 1f)

// ------------------------------------------------------------------ 出场时序

/**
 * 按 [InsightMotion] 的节拍把元素从「透明 + 下移」推到「实心 + 归位」。
 *
 * [key] 是重播的判据：换周 / 换天数 / 改学费 / 改课程标签都换一个新 key，
 * 于是每次重绘都重播一遍 —— 与原型「每次重绘都重播」一致。
 */
@Composable
private fun reveal(beat: InsightMotion.Beat, key: Any?): Float {
    val anim = remember(key, beat, beat.delayMs, beat.durationMs) { Animatable(0f) }
    LaunchedEffect(key, beat, beat.delayMs, beat.durationMs) {
        anim.snapTo(0f)
        if (beat.delayMs > 0) delay(beat.delayMs.toLong())
        anim.animateTo(1f, tween(beat.durationMs, easing = SoftEase))
    }
    return anim.value
}

/** 元素出场：透明度 + 5dp 上浮（原型 txtIn / fxIn 的 translateY 5~7px）。 */
private fun Modifier.revealLayer(p: Float, rise: Dp = 5.dp): Modifier =
    graphicsLayer {
        alpha = p
        translationY = (1f - p) * rise.toPx()
    }

// ------------------------------------------------------------------ 卡片骨架

@Composable
internal fun InsightFrame(
    title: String,
    glyph: InsightGlyph,
    tint: Color,
    /** 重播判据：换周 / 换天数 / 改学费 / 改标签都会重播这张卡的出场动画（原型行为）。 */
    playKey: Any? = null,
    gap: Dp = 12.dp,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .cardShadow(CardShape, 8.dp)
            .clip(CardShape)
            .background(AppColors.Card)
            .border(1.dp, Ic.Border, CardShape)
            .padding(horizontal = 16.dp, vertical = 18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(20.dp)) { drawInsightGlyph(glyph, tint) }
            Spacer(Modifier.width(8.dp))
            Text(title, color = Ic.Ink, fontSize = 16.sp, fontWeight = FontWeight.Bold)
            if (trailing != null) {
                Spacer(Modifier.weight(1f))
                trailing()
            }
        }
        Spacer(Modifier.height(gap))
        content()
    }
}

@Composable
internal fun InsightEmpty(text: String) {
    InsightFrame("课表统计", InsightGlyph.BOOK, Ic.Indigo, gap = 4.dp) {
        Text(text, color = Ic.Weak, fontSize = 11.sp, lineHeight = 17.sp)
    }
}

// ------------------------------------------------------------------ 基础零件

/** 原型 `.pill`：4/10 内边距、999 圆角、10.5sp/600。 */
@Composable
internal fun Pill(text: String, bg: Color, fg: Color) {
    Box(
        Modifier
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(text, color = fg, fontSize = 10.5.sp, fontWeight = FontWeight.SemiBold, lineHeight = 12.sp)
    }
}

/** 原型 `.stat`：左键 12sp 灰、值 13sp/600 墨、右侧说明 10.5sp 淡灰靠右。 */
@Composable
internal fun StatRow(
    key: String,
    value: String,
    note: String,
    valueColor: Color = Ic.Ink,
    beat: InsightMotion.Beat? = null,
    playKey: Any? = null,
) {
    val p = if (beat == null) 1f else reveal(beat, playKey)
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp).revealLayer(p)) {
        Text(
            key,
            Modifier.widthIn(min = 66.dp).alignByBaseline(),
            color = Ic.Sub,
            fontSize = 12.sp,
            maxLines = 1,
            softWrap = false,
        )
        Text(
            value,
            Modifier.padding(start = 10.dp).alignByBaseline(),
            color = valueColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false,
        )
        Text(
            note,
            Modifier.weight(1f).padding(start = 8.dp).alignByBaseline(),
            color = Ic.Weak,
            fontSize = 10.5.sp,
            lineHeight = 15.sp,
            textAlign = TextAlign.End,
        )
    }
}

/**
 * 原型 `.grad`：靛蓝→青绿渐变条 + 白底旋钮（L101–109 / L184–198）。
 *
 * [twoPhase] 是 v1.15.7 课程类型卡的两段式对比条（原型 `.grad .fg1/.fg2`）：
 * 灰轨先淡入（0.42s，延时 60ms），左段从左往右擦、右段从右往左擦，两块在分界处合拢；
 * 两枚小圆圈跟各自的擦除口同步走，左圆到 96% 淡出、右圆留在分界处（dotA/dotB）。
 */
@Composable
internal fun GradBar(
    fraction: Float,
    twoPhase: Boolean = false,
    playKey: Any? = null,
) {
    val f = fraction.coerceIn(0f, 1f)
    // 每次换周 / 换数据都重播一遍（原型行为）：playKey 变了就重新起跑。
    // 类型卡的灰轨 60ms 后淡入，填充要再等 1s（typeGradBar），不能和灰轨共用一条进度。
    val rail = remember(playKey, twoPhase) { Animatable(if (twoPhase) 0f else 1f) }
    val fill = remember(playKey, twoPhase) { Animatable(0f) }
    LaunchedEffect(playKey, twoPhase) {
        fill.snapTo(0f)
        if (twoPhase) {
            rail.snapTo(0f)
            launch {
                delay(60)
                rail.animateTo(1f, tween(420, easing = SoftEase))
            }
            delay(InsightMotion.typeGradBar.delayMs.toLong())
            fill.animateTo(1f, tween(InsightMotion.typeGradBar.durationMs, easing = SoftEase))
        } else {
            rail.snapTo(1f)
            fill.animateTo(1f, tween(InsightMotion.BAR_MS, easing = SoftEase))
        }
    }
    val railA = rail.value
    val p = fill.value
    Canvas(Modifier.fillMaxWidth().height(12.dp)) {
        val barH = 8.dp.toPx()
        val radius = 4.dp.toPx()
        val top = (size.height - barH) / 2f
        val w = size.width
        // 灰轨：卡一出来就先淡现，不等填充起跑（原型 railIn 0.42s / 60ms）。
        drawRoundRect(
            color = Ic.Track,
            topLeft = Offset(0f, top),
            size = Size(w, barH),
            cornerRadius = CornerRadius(radius, radius),
            alpha = if (twoPhase) railA.coerceIn(0f, 1f) else 1f,
        )
        if (p <= 0f) return@Canvas
        val split = (w * f).coerceIn(0f, w)
        // 两段对比条照原型 fillA / fillB：左段留下 [0, split]，右段留下 [split, w]。
        // 进度 p 把左缘收到 split*p、右缘收到 split+(w-split)*(1-p)。
        // p == 1 时两段在白点处接上，铺满整条。中间那条缝不要画——画缝会在落定后变成空轨。
        val leftEdge = if (twoPhase) split * p else 0f
        val rightEdge = if (twoPhase) split + (w - split) * (1f - p) else (w * f) * p
        fun DrawScope.paintFill(left: Float, right: Float) {
            if (right <= left) return
            clipRect(left = left, right = right) {
                drawRoundRect(
                    brush = Brush.horizontalGradient(listOf(Ic.Progress, AppColors.PrimarySoft30)),
                    topLeft = Offset(0f, top),
                    size = Size(w, barH),
                    cornerRadius = CornerRadius(radius, radius),
                )
            }
        }
        if (twoPhase) {
            paintFill(0f, leftEdge)
            paintFill(rightEdge, w)
        } else {
            paintFill(leftEdge, rightEdge)
        }
        val dotR = 6.dp.toPx()
        fun dot(cx: Float, alpha: Float) {
            if (alpha <= 0.01f) return
            val c = Offset(cx, size.height / 2f)
            drawCircle(Ic.Knob, radius = dotR, center = c, alpha = alpha)
            drawCircle(Ic.Track, radius = dotR, center = c, style = Stroke(1.dp.toPx()), alpha = alpha)
        }
        if (twoPhase) {
            // 左圆随左段擦除口走到分界处，96% 之后淡出；右圆从右端走到分界处并留下。
            dot(leftEdge, p * (1f - ((p - 0.96f) / 0.04f).coerceIn(0f, 1f)))
            dot(if (p < 1f) rightEdge else split, 1f)
        } else {
            dot(w * f, ((p - 0.7f) / 0.3f).coerceIn(0f, 1f))
        }
    }
}
@Composable
internal fun GradLine(left: String, leftColor: Color, right: String, rightColor: Color) {
    Row(Modifier.fillMaxWidth().padding(top = 4.dp)) {
        Text(left, color = leftColor, fontSize = 10.sp)
        Spacer(Modifier.weight(1f))
        Text(right, color = rightColor, fontSize = 10.sp)
    }
}

/** 原型 `.hb`：7dp 细横条。 */
@Composable
internal fun HBar(fraction: Float, brush: Brush, height: Dp = 7.dp) {
    Box(Modifier.fillMaxWidth().height(height).clip(RoundedCornerShape(4.dp))) {
        Box(
            Modifier
                .fillMaxHeight()
                .fillMaxWidth(fraction.coerceIn(0f, 1f))
                .clip(RoundedCornerShape(4.dp))
                .background(brush),
        )
    }
}

/**
 * 原型 `.pie`：环形分块，中间大字 + 小字。
 *
 * [progress] 0→1 时整圈一笔匀速画完：每段时长按占比切总时长、延迟落在前段终点，
 * 段间零间隙（原型 arcGrow）。
 */
@Composable
internal fun Donut(
    segments: List<Pair<Float, Color>>,
    size: Dp,
    strokeWidth: Dp,
    centerText: String,
    unit: String,
    progress: Float = 1f,
) {
    Box(Modifier.size(size), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val sw = strokeWidth.toPx()
            val r = (this.size.minDimension - sw) / 2f
            val total = segments.sumOf { it.first.toDouble() }.toFloat().coerceAtLeast(1f)
            var start = -90f
            var acc = 0f
            val drawn = total * progress.coerceIn(0f, 1f)
            segments.forEach { (v, c) ->
                if (v > 0f) {
                    val segLen = (v.coerceAtMost(drawn - acc)).coerceAtLeast(0f)
                    if (segLen > 0f) {
                        val sweep = 360f * segLen / total
                        drawArc(
                            color = c,
                            startAngle = start,
                            sweepAngle = sweep,
                            useCenter = false,
                            topLeft = Offset(center.x - r, center.y - r),
                            size = Size(r * 2, r * 2),
                            style = Stroke(width = sw),
                        )
                        start += sweep
                    }
                }
                acc += v
            }
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(centerText, color = Ic.Ink, fontSize = 17.sp, fontWeight = FontWeight.ExtraBold)
            Text(unit, color = Ic.Weak, fontSize = 9.sp)
        }
    }
}

/** 原型 `.ring`：底环 + 进度弧，中间 30sp 分数。 */
@Composable
internal fun Ring(score: Int, label: String, color: Color, progress: Float = 1f) {
    Box(Modifier.size(88.dp), contentAlignment = Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            val sw = 9.dp.toPx()
            val r = (size.minDimension - sw) / 2f
            drawCircle(Ic.Track, radius = r, style = Stroke(sw))
            drawArc(
                color = color,
                startAngle = -90f,
                sweepAngle = 360f * score.coerceIn(0, 100) / 100f * progress.coerceIn(0f, 1f),
                useCenter = false,
                topLeft = Offset(center.x - r, center.y - r),
                size = Size(r * 2, r * 2),
                style = Stroke(sw, cap = StrokeCap.Round),
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text("$score", color = Ic.deep(color), fontSize = 30.sp, fontWeight = FontWeight.ExtraBold)
            Text(label, color = Ic.Weak, fontSize = 9.sp)
        }
    }
}

/** 原型 `.rowline`：8dp 色块 + 名称 + 右侧数值。 */
@Composable
internal fun LegendRow(
    color: Color,
    name: String,
    tail: String,
    off: Boolean = false,
    trailing: (@Composable () -> Unit)? = null,
) {
    Row(Modifier.fillMaxWidth().padding(vertical = 3.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier
                .size(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(if (off) Ic.LegendOff else color),
        )
        Text(
            name,
            Modifier.padding(start = 8.dp).weight(1f),
            color = if (off) Ic.LegendOff else Ic.Ink,
            fontSize = 12.sp,
        )
        Text(tail, color = if (off) Ic.LegendOff else Ic.Sub, fontSize = 11.sp)
        if (trailing != null) {
            Spacer(Modifier.width(8.dp))
            trailing()
        }
    }
}

@Composable
internal fun AdviceBox(text: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(top = 10.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(Ic.Alt)
            .padding(horizontal = 11.dp, vertical = 9.dp),
    ) {
        Text(text, color = Ic.Sub, fontSize = 11.5.sp, lineHeight = 17.sp)
    }
}

@Composable
internal fun MiniNote(text: String) {
    // 原型 `.cnote{font-size:11px;line-height:1.6}`。
    Text(text, color = Ic.Weak, fontSize = 11.sp, lineHeight = 17.6.sp)
}

@Composable
internal fun SectionLabel(text: String) {
    Text(text, color = Ic.Ink, fontSize = 13.sp, fontWeight = FontWeight.Medium)
}

/** 整卡重播判据：八卡的动画都以它为准（原型每次重绘都重播）。 */
internal data class InsightPlayKey(
    val week: Int,
    val days: Int,
    val fee: Int,
    val credits: Int,
    val overrides: Int,
)

internal fun playKeyOf(state: HomeState): InsightPlayKey = InsightPlayKey(
    week = state.week,
    days = state.insightDays,
    fee = state.annualFee,
    credits = state.creditsByName.size,
    overrides = state.courseOverrides.size,
)

/**
 * 「我的 › 数据 › 学期洞察」二级页（#356）。
 *
 * 八张卡从首页轮播整体迁到这里，卡序、视觉与动效原样保留：
 * 学期进度 → 学费换算 → 时段分布 → 课程类型 → 周度密度 → 作息健康 →
 * 课程坐牢 → 空闲时间块。卡片自身不带左右外边距，这里统一给 16dp。
 */
@Composable
internal fun SemesterInsightPage(state: HomeState) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp)) {
        SemesterInsight(state)
        Spacer(Modifier.height(12.dp))
        TuitionInsight(state)
        Spacer(Modifier.height(12.dp))
        PeriodInsight(state)
        Spacer(Modifier.height(12.dp))
        TypeInsight(state)
        Spacer(Modifier.height(12.dp))
        DensityInsight(state)
        Spacer(Modifier.height(12.dp))
        HealthInsight(state)
        Spacer(Modifier.height(12.dp))
        PrisonInsight(state)
        Spacer(Modifier.height(12.dp))
        FreeInsight(state)
    }
}

// ------------------------------------------------------------------ 1 学期进度

@Composable
internal fun SemesterInsight(state: HomeState) {
    val schedule = state.semester
    if (schedule == null) {
        InsightEmpty("同步课表后可见")
        return
    }
    val play = playKeyOf(state)
    val p = InsightEngine.semesterProgress(schedule, state.week, state.maxWeek)
    val per = if (p.totalLessons == 0) 0.0 else state.annualFee.toDouble() / p.totalLessons
    val consumed = floor(per * p.finishedLessons).toInt()

    InsightFrame("学期进度追踪", InsightGlyph.TREND, Ic.Indigo, play) {
        GradBar(p.percent / 100f, playKey = play)
        Spacer(Modifier.height(6.dp))
        val line = reveal(InsightMotion.semesterLine, play)
        Row(Modifier.fillMaxWidth().revealLayer(line)) {
            Text("已上 ${p.finishedLessons} 节 · ${p.percent}%", color = Ic.IndigoDeep, fontSize = 10.sp)
            Spacer(Modifier.weight(1f))
            // 原型「剩 X 节」= remain = total - done；考前剩余（remainBeforeExam）只出现在第二行说明里。
            Text("剩 ${p.totalLessons - p.finishedLessons} 节", color = Ic.GreenDeep, fontSize = 10.sp)
        }
        Spacer(Modifier.height(8.dp))
        StatRow(
            "相当于全天满课",
            "${p.fullDayEquivalent} 天",
            "按每天 8 节满课换算",
            beat = InsightMotion.semesterStats[0], playKey = play,
        )
        StatRow(
            "考试周倒计时",
            "${p.remainingWeeks} 周后",
            "考前还剩 ${p.remainBeforeExam} 节",
            beat = InsightMotion.semesterStats[1], playKey = play,
        )
        StatRow(
            "学费回本进度",
            "¥$consumed",
            "每节约 ¥${"%.1f".format(per)}",
            valueColor = Ic.Amber,
            beat = InsightMotion.semesterStats[2], playKey = play,
        )
    }
}

// ------------------------------------------------------------------ 2 学费换算

@Composable
internal fun TuitionInsight(state: HomeState) {
    val schedule = state.semester
    if (schedule == null) {
        InsightEmpty("同步课表后可见")
        return
    }
    val play = playKeyOf(state)
    val t = InsightEngine.tuition(schedule, state.week, state.annualFee, state.insightDays, state.todayIndex, state.maxWeek)
    val percent = InsightEngine.semesterProgress(schedule, state.week, state.maxWeek).percent
    val maxValue = (t.dailyLessons.maxOrNull() ?: 0).coerceAtLeast(1)
    val rows = t.dailyLessons.withIndex().filter { it.value > 0 }.sortedByDescending { it.value }

    InsightFrame("学费换算", InsightGlyph.WALLET, Ic.Amber, play, gap = 6.dp) {
        val head = reveal(InsightMotion.tuitionTitle, play)
        Row(Modifier.revealLayer(head), verticalAlignment = Alignment.Bottom) {
            Text(
                "%.1f".format(t.perLesson),
                color = Ic.Amber,
                fontSize = 40.sp,
                lineHeight = 44.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.5).sp,
            )
            Text("元 / 节", Modifier.padding(start = 4.dp, bottom = 7.dp), color = Ic.Weak, fontSize = 13.sp)
        }
        val note = reveal(InsightMotion.tuitionBurned, play)
        Text(
            "总学费 ¥${t.annualFee} ÷ ${t.totalLessons} 节课",
            Modifier.revealLayer(note),
            color = Ic.Weak,
            fontSize = 10.sp,
        )
        Spacer(Modifier.height(12.dp))
        val subHead = reveal(InsightMotion.tuitionSubtitle, play)
        Box(Modifier.revealLayer(subHead)) {
            SectionLabel("本周每日上课价值")
        }
        Spacer(Modifier.height(8.dp))
        if (rows.isEmpty()) {
            MiniNote("本周没有课，一分钱都不用上")
        } else {
            rows.forEachIndexed { index, (i, lessons) ->
                val isToday = i == state.todayIndex - 1
                val (textBeat, barBeat) = InsightMotion.tuitionRow(index)
                val textP = reveal(textBeat, play)
                val barP = remember(play, barBeat) { Animatable(0f) }
                LaunchedEffect(play, barBeat) {
                    barP.snapTo(0f)
                    delay(barBeat.delayMs.toLong())
                    barP.animateTo(1f, tween(barBeat.durationMs, easing = SoftEase))
                }
                val value = t.valueOf(lessons)
                Row(
                    Modifier.fillMaxWidth().padding(vertical = 3.dp).revealLayer(textP),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        "周${InsightEngine.DAY_CN.getOrElse(i) { "" }}${if (isToday) " ·今天" else ""}",
                        Modifier.width(78.dp),
                        color = if (isToday) Ic.AmberDeep else Ic.Sub,
                        fontSize = 11.sp,
                        fontWeight = if (isToday) FontWeight.Bold else FontWeight.Normal,
                    )
                    Box(Modifier.weight(1f)) {
                        HBar(
                            (lessons.toFloat() / maxValue) * barP.value,
                            Brush.horizontalGradient(
                                if (isToday) listOf(Ic.HeatStart, Ic.HeatEnd)
                                else listOf(Ic.Amber.copy(alpha = 0.55f), Ic.Amber),
                            ),
                        )
                    }
                    Text(
                        "¥$value",
                        Modifier.width(48.dp),
                        color = Ic.Sub,
                        fontSize = 11.sp,
                        textAlign = TextAlign.End,
                    )
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        val barP = remember(play) { Animatable(0f) }
        LaunchedEffect(play) {
            barP.snapTo(0f)
            delay(InsightMotion.tuitionBarStart.delayMs.toLong())
            barP.animateTo(1f, tween(InsightMotion.tuitionBarStart.durationMs, easing = SoftEase))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(14.dp)) { drawInsightGlyph(InsightGlyph.FLAME, Ic.Amber) }
            Spacer(Modifier.width(6.dp))
            Box(Modifier.weight(1f)) {
                HBar(
                    (percent / 100f) * barP.value,
                    Brush.horizontalGradient(listOf(Ic.HeatStart, Ic.HeatEnd)),
                )
            }
            Spacer(Modifier.width(6.dp))
            Text(
                "$percent%",
                color = Ic.AmberDeep,
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        Spacer(Modifier.height(6.dp))
        Column {
            val tail0 = reveal(InsightMotion.tuitionTail[0], play)
            Text(
                "已燃烧 ¥${t.burned} / ¥${t.annualFee}",
                Modifier.revealLayer(tail0),
                color = Ic.Sub,
                fontSize = 11.sp,
                lineHeight = 17.sp,
            )
            val tail1 = reveal(InsightMotion.tuitionTail[1], play)
            Text(
                if (t.todayLessons == 0) "今天没课，学费一分没烧，纯赚"
                else "今天上了 ${t.todayLessons} 节课，赚回 ¥${t.todayValue} 学费",
                Modifier.revealLayer(tail1),
                color = Ic.Sub,
                fontSize = 11.sp,
                lineHeight = 17.sp,
            )
        }
    }
}

// ------------------------------------------------------------------ 3 时段分布

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PeriodInsight(state: HomeState) {
    val schedule = state.semester
    val b = schedule?.let { InsightEngine.periodPortrait(it, state.week) }
    if (b == null) {
        InsightEmpty("本周无课，没有时段数据。")
        return
    }
    val play = playKeyOf(state)
    val total = b.morning + b.afternoon + b.evening
    val earlyCol = Ic.degree(b.earlyPercent)
    val lateCol = if (b.lateLevel.contains("从不")) Ic.Green else Ic.Purple

    InsightFrame("时段分布画像", InsightGlyph.SUN, Ic.Indigo, play, gap = 0.dp) {
        Spacer(Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            val p0 = reveal(InsightMotion.periodPills[0], play)
            Box(Modifier.revealLayer(p0)) {
                Pill("早八受害者指数 ${b.earlyPercent}% · ${b.earlyLevel}", Ic.soft(earlyCol), Ic.deep(earlyCol))
            }
            val p1 = reveal(InsightMotion.periodPills[1], play)
            Box(Modifier.revealLayer(p1)) {
                Pill("熬夜课等级 · ${b.lateLevel}", Ic.soft(lateCol), Ic.deep(lateCol))
            }
        }
        Spacer(Modifier.height(14.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            val donutP = remember(play) { Animatable(0f) }
            LaunchedEffect(play) {
                donutP.snapTo(0f)
                donutP.animateTo(1f, tween(InsightMotion.periodDonut.durationMs, easing = SoftEase))
            }
            Donut(
                segments = listOf(
                    b.morning.toFloat() to Ic.Indigo,
                    b.afternoon.toFloat() to Ic.Amber,
                    b.evening.toFloat() to Ic.Purple,
                ),
                size = 120.dp,
                strokeWidth = 24.dp,
                centerText = "$total",
                unit = "节 / 周",
                progress = donutP.value,
            )
            Spacer(Modifier.width(18.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                legendRow(state, play, 0, b.morning, Ic.Indigo, "上午", total)
                legendRow(state, play, 1, b.afternoon, Ic.Amber, "下午", total)
                legendRow(state, play, 2, b.evening, Ic.Purple, "晚间", total)
            }
        }
        Spacer(Modifier.height(14.dp))
        StatRow("最长连堂", "${b.maxConsec} 节", "出现 ${b.consecCount} 次连堂", beat = InsightMotion.periodStats[0], playKey = play)
        StatRow("尴尬空档", "${b.gapCount} 次", "累计 ${b.gapMinutes} 分钟", beat = InsightMotion.periodStats[1], playKey = play)
    }
}

@Composable
private fun legendRow(
    state: HomeState,
    play: InsightPlayKey,
    index: Int,
    n: Int,
    color: Color,
    label: String,
    total: Int,
) {
    val pct = if (total == 0) 0 else floor((n * 100.0 + total / 2.0) / total).toInt()
    val p = reveal(InsightMotion.periodLegendRow(index), play)
    Box(Modifier.revealLayer(p)) {
        LegendRow(color, "$label $n 节", "$pct%", off = n == 0)
    }
}

// ------------------------------------------------------------------ 4 课程类型

@Composable
internal fun TypeInsight(state: HomeState) {
    val schedule = state.semester
    if (schedule == null) {
        InsightEmpty("同步课表后可见")
        return
    }
    val play = playKeyOf(state)
    val p = InsightEngine.typePortrait(schedule, state.creditsByName, state.courseOverrides, state.maxWeek)
    val total = max(p.majorLessons + p.softLessons, 1)
    val majorPct = floor(p.majorLessons * 100.0 / total).toInt()
    val review = when {
        p.creditsGold >= 22 -> "地狱修罗场，学分含金量拉满"
        p.creditsGold >= 18 -> "标准浓度，学分扎实"
        p.creditsGold >= 12 -> "还算轻松，稳步毕业"
        else -> "学分近乎白送，悠着点玩"
    }
    val creditSource = when {
        // 空表 + 降级 = 这次一门都没拉到，与「首装还没抓」是两件事，文案要分开。
        state.creditsByName.isEmpty() && state.creditSyncDegraded ->
            "类型按课名推断；学分按排课节数近似（这次没拉到教务学分，详见「记录日志」）"
        state.creditsByName.isEmpty() ->
            "类型按课名推断；学分按排课节数近似（教务学分未接入）"
        state.creditSyncDegraded ->
            "类型按课名推断；学分取自教务 queryCourseInfo（" + state.creditsByName.size +
                " 门，部分周未拉到，可能有缺）"
        else ->
            "类型按课名推断；学分取自教务 queryCourseInfo（" + state.creditsByName.size + " 门）"
    }

    // 原型 `body.embed .ch .tr{display:none}`：首页轮播里的卡不显示「调整标签」，
    // 配置入口统一走「我的 → 课表配置 → 洞察配置 · 课程标签与学分」。
    InsightFrame("课程类型画像", InsightGlyph.BOOK, Ic.Indigo, play, gap = 12.dp) {
        MiniNote(InsightEngine.typeFootnote(creditSource, p.inferredCourses))
        val donutP = remember(play) { Animatable(0f) }
        LaunchedEffect(play) {
            donutP.snapTo(0f)
            donutP.animateTo(1f, tween(InsightMotion.ARC_MS, easing = SoftEase))
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Donut(
                    segments = p.items.map { it.lessons.toFloat() to Ic.typeColor(it.kind) },
                    size = 110.dp,
                    strokeWidth = 20.dp,
                    centerText = "${p.totalLessons}",
                    unit = "节",
                    progress = donutP.value,
                )
                Spacer(Modifier.height(6.dp))
                Text("课时占比", color = Ic.Sub, fontSize = 10.5.sp)
            }
            Spacer(Modifier.width(30.dp))
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Donut(
                    segments = p.items.map { it.credits.toFloat() to Ic.typeColor(it.kind) },
                    size = 110.dp,
                    strokeWidth = 20.dp,
                    centerText = "${p.totalCredits.roundToInt()}",
                    unit = "学分",
                    progress = donutP.value,
                )
                Spacer(Modifier.height(6.dp))
                Text("学分占比", color = Ic.Sub, fontSize = 10.5.sp)
            }
        }
        Spacer(Modifier.height(12.dp))
        p.items.forEachIndexed { index, item ->
            val rowP = reveal(InsightMotion.typeLegendRow(index), play)
            Row(
                Modifier.fillMaxWidth().padding(vertical = 3.dp).revealLayer(rowP),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(Ic.typeColor(item.kind)))
                Text(
                    item.kind.label,
                    Modifier.padding(start = 8.dp).weight(1f),
                    color = Ic.Ink,
                    fontSize = 12.sp,
                )
                Text("${item.lessons} 节", color = Ic.Sub, fontSize = 11.sp)
                Text(
                    if (item.credits > 0) "%.1f 学分".format(item.credits) else "学分未设",
                    Modifier.width(66.dp),
                    color = Ic.Weak,
                    fontSize = 11.sp,
                    textAlign = TextAlign.End,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        val lineP = reveal(InsightMotion.typeCompareLine, play)
        Box(Modifier.revealLayer(lineP)) { SectionLabel("专业课 vs 水课") }
        Spacer(Modifier.height(8.dp))
        GradBar(p.majorLessons.toFloat() / total, twoPhase = true, playKey = play)
        Spacer(Modifier.height(4.dp))
        val gradLineP = reveal(InsightMotion.typeGradLine, play)
        Row(Modifier.fillMaxWidth().revealLayer(gradLineP)) {
            Text("专业课 $majorPct%", color = Ic.IndigoDeep, fontSize = 10.sp)
            Spacer(Modifier.weight(1f))
            Text("水课 ${100 - majorPct}%", color = Ic.GreenDeep, fontSize = 10.sp)
        }
        Spacer(Modifier.height(10.dp))
        StatRow(
            "学分含金量",
            "%.1f 节/学分".format(p.creditsGold),
            review,
            beat = InsightMotion.typeGold, playKey = play,
        )
    }
}

// ------------------------------------------------------------------ 5 周度密度

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DensityInsight(state: HomeState) {
    val schedule = state.semester
    if (schedule == null) {
        InsightEmpty("同步课表后可见")
        return
    }
    val play = playKeyOf(state)
    val daily = InsightEngine.dailyLessonCounts(schedule, state.week)
    val maxV = (daily.maxOrNull() ?: 0).coerceAtLeast(1)
    val nonzero = daily.indices.filter { daily[it] > 0 }
    // 原型：死亡日 = 节数最多、快乐日 = 非零最少，**并列取靠前的星期**（maxBy/minBy 天然如此）。
    val death = nonzero.maxByOrNull { daily[it] }
    val happy = nonzero.minByOrNull { daily[it] }
    val ramp = listOf(Ic.Ramp0, Ic.Ramp1, Ic.Indigo, Ic.IndigoDeep)

    InsightFrame("周度密度", InsightGlyph.EQ, Ic.Indigo, play, gap = 0.dp) {
        Spacer(Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            death?.let { Pill("死亡星期${InsightEngine.DAY_CN[it]}", Ic.RedSoft, Ic.RedDeep) }
            happy?.let { Pill("快乐星期${InsightEngine.DAY_CN[it]}", Ic.GreenSoft, Ic.GreenDeep) }
        }
        Spacer(Modifier.height(12.dp))
        Row(Modifier.fillMaxWidth().height(150.dp)) {
            daily.forEachIndexed { i, v ->
                val barP = remember(play, i) { Animatable(0f) }
                LaunchedEffect(play, i) {
                    barP.snapTo(0f)
                    delay(InsightMotion.densityBar(i).delayMs.toLong())
                    barP.animateTo(1f, tween(InsightMotion.densityBar(i).durationMs, easing = SoftEase))
                }
                Column(
                    Modifier.weight(1f).fillMaxHeight().padding(horizontal = 7.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        "$v",
                        color = if (v == 0) Ic.LegendOff else Ic.Sub,
                        fontSize = 10.5.sp,
                    )
                    Spacer(Modifier.height(6.dp))
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                        if (v == 0) {
                            Box(
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .width(4.dp)
                                    .height(3.dp)
                                    .clip(RoundedCornerShape(2.dp))
                                    .background(Ic.Zero),
                            )
                        } else {
                            // 原型 h = v===0 ? 0 : max(v/maxV*100, 6)，即柱高最低 6%。
                            val frac = ((v.toFloat() / maxV) * barP.value).coerceAtLeast(0.06f * barP.value)
                            val color = when (i) {
                                death -> Ic.Red
                                happy -> Ic.Green
                                else -> ramp[(v * 100f / maxV).let {
                                    when {
                                        it <= 25 -> 0
                                        it <= 50 -> 1
                                        it <= 75 -> 2
                                        else -> 3
                                    }
                                }]
                            }
                            val barW = (maxWidth * 0.7f).coerceAtMost(36.dp)
                            Box(
                                Modifier
                                    .align(Alignment.BottomCenter)
                                    .width(barW)
                                    .height(maxHeight * frac)
                                    .clip(
                                        RoundedCornerShape(
                                            topStart = 6.dp, topEnd = 6.dp,
                                            bottomEnd = 2.dp, bottomStart = 2.dp,
                                        ),
                                    )
                                    .background(color),
                            )
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth()) {
            daily.indices.forEach { i ->
                Text(
                    InsightEngine.DAY_CN[i],
                    Modifier.weight(1f),
                    color = Ic.Weak,
                    fontSize = 11.sp,
                    textAlign = TextAlign.Center,
                )
            }
        }
        Spacer(Modifier.height(10.dp))
        StatRow(
            "课间总时长",
            "${InsightEngine.weekBreakMinutes(schedule, state.week)} 分钟",
            "本周相邻两课间的实际休息累计",
        )
        val (odd, even) = InsightEngine.oddEvenLessons(schedule, state.maxWeek)
        StatRow("单双周课时", "$odd / $even 节", "单周 / 双周 · 全学期累计")
    }
}

// ------------------------------------------------------------------ 6 作息健康

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun HealthInsight(state: HomeState) {
    val schedule = state.semester
    val h = schedule?.let { InsightEngine.healthIndex(it, state.week, state.insightDays) }
    if (h == null) {
        InsightEmpty("本周无课，没有作息数据。")
        return
    }
    val play = playKeyOf(state)
    val col = Ic.health(h.score)
    val bfCol = when {
        h.missRate <= 20 -> Ic.Green
        h.missRate <= 50 -> Ic.Amber
        else -> Ic.Red
    }
    val nightTone = listOf(Ic.Green, Ic.Amber, Ic.Red).getOrElse(h.nightRiskLevel) { Ic.Amber }

    InsightFrame("作息健康指数", InsightGlyph.ECO, Ic.Green, play) {
        val ringP = remember(play) { Animatable(0f) }
        LaunchedEffect(play) {
            ringP.snapTo(0f)
            ringP.animateTo(1f, tween(InsightMotion.RING_MS, easing = SoftEase))
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Ring(h.score, "健康分", col, ringP.value)
            Spacer(Modifier.width(16.dp))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                Pill(h.level, Ic.soft(col), Ic.deep(col))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Pill(h.breakfastTag, Ic.soft(bfCol), Ic.deep(bfCol))
                    Pill("熬夜${h.nightRisk}", Ic.soft(nightTone), Ic.deep(nightTone))
                }
                Text(
                    "一周 ${h.days} 天里，有 ${h.breath} 个半天能喘口气",
                    color = Ic.Weak,
                    fontSize = 11.sp,
                    lineHeight = 16.sp,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        StatRow(
            "早餐缺失率", "${h.missRate}%",
            if (h.earlyDays == 0) "本周没有早八，早餐自由"
            else "${h.earlyDays} 天有早八 · 最早 ${InsightEngine.fmtClock(h.earliest)}",
        )
        StatRow(
            "最晚下课", InsightEngine.fmtClock(h.latest),
            h.latestDay?.let { "周${InsightEngine.DAY_CN.getOrElse(it) { "" }} · 熬夜${h.nightRisk}" }
                ?: "本周无课，完全不熬夜",
        )
        StatRow(
            "喘息半天", "${h.breath} 个",
            "共 ${h.totalHalf} 个半天 · 空闲 ${(h.breath * 100.0 / max(h.totalHalf, 1)).toInt()}%",
        )
        AdviceBox(h.advice)
    }
}

// ------------------------------------------------------------------ 7 坐牢指数

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PrisonInsight(state: HomeState) {
    val schedule = state.semester
    val p = schedule?.let { InsightEngine.prisonIndex(it, state.week, state.insightDays) }
    if (p == null) {
        InsightEmpty("本周无课，自由度拉满。")
        return
    }
    val play = playKeyOf(state)
    val col = Ic.degree(p.score)

    InsightFrame("课程坐牢指数", InsightGlyph.SEAT, Ic.Red, play, gap = 10.dp) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                "${p.score}",
                color = col,
                fontSize = 46.sp,
                lineHeight = 48.sp,
                fontWeight = FontWeight.ExtraBold,
                letterSpacing = (-0.5).sp,
            )
            Text("分", Modifier.padding(start = 6.dp, bottom = 8.dp), color = Ic.Weak, fontSize = 13.sp)
            Spacer(Modifier.weight(1f))
            Pill(p.level, Ic.soft(col), Ic.deep(col))
        }
        Spacer(Modifier.height(10.dp))
        HBar(
            p.score / 100f,
            Brush.horizontalGradient(listOf(col.copy(alpha = 0.55f), col)),
        )
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
            p.flags.take(7).forEachIndexed { i, f ->
                val bg = when (f) {
                    4 -> Ic.Red
                    2 -> Ic.Indigo
                    3 -> Ic.Amber
                    1 -> Ic.Busy
                    else -> Ic.CellEmpty
                }
                val fg = when (f) {
                    0 -> Ic.Weak
                    1 -> Ic.Sub
                    else -> Ic.OnBlock
                }
                val cellP = remember(play, i) { Animatable(0f) }
                LaunchedEffect(play, i) {
                    cellP.snapTo(0f)
                    delay(InsightMotion.prisonCalendarCell(i).delayMs.toLong())
                    cellP.animateTo(1f, tween(InsightMotion.prisonCalendarCell(i).durationMs, easing = SoftEase))
                }
                Box(
                    Modifier
                        .weight(1f)
                        .height(38.dp)
                        .graphicsLayer {
                            alpha = cellP.value
                            val s = 0.84f + 0.16f * cellP.value
                            scaleX = s
                            scaleY = s
                        }
                        .clip(RoundedCornerShape(10.dp))
                        .background(bg),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(InsightEngine.DAY_CN[i], color = fg, fontSize = 11.sp, fontWeight = FontWeight.Medium)
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(9.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            legendDot(Ic.Indigo, "上午坐牢 ${p.amDays} 天")
            legendDot(Ic.Amber, "下午坐牢 ${p.pmDays} 天")
            legendDot(Ic.Red, "全天坐牢 ${p.fullDays} 天")
        }
        Spacer(Modifier.height(10.dp))
        StatRow(
            "4 节连堂", "${p.chain4} 次",
            if (p.chain4 == 0) "没有连着 4 节的课，非常自由" else "一周有 ${p.chain4} 段连着 4 节以上",
        )
        StatRow(
            "最长连续上课", InsightEngine.fmtDur(p.maxMin),
            p.maxDay?.let { "周${InsightEngine.DAY_CN[it]} · 连着 ${p.maxPeriods} 节（已扣午休）" } ?: "本周无课",
        )
        AdviceBox(p.roast)
    }
}

/** 原型 `.legenddots span{font-size:10px}` + 8dp 圆角色块。 */
@Composable
private fun legendDot(color: Color, text: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(8.dp).clip(RoundedCornerShape(4.dp)).background(color))
        Spacer(Modifier.width(4.dp))
        Text(text, color = Ic.Weak, fontSize = 10.sp, maxLines = 1, softWrap = false)
    }
}

// ------------------------------------------------------------------ 8 空闲时间块

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FreeInsight(state: HomeState) {
    val schedule = state.semester
    if (schedule == null) {
        InsightEmpty("同步课表后可见")
        return
    }
    val play = playKeyOf(state)
    val days = state.insightDays
    val f = InsightEngine.freeBlocks(schedule, state.week, days)
    val (windowStart, windowEnd) = InsightEngine.freeWindow()
    val span = max(windowEnd - windowStart, 1)
    val bigs = f.blocks.filter { it.cat == 2 }.sortedByDescending { it.minutes }.take(3)

    InsightFrame("空闲时间块分析", InsightGlyph.CLOCK, Ic.Green, play, gap = 2.dp) {
        MiniNote(
            "窗口 ${InsightEngine.fmtClock(windowStart)}–${InsightEngine.fmtClock(windowEnd)} · " +
                "全周共 ${f.totalMinutes / 60} 小时 ${f.totalMinutes % 60} 分，" +
                "日均 ${f.averageMinutes / 60} 小时 ${f.averageMinutes % 60} 分",
        )
        Spacer(Modifier.height(10.dp))
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(9.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            legendDot(Ic.FreeBig, "大段 ${f.longCount} 个 · ${hmLegend(f.longMinutes)}")
            legendDot(Ic.FreeShort, "短空闲 ${f.shortCount} 个 · ${hmLegend(f.shortMinutes)}")
            legendDot(Ic.FreeFrag, "碎片 ${f.fragCount} 个 · ${f.fragMinutes} 分")
        }
        Spacer(Modifier.height(10.dp))
        for (d in 1..days) {
            val dayBlocks = f.blocks.filter { it.day == d }
            val dayMin = dayBlocks.sumOf { it.minutes }
            val rowP = remember(play, d) { Animatable(0f) }
            LaunchedEffect(play, d) {
                rowP.snapTo(0f)
                delay(InsightMotion.freeTimelineRow(d - 1).delayMs.toLong())
                rowP.animateTo(1f, tween(InsightMotion.freeTimelineRow(d - 1).durationMs, easing = SoftEase))
            }
            Row(
                Modifier.fillMaxWidth().padding(vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    "周${InsightEngine.DAY_CN[d - 1]}",
                    Modifier.width(26.dp),
                    color = Ic.Sub,
                    fontSize = 11.sp,
                )
                BoxWithConstraints(
                    Modifier
                        .weight(1f)
                        .height(16.dp)
                        .clip(RoundedCornerShape(5.dp))
                        .background(Ic.TimelineBg),
                ) {
                    if (dayBlocks.isEmpty()) {
                        Text(
                            "无课",
                            Modifier.align(Alignment.Center),
                            color = Ic.LegendOff,
                            fontSize = 9.sp,
                        )
                    } else {
                        dayBlocks.forEach { b ->
                            val left = (b.start - windowStart).toFloat() / span
                            val wFrac = (b.minutes.toFloat() / span) * rowP.value
                            val c = when (b.cat) {
                                2 -> Ic.FreeBig
                                1 -> Ic.FreeShort
                                else -> Ic.FreeFrag
                            }
                            Box(
                                Modifier
                                    .offset(x = maxWidth * left)
                                    .width((maxWidth * wFrac).coerceAtLeast(2.dp * rowP.value))
                                    .fillMaxHeight()
                                    .clip(RoundedCornerShape(4.dp))
                                    .background(c),
                            )
                        }
                    }
                }
                Text(
                    hmDay(dayMin),
                    Modifier.width(40.dp),
                    color = Ic.Sub,
                    fontSize = 10.5.sp,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
        bigs.forEach { b ->
            val (bg, fg) = when (b.tag) {
                "适合午休" -> Ic.AmberSoft to Ic.AmberDeep
                "适合自习" -> Ic.IndigoSoft to Ic.IndigoDeep
                else -> Ic.PurpleSoft to Ic.PurpleDeep
            }
            Column(
                Modifier
                    .fillMaxWidth()
                    .padding(top = 8.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .border(1.dp, Ic.Border, RoundedCornerShape(12.dp))
                    .padding(horizontal = 11.dp, vertical = 9.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        "周${InsightEngine.DAY_CN[b.day - 1]} ${InsightEngine.fmtClock(b.start)}–${InsightEngine.fmtClock(b.end)}",
                        color = Ic.Ink,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Spacer(Modifier.weight(1f))
                    Text(InsightEngine.fmtDur(b.minutes), color = Ic.Sub, fontSize = 10.5.sp)
                }
                Spacer(Modifier.height(5.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    b.tag?.let {
                        Pill(it, bg, fg)
                        Spacer(Modifier.width(6.dp))
                    }
                    Text("完整大段，不用赶路", color = Ic.Weak, fontSize = 10.5.sp)
                }
            }
        }
    }
}

/** 每天那一列：`2h30m`，不足 1 小时也写出 `0h45m`。 */
private fun hmDay(minutes: Int): String {
    val hours = minutes / 60
    val rest = minutes % 60
    return if (rest == 0) "${hours}h" else "${hours}h${rest}m"
}

/** 图例里的大段 / 短空闲：小时和分钟之间有空格，`2h 30m`。 */
private fun hmLegend(minutes: Int): String {
    val hours = minutes / 60
    val rest = minutes % 60
    return if (rest == 0) "${hours}h" else "${hours}h ${rest}m"
}
// ------------------------------------------------------------------ 图标

internal fun DrawScope.drawInsightGlyph(kind: InsightGlyph, color: Color) {
    val u = size.width / 24f
    fun p(x: Float, y: Float) = Offset(x * u, y * u)
    val stroke = Stroke(width = 1.7f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
    when (kind) {
        InsightGlyph.TREND -> {
            val path = Path().apply {
                moveTo(3 * u, 17 * u)
                lineTo(9.5f * u, 10 * u)
                lineTo(13.5f * u, 14 * u)
                lineTo(21 * u, 6 * u)
            }
            drawPath(path, color, style = stroke)
            drawLine(color, p(15.5f, 6f), p(21f, 6f), stroke.width, StrokeCap.Round)
            drawLine(color, p(21f, 6f), p(21f, 11.5f), stroke.width, StrokeCap.Round)
        }
        InsightGlyph.WALLET -> {
            drawRoundRect(
                color = color,
                topLeft = p(3f, 6.5f),
                size = Size(18 * u, 13 * u),
                cornerRadius = CornerRadius(3 * u, 3 * u),
                style = stroke,
            )
            drawLine(color, p(3f, 10.5f), p(21f, 10.5f), stroke.width, StrokeCap.Round)
            drawLine(color, p(16.5f, 15.2f), p(18f, 15.2f), stroke.width, StrokeCap.Round)
        }
        InsightGlyph.SUN -> {
            drawLine(color, p(4f, 18f), p(20f, 18f), stroke.width, StrokeCap.Round)
            drawArc(
                color = color,
                startAngle = 180f,
                sweepAngle = 180f,
                useCenter = false,
                topLeft = p(6.5f, 12.5f),
                size = Size(11 * u, 11 * u),
                style = stroke,
            )
            drawLine(color, p(12f, 4f), p(12f, 6f), stroke.width, StrokeCap.Round)
            drawLine(color, p(4.6f, 8.6f), p(6f, 10f), stroke.width, StrokeCap.Round)
            drawLine(color, p(19.4f, 8.6f), p(18f, 10f), stroke.width, StrokeCap.Round)
            drawLine(color, p(2f, 14f), p(4f, 14f), stroke.width, StrokeCap.Round)
            drawLine(color, p(20f, 14f), p(22f, 14f), stroke.width, StrokeCap.Round)
        }
        InsightGlyph.BOOK -> {
            val left = Path().apply {
                moveTo(4 * u, 4.8f * u)
                lineTo(10.2f * u, 4.8f * u)
                quadraticTo(13 * u, 4.8f * u, 13 * u, 7.6f * u)
                lineTo(13 * u, 21 * u)
                quadraticTo(11 * u, 18.2f * u, 10 * u, 18.2f * u)
                lineTo(4 * u, 18.2f * u)
                close()
            }
            drawPath(left, color, style = stroke)
            val right = Path().apply {
                moveTo(20 * u, 4.8f * u)
                lineTo(13.8f * u, 4.8f * u)
                quadraticTo(11 * u, 4.8f * u, 11 * u, 7.6f * u)
                lineTo(11 * u, 21 * u)
                quadraticTo(13 * u, 18.2f * u, 14 * u, 18.2f * u)
                lineTo(20 * u, 18.2f * u)
                close()
            }
            drawPath(right, color, style = stroke)
        }
        InsightGlyph.EQ -> {
            listOf(5f to 10f, 10f to 4f, 15f to 12f, 20f to 7f).forEach { (x, top) ->
                drawLine(color, p(x, 20f), p(x, top), 2f * u, StrokeCap.Round)
            }
        }
        InsightGlyph.ECO -> {
            val leaf = Path().apply {
                moveTo(20 * u, 4 * u)
                cubicTo(10 * u, 4 * u, 4 * u, 8.5f * u, 4 * u, 14 * u)
                cubicTo(4 * u, 17.3f * u, 6.7f * u, 20 * u, 10 * u, 20 * u)
                cubicTo(15.5f * u, 20 * u, 20 * u, 14 * u, 20 * u, 4 * u)
                close()
            }
            drawPath(leaf, color, style = stroke)
            val stem = Path().apply {
                moveTo(4.5f * u, 20 * u)
                cubicTo(7f * u, 13.5f * u, 11.5f * u, 10 * u, 15.5f * u, 8 * u)
            }
            drawPath(stem, color, style = stroke)
        }
        InsightGlyph.SEAT -> {
            val back = Path().apply {
                moveTo(6 * u, 11 * u)
                lineTo(6 * u, 6 * u)
                quadraticTo(6 * u, 4 * u, 8 * u, 4 * u)
                lineTo(16 * u, 4 * u)
                quadraticTo(18 * u, 4 * u, 18 * u, 6 * u)
                lineTo(18 * u, 11 * u)
            }
            drawPath(back, color, style = stroke)
            drawRoundRect(
                color = color,
                topLeft = p(4f, 11f),
                size = Size(16 * u, 6 * u),
                cornerRadius = CornerRadius(2 * u, 2 * u),
                style = stroke,
            )
            drawLine(color, p(6f, 17f), p(6f, 20f), stroke.width, StrokeCap.Round)
            drawLine(color, p(18f, 17f), p(18f, 20f), stroke.width, StrokeCap.Round)
        }
        InsightGlyph.CLOCK -> {
            drawCircle(color, radius = 8.6f * u, center = p(12f, 12f), style = stroke)
            val hand = Path().apply {
                moveTo(12 * u, 7.4f * u)
                lineTo(12 * u, 12 * u)
                lineTo(15.4f * u, 14.2f * u)
            }
            drawPath(hand, color, style = stroke)
        }
        InsightGlyph.FLAME -> {
            val path = Path().apply {
                moveTo(8.5f * u, 14.5f * u)
                cubicTo(7f * u, 14.5f * u, 6 * u, 13.4f * u, 6 * u, 12 * u)
                cubicTo(6 * u, 10.6f * u, 6.5f * u, 10 * u, 7 * u, 9 * u)
                cubicTo(5.9f * u, 6.9f * u, 6.8f * u, 5 * u, 9 * u, 3 * u)
                cubicTo(9.5f * u, 5.5f * u, 11 * u, 7.9f * u, 13 * u, 9.5f * u)
                cubicTo(15 * u, 11.1f * u, 16 * u, 13 * u, 16 * u, 15 * u)
                cubicTo(16 * u, 17.2f * u, 14.2f * u, 19 * u, 12 * u, 19 * u)
                cubicTo(9.8f * u, 19 * u, 8 * u, 17.2f * u, 8 * u, 15 * u)
                cubicTo(8 * u, 14.7f * u, 8.2f * u, 14.6f * u, 8.5f * u, 14.5f * u)
                close()
            }
            drawPath(path, color, style = stroke)
        }
    }
}

/** 兜底：无数据时让卡片也有个尺寸。 */
internal val EmptyCardHeight = 96.dp
