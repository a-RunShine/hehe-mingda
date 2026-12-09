package edu.swun.aci.app.ui.clockin

import android.graphics.BitmapFactory
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.popup.BottomSheetRequest
import edu.swun.aci.app.ui.app.popup.PopupEntry
import edu.swun.aci.campus.fence.CampusFence
import edu.swun.aci.campus.fence.FenceVerdict
import edu.swun.aci.campus.fence.Wgs84Point
import edu.swun.aci.clockin.ClockInPoint
import edu.swun.aci.signer.CampusMap
import edu.swun.aci.signer.SignCoordinates
import kotlin.math.roundToInt

/** 地图换点弹层的对象标识。 */
const val LATE_CHECK_IN_MAP_OBJECT_ID: String = "late-check-in-map"

/**
 * 地图换点请求：只允许在校园围栏内选点；围栏外点击只提示、不改原点。
 *
 * 坐标链路：图上百分比 → `CampusMap.coordsAt`（WGS-84）→
 * `CampusFence.fromMapPoint`（gcj02）→ 围栏校验。转换只发生在围栏模块内部。
 */
fun lateCheckInMapSheetRequest(
    current: ClockInPoint,
    onPick: (ClockInPoint) -> Unit,
    onDismiss: () -> Unit = {},
): BottomSheetRequest = BottomSheetRequest(
    objectId = LATE_CHECK_IN_MAP_OBJECT_ID,
    title = "换一个提交点",
    subtitle = "只在校园围栏内选点；点到围栏外不会改变原来的点",
    contentFillsHeight = true,
    entry = PopupEntry.PROGRAMMATIC,
    content = { LateCheckInMapBody(current = current, onPick = onPick) },
    onDismiss = onDismiss,
)

@Composable
private fun LateCheckInMapBody(
    current: ClockInPoint,
    onPick: (ClockInPoint) -> Unit,
) {
    val context = LocalContext.current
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
    var hint by remember { mutableStateOf("点一下校园围栏内的位置") }
    var picked by remember { mutableStateOf(current) }

    Column(Modifier.fillMaxWidth()) {
        Text(hint, color = AppColors.Ink3, fontSize = 12.sp, maxLines = 2)
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(top = 10.dp)
                .clip(RoundedCornerShape(18.dp))
                .background(AppColors.MapCanvas),
        ) {
            if (image == null) {
                Text(
                    "校园底图缺失，暂时无法换点",
                    color = AppColors.Bad,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(16.dp),
                )
                return@Box
            }
            BoxWithConstraints(Modifier.fillMaxSize()) {
                val boxW = constraints.maxWidth.toFloat()
                val boxH = constraints.maxHeight.toFloat()
                val scale = minOf(boxW / image.width, boxH / image.height)
                val drawnW = image.width * scale
                val drawnH = image.height * scale
                val offsetX = (boxW - drawnW) / 2f
                val offsetY = (boxH - drawnH) / 2f

                fun pointToPx(point: ClockInPoint): Offset? {
                    val wgs = CampusFence.toMapPoint(
                        edu.swun.aci.campus.fence.GcjPoint(point.latitude, point.longitude),
                    )
                    val pct = CampusMap.mapPercentOf(wgs.latitude, wgs.longitude) ?: return null
                    return Offset(
                        offsetX + (pct.first / 100.0 * drawnW).toFloat(),
                        offsetY + (pct.second / 100.0 * drawnH).toFloat(),
                    )
                }

                fun fencePath(): Path {
                    val path = Path()
                    var started = false
                    for (vertex in CampusFence.POLYGON) {
                        val wgs = CampusFence.toMapPoint(vertex)
                        val pct = CampusMap.mapPercentOf(wgs.latitude, wgs.longitude) ?: continue
                        val x = offsetX + (pct.first / 100.0 * drawnW).toFloat()
                        val y = offsetY + (pct.second / 100.0 * drawnH).toFloat()
                        if (!started) {
                            path.moveTo(x, y)
                            started = true
                        } else {
                            path.lineTo(x, y)
                        }
                    }
                    if (started) path.close()
                    return path
                }

                Canvas(
                    modifier = Modifier
                        .fillMaxSize()
                        .pointerInput(image, drawnW, drawnH) {
                            detectTapGestures { tap ->
                                val xPercent = (tap.x - offsetX) / drawnW * 100.0
                                val yPercent = (tap.y - offsetY) / drawnH * 100.0
                                if (xPercent < 0 || xPercent > 100 || yPercent < 0 || yPercent > 100) {
                                    return@detectTapGestures
                                }
                                val wgs = CampusMap.coordsAt(xPercent, yPercent)
                                val gcj = CampusFence.fromMapPoint(
                                    Wgs84Point(wgs.latitude, wgs.longitude),
                                )
                                when (CampusFence.validate(gcj)) {
                                    FenceVerdict.Inside -> {
                                        val nearest = runCatching {
                                            CampusMap.nearestBuilding(
                                                SignCoordinates(wgs.latitude, wgs.longitude),
                                                400.0,
                                            )
                                        }.getOrNull()
                                        val name = nearest?.let { "「" + it.first.name + "」附近" }
                                            ?: "地图选点"
                                        val point = ClockInPoint(
                                            latitude = gcj.latitude,
                                            longitude = gcj.longitude,
                                            name = name,
                                        )
                                        picked = point
                                        hint = "已选：" + name + " · 围栏内"
                                        onPick(point)
                                    }
                                    FenceVerdict.Outside -> {
                                        hint = "这里在校园围栏外，请在校内选点；原来的点没有改变"
                                    }
                                }
                            }
                        },
                ) {
                    drawImage(
                        image = image,
                        srcOffset = IntOffset.Zero,
                        srcSize = IntSize(image.width, image.height),
                        dstOffset = IntOffset(offsetX.roundToInt(), offsetY.roundToInt()),
                        dstSize = IntSize(drawnW.roundToInt(), drawnH.roundToInt()),
                    )
                    drawPath(
                        path = fencePath(),
                        color = AppColors.Primary,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                    pointToPx(picked)?.let { marker ->
                        drawCircle(AppColors.PrimarySoft50, radius = 14.dp.toPx(), center = marker)
                        drawCircle(AppColors.Primary, radius = 7.dp.toPx(), center = marker)
                        drawCircle(AppColors.OnPrimary, radius = 3.dp.toPx(), center = marker)
                    }
                }
            }
        }
    }
}
