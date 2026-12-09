package edu.swun.aci.app.widget

import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.res.Configuration
import android.os.Looper
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 桌面组件的刷新入口。
 *
 * 签到成功、自动值守开关、课表同步、退出登录走 [requestImmediate]，不等心跳。
 * 心跳只负责时间往前走。每次都按当前本机记录重算，不读一份旧快照缓存。
 */
object WidgetUpdater {

    private const val TAG = "WidgetUpdater"

    /** 主线程上的即时刷新丢到这里，避免在主线程 runBlocking 读 DataStore。 */
    private val refreshScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun requestImmediate(context: Context, reason: String) {
        val app = context.applicationContext
        dispatchWidgetRefresh(reason) {
            if (Looper.myLooper() == Looper.getMainLooper()) {
                refreshScope.launch { refreshSafely(app) }
            } else {
                refreshSafely(app)
            }
        }
    }

    /**
     * 异步请求刷新：立刻返回，DataStore 读取与天气网络请求都交给 [refreshScope]。
     *
     * 给有系统时限的调用方（如开机广播的 `goAsync()` 窗口）用：[requestImmediate]
     * 在非主线程会同步跑完整段刷新，而天气请求的连接与读取各 5 秒超时，足以把广播
     * 处理拖过系统时限。需要等刷新完成的调用方仍用 [refresh]。
     */
    fun requestImmediateAsync(context: Context, reason: String) {
        val app = context.applicationContext
        dispatchWidgetRefresh(reason) {
            refreshScope.launch { refreshSafely(app) }
        }
    }

    private fun refreshSafely(app: Context) {
        runCatching { refresh(app) }
            .onFailure { error -> Log.w(TAG, "即时刷新失败：" + error.javaClass.simpleName) }
    }

    fun refresh(context: Context) {
        val app = context.applicationContext
        val manager = AppWidgetManager.getInstance(app) ?: return
        if (Looper.myLooper() != Looper.getMainLooper()) {
            runCatching { WidgetWeather.refreshIfStale(app) }
        }
        val sign = SnapshotBuilder.build(app, WidgetSurface.SIGN)
        val plain = SnapshotBuilder.build(app, WidgetSurface.PLAIN)
        try {
            BaseWidgetProvider.ALL.forEach { cls ->
                val snap = if (isPlain(cls)) plain else sign
                bind(app, manager, cls, snap)
            }
        } catch (e: Exception) {
            Log.w(TAG, "渲染组件失败：" + e.javaClass.simpleName)
        }
        if (BaseWidgetProvider.anyBound(app)) WidgetAlarm.scheduleNext(app) else WidgetAlarm.cancel(app)
    }

    private fun isPlain(cls: Class<out BaseWidgetProvider>): Boolean =
        cls == PlainSmallWidgetProvider::class.java || cls == PlainMediumWidgetProvider::class.java

    private fun bind(
        context: Context,
        manager: AppWidgetManager,
        cls: Class<out BaseWidgetProvider>,
        snap: WidgetSnapshot,
    ) {
        val ids = manager.getAppWidgetIds(ComponentName(context, cls))
        if (ids.isEmpty()) return
        val variant = if (isPlain(cls)) WidgetRenderer.Variant.PLAIN else WidgetRenderer.Variant.SIGN
        val portrait = context.resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE
        ids.forEach { id ->
            val (width, height) = sizeOf(manager, id, portrait)
            runCatching {
                manager.updateAppWidget(id, WidgetRenderer.render(context, variant, snap, width, height))
            }.onFailure { error ->
                Log.w(TAG, "组件 " + id + " 渲染失败：" + error.javaClass.simpleName)
            }
        }
    }

    private fun sizeOf(manager: AppWidgetManager, id: Int, portrait: Boolean): Pair<Int, Int> {
        val options = runCatching { manager.getAppWidgetOptions(id) }.getOrNull()
        val minW = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0) ?: 0
        val maxW = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH, 0) ?: 0
        val minH = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 0) ?: 0
        val maxH = options?.getInt(AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0) ?: 0
        if (minW <= 0 && maxW <= 0) return 160 to 160
        return WidgetSizing.fromOptions(minW, maxW, minH, maxH, portrait)
    }
}
