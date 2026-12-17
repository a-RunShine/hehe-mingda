package edu.swun.aci.app.ui.app

import android.app.Activity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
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
    // 退出动画期间还要有内容可画：打开时同步记住，不留一帧空白。
    var lastShown by remember { mutableStateOf<WidgetForm?>(null) }

    fun openPreview(form: WidgetForm) {
        lastShown = form
        onPreviewChange(form)
    }

    Box(Modifier.fillMaxSize()) {
        AnimatedVisibility(
            visible = open,
            enter = fadeIn(tween(220)),
            exit = fadeOut(tween(180)),
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .background(AppColors.Scrim)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onDismiss,
                    ),
            )
        }

        BoxWithConstraints(Modifier.fillMaxSize()) {
            val sheetMax = maxHeight * 0.86f
            AnimatedVisibility(
                visible = open,
                enter = slideInVertically(tween(280)) { it },
                exit = slideOutVertically(tween(220)) { it },
                modifier = Modifier.align(Alignment.BottomCenter),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = sheetMax)
                        .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                        .background(AppColors.Card)
                        // 吃掉落在弹层本体上的点击：遮罩是全屏可点的，不拦就会把「点内容」也当成「点遮罩」。
                        .pointerInput(Unit) { detectTapGestures { } },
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
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = onDismiss,
                                ),
                            contentAlignment = Alignment.Center,
                        ) {
                            Text("×", color = AppColors.Ink3, fontSize = 18.sp)
                        }
                    }
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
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
                                    onPreview = { openPreview(row.form) },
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

        AnimatedVisibility(
            visible = previewing != null,
            enter = fadeIn(tween(180)) + scaleIn(tween(200), initialScale = 0.96f),
            exit = fadeOut(tween(150)),
        ) {
            lastShown?.let { form ->
                WidgetPreviewLayer(
                    form = form,
                    added = inventory.placedOf(form) > 0,
                    canPin = inventory.pinSupported,
                    onAdd = { onPin(form) },
                    onClose = { onPreviewChange(null) },
                )
            }
        }
    }
}

@Composable
private fun WidgetSheetRow(
    row: WidgetRow,
    divider: Boolean,
    canPin: Boolean,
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
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = onPreview,
                )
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
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            enabled = !row.added,
                            onClick = onAdd,
                        )
                        .padding(horizontal = 2.dp, vertical = 7.dp),
                )
            }
        }
    }
}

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

    var requested by remember(form) { mutableStateOf(false) }
    LaunchedEffect(requested) {
        if (requested) {
            // 先让用户看见「已添加」，再把大图收回列表。
            delay(420)
            onClose()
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
                .clickable(
                    interactionSource = remember { MutableInteractionSource() },
                    indication = null,
                    onClick = { },
                ),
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
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                                onClick = onClose,
                            )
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
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                            onClick = onClose,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    // 点组件本身不关预览。
                    Box(Modifier.pointerInput(Unit) { detectTapGestures { } }) {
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
                                .clickable(
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    enabled = !added,
                                    onClick = {
                                        if (onAdd()) requested = true
                                    },
                                ),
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
