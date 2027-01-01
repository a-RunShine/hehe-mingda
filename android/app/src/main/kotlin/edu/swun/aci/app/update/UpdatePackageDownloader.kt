package edu.swun.aci.app.update

import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Each source must produce the complete verified artifact before it wins. */
internal class UpdatePackageDownloader(
    private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
) {
    suspend fun download(
        manifest: UpdateManifest,
        partFile: File,
        onProgress: suspend (Long, Long) -> Unit,
        onVerifying: suspend () -> Unit,
    ) {
        require(manifest.supportsInAppInstall()) { "更新清单缺少完整校验信息" }
        val expected = manifest.apkSize ?: -1L
        require(expected <= MAX_APK_BYTES) { "安装包超出大小限制" }
        var lastError: Exception? = null
        for (candidate in manifest.downloadCandidates()) {
            currentCoroutineContext().ensureActive()
            try {
                onProgress(0L, expected)
                downloadUrl(candidate, partFile, expected, onProgress)
                onVerifying()
                when (val result = ApkUpdateVerifier.verifyFile(partFile, manifest.sha256)) {
                    is ApkVerifyResult.Verified -> return
                    is ApkVerifyResult.Rejected -> throw IllegalStateException(result.reason)
                }
            } catch (e: CancellationException) {
                partFile.delete()
                throw e
            } catch (e: Exception) {
                partFile.delete()
                lastError = e
            }
        }
        throw lastError ?: IllegalStateException("没有可用的下载地址")
    }

    private suspend fun downloadUrl(
        initial: String, partFile: File, expected: Long,
        onProgress: suspend (Long, Long) -> Unit,
    ) {
        var url = URL(initial)
        repeat(MAX_REDIRECTS + 1) {
            currentCoroutineContext().ensureActive()
            require(url.protocol == "https") { "不支持非 HTTPS 下载" }
            val connection = open(url).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", UpdateCheckDefaults.userAgent())
                setRequestProperty("Accept-Encoding", "identity")
            }
            try {
                val code = connection.responseCode
                if (code in 300..399) {
                    val location = connection.getHeaderField("Location") ?: error("重定向缺少目标地址")
                    url = URL(url, location)
                    require(url.protocol == "https") { "不支持非 HTTPS 重定向" }
                    return@repeat
                }
                check(code == HttpURLConnection.HTTP_OK) { "HTTP $code" }
                val length = connection.contentLengthLong
                if (length > 0L) {
                    check(length <= MAX_APK_BYTES) { "安装包超出大小限制" }
                    check(expected < 0L || length == expected) { "安装包大小与清单不一致" }
                }
                val total = if (expected > 0L) expected else length
                val limit = if (total > 0L) minOf(total, MAX_APK_BYTES) else MAX_APK_BYTES
                var received = 0L
                var lastReportAt = 0L
                val buffer = ByteArray(32 * 1024)
                connection.inputStream.use { input ->
                    FileOutputStream(partFile).use { output ->
                        while (true) {
                            currentCoroutineContext().ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            if (read == 0) continue
                            received += read
                            check(received <= limit) { "安装包超出声明大小" }
                            output.write(buffer, 0, read)
                            val now = System.currentTimeMillis()
                            if (now - lastReportAt >= 120L || received == total) {
                                lastReportAt = now
                                onProgress(received, total)
                            }
                        }
                    }
                }
                check(received > 0L && (total <= 0L || received == total)) { "安装包下载不完整" }
                return
            } finally {
                connection.disconnect()
            }
        }
        error("重定向次数过多")
    }

    private companion object {
        const val MAX_REDIRECTS = 5
        const val MAX_APK_BYTES = 512L * 1024L * 1024L
    }
}
