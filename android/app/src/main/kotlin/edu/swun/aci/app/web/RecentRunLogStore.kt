package edu.swun.aci.app.web

import android.content.Context
import android.util.Log
import edu.swun.aci.signer.RecentRunLog
import edu.swun.aci.signer.RunLogEntry
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.util.Date
import java.util.Locale

/**
 * 「最近运行日志」的落盘层：SharedPreferences + [RecentRunLog] 的纯函数。
 *
 * 为什么用 SharedPreferences 而不是文件：条目只有 30 条、单条 240 字符，一次
 * `commit` 的量远小于一次文件 fsync；而且**跨进程/跨组件读**（前台服务写、Activity 读）
 * 用同一份 `MODE_PRIVATE` 偏好最省心，不需要自己处理文件锁。
 *
 * 脱敏与裁剪全在 [RecentRunLog] 里：这一层只负责「时间怎么格式化」和「键值怎么读写」。
 */
object RecentRunLogStore {

    const val PREF_NAME: String = "swun_aci_run_log"
    const val KEY_ENTRIES: String = "entries"

    private const val TAG = "RecentRunLogStore"

    /** 追加一条。时间戳与日期在这里生成（纯模块不碰时区，才有确定性单测）。 */
    fun append(context: Context, text: String) {
        val entry = RunLogEntry(clock = clockNow(), text = text, date = LocalDate.now().toString())
        try {
            val prefs = context.applicationContext
                .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            val existing = RecentRunLog.decode(prefs.getString(KEY_ENTRIES, null))
            val next = RecentRunLog.append(existing, entry)
            // commit 而不是 apply：服务随时可能被 stopSelf 掉，异步写有丢失窗口，
            // 而丢的恰好是「这一轮发生了什么」——那正是用户要看的东西。
            prefs.edit().putString(KEY_ENTRIES, RecentRunLog.encode(next)).commit()
        } catch (e: Exception) {
            Log.w(TAG, "写入运行日志失败：" + e.javaClass.simpleName)
        }
    }

    fun read(context: Context): List<RunLogEntry> = try {
        val raw = context.applicationContext
            .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            .getString(KEY_ENTRIES, null)
        RecentRunLog.decode(raw)
    } catch (e: Exception) {
        Log.w(TAG, "读取运行日志失败：" + e.javaClass.simpleName)
        emptyList()
    }

    fun clear(context: Context) {
        try {
            context.applicationContext
                .getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .edit()
                .remove(KEY_ENTRIES)
                .commit()
        } catch (e: Exception) {
            Log.w(TAG, "清空运行日志失败：" + e.javaClass.simpleName)
        }
    }

    /** `HH:mm:ss` 本地时间。Locale.US 固定数字形态，避免某些区域用本地数字。 */
    private fun clockNow(): String =
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(System.currentTimeMillis()))
}
