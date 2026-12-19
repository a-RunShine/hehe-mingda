package edu.swun.aci.app.ui.app.hehe

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import edu.swun.aci.app.ui.app.popup.rememberReducedMotion

/**
 * 统一的下拉刷新容器：Material3 [PullToRefreshBox] + 自绘「拱顶探头」指示器。
 *
 * 只用下拉手势驱动，不挂常驻 ticker；`reducedMotion == true` 时指示器只静态展示。
 * 默认自己读取系统减弱动效设置；[onRefresh] 为 null 或 [enabled] 为 false 时直接
 * 渲染普通 [Box]，不创建 [PullToRefreshBox] 状态，零下拉刷新开销。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HehePullToRefreshBox(
    isRefreshing: Boolean,
    onRefresh: (() -> Unit)?,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    reducedMotion: Boolean = rememberReducedMotion(),
    content: @Composable BoxScope.() -> Unit,
) {
    if (!enabled || onRefresh == null) {
        Box(modifier = modifier, content = content)
        return
    }
    val state = rememberPullToRefreshState()
    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = onRefresh,
        modifier = modifier,
        state = state,
        indicator = {
            val fraction = if (isRefreshing) {
                1f
            } else {
                state.distanceFraction.coerceIn(0f, 1f)
            }
            HeheArchPeek(
                pullFraction = fraction,
                refreshing = isRefreshing,
                reducedMotion = reducedMotion,
                modifier = Modifier.align(Alignment.TopCenter),
                contentDescription = "正在刷新",
            )
        },
        content = content,
    )
}
