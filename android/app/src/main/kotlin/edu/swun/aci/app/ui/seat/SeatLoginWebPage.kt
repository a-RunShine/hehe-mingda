package edu.swun.aci.app.ui.seat

import android.annotation.SuppressLint
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.web.WebViewLifecycle
import edu.swun.aci.app.web.WebViewProfile
import edu.swun.aci.seat.ChaoxingCookies
import edu.swun.aci.seat.SeatDesk
import edu.swun.aci.seat.SeatSessionState
import java.net.URI
import kotlinx.coroutines.launch

/**
 * 图书馆座位的超星登录全屏页。
 *
 * 复用现有 [WebViewProfile] 与 `WebViewLifecycle` 释放顺序，走学校统一认证 → 超星；
 * 落地 `office.chaoxing.com` 且 Cookie 存在时，以「实际能请求座位接口」为准做一次只读探测，
 * 成功后 `CookieManager.flush()` 持久化会话。失败给平实可操作的提示，不把 Cookie 值写日志。
 */
@Composable
fun SeatLoginWebPage(
    initialUrl: String,
    desk: SeatDesk,
    onClose: () -> Unit,
    onLoggedIn: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    var currentUrl by remember { mutableStateOf(initialUrl) }
    var status by remember { mutableStateOf("请完成学校统一认证；登录成功会自动确认。") }
    var probing by remember { mutableStateOf(false) }
    var lastProbedUrl by remember { mutableStateOf<String?>(null) }
    var viewRef by remember { mutableStateOf<WebView?>(null) }

    fun probe() {
        if (probing) return
        probing = true
        status = "正在确认超星登录状态…"
        scope.launch {
            try {
                val check = desk.checkSession()
                when (check.state) {
                    SeatSessionState.CONNECTED -> {
                        CookieManager.getInstance().flush()
                        status = "已登录超星，会话已保存。点「返回」查看余座。"
                        onLoggedIn()
                    }
                    SeatSessionState.EXPIRED -> {
                        status = "超星登录还没完成或已过期：请继续在本页完成学校统一认证。"
                    }
                    SeatSessionState.NOT_LOGGED_IN -> {
                        status = "还没检测到超星登录：请完成学校统一认证后再试。"
                    }
                    SeatSessionState.CHECK_FAILED -> {
                        status = "暂时无法确认登录状态：" + (check.detail ?: "请检查网络后重试") +
                            "。可以点「重新检查登录状态」。"
                    }
                }
            } finally {
                probing = false
            }
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(AppColors.Page)
            .safeDrawingPadding(),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 12.dp, top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onClose) { Text("返回") }
            Text(
                "超星登录",
                color = AppColors.Ink,
                fontSize = 16.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            OutlinedButton(enabled = !probing, onClick = { probe() }) {
                Text(if (probing) "确认中…" else "重新检查登录状态")
            }
        }
        Text(
            status,
            color = AppColors.Ink3,
            fontSize = 12.sp,
            lineHeight = 17.sp,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                safeHostLabel(currentUrl),
                color = AppColors.Ink4,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            TextButton(onClick = { viewRef?.reload() }) { Text("刷新") }
        }
        Spacer(Modifier.height(2.dp))
        AndroidView(
            modifier = Modifier.fillMaxWidth().weight(1f),
            factory = { ctx ->
                @SuppressLint("SetJavaScriptEnabled")
                val view = WebView(ctx)
                // 与前台登录页 / 离屏探针共用唯一一份 WebSettings 配置。
                WebViewProfile.apply(view)
                view.webViewClient = object : WebViewClient() {
                    override fun onPageStarted(view: WebView?, url: String?, favicon: android.graphics.Bitmap?) {
                        if (url != null) currentUrl = url
                    }

                    override fun onPageFinished(view: WebView?, url: String?) {
                        if (url != null) currentUrl = url
                        val host = runCatching { URI(url.orEmpty()).host }.getOrNull()?.lowercase()
                        if (host != null && ChaoxingCookies.isAllowedHost(host) && lastProbedUrl != url) {
                            lastProbedUrl = url
                            probe()
                        }
                    }
                }
                view.loadUrl(initialUrl)
                viewRef = view
                view
            },
            onRelease = { view ->
                WebViewLifecycle.release(view)
                if (viewRef === view) viewRef = null
            },
        )
    }
}

/** 只显示脱敏后的 host，不把带票据的完整 URL 写进界面或日志。 */
private fun safeHostLabel(url: String): String {
    val host = runCatching { URI(url).host }.getOrNull()?.lowercase()
    return host ?: "正在加载…"
}
