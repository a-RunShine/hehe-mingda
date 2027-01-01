package edu.swun.aci.app.ui.campus.scores

import edu.swun.aci.app.ui.app.motion.ReflowSlot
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
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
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
import edu.swun.aci.app.ui.app.SecondaryTopBar
import edu.swun.aci.app.ui.app.cardShadow
import edu.swun.aci.app.ui.app.popup.DialogRequest
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.scores.CreditCategoryGroup
import edu.swun.aci.campus.scores.CreditSummary
import edu.swun.aci.campus.scores.CreditTopGroup
import edu.swun.aci.campus.scores.ScoreBoard
import edu.swun.aci.campus.scores.ScoreTerm
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

private const val MODE_ALL: String = "all"
private const val MODE_TERM: String = "term"

/**
 * 成绩与学分二级页（PR1）：
 * - 顶部「全部学期 / 单学期」双段切换；
 * - 全部学期：总览卡 + 按必修 / 选修 / 实践分节的分类列表（可展开明细、可设本机目标）；
 * - 单学期：沿用原有学期 chip、概览与逐门成绩表，学期列表已在宿主按入学年份过滤。
 *
 * 页面本身不算学分或均分：全部学期数字全部来自 `CreditSummary`，单学期来自 `ScoreBoard`。
 * 眼睛按钮只翻转本页 `blurred` 显示状态，不改数据。
 */
@Composable
fun ScoresScreen(
    terms: List<ScoreTerm>,
    selectedTermId: String,
    load: (String) -> Readout<ScoreBoard>,
    onSelectTerm: (ScoreTerm) -> Unit,
    onAction: (ScoresActionKind) -> Unit,
    onBack: () -> Unit,
    loadAsync: (suspend (String) -> Readout<ScoreBoard>)? = null,
    loadCreditsAsync: (suspend () -> Readout<CreditSummary>)? = null,
    creditTargets: Map<String, Double> = emptyMap(),
    onSetCreditTarget: (String, Double?) -> Unit = { _, _ -> },
    reloadSignal: Int = 0,
) {
    var blurred by rememberSaveable { mutableStateOf(false) }
    var mode by rememberSaveable { mutableStateOf(MODE_ALL) }

    var asyncReadout by remember(selectedTermId, loadAsync, reloadSignal) {
        mutableStateOf<Readout<ScoreBoard>?>(null)
    }
    val syncReadout: Readout<ScoreBoard> = remember(selectedTermId, load, reloadSignal) {
        if (selectedTermId.isBlank()) Readout.Missing(ReadoutReason.NO_DATA)
        else load(selectedTermId)
    }
    LaunchedEffect(selectedTermId, loadAsync, reloadSignal) {
        if (loadAsync != null && selectedTermId.isNotBlank()) {
            val result: Readout<ScoreBoard> = try {
                loadAsync(selectedTermId)
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (_: Exception) {
                Readout.Failed(ReadoutReason.TRANSPORT)
            }
            currentCoroutineContext().ensureActive()
            asyncReadout = result
        }
    }
    val readout = asyncReadout ?: syncReadout
    val ui = ScoresPageProjector.project(
        readout = readout,
        terms = terms,
        selectedTermId = selectedTermId,
        blurred = blurred,
        refreshing = loadAsync != null && selectedTermId.isNotBlank() && asyncReadout == null,
    )

    var creditReadout by remember(loadCreditsAsync, reloadSignal) {
        mutableStateOf<Readout<CreditSummary>?>(null)
    }
    LaunchedEffect(loadCreditsAsync, reloadSignal) {
        if (loadCreditsAsync != null) {
            val result: Readout<CreditSummary> = try {
                loadCreditsAsync()
            } catch (c: kotlinx.coroutines.CancellationException) {
                throw c
            } catch (_: Exception) {
                Readout.Failed(ReadoutReason.TRANSPORT)
            }
            currentCoroutineContext().ensureActive()
            creditReadout = result
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(AppColors.Page)
            .statusBarsPadding(),
    ) {
        SecondaryTopBar(
            title = "成绩与学分",
            backLabel = "首页",
            onBack = onBack,
            trailing = {
                Box(
                    modifier = Modifier
                        .size(36.dp)
                        .clip(RoundedCornerShape(999.dp))
                        .semantics { contentDescription = if (blurred) "显示分数" else "隐藏分数" }
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClickLabel = if (blurred) "显示分数" else "隐藏分数",
                            onClick = { blurred = !blurred },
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
            },
        )
        Column(
            Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .navigationBarsPadding()
                .padding(bottom = 30.dp),
        ) {
            Spacer(Modifier.height(14.dp))
            ModeSwitch(
                mode = mode,
                onSelect = { mode = it },
            )
            Spacer(Modifier.height(13.dp))
            if (mode == MODE_ALL) {
                CreditAllTermsContent(
                    readout = creditReadout,
                    loadAvailable = loadCreditsAsync != null,
                    creditTargets = creditTargets,
                    onSetCreditTarget = onSetCreditTarget,
                    blurred = blurred,
                    onAction = onAction,
                )
            } else {
                SingleTermContent(
                    ui = ui,
                    terms = terms,
                    onSelectTerm = onSelectTerm,
                    onAction = onAction,
                )
            }
        }
    }
}

@Composable
private fun ModeSwitch(mode: String, onSelect: (String) -> Unit) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier
            .padding(horizontal = 16.dp)
            .fillMaxWidth()
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        ModeTab("全部学期", selected = mode == MODE_ALL, onClick = { onSelect(MODE_ALL) }, modifier = Modifier.weight(1f))
        ModeTab("单学期", selected = mode == MODE_TERM, onClick = { onSelect(MODE_TERM) }, modifier = Modifier.weight(1f))
    }
}

@Composable
private fun ModeTab(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(11.dp)
    Box(
        modifier
            .height(34.dp)
            .clip(shape)
            .background(if (selected) AppColors.Ink else AppColors.Card)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = onClick,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            label,
            color = if (selected) AppColors.Page else AppColors.Ink3,
            fontSize = 12.5.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
    }
}

@Composable
private fun SingleTermContent(
    ui: ScoresPageUi,
    terms: List<ScoreTerm>,
    onSelectTerm: (ScoreTerm) -> Unit,
    onAction: (ScoresActionKind) -> Unit,
) {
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
            fraction = ui.averageFraction,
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

@Composable
private fun CreditAllTermsContent(
    readout: Readout<CreditSummary>?,
    loadAvailable: Boolean,
    creditTargets: Map<String, Double>,
    onSetCreditTarget: (String, Double?) -> Unit,
    blurred: Boolean,
    onAction: (ScoresActionKind) -> Unit,
) {
    when {
        readout == null -> {
            if (loadAvailable) {
                CreditEmptyCard(
                    phase = ScoresPhase.LOADING,
                    title = "正在汇总全部学期成绩",
                    body = "从教务读取已修学分需要一点时间",
                    action = null,
                    onAction = onAction,
                )
            } else {
                CreditEmptyCard(
                    phase = ScoresPhase.NO_DATA,
                    title = "暂未连接教务成绩",
                    body = "连接后即可按分类汇总全部学期学分",
                    action = ScoresAction(ScoresActionKind.SYNC, "重新同步"),
                    onAction = onAction,
                )
            }
        }
        readout is Readout.Fresh -> CreditSummaryContent(
            summary = readout.value,
            notice = null,
            creditTargets = creditTargets,
            onSetCreditTarget = onSetCreditTarget,
            blurred = blurred,
            onAction = onAction,
            staleAction = null,
        )
        readout is Readout.Stale -> CreditSummaryContent(
            summary = readout.value,
            notice = "数据较旧",
            creditTargets = creditTargets,
            onSetCreditTarget = onSetCreditTarget,
            blurred = blurred,
            onAction = onAction,
            staleAction = ScoresAction(ScoresActionKind.REFRESH, "刷新"),
        )
        readout is Readout.Missing -> if (readout.reason == ReadoutReason.CORRUPT) {
            CreditEmptyCard(
                phase = ScoresPhase.DATA_CORRUPT,
                title = "本地成绩缓存损坏",
                body = "重新同步可更新缓存。",
                action = ScoresAction(ScoresActionKind.SYNC, "重新同步"),
                onAction = onAction,
            )
        } else {
            CreditEmptyCard(
                phase = ScoresPhase.NO_DATA,
                title = "暂未取得成绩数据",
                body = "请同步后再查看，暂不能确认已修学分。",
                action = ScoresAction(ScoresActionKind.SYNC, "重新同步"),
                onAction = onAction,
            )
        }
        readout is Readout.Failed -> when (readout.reason) {
            ReadoutReason.SESSION -> CreditEmptyCard(
                phase = ScoresPhase.SESSION_EXPIRED,
                title = "需要重新验证校园账号",
                body = "登录状态过期后，全部学期成绩需要重新验证才能读取。",
                action = ScoresAction(ScoresActionKind.VERIFY, "去验证"),
                onAction = onAction,
            )
            else -> CreditEmptyCard(
                phase = ScoresPhase.TRANSPORT_FAILED,
                title = "成绩没取到",
                body = "网络或教务接口暂时不可用，稍后重试。",
                action = ScoresAction(ScoresActionKind.RETRY, "重试"),
                onAction = onAction,
            )
        }
    }
}

@Composable
private fun CreditSummaryContent(
    summary: CreditSummary,
    notice: String?,
    creditTargets: Map<String, Double>,
    onSetCreditTarget: (String, Double?) -> Unit,
    blurred: Boolean,
    onAction: (ScoresActionKind) -> Unit,
    staleAction: ScoresAction?,
) {
    if (notice != null) {
        StaleNotice(
            notice = notice,
            action = staleAction,
            onAction = onAction,
        )
    }
    CreditOverviewCard(
        summary = summary,
        blurred = blurred,
    )
    Spacer(Modifier.height(18.dp))
    val sections = listOf(
        CreditTopGroup.REQUIRED,
        CreditTopGroup.ELECTIVE,
        CreditTopGroup.PRACTICE,
        CreditTopGroup.OTHER,
    )
    sections.forEach { topGroup ->
        val groups = summary.groupsOf(topGroup)
        if (groups.isNotEmpty()) {
            CreditGroupSection(
                topGroup = topGroup,
                groups = groups,
                totalEarned = summary.totalEarnedCredits,
                creditTargets = creditTargets,
                onSetCreditTarget = onSetCreditTarget,
                blurred = blurred,
            )
            Spacer(Modifier.height(14.dp))
        }
    }
}

@Composable
private fun CreditOverviewCard(
    summary: CreditSummary,
    blurred: Boolean,
) {
    val shape = RoundedCornerShape(22.dp)
    val min = summary.minGraduationCredits
    val fraction = summary.graduationFraction?.coerceIn(0.0, 1.0)?.toFloat()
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
        Row(verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f)) {
                Text(
                    "已修",
                    color = AppColors.Ink4,
                    fontSize = 10.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
                Spacer(Modifier.height(5.dp))
                Row(verticalAlignment = Alignment.Bottom) {
                    ScoreText(
                        text = creditsNumber(summary.totalEarnedCredits),
                        hidden = blurred,
                        color = AppColors.Ink,
                        fontSize = 32.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = (-1).sp,
                    )
                    if (min != null) {
                        Spacer(Modifier.width(4.dp))
                        Text(
                            "/ ${creditsNumber(min)}",
                            color = AppColors.Ink4,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }
            }
            if (summary.graduationPercent != null && !blurred) {
                Text(
                    "${summary.graduationPercent}%",
                    color = AppColors.PrimaryInk,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        if (fraction != null && !blurred) {
            Spacer(Modifier.height(14.dp))
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(RoundedCornerShape(3.dp))
                    .background(AppColors.Track),
            ) {
                Box(
                    Modifier
                        .fillMaxWidth(fraction)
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
        Spacer(Modifier.height(16.dp))
        Row {
            TopGroupTally("必修", summary.topTotal(CreditTopGroup.REQUIRED), blurred, Modifier.weight(1f))
            TopGroupTally("选修", summary.topTotal(CreditTopGroup.ELECTIVE), blurred, Modifier.weight(1f))
            TopGroupTally("实践", summary.topTotal(CreditTopGroup.PRACTICE), blurred, Modifier.weight(1f))
        }
    }
}

@Composable
private fun TopGroupTally(
    label: String,
    value: Double,
    blurred: Boolean,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        ScoreText(
            text = creditsNumber(value),
            hidden = blurred,
            color = AppColors.Ink,
            fontSize = 16.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.3).sp,
        )
        Spacer(Modifier.height(4.dp))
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
private fun CreditGroupSection(
    topGroup: CreditTopGroup,
    groups: List<CreditCategoryGroup>,
    totalEarned: Double,
    creditTargets: Map<String, Double>,
    onSetCreditTarget: (String, Double?) -> Unit,
    blurred: Boolean,
) {
    val subtotal = groups.sumOf { it.earnedCredits }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            topGroup.label,
            color = AppColors.Ink,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            modifier = Modifier.weight(1f),
        )
        ScoreText(
            text = "${creditsNumber(roundCredits(subtotal))} 学分",
            hidden = blurred,
            color = AppColors.Ink4,
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.sp,
        )
    }
    Spacer(Modifier.height(8.dp))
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
        groups.forEachIndexed { index, group ->
            if (index > 0) {
                Box(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
            }
            CreditCategoryRow(
                group = group,
                totalEarned = totalEarned,
                customTarget = creditTargets[group.name],
                onSetTarget = { target -> onSetCreditTarget(group.name, target) },
                blurred = blurred,
            )
        }
    }
}

@Composable
private fun CreditCategoryRow(
    group: CreditCategoryGroup,
    totalEarned: Double,
    customTarget: Double?,
    onSetTarget: (Double?) -> Unit,
    blurred: Boolean,
) {
    var expanded by rememberSaveable(group.name) { mutableStateOf(false) }
    var editing by rememberSaveable(group.name) { mutableStateOf(false) }
    val target = customTarget?.takeIf { it > 0.0 } ?: group.schoolRequiredCredits?.takeIf { it > 0.0 }
    val met = target?.let { group.earnedCredits + 1e-6 >= it }
    val barColor = when {
        met == true -> AppColors.Ok
        target != null -> AppColors.Primary
        else -> AppColors.Track
    }
    val fraction = when {
        target != null && target > 0.0 -> (group.earnedCredits / target).coerceIn(0.0, 1.0).toFloat()
        totalEarned > 0.0 -> (group.earnedCredits / totalEarned).coerceIn(0.0, 1.0).toFloat()
        else -> 0f
    }

    Column(
        Modifier
            .fillMaxWidth()
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                onClick = { expanded = !expanded },
            )
            .padding(horizontal = 15.dp, vertical = 13.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                group.name,
                color = AppColors.Ink,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (target != null) {
                ScoreText(
                    text = "${creditsNumber(group.earnedCredits)} / ${creditsNumber(target)}",
                    hidden = blurred,
                    color = if (met == true) AppColors.OkInk else AppColors.Ink3,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.sp,
                )
            } else {
                ScoreText(
                    text = creditsNumber(group.earnedCredits),
                    hidden = blurred,
                    color = AppColors.Ink3,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.sp,
                )
                Spacer(Modifier.width(8.dp))
                Box(
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .background(AppColors.PrimarySoft)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = { editing = true },
                        )
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(
                        "设目标",
                        color = AppColors.PrimaryInk,
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
            Text(
                if (expanded) "▾" else "▸",
                color = AppColors.Chevron,
                fontSize = 11.sp,
            )
        }
        Spacer(Modifier.height(9.dp))
        Box(
            Modifier
                .fillMaxWidth()
                .height(3.dp)
                .clip(RoundedCornerShape(2.dp))
                .background(AppColors.Track),
        ) {
            Box(
                Modifier
                    .fillMaxWidth(if (blurred) 0f else fraction)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(2.dp))
                    .background(barColor),
            )
        }
        ReflowSlot(visible = expanded) {
            Column(Modifier.padding(top = 10.dp)) {
                group.courses.forEach { course ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 5.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(
                                course.name,
                                color = AppColors.Ink,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(2.dp))
                            Text(
                                "${course.term} · ${creditsNumber(course.credits)} 学分",
                                color = AppColors.Ink4,
                                fontSize = 10.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        ScoreText(
                            text = course.scoreText,
                            hidden = blurred,
                            color = if (blurred) AppColors.Ink3 else scoreToneColor(scoreTone(course.score), Palettes.current),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            letterSpacing = (-0.3).sp,
                            textAlign = TextAlign.End,
                            modifier = Modifier.width(46.dp),
                        )
                    }
                }
            }
        }
    }
    if (editing) {
        CreditTargetPopup(
            category = group.name,
            earned = group.earnedCredits,
            schoolRequired = group.schoolRequiredCredits,
            currentCustom = customTarget,
            onDismiss = { editing = false },
            onSave = { value ->
                onSetTarget(value)
                editing = false
            },
            onClear = {
                onSetTarget(null)
                editing = false
            },
        )
    }
}

@Composable
private fun CreditTargetPopup(
    category: String,
    earned: Double,
    schoolRequired: Double?,
    currentCustom: Double?,
    onDismiss: () -> Unit,
    onSave: (Double) -> Unit,
    onClear: () -> Unit,
) {
    val popups = LocalPopupController.current
    val objectId = "scores.creditTarget.$category"
    var draft by remember(category) {
        mutableStateOf(currentCustom?.let { creditsNumber(it) } ?: "")
    }
    val request = DialogRequest(
        objectId = objectId,
        title = "设目标 · $category",
        message = "当前已修 ${creditsNumber(earned)} 学分" +
            (schoolRequired?.let { "，学校要求 ${creditsNumber(it)} 学分" } ?: ""),
        confirmLabel = "保存",
        dismissLabel = "取消",
        onConfirm = {
            val text = draft.trim()
            if (text.isEmpty()) {
                onClear()
            } else {
                val parsed = text.toDoubleOrNull()
                if (parsed != null && parsed > 0.0 && parsed.isFinite()) onSave(parsed)
            }
            onDismiss()
        },
        onCancel = onDismiss,
        body = {
            Column {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(AppColors.Raised)
                        .border(1.dp, AppColors.Line, RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 11.dp),
                ) {
                    if (draft.isEmpty()) {
                        Text(
                            "输入目标学分",
                            color = AppColors.Ink5,
                            fontSize = 13.sp,
                        )
                    }
                    BasicTextField(
                        value = draft,
                        onValueChange = { next ->
                            draft = next.filter { it.isDigit() || it == '.' }.take(6)
                        },
                        singleLine = true,
                        textStyle = TextStyle(
                            color = AppColors.Ink,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                        ),
                        cursorBrush = SolidColor(AppColors.Primary),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Spacer(Modifier.height(10.dp))
                Text(
                    "各分类毕业学分要求请对照所在学院的培养方案填写",
                    color = AppColors.Ink4,
                    fontSize = 10.5.sp,
                    lineHeight = 16.sp,
                )
                if (currentCustom != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(
                        "恢复默认",
                        color = AppColors.PrimaryInk,
                        fontSize = 11.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier
                            .clip(RoundedCornerShape(7.dp))
                            .clickable(onClick = {
                                popups.dismiss(objectId)
                                onClear()
                            })
                            .padding(horizontal = 4.dp, vertical = 3.dp),
                    )
                }
            }
        },
    )
    SideEffect { popups.show(request) }
    DisposableEffect(objectId) {
        onDispose { popups.dismiss(objectId) }
    }
}

@Composable
private fun CreditEmptyCard(
    phase: ScoresPhase,
    title: String,
    body: String,
    action: ScoresAction?,
    onAction: (ScoresActionKind) -> Unit,
) {
    EmptyCard(
        phase = phase,
        title = title,
        body = body,
        action = action,
        onAction = onAction,
    )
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
    fraction: Float?,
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
        if (fraction != null && !blurred) {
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
                        maxLines = 2,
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
                    color = if (blurred) AppColors.Ink3 else scoreToneColor(row.tone, Palettes.current),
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
            if (phase == ScoresPhase.LOADING) {
                CircularProgressIndicator(
                    modifier = Modifier.size(24.dp), color = AppColors.Primary, strokeWidth = 2.5.dp,
                )
            } else {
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
        color = AppColors.Ink4,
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
 * Privacy switch masks the displayed value and accessibility text without altering the source.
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
    Text(
        text = maskedScore(text, hidden),
        color = color,
        fontSize = fontSize,
        fontWeight = fontWeight,
        letterSpacing = letterSpacing,
        textAlign = textAlign,
        maxLines = 1,
        modifier = modifier,
    )
}

private fun roundCredits(value: Double): Double = Math.round(value * 100.0) / 100.0

private const val CHART_ICON: String =
    "M4 19h16M7 19v-8M12 19V6M17 19v-5"
