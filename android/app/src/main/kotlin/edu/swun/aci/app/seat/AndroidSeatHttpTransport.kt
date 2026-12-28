package edu.swun.aci.app.seat

import edu.swun.aci.seat.SeatHttpRequest
import edu.swun.aci.seat.SeatHttpResponse
import edu.swun.aci.seat.SeatHttpTransport
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 座位写适配器的真实 HTTP 传输：HTTP GET（选座页 / 旧版提交 / 取消）与 POST 表单（新版签名提交）。
 *
 * 不做业务判定、不解释响应体；失败统一返回状态码 0，由核心写适配器转成传输失败。
 * 不跟随跨域重定向（调用方需要判断是否被踢回登录页）。
 */
object AndroidSeatHttpTransport : SeatHttpTransport {

    override suspend fun execute(request: SeatHttpRequest): SeatHttpResponse =
        withContext(Dispatchers.IO) {
            var conn: HttpURLConnection? = null
            try {
                val requestBody = request.body
                conn = (URL(request.url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 10_000
                    readTimeout = 15_000
                    instanceFollowRedirects = false
                    requestMethod = request.method
                    request.headers.forEach { (name, value) -> setRequestProperty(name, value) }
                    if (requestBody != null) {
                        doOutput = true
                        request.contentType?.let { setRequestProperty("Content-Type", it) }
                    }
                }
                if (requestBody != null) {
                    conn.outputStream.use { out ->
                        out.write(requestBody.toByteArray(Charsets.UTF_8))
                        out.flush()
                    }
                }
                val code = conn.responseCode
                val location = conn.getHeaderField("Location")
                val stream = if (code in 200..299) conn.inputStream else conn.errorStream
                val body = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
                SeatHttpResponse(statusCode = code, body = body, location = location)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: IOException) {
                SeatHttpResponse(statusCode = 0)
            } catch (_: Exception) {
                SeatHttpResponse(statusCode = 0)
            } finally {
                conn?.disconnect()
            }
        }
}
