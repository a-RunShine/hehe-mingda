package edu.swun.aci.app.ui.app.hehe

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors

private val BubbleTextStyle = TextStyle(platformStyle = PlatformTextStyle(includeFontPadding = false))

/**
 * 透明直通包装：`peek == null` 时直接渲染 [content]`，零多余外层容器与间距。
 * `peek != null` 时在卡片上沿左偏中叠一枚 20dp 探头小脸与一句话气泡。
 */
@Composable
fun HeheCoursePeekContainer(
    peek: CoursePeekSpec?,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    if (peek == null) {
        Box(modifier = modifier) {
            content()
        }
        return
    }
    Box(modifier = modifier.padding(top = 16.dp)) {
        content()
        Row(
            modifier = Modifier
                .align(Alignment.TopStart)
                .offset(x = 14.dp, y = (-15).dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            HeheMascot(
                expression = peek.expression,
                modifier = Modifier.size(20.dp),
            )
            Spacer(Modifier.width(4.dp))
            Text(
                peek.bubbleText,
                color = AppColors.PrimaryInk,
                fontSize = 10.5.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = BubbleTextStyle,
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(AppColors.PrimarySoft)
                    .border(1.dp, AppColors.CardLine, RoundedCornerShape(999.dp))
                    .padding(horizontal = 8.dp, vertical = 3.dp),
            )
        }
    }
}
