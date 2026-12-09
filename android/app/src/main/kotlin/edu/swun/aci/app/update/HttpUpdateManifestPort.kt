package edu.swun.aci.app.update

import java.net.HttpURLConnection
import java.net.URL

/**
 * 生产清单端口：与天气组件同源的「最小 HTTP + 5 秒超时 + 失败静默」。
 *
 * 只用 `HttpURLConnection`，不引入新的 HTTP 客户端库；GitHub Release 资产会 302
 * 到对象存储，所以跟随重定向。超时、非 200、空响应、坏 JSON 一律返回 null。
 */
class HttpUpdateManifestPort(
    private val url: String = UpdateCheckDefaults.MANIFEST_URL,
    private val userAgent: String = UpdateCheckDefaults.userAgent(),
    private val connectTimeoutMillis: Int = UpdateCheckDefaults.TIMEOUT_MS,
    private val readTimeoutMillis: Int = UpdateCheckDefaults.TIMEOUT_MS,
) : UpdateManifestPort {

    override fun fetch(): UpdateManifest? {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = connectTimeoutMillis
                readTimeout = readTimeoutMillis
                instanceFollowRedirects = true
                setRequestProperty("User-Agent", userAgent)
            }
            if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                null
            } else {
                val body = connection.inputStream.bufferedReader().use { it.readText() }
                UpdateManifestParser.parse(body)
            }
        } catch (e: Exception) {
            null
        } finally {
            connection?.disconnect()
        }
    }
}
