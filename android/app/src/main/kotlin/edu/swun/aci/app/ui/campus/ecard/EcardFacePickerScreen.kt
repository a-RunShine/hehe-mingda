package edu.swun.aci.app.ui.campus.ecard

import android.graphics.Bitmap
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.LineIcons
import edu.swun.aci.app.ui.app.LineSvgIcon
import edu.swun.aci.app.ui.app.cardShadowLayered
import edu.swun.aci.app.ui.app.hehe.pressScale
import edu.swun.aci.campus.ecard.ECARD_CARD_ASPECT
import edu.swun.aci.campus.ecard.ECARD_MAX_CUSTOM_FACES
import edu.swun.aci.campus.ecard.EcardCardFaceSelection
import edu.swun.aci.campus.ecard.EcardFacePreset
import edu.swun.aci.campus.ecard.computeMaxCropOffsetFraction
import kotlinx.coroutines.launch

private val FacePickerNoPadTextStyle = TextStyle(
    platformStyle = PlatformTextStyle(includeFontPadding = false),
)

private const val ICON_CHECK = "M5 13l4 4L19 7"
private const val ICON_CLOSE = "M6 6l12 12M18 6L6 18"
private const val ICON_PLUS = "M12 5v14M5 12h14"

/**
 * 一卡通「选择卡面」页面：
 * - 5 款精选预设（经典民大红 / 暖金晨光 / 青瓷微风 / 暮蓝静夜 / 墨韵极简）
 * - 系统相册选图（`PickVisualMedia`，无多余存储权限）
 * - 内联 `1536 × 969` 双指缩放 + 单指拖动裁切预览
 * - 本机私有目录持久化、最多保留 10 张自定义图、单张删除与恢复默认
 *
 * 返回键由 `AppRoot` 统一托管，本组件不挂载 `BackHandler`。
 */
@Composable
fun EcardFacePickerScreen(
    selectedFace: EcardCardFaceSelection,
    customFaceBitmap: Bitmap?,
    onSelectFace: (EcardCardFaceSelection) -> Unit,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val store = remember(context) { EcardCardFaceStore(context) }
    val scope = rememberCoroutineScope()

    var customFaces by remember { mutableStateOf(store.listCustomFaces()) }
    var customThumbs by remember { mutableStateOf<Map<String, Bitmap>>(emptyMap()) }
    var cropSourceBitmap by remember { mutableStateOf<Bitmap?>(null) }
    var isSavingCrop by remember { mutableStateOf(false) }
    var statusMessage by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(customFaces) {
        val loaded = mutableMapOf<String, Bitmap>()
        customFaces.forEach { name ->
            val existing = customThumbs[name]
            if (existing != null) {
                loaded[name] = existing
            } else {
                store.loadCustomBitmap(name)?.let { loaded[name] = it }
            }
        }
        customThumbs = loaded
    }

    val photoPicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia(),
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        statusMessage = null
        scope.launch {
            val decoded = store.decodePreviewBitmap(uri)
            if (decoded == null) {
                statusMessage = "无法读取该图片，请换一张重试"
            } else {
                cropSourceBitmap = decoded
            }
        }
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(AppColors.Page)
            .statusBarsPadding()
            .navigationBarsPadding(),
    ) {
        FacePickerTopBar(
            title = if (cropSourceBitmap != null) "调整卡面" else "选择卡面",
            onBack = {
                if (cropSourceBitmap != null) {
                    cropSourceBitmap = null
                } else {
                    onBack()
                }
            },
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(1.dp)
                .background(AppColors.Line),
        )

        val pendingCrop = cropSourceBitmap
        if (pendingCrop != null) {
            EcardFaceCropPane(
                source = pendingCrop,
                isSaving = isSavingCrop,
                onCancel = { cropSourceBitmap = null },
                onConfirm = { scale, offsetXFraction, offsetYFraction ->
                    if (isSavingCrop) return@EcardFaceCropPane
                    isSavingCrop = true
                    statusMessage = null
                    scope.launch {
                        val result = store.saveCroppedFace(
                            source = pendingCrop,
                            scale = scale,
                            offsetXFraction = offsetXFraction,
                            offsetYFraction = offsetYFraction,
                        )
                        isSavingCrop = false
                        result.onSuccess { filename ->
                            customFaces = store.listCustomFaces()
                            onSelectFace(EcardCardFaceSelection.Custom(filename))
                            cropSourceBitmap = null
                            statusMessage = "已保存并应用自定义卡面"
                        }.onFailure {
                            statusMessage = "保存失败，请重试"
                        }
                    }
                },
                modifier = Modifier.weight(1f),
            )
        } else {
            LazyColumn(
                modifier = Modifier.weight(1f),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(18.dp),
            ) {
                item(key = "preview") {
                    val previewBitmap = when (selectedFace) {
                        is EcardCardFaceSelection.Custom -> customThumbs[selectedFace.filename] ?: customFaceBitmap
                        is EcardCardFaceSelection.Preset -> null
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        EcardFaceArtwork(
                            selection = selectedFace,
                            customBitmap = previewBitmap,
                            modifier = Modifier
                                .fillMaxWidth()
                                .aspectRatio(ECARD_CARD_ASPECT)
                                .cardShadowLayered(14.dp)
                                .clip(RoundedCornerShape(20.dp)),
                        )
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(28.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = currentFaceLabel(selectedFace),
                                color = AppColors.Ink2,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Medium,
                                style = FacePickerNoPadTextStyle,
                            )
                            if (selectedFace != EcardCardFaceSelection.DEFAULT) {
                                Text(
                                    text = "恢复默认",
                                    color = AppColors.PrimaryInk,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    style = FacePickerNoPadTextStyle,
                                    modifier = Modifier
                                        .clip(RoundedCornerShape(8.dp))
                                        .clickable {
                                            store.saveSelection(EcardCardFaceSelection.DEFAULT)
                                            onSelectFace(EcardCardFaceSelection.DEFAULT)
                                            statusMessage = null
                                        }
                                        .padding(horizontal = 6.dp, vertical = 4.dp),
                                )
                            }
                        }
                        if (!statusMessage.isNullOrBlank()) {
                            Text(
                                text = statusMessage.orEmpty(),
                                color = AppColors.PrimaryInk,
                                fontSize = 12.sp,
                                style = FacePickerNoPadTextStyle,
                            )
                        }
                    }
                }

                item(key = "presets") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "精选预设",
                            color = AppColors.Ink,
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            style = FacePickerNoPadTextStyle,
                        )
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            items(
                                items = EcardFacePreset.entries,
                                key = { it.id },
                            ) { preset ->
                                val isSelected = selectedFace == EcardCardFaceSelection.Preset(preset)
                                PresetFaceTile(
                                    preset = preset,
                                    selected = isSelected,
                                    onClick = {
                                        val next = EcardCardFaceSelection.Preset(preset)
                                        store.saveSelection(next)
                                        onSelectFace(next)
                                        statusMessage = null
                                    },
                                )
                            }
                        }
                    }
                }

                item(key = "custom") {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = "自定义图片",
                                color = AppColors.Ink,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.SemiBold,
                                style = FacePickerNoPadTextStyle,
                            )
                            Text(
                                text = "${customFaces.size}/$ECARD_MAX_CUSTOM_FACES（仅存本机）",
                                color = AppColors.Ink3,
                                fontSize = 11.5.sp,
                                style = FacePickerNoPadTextStyle,
                            )
                        }
                        LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            item(key = "add-custom") {
                                AddCustomFaceTile(
                                    onClick = {
                                        photoPicker.launch(
                                            PickVisualMediaRequest(
                                                ActivityResultContracts.PickVisualMedia.ImageOnly,
                                            ),
                                        )
                                    },
                                )
                            }
                            items(
                                items = customFaces,
                                key = { it },
                            ) { filename ->
                                val isSelected = selectedFace == EcardCardFaceSelection.Custom(filename)
                                CustomFaceTile(
                                    bitmap = customThumbs[filename],
                                    selected = isSelected,
                                    onSelect = {
                                        val next = EcardCardFaceSelection.Custom(filename)
                                        store.saveSelection(next)
                                        onSelectFace(next)
                                        statusMessage = null
                                    },
                                    onDelete = {
                                        val fallback = store.deleteCustomFace(filename)
                                        customFaces = store.listCustomFaces()
                                        onSelectFace(fallback)
                                        statusMessage = "已删除自定义卡面"
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FacePickerTopBar(
    title: String,
    onBack: () -> Unit,
) {
    val backInteraction = remember { MutableInteractionSource() }
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(54.dp)
            .padding(horizontal = 12.dp),
    ) {
        Row(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .clip(RoundedCornerShape(8.dp))
                .pressScale(backInteraction, pressedScale = 0.94f)
                .clickable(
                    interactionSource = backInteraction,
                    indication = null,
                    onClick = onBack,
                )
                .padding(horizontal = 4.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LineSvgIcon(
                pathData = LineIcons.CHEVRON_LEFT,
                color = AppColors.PrimaryInk,
                size = 20.dp,
                strokeWidth = 2.dp,
            )
            Spacer(Modifier.width(2.dp))
            Text(
                text = "一卡通",
                color = AppColors.PrimaryInk,
                fontSize = 15.sp,
                style = FacePickerNoPadTextStyle,
            )
        }
        Text(
            text = title,
            color = AppColors.Ink,
            fontSize = 16.sp,
            fontWeight = FontWeight.SemiBold,
            style = FacePickerNoPadTextStyle,
            modifier = Modifier.align(Alignment.Center),
        )
        Spacer(
            modifier = Modifier
                .align(Alignment.CenterEnd)
                .size(34.dp),
        )
    }
}

@Composable
private fun PresetFaceTile(
    preset: EcardFacePreset,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val borderColor = if (selected) AppColors.Primary else AppColors.CardLine
    val borderWidth = if (selected) 2.dp else 1.dp
    Column(
        modifier = Modifier
            .width(126.dp)
            .pressScale(interaction, pressedScale = 0.96f)
            .clickable(
                interactionSource = interaction,
                indication = ripple(color = AppColors.PressRipple),
                onClick = onClick,
            ),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(ECARD_CARD_ASPECT)
                .clip(RoundedCornerShape(12.dp))
                .border(borderWidth, borderColor, RoundedCornerShape(12.dp)),
        ) {
            EcardFaceArtwork(
                selection = EcardCardFaceSelection.Preset(preset),
                customBitmap = null,
                modifier = Modifier.fillMaxSize(),
            )
            if (selected) {
                SelectedBadge(
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(6.dp),
                )
            }
        }
        Text(
            text = preset.title,
            color = if (selected) AppColors.PrimaryInk else AppColors.Ink2,
            fontSize = 12.5.sp,
            lineHeight = 16.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = FacePickerNoPadTextStyle,
            modifier = Modifier.height(16.dp),
        )
    }
}

@Composable
private fun AddCustomFaceTile(onClick: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    Column(
        modifier = Modifier
            .width(126.dp)
            .pressScale(interaction, pressedScale = 0.96f)
            .clickable(
                interactionSource = interaction,
                indication = ripple(color = AppColors.PressRipple),
                onClick = onClick,
            ),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(ECARD_CARD_ASPECT)
                .clip(RoundedCornerShape(12.dp))
                .background(AppColors.Card)
                .border(1.dp, AppColors.CardLine, RoundedCornerShape(12.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                LineSvgIcon(
                    pathData = ICON_PLUS,
                    color = AppColors.PrimaryInk,
                    size = 20.dp,
                    strokeWidth = 2.dp,
                )
                Text(
                    text = "从相册选图",
                    color = AppColors.PrimaryInk,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    style = FacePickerNoPadTextStyle,
                )
            }
        }
        Text(
            text = "新增卡面",
            color = AppColors.Ink3,
            fontSize = 12.5.sp,
            lineHeight = 16.sp,
            style = FacePickerNoPadTextStyle,
            modifier = Modifier.height(16.dp),
        )
    }
}

@Composable
private fun CustomFaceTile(
    bitmap: Bitmap?,
    selected: Boolean,
    onSelect: () -> Unit,
    onDelete: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    val borderColor = if (selected) AppColors.Primary else AppColors.CardLine
    val borderWidth = if (selected) 2.dp else 1.dp
    Column(
        modifier = Modifier.width(126.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(ECARD_CARD_ASPECT)
                .clip(RoundedCornerShape(12.dp))
                .background(AppColors.Card)
                .border(borderWidth, borderColor, RoundedCornerShape(12.dp))
                .pressScale(interaction, pressedScale = 0.96f)
                .clickable(
                    interactionSource = interaction,
                    indication = ripple(color = AppColors.PressRipple),
                    onClick = onSelect,
                ),
        ) {
            if (bitmap != null) {
                Image(
                    bitmap = bitmap.asImageBitmap(),
                    contentDescription = "自定义卡面",
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                )
            }
            Box(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(5.dp)
                    .size(20.dp)
                    .clip(CircleShape)
                    .background(AppColors.Card.copy(alpha = 0.88f))
                    .clickable(onClick = onDelete),
                contentAlignment = Alignment.Center,
            ) {
                LineSvgIcon(
                    pathData = ICON_CLOSE,
                    color = AppColors.Ink,
                    size = 11.dp,
                    strokeWidth = 2.dp,
                )
            }
            if (selected) {
                SelectedBadge(
                    modifier = Modifier
                        .align(Alignment.BottomEnd)
                        .padding(5.dp),
                )
            }
        }
        Text(
            text = if (selected) "当前使用" else "自定义",
            color = if (selected) AppColors.PrimaryInk else AppColors.Ink3,
            fontSize = 12.5.sp,
            lineHeight = 16.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
            style = FacePickerNoPadTextStyle,
            modifier = Modifier.height(16.dp),
        )
    }
}

@Composable
private fun SelectedBadge(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(18.dp)
            .clip(CircleShape)
            .background(AppColors.Primary),
        contentAlignment = Alignment.Center,
    ) {
        LineSvgIcon(
            pathData = ICON_CHECK,
            color = AppColors.Card,
            size = 11.dp,
            strokeWidth = 2.4.dp,
        )
    }
}

@Composable
private fun EcardFaceCropPane(
    source: Bitmap,
    isSaving: Boolean,
    onCancel: () -> Unit,
    onConfirm: (scale: Float, offsetXFraction: Float, offsetYFraction: Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    var scale by remember(source) { mutableFloatStateOf(1f) }
    var offsetX by remember(source) { mutableFloatStateOf(0f) }
    var offsetY by remember(source) { mutableFloatStateOf(0f) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    var frameSize by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current

    val scrimColor = AppColors.Ink.copy(alpha = 0.56f)
    val frameStrokeColor = AppColors.Card.copy(alpha = 0.92f)
    val isAdjusted = scale > 1.005f || kotlin.math.abs(offsetX) > 0.5f || kotlin.math.abs(offsetY) > 0.5f

    val resetTransform = {
        scale = 1f
        offsetX = 0f
        offsetY = 0f
    }

    val srcAspect = source.width.toFloat() / source.height.toFloat().coerceAtLeast(1f)
    val baseImageW = if (frameSize.width > 0 && frameSize.height > 0) {
        if (srcAspect >= ECARD_CARD_ASPECT) {
            frameSize.height * srcAspect
        } else {
            frameSize.width.toFloat()
        }
    } else {
        0f
    }
    val baseImageH = if (frameSize.width > 0 && frameSize.height > 0) {
        if (srcAspect >= ECARD_CARD_ASPECT) {
            frameSize.height.toFloat()
        } else {
            frameSize.width / srcAspect
        }
    } else {
        0f
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .background(AppColors.Page),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        // 顶部提示与重置按钮
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = "双指缩放、单指拖动，双击复原",
                color = AppColors.Ink3,
                fontSize = 13.sp,
                style = FacePickerNoPadTextStyle,
            )
            Text(
                text = "重置位置",
                color = if (isAdjusted) AppColors.PrimaryInk else AppColors.Ink4,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.Medium,
                style = FacePickerNoPadTextStyle,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(enabled = isAdjusted && !isSaving, onClick = resetTransform)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }

        // 沉浸式大画布：整片区域作为手势热区，框外余量通过半透明遮罩可见
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .background(AppColors.Ink)
                .clipToBounds()
                .onSizeChanged { canvasSize = it }
                .pointerInput(source) {
                    detectTapGestures(
                        onDoubleTap = { resetTransform() },
                    )
                }
                .pointerInput(source) {
                    detectTransformGestures { centroid, pan, zoom, _ ->
                        val oldScale = scale
                        val newScale = (oldScale * zoom).coerceIn(1f, 5f)
                        val zoomFactor = if (oldScale > 0f) newScale / oldScale else 1f
                        val centerX = canvasSize.width / 2f
                        val centerY = canvasSize.height / 2f

                        val adjustedX = (offsetX - (centroid.x - centerX)) * zoomFactor + (centroid.x - centerX) + pan.x
                        val adjustedY = (offsetY - (centroid.y - centerY)) * zoomFactor + (centroid.y - centerY) + pan.y

                        val (maxFracX, maxFracY) = computeMaxCropOffsetFraction(
                            srcWidth = source.width,
                            srcHeight = source.height,
                            scale = newScale,
                            targetAspect = ECARD_CARD_ASPECT,
                        )
                        val maxOffsetX = frameSize.width * maxFracX
                        val maxOffsetY = frameSize.height * maxFracY

                        scale = newScale
                        offsetX = adjustedX.coerceIn(-maxOffsetX, maxOffsetX)
                        offsetY = adjustedY.coerceIn(-maxOffsetY, maxOffsetY)
                    }
                },
            contentAlignment = Alignment.Center,
        ) {
            // 完整源图（不提前裁死在卡片小框内）
            if (baseImageW > 0f && baseImageH > 0f) {
                val baseWdp = with(density) { baseImageW.toDp() }
                val baseHdp = with(density) { baseImageH.toDp() }
                Image(
                    bitmap = source.asImageBitmap(),
                    contentDescription = "卡面裁切预览",
                    contentScale = ContentScale.FillBounds,
                    modifier = Modifier
                        .requiredSize(width = baseWdp, height = baseHdp)
                        .graphicsLayer {
                            scaleX = scale
                            scaleY = scale
                            translationX = offsetX
                            translationY = offsetY
                        },
                )
            }

            // 居中取景框尺寸测量锚点
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .aspectRatio(ECARD_CARD_ASPECT)
                    .onSizeChanged { frameSize = it },
            )

            // 半透明暗色遮罩 + 镂空 1536 × 969 圆角取景框 + 细描边
            Canvas(
                modifier = Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        compositingStrategy = CompositingStrategy.Offscreen
                    },
            ) {
                drawRect(color = scrimColor)
                if (frameSize.width > 0 && frameSize.height > 0) {
                    val left = (size.width - frameSize.width) / 2f
                    val top = (size.height - frameSize.height) / 2f
                    val radiusPx = 20.dp.toPx()
                    val strokePx = 1.5.dp.toPx()
                    drawRoundRect(
                        color = scrimColor,
                        topLeft = Offset(left, top),
                        size = Size(frameSize.width.toFloat(), frameSize.height.toFloat()),
                        cornerRadius = CornerRadius(radiusPx, radiusPx),
                        blendMode = BlendMode.Clear,
                    )
                    drawRoundRect(
                        color = frameStrokeColor,
                        topLeft = Offset(left, top),
                        size = Size(frameSize.width.toFloat(), frameSize.height.toFloat()),
                        cornerRadius = CornerRadius(radiusPx, radiusPx),
                        style = Stroke(width = strokePx),
                    )
                }
            }
        }

        // 底部操作栏
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 16.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(AppColors.Card)
                    .border(1.dp, AppColors.CardLine, RoundedCornerShape(14.dp))
                    .clickable(enabled = !isSaving, onClick = onCancel),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    text = "取消",
                    color = AppColors.Ink2,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.Medium,
                    style = FacePickerNoPadTextStyle,
                )
            }
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(46.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .background(AppColors.Primary)
                    .clickable(
                        enabled = !isSaving,
                        onClick = {
                            val normX = if (frameSize.width > 0) offsetX / frameSize.width.toFloat() else 0f
                            val normY = if (frameSize.height > 0) offsetY / frameSize.height.toFloat() else 0f
                            onConfirm(scale, normX, normY)
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                if (isSaving) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        color = AppColors.Card,
                        strokeWidth = 2.dp,
                    )
                } else {
                    Text(
                        text = "使用此卡面",
                        color = AppColors.Card,
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        style = FacePickerNoPadTextStyle,
                    )
                }
            }
        }
    }
}

private fun currentFaceLabel(selection: EcardCardFaceSelection): String = when (selection) {
    is EcardCardFaceSelection.Preset -> "当前：${selection.preset.title}"
    is EcardCardFaceSelection.Custom -> "当前：自定义卡面"
}
