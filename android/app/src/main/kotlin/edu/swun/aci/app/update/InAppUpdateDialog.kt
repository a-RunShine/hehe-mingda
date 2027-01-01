package edu.swun.aci.app.update

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import edu.swun.aci.app.ui.app.AppColors
import edu.swun.aci.app.ui.app.popup.DialogRequest

/**
 * PopupController dismisses its footer confirmation before invoking callbacks. The
 * download button belongs to the body instead: progress, failure and permission
 * recovery must stay visible in the same request throughout an install attempt.
 */
internal fun inAppUpdateDialog(
    manifest: UpdateManifest,
    updater: InAppApkUpdater,
    onLater: () -> Unit,
    onBrowser: (String) -> Unit,
    onCopy: () -> Unit,
): DialogRequest {
    updater.prepare(manifest)
    return DialogRequest(
        objectId = "app.update.${manifest.versionCode}",
        title = "发现新版本 ${manifest.versionName}",
        message = manifest.notes.ifBlank { "本次更新没有附说明，请到 Release 页面查看。" },
        dismissLabel = "稍后再说",
        onConfirm = {},
        onCancel = { updater.cancel(); onLater() },
        body = {
            UpdateDownloadBody(updater, manifest, onBrowser, onCopy)
        },
    )
}

@Composable
private fun UpdateDownloadBody(
    updater: InAppApkUpdater,
    manifest: UpdateManifest,
    onBrowser: (String) -> Unit,
    onCopy: () -> Unit,
) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        when (val state = updater.state) {
            InAppUpdateState.Idle -> Button(
                modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp),
                onClick = { updater.start(manifest) },
            ) { Text("立即下载更新") }
            is InAppUpdateState.Downloading -> {
                val progress = if (state.totalBytes > 0L)
                    (state.bytesRead.toFloat() / state.totalBytes.toFloat()).coerceIn(0f, 1f) else null
                if (progress == null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = AppColors.NavActive,
                    trackColor = AppColors.Line)
                else LinearProgressIndicator(progress = { progress }, Modifier.fillMaxWidth(),
                    color = AppColors.NavActive, trackColor = AppColors.Line)
                Text("正在下载安装包…${progress?.let { " ${(it * 100).toInt()}%" }.orEmpty()}",
                    color = AppColors.Ink2, fontSize = 13.sp)
                TextButton(onClick = updater::cancel, modifier = Modifier.heightIn(min = 48.dp)) {
                    Text("取消下载")
                }
            }
            InAppUpdateState.Verifying -> Text("正在校验安装包…", color = AppColors.Ink2, fontSize = 13.sp)
            is InAppUpdateState.NeedsInstallPermission -> {
                Text("安装包已校验，请允许本应用安装未知应用。", color = AppColors.Ink2, fontSize = 13.sp)
                Button(onClick = updater::openInstallPermissionSettings, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("去开启安装权限")
                }
            }
            is InAppUpdateState.ReadyToInstall -> {
                Text("安装包已校验，请在系统安装器中确认。", color = AppColors.Ink2, fontSize = 13.sp)
                Button(onClick = updater::retryInstall, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("继续安装")
                }
            }
            is InAppUpdateState.Failed -> {
                Text(state.message, color = AppColors.BadInk, fontSize = 13.sp)
                Button(onClick = { updater.start(manifest) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
                    Text("重试更新")
                }
            }
        }
        if (updater.state !is InAppUpdateState.Downloading && updater.state !is InAppUpdateState.Verifying) {
            TextButton(onClick = { onBrowser(manifest.pageUrl) }, modifier = Modifier.heightIn(min = 48.dp)) {
                Text("使用浏览器下载")
            }
            TextButton(onClick = onCopy, modifier = Modifier.heightIn(min = 48.dp)) { Text("复制下载链接") }
        }
    }
}
