package edu.swun.aci.app.ui.app

import android.graphics.BitmapFactory
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.popup.BottomSheetRequest
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.app.ui.app.popup.PopupEntry
import edu.swun.aci.app.ui.app.popup.PopupTrigger
import edu.swun.aci.app.ui.mapPickerCopy
import edu.swun.aci.signer.BuildingRegistry
import edu.swun.aci.signer.CampusMap
import edu.swun.aci.signer.CampusMapPoint
import edu.swun.aci.signer.MapViewport
import edu.swun.aci.signer.SignCoordinates
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 校园地图选点（#129：统一视口投影 + 楼栋标签选点）。
 *
 * 与旧 `CampusMapPickerDialog` 的三点区别，全部来自评审 R2 / R3 的整改：
 *
 * 1. **只有一个变换**：底图 dst、22 个楼栋标牌、选中气泡、平移边界、手势反算**全部**
 *    由 [MapViewport] 派生。旧版底图按「未缩放原点」画、圆点按「origin * scale」画，
 *    两套公式只在 scale == 1 时重合，一缩放就分离（1080×2400 / 1.8 倍偏 42.5 个百分点 ≈ 445 m）。
 * 2. **坐标只来自楼栋标签**：图上任意位置不再产生坐标。点空白处等于让用户猜一栋楼，
 *    而猜错楼就是签错位置；楼栋标签是显式指定，语义清楚。
 * 3. **底图缺失即全禁**：`image == null` 时 22 个 chip 全禁用、手势全关、确认按钮禁用，
 *    并显示明确失败提示（保留并强化 #113 `37545a0` 的保证）。未选中楼栋时确认同样禁用。
 *
 * 选点结果一律经 [CampusMap.coordsOf] 原样吐出地图原始坐标，已经是可提交给教务的 WGS-84，
 * 与内置楼栋同一基准面（#183 / #188）。
 *
 * #237 起不再自己开全屏 `Dialog`：本函数只组装 [BottomSheetRequest]，遮罩、滑入滑出、
 * 顶部圆角、拖拽把手、×、返回键、焦点回归都由根部 [edu.swun.aci.app.ui.app.popup.PopupHost]
 * 统一负责。地图要按自己的视图框绘制，所以请求带 `contentFillsHeight = true`：
 * 内容区拿到有界高度并铺满，不进入宿主的滚动容器，拖拽 / 缩放手势也不会被滚动层截走。
 */
private val MAP_EASE = CubicBezierEasing(0.65f, 0f, 0.35f, 1f)

/** 地图弹层的对象标识前缀；同一间教室复用同一个对象，排队时原地更新。 */
private const val MAP_PICKER_OBJECT_PREFIX = "map-picker:"

/** 同一间教室的地图请求对象标识稳定，换一间教室则是另一个对象（不会互相覆盖）。 */
internal fun mapPickerObjectId(roomName: String): String = MAP_PICKER_OBJECT_PREFIX + roomName

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CampusMapSheet(
    roomName: String,
    initial: SignCoordinates?,
    onDismiss: () -> Unit,
    onConfirm: (SignCoordinates) -> Unit,
    /** 关闭后焦点回到触发它的控件；从另一个弹窗链式打开时为空。 */
    triggerFocus: FocusRequester? = null,
    /** 打开手动输入坐标弹层（#345）。 */
    onManualInput: (() -> Unit)? = null,
    /** 按楼栋名解析提交坐标（#347：用户覆盖 > 内置默认，绝不直接读 buildings.js 原始点）。 */
    resolveBuildingSubmitCoords: (String) -> SignCoordinates? = { BuildingRegistry.match(it)?.coords() },
    /** 点确认后进入手动输入弹层，携带选中的楼栋名（#347）。 */
    onConfirmBuildingForInput: ((buildingName: String?) -> Unit)? = null,
) {
    val popups = LocalPopupController.current
    val copy = remember(roomName) { mapPickerCopy(roomName) }
    val context = LocalContext.current
    // 原图 5344×4080，全解码要 ~87MB：手机上必被 LMK 杀，按最长边降到 ~4800。
    val bitmap = remember {
        runCatching {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.assets.open("campus-map.jpg").use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (bounds.outWidth / sample > 4800) sample *= 2
            val options = BitmapFactory.Options().apply { inSampleSize = sample }
            context.assets.open("campus-map.jpg").use { BitmapFactory.decodeStream(it, null, options) }
        }.getOrNull()
    }
    val image = remember(bitmap) { bitmap?.asImageBitmap() }

    val markers: List<CampusMapPoint> = remember { CampusMap.points }

    // 打开时先按教室前缀认一次楼（BX-310 -> 博学楼）；认不出就停在默认视角，不替用户猜。
    val matched = remember(roomName) { BuildingRegistry.match(roomName) }
    // 旧版本落盘的是「标注点纠偏一次」的值。先还原成地图原始点再取景，
    // 确认时写回的也是还原后的坐标，不会把旧纠偏值当成新基准继续传下去。
    val storedView = remember(initial) {
        initial?.let { CampusMap.restoreStoredPick(it) }
    }
    val startPercent = remember(storedView, matched) {
        storedView?.let { CampusMap.mapPercentOf(it.latitude, it.longitude) }
            ?: matched?.let { CampusMap.mapPercentOf(it.submitLatitude, it.submitLongitude) }
    }
    var selectedName by remember {
        mutableStateOf(
            storedView?.let { c -> CampusMap.nearestBuilding(c, 400.0)?.first?.name } ?: matched?.name,
        )
    }
    var picked by remember {
        mutableStateOf(MapSheetGuard.initialPick(image != null, storedView ?: matched?.coords()))
    }
    var labelVisible by remember { mutableStateOf(initial != null || matched != null) }

    val scope = rememberCoroutineScope()
    val gestureGate = remember { Mutex() }
    // 视角状态只有两个数：图上的百分比中心 + 缩放。与像素框解耦，
    // 旋转屏幕、改弹层高度都不会让选中的楼跳走。
    val centerX = remember { Animatable(startPercent?.first?.toFloat() ?: 74.865f) }
    val centerY = remember { Animatable(startPercent?.second?.toFloat() ?: 47.065f) }
    val zoom = remember {
        Animatable(
            (if (startPercent != null) {
                MapViewport.PROTOTYPE_ZOOM_MAX
            } else {
                MapViewport.PROTOTYPE_ZOOM_MIN
            }).toFloat(),
        )
    }

    fun selectBuilding(point: CampusMapPoint, animate: Boolean) {
        selectedName = point.name
        // #347：不再直接落盘 buildings.js 原始点，仅按当前提交点（覆盖 > 内置默认）预填展示。
        picked = resolveBuildingSubmitCoords(point.name)
        labelVisible = false
        val target = MapViewport.PROTOTYPE_ZOOM_MAX.toFloat()
        if (!animate) {
            scope.launch {
                zoom.snapTo(MapViewport.PROTOTYPE_ZOOM_MIN.toFloat())
                centerX.snapTo(point.xPercent.toFloat())
                centerY.snapTo(point.yPercent.toFloat())
                zoom.snapTo(target)
                labelVisible = true
            }
            return
        }
        scope.launch {
            // 原型 selectBuilding：先 360ms 缩到最远，再 820ms 平移 + 放大到该栋，最后气泡弹入。
            zoom.animateTo(MapViewport.PROTOTYPE_ZOOM_MIN.toFloat(), tween(360, easing = MAP_EASE))
            launch { centerX.animateTo(point.xPercent.toFloat(), tween(820, easing = MAP_EASE)) }
            launch { centerY.animateTo(point.yPercent.toFloat(), tween(820, easing = MAP_EASE)) }
            zoom.animateTo(target, tween(820, easing = MAP_EASE))
            labelVisible = true
        }
    }

    // 内容槽要在构造 request 的同时引用它（返回键 / 拖动关闭都交给同一个受控入口），
    // 所以先声明再赋值；lambda 只在宿主真正组合内容时执行，那时已经赋值。
    lateinit var request: BottomSheetRequest
    request = BottomSheetRequest(
        objectId = mapPickerObjectId(roomName),
        title = copy.title,
        subtitle = MapSheetGuard.headerHint(image != null, copy.hint),
        contentFillsHeight = true,
        entry = if (triggerFocus != null) PopupEntry.VISIBLE_TRIGGER else PopupEntry.PROGRAMMATIC,
        trigger = triggerFocus?.let { PopupTrigger(returnFocus = it) },
        onDismiss = onDismiss,
        content = {
            // 返回键由宿主统一处理（Dialog 的 dismissOnBackPress → dispatchDismiss），
            // 内容槽不再自己挂 BackHandler（#241）。
            FlowRow(
                modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                // 底图缺失时 22 个 chip 全部禁用：空白画布上选出来的位置没有任何依据。
                for (point in markers) {
                    val on = point.name == selectedName
                    Box(
                        modifier = Modifier
                            .height(28.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(
                                when {
                                    image == null -> AppColors.IconChip
                                    on -> AppColors.MapChipSelected
                                    else -> AppColors.MapChip
                                },
                            )
                            .then(
                                if (MapSheetGuard.chipsEnabled(image != null)) {
                                    Modifier.clickable { selectBuilding(point, animate = true) }
                                } else {
                                    Modifier
                                },
                            )
                            .padding(horizontal = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            point.name,
                            color = when {
                                image == null -> AppColors.Ink5
                                on -> AppColors.OnPrimary
                                else -> AppColors.Ink2
                            },
                            fontSize = 11.sp,
                            fontWeight = if (on) FontWeight.SemiBold else FontWeight.Medium,
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(18.dp))
                    .background(AppColors.MapCanvas),
            ) {
                BoxWithConstraints(Modifier.fillMaxSize()) {
                    val boxW = constraints.maxWidth.toFloat()
                    val boxH = constraints.maxHeight.toFloat()
                    // 原型取景：世界图宽 = 框宽 × (1600/354)，两档缩放看到的范围与原型一致。
                    val base = MapViewport.prototype(boxW.toDouble(), boxH.toDouble())
                    if (base.drawnWidth <= 0.0 || base.drawnHeight <= 0.0) return@BoxWithConstraints
                    val viewport = base.focusOn(
                        centerX.value.toDouble(),
                        centerY.value.toDouble(),
                        zoom.value.toDouble(),
                    )

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            // 底图缺失时手势全关：没有依据的坐标一个都不许产生。
                            .then(
                                if (MapSheetGuard.gesturesEnabled(image != null)) {
                                    Modifier.pointerInput(base.boxWidth, base.boxHeight) {
                                        detectTransformGestures { centroid, gesturePan, gestureZoom, _ ->
                                            scope.launch {
                                                gestureGate.withLock {
                                                    val current = base.focusOn(
                                                        centerX.value.toDouble(),
                                                        centerY.value.toDouble(),
                                                        zoom.value.toDouble(),
                                                    )
                                                    val unclamped = current.scale * gestureZoom.toDouble()
                                                    val clamped = unclamped.coerceIn(
                                                        MapViewport.PROTOTYPE_ZOOM_MIN,
                                                        MapViewport.PROTOTYPE_ZOOM_MAX,
                                                    )
                                                    val appliedZoom = if (current.scale <= 0.0) {
                                                        1.0
                                                    } else {
                                                        clamped / current.scale
                                                    }
                                                    val next = current.transformBy(
                                                        centroidX = centroid.x.toDouble(),
                                                        centroidY = centroid.y.toDouble(),
                                                        zoom = appliedZoom,
                                                        panDX = gesturePan.x.toDouble(),
                                                        panDY = gesturePan.y.toDouble(),
                                                    )
                                                    if (next.drawnWidth <= 0.0 || next.drawnHeight <= 0.0) return@withLock
                                                    centerX.snapTo(
                                                        ((boxW / 2.0 - next.offsetX) / next.drawnWidth * 100.0).toFloat(),
                                                    )
                                                    centerY.snapTo(
                                                        ((boxH / 2.0 - next.offsetY) / next.drawnHeight * 100.0).toFloat(),
                                                    )
                                                    zoom.snapTo(next.scale.toFloat())
                                                }
                                            }
                                        }
                                    }
                                } else {
                                    Modifier
                                },
                            ),
                    ) {
                        // 绘制 lambda 里读不到 Compose 快照状态的变化，先把当前色板的标记色取出来。
                        val markerRing = AppColors.MapMarkerRing
                        val markerDot = AppColors.MapMarkerDot
                        val markerSelected = AppColors.MapMarkerSelected
                        val markerSelectedDot = AppColors.MapMarkerSelectedDot
                        Canvas(Modifier.fillMaxSize()) {
                            val rect = viewport.bitmapRect
                            image?.let { img ->
                                drawImage(
                                    image = img,
                                    srcOffset = IntOffset.Zero,
                                    srcSize = IntSize(img.width, img.height),
                                    dstOffset = IntOffset(rect.left.roundToInt(), rect.top.roundToInt()),
                                    dstSize = IntSize(rect.width.roundToInt(), rect.height.roundToInt()),
                                )
                            }
                            // 22 个楼栋点：位置由 MapSheetGeometry 统一给出（内部只调 viewport.screenOf），
                            // 与底图同一个变换 —— 绘制侧不允许再算一套。
                            for (marker in MapSheetGeometry.markers(viewport, markers, selectedName)) {
                                drawCircle(
                                    color = if (marker.selected) markerSelected else markerRing,
                                    radius = marker.outerRadius,
                                    center = Offset(marker.x, marker.y),
                                )
                                drawCircle(
                                    color = if (marker.selected) markerSelectedDot else markerDot,
                                    radius = marker.innerRadius,
                                    center = Offset(marker.x, marker.y),
                                )
                            }
                        }

                        // 选中楼的黑色气泡（原型 `.blabel .bpop`）：位置同样只由 viewport 决定。
                        if (image != null && labelVisible) {
                            val selectedPoint = markers.firstOrNull { it.name == selectedName }
                            if (selectedPoint != null) {
                                val anchor = MapSheetGeometry.bubbleAnchor(viewport, selectedPoint)
                                val bubbleColor = AppColors.MapMarkerSelected
                                Column(
                                    modifier = Modifier
                                        .offset {
                                            val bubbleWidth = 40.dp.toPx()
                                            val bubbleHeight = 44.dp.toPx()
                                            IntOffset(
                                                (anchor.x - bubbleWidth).roundToInt(),
                                                (anchor.y - bubbleHeight).roundToInt(),
                                            )
                                        }
                                        .width(80.dp)
                                        .graphicsLayer { transformOrigin = TransformOrigin(0.5f, 1f) },
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                ) {
                                    Box(
                                        Modifier
                                            .height(24.dp)
                                            .clip(RoundedCornerShape(9.dp))
                                            .background(AppColors.MapMarkerSelected)
                                            .padding(horizontal = 10.dp),
                                        contentAlignment = Alignment.Center,
                                    ) {
                                        Text(
                                            selectedName.orEmpty(),
                                            color = AppColors.OnPrimary,
                                            fontSize = 11.5.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                        )
                                    }
                                    Canvas(Modifier.width(10.dp).height(6.dp)) {
                                        val path = Path().apply {
                                            moveTo(0f, 0f)
                                            lineTo(size.width, 0f)
                                            lineTo(size.width / 2f, size.height)
                                            close()
                                        }
                                        drawPath(path, bubbleColor)
                                    }
                                }
                            }
                        }

                        if (image == null) {
                            Text(
                                text = MapSheetGuard.LOAD_FAILURE_NOTICE,
                                modifier = Modifier.align(Alignment.Center).padding(horizontal = 24.dp),
                                color = AppColors.Ink2,
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }
        },
        // 确认卡固定在弹层底部：底图缺失或未选楼栋时按钮禁用。
        actions = {
            MapSheetConfirmBar(
                imageLoaded = image != null,
                picked = picked,
                selectedName = selectedName,
                onConfirm = { coords ->
                    if (onConfirmBuildingForInput != null) {
                        onConfirmBuildingForInput(selectedName)
                    } else {
                        onConfirm(coords)
                    }
                },
                onManualInput = onManualInput,
            )
        },
    )
    // 每次重组把最新内容写回同一个对象标识；已经关闭时不会再凭空弹一张（与课程档案同口径）。
    SideEffect { popups.show(request) }
    DisposableEffect(request.objectId) {
        onDispose { popups.dismiss(request.objectId) }
    }
}

/** 固定在弹层底部的确认区：已选哪栋、可提交坐标，按钮不可用时给出原因。 */
@Composable
private fun MapSheetConfirmBar(
    imageLoaded: Boolean,
    picked: SignCoordinates?,
    selectedName: String?,
    onConfirm: (SignCoordinates) -> Unit,
    onManualInput: (() -> Unit)? = null,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        val current = picked
        val notice = MapSheetGuard.notice(imageLoaded, current != null)
        if (current == null || !imageLoaded) {
            Text(
                notice,
                style = MaterialTheme.typography.bodySmall,
                color = if (!imageLoaded) AppColors.Bad else AppColors.Ink3,
            )
        } else {
            val nearest = CampusMap.nearestBuilding(current)
            Text(
                nearest?.let { (building, meters) ->
                    "点在 " + building.name + " 附近 " + meters.roundToInt() + " 米"
                } ?: ("已选中「" + selectedName.orEmpty() + "」"),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                String.format("%.7f, %.7f", current.latitude, current.longitude) +
                    " · 精度 ±" + current.accuracy + "m",
                style = MaterialTheme.typography.bodySmall,
                color = AppColors.Ink3,
            )
        }
                Spacer(Modifier.height(10.dp))
        if (onManualInput != null) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                Text(
                    "手动输入坐标",
                    color = AppColors.PrimaryInk,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable { onManualInput() }
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
        val canConfirm = MapSheetGuard.confirmEnabled(imageLoaded, picked)
        val confirmLabel = MapSheetGuard.confirmLabel(imageLoaded, picked != null)
        val confirmInk = if (canConfirm) AppColors.OnPrimary else AppColors.Ink4
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 44.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(if (canConfirm) AppColors.MapConfirm else AppColors.MapConfirmDisabled)
                .then(
                    if (canConfirm) {
                        Modifier.clickable {
                            // 双重守卫：按钮看起来可点只是 UI 约定，无障碍/自动化仍能直接调 onClick。
                            val safe = MapSheetGuard.screen(imageLoaded, picked) ?: return@clickable
                            onConfirm(safe)
                        }
                    } else {
                        Modifier
                    },
                ),
            contentAlignment = Alignment.Center,
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (canConfirm) {
                    Canvas(Modifier.size(16.dp)) {
                        val s = size.width
                        val path = Path().apply {
                            moveTo(s * 0.18f, s * 0.55f)
                            lineTo(s * 0.4f, s * 0.76f)
                            lineTo(s * 0.83f, s * 0.28f)
                        }
                        drawPath(
                            path,
                            confirmInk,
                            style = Stroke(width = s * 0.12f, cap = StrokeCap.Butt),
                        )
                    }
                    Spacer(Modifier.width(7.dp))
                }
                Text(
                    confirmLabel,
                    color = confirmInk,
                    fontSize = 14.5.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}
