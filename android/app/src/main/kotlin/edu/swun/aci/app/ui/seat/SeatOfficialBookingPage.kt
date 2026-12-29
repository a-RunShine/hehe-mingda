package edu.swun.aci.app.ui.seat

import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.web.WebViewLifecycle
import edu.swun.aci.app.web.WebViewProfile
import edu.swun.aci.seat.ChaoxingSeatWriteAdapter
import edu.swun.aci.seat.SeatKey
import java.time.LocalDate

internal data class OfficialSeatTarget(val key: SeatKey, val date: LocalDate) {
    val url: String get() = ChaoxingSeatWriteAdapter.selectPageUrl(key.roomId, date)
}

/** The user completes any school-side verification and booking by hand. No injected JavaScript or write call. */
@Composable
internal fun SeatOfficialBookingPage(target: OfficialSeatTarget, onClose: () -> Unit) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    var message by remember { mutableStateOf("请先核对学校已有预约，再手动选座、选择时段。") }
    Column(Modifier.fillMaxSize().background(AppColors.Page).safeDrawingPadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onClose) { Text("返回选座") }
            Text("学校官方选座", Modifier.weight(1f), color = AppColors.Ink, fontSize = 15.sp)
            TextButton(onClick = { webView?.reload() }) { Text("刷新") }
        }
        Text("${target.date} · ${target.key.display}（请在学校页面选择）", color = AppColors.Ink,
            fontSize = 13.sp, modifier = Modifier.padding(horizontal = 12.dp, vertical = 3.dp))
        Text(message, color = AppColors.Ink3, fontSize = 12.sp,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
        AndroidView(modifier = Modifier.fillMaxWidth().weight(1f),
            factory = { context ->
                WebView(context).also { view ->
                    WebViewProfile.apply(view)
                    view.webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest): Boolean {
                            if (!request.isForMainFrame) return false
                            if (isOfficialSchoolPage(request.url.toString())) return false
                            message = "已阻止跳往非学校或超星的页面。可返回选座或刷新。"
                            return true
                        }
                    }
                    view.loadUrl(target.url)
                    webView = view
                }
            }, onRelease = { view ->
                CookieManager.getInstance().flush()
                WebViewLifecycle.release(view)
                if (webView === view) webView = null
            })
    }
}

/** Restrict the top-level page to HTTPS on the school's or the library platform's domain. */
internal fun isOfficialSchoolPage(url: String): Boolean {
    val uri = runCatching { java.net.URI(url) }.getOrNull() ?: return false
    val host = uri.host?.lowercase() ?: return false
    return uri.scheme == "https" && uri.userInfo == null &&
        (host == "chaoxing.com" || host.endsWith(".chaoxing.com") || host == "swun.edu.cn" || host.endsWith(".swun.edu.cn"))
}
