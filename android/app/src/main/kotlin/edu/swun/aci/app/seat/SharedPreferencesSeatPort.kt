package edu.swun.aci.app.seat

import android.content.Context
import edu.swun.aci.seat.SeatPreferencesPort

/**
 * 座位偏好的真实存储适配器：独立 SharedPreferences 文件 `seat_preferences`，
 * 不挤进 SignerConfig / DataStore 主配置；编解码与校验都在 `:core-seat` 的深模块里。
 */
class SharedPreferencesSeatPort(context: Context) : SeatPreferencesPort {

    private val prefs = context.applicationContext
        .getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    override fun readRaw(): String? = prefs.getString(KEY_PREFERENCES, null)

    override fun writeRaw(raw: String) {
        prefs.edit().putString(KEY_PREFERENCES, raw).apply()
    }

    override fun clear() {
        prefs.edit().remove(KEY_PREFERENCES).apply()
    }

    companion object {
        const val FILE_NAME: String = "seat_preferences"
        const val KEY_PREFERENCES: String = "preferences_json"
    }
}
