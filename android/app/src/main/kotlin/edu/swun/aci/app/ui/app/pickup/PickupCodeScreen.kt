package edu.swun.aci.app.ui.app.pickup

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.WindowManager
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.LineIcons
import edu.swun.aci.app.ui.app.LineSvgIcon
import edu.swun.aci.app.ui.app.pickup.platform.PickupCookieCleaner
import edu.swun.aci.app.ui.app.pickup.platform.YISHOUFA_INSTALL_HINT
import edu.swun.aci.app.ui.app.pickup.platform.findPickupActivity
import edu.swun.aci.app.ui.app.popup.DialogRequest
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.app.web.WebViewProfile

/**
 * 调试包专供的取件码原型页：全屏承载淘宝/菜鸟官方身份码页与组合取件码页，
 * 不读取、不重画条码。
 *
 * 边界照 ADR 0016：登录由用户在官方页面里完成，App 不收集账号；页面内容不写日志、
 * 不进剪贴板、不落库；离开页面即销毁 WebView。入口只在 debuggable 包里出现，
 * release 正式包既没有入口，也不可达。
 */
@Composable
fun PickupCodeScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val rootView = LocalView.current
    val activity = context.findPickupActivity()
    val popups = LocalPopupController.current

    val holder = remember { PickupWebViewHolder() }
    var pageLoaded by remember { mutableStateOf(false) }
    var pageFailed by remember { mutableStateOf(false) }
    var notice by remember { mutableStateOf<PickupNotice?>(null) }
    var pausedAtMillis by remember { mutableStateOf<Long?>(null) }
    var keepScreenOn by remember { mutableStateOf(true) }
    var activeTab by remember { mutableStateOf(PickupDebugTab.TAOBAO_IDENTITY) }
    var stationCodeInput by remember { mutableStateOf("") }
    var stationError by remember { mutableStateOf<String?>(null) }
    var showFirstEntryHint by remember { mutableStateOf(true) }

    val loadFixedPage: (PickupDebugTab, String) -> Unit = { tab, url ->
        activeTab = tab
        pageFailed = false
        pageLoaded = false
        notice = null
        holder.view?.loadUrl(url)
    }

    val loadIdentityPage: (PickupIdentityPage) -> Unit = { page ->
        val tab = when (page) {
            PickupIdentityPage.TAOBAO -> PickupDebugTab.TAOBAO_IDENTITY
            PickupIdentityPage.CAINIAO -> PickupDebugTab.CAINIAO_IDENTITY
        }
        loadFixedPage(tab, PickupCodePolicy.identityUrl(page))
    }

    val openCombinedDialog: () -> Unit = {
        stationCodeInput = ""
        stationError = null
        val objectId = COMBINED_DIALOG_ID
        popups.show(
            DialogRequest(
                objectId = objectId,
                title = "组合取件码",
                message = "扫描驿站二维码后，把其中的站点码填到下面。没有站点码可以留空。",
                confirmLabel = null,
                dismissLabel = null,
                onConfirm = {},
                onCancel = {
                    stationCodeInput = ""
                    stationError = null
                },
                body = {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 24.dp, end = 24.dp, bottom = 4.dp),
                    ) {
                        OutlinedTextField(
                            value = stationCodeInput,
                            onValueChange = { value ->
                                stationCodeInput = value
                                stationError = null
                            },
                            label = { Text("站点码（纯数字，可留空）") },
                            singleLine = true,
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            isError = stationError != null,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        stationError?.let { message ->
                            Text(
                                message,
                                color = AppColors.Bad,
                                fontSize = 12.sp,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                            horizontalArrangement = Arrangement.End,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            PickupDialogAction("取消") {
                                popups.dismiss(objectId)
                            }
                            Spacer(Modifier.width(4.dp))
                            PickupDialogAction("加载", primary = true) {
                                when (val result = PickupCodePolicy.combinedPickupUrl(stationCodeInput)) {
                                    is CombinedPickupUrlResult.Ready -> {
                                        stationCodeInput = ""
                                        stationError = null
                                        popups.dismiss(objectId)
                                        activeTab = PickupDebugTab.COMBINED
                                        pageFailed = false
                                        pageLoaded = false
                                        notice = null
                                        holder.view?.loadUrl(result.url)
                                    }

                                    CombinedPickupUrlResult.RejectedNonNumeric -> {
                                        stationError = "站点码只能是数字；没有站点码可以留空。"
                                    }
                                }
                            }
                        }
                    }
                },
            ),
        )
    }

    // 身份码等同取件凭据：页面打开期间禁止系统截图与最近任务缩略图。
    DisposableEffect(activity) {
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }

    // 页面退出时不要留下只属于取件码的站点码输入框。
    DisposableEffect(popups) {
        onDispose { popups.dismiss(COMBINED_DIALOG_ID) }
    }

    // 条码可见时保持屏幕常亮；切后台时由下面的生命周期回调关掉。
    DisposableEffect(rootView, keepScreenOn) {
        rootView.keepScreenOn = keepScreenOn
        onDispose { rootView.keepScreenOn = false }
    }

    val lifecycleOwner = activity as? LifecycleOwner
    DisposableEffect(lifecycleOwner) {
        val owner = lifecycleOwner ?: return@DisposableEffect onDispose { }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> {
                    pausedAtMillis = SystemClock.elapsedRealtime()
                    keepScreenOn = false
                    // 只暂停这一个 WebView；绝不调用全局 pauseTimers()。
                    holder.view?.onPause()
                }

                Lifecycle.Event.ON_RESUME -> {
                    val webView = holder.view ?: return@LifecycleEventObserver
                    webView.onResume()
                    if (PickupCodePolicy.shouldReloadOnResume(
                            pausedAtMillis = pausedAtMillis,
                            resumedAtMillis = SystemClock.elapsedRealtime(),
                        )
                    ) {
                        pageFailed = false
                        pageLoaded = false
                        webView.reload()
                        notice = PickupNotice("离开超过 60 秒，已重新加载身份码页。", error = false)
                    }
                    pausedAtMillis = null
                    keepScreenOn = true
                }

                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(AppColors.Page)
            .statusBarsPadding(),
    ) {
        PickupTopBar(
            onBack = onBack,
            onRefresh = {
                pageFailed = false
                pageLoaded = false
                notice = null
                holder.view?.reload()
            },
            onClearLogin = {
                val webView = holder.view
                if (webView != null) {
                    PickupCookieCleaner.clear(CookieManager.getInstance())
                    pageFailed = false
                    pageLoaded = false
                    if (webView.url.isNullOrBlank()) {
                        activeTab = PickupDebugTab.TAOBAO_IDENTITY
                        webView.loadUrl(
                            PickupCodePolicy.identityUrl(PickupCodePolicy.DEFAULT_IDENTITY_PAGE),
                        )
                    } else {
                        webView.reload()
                    }
                    notice = PickupNotice("已清除菜鸟/淘宝登录状态，正在重新加载官方页面。", error = false)
                }
            },
        )
        Box(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))

        // 首次进入的说明放在页面外，不压住 WebView；用户看完可以收起。
        if (showFirstEntryHint) {
            PickupFirstEntryHint(onDismiss = { showFirstEntryHint = false })
        }
        notice?.let { PickupNoticeRow(it) }
        if (activeTab == PickupDebugTab.COMBINED) {
            // 组合页可能停在「请用淘宝扫一扫」或白屏，始终留一个一键回淘宝的出口。
            PickupCombinedFallbackHint(
                onBackToTaobao = { loadIdentityPage(PickupIdentityPage.TAOBAO) },
            )
        }

        Box(Modifier.weight(1f).fillMaxWidth()) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    createPickupWebView(
                        context = ctx,
                        onLoaded = {
                            pageLoaded = true
                            pageFailed = false
                        },
                        onMainFrameError = {
                            pageLoaded = false
                            pageFailed = true
                        },
                        onBlockedNavigation = {
                            notice = PickupNotice(
                                "已拦截当前页面之外的跳转。请继续在页面内登录，或使用下方官方入口。",
                                error = false,
                            )
                        },
                        onRenderProcessGone = {
                            // 渲染进程崩溃：App 不跟随崩溃；拆掉已死的实例并如实提示，
                            // 用户点刷新（holder 已空，不会误操作野指针）或离开重进。
                            pageLoaded = false
                            pageFailed = true
                            notice = PickupNotice(
                                "官方网页渲染进程意外退出，已停止加载。点右上角「刷新」重试。",
                                error = true,
                            )
                            holder.view?.let { dead ->
                                try {
                                    dead.stopLoading()
                                    dead.loadUrl("about:blank")
                                    dead.removeAllViews()
                                    dead.clearHistory()
                                    dead.destroy()
                                } catch (_: Exception) {
                                    // 已死的实例拆不动也无妨：状态已置失败，不再碰它。
                                }
                            }
                            holder.view = null
                        },
                    ).also { holder.view = it }
                },
                // 离开页面即销毁渲染内容；顺序与离屏探针一致：停加载 → about:blank → 移除子视图 → 销毁。
                onRelease = { webView ->
                    webView.stopLoading()
                    webView.loadUrl("about:blank")
                    webView.removeAllViews()
                    webView.clearHistory()
                    webView.destroy()
                    if (holder.view === webView) holder.view = null
                },
            )
            if (!pageLoaded && !pageFailed) {
                PickupNoticeRow(
                    PickupNotice("正在加载官方身份码页…", error = false),
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            }
            if (pageFailed) {
                PickupNoticeRow(
                    PickupNotice(
                        "页面没有加载出来。检查网络后点右上角「刷新」重试，" +
                            "也可以改用下面的官方入口。",
                        error = true,
                    ),
                    modifier = Modifier.align(Alignment.TopCenter),
                )
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PickupActionButton(
                    text = "淘宝身份码页",
                    active = activeTab == PickupDebugTab.TAOBAO_IDENTITY,
                    modifier = Modifier.weight(1f),
                    onClick = { loadIdentityPage(PickupIdentityPage.TAOBAO) },
                )
                PickupActionButton(
                    text = "菜鸟身份码页",
                    active = activeTab == PickupDebugTab.CAINIAO_IDENTITY,
                    modifier = Modifier.weight(1f),
                    onClick = { loadIdentityPage(PickupIdentityPage.CAINIAO) },
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PickupActionButton(
                    text = "淘宝待取页",
                    active = activeTab == PickupDebugTab.TAOBAO_WAITING,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        loadFixedPage(
                            PickupDebugTab.TAOBAO_WAITING,
                            PickupCodePolicy.TAOBAO_WAITING_PICKUP_URL,
                        )
                    },
                )
                PickupActionButton(
                    text = "组合取件码",
                    active = activeTab == PickupDebugTab.COMBINED,
                    modifier = Modifier.weight(1f),
                    onClick = openCombinedDialog,
                )
                PickupActionButton(
                    text = "驿收发 App",
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val launchIntent = context.packageManager
                            .getLaunchIntentForPackage(PickupCodePolicy.YISHOUFA_PACKAGE)
                        when (PickupCodePolicy.yishoufaLaunch(installed = launchIntent != null)) {
                            YishoufaLaunch.OPEN_APP -> {
                                try {
                                    launchIntent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    context.startActivity(launchIntent)
                                } catch (_: Exception) {
                                    notice = PickupNotice(YISHOUFA_INSTALL_HINT, error = true)
                                }
                            }

                            YishoufaLaunch.NEED_INSTALL ->
                                notice = PickupNotice(YISHOUFA_INSTALL_HINT, error = true)
                        }
                    },
                )
            }
        }
    }
}

private const val COMBINED_DIALOG_ID = "pickup.combined.station"

private class PickupWebViewHolder {
    var view: WebView? = null
}

private enum class PickupDebugTab {
    TAOBAO_IDENTITY,
    CAINIAO_IDENTITY,
    TAOBAO_WAITING,
    COMBINED,
}

private data class PickupNotice(val text: String, val error: Boolean)

@SuppressLint("SetJavaScriptEnabled")
private fun createPickupWebView(
    context: Context,
    onLoaded: () -> Unit,
    onMainFrameError: () -> Unit,
    onBlockedNavigation: () -> Unit,
    onRenderProcessGone: () -> Unit,
): WebView = WebView(context).apply {
    // 配置只有一份来源；这里只补取件码模式需要的显式收紧。
    WebViewProfile.apply(this)
    settings.apply {
        javaScriptEnabled = true
        domStorageEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        // target=_blank 不另开窗口，导航收回当前 WebView。
        setSupportMultipleWindows(false)
        javaScriptCanOpenWindowsAutomatically = false
    }
    CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)

    webViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(
            view: WebView,
            request: WebResourceRequest,
        ): Boolean {
            val decision = PickupCodePolicy.navigationDecision(request.url.toString())
            val blocked = decision != PickupNavigationDecision.ALLOW
            if (blocked) onBlockedNavigation()
            return blocked
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            onLoaded()
        }

        override fun onReceivedError(
            view: WebView?,
            request: WebResourceRequest?,
            error: android.webkit.WebResourceError?,
        ) {
            if (request?.isForMainFrame == true) onMainFrameError()
        }

        override fun onReceivedHttpError(
            view: WebView?,
            request: WebResourceRequest?,
            errorResponse: WebResourceResponse?,
        ) {
            val status = errorResponse?.statusCode ?: return
            if (request?.isForMainFrame == true && status >= 400) onMainFrameError()
        }

        override fun onRenderProcessGone(
            view: WebView?,
            detail: RenderProcessGoneDetail?,
        ): Boolean {
            // 由调用方拆掉已死实例并提示；返回 true 表示已接管，App 不崩溃。
            onRenderProcessGone()
            return true
        }
    }
    // 让官方页面的脚本弹窗正常工作；不实现 onCreateWindow，因为多窗口已关闭。
    webChromeClient = WebChromeClient()
    // 真机结论：默认淘宝页先登录淘宝才出码；菜鸟页由底部按钮切换。
    loadUrl(PickupCodePolicy.identityUrl(PickupCodePolicy.DEFAULT_IDENTITY_PAGE))
}

@Composable
private fun PickupTopBar(
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onClearLogin: () -> Unit,
) {
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 10.dp),
    ) {
        Row(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onBack)
                .padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            LineSvgIcon(
                pathData = LineIcons.CHEVRON_LEFT,
                color = AppColors.Ink2,
                size = 24.dp,
                strokeWidth = 1.8.dp,
            )
            Spacer(Modifier.width(2.dp))
            Text("我的", color = AppColors.Ink2, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
        Text(
            "官方身份码",
            color = AppColors.Ink,
            fontSize = 15.sp,
            fontWeight = FontWeight(650),
            letterSpacing = (-0.15).sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 110.dp),
        )
        Row(
            modifier = Modifier.align(Alignment.CenterEnd),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PickupTopAction("刷新", onRefresh)
            Spacer(Modifier.width(12.dp))
            PickupTopAction("清除登录", onClearLogin)
        }
    }
}

@Composable
private fun PickupTopAction(text: String, onClick: () -> Unit) {
    Text(
        text,
        color = AppColors.PrimaryInk,
        fontSize = 12.5.sp,
        fontWeight = FontWeight.Medium,
        modifier = Modifier
            .clip(RoundedCornerShape(7.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 5.dp, vertical = 4.dp),
    )
}

@Composable
private fun PickupFirstEntryHint(onDismiss: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(AppColors.PrimarySoft)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(18.dp)
                .clip(CircleShape)
                .background(AppColors.PrimaryInk.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "i",
                color = AppColors.PrimaryInk,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            "请在页面内登录淘宝，登录成功后才会显示身份码；切后台超过 60 秒会自动重载。",
            color = AppColors.PrimaryInk,
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            "知道了",
            color = AppColors.PrimaryInk,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .clip(RoundedCornerShape(7.dp))
                .clickable(onClick = onDismiss)
                .padding(horizontal = 4.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun PickupCombinedFallbackHint(onBackToTaobao: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(AppColors.PrimarySoft)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier = Modifier
                .size(18.dp)
                .clip(CircleShape)
                .background(AppColors.PrimaryInk.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                "i",
                color = AppColors.PrimaryInk,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            "组合页若只显示「请用淘宝扫一扫」或白屏，点右侧回淘宝页继续。",
            color = AppColors.PrimaryInk,
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
            modifier = Modifier.weight(1f),
        )
        Spacer(Modifier.width(8.dp))
        Text(
            "回淘宝页",
            color = AppColors.PrimaryInk,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier
                .clip(RoundedCornerShape(7.dp))
                .clickable(onClick = onBackToTaobao)
                .padding(horizontal = 4.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun PickupDialogAction(
    text: String,
    primary: Boolean = false,
    onClick: () -> Unit,
) {
    Text(
        text,
        color = if (primary) AppColors.PrimaryInk else AppColors.Ink2,
        fontSize = 14.sp,
        fontWeight = FontWeight.SemiBold,
        modifier = Modifier
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 8.dp),
    )
}

@Composable
private fun PickupNoticeRow(notice: PickupNotice, modifier: Modifier = Modifier) {
    val background = if (notice.error) AppColors.BadBg else AppColors.PrimarySoft
    val foreground = if (notice.error) AppColors.BadInk else AppColors.PrimaryInk
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .clip(RoundedCornerShape(12.dp))
            .background(background)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            modifier = Modifier
                .padding(top = 1.dp)
                .size(18.dp)
                .clip(CircleShape)
                .background(foreground.copy(alpha = 0.14f)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (notice.error) "!" else "i",
                color = foreground,
                fontSize = 11.sp,
                fontWeight = FontWeight.Bold,
            )
        }
        Spacer(Modifier.width(8.dp))
        Text(
            notice.text,
            color = foreground,
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun PickupActionButton(
    text: String,
    active: Boolean = false,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier
            .height(46.dp)
            .clip(shape)
            .background(if (active) AppColors.PrimarySoft else AppColors.Card)
            .border(1.dp, if (active) AppColors.Primary else AppColors.Line, shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text,
            color = if (active) AppColors.PrimaryInk else AppColors.Ink2,
            fontSize = 12.5.sp,
            fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
        )
    }
}
