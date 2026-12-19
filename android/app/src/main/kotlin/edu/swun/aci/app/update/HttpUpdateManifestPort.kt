package edu.swun.aci.app.update

import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException

/**
 * 生产清单端口：与天气组件同源的「最小 HTTP + 5 秒超时 + 失败分类」。
 *
 * 只用 `HttpURLConnection`，不引入新的 HTTP 客户端库；GitHub Release 资产会 302
 * 到对象存储，所以跟随重定向（同协议自动跟随；跨协议 / 相对 302 手动跟随一次）。
 *
 * 可靠性约定：
 * - 响应体显式按 UTF-8 读取，并限制在 [maxBodyBytes]（默认 64KB）以内；
 * - 超时与连接 / 网络失败自动重试 1 次（间隔 [retryDelayMillis]，默认 500ms），
 *   本方法本就在 IO 线程上被调用，不会阻塞主线程；
 * - HTTP 非 200、解析失败不重试，直接给出对应失败原因。
 */
class HttpUpdateManifestPort(
    private val url: String = UpdateCheckDefaults.MANIFEST_URL,
    private val userAgent: String = UpdateCheckDefaults.userAgent(),
    private val connectTimeoutMillis: Int = UpdateCheckDefaults.TIMEOUT_MS,
    private val readTimeoutMillis: Int = UpdateCheckDefaults.TIMEOUT_MS,
    private val maxBodyBytes: Int = UpdateCheckDefaults.MAX_BODY_BYTES,
    private val retryDelayMillis: Long = UpdateCheckDefaults.RETRY_DELAY_MS,
    private val sleep: (Long) -> Unit = { Thread.sleep(it) },
) : UpdateManifestPort {

    override fun fetch(): UpdateFetchResult {
        var attempt = 0
        while (true) {
            val result = fetchOnce()
            val retryable = result is UpdateFetchResult.Failure &&
                (result.reason == UpdateFetchFailure.TIMEOUT || result.reason == UpdateFetchFailure.NETWORK)
            if (retryable && attempt == 0) {
                attempt++
                try {
                    sleep(retryDelayMillis)
                } catch (e: InterruptedException) {
                    Thread.currentThread().interrupt()
                    return result
                }
                continue
            }
            return result
        }
    }

    private fun fetchOnce(): UpdateFetchResult {
        var connection: HttpURLConnection? = null
        return try {
            connection = open(url)
            // HttpURLConnection 对同协议 302 自动跟随；不同协议（如 https -> http）不跟随，按非 200 记。
            val code = connection.responseCode
            if (code != HttpURLConnection.HTTP_OK) {
                return UpdateFetchResult.Failure(UpdateFetchFailure.HTTP_STATUS)
            }
            val body = readLimited(connection.inputStream)
                ?: return UpdateFetchResult.Failure(UpdateFetchFailure.PARSE)
            val manifest = UpdateManifestParser.parse(body)
                ?: return UpdateFetchResult.Failure(UpdateFetchFailure.PARSE)
            UpdateFetchResult.Success(manifest)
        } catch (e: SocketTimeoutException) {
            UpdateFetchResult.Failure(UpdateFetchFailure.TIMEOUT)
        } catch (e: UnknownHostException) {
            UpdateFetchResult.Failure(UpdateFetchFailure.NETWORK)
        } catch (e: java.net.ConnectException) {
            UpdateFetchResult.Failure(UpdateFetchFailure.NETWORK)
        } catch (e: java.io.IOException) {
            UpdateFetchResult.Failure(UpdateFetchFailure.NETWORK)
        } catch (e: Exception) {
            UpdateFetchResult.Failure(UpdateFetchFailure.PARSE)
        } finally {
            connection?.disconnect()
        }
    }

    private fun open(target: String): HttpURLConnection =
        (URL(target).openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = connectTimeoutMillis
            readTimeout = readTimeoutMillis
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", userAgent)
            setRequestProperty("Accept", "application/json")
        }

    /**
     * 按 UTF-8 读取响应体并限制大小：超出 [maxBodyBytes] 直接返回 null，
     * 避免异常大响应把内存拖爆；空响应交给解析器判失败。
     */
    private fun readLimited(stream: InputStream): String? {
        stream.use {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            var total = 0
            while (true) {
                val read = it.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBodyBytes) return null
                out.write(buffer, 0, read)
            }
            return out.toByteArray().toString(Charsets.UTF_8)
        }
    }
}
