package edu.swun.aci.app

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** 离屏 WebView 渲染进程回收与教务会话清理的源码级回归守门。 */
class ProbeSourceContractsTest {

    private fun source(relativeFromApp: String): String {
        var current: File? = File(System.getProperty("user.dir")).absoluteFile
        while (current != null) {
            val candidate = File(current, relativeFromApp)
            if (candidate.isFile) return candidate.readText()
            current = current.parentFile
        }
        throw IllegalStateException("找不到源码：" + relativeFromApp)
    }

    @Test
    fun `离屏探针覆写onRenderProcessGone并返回true_安全清理待重建`() {
        val probe = source("app/src/main/kotlin/edu/swun/aci/app/web/OffscreenWebViewProbe.kt")
        assertTrue("必须覆写 onRenderProcessGone", probe.contains("override fun onRenderProcessGone("))
        assertTrue(probe.contains("RenderProcessGoneDetail"))
        val fn = functionBody(probe, "override fun onRenderProcessGone(")
        assertTrue("返回 true 防止宿主进程连带崩溃", fn.contains("return true"))
        assertTrue(fn.contains("handleRenderProcessGone(view)"))
        val cleanup = functionBody(probe, "private fun handleRenderProcessGone(")
        assertTrue("清理旧实例引用", cleanup.contains("webView = null"))
        assertTrue("丢弃等待中的探针", cleanup.contains("probeChannel.clear()"))
        assertTrue("尽力销毁旧 WebView", cleanup.contains("view.destroy()"))
    }

    @Test
    fun `教务会话清理同时覆盖根路径Cookie_首次桥接异常不崩溃`() {
        val session = source("app/src/main/kotlin/edu/swun/aci/app/web/JwxtCampusSession.kt")
        val clear = functionBody(session, "fun clearJwxtSession()")
        assertTrue("必须清理根路径 https://jwxt.swun.edu.cn/", clear.contains("JWXT_ROOT_COOKIE_URL"))
        assertTrue("根路径 JSESSIONID 必须带 Path=/ 才匹配", clear.contains("Path=/"))
        val ensure = functionBody(session, "override suspend fun ensure(")
        assertTrue("必须重抛取消", ensure.contains("catch (cancelled: CancellationException)"))
        assertTrue("首次 ssoBridge(false) 的异常必须兜住", ensure.contains("catch (_: Exception)"))
    }

    private fun functionBody(source: String, signature: String): String {
        val start = source.indexOf(signature)
        if (start < 0) return ""
        val open = source.indexOf('{', start)
        if (open < 0) return ""
        var depth = 0
        for (index in open until source.length) {
            when (source[index]) {
                '{' -> depth += 1
                '}' -> {
                    depth -= 1
                    if (depth == 0) return source.substring(open + 1, index)
                }
            }
        }
        return ""
    }
}
