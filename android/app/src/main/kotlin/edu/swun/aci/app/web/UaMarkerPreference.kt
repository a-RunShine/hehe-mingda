package edu.swun.aci.app.web

import android.content.Context
import edu.swun.aci.signer.UserAgentPolicy

/**
 * 「移除 UA 里的 `; wv)`」这个开关的**唯一**持久化位置。
 *
 * 为什么必须是持久化 + 共享：这个开关的意义是做**真机 A/B 对照**——前台全屏页手动
 * 登录一次、后台离屏探针再跑一次，两次的 UA 必须一致，否则「前台登得上、后台探不通」
 * 无法归因。开关存在界面上、只影响前台，就等于没做实验而结论仍被采信。
 *
 * 默认值 **false（保留原系统 UA）**：这是 2026-11-27 ColorOS (Android 15) 真机实测的
 * 结论 —— 系统默认 WebView UA（含 `; wv)`）在离屏探活上 4/4 全绿，而「去掉 `; wv)`」
 * 只是**候选**解释，没有任何实测证据支持它更好。把没有证据的改动设为默认，等于让用户
 * 替我们承担一个未经验证的行为变化。
 *
 * 开关仍然保留：它存在的意义是「用同一台机器、同一份会话做 A/B」——卡在两个蓝点时
 * 手动切换对照一次，比任何猜测都值钱。
 *
 * 放在这里而不是 :core-signer：SharedPreferences 是 Android Framework 的东西，
 * 纯 JVM 模块不许 import android.*（编译期边界）。纯函数 [UserAgentPolicy] 已经在
 * :core-signer 里被单测钉住，这一层只剩读写键值。
 */
object UaMarkerPreference {

    const val PREF_NAME: String = "swun_aci_webview"
    const val KEY_REMOVE_WV_MARKER: String = "remove_wv_marker"

    /**
     * 默认 **false**：保持系统原 UA（含 `; wv)`），因为它在真机离屏探活上已实测 4/4 全绿。
     *
     * 改这个值等于改「所有用户默认跑在哪个 UA 上」，所以它必须有一条显式测试，
     * 而且理由必须写在旁边 —— 不然下一个人只看到 `false` 会以为它是个疏漏。
     */
    const val DEFAULT_REMOVE_WV_MARKER: Boolean = false

    fun isRemoveMarkerEnabled(context: Context?): Boolean {
        val appContext = context?.applicationContext ?: return DEFAULT_REMOVE_WV_MARKER
        return try {
            appContext.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .getBoolean(KEY_REMOVE_WV_MARKER, DEFAULT_REMOVE_WV_MARKER)
        } catch (e: Exception) {
            // 读不到偏好不该让探针崩掉：退回默认值，界面上的开关仍显示默认态。
            DEFAULT_REMOVE_WV_MARKER
        }
    }

    fun setRemoveMarkerEnabled(context: Context, enabled: Boolean) {
        try {
            context.applicationContext
                .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_REMOVE_WV_MARKER, enabled)
                .apply()
        } catch (e: Exception) {
            // 忽略：写入失败时下一轮仍用默认值，界面会重读并显示真实状态。
        }
    }

    /** 给界面用的一行说明：当前 UA 是否已去掉 `; wv)`。 */
    fun describe(context: Context?, defaultUserAgent: String?): String {
        if (!isRemoveMarkerEnabled(context)) return "保持原 UA（含 ; wv)）"
        val effective = UserAgentPolicy.effectiveUserAgent(defaultUserAgent, removeMarker = true)
        return if (UserAgentPolicy.hasStrippedMarker(effective)) {
            "已移除 UA 中的 ; wv)（便于对照）"
        } else {
            "未发现 ; wv) 标记（UA 未改动）"
        }
    }
}
