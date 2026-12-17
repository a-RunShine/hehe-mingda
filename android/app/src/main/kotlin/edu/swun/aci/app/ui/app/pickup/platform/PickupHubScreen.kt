package edu.swun.aci.app.ui.app.pickup.platform

import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.WindowManager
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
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
import edu.swun.aci.app.ui.app.cardShadow
import edu.swun.aci.app.ui.app.pickup.ClipboardReadResult
import edu.swun.aci.app.ui.app.pickup.OfficialIdentityCodeState
import edu.swun.aci.app.ui.app.pickup.ParcelStatus
import edu.swun.aci.app.ui.app.pickup.PickupClearOutcome
import edu.swun.aci.app.ui.app.pickup.PickupClipboardInspection
import edu.swun.aci.app.ui.app.pickup.PickupCodePolicy
import edu.swun.aci.app.ui.app.pickup.PickupIdentityTap
import edu.swun.aci.app.ui.app.pickup.PickupImportOutcome
import edu.swun.aci.app.ui.app.pickup.PickupItem
import edu.swun.aci.app.ui.app.pickup.PickupMarkOutcome
import edu.swun.aci.app.ui.app.pickup.PickupState
import edu.swun.aci.app.ui.app.pickup.PickupSyncOutcome
import edu.swun.aci.app.ui.app.pickup.ScopedSessionClearResult
import edu.swun.aci.app.ui.app.pickup.YishoufaLaunch
import edu.swun.aci.app.ui.app.popup.DialogRequest
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.app.ui.app.popup.PopupActionStyle
import kotlinx.coroutines.launch

/**
 * 「快递驿站」聚合页（仅 debuggable 包可见，见 [PickupCodePolicy.entryVisible]）。
 *
 * 页面只与 [edu.swun.aci.app.ui.app.pickup.PickupCoordinator] 交互：
 * 顶部两项统计、粘贴通知、一键清空、包裹记录列表与手动标已取都在协调器后面。
 * 中部「官方身份码」卡片通过 [onOpenOfficial] 交给根部打开已存在的官方 WebView
 * 流程；#12 之后把根部那段换成实时条码投影即可，列表与协调器不需要重写。
 *
 * 身份码等同取件凭据：整页保持 `FLAG_SECURE`，取件码默认打码，明文只在用户
 * 点开单条时临时显示。
 */
@Composable
fun PickupHubScreen(
    onBack: () -> Unit,
    onOpenOfficial: () -> Unit,
    /** 系统分享带进来的纯文本；只在 debuggable 包由根部传入。 */
    sharedText: String? = null,
    /** 分享文本已经交给协调器：根部据此清掉一次性状态，避免重组再导入。 */
    onSharedTextConsumed: () -> Unit = {},
    zoomOpen: Boolean = false,
    onOpenZoom: () -> Unit = {},
    onCloseZoom: () -> Unit = {},
) {
    val context = LocalContext.current
    val activity = context.findPickupActivity()
    val popups = LocalPopupController.current
    // 身份码投影桥：离屏加载官方淘宝页，卡片只读它给出的实时状态。
    val identityBridge = remember(context) { TaobaoIdentityWebBridge(context) }
    val coordinator = remember(context, identityBridge) {
        PickupPlatform.coordinator(context, identityBridge)
    }
    val state by coordinator.state.collectAsState()
    val identity by coordinator.officialIdentity.collectAsState()
    val scope = rememberCoroutineScope()

    var notice by remember { mutableStateOf<HubNotice?>(null) }
    var pasteText by remember { mutableStateOf("") }
    // 同步进行中：按钮显示加载态并挡住重复点击，避免并发请求互相覆盖结果。
    var syncing by remember { mutableStateOf(false) }

    // 页面（含内嵌官方网页）打开期间禁止系统截图与最近任务缩略图。
    DisposableEffect(activity) {
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
    }

    // 切后台 / 回前台的 60 秒判定与官方 WebView 的暂停、重载都交给协调器。
    val lifecycleOwner = activity as? LifecycleOwner
    DisposableEffect(lifecycleOwner, coordinator) {
        val owner = lifecycleOwner ?: return@DisposableEffect onDispose { }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE ->
                    coordinator.onHostPaused(SystemClock.elapsedRealtime())

                Lifecycle.Event.ON_RESUME ->
                    coordinator.onHostResumed(SystemClock.elapsedRealtime())

                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose { owner.lifecycle.removeObserver(observer) }
    }

    // 离开驿站页时释放并销毁受控 WebView；与 AndroidView.onRelease 重复调用也安全。
    DisposableEffect(coordinator) {
        onDispose { coordinator.release() }
    }

    LaunchedEffect(coordinator) { coordinator.load() }

    // 系统分享：直接导入并给出结果。原文只在内存里过一遍，不写日志、不落盘。
    // 先等导入完成再通知消费：消费会改变 sharedText 键并取消本 effect，
    // 反过来先消费会在写盘中途把导入协程取消掉。
    LaunchedEffect(sharedText, coordinator) {
        val text = sharedText ?: return@LaunchedEffect
        notice = importFeedback(coordinator.importSharedText(text))
        onSharedTextConsumed()
    }

    fun checkClipboard() {
        val read = readClipboardText(context)
        val text = when (read) {
            // 读失败是可重试的错误，不能伪装成「剪贴板里没有文字」。
            is ClipboardReadResult.Failed -> {
                notice = HubNotice("没能读取剪贴板，请再点一次「读取剪贴板」试试。", error = true)
                return
            }

            ClipboardReadResult.Empty -> {
                notice = HubNotice(CLIPBOARD_EMPTY_HINT, error = true)
                return
            }

            is ClipboardReadResult.Text -> read.text
        }
        scope.launch {
            when (val inspected = coordinator.inspectClipboard(text)) {
                is PickupClipboardInspection.Actionable -> popups.show(
                    DialogRequest(
                        objectId = CLIPBOARD_DIALOG_ID,
                        title = "剪贴板里有取件码",
                        message = "识别到 ${inspected.parcels.size} 条新的取件码。" +
                            "导入后会加密保存在本机，重复的取件码会自动去掉。",
                        confirmLabel = "导入",
                        dismissLabel = "忽略",
                        onConfirm = {
                            scope.launch {
                                notice = importFeedback(coordinator.importSharedText(text))
                            }
                        },
                        onCancel = {
                            scope.launch { coordinator.dismissClipboard(inspected.parcels) }
                        },
                    ),
                )

                is PickupClipboardInspection.AlreadyKnown ->
                    notice = HubNotice("剪贴板里的取件码之前都存过或忽略过，不会重复添加。", error = false)

                PickupClipboardInspection.Empty ->
                    notice = HubNotice(CLIPBOARD_EMPTY_HINT, error = true)

                PickupClipboardInspection.Unrecognized ->
                    notice = HubNotice(
                        "剪贴板里没认出取件码。复制带「取件码」字样的快递通知后再试。",
                        error = true,
                    )

                PickupClipboardInspection.TooLong ->
                    notice = HubNotice("剪贴板文字太长，没有读取。请只复制单条快递通知。", error = true)
            }
        }
    }

    // 手动同步：复用已登录的官方待取页提取待取包裹。`syncing` 在协程结束前一直为真，
    // 双击不会再发起第二次请求；协调器内部另有互斥锁兜底。
    fun runSync() {
        if (syncing) return
        syncing = true
        scope.launch {
            try {
                notice = syncFeedback(coordinator.sync(), openOfficial = onOpenOfficial)
            } finally {
                syncing = false
            }
        }
    }

    fun openPasteDialog() {
        pasteText = ""
        popups.show(
            DialogRequest(
                objectId = PASTE_DIALOG_ID,
                title = "粘贴快递通知",
                message = "把短信或淘宝里的取件通知原文粘进来，App 只在本地解析取件码。",
                confirmLabel = "导入",
                dismissLabel = "取消",
                onConfirm = {
                    val text = pasteText
                    pasteText = ""
                    scope.launch {
                        notice = importFeedback(coordinator.importNotification(text))
                    }
                },
                onCancel = { pasteText = "" },
                body = {
                    Column(
                        Modifier
                            .fillMaxWidth()
                            .padding(start = 24.dp, end = 24.dp, bottom = 4.dp),
                    ) {
                        OutlinedTextField(
                            value = pasteText,
                            onValueChange = { pasteText = it },
                            label = { Text("快递通知原文") },
                            placeholder = { Text("例如：取件码：0000，请到南区驿站取件。") },
                            minLines = 4,
                            maxLines = 8,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            "只在本地解析，不会上传；取件码加密保存在本机。",
                            color = AppColors.Ink4,
                            fontSize = 11.5.sp,
                            lineHeight = 16.sp,
                            modifier = Modifier.padding(top = 6.dp),
                        )
                    }
                },
            ),
        )
    }

    fun confirmClear() {
        popups.show(
            DialogRequest(
                objectId = CLEAR_DIALOG_ID,
                title = "清空本机包裹记录？",
                message = "会删除本机保存的全部包裹记录，并清除淘宝 / 菜鸟 / 天猫 / 支付宝 / " +
                    "阿里巴巴的网页登录状态。校园教务登录不受影响。",
                confirmLabel = "清空",
                dismissLabel = "取消",
                confirmStyle = PopupActionStyle.DESTRUCTIVE,
                onConfirm = {
                    scope.launch { notice = clearFeedback(coordinator.clearAll()) }
                },
            ),
        )
    }

    fun launchYishoufa() {
        val launchIntent = context.packageManager
            .getLaunchIntentForPackage(PickupCodePolicy.YISHOUFA_PACKAGE)
        when (PickupCodePolicy.yishoufaLaunch(installed = launchIntent != null)) {
            YishoufaLaunch.OPEN_APP -> {
                try {
                    launchIntent?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    context.startActivity(launchIntent)
                } catch (_: Exception) {
                    notice = HubNotice(YISHOUFA_INSTALL_HINT, error = true)
                }
            }

            YishoufaLaunch.NEED_INSTALL ->
                notice = HubNotice(YISHOUFA_INSTALL_HINT, error = true)
        }
    }

    Box(
        Modifier
            .fillMaxSize()
            .background(AppColors.Page),
    ) {
        Column(
            Modifier
                .fillMaxSize()
                .statusBarsPadding(),
        ) {
            HubTopBar(onBack)
            Box(Modifier.fillMaxWidth().height(1.dp).background(AppColors.Line))

            Column(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SummaryCard(
                    state = state,
                    syncing = syncing,
                    onSync = ::runSync,
                    onPaste = ::openPasteDialog,
                    onCheckClipboard = ::checkClipboard,
                    onClear = ::confirmClear,
                )
                IdentityCodeCard(
                    identity = identity,
                    onTap = {
                        when (coordinator.identityTap()) {
                            PickupIdentityTap.ZOOM_PROJECTED_BARCODE -> onOpenZoom()
                            PickupIdentityTap.OPEN_OFFICIAL_WEB -> onOpenOfficial()
                        }
                    },
                    onOpenOfficial = onOpenOfficial,
                )
                YishoufaActionCard(onOpen = ::launchYishoufa)
                notice?.let { HubNoticeRow(it) }
                if (state.corrupt) {
                    HubNoticeRow(
                        HubNotice(
                            "本机包裹记录损坏，已从空白状态开始。可以点「一键清空」重置本地存储后再导入。",
                            error = true,
                        ),
                    )
                }
                ParcelList(
                    state = state,
                    onToggle = { id -> scope.launch { coordinator.toggleReveal(id) } },
                    onMarkPickedUp = { id ->
                        scope.launch { notice = markFeedback(coordinator.markPickedUp(id)) }
                    },
                )
                Spacer(Modifier.navigationBarsPadding().height(24.dp))
            }
        }

        // 受控官方身份码页在离屏容器里渲染：条码由官方页面自己刷新，卡片只投影结果。
        // 容器裁到 1dp，WebView 按手机宽度排版但画在容器外，既不影响布局也不接收触摸。
        Box(
            Modifier
                .align(Alignment.BottomEnd)
                .size(1.dp)
                .clipToBounds(),
        ) {
            AndroidView(
                modifier = Modifier
                    .requiredSize(width = 360.dp, height = 640.dp)
                    .offset(x = (-4_000).dp),
                factory = { identityBridge.ensureWebView() },
                onRelease = { identityBridge.release() },
            )
        }

        // 原生全屏大码页盖在驿站页之上；驿站页保持组合，官方页面继续按自身周期刷新。
        // 返回键统一由根部的 AppRoot 处理，这里只负责显示与关闭按钮。
        if (zoomOpen) {
            PickupBarcodeZoom(
                imageBytes = (identity as? OfficialIdentityCodeState.Ready)?.imageBytes,
                identity = identity,
                onClose = onCloseZoom,
            )
        }
    }
}

private const val PASTE_DIALOG_ID = "pickup.paste.notification"
private const val CLIPBOARD_DIALOG_ID = "pickup.clipboard.import"
private const val CLEAR_DIALOG_ID = "pickup.clear.confirm"

private const val CLIPBOARD_EMPTY_HINT =
    "剪贴板里没有文字。先在短信或淘宝里复制一条带取件码的快递通知，再回来点「读取剪贴板」。"

/**
 * 前台读取剪贴板纯文本。
 *
 * 只在用户点「读取剪贴板」时调用，不做后台轮询；读到的内容不写日志。
 * Android 10+ 只允许前台应用读剪贴板，这个入口本来就只在页面前台可用。
 * 读失败（没权限 / 被系统拒绝）与空剪贴板分开返回，不互相伪装。
 */
private fun readClipboardText(context: Context): ClipboardReadResult {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        ?: return ClipboardReadResult.Failed
    val clip = try {
        manager.primaryClip
    } catch (_: SecurityException) {
        return ClipboardReadResult.Failed
    } catch (_: Exception) {
        return ClipboardReadResult.Failed
    } ?: return ClipboardReadResult.Empty
    if (clip.itemCount <= 0) return ClipboardReadResult.Empty
    return try {
        ClipboardReadResult.ofText(clip.getItemAt(0).coerceToText(context)?.toString())
    } catch (_: SecurityException) {
        ClipboardReadResult.Failed
    } catch (_: Exception) {
        ClipboardReadResult.Failed
    }
}

private data class HubNotice(
    val text: String,
    val error: Boolean,
    /** 可选的一键兜底动作，例如同步失败时「打开官方网页」。 */
    val actionLabel: String? = null,
    val action: (() -> Unit)? = null,
)

/**
 * 同步结果 → 状态提示。
 *
 * [PickupSyncOutcome.Synced] 即使提取到 0 条也算成功；缺失的旧待取记录只用文字提示
 * 用户手动确认，绝不暗示它们已被自动标为已取。登录 / 风控 / 提取失败都给出
 * 「打开官方网页」的兜底按钮，并说明还能用粘贴或剪贴板补录。
 */
private fun syncFeedback(
    outcome: PickupSyncOutcome,
    openOfficial: () -> Unit,
): HubNotice = when (outcome) {
    is PickupSyncOutcome.Synced -> HubNotice(
        text = syncedMessage(outcome),
        error = false,
    )

    PickupSyncOutcome.LoginRequired -> HubNotice(
        text = "还没在官方页面登录淘宝，没能同步待取包裹。先打开官方网页登录；" +
            "也可以先用「粘贴通知」或「读取剪贴板」补录取件码。",
        error = true,
        actionLabel = "打开官方网页",
        action = openOfficial,
    )

    PickupSyncOutcome.ChallengeRequired -> HubNotice(
        text = "淘宝要求滑块或安全验证，这次同步被拦下了。打开官方网页完成验证后再同步。",
        error = true,
        actionLabel = "打开官方网页",
        action = openOfficial,
    )

    is PickupSyncOutcome.Failed -> HubNotice(
        text = "没能从官方待取页提取包裹：" +
            edu.swun.aci.app.ui.app.pickup.PickupOfficialConfig.waitingFailureHint(outcome.reason) +
            "。可以打开官方网页确认，或用粘贴 / 读取剪贴板补录。",
        error = true,
        actionLabel = "打开官方网页",
        action = openOfficial,
    )

    is PickupSyncOutcome.StoreFailed -> HubNotice(
        text = "已从官方页拉到待取包裹，但本地保存失败，记录没有写入。请稍后再同步一次。",
        error = true,
    )
}

private fun syncedMessage(outcome: PickupSyncOutcome.Synced): String = buildString {
    append(
        when {
            outcome.added > 0 && outcome.duplicates > 0 ->
                "已同步 ${outcome.added} 条待取包裹，另有 ${outcome.duplicates} 条之前已经存过。"

            outcome.added > 0 ->
                "已同步 ${outcome.added} 条待取包裹。"

            outcome.totalExtracted > 0 ->
                "同步完成：官方页这次的 ${outcome.totalExtracted} 条待取包裹之前都已经存过。"

            else ->
                "同步完成：官方待取页当前没有待取包裹。"
        },
    )
    if (outcome.missingPendingCount > 0) {
        append(
            "本机还有 ${outcome.missingPendingCount} 条之前记录的待取包裹这次没出现在官方列表里，" +
                "已保持待取、不会自动标为已取；取件后请手动确认。",
        )
    }
    if (outcome.secondaryWarning) {
        append("官方页的次要营销 / 弹窗请求超时了，不影响包裹列表。")
    }
}

private fun importFeedback(outcome: PickupImportOutcome): HubNotice = when (outcome) {
    is PickupImportOutcome.Imported -> when {
        outcome.added > 0 && outcome.duplicates > 0 ->
            HubNotice(
                "已保存 ${outcome.added} 条待取包裹，另外 ${outcome.duplicates} 条之前已经存过。",
                error = false,
            )

        outcome.added > 0 ->
            HubNotice("已保存 ${outcome.added} 条待取包裹。", error = false)

        else -> HubNotice("这条通知里的取件码之前都存过了。", error = false)
    }

    PickupImportOutcome.EmptyText ->
        HubNotice("先粘贴一条快递通知，再点「导入」。", error = true)

    PickupImportOutcome.Unrecognized ->
        HubNotice("没认出取件码。请粘贴带「取件码」字样的快递通知原文。", error = true)

    PickupImportOutcome.InputTooLong ->
        HubNotice("这条内容太长，没有导入。请只粘贴单条快递通知。", error = true)

    is PickupImportOutcome.StoreFailed ->
        HubNotice("本地保存失败，请稍后再试。", error = true)
}

private fun markFeedback(outcome: PickupMarkOutcome): HubNotice = when (outcome) {
    PickupMarkOutcome.MARKED -> HubNotice("已标为已取。", error = false)
    PickupMarkOutcome.ALREADY_PICKED_UP -> HubNotice("这条已经是已取。", error = false)
    PickupMarkOutcome.NOT_FOUND -> HubNotice("找不到这条记录，可能已经被清空了。", error = true)
    PickupMarkOutcome.STORE_FAILED -> HubNotice("本地保存失败，状态没有改动。", error = true)
}

private fun clearFeedback(outcome: PickupClearOutcome): HubNotice = when (outcome) {
    is PickupClearOutcome.RecordsFailed ->
        HubNotice("本机包裹记录没清掉，请再试一次。", error = true)

    is PickupClearOutcome.Cleared -> when (outcome.sessions) {
        ScopedSessionClearResult.Cleared ->
            HubNotice("已清空本机包裹记录，并清除了淘宝 / 菜鸟登录状态。", error = false)

        is ScopedSessionClearResult.Failed ->
            HubNotice("包裹记录已清空，但淘宝 / 菜鸟登录状态没清干净，可以稍后重试。", error = true)
    }
}

@Composable
private fun HubTopBar(onBack: () -> Unit) {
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
            "快递驿站",
            color = AppColors.Ink,
            fontSize = 15.sp,
            fontWeight = FontWeight(650),
            letterSpacing = (-0.15).sp,
            textAlign = TextAlign.Center,
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 110.dp),
        )
    }
}

@Composable
private fun SummaryCard(
    state: PickupState,
    syncing: Boolean,
    onSync: () -> Unit,
    onPaste: () -> Unit,
    onCheckClipboard: () -> Unit,
    onClear: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .cardShadow(shape, 10.dp)
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .padding(16.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            CountBlock(
                label = "待取",
                count = state.pendingCount,
                // 待取是状态语义（与 StatusPill 的琥珀一致），不是可操作控件，
                // 不用品牌红，避免与「当前时段」高亮混淆。
                color = AppColors.WarnInk,
                modifier = Modifier.weight(1f),
            )
            Box(Modifier.width(1.dp).height(42.dp).background(AppColors.Line))
            CountBlock(
                label = "已取",
                count = state.pickedUpCount,
                color = AppColors.OkInk,
                modifier = Modifier.weight(1f).padding(start = 18.dp),
            )
        }
        Spacer(Modifier.height(14.dp))
        HubButton(
            text = if (syncing) "正在同步官方待取页…" else "同步待取包裹",
            primary = true,
            enabled = !syncing,
            modifier = Modifier.fillMaxWidth(),
            onClick = onSync,
        )
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HubButton(
                text = "粘贴通知",
                primary = false,
                enabled = !syncing,
                modifier = Modifier.weight(1f),
                onClick = onPaste,
            )
            HubButton(
                text = "读取剪贴板",
                primary = false,
                enabled = !syncing,
                modifier = Modifier.weight(1f),
                onClick = onCheckClipboard,
            )
        }
        Spacer(Modifier.height(10.dp))
        HubButton(
            text = "一键清空",
            primary = false,
            destructive = true,
            enabled = !syncing,
            modifier = Modifier.fillMaxWidth(),
            onClick = onClear,
        )
    }
}

@Composable
private fun CountBlock(
    label: String,
    count: Int,
    color: androidx.compose.ui.graphics.Color,
    modifier: Modifier = Modifier,
) {
    Column(modifier) {
        Row(verticalAlignment = Alignment.Bottom) {
            Text(
                count.toString(),
                color = color,
                fontSize = 34.sp,
                fontWeight = FontWeight(700),
                letterSpacing = (-0.5).sp,
            )
            Spacer(Modifier.width(6.dp))
            Text(
                label,
                color = AppColors.Ink3,
                fontSize = 12.5.sp,
                modifier = Modifier.padding(bottom = 5.dp),
            )
        }
    }
}

@Composable
private fun HubButton(
    text: String,
    primary: Boolean,
    modifier: Modifier = Modifier,
    destructive: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    val background = when {
        !enabled -> AppColors.Sel
        primary -> AppColors.Primary
        else -> AppColors.Card
    }
    val foreground = when {
        !enabled -> AppColors.Ink4
        primary -> AppColors.OnPrimary
        destructive -> AppColors.BadInk
        else -> AppColors.Ink2
    }
    Box(
        modifier = modifier
            .height(44.dp)
            .clip(shape)
            .background(background)
            .border(1.dp, if (enabled && primary) AppColors.Primary else AppColors.Line, shape)
            .clickable(enabled = enabled, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = foreground, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
    }
}

/**
 * 淘宝「身份码」卡片：就绪时投影官方条码，其余状态如实提示并降级到官方网页。
 *
 * 点击规则由协调器的 [PickupIdentityTap] 决定；标题右侧始终留一个「官方网页」出口，
 * 方便用户在任何状态下自己回官方页面刷新或改用菜鸟 / 组合取件码页。
 */
@Composable
private fun IdentityCodeCard(
    identity: OfficialIdentityCodeState,
    onTap: () -> Unit,
    onOpenOfficial: () -> Unit,
) {
    val shape = RoundedCornerShape(20.dp)
    val ready = identity as? OfficialIdentityCodeState.Ready
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .cardShadow(shape, 10.dp)
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .clickable(onClick = onTap)
            .padding(16.dp),
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    "淘宝身份码",
                    color = AppColors.Ink,
                    fontSize = 15.sp,
                    fontWeight = FontWeight(650),
                )
                Spacer(Modifier.height(3.dp))
                Text(
                    identityHint(identity),
                    color = identityHintColor(identity),
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
            Text(
                "官方网页",
                color = AppColors.PrimaryInk,
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier
                    .clip(RoundedCornerShape(8.dp))
                    .clickable(onClick = onOpenOfficial)
                    .padding(horizontal = 8.dp, vertical = 6.dp),
            )
        }
        Spacer(Modifier.height(12.dp))
        if (ready != null) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(AppColors.BarcodeCanvas)
                    .padding(horizontal = 12.dp, vertical = 14.dp),
                contentAlignment = Alignment.Center,
            ) {
                PickupBarcodeImage(
                    imageBytes = ready.imageBytes,
                    modifier = Modifier.fillMaxWidth().height(120.dp),
                )
            }
            Spacer(Modifier.height(8.dp))
            Text(
                "点击条码进入全屏大码页；屏幕亮度会自动调到最高并保持常亮。",
                color = AppColors.Ink3,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
            )
        } else {
            // 错误 / 警告态带图标徽：状态不能只靠文字颜色表达。
            // 未登录与风控是警告（`i`），投影失败是错误（`!`），与提示条约定一致。
            val error = identity is OfficialIdentityCodeState.ProjectionFailed
            val foreground = if (error) AppColors.BadInk else AppColors.PrimaryInk
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(AppColors.Sel)
                    .padding(horizontal = 12.dp, vertical = 16.dp),
            ) {
                Row(verticalAlignment = Alignment.Top) {
                    StatusBadge(error = error, foreground = foreground)
                    Spacer(Modifier.width(8.dp))
                    Text(
                        identityFallbackHint(identity),
                        color = AppColors.Ink2,
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        modifier = Modifier.weight(1f),
                    )
                }
            }
        }
    }
}

private fun identityHint(state: OfficialIdentityCodeState): String = when (state) {
    OfficialIdentityCodeState.Loading -> "正在从官方页面读取…"
    is OfficialIdentityCodeState.Ready -> "官方条码已就绪"
    OfficialIdentityCodeState.LoginRequired -> "需要登录淘宝"
    OfficialIdentityCodeState.ChallengeRequired -> "需要完成安全验证"
    is OfficialIdentityCodeState.ProjectionFailed -> "条码投影失败"
}

private fun identityHintColor(state: OfficialIdentityCodeState): Color = when (state) {
    is OfficialIdentityCodeState.Ready -> AppColors.OkInk
    OfficialIdentityCodeState.LoginRequired,
    OfficialIdentityCodeState.ChallengeRequired,
    -> AppColors.WarnInk

    is OfficialIdentityCodeState.ProjectionFailed -> AppColors.BadInk
    OfficialIdentityCodeState.Loading -> AppColors.Ink3
}

internal fun identityFallbackHint(state: OfficialIdentityCodeState): String = when (state) {
    OfficialIdentityCodeState.Loading ->
        "正在等官方页面出码。首次进入需要先登录淘宝，通常要几秒。"

    OfficialIdentityCodeState.LoginRequired ->
        "还没在官方页面登录淘宝。点击卡片打开官方网页，登录成功后再回来查看条码。"

    OfficialIdentityCodeState.ChallengeRequired ->
        "官方页面要求滑块或安全验证。点击卡片去官方网页完成验证，再回来展示条码。"

    is OfficialIdentityCodeState.ProjectionFailed ->
        PickupCodePolicy.identityFailureHint(state.reason) +
            "。点击卡片打开官方网页出示身份码。"

    is OfficialIdentityCodeState.Ready -> ""
}

@Composable
private fun YishoufaActionCard(onOpen: () -> Unit) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .clickable(onClick = onOpen)
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                "驿收发 App",
                color = AppColors.Ink,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "黄色告示牌那套系统；未安装时提示去应用商店或微信小程序。",
                color = AppColors.Ink3,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
            )
        }
        LineSvgIcon(
            pathData = LineIcons.CHEVRON_RIGHT,
            color = AppColors.Chevron,
            size = 18.dp,
            strokeWidth = 1.8.dp,
        )
    }
}

@Composable
private fun ParcelList(
    state: PickupState,
    onToggle: (String) -> Unit,
    onMarkPickedUp: (String) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "包裹记录",
                color = AppColors.Ink,
                fontSize = 15.sp,
                fontWeight = FontWeight(650),
                modifier = Modifier.weight(1f),
            )
            PlatformChip("淘宝")
        }
        Spacer(Modifier.height(8.dp))
        if (state.items.isEmpty()) {
            EmptyParcelCard()
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                state.items.forEach { item ->
                    ParcelCard(
                        item = item,
                        onToggle = { onToggle(item.id) },
                        onMarkPickedUp = { onMarkPickedUp(item.id) },
                    )
                }
            }
        }
    }
}

@Composable
private fun PlatformChip(text: String) {
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(AppColors.Sel)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(text, color = AppColors.Ink3, fontSize = 11.5.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
private fun EmptyParcelCard() {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .padding(16.dp),
    ) {
        Text("还没有包裹记录", color = AppColors.Ink, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(4.dp))
        Text(
            "点上方「粘贴通知」或「读取剪贴板」，把带取件码的快递短信或通知存进来。" +
                "也可以在其他应用里选中通知，用系统分享发到本应用。",
            color = AppColors.Ink3,
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
        )
    }
}

@Composable
private fun ParcelCard(
    item: PickupItem,
    onToggle: () -> Unit,
    onMarkPickedUp: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .padding(14.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(8.dp))
                .clickable(onClick = onToggle)
                .padding(vertical = 2.dp),
            verticalAlignment = Alignment.Top,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        item.displayCode,
                        color = AppColors.Ink,
                        fontSize = 22.sp,
                        fontWeight = FontWeight(700),
                        letterSpacing = 1.2.sp,
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        if (item.masked) "点击显示" else "点击隐藏",
                        color = AppColors.Ink4,
                        fontSize = 11.sp,
                    )
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    summaryOf(item),
                    color = AppColors.Ink3,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                )
            }
            StatusPill(item.status)
        }
        if (item.status == ParcelStatus.PENDING) {
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                Text(
                    "标为已取",
                    color = AppColors.PrimaryInk,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(8.dp))
                        .clickable(onClick = onMarkPickedUp)
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                )
            }
        }
    }
}

private fun summaryOf(item: PickupItem): String =
    listOfNotNull(item.station, item.courier)
        .filter { it.isNotBlank() }
        .joinToString(" · ")
        .ifBlank { "淘宝包裹" }

@Composable
private fun StatusPill(status: ParcelStatus) {
    val background = if (status == ParcelStatus.PENDING) AppColors.WarnBg else AppColors.OkBg
    val foreground = if (status == ParcelStatus.PENDING) AppColors.WarnInk else AppColors.OkInk
    val text = if (status == ParcelStatus.PENDING) "待取" else "已取"
    Box(
        modifier = Modifier
            .clip(CircleShape)
            .background(background)
            .padding(horizontal = 10.dp, vertical = 4.dp),
    ) {
        Text(text, color = foreground, fontSize = 11.5.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun HubNoticeRow(notice: HubNotice) {
    val background = if (notice.error) AppColors.BadBg else AppColors.PrimarySoft
    val foreground = if (notice.error) AppColors.BadInk else AppColors.PrimaryInk
    Row(
        modifier = Modifier
            .fillMaxWidth()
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
        Column(Modifier.weight(1f)) {
            Text(
                notice.text,
                color = foreground,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
            )
            val actionLabel = notice.actionLabel
            val action = notice.action
            if (actionLabel != null && action != null) {
                Spacer(Modifier.height(6.dp))
                Text(
                    actionLabel,
                    color = foreground,
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .clip(RoundedCornerShape(7.dp))
                        .clickable(onClick = action)
                        .padding(horizontal = 4.dp, vertical = 4.dp),
                )
            }
        }
    }
}
