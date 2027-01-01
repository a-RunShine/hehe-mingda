package edu.swun.aci.app.ui.app

import android.app.Activity
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import edu.swun.aci.app.AppIdentity
import edu.swun.aci.app.ui.app.motion.rememberSystemReducedMotion
import edu.swun.aci.app.ui.app.popup.PopupEntry
import edu.swun.aci.app.ui.app.popup.PopupMotionInput
import edu.swun.aci.app.ui.app.popup.PopupMotionPolicy
import edu.swun.aci.app.ui.app.popup.PopupVariant
import edu.swun.aci.app.ui.app.popup.toComposeEasing
import edu.swun.aci.app.widget.WidgetForm
import edu.swun.aci.app.widget.WidgetInventory
import kotlinx.coroutines.delay

/**
 * 「我的 · 桌面小组件」弹层与全屏预览（0.2.1 原型）。
 *
 * 弹层按「签到 / 课表」分两节，行里只写「小 / 大」；点整行看桌面原比例预览，
 * 右侧「添加」直达。加过的形态由 [WidgetInventory] 按 provider 记住，重开也准。
 *
 * 「请求成功先算已添加」这条乐观规则在 [WidgetInventory.withPending]，临时值由主壳持有；
 * 这一层只负责画与两个纯界面状态（当前预览哪一个、退出动画期间画哪一个）。
 */
@Composable
fun MeWidgetSheet(
    open: Boolean,
    inventory: WidgetInventory,
    /** 当前预览的形态；由根部持有，返回键也统一由根部处理（弹窗返回键纪律）。 */
    previewing: WidgetForm?,
    onPreviewChange: (WidgetForm?) -> Unit,
    onPin: (WidgetForm) -> Boolean,
    onDismiss: () -> Unit,
) {
    val model = remember(inventory) { WidgetSheetProjector.project(inventory) }
    // The hoisted selection always wins; retain only the last drawn form for exit.
    var lastShown by remember { mutableStateOf(previewing) }
    val displayedForm = previewing ?: lastShown
    SideEffect { if (previewing != null) lastShown = previewing }
    val sheetActive = open && previewing == null
    val reducedMotion = rememberSystemReducedMotion()
    val motion = PopupMotionPolicy.resolve(PopupMotionInput(
        variant = PopupVariant.BOTTOM_SHEET,
        entry = PopupEntry.PROGRAMMATIC,
        reducedMotion = reducedMotion,
    ))
    val easing = motion.easing?.toComposeEasing() ?: LinearEasing
    val sheetMotion = rememberWidgetModalMotion(open, reducedMotion, motion.enterDurationMs,
        motion.exitDurationMs, easing)
    val previewMotion = rememberWidgetModalMotion(previewing != null, reducedMotion,
        motion.enterDurationMs, motion.exitDurationMs, easing)

    Box(Modifier.fillMaxSize()) {
        if (sheetMotion.drawn) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer { alpha = sheetMotion.fraction() }
                    .background(AppColors.Scrim)
                    .widgetAction(sheetActive, onClick = onDismiss)
                    .clearAndSetSemantics { },
            )
        }

        BoxWithConstraints(Modifier.fillMaxSize()) {
            val sheetMax = maxHeight * 0.86f
            if (sheetMotion.drawn) {
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .heightIn(max = sheetMax)
                        .graphicsLayer { translationY = size.height * (1f - sheetMotion.fraction()) }
                        .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                        .background(AppColors.Card)
                        // 吃掉落在弹层本体上的点击：遮罩是全屏可点的，不拦就会把「点内容」也当成「点遮罩」。
                        .widgetPointerShield(sheetActive)
                        .then(if (sheetActive) Modifier else Modifier.clearAndSetSemantics { }),
                ) {
                    Box(
                        Modifier
                            .padding(top = 8.dp)
                            .align(Alignment.CenterHorizontally)
                            .size(width = 38.dp, height = 4.dp)
                            .clip(RoundedCornerShape(2.dp))
                            .background(AppColors.Line),
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = 14.dp),
                        verticalAlignment = Alignment.Top,
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("桌面小组件", color = AppColors.Ink, fontSize = 19.sp, fontWeight = FontWeight(650))
                            model.countLine?.let { line ->
                                Spacer(Modifier.height(5.dp))
                                Text(line, color = AppColors.Ink3, fontSize = 12.sp)
                            }
                        }
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(AppColors.IconChip)
                                .widgetAction(sheetActive, onClick = onDismiss),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("×", color = AppColors.Ink3, fontSize = 18.sp)
                        }
                    }
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState(), enabled = sheetActive)
                            .padding(start = 20.dp, end = 20.dp, top = 4.dp),
                    ) {
                        model.groups.forEach { group ->
                            Text(
                                group.title,
                                color = AppColors.Ink4,
                                fontSize = 11.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                letterSpacing = 0.46.sp,
                                modifier = Modifier.padding(top = 12.dp, bottom = 2.dp),
                            )
                            group.rows.forEachIndexed { index, row ->
                                WidgetSheetRow(
                                    row = row,
                                    divider = index > 0,
                                    canPin = inventory.pinSupported,
                                    active = sheetActive,
                                    onPreview = { onPreviewChange(row.form) },
                                    onAdd = { onPin(row.form) },
                                )
                            }
                        }
                        Spacer(Modifier.height(14.dp))
                        ManualPathNote()
                        Spacer(Modifier.height(20.dp))
                    }
                    Spacer(Modifier.navigationBarsPadding().height(8.dp))
                }
            }
        }

        if (previewMotion.drawn) {
            displayedForm?.let { form ->
                Box(Modifier.fillMaxSize().graphicsLayer {
                    val progress = previewMotion.fraction()
                    alpha = progress
                    scaleX = 0.96f + 0.04f * progress
                    scaleY = scaleX
                }) {
                    WidgetPreviewLayer(
                        form = form,
                        added = inventory.placedOf(form) > 0,
                        canPin = inventory.pinSupported,
                        active = previewing == form,
                        onAdd = { onPin(form) },
                        onClose = { onPreviewChange(null) },
                    )
                }
            }
        }
    }
}

private class WidgetModalMotion(val drawn: Boolean, val fraction: () -> Float)

/**
 * Keep the displayed position when reversing an in-flight transition. System
 * reduced motion is a direct target, not a request to finish an old transition.
 * On restore, synchronize the backing animation before using it again.
 */
@Composable
private fun rememberWidgetModalMotion(
    visible: Boolean,
    reducedMotion: Boolean,
    enterMs: Int,
    exitMs: Int,
    easing: Easing,
): WidgetModalMotion {
    val target = if (visible) 1f else 0f
    val progress = remember { Animatable(target) }
    var synchronizing by remember { mutableStateOf(reducedMotion) }
    val direct = reducedMotion || synchronizing
    SideEffect { if (reducedMotion) synchronizing = true }
    LaunchedEffect(visible, reducedMotion) {
        if (direct) {
            progress.snapTo(target)
            if (!reducedMotion) synchronizing = false
        } else {
            progress.animateTo(target, tween(if (visible) enterMs else exitMs, easing = easing))
        }
    }
    // Phase reads in graphicsLayer do not recompose the content on every frame.
    val departing by remember(progress) { derivedStateOf { progress.value > 0f } }
    return WidgetModalMotion(visible || (!direct && departing)) {
        if (direct) target else progress.value
    }
}

@Composable
private fun WidgetSheetRow(
    row: WidgetRow,
    divider: Boolean,
    canPin: Boolean,
    active: Boolean,
    onPreview: () -> Unit,
    onAdd: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        if (divider) {
            Box(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .widgetAction(active, onClick = onPreview)
                // 读屏名称用全名；下面那个「小 / 大」只是视觉上的简写。
                .semantics { contentDescription = row.fullName }
                .padding(vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(Modifier.width(112.dp).height(80.dp), contentAlignment = Alignment.CenterStart) {
                WidgetThumb(row.form)
            }
            Spacer(Modifier.width(14.dp))
            Text(
                row.name,
                color = AppColors.Ink,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).clearAndSetSemantics { },
            )
            if (canPin) {
                Text(
                    if (row.added) "已添加" else "添加",
                    color = if (row.added) AppColors.Ink4 else AppColors.NavActive,
                    fontSize = 13.5.sp,
                    fontWeight = if (row.added) FontWeight.Normal else FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .widgetAction(active, enabled = !row.added, onClick = onAdd)
                        .padding(horizontal = 2.dp, vertical = 7.dp),
                )
            }
        }
    }
}

/** Departing visuals keep drawing but no longer own pointer hit targets. */
@Composable
private fun Modifier.widgetAction(active: Boolean, enabled: Boolean = true, onClick: () -> Unit): Modifier =
    if (!active) this else clickable(
        interactionSource = remember { MutableInteractionSource() },
        indication = null,
        enabled = enabled,
        onClick = onClick,
    )

private fun Modifier.widgetPointerShield(active: Boolean): Modifier =
    if (!active) this else pointerInput(Unit) { detectTapGestures { } }

/** 组件本体直接放行里：它在系统里自带圆角，这里只补一层投影。 */
@Composable
private fun WidgetThumb(form: WidgetForm) {
    val aspect = if (form.large) 2f else 1f
    val width = minOf(112.dp, 80.dp * aspect)
    val height = width / aspect
    Image(
        painter = painterResource(form.previewRes),
        contentDescription = null,
        contentScale = ContentScale.Fit,
        modifier = Modifier
            .size(width, height)
            .shadow(elevation = 5.dp, shape = RoundedCornerShape(10.dp), clip = false),
    )
}

/**
 * 全屏预览：深色桌面底 + 4 列网格，组件按它在桌面上的真实占位落位。
 * 2×2 占两列两行，4×2 占满四列。
 */
@Composable
private fun WidgetPreviewLayer(
    form: WidgetForm,
    added: Boolean,
    canPin: Boolean,
    active: Boolean,
    onAdd: () -> Boolean,
    onClose: () -> Unit,
) {
    // 深色预览期间把状态栏图标转成浅色，退出时还原。
    val view = LocalView.current
    DisposableEffect(Unit) {
        val window = (view.context as? Activity)?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        val previous = controller?.isAppearanceLightStatusBars
        controller?.isAppearanceLightStatusBars = false
        onDispose {
            if (previous != null) controller?.isAppearanceLightStatusBars = previous
        }
    }

    // A reopen is a new preview session, even if the exit animation still draws
    // the same form. The old successful add's feedback timer cannot close it.
    var requested by remember(form, active) { mutableStateOf(false) }
    val latestClose by rememberUpdatedState(onClose)
    LaunchedEffect(form, active, requested) {
        if (active && requested) {
            // 先让用户看见「已添加」，再把大图收回列表。
            delay(420)
            latestClose()
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val background = remember(constraints.maxWidth) {
            Brush.radialGradient(
                colors = listOf(
                    AppColors.PreviewBackdropTop,
                    AppColors.PreviewBackdropMid,
                    AppColors.PreviewBackdropBottom,
                ),
                center = Offset(constraints.maxWidth * 0.5f, 0f),
                radius = constraints.maxWidth * 1.2f,
            )
        }
        Box(
            Modifier
                .fillMaxSize()
                .background(background)
                // 预览层自己吃掉落在顶栏 / 底部说明上的点击：否则会穿透到下层遮罩，把弹层一并关掉。
                .widgetPointerShield(active)
                .then(if (active) Modifier else Modifier.clearAndSetSemantics { }),
        ) {
            Column(Modifier.fillMaxSize()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(start = 18.dp, end = 18.dp, top = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        modifier = Modifier
                            .width(74.dp)
                            .clip(CircleShape)
                            .background(AppColors.PreviewChip)
                            .widgetAction(active, onClick = onClose)
                            .padding(vertical = 8.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            LineSvgIcon(
                                pathData = LineIcons.CHEVRON_LEFT,
                                color = AppColors.PreviewInk,
                                size = 13.dp,
                                strokeWidth = 2.dp,
                            )
                            Spacer(Modifier.width(2.dp))
                            Text("返回", color = AppColors.PreviewInk, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        }
                    }
                    Text(
                        form.fullName,
                        color = AppColors.PreviewInk,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.weight(1f),
                    )
                    Spacer(Modifier.width(74.dp))
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        // 只有点这块空白才回列表；顶栏与底部说明不响应。
                        .widgetAction(active, onClick = onClose),
                    contentAlignment = Alignment.Center,
                ) {
                    // 点组件本身不关预览。
                    Box(Modifier.widgetPointerShield(active)) {
                        DesktopGridPreview(form)
                    }
                }

                Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp)) {
                    if (canPin) {
                        val shape = RoundedCornerShape(16.dp)
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(50.dp)
                                .clip(shape)
                                .background(if (added) AppColors.PreviewCtaAddedBg else AppColors.PreviewInk)
                                .widgetAction(active, enabled = !added && !requested) {
                                    if (onAdd()) requested = true
                                },
                            contentAlignment = Alignment.Center,
                        ) {
                            Text(
                                if (added) "已添加" else "添加到桌面",
                                color = if (added) AppColors.PreviewInkMuted else AppColors.PreviewCtaInk,
                                fontSize = 15.sp,
                                fontWeight = FontWeight(650),
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(
                            "添加后可以拖动、缩放，和别的组件摆在一起。",
                            color = AppColors.PreviewInkFaint,
                            fontSize = 11.5.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else {
                        Text(
                            "这台设备需要长按桌面空白处手动添加。",
                            color = AppColors.PreviewInkMuted,
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    Spacer(Modifier.navigationBarsPadding().height(22.dp))
                }
            }
        }
    }
}

@Composable
private fun DesktopGridPreview(form: WidgetForm) {
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val gap = 12.dp
        val gridWidth: Dp = minOf(maxWidth * 0.88f, 360.dp)
        val cell = (gridWidth - gap * 3) / 4
        val gridHeight = cell * 3 + gap * 2
        Box(Modifier.size(gridWidth, gridHeight)) {
            for (row in 0..2) {
                for (col in 0..3) {
                    Box(
                        Modifier
                            .offset(x = (cell + gap) * col, y = (cell + gap) * row)
                            .size(cell)
                            .clip(RoundedCornerShape(18.dp))
                            .background(AppColors.PreviewTile),
                    )
                }
            }
            val spanWidth = if (form.large) cell * 4 + gap * 3 else cell * 2 + gap
            val spanHeight = cell * 2 + gap
            val spanX = if (form.large) 0.dp else cell + gap
            Image(
                painter = painterResource(form.previewRes),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier
                    .offset(x = spanX)
                    .size(spanWidth, spanHeight),
            )
        }
    }
}

/** 不支持直接固定时这是唯一出口；支持时也留作兜底。 */
@Composable
private fun ManualPathNote() {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(AppColors.Cell)
            .padding(12.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        Text(
            "添加不了？长按桌面空白处 → 小组件 → ${AppIdentity.DISPLAY_NAME}。",
            color = AppColors.Ink3,
            fontSize = 11.5.sp,
            lineHeight = 19.sp,
        )
    }
}
