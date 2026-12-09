package edu.swun.aci.app.update

import java.net.ServerSocket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 生产 HTTP 端口的失败路径：非 200、空响应、坏 JSON、超时都返回 null，不抛异常。
 *
 * 用本机回环的一次性 ServerSocket 当夹具，不访问外部网络；被测代码仍然是真实的
 * `HttpURLConnection` 路径（含 User-Agent 与超时参数）。
 */
class HttpUpdateManifestPortTest {

    private val validJson = """
        {"versionCode":7,"versionName":"0.2.1","notes":"n","pageUrl":"https://example.test/r"}
    """.trimIndent()

    /** 只应答一次的本机 HTTP 服务；[respond] 为 false 时只接受连接、不写响应（模拟超时）。 */
    private class OneShotServer(
        private val status: Int = 200,
        private val body: String = "",
        private val respond: Boolean = true,
        private val hangMillis: Long = 0,
    ) : AutoCloseable {
        private val server = ServerSocket(0)
        @Volatile
        var requestText: String = ""

        init {
            Thread {
                try {
                    server.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        val headers = StringBuilder()
                        while (true) {
                            val line = reader.readLine() ?: break
                            headers.append(line).append("\r\n")
                            if (line.isEmpty()) break
                        }
                        requestText = headers.toString()
                        if (!respond) {
                            Thread.sleep(hangMillis)
                            return@use
                        }
                        val bytes = body.toByteArray(Charsets.UTF_8)
                        val out = socket.getOutputStream()
                        out.write(
                            (
                                "HTTP/1.1 $status Test\r\n" +
                                    "Content-Length: ${bytes.size}\r\n" +
                                    "Content-Type: application/json\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(),
                        )
                        out.write(bytes)
                        out.flush()
                    }
                } catch (_: Exception) {
                }
            }.apply { isDaemon = true }.start()
        }

        val port: Int get() = server.localPort

        override fun close() {
            server.close()
        }
    }

    @Test
    fun validResponseParsesAndSendsExplicitUserAgent() {
        OneShotServer(status = 200, body = validJson).use { server ->
            val port = HttpUpdateManifestPort(
                url = "http://127.0.0.1:${server.port}/latest.json",
                userAgent = "hehe-test/9 (update check)",
                connectTimeoutMillis = 2_000,
                readTimeoutMillis = 2_000,
            )

            val manifest = port.fetch()

            requireNotNull(manifest)
            assertEquals(7, manifest.versionCode)
            assertTrue(
                "请求必须带明确 User-Agent，实际请求头：\n${server.requestText}",
                server.requestText.contains("User-Agent: hehe-test/9 (update check)"),
            )
        }
    }

    @Test
    fun non200ResponseReturnsNull() {
        OneShotServer(status = 404).use { server ->
            val port = HttpUpdateManifestPort(
                url = "http://127.0.0.1:${server.port}/latest.json",
                userAgent = "hehe-test/9",
                connectTimeoutMillis = 2_000,
                readTimeoutMillis = 2_000,
            )

            assertNull(port.fetch())
        }
    }

    @Test
    fun emptyBodyReturnsNull() {
        OneShotServer(status = 200, body = "").use { server ->
            val port = HttpUpdateManifestPort(
                url = "http://127.0.0.1:${server.port}/latest.json",
                userAgent = "hehe-test/9",
                connectTimeoutMillis = 2_000,
                readTimeoutMillis = 2_000,
            )

            assertNull(port.fetch())
        }
    }

    @Test
    fun malformedJsonReturnsNull() {
        OneShotServer(status = 200, body = "{not json").use { server ->
            val port = HttpUpdateManifestPort(
                url = "http://127.0.0.1:${server.port}/latest.json",
                userAgent = "hehe-test/9",
                connectTimeoutMillis = 2_000,
                readTimeoutMillis = 500,
            )

            assertNull(port.fetch())
        }
    }

    @Test
    fun readTimeoutReturnsNull() {
        OneShotServer(status = 200, respond = false, hangMillis = 1_500).use { server ->
            val port = HttpUpdateManifestPort(
                url = "http://127.0.0.1:${server.port}/latest.json",
                userAgent = "hehe-test/9",
                connectTimeoutMillis = 500,
                readTimeoutMillis = 200,
            )

            assertNull(port.fetch())
        }
    }

    @Test
    fun connectionRefusedReturnsNull() {
        val unusedPort = ServerSocket(0).use { it.localPort }
        val port = HttpUpdateManifestPort(
            url = "http://127.0.0.1:$unusedPort/latest.json",
            userAgent = "hehe-test/9",
            connectTimeoutMillis = 200,
            readTimeoutMillis = 200,
        )

        assertNull(port.fetch())
    }
}
