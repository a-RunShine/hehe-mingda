package edu.swun.aci.app.ui.app.pickup.platform

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.shape.CircleShape

/** 驿收发未安装时的去向提示；调试页与聚合页共用同一份，不各写一份。 */
internal const val YISHOUFA_INSTALL_HINT =
    "没找到驿收发 App。可以到应用商店安装，或在微信里搜索「驿收发」小程序后再出示身份码。"

/** 从任意 Context 向上找到 Activity；找不到返回 null，不抛异常。 */
internal fun Context.findPickupActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}

/**
 * 状态图标徽：失败用 `!`，其余用 `i`，与提示条的图标约定一致。
 *
 * 失败与警告不能只靠文字颜色表达，图标是第二通道。
 */
@Composable
internal fun StatusBadge(
    error: Boolean,
    foreground: Color,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .size(18.dp)
            .clip(CircleShape)
            .background(foreground.copy(alpha = 0.14f)),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            if (error) "!" else "i",
            color = foreground,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
        )
    }
}
