package edu.swun.aci.app.widget

import android.content.Context
import android.os.PowerManager
import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 纯课表角上的温度。拉不到就不画，不挡课表。
 *
 * 什么时候才真的发请求，由 [WidgetWeatherPolicy] 决定：缓存 3 小时，
 * 并且省电或 Doze 时不发。组件心跳仍然 15 分钟走一次，但那一轮只重画，不打外网。
 */
object WidgetWeather {

    private const val TAG = "WidgetWeather"
    private const val PREF = "swun_aci_widget"
    private const val KEY = "wx_v1"
    private const val TIMEOUT_MS = 5000

    private const val URL_TEMPLATE =
        "https://api.open-meteo.com/v1/forecast" +
            "?latitude=30.5635&longitude=103.9692" +
            "&current=temperature_2m,weather_code" +
            "&timezone=Asia%2FShanghai"

    data class Info(val temp: Int, val code: Int, val at: Long)

    fun cached(context: Context, nowMillis: Long = System.currentTimeMillis()): Info? {
        val info = read(context) ?: return null
        return if (WidgetWeatherPolicy.isFresh(nowMillis, info.at)) info else null
    }

    fun refreshIfStale(
        context: Context,
        nowMillis: Long = System.currentTimeMillis(),
        powerConstrained: Boolean = powerConstrained(context),
    ): Info? {
        val existing = read(context)
        if (!WidgetWeatherPolicy.shouldFetch(nowMillis, existing?.at, powerConstrained)) {
            return existing?.takeIf { WidgetWeatherPolicy.isFresh(nowMillis, it.at) }
        }
        return try {
            val conn = (URL(URL_TEMPLATE).openConnection() as HttpURLConnection).apply {
                connectTimeout = TIMEOUT_MS
                readTimeout = TIMEOUT_MS
                requestMethod = "GET"
            }
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            conn.disconnect()
            val cur = JSONObject(body).optJSONObject("current") ?: return cached(context, nowMillis)
            if (!cur.has("temperature_2m")) return cached(context, nowMillis)
            val info = Info(
                temp = Math.round(cur.getDouble("temperature_2m")).toInt(),
                code = cur.optInt("weather_code", 3),
                at = nowMillis,
            )
            context.applicationContext
                .getSharedPreferences(PREF, Context.MODE_PRIVATE)
                .edit()
                .putString(
                    KEY,
                    JSONObject().apply {
                        put("temp", info.temp)
                        put("code", info.code)
                        put("at", info.at)
                    }.toString(),
                )
                .apply()
            info
        } catch (e: Exception) {
            Log.d(TAG, "天气拉取失败（不画）：" + e.javaClass.simpleName)
            null
        }
    }

    private fun powerConstrained(context: Context): Boolean {
        val manager = context.applicationContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
            ?: return false
        return manager.isDeviceIdleMode || manager.isPowerSaveMode
    }

    private fun read(context: Context): Info? {
        val raw = context.applicationContext
            .getSharedPreferences(PREF, Context.MODE_PRIVATE)
            .getString(KEY, null) ?: return null
        return try {
            val obj = JSONObject(raw)
            Info(obj.getInt("temp"), obj.optInt("code", 3), obj.getLong("at"))
        } catch (e: Exception) {
            null
        }
    }
}
