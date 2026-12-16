package edu.swun.aci.app.ui.app

import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import edu.swun.aci.app.report.IssueReportBuilder
import edu.swun.aci.app.report.IssueReportBuilder.IssueReportInput
import edu.swun.aci.app.ui.app.popup.DialogRequest
import edu.swun.aci.app.ui.app.popup.LocalPopupController
import edu.swun.aci.app.ui.app.popup.PopupEntry
import java.io.File

/**
 * 问题上报预览弹窗（#346）：
 *  - 展示已脱敏预览并支持用户手动编辑；
 *  - 默认不附带定位坐标与具体教室名，需用户显式勾选；
 *  - 提供「复制」「分享文件」「打开 GitHub Issue」（固定指向 `a-RunShine/hehe-mingda`）；
 *  - 无网络时暂存本地，用户确认前不发任何网络请求。
 */
@Composable
fun IssueReportDialog(
    baseInput: IssueReportInput,
    onMessage: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val popups = LocalPopupController.current
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val pendingDir = remember(context) { File(context.filesDir, "pending-issue-reports") }
    var pendingFiles by remember(baseInput) {
        mutableStateOf(IssueReportBuilder.loadPendingReports(pendingDir))
    }
    var includeLocation by remember(baseInput) { mutableStateOf(false) }
    var previewText by remember(baseInput) {
        mutableStateOf(IssueReportBuilder.buildPreviewText(baseInput.copy(includeLocationInfo = false)))
    }
    // 用户手动编辑过或载入过离线报告后，切换定位勾选不再全量覆盖预览文本。
    var userEdited by remember(baseInput) { mutableStateOf(false) }
    var loadedFromPending by remember(baseInput) { mutableStateOf(false) }
    // 已载入但尚未提交的暂存文件：保留到「打开 GitHub Issue」「分享文件」或手动删除后再清理。
    var loadedPending by remember(baseInput) { mutableStateOf<File?>(null) }
    fun clearLoadedPending() {
        val pending = loadedPending ?: return
        runCatching { pending.delete() }
        pendingFiles = IssueReportBuilder.loadPendingReports(pendingDir)
        loadedPending = null
    }

    val request = DialogRequest(
        objectId = "issue-report-dialog",
        title = "上报问题（脱敏预览）",
        confirmLabel = null,
        dismissLabel = null,
        entry = PopupEntry.VISIBLE_TRIGGER,
        onConfirm = {},
        onCancel = onDismiss,
        body = {
            Column(modifier = Modifier.fillMaxWidth()) {
                if (pendingFiles.isNotEmpty()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(AppColors.Sel)
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Text(
                            "离线暂存报告：${pendingFiles.size} 份",
                            color = AppColors.Ink2,
                            fontSize = 12.sp,
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                            Text(
                                "载入",
                                color = AppColors.PrimaryInk,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.clickable {
                                    val latest = pendingFiles.firstOrNull() ?: return@clickable
                                    val loaded = runCatching { latest.readText(Charsets.UTF_8) }.getOrNull()
                                    if (loaded != null) {
                                        previewText = loaded
                                        // 暂存的是保存当时的完整预览：文本里有定位行就把勾选框回填成已勾选，
                                        // 避免「勾选框显示默认关闭、文本其实带着坐标」。
                                        includeLocation = loaded.contains("- 教室:") ||
                                            loaded.contains("- 坐标:")
                                        userEdited = false
                                        loadedFromPending = true
                                        loadedPending = latest
                                        onMessage("已载入离线暂存报告，提交或分享后才会清理该文件")
                                    }
                                },
                            )
                            Text(
                                "删除",
                                color = AppColors.Ink3,
                                fontSize = 12.sp,
                                modifier = Modifier.clickable {
                                    val latest = pendingFiles.firstOrNull() ?: return@clickable
                                    runCatching { latest.delete() }
                                    if (loadedPending == latest) loadedPending = null
                                    pendingFiles = IssueReportBuilder.loadPendingReports(pendingDir)
                                },
                            )
                        }
                    }
                    Spacer(Modifier.height(8.dp))
                }
                Text(
                    "提交前可自行检查并编辑；姓名、学号、Cookie、Token、TOTP 种子均已自动打码。",
                    color = AppColors.Ink3,
                    fontSize = 12.sp,
                )
                Spacer(Modifier.height(8.dp))
                fun applyLocationToggle(checked: Boolean) {
                    includeLocation = checked
                    if (IssueReportEditPolicy.shouldRebuildPreview(userEdited, loadedFromPending)) {
                        previewText = IssueReportBuilder.buildPreviewText(
                            baseInput.copy(includeLocationInfo = checked),
                        )
                    } else {
                        // 已编辑 / 已载入：保留用户内容，不覆盖预览文本。
                        onMessage("已保留你编辑过的内容；如需更新定位信息，请手动修改预览文本")
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { applyLocationToggle(!includeLocation) }
                        .padding(vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(
                        checked = includeLocation,
                        onCheckedChange = { checked -> applyLocationToggle(checked) },
                    )
                    Text(
                        "附带定位坐标与教室名（默认关闭）",
                        color = AppColors.Ink2,
                        fontSize = 13.sp,
                    )
                }
                Spacer(Modifier.height(6.dp))
                OutlinedTextField(
                    value = previewText,
                    onValueChange = {
                        previewText = it
                        userEdited = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 160.dp, max = 260.dp),
                )
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(AppColors.Sel)
                            .clickable {
                                val text = IssueReportBuilder.scrubReportText(previewText)
                                clipboard.setText(AnnotatedString(text))
                                onMessage("已复制脱敏诊断文本")
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("复制", color = AppColors.Ink, fontSize = 13.sp)
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 40.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(AppColors.Sel)
                            .clickable {
                                val text = IssueReportBuilder.scrubReportText(previewText)
                                val shareFile = File(context.cacheDir, "hehe-mingda-report.txt")
                                shareFile.writeText(text, Charsets.UTF_8)
                                val uri = runCatching {
                                    FileProvider.getUriForFile(
                                        context,
                                        context.packageName + ".fileprovider",
                                        shareFile,
                                    )
                                }.getOrNull()
                                val intent = Intent(Intent.ACTION_SEND).apply {
                                    type = "text/plain"
                                    putExtra(Intent.EXTRA_TEXT, text)
                                    if (uri != null) {
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                }
                                runCatching {
                                    context.startActivity(Intent.createChooser(intent, "分享脱敏诊断日志"))
                                }.onSuccess {
                                    // 分享已真正拉起：此时才清理载入过的暂存文件。
                                    clearLoadedPending()
                                }.onFailure {
                                    onMessage("无法启动分享，载入的暂存报告仍保留")
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("分享文件", color = AppColors.Ink, fontSize = 13.sp)
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 42.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(AppColors.Sel)
                            .clickable { onDismiss() },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("关闭", color = AppColors.Ink2, fontSize = 14.sp)
                    }
                    Box(
                        modifier = Modifier
                            .weight(2f)
                            .heightIn(min = 42.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(AppColors.Primary)
                            .clickable {
                                val text = IssueReportBuilder.scrubReportText(previewText)
                                clipboard.setText(AnnotatedString(text))
                                if (!isNetworkAvailable(context)) {
                                    val saved = IssueReportBuilder.savePendingReport(
                                        pendingDir,
                                        text,
                                        System.currentTimeMillis(),
                                    )
                                    // 载入后的内容已按当前文本重新落盘，删掉旧副本避免同一份报告存两遍。
                                    loadedPending?.takeIf { it != saved }?.let {
                                        runCatching { it.delete() }
                                    }
                                    loadedPending = null
                                    pendingFiles = IssueReportBuilder.loadPendingReports(pendingDir)
                                    onMessage("当前无网络，脱敏报告已暂存本地，恢复网络后可再提交。")
                                    onDismiss()
                                    return@clickable
                                }
                                val url = IssueReportBuilder.buildGitHubIssueUrl(
                                    title = "[反馈] ${baseInput.errorType}",
                                    shortSummary = baseInput.errorDetail,
                                    appVersion = baseInput.appVersion,
                                )
                                runCatching {
                                    context.startActivity(
                                        Intent(Intent.ACTION_VIEW, Uri.parse(url))
                                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                    )
                                }.onSuccess {
                                    // 浏览器已拉起：只在此时清理载入过的暂存文件。
                                    clearLoadedPending()
                                }.onFailure {
                                    onMessage("无法打开浏览器，脱敏内容已复制到剪贴板；载入的暂存报告仍保留")
                                }
                                onDismiss()
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            "打开 GitHub Issue",
                            color = AppColors.OnPrimary,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                        )
                    }
                }
            }
        },
    )
    SideEffect { popups.show(request) }
    DisposableEffect(request.objectId) {
        onDispose { popups.dismiss(request.objectId) }
    }
}

/**
 * 切换「附带定位坐标与教室名」时是否重建预览文本。
 *
 * 用户手动编辑过或载入过离线报告后，预览里已经是用户确认过的内容，
 * 这时切换勾选框只改勾选状态，不再全量覆盖文本。
 */
internal object IssueReportEditPolicy {
    fun shouldRebuildPreview(userEdited: Boolean, loadedFromPending: Boolean): Boolean =
        !userEdited && !loadedFromPending
}

private fun isNetworkAvailable(context: android.content.Context): Boolean {
    val cm = context.getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        ?: return false
    val network = cm.activeNetwork ?: return false
    val caps = cm.getNetworkCapabilities(network) ?: return false
    return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
}

fun buildDeviceInfoSummary(): Pair<String, String> {
    val androidVer = "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})"
    val model = "${Build.MANUFACTURER} ${Build.MODEL}"
    return androidVer to model
}
