package edu.swun.aci.app.ui.app.guide

import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned

/**
 * 页面侧唯一的锚点注册入口。
 *
 * 页面只给目标控件挂 [Modifier.guideAnchor]（一个步骤标识），不传坐标、不画遮罩、
 * 不挂返回键、不管焦点。引导按步骤调用 [bounds] 取目标控件在**当前窗口**里的矩形，
 * 交给聚光灯层去算洞与气泡。
 *
 * 为什么必须有一个注册模块：坐标散落在每个页面里，就有 N 份「什么时候量、量哪个
 * 坐标系、控件滚走了怎么办」的实现；这个模块把它们收成一处，页面只剩一个修饰符。
 *
 * 同一个步骤可以有两处目标（例如「我的」入口行与教学楼二级页正文）：两者都在
 * 组合树里时后挂载的那一处（二级页）压过先挂载的入口行，取它画洞；二级页退出后
 * 自动回落到入口行。每处注册有自己的编号，谁离开只删自己，不会把别人一起清掉。
 *
 * 坐标口径是 [boundsInWindow]：窗口坐标，不是屏幕坐标。聚光灯层与页面在同一个
 * 窗口里，减去层自身的左上角就能直接比较；独立 `Dialog` 窗口做不到这一点。
 */
class GuideAnchorRegistry {

    private data class Entry(val token: Long, val bounds: Rect)

    // 用 mutableStateMap：锚点量到 / 滚走时会让读它的聚光灯层重组，洞跟着目标走。
    private val anchors = mutableStateMapOf<String, List<Entry>>()
    private var nextToken = 0L

    /** 目标控件当前的窗口矩形；未注册或已被移除时返回 null（气泡退化为居中）。 */
    fun bounds(stepId: String): Rect? =
        anchors[stepId]?.maxByOrNull { it.token }?.bounds

    internal fun put(stepId: String, token: Long, bounds: Rect) {
        val entries = anchors[stepId].orEmpty()
        if (entries.firstOrNull { it.token == token }?.bounds == bounds) return
        anchors[stepId] = entries.filterNot { it.token == token } + Entry(token, bounds)
    }

    internal fun remove(stepId: String, token: Long) {
        val entries = anchors[stepId] ?: return
        val next = entries.filterNot { it.token == token }
        if (next.isEmpty()) anchors.remove(stepId) else anchors[stepId] = next
    }

    /**
     * 每次挂载取一个只增不减的编号。
     *
     * 用它而不是「最近一次量到」来判断谁在上层：入口行滚动时也会重新上报坐标，
     * 若按时间取，二级页开着也会被背后的入口行抢走洞口。
     */
    internal fun newRegistration(): Long = nextToken++
}

/**
 * 当前组合树的锚点注册表。
 *
 * 默认给一个空实例，让预览 / 截图夹具不提供也能跑；正式根部会提供一份共享实例，
 * 页面与引导看到的是同一个表。控件离开组合时自动移除，避免拿上一屏的旧坐标画洞。
 */
val LocalGuideAnchorRegistry = staticCompositionLocalOf { GuideAnchorRegistry() }

/**
 * 页面侧唯一的修饰符：把目标控件的窗口坐标登记到 [LocalGuideAnchorRegistry]。
 *
 * 页面只写 `Modifier.guideAnchor("LOCATION")`，不关心引导什么时候读、读去做什么。
 */
fun Modifier.guideAnchor(stepId: String): Modifier = composed {
    val registry = LocalGuideAnchorRegistry.current
    val token = remember(registry, stepId) { registry.newRegistration() }
    DisposableEffect(registry, stepId, token) {
        onDispose { registry.remove(stepId, token) }
    }
    onGloballyPositioned { coordinates ->
        registry.put(stepId, token, coordinates.boundsInWindow())
    }
}
