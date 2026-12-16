package edu.swun.aci.app.ui.campus.scores

import android.os.Build
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.LineIcons
import edu.swun.aci.app.ui.app.LineSvgIcon
import edu.swun.aci.app.ui.app.Palettes
import edu.swun.aci.app.ui.app.cardShadow
import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.scores.ScoreBoard
import edu.swun.aci.campus.scores.ScoreTerm

/**
 * 成绩二级页（#353）：学期 chip、概览、逐门成绩、四态空态与眼睛按钮。
 *
 * 页面本身不算任何数字：`board` 进来之后只经过 [ScoresPageProjector] 的一次映射。
 * 眼睛按钮只翻转本页的 [ScoresPageUi.blurred] 显示状态，不改 `readout` / board。
 *
 * 入口默认学期由 [defaultScoresTerm] 决定（从校历或首页进入时落在当前学期）。
 * 返回键与页面挂载由宿主负责（本仓库约定页面不自己挂 `BackHandler`）。
 */
@Composable
fun ScoresScreen(
    terms: List<ScoreTerm>,
    selectedTermId: String,
    /**
     * 取数缝：按学期 id 取成绩单。真实适配器接进来之前，调用方显式传「未连接」
     * （[Readout.Missing] + `NO_DATA`）；页面不自己编造数据。
     */
    load: (String) -> Readout<ScoreBoard>,
    onSelectTerm: (ScoreTerm) -> Unit,
    onAction: (ScoresActionKind) -> Unit,
    onBack: () -> Unit,
    loadAsync: (suspend (String) -> Readout<ScoreBoard>)? = null,
    reloadSignal: Int = 0,
) {
    var blurred by rememberSaveable { mutableStateOf(false) }
    var asyncReadout by remember(selectedTermId, loadAsync, reloadSignal) {
        mutableStateOf<Readout<ScoreBoard>?>(null)
    }
    val syncReadout = remember(selectedTermId, load, reloadSignal) { load(selectedTermId) }
    androidx.compose.runtime.LaunchedEffect(selectedTermId, loadAsync, reloadSignal) {
        if (loadAsync != null) {
            asyncReadout = try {
                loadAsync(selectedTermId)
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (_: Exception) {
                Readout.Failed(edu.swun.aci.campus.ReadoutReason.TRANSPORT)
            }
        }
    }
    val readout = asyncReadout ?: syncReadout
    val ui = ScoresPageProjector.project(
        readout = readout,
        terms = terms,
        selectedTermId = selectedTermId,
        blurred = blurred,
    )

    Column(
        Modifier
            .fillMaxSize()
            .background(AppColors.Page)
            .statusBarsPadding(),
    ) {
        ScoresHeader(
            blurred = blurred,
            onToggleBlur = { blurred = !blurred },
            onBack = onBack,
        )
        Box(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(bottom = 30.dp),
        ) {
            Spacer(Modifier.height(14.dp))
            SemesterChips(
                chips = ui.chips,
                onSelect = { id -> terms.firstOrNull { it.id == id }?.let(onSelectTerm) },
            )
            Spacer(Modifier.height(13.dp))
            if (ui.notice != null) {
                StaleNotice(
                    notice = ui.notice,
                    action = ui.action,
                    onAction = onAction,
                )
            }
            if (ui.overview != null) {
                OverviewCard(
                    overview = ui.overview,
                    fraction = ui.averageFraction ?: 0f,
                    blurred = ui.blurred,
                )
                Spacer(Modifier.height(13.dp))
                ScoreList(rows = ui.rows, blurred = ui.blurred)
            } else {
                EmptyCard(
                    phase = ui.phase,
                    title = ui.emptyTitle.orEmpty(),
                    body = ui.emptyBody.orEmpty(),
                    action = ui.action,
                    onAction = onAction,
                )
            }
            Footer(ui.footer)
        }
    }
}

@Composable
private fun ScoresHeader(
    blurred: Boolean,
    onToggleBlur: () -> Unit,
    onBack: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 12.dp, bottom = 12.dp),
    ) {
        Row(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .clip(RoundedCornerShape(8.dp))
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onBack,
                )
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            BackChevron()
            Text("首页", color = AppColors.Ink2, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
        Text(
            "成绩查询",
            color = AppColors.Ink,
            fontSize = 15.sp,
            fontWeight = FontWeight(650),
            letterSpacing = (-0.15).sp,
            textAlign = TextAlign.Center,
            modifier = Modifier
                .align(Alignment.Center)
                .padding(horizontal = 56.dp),
        )
        Box(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .size(36.dp)
                .clip(RoundedCornerShape(999.dp))
                .semantics { contentDescription = if (blurred) "显示分数" else "隐藏分数" }
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClickLabel = if (blurred) "显示分数" else "隐藏分数",
                    onClick = onToggleBlur,
                ),
            contentAlignment = Alignment.Center,
        ) {
            LineSvgIcon(
                pathData = if (blurred) LineIcons.EYE_OFF else LineIcons.EYE,
                color = AppColors.Ink2,
                size = 20.dp,
                strokeWidth = 1.7.dp,
            )
        }
    }
}

@Composable
private fun BackChevron() {
    Canvas(Modifier.size(19.dp)) {
        val w = size.width
        val h = size.height
        val path = Path().apply {
            moveTo(w * 0.6f, h * 0.22f)
            lineTo(w * 0.34f, h * 0.5f)
            lineTo(w * 0.6f, h * 0.78f)
        }
        drawPath(
            path,
            color = AppColors.Ink2,
            style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round),
        )
    }
}

@Composable
private fun SemesterChips(chips: List<ScoresChip>, onSelect: (String) -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(horizontal = 16.dp),
        horizontalArrangement = Arrangement.spacedBy(7.dp),
    ) {
        chips.forEach { chip ->
            val shape = RoundedCornerShape(999.dp)
            Box(
                modifier = Modifier
                    .clip(shape)
                    .background(if (chip.selected) AppColors.Ink else AppColors.Card)
                    .border(1.dp, if (chip.selected) AppColors.Ink else AppColors.CardLine, shape)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { onSelect(chip.id) },
                    )
                    .padding(horizontal = 11.dp, vertical = 7.dp),
            ) {
                Text(
                    chip.label,
                    color = if (chip.selected) AppColors.Page else AppColors.Ink3,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun StaleNotice(
    notice: String,
    action: ScoresAction?,
    onAction: (ScoresActionKind) -> Unit,
) {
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
            notice,
            color = AppColors.WarnInk,
            fontSize = 11.5.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.weight(1f),
        )
        if (action != null) {
            Text(
                action.label + " ›",
                color = AppColors.WarnInk,
                fontSize = 11.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(7.dp))
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = { onAction(action.kind) },
                    )
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
        }
    }
    Spacer(Modifier.height(11.dp))
}

@Composable
private fun OverviewCard(
    overview: ScoresOverview,
    fraction: Float,
    blurred: Boolean,
) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .cardShadow(shape, 10.dp)
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .padding(18.dp),
    ) {
        Row {
            OverviewItem("加权平均分", overview.average, blurred, Modifier.weight(1f))
            OverviewItem("已修学分", overview.credits, blurred, Modifier.weight(1f))
            OverviewItem("90 分以上", overview.above90, blurred, Modifier.weight(1f))
        }
        Spacer(Modifier.height(15.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(5.dp)
                .clip(RoundedCornerShape(3.dp))
                .background(AppColors.Track),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(fraction.coerceIn(0f, 1f))
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(3.dp))
                    .background(
                        Brush.horizontalGradient(
                            listOf(AppColors.Primary, AppColors.PrimarySoft50),
                        ),
                    ),
            )
        }
    }
}

@Composable
private fun OverviewItem(
    label: String,
    value: String,
    blurred: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        ScoreText(
            text = value,
            hidden = blurred,
            color = AppColors.Ink,
            fontSize = 25.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-1).sp,
        )
        Spacer(Modifier.height(7.dp))
        Text(
            label,
            color = AppColors.Ink4,
            fontSize = 10.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun ScoreList(rows: List<ScoreRow>, blurred: Boolean) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .cardShadow(shape, 10.dp)
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape),
    ) {
        rows.forEachIndexed { index, row ->
            if (index > 0) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 15.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f)) {
                    Text(
                        row.name,
                        color = AppColors.Ink,
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(3.dp))
                    Text(
                        row.meta,
                        color = AppColors.Ink4,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Text(
                    row.credits,
                    color = AppColors.Ink4,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    textAlign = TextAlign.End,
                    maxLines = 1,
                    modifier = Modifier.width(58.dp),
                )
                ScoreText(
                    text = row.score,
                    hidden = blurred && row.tone != ScoreTone.PENDING,
                    color = scoreToneColor(row.tone, Palettes.current),
                    fontSize = 16.5.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = (-0.4).sp,
                    textAlign = TextAlign.End,
                    modifier = Modifier.width(46.dp),
                )
            }
        }
    }
}

@Composable
private fun EmptyCard(
    phase: ScoresPhase,
    title: String,
    body: String,
    action: ScoresAction?,
    onAction: (ScoresActionKind) -> Unit,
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
            LineSvgIcon(
                pathData = when (phase) {
                    ScoresPhase.SESSION_EXPIRED -> LineIcons.LOCK
                    ScoresPhase.TRANSPORT_FAILED -> LineIcons.CLOCK
                    else -> CHART_ICON
                },
                color = AppColors.PrimaryInk,
                size = 25.dp,
                strokeWidth = 1.6.dp,
            )
        }
        Spacer(Modifier.height(14.dp))
        Text(
            title,
            color = AppColors.Ink,
            fontSize = 15.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
        )
        Spacer(Modifier.height(7.dp))
        Text(
            body,
            color = AppColors.Ink4,
            fontSize = 11.5.sp,
            lineHeight = 19.sp,
            fontWeight = FontWeight.Medium,
            textAlign = TextAlign.Center,
        )
        if (action != null) {
            Spacer(Modifier.height(16.dp))
            ActionButton(action, onAction)
        }
    }
}

@Composable
private fun ActionButton(action: ScoresAction, onAction: (ScoresActionKind) -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = Modifier
            .height(36.dp)
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.Line, shape)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { onAction(action.kind) },
            )
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            action.label,
            color = AppColors.PrimaryInk,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
        )
    }
}

@Composable
private fun Footer(text: String) {
    Text(
        text,
        color = AppColors.Ink5,
        fontSize = 10.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        textAlign = TextAlign.Center,
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 2.dp),
    )
}

/**
 * 显示分数的一处：隐藏时优先用系统模糊（API 31+），低版本退回占位点。
 * 两条路都只改显示，不改数据。
 */
@Composable
private fun ScoreText(
    text: String,
    hidden: Boolean,
    color: Color,
    fontSize: TextUnit,
    fontWeight: FontWeight,
    letterSpacing: TextUnit,
    modifier: Modifier = Modifier,
    textAlign: TextAlign = TextAlign.Start,
) {
    val canBlur = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    Text(
        text = if (hidden && !canBlur) maskedScore(text, hidden = true) else text,
        color = color,
        fontSize = fontSize,
        fontWeight = fontWeight,
        letterSpacing = letterSpacing,
        textAlign = textAlign,
        maxLines = 1,
        modifier = modifier.then(if (hidden && canBlur) Modifier.blur(7.dp) else Modifier),
    )
}

private const val CHART_ICON: String =
    "M4 19h16M7 19v-8M12 19V6M17 19v-5"
