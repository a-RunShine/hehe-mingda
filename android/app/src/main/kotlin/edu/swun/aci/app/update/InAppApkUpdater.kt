package edu.swun.aci.app.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.FileProvider
import edu.swun.aci.app.BuildConfig
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** 应用内 APK 更新状态机。 */
sealed interface InAppUpdateState {
    data object Idle : InAppUpdateState
    data class Downloading(val bytesRead: Long, val totalBytes: Long) : InAppUpdateState
    data object Verifying : InAppUpdateState
    data class NeedsInstallPermission(val apkPath: String) : InAppUpdateState
    data class ReadyToInstall(val apkPath: String) : InAppUpdateState
    data class Failed(val message: String, val fallbackUrl: String) : InAppUpdateState
}

/**
 * 正式包应用内自动下载、SHA-256 校验与拉起系统安装器。
 *
 * - 下载文件暂存于 `cacheDir/updates/hehe-mingda-v<versionCode>.apk.part`；
 * - 按 `manifest.downloadCandidates()` 顺序尝试（优先镜像源，失败自动回退 GitHub）；
 * - 校验通过才重命名为 `.apk` 并拉起安装器；失败立即删除 `.part` 并转 [InAppUpdateState.Failed]；
 * - 仅 `!BuildConfig.DEBUG` 且清单含合法 `apkUrl` / `sha256` 时启用应用内更新。
 */
class InAppApkUpdater(
    private val context: Context,
    private val scope: CoroutineScope,
) {
    var state: InAppUpdateState by mutableStateOf(InAppUpdateState.Idle)
        private set

    private var downloadJob: Job? = null
    private var pendingInstallApk: File? = null

    private fun updatesDir(): File = File(context.cacheDir, UPDATES_DIR_NAME)

    fun canUseInAppUpdate(manifest: UpdateManifest): Boolean =
        !BuildConfig.DEBUG && manifest.supportsInAppInstall()

    /** 启动下载并校验；完成后自动检查安装权限并尝试拉起安装器。 */
    fun start(manifest: UpdateManifest) {
        val candidates = manifest.downloadCandidates()
        val expectedSha256 = manifest.sha256
        if (candidates.isEmpty() || expectedSha256 == null) {
            state = InAppUpdateState.Failed(
                message = "当前版本暂不支持应用内下载，请改用浏览器下载。",
                fallbackUrl = manifest.pageUrl,
            )
            return
        }
        cancel()
        val dir = updatesDir()
        val partFile = File(dir, "hehe-mingda-v${manifest.versionCode}.apk.part")
        val targetFile = File(dir, "hehe-mingda-v${manifest.versionCode}.apk")
        val expectedSize = manifest.apkSize ?: -1L
        downloadJob = scope.launch {
            state = InAppUpdateState.Downloading(0L, expectedSize)
            try {
                withContext(Dispatchers.IO) {
                    dir.mkdirs()
                    downloadFromCandidates(candidates, partFile, expectedSize)
                }
                state = InAppUpdateState.Verifying
                val verifyResult = withContext(Dispatchers.IO) {
                    ApkUpdateVerifier.verifyFile(partFile, expectedSha256)
                }
                when (verifyResult) {
                    is ApkVerifyResult.Rejected -> {
                        withContext(Dispatchers.IO) { partFile.delete() }
                        state = InAppUpdateState.Failed(
                            message = verifyResult.reason,
                            fallbackUrl = manifest.pageUrl,
                        )
                    }
                    is ApkVerifyResult.Verified -> {
                        withContext(Dispatchers.IO) {
                            if (targetFile.exists()) targetFile.delete()
                            if (!partFile.renameTo(targetFile)) {
                                partFile.copyTo(targetFile, overwrite = true)
                                partFile.delete()
                            }
                            cleanupOldUpdates(keepFileName = targetFile.name)
                        }
                        pendingInstallApk = targetFile
                        proceedToInstall(targetFile)
                    }
                }
            } catch (e: CancellationException) {
                withContext(Dispatchers.IO) { partFile.delete() }
                state = InAppUpdateState.Idle
                throw e
            } catch (e: Exception) {
                withContext(Dispatchers.IO) { partFile.delete() }
                state = InAppUpdateState.Failed(
                    message = "下载失败：${e.message ?: "请检查网络后重试"}",
                    fallbackUrl = manifest.pageUrl,
                )
            }
        }
    }

    fun cancel() {
        downloadJob?.cancel()
        downloadJob = null
        if (state is InAppUpdateState.Downloading || state is InAppUpdateState.Verifying) {
            state = InAppUpdateState.Idle
        }
    }

    fun reset() {
        cancel()
        pendingInstallApk = null
        state = InAppUpdateState.Idle
    }

    /** 用户从系统「允许安装未知应用」设置页返回时调用。 */
    fun onResume() {
        val apk = pendingInstallApk ?: return
        if (state is InAppUpdateState.NeedsInstallPermission && canRequestPackageInstalls()) {
            proceedToInstall(apk)
        }
    }

    /** 打开系统「允许安装未知应用」授权页。 */
    fun openInstallPermissionSettings() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val intent = Intent(
            Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:${context.packageName}"),
        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(intent) }
    }

    /** 应用启动时清理过期安装包缓存。 */
    fun cleanupCache() {
        scope.launch(Dispatchers.IO) {
            cleanupOldUpdates(keepFileName = null)
        }
    }

    private fun proceedToInstall(apkFile: File) {
        if (!canRequestPackageInstalls()) {
            state = InAppUpdateState.NeedsInstallPermission(apkFile.absolutePath)
            return
        }
        state = InAppUpdateState.ReadyToInstall(apkFile.absolutePath)
        launchInstaller(apkFile)
    }

    private fun canRequestPackageInstalls(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.packageManager.canRequestPackageInstalls()
        } else {
            true
        }

    private fun launchInstaller(apkFile: File) {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            apkFile,
        )
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, APK_MIME_TYPE)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }
            .onFailure {
                state = InAppUpdateState.Failed(
                    message = "无法拉起系统安装器，请改用浏览器下载。",
                    fallbackUrl = UpdateCheckDefaults.RELEASE_PAGE_URL,
                )
            }
    }

    private suspend fun downloadFromCandidates(
        candidates: List<String>,
        partFile: File,
        expectedSize: Long,
    ) {
        var lastError: Exception? = null
        for (urlString in candidates) {
            try {
                downloadSingleUrl(urlString, partFile, expectedSize)
                return
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                partFile.delete()
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("没有可用的下载地址")
    }

    private suspend fun downloadSingleUrl(
        initialUrl: String,
        partFile: File,
        expectedSize: Long,
    ) {
        var currentUrl = initialUrl
        var redirects = 0
        while (redirects <= MAX_REDIRECTS) {
            val connection = (URL(currentUrl).openConnection() as HttpURLConnection).apply {
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = READ_TIMEOUT_MS
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", UpdateCheckDefaults.userAgent())
            }
            try {
                val code = connection.responseCode
                if (code in 300..399) {
                    val location = connection.getHeaderField("Location")
                        ?: throw IllegalStateException("重定向缺少目标地址")
                    if (!location.startsWith("https://")) {
                        throw IllegalStateException("不支持非 HTTPS 重定向")
                    }
                    currentUrl = location
                    redirects += 1
                    continue
                }
                if (code != HttpURLConnection.HTTP_OK) {
                    throw IllegalStateException("HTTP $code")
                }
                val contentLength = connection.contentLengthLong
                val totalBytes = if (contentLength > 0L) contentLength else expectedSize
                var readTotal = 0L
                var lastReportAt = 0L
                val buffer = ByteArray(DOWNLOAD_BUFFER_SIZE)
                connection.inputStream.use { input ->
                    FileOutputStream(partFile).use { output ->
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            readTotal += read
                            val now = System.currentTimeMillis()
                            if (now - lastReportAt >= PROGRESS_THROTTLE_MS || readTotal == totalBytes) {
                                lastReportAt = now
                                withContext(Dispatchers.Main) {
                                    state = InAppUpdateState.Downloading(readTotal, totalBytes)
                                }
                            }
                        }
                    }
                }
                return
            } finally {
                connection.disconnect()
            }
        }
        throw IllegalStateException("重定向次数过多")
    }

    private fun cleanupOldUpdates(keepFileName: String?) {
        val dir = updatesDir()
        if (!dir.isDirectory) return
        dir.listFiles()?.forEach { file ->
            if (keepFileName == null || file.name != keepFileName) {
                runCatching { file.delete() }
            }
        }
    }

    companion object {
        private const val UPDATES_DIR_NAME = "updates"
        private const val APK_MIME_TYPE = "application/vnd.android.package-archive"
        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val READ_TIMEOUT_MS = 30_000
        private const val MAX_REDIRECTS = 5
        private const val DOWNLOAD_BUFFER_SIZE = 32 * 1024
        private const val PROGRESS_THROTTLE_MS = 120L
    }
}
