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
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface InAppUpdateState {
    data object Idle : InAppUpdateState
    data class Downloading(val bytesRead: Long, val totalBytes: Long) : InAppUpdateState
    data object Verifying : InAppUpdateState
    data class NeedsInstallPermission(val apkPath: String) : InAppUpdateState
    data class ReadyToInstall(val apkPath: String) : InAppUpdateState
    data class Failed(val message: String, val fallbackUrl: String) : InAppUpdateState
}

internal interface UpdateInstaller {
    fun canInstall(): Boolean
    fun openPermissionSettings()
    fun install(file: File)
}

/** The OS is the final authority on package identity, version and signing lineage. */
internal class AndroidUpdateInstaller(private val context: Context) : UpdateInstaller {
    override fun canInstall(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    override fun openPermissionSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    override fun install(file: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        context.startActivity(Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        })
    }
}

/** A download owns a distinct temporary file and generation; retired work cannot publish state. */
class InAppApkUpdater internal constructor(
    private val context: Context,
    private val scope: CoroutineScope,
    private val downloader: UpdatePackageDownloader,
    private val installer: UpdateInstaller,
    private val releaseBuild: Boolean,
) {
    constructor(context: Context, scope: CoroutineScope) : this(
        context, scope, UpdatePackageDownloader(), AndroidUpdateInstaller(context), !BuildConfig.DEBUG,
    )

    var state: InAppUpdateState by mutableStateOf(InAppUpdateState.Idle)
        private set
    private var activeManifest: UpdateManifest? = null
    private var downloadJob: Job? = null
    private var pendingInstallApk: File? = null
    private var generation = 0L

    private fun updatesDir(): File = File(context.cacheDir, "updates")

    fun canUseInAppUpdate(manifest: UpdateManifest): Boolean =
        releaseBuild && manifest.supportsInAppInstall()

    fun prepare(manifest: UpdateManifest) {
        if (activeManifest == manifest) return
        reset()
        activeManifest = manifest
    }

    fun start(manifest: UpdateManifest) {
        if (!canUseInAppUpdate(manifest)) {
            state = InAppUpdateState.Failed("当前版本暂不支持应用内下载，请使用浏览器下载正式版本。", manifest.pageUrl)
            return
        }
        prepare(manifest)
        if (downloadJob?.isActive == true &&
            (state is InAppUpdateState.Downloading || state is InAppUpdateState.Verifying)) return
        val cached = pendingInstallApk?.takeIf(File::isFile)
        if (cached != null) {
            proceedToInstall(cached)
            return
        }
        val token = ++generation
        val dir = updatesDir()
        val unique = UUID.randomUUID().toString()
        val part = File(dir, "$unique.apk.part")
        val target = File(dir, "hehe-mingda-v${manifest.versionCode}-$unique.apk")
        downloadJob = scope.launch {
            state = InAppUpdateState.Downloading(0L, manifest.apkSize ?: -1L)
            try {
                withContext(Dispatchers.IO) {
                    dir.mkdirs()
                    // Reuse complete verified downloads after process recreation (including permission handoff).
                    val reusable = dir.listFiles()?.firstOrNull {
                        it.name.startsWith("hehe-mingda-v${manifest.versionCode}-") && it.extension == "apk" &&
                            ApkUpdateVerifier.verifyFile(it, manifest.sha256) is ApkVerifyResult.Verified
                    }
                    if (reusable != null) return@withContext reusable
                    downloader.download(manifest, part, onProgress = { bytes, total ->
                        withContext(Dispatchers.Main) {
                            if (generation == token) state = InAppUpdateState.Downloading(bytes, total)
                        }
                    }, onVerifying = {
                        withContext(Dispatchers.Main) {
                            if (generation == token) state = InAppUpdateState.Verifying
                        }
                    })
                    check(part.renameTo(target)) { "无法保存已校验安装包" }
                    target
                }.let { apk ->
                    if (generation == token) {
                        pendingInstallApk = apk
                        proceedToInstall(apk)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation == token) state = InAppUpdateState.Failed(
                    "下载失败：${e.message ?: "请检查网络后重试"}", manifest.pageUrl,
                )
            } finally {
                withContext(NonCancellable + Dispatchers.IO) { part.delete() }
            }
        }
    }

    fun cancel() {
        ++generation
        downloadJob?.cancel()
        downloadJob = null
        if (state is InAppUpdateState.Downloading || state is InAppUpdateState.Verifying)
            state = InAppUpdateState.Idle
    }

    fun reset() {
        cancel()
        pendingInstallApk = null
        activeManifest = null
        state = InAppUpdateState.Idle
    }

    fun retryInstall() {
        val apk = pendingInstallApk
        if (apk != null && apk.isFile) proceedToInstall(apk)
        else activeManifest?.let(::start)
    }

    fun onResume() {
        if (state is InAppUpdateState.NeedsInstallPermission) {
            val apk = pendingInstallApk ?: return
            if (installer.canInstall()) proceedToInstall(apk)
        }
    }

    fun openInstallPermissionSettings() {
        runCatching { installer.openPermissionSettings() }.onFailure {
            state = InAppUpdateState.Failed("无法打开系统安装权限设置，请使用浏览器下载。", fallbackUrl())
        }
    }

    /** Startup cleanup must never unlink a live transfer or just-verified installer's file. */
    fun cleanupCache() {
        scope.launch(Dispatchers.IO) {
            val cutoff = System.currentTimeMillis() - 7L * 24L * 60L * 60L * 1000L
            updatesDir().listFiles()?.filter { it.lastModified() < cutoff }?.forEach { it.delete() }
        }
    }

    private fun fallbackUrl() = activeManifest?.pageUrl ?: UpdateCheckDefaults.RELEASE_PAGE_URL

    private fun proceedToInstall(apk: File) {
        runCatching {
            if (!apk.isFile) error("安装包已被清理，请重新下载")
            if (!installer.canInstall()) {
                state = InAppUpdateState.NeedsInstallPermission(apk.absolutePath)
                return
            }
            state = InAppUpdateState.ReadyToInstall(apk.absolutePath)
            installer.install(apk)
        }.onFailure {
            state = InAppUpdateState.Failed("无法拉起系统安装器：${it.message ?: "请重试"}", fallbackUrl())
        }
    }
}
