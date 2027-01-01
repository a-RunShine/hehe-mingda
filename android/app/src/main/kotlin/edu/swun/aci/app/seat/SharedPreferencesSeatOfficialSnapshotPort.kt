package edu.swun.aci.app.seat

import android.content.Context
import android.content.SharedPreferences
import edu.swun.aci.seat.SeatOfficialSnapshotPort
import java.time.LocalDate

/**
 * 校方只读预约列表快照的独立持久化存储（#116 A1）。
 *
 * 与 `seat_ledger`、`seat_preferences` 分离，只存只读预约记录与校方独有连续组的签到状态，
 * 不存 Cookie、口令或学号。
 */
class SharedPreferencesSeatOfficialSnapshotPort(context: Context) : SeatOfficialSnapshotPort {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    override fun savedDates(): Set<LocalDate> = prefs.all.keys.mapNotNull { key ->
        if (!key.startsWith(KEY_PREFIX)) null
        else runCatching { LocalDate.parse(key.removePrefix(KEY_PREFIX)) }.getOrNull()
    }.toSet()

    override fun readRaw(date: LocalDate): String? =
        if (!prefs.contains(keyFor(date))) null else prefs.getString(keyFor(date), "").orEmpty()

    override fun writeRaw(date: LocalDate, raw: String) {
        prefs.edit().putString(keyFor(date), raw).commit()
    }

    private fun keyFor(date: LocalDate): String = "$KEY_PREFIX$date"

    companion object {
        const val PREFS_NAME: String = "seat_official_snapshot"
        private const val KEY_PREFIX: String = "day_"
    }
}
