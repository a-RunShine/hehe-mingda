package edu.swun.aci.app.data

import android.util.Log
import edu.swun.aci.app.BuildConfig

/**
 * 验收脚本的结构化日志（#261 / #264）。
 *
 * 统一 tag，事件名放在消息开头，脚本用 `adb logcat -s SWUN_ACCEPT` 逐条 grep。
 * 输出开关只有这里一处：release 构建整条链路关闭，调用点不各自判断。
 * 事件名固定为 injected / card_visible / popup_opened / notification_posted /
 * resolved / expired / cleared；功能引导另用 guide_show / guide_exit（宿主）与
 * guide_step / guide_skip / guide_done / guide_closed（引导模块）。其中
 * guide_done 只表示**真正完成**（点继续走完，或外部事实补齐最后一步）；
 * 跳过导致的收起与重播收尾记 guide_closed，不代表当前步已完成。
 */
object AcceptanceLog {

    const val TAG = "SWUN_ACCEPT"

    fun event(event: String, detail: String = "") {
        if (!BuildConfig.DEBUG) return
        Log.i(TAG, messageOf(event, detail))
    }

    /** 异常路径也用同一个 tag 与 debug 开关，避免调用方自己写第二个 `SWUN_ACCEPT` 入口。 */
    fun warning(event: String, detail: String = "") {
        if (!BuildConfig.DEBUG) return
        Log.w(TAG, messageOf(event, detail))
    }

    private fun messageOf(event: String, detail: String): String =
        if (detail.isEmpty()) event else event + " " + detail
}
