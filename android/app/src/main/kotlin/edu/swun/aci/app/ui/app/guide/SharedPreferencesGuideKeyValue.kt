package edu.swun.aci.app.ui.app.guide

import android.content.Context
import android.content.SharedPreferences

/**
 * 功能引导的正式存储：独立 SharedPreferences 文件 `swun_function_guide`。
 *
 * 为什么不塞进 `swun_ui_prefs`：那边已经有「使用须知」的 `onboarded`，
 * 两个标志同名混放以后一定会被误用。独立文件也让「备份 / 清理功能引导记录」
 * 这类操作只影响这一个文件。
 */
class SharedPreferencesGuideKeyValue(context: Context) : GuideKeyValue {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    override fun getBoolean(key: String, defaultValue: Boolean): Boolean =
        prefs.getBoolean(key, defaultValue)

    override fun putBoolean(key: String, value: Boolean) {
        prefs.edit().putBoolean(key, value).apply()
    }

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    private companion object {
        const val FILE_NAME = "swun_function_guide"
    }
}
