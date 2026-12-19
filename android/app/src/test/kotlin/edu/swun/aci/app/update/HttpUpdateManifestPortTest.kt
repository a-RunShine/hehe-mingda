package edu.swun.aci.app.update

import java.net.ServerSocket
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 生产 HTTP 端口的失败路径、重定向、重试与大小上限。
 *
 * 用本机回环的一次性 ServerSocket 当夹具，不访问外部网络；被测代码仍然是真实的
 * `HttpURLConnection` 路径（含 User-Agent 与超时参数）。
 */
class HttpUpdateManifestPortTest {

    private val validJson = """
        {"versionCode":7,"versionName":"0.2.1","notes":"修复若干问题","pageUrl":"https://example.test/r"}
    """.trimIndent()

    /** 一次应答的脚本：status=0 表示只接受连接不写响应（模拟读超时）。 */
    private data class Reply(
        val status: Int = 200,
        val body: String = "",
        val hangMillis: Long = 0,
        val location: String? = null,
    )

    /** 按脚本逐连接应答的本机 HTTP 服务；脚本用完后静默接受不响应。 */
    private class ScriptedServer(private val replies: List<Reply>) : AutoCloseable {
        private val server = ServerSocket(0)
        val requests: MutableList<String> = java.util.Collections.synchronizedList(mutableListOf())

        init {
            Thread {
                for (reply in replies) {
                    try {
                        val socket = server.accept()
                        Thread {
                            try {
                                socket.use { s ->
                                    val reader = s.getInputStream().bufferedReader()
                                    val headers = StringBuilder()
                                    while (true) {
                                        val line = reader.readLine() ?: break
                                        headers.append(line).append("\r\n")
                                        if (line.isEmpty()) break
                                    }
                                    requests += headers.toString()
                                    if (reply.hangMillis > 0) {
                                        Thread.sleep(reply.hangMillis)
                                        return@use
                                    }
                                    val bytes = reply.body.toByteArray(Charsets.UTF_8)
                                    val out = s.getOutputStream()
                                    val head = StringBuilder()
                                    head.append("HTTP/1.1 ${reply.status} Test\r\n")
                                    head.append("Content-Length: ${bytes.size}\r\n")
                                    head.append("Content-Type: application/json\r\n")
                                    reply.location?.let { head.append("Location: $it\r\n") }
                                    head.append("Connection: close\r\n\r\n")
                                    out.write(head.toString().toByteArray())
                                    out.write(bytes)
                                    out.flush()
                                }
                            } catch (_: Exception) {
                            }
                        }.apply { isDaemon = true }.start()
                    } catch (_: Exception) {
                    }
                }
            }.apply { isDaemon = true }.start()
        }

        val port: Int get() = server.localPort

        override fun close() {
            server.close()
        }
    }

    private fun portFor(
        server: ScriptedServer,
        readTimeoutMillis: Int = 2_000,
        sleeps: MutableList<Long> = mutableListOf(),
        maxBodyBytes: Int = UpdateCheckDefaults.MAX_BODY_BYTES,
    ) = HttpUpdateManifestPort(
        url = "http://127.0.0.1:${server.port}/latest.json",
        userAgent = "hehe-test/9 (update check)",
        connectTimeoutMillis = 500,
        readTimeoutMillis = readTimeoutMillis,
        maxBodyBytes = maxBodyBytes,
        sleep = { sleeps += it },
    )

    private fun assertFailure(expected: UpdateFetchFailure, result: UpdateFetchResult) {
        assertTrue("期望失败 $expected，实际 $result", result is UpdateFetchResult.Failure)
        assertEquals(expected, (result as UpdateFetchResult.Failure).reason)
    }

    @Test
    fun validResponseParsesUtf8AndSendsExplicitUserAgent() {
        ScriptedServer(listOf(Reply(body = validJson))).use { server ->
            val result = portFor(server).fetch()

            assertTrue(result is UpdateFetchResult.Success)
            val manifest = (result as UpdateFetchResult.Success).manifest
            assertEquals(7, manifest.versionCode)
            assertEquals("修复若干问题", manifest.notes)
            assertTrue(
                "请求必须带明确 User-Agent，实际请求头：\n${server.requests}",
                server.requests.first().contains("User-Agent: hehe-test/9 (update check)"),
            )
        }
    }

    @Test
    fun follows302RedirectToAnotherEndpoint() {
        ScriptedServer(listOf(Reply(body = validJson))).use { target ->
            val location = "http://127.0.0.1:${target.port}/latest.json"
            ScriptedServer(listOf(Reply(status = 302, body = "", location = location))).use { redirect ->
                val result = portFor(redirect).fetch()

                assertTrue("302 后应跟随并解析 JSON，实际 $result", result is UpdateFetchResult.Success)
                assertEquals(7, (result as UpdateFetchResult.Success).manifest.versionCode)
                assertTrue("应请求过重定向目标", target.requests.size == 1)
            }
        }
    }

    @Test
    fun non200ResponseReportsHttpStatusWithoutRetry() {
        ScriptedServer(listOf(Reply(status = 404))).use { server ->
            val sleeps = mutableListOf<Long>()
            val result = portFor(server, sleeps = sleeps).fetch()

            assertFailure(UpdateFetchFailure.HTTP_STATUS, result)
            assertTrue("HTTP 非 200 不应重试", sleeps.isEmpty())
        }
    }

    @Test
    fun emptyBodyReportsParseFailure() {
        ScriptedServer(listOf(Reply(body = ""))).use { server ->
            assertFailure(UpdateFetchFailure.PARSE, portFor(server).fetch())
        }
    }

    @Test
    fun malformedJsonReportsParseFailure() {
        ScriptedServer(listOf(Reply(body = "{not json"))).use { server ->
            assertFailure(UpdateFetchFailure.PARSE, portFor(server).fetch())
        }
    }

    @Test
    fun oversizedResponseIsRejected() {
        val huge = " ".repeat(UpdateCheckDefaults.MAX_BODY_BYTES + 16) + validJson
        ScriptedServer(listOf(Reply(body = huge))).use { server ->
            assertFailure(UpdateFetchFailure.PARSE, portFor(server).fetch())
        }
    }

    @Test
    fun readTimeoutReportsTimeoutAndRetriesOnceWithInterval() {
        ScriptedServer(
            listOf(
                Reply(hangMillis = 1_500),
                Reply(hangMillis = 1_500),
            ),
        ).use { server ->
            val sleeps = mutableListOf<Long>()
            val result = portFor(server, readTimeoutMillis = 200, sleeps = sleeps).fetch()

            assertFailure(UpdateFetchFailure.TIMEOUT, result)
            assertEquals("超时失败应重试 1 次", listOf(UpdateCheckDefaults.RETRY_DELAY_MS), sleeps)
        }
    }

    @Test
    fun firstAttemptTimeoutThenSuccessReturnsManifest() {
        ScriptedServer(
            listOf(
                Reply(hangMillis = 1_500),
                Reply(body = validJson),
            ),
        ).use { server ->
            val sleeps = mutableListOf<Long>()
            val result = portFor(server, readTimeoutMillis = 200, sleeps = sleeps).fetch()

            assertTrue("重试成功后应返回清单，实际 $result", result is UpdateFetchResult.Success)
            assertEquals(listOf(UpdateCheckDefaults.RETRY_DELAY_MS), sleeps)
        }
    }

    @Test
    fun connectionRefusedReportsNetworkFailure() {
        val unusedPort = ServerSocket(0).use { it.localPort }
        val sleeps = mutableListOf<Long>()
        val port = HttpUpdateManifestPort(
            url = "http://127.0.0.1:$unusedPort/latest.json",
            userAgent = "hehe-test/9",
            connectTimeoutMillis = 200,
            readTimeoutMillis = 200,
            sleep = { sleeps += it },
        )

        assertFailure(UpdateFetchFailure.NETWORK, port.fetch())
        assertEquals("网络失败应重试 1 次", listOf(UpdateCheckDefaults.RETRY_DELAY_MS), sleeps)
    }
}
