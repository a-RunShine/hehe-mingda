package edu.swun.aci.app.ui.app.hehe

import androidx.compose.foundation.layout.BoxScope
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

/**
 * 统一的下拉刷新容器：Material3 [PullToRefreshBox] + 自绘「拱顶探头」指示器。
 *
 * 只用下拉手势驱动，不挂常驻 ticker；`reducedMotion == true` 时指示器只静态展示。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HehePullToRefreshBox(
    isRefreshing: Boolean,
    onRefresh: () -> Unit,
    reducedMotion: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit,
) {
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
