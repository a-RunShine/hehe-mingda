package edu.swun.aci.app.seat

import android.content.Context
import android.util.Log
import android.webkit.CookieManager
import edu.swun.aci.seat.ChaoxingClearOutcome
import edu.swun.aci.seat.ChaoxingCookies
import edu.swun.aci.seat.ChaoxingSeatReadAdapter
import edu.swun.aci.seat.ChaoxingSession
import edu.swun.aci.seat.DefaultSeatDesk
import edu.swun.aci.seat.SeatDesk
import edu.swun.aci.seat.SeatHttpGet
import edu.swun.aci.seat.SeatHttpResponse
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.time.LocalDateTime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 图书馆座位的运行时装配：唯一把真实适配器接进 `:core-seat` 深模块的地方。
 *
 * 页面只拿 [SeatDesk] 接口；偏好存储、只读 HTTP、超星 Cookie 容器与时钟都在这里注入。
 * 退出登录 / 换号清理也复用同一套超星会话实现。
 */
object SeatRuntime {

    fun desk(context: Context, now: () -> LocalDateTime = { LocalDateTime.now() }): SeatDesk {
        val appContext = context.applicationContext
        return DefaultSeatDesk(
            preferencesPort = SharedPreferencesSeatPort(appContext),
            readPort = ChaoxingSeatReadAdapter(
                cookieHeader = { CookieManager.getInstance().getCookie(ChaoxingCookies.ORIGIN) },
                httpGet = AndroidSeatHttpGet,
                log = { message -> runCatching { Log.i("SeatRead", message) } },
            ),
            session = ChaoxingSession(AndroidChaoxingCookieJar()),
            clock = now,
        )
    }

    /** 退出登录 / 换号 / 页面退出超星：只清超星独立白名单 Cookie。 */
    fun clearChaoxingSession(): ChaoxingClearOutcome =
        ChaoxingSession(AndroidChaoxingCookieJar()).clear()
}

/**
 * 只读 HTTP 的真实传输适配器：`HttpURLConnection` GET，带 `CookieManager` 的会话 Cookie。
 *
 * 不跟随跨域重定向、不做任何写请求；失败返回状态码 0，由核心适配器转成传输失败分类。
 */
object AndroidSeatHttpGet : SeatHttpGet {

    private const val USER_AGENT =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"

    override suspend fun get(url: String, cookieHeader: String?): SeatHttpResponse =
        withContext(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                conn = (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 15_000
                    instanceFollowRedirects = false
                    requestMethod = "GET"
                    setRequestProperty("Accept", "application/json, text/plain, */*")
                    setRequestProperty("User-Agent", USER_AGENT)
                    if (!cookieHeader.isNullOrBlank()) setRequestProperty("Cookie", cookieHeader)
                }
                val code = conn.responseCode
                val location = conn.getHeaderField("Location")
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                SeatHttpResponse(statusCode = code, body = body, location = location)
            } catch (c: CancellationException) {
                throw c
            } catch (_: IOException) {
                SeatHttpResponse(statusCode = 0)
            } catch (_: Exception) {
                SeatHttpResponse(statusCode = 0)
            } finally {
                conn?.disconnect()
            }
        }
}
