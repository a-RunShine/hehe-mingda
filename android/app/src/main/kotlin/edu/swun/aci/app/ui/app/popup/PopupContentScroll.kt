package edu.swun.aci.app.ui.app.popup

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.compositionLocalOf

/**
 * 浮动卡片内容区的滚动状态，以及内容底部被固定动作区盖住的高度。
 *
 * 宿主在正文外面提供它；正文自己不需要滚动时（绝大多数卡片）什么都不用做。
 * 签到失败列表（#240）用它把刚插入的行滚进可见区域：内容超过最大高度后卡片
 * 不再长高，只有这里能滚动。
 *
 * [bottomInsetPx] 每次调用都读动作区的实测高度，动作区变高（例如详情展开）后
 * 滚动边界仍是准的。
 */
class PopupContentScroll(
    val state: ScrollState,
    val bottomInsetPx: () -> Int,
)

/** 不在浮动卡片正文里时为 null；调用方据此跳过需要滚动状态的逻辑。 */
val LocalPopupContentScroll = compositionLocalOf<PopupContentScroll?> { null }
