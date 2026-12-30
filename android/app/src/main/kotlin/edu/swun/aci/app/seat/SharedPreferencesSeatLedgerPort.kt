package edu.swun.aci.app.seat

import android.content.Context
import edu.swun.aci.seat.SeatLedgerPort
import java.time.LocalDate

/**
 * 预约账本的真实存储适配器：独立 SharedPreferences 文件 `seat_ledger`（按目标日一个键），
 * 不挤进 `seat_preferences`、SignerConfig 或 DataStore 主配置。
 * 编解码、缺失与损坏判定都在 `:core-seat` 的账本模块里。
 */
class SharedPreferencesSeatLedgerPort(context: Context) : SeatLedgerPort {

    private val prefs = context.applicationContext
        .getSharedPreferences(FILE_NAME, Context.MODE_PRIVATE)

    override fun savedDates(): Set<LocalDate> = prefs.all.keys.mapNotNull { key ->
        if (!key.startsWith(KEY_PREFIX)) null else runCatching { LocalDate.parse(key.removePrefix(KEY_PREFIX)) }.getOrNull()
    }.toSet()

    override fun readRaw(date: LocalDate): String? =
        prefs.getString(keyFor(date), null)

    override fun writeRaw(date: LocalDate, raw: String) {
        prefs.edit().putString(keyFor(date), raw).apply()
    }

    companion object {
        const val FILE_NAME: String = "seat_ledger"
        const val KEY_PREFIX: String = "ledger_"

        fun keyFor(date: LocalDate): String = KEY_PREFIX + date.toString()
    }
}
