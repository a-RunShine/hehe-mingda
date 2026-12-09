package edu.swun.aci.app.web

import edu.swun.aci.signer.CookieClearOutcome
import edu.swun.aci.signer.PageTransport
import edu.swun.aci.signer.RawProbeResponse
import edu.swun.aci.signer.ReloginResult
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * [PageTransport] 的 Android 实现：**只做转发**，WebView 生命周期与桥接全在
 * [OffscreenWebViewProbe] 里。
 *
 * 为什么单独成类而不是让 `OffscreenWebViewProbe` 直接 implements：纯 JVM 的
 * 编排器只认这个端口，它不该拿到 `ProbeChannel` / `WebView` 这些 Android 类型。
 */
class AndroidPageTransport(private val probe: OffscreenWebViewProbe) : PageTransport {

    /** 建 WebView 是主线程上的重活，只允许一次；fetch 并发时后来的请求等这一次落地。 */
    private val created = Mutex()

    override suspend fun fetch(
        path: String,
        method: String,
        bodyJson: String?,
    ): RawProbeResponse {
        ensureCreated()
        return probe.fetch(path, method, bodyJson)
    }

    override suspend fun reloadJwcIndex(): Boolean {
        ensureCreated()
        return probe.reloadJwcIndex()
    }

    override suspend fun clearAuthSessionPreservingRushi(): CookieClearOutcome {
        ensureCreated()
        return probe.clearAuthSessionPreservingRushi()
    }

    override suspend fun attemptSingleCasRenewLogin(username: String, password: String): ReloginResult {
        ensureCreated()
        return probe.attemptSingleCasRenewLogin(username, password)
    }

    /**
     * 没建过就建好并预热。**只建一次**：每次 fetch 都新建 WebView 会把瑞数握手丢掉，
     * 下一个请求必然 412（ADR-0004）。
     */
    private suspend fun ensureCreated() {
        if (probe.isCreated) return
        created.withLock {
            if (!probe.isCreated) probe.ensureCreatedAndWarmed()
        }
    }
}
