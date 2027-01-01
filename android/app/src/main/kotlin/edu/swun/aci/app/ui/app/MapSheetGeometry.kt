package edu.swun.aci.app.ui.app

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import edu.swun.aci.signer.CampusMapPoint
import edu.swun.aci.signer.MapViewport
import edu.swun.aci.signer.SignCoordinates

/**
 * 地图绘制的**纯几何层**：#129 要求「画在哪」与「算出来是哪里」出自同一个变换。
 *
 * 这一层把 Compose 的 `Canvas` 相关内容与 [MapViewport] 分开：几何完全可测
 * （[MapSheetGeometry] 是纯数据 + 纯函数，JVM 单测覆盖），Composable 只负责把
 * 结果画出来。旧 `CampusMapPickerDialog` 把两套公式分别写在 drawImage / drawCircle
 * 两个地方，正是 R2 那个 42.5 个百分点偏差的来源。
 */
object MapSheetGeometry {

    /** 一个楼栋标牌在屏幕上的落点与半径。 */
    data class MarkerOnScreen(
        val point: CampusMapPoint,
        val x: Float,
        val y: Float,
        val outerRadius: Float,
        val innerRadius: Float,
        val selected: Boolean,
    )

    /**
     * 22 个楼栋标牌的屏幕位置，**只**由 [viewport] 决定。
     *
     * 注意这里不自己算任何乘除：全部调 [MapViewport.screenOf]。想改绘制口径的人
     * 只能改 MapViewport，于是底图与标牌不可能再分家。
     */
    fun markers(
        viewport: MapViewport,
        points: List<CampusMapPoint>,
        selectedName: String?,
    ): List<MarkerOnScreen> = points.map { point ->
        val screen = viewport.screenOf(point.xPercent, point.yPercent)
        val selected = point.name == selectedName
        MarkerOnScreen(
            point = point,
            x = screen.x.toFloat(),
            y = screen.y.toFloat(),
            outerRadius = if (selected) 6f else 4f,
            innerRadius = if (selected) 2.5f else 2f,
            selected = selected,
        )
    }

    /** 选中楼的气泡锚点（气泡尖端指向这里）。 */
    fun bubbleAnchor(viewport: MapViewport, point: CampusMapPoint): Offset {
        val screen = viewport.screenOf(point.xPercent, point.yPercent)
        return Offset(screen.x.toFloat(), screen.y.toFloat())
    }

    /** 底图 dst 矩形（`drawImage` 的 dstOffset / dstSize 唯一来源）。 */
    fun bitmapDst(viewport: MapViewport): IntArray = intArrayOf(
        viewport.bitmapRect.left.toInt(),
        viewport.bitmapRect.top.toInt(),
        viewport.bitmapRect.width.toInt(),
        viewport.bitmapRect.height.toInt(),
    )
}

/**
 * 把 22 个楼栋点画在地图上。
 *
 * 是否显示、选中态样式都在这里；位置一律来自 [MapSheetGeometry] -> [MapViewport]。
 */
@Composable
fun MapMarkersLayer(
    viewport: MapViewport,
    points: List<CampusMapPoint>,
    selectedName: String?,
    enabled: Boolean,
    modifier: Modifier = Modifier,
) {
    if (!enabled) return
    val markers = MapSheetGeometry.markers(viewport, points, selectedName)
    // 绘制 lambda 里读不到 Compose 快照状态的变化，先取出当前色板的标记色。
    val ring = AppColors.MapMarkerRing
    val dot = AppColors.MapMarkerDot
    val selected = AppColors.MapMarkerSelected
    val selectedDot = AppColors.MapMarkerSelectedDot
    Canvas(modifier) {
        for (marker in markers) {
            drawCircle(
                color = if (marker.selected) selected else ring,
                radius = marker.outerRadius,
                center = Offset(marker.x, marker.y),
            )
            drawCircle(
                color = if (marker.selected) selectedDot else dot,
                radius = marker.innerRadius,
                center = Offset(marker.x, marker.y),
            )
        }
    }
}
/**
 * 地图抽屉的**防呆状态机**（#129 / #113 强化）：底图缺失或未选楼栋时，哪些交互必须关掉。
 *
 * 抽成纯函数而不是写在 Composable 里的 if：这是「按错一下就签错位置」的路径，
 * 必须能在 JVM 单测里逐状态钉死，不能只靠眼看界面。
 */
object MapSheetGuard {

    /** 底图加载失败时的唯一文案（界面、无障碍、测试共用同一句）。 */
    const val LOAD_FAILURE_NOTICE: String = "底图加载失败，重试加载后再选点。"

    /** Loading is not a failed map and cannot enable a selection. */
    const val LOADING_NOTICE: String = "正在加载校园地图…"

    /** 还没有选中任何楼栋时的提示。 */
    const val NO_PICK_NOTICE: String = "还没选楼栋。点上面任一栋楼，再按下面的确认。"

    /** 底图缺失时的确认区提示。 */
    const val UNAVAILABLE_NOTICE: String = "地图不可用，这间教室的位置暂时没法选。"

    /**
     * 弹层头部副标题：底图在时用普通提示，缺失时直接换成失败说明。
     *
     * 迁移到底部弹层后，头部由宿主绘制，调用方只交一句话；这条判断仍留在纯逻辑层，
     * 保证「底图缺失」在头部、地图区内、确认区三处口径一致。
     */
    fun headerHint(imageLoaded: Boolean, hint: String): String =
        if (imageLoaded) hint else LOAD_FAILURE_NOTICE

    /** 22 个楼栋标签是否可点：底图在才可点。 */
    fun chipsEnabled(imageLoaded: Boolean): Boolean = imageLoaded

    /** 图上的拖拽 / 缩放手势是否可用：底图在才可用。 */
    fun gesturesEnabled(imageLoaded: Boolean): Boolean = imageLoaded

    /** 确认按钮是否可点：底图在 **且** 已选中楼栋。没有「只判断底图」的重载，避免误用。 */
    fun confirmEnabled(imageLoaded: Boolean, picked: Any?): Boolean = imageLoaded && picked != null

    /** 打开抽屉时是否带出一个坐标（供「已存坐标 / 前缀认楼」两条路径共用）。 */
    fun initialPick(imageLoaded: Boolean, candidate: SignCoordinates?): SignCoordinates? =
        if (imageLoaded) candidate else null

    /** 打开抽屉时是否可以直接带出一个已选点（已存坐标或前缀认楼）。 */
    fun initialPickIsSelectable(imageLoaded: Boolean, hasPick: Boolean): Boolean = imageLoaded && hasPick

    /** 确认区的提示文案；空串表示不需要提示（有坐标且底图正常）。 */
    fun notice(imageLoaded: Boolean, hasPick: Boolean): String = when {
        !imageLoaded -> UNAVAILABLE_NOTICE
        !hasPick -> NO_PICK_NOTICE
        else -> ""
    }

    /** 确认按钮上的字：没选楼栋时不许暗示「已经选好了」。 */
    fun confirmLabel(imageLoaded: Boolean, hasPick: Boolean): String =
        if (imageLoaded && hasPick) "用这个位置" else "先选一栋楼"

    /**
     * 真正提交前的运行时拦截（按钮 disabled 之外的第二道门）。
     *
     * 为什么还要第二道：无障碍服务、自动化脚本、以及未来某个测试都能直接调 `onClick`，
     * 而 `enabled = false` 只是 UI 层的约定。这里返回 null 就表示「不许提交」。
     */
    fun <T : Any> screen(imageLoaded: Boolean, picked: T?): T? = if (imageLoaded) picked else null
}
