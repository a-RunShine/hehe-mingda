package edu.swun.aci.app.ui.app.pickup.platform

import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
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
import androidx.compose.foundation.layout.padding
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.cardShadow
import edu.swun.aci.app.ui.app.pickup.ParcelStatus
import edu.swun.aci.app.ui.app.pickup.PickupClearOutcome
import edu.swun.aci.app.ui.app.pickup.PickupClipboardInspection
import edu.swun.aci.app.ui.app.pickup.PickupCodePolicy
import edu.swun.aci.app.ui.app.pickup.PickupImportOutcome
import edu.swun.aci.app.ui.app.pickup.PickupItem
import edu.swun.aci.app.ui.app.pickup.PickupMarkOutcome
import edu.swun.aci.app.ui.app.pickup.PickupState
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
) {
    val context = LocalContext.current
    val activity = context.findActivity()
    val popups = LocalPopupController.current
    val coordinator = remember(context.applicationContext) { PickupPlatform.coordinator(context) }
    val state by coordinator.state.collectAsState()
    val scope = rememberCoroutineScope()

    var notice by remember { mutableStateOf<HubNotice?>(null) }
    var pasteText by remember { mutableStateOf("") }

    // 页面（含内嵌官方网页）打开期间禁止系统截图与最近任务缩略图。
    DisposableEffect(activity) {
        activity?.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        onDispose { activity?.window?.clearFlags(WindowManager.LayoutParams.FLAG_SECURE) }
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
        val text = readClipboardText(context)
        if (text == null) {
            notice = HubNotice(CLIPBOARD_EMPTY_HINT, error = true)
            return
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

    Column(
        Modifier
            .fillMaxSize()
            .background(AppColors.Page)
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
                onPaste = ::openPasteDialog,
                onCheckClipboard = ::checkClipboard,
                onClear = ::confirmClear,
            )
            ActionCards(
                onOpenOfficial = onOpenOfficial,
                onOpenYishoufa = ::launchYishoufa,
            )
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
}

private const val PASTE_DIALOG_ID = "pickup.paste.notification"
private const val CLIPBOARD_DIALOG_ID = "pickup.clipboard.import"
private const val CLEAR_DIALOG_ID = "pickup.clear.confirm"

private const val YISHOUFA_INSTALL_HINT =
    "没找到驿收发 App。可以到应用商店安装，或在微信里搜索「驿收发」小程序后再出示身份码。"

private const val CLIPBOARD_EMPTY_HINT =
    "剪贴板里没有文字。先在短信或淘宝里复制一条带取件码的快递通知，再回来点「读取剪贴板」。"

/**
 * 前台读取剪贴板纯文本。
 *
 * 只在用户点「读取剪贴板」时调用，不做后台轮询；读到的内容不写日志。
 * Android 10+ 只允许前台应用读剪贴板，这个入口本来就只在页面前台可用。
 */
private fun readClipboardText(context: Context): String? {
    val manager = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        ?: return null
    val clip = manager.primaryClip ?: return null
    if (clip.itemCount <= 0) return null
    return try {
        clip.getItemAt(0).coerceToText(context)?.toString()?.takeIf { it.isNotBlank() }
    } catch (_: Exception) {
        null
    }
}

private data class HubNotice(val text: String, val error: Boolean)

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
            Text("‹", color = AppColors.Ink2, fontSize = 26.sp, fontWeight = FontWeight.Light)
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
                color = AppColors.PrimaryInk,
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
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            HubButton(
                text = "粘贴通知",
                primary = true,
                modifier = Modifier.weight(1f),
                onClick = onPaste,
            )
            HubButton(
                text = "一键清空",
                primary = false,
                destructive = true,
                modifier = Modifier.weight(1f),
                onClick = onClear,
            )
        }
        Spacer(Modifier.height(10.dp))
        HubButton(
            text = "读取剪贴板",
            primary = false,
            modifier = Modifier.fillMaxWidth(),
            onClick = onCheckClipboard,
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
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    val background = if (primary) AppColors.Primary else AppColors.Card
    val foreground = when {
        primary -> AppColors.OnPrimary
        destructive -> AppColors.BadInk
        else -> AppColors.Ink2
    }
    Box(
        modifier = modifier
            .height(44.dp)
            .clip(shape)
            .background(background)
            .border(1.dp, if (primary) AppColors.Primary else AppColors.Line, shape)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(text, color = foreground, fontSize = 13.5.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun ActionCards(
    onOpenOfficial: () -> Unit,
    onOpenYishoufa: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        HubActionCard(
            title = "官方身份码",
            subtitle = "打开官方网页出示身份码",
            modifier = Modifier.weight(1f),
            onClick = onOpenOfficial,
        )
        HubActionCard(
            title = "驿收发 App",
            subtitle = "未安装时提示去商店或小程序",
            modifier = Modifier.weight(1f),
            onClick = onOpenYishoufa,
        )
    }
}

@Composable
private fun HubActionCard(
    title: String,
    subtitle: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        modifier = modifier
            .height(82.dp)
            .clip(shape)
            .background(AppColors.Card)
            .border(1.dp, AppColors.CardLine, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                title,
                color = AppColors.Ink,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
            )
            Spacer(Modifier.height(4.dp))
            Text(
                subtitle,
                color = AppColors.Ink3,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                maxLines = 2,
            )
        }
        Text("›", color = AppColors.Chevron, fontSize = 18.sp)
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
        Text(
            notice.text,
            color = foreground,
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
            modifier = Modifier.weight(1f),
        )
    }
}

private fun Context.findActivity(): Activity? {
    var current: Context? = this
    while (current is ContextWrapper) {
        if (current is Activity) return current
        current = current.baseContext
    }
    return current as? Activity
}
