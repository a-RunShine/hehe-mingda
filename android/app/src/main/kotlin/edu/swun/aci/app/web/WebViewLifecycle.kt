package edu.swun.aci.app.web

import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebView
import java.util.Collections
import java.util.WeakHashMap

/**
 * 前台全屏登录页的 [WebView] 释放顺序 —— **一处实现，三条退出路径共用**。
 *
 * 顺序是硬的，与离屏探针的 `destroy()` 同一口径：
 * `stopLoading → loadUrl("about:blank") → removeAllViews → flush → destroy`
 * （`tests/test_android_source_contract.py` 对离屏那份逐条钉了顺序，这里保持一致）。
 *
 * 为什么不直接 `destroy()`：正在加载的页面在 destroy 时会有渲染进程侧竞态，
 * 表现为偶发崩溃；先停、再清空、再销毁是唯一稳定的写法。
 *
 * **绝不调用 `WebView.pauseTimers()`**：它是全局静态效果，会冻死同进程所有 WebView
 * 的 JS 计时器 —— 用户退出登录页的同时，后台正在跑的离屏探针会当场卡死，而日志里
 * 一句都不会提。这是本工程最贵的一条红线，源码守门逐条扫它。
 *
 * 幂等：Compose 的 `onRelease` 与返回按钮会**对同一个实例各调一次**（退出全屏时
 * 先把 state 置空触发重组、AndroidView 被移除，然后 `onRelease` 才跑）。第二次
 * `destroy()` 在部分 ROM 上不是 no-op，而是抛 `IllegalStateException` 甚至崩溃，
 * 所以这里用弱引用集合记住「已经释放过」，第二次直接返回。
 */
object WebViewLifecycle {

    private const val TAG = "WebViewLifecycle"

    /** 已经释放过的实例。弱键：WebView 被回收后不会留下引用。 */
    private val released: MutableSet<WebView> =
        Collections.newSetFromMap(WeakHashMap<WebView, Boolean>())

    fun release(view: WebView?) {
        if (view == null) return
        // 幂等门：同一实例只释放一次（Compose onRelease + 返回按钮会重复调用）。
        if (!released.add(view)) return
        try {
            view.stopLoading()
            view.loadUrl("about:blank")
            view.removeAllViews()
            // 退出登录页时把内存里的 Cookie 落盘：不 flush 的话，进程被系统回收后
            // 业务会话会「莫名消失」，而用户会以为是自己没登录成功。
            CookieManager.getInstance().flush()
        } catch (e: Exception) {
            Log.w(TAG, "释放 WebView 时出现异常（继续销毁）：" + e.javaClass.simpleName)
        } finally {
            try {
                view.destroy()
            } catch (e: Exception) {
                Log.w(TAG, "destroy 失败：" + e.javaClass.simpleName)
            }
            // 注意：这里**没有** pauseTimers()，全工程严禁调用它。
        }
    }
}
