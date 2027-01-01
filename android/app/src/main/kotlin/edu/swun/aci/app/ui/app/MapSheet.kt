package edu.swun.aci.app.ui.app

import android.content.Context
import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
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
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.motion.reflowSpec
import edu.swun.aci.app.ui.app.motion.rememberSystemReducedMotion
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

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
 * 选点只用于选定楼栋并回填该楼栋的已校准默认点到手动坐标覆盖流程，不再直接写入未校准的地图原始坐标（#347）。
 *
 * #237 起不再自己开全屏 `Dialog`：本函数只组装 [BottomSheetRequest]，遮罩、滑入滑出、
 * 顶部圆角、拖拽把手、×、返回键、焦点回归都由根部 [edu.swun.aci.app.ui.app.popup.PopupHost]
 * 统一负责。地图要按自己的视图框绘制，所以请求带 `contentFillsHeight = true`：
 * 内容区拿到有界高度并铺满，不进入宿主的滚动容器，拖拽 / 缩放手势也不会被滚动层截走。
 */
/** 地图弹层的对象标识前缀；同一间教室复用同一个对象，排队时原地更新。 */
private const val MAP_PICKER_OBJECT_PREFIX = "map-picker:"

/** 同一间教室的地图请求对象标识稳定，换一间教室则是另一个对象（不会互相覆盖）。 */
internal fun mapPickerObjectId(roomName: String): String = MAP_PICKER_OBJECT_PREFIX + roomName

private sealed interface CampusMapImageState {
    data object Loading : CampusMapImageState
    data object Failed : CampusMapImageState
    data class Ready(val image: ImageBitmap) : CampusMapImageState
}

/** Decode the large local bitmap off the UI thread. No network or coordinate query. */
private suspend fun loadCampusMapImage(context: Context): ImageBitmap? = withContext(Dispatchers.IO) {
    runCatching {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.assets.open("campus-map.jpg").use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
        var sample = 1
        while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 4800) sample *= 2
        val options = BitmapFactory.Options().apply { inSampleSize = sample }
        context.assets.open("campus-map.jpg").use {
            BitmapFactory.decodeStream(it, null, options)?.asImageBitmap()
        }
    }.getOrNull()
}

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
    /** Local image source; injected in fixtures so no map or account service is contacted. */
    imageLoader: suspend (Context) -> ImageBitmap? = ::loadCampusMapImage,
) {
    val popups = LocalPopupController.current
    val copy = remember(roomName) { mapPickerCopy(roomName) }
    val context = LocalContext.current.applicationContext
    var imageAttempt by remember(context, imageLoader) { mutableStateOf(0) }
    var imageState by remember(context, imageLoader, imageAttempt) {
        mutableStateOf<CampusMapImageState>(CampusMapImageState.Loading)
    }
    LaunchedEffect(context, imageLoader, imageAttempt) {
        val decoded = try {
            imageLoader(context)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
        currentCoroutineContext().ensureActive()
        imageState = decoded?.let { CampusMapImageState.Ready(it) } ?: CampusMapImageState.Failed
    }
    val image = (imageState as? CampusMapImageState.Ready)?.image
    val imageLoading = imageState == CampusMapImageState.Loading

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
    var selectedName by remember(roomName, initial, image != null) {
        mutableStateOf(
            storedView?.let { c -> CampusMap.nearestBuilding(c, 400.0)?.first?.name } ?: matched?.name,
        )
    }
    var picked by remember(roomName, initial, image != null) {
        mutableStateOf(MapSheetGuard.initialPick(image != null, storedView ?: matched?.coords()))
    }
    val scope = rememberCoroutineScope()
    val reduced = rememberSystemReducedMotion()
    val cameraSpec = reflowSpec<Float>(0.001f)
    val camera = remember(roomName, initial) {
        MapSheetCamera(CampusMapPose(
            startPercent?.first?.toFloat() ?: 74.865f,
            startPercent?.second?.toFloat() ?: 47.065f,
            (if (startPercent != null) MapViewport.PROTOTYPE_ZOOM_MAX else MapViewport.PROTOTYPE_ZOOM_MIN).toFloat(),
        ))
    }
    DisposableEffect(camera) { onDispose { camera.cancel() } }
    SideEffect { if (reduced) camera.settle() }

    fun selectBuilding(point: CampusMapPoint) {
        if (!MapSheetGuard.chipsEnabled(image != null)) return
        selectedName = point.name
        // #347：不再直接落盘 buildings.js 原始点，仅按当前提交点（覆盖 > 内置默认）预填展示。
        picked = resolveBuildingSubmitCoords(point.name)
        camera.locate(scope, CampusMapPose(point.xPercent.toFloat(), point.yPercent.toFloat(),
            MapViewport.PROTOTYPE_ZOOM_MAX.toFloat()), immediate = reduced, spec = cameraSpec)
    }

    // 内容槽要在构造 request 的同时引用它（返回键 / 拖动关闭都交给同一个受控入口），
    // 所以先声明再赋值；lambda 只在宿主真正组合内容时执行，那时已经赋值。
    lateinit var request: BottomSheetRequest
    request = BottomSheetRequest(
        objectId = mapPickerObjectId(roomName),
        title = copy.title,
        subtitle = if (imageLoading) MapSheetGuard.LOADING_NOTICE else MapSheetGuard.headerHint(image != null, copy.hint),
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
                            .height(34.dp)
                            .clip(RoundedCornerShape(9.dp))
                            .background(
                                when {
                                    image == null -> AppColors.IconChip
                                    on -> AppColors.MapChipSelected
                                    else -> AppColors.MapChip
                                },
                            )
                            .clickable(
                                enabled = MapSheetGuard.chipsEnabled(image != null),
                                role = Role.Button,
                            ) { selectBuilding(point) }
                            .semantics { selected = on && image != null }
                            .padding(horizontal = 9.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            point.name,
                            color = when {
                                image == null -> AppColors.Ink4
                                on -> AppColors.OnPrimary
                                else -> AppColors.Ink2
                            },
                            fontSize = 12.sp,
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
                    val viewport = camera.pose.viewport(base)

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            // 底图缺失时手势全关：没有依据的坐标一个都不许产生。
                            .then(
                                if (MapSheetGuard.gesturesEnabled(image != null)) {
                                    Modifier.mapSheetCameraGestures(camera, base)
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
                            for (marker in if (image != null) MapSheetGeometry.markers(viewport, markers, selectedName) else emptyList()) {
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

                        // 气泡跟当前选中的楼同步；中断镜头不会把名称藏到下一次选楼。
                        if (image != null) {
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
                                text = if (imageLoading) "底图读取中" else MapSheetGuard.LOAD_FAILURE_NOTICE,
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
                imageLoading = imageLoading,
                onRetryImage = { imageAttempt++ },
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

/** A finger takes the visual camera before touch slop, without consuming the map gesture. */
internal fun Modifier.mapSheetCameraGestures(camera: MapSheetCamera, base: MapViewport): Modifier =
    pointerInput(camera) {
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            camera.cancel()
        }
    }.pointerInput(camera, base.boxWidth, base.boxHeight) {
        detectTransformGestures { centroid, gesturePan, gestureZoom, _ ->
            camera.transform(base, centroid.x.toDouble(), centroid.y.toDouble(),
                gesturePan.x.toDouble(), gesturePan.y.toDouble(), gestureZoom.toDouble())
        }
    }

/** 固定在弹层底部的确认区：已选哪栋、可提交坐标，按钮不可用时给出原因。 */
@Composable
private fun MapSheetConfirmBar(
    imageLoaded: Boolean,
    imageLoading: Boolean,
    onRetryImage: () -> Unit,
    picked: SignCoordinates?,
    selectedName: String?,
    onConfirm: (SignCoordinates) -> Unit,
    onManualInput: (() -> Unit)? = null,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        val current = picked
        val notice = if (imageLoading) "加载完成后才能选点。" else MapSheetGuard.notice(imageLoaded, current != null)
        if (current == null || !imageLoaded) {
            Text(
                notice,
                style = MaterialTheme.typography.bodySmall,
                color = if (!imageLoaded && !imageLoading) AppColors.Bad else AppColors.Ink3,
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
        if (onManualInput != null || (!imageLoaded && !imageLoading)) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.End,
            ) {
                if (!imageLoaded && !imageLoading) MapSheetTextAction("重试加载", onRetryImage)
                if (onManualInput != null) MapSheetTextAction("手动输入坐标", onManualInput)
            }
        }
        val canConfirm = MapSheetGuard.confirmEnabled(imageLoaded, picked)
        val confirmLabel = when {
            imageLoading -> "地图加载中"
            !imageLoaded -> "地图不可用"
            else -> MapSheetGuard.confirmLabel(imageLoaded, picked != null)
        }
        val confirmInk = if (canConfirm) AppColors.OnPrimary else AppColors.Ink4
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(if (canConfirm) AppColors.MapConfirm else AppColors.MapConfirmDisabled)
                .clickable(enabled = canConfirm, role = Role.Button) {
                    // 保持原来的运行时 guard；即使绕过 disabled，也拿不到缺图坐标。
                    val safe = MapSheetGuard.screen(imageLoaded, picked) ?: return@clickable
                    onConfirm(safe)
                },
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


@Composable
private fun MapSheetTextAction(label: String, onClick: () -> Unit) {
    Box(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(8.dp))
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, color = AppColors.PrimaryInk, fontSize = 13.sp, fontWeight = FontWeight.Medium)
    }
}
