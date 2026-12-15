package edu.swun.aci.app.clockin

import android.content.Context
import android.content.SharedPreferences
import edu.swun.aci.clockin.ClockInConfig
import edu.swun.aci.clockin.ClockInLedgerCorrupt
import edu.swun.aci.clockin.ClockInLedgerEntry
import edu.swun.aci.clockin.ClockInPhase
import edu.swun.aci.clockin.ClockInPoint
import edu.swun.aci.clockin.ClockInResult
import edu.swun.aci.clockin.ClockInStore
import edu.swun.aci.clockin.ClockInWindow
import java.time.LocalDate
import java.time.LocalDateTime
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import org.json.JSONObject

/**
 * 晚打卡进程内变更通知器：与 [edu.swun.aci.app.data.DutyRuntimeNotifier] 同款模式。
 *
 * 任何写入（账本、开关配置、提交点、今日时段缓存）在落盘的同时递增版本号，
 * 首页与详情弹层订阅后立刻重读本地真相，无需等 `onResume` 或手动刷新。
 */
class ClockInStateNotifier {

    private val state = MutableStateFlow(0L)

    val revision: StateFlow<Long> = state.asStateFlow()

    fun notifyChanged() {
        state.update { it + 1L }
    }

    companion object {
        val shared: ClockInStateNotifier = ClockInStateNotifier()
    }
}

/**
 * 晚打卡的独立存储：**两个文件**，配置 / 提交点 / 种子一份，账本一份。
 *
 * 为什么不用课堂的 DataStore：晚打卡不往 `SignerConfig` 加字段、不触发 v9 迁移。
 * 独立文件之后，清课堂配置不会连晚打卡账本一起丢，反过来也一样。
 *
 * 账本只写结构化字段（`date` / `attemptAt` / `point` / `phase` / `result` / `verifiedAt`），
 * 不写 Cookie、Authorization、token、密码或完整学号；`detail` 已由模块层脱敏。
 */
class ClockInPreferencesStore(
    context: Context,
    private val notifier: ClockInStateNotifier = ClockInStateNotifier.shared,
) : ClockInStore {

    private val appContext = context.applicationContext
    private val configPrefs: SharedPreferences =
        appContext.getSharedPreferences(FILE_CONFIG, Context.MODE_PRIVATE)
    private val ledgerPrefs: SharedPreferences =
        appContext.getSharedPreferences(FILE_LEDGER, Context.MODE_PRIVATE)

    override suspend fun loadConfig(): ClockInConfig = ClockInConfig(
        enabled = configPrefs.getBoolean(KEY_ENABLED, false),
        maxDelayMinutes = configPrefs.getInt(
            KEY_MAX_DELAY,
            ClockInConfig.DEFAULT_MAX_DELAY_MINUTES,
        ),
        notifyOnSuccess = configPrefs.getBoolean(KEY_NOTIFY_SUCCESS, false),
    ).normalized()

    override suspend fun saveConfig(config: ClockInConfig) {
        val normalized = config.normalized()
        configPrefs.edit()
            .putBoolean(KEY_ENABLED, normalized.enabled)
            .putInt(KEY_MAX_DELAY, normalized.maxDelayMinutes)
            .putBoolean(KEY_NOTIFY_SUCCESS, normalized.notifyOnSuccess)
            .apply()
        notifier.notifyChanged()
    }

    override suspend fun loadPoint(): ClockInPoint? {
        if (!configPrefs.contains(KEY_POINT_LAT)) return null
        val lat = configPrefs.getString(KEY_POINT_LAT, null)?.toDoubleOrNull() ?: return null
        val lng = configPrefs.getString(KEY_POINT_LNG, null)?.toDoubleOrNull() ?: return null
        return ClockInPoint(
            latitude = lat,
            longitude = lng,
            name = configPrefs.getString(KEY_POINT_NAME, null)
                ?: ClockInPoint.DEFAULT.name,
        )
    }

    override suspend fun savePoint(point: ClockInPoint) {
        configPrefs.edit()
            .putString(KEY_POINT_LAT, point.latitude.toString())
            .putString(KEY_POINT_LNG, point.longitude.toString())
            .putString(KEY_POINT_NAME, point.name)
            .putLong(KEY_POINT_UPDATED_AT, System.currentTimeMillis())
            .apply()
        notifier.notifyChanged()
    }

    /**
     * 点位的「最后修改时间」（epoch 毫秒）；null = 还没保存过点位。
     *
     * 详情弹层用它显示名称、坐标与最后修改时间（#355 US 26）。写进去的事实必须有出口，
     * 否则只是一个没人读的键。
     */
    fun loadPointUpdatedAt(): Long? {
        if (!configPrefs.contains(KEY_POINT_UPDATED_AT)) return null
        return configPrefs.getLong(KEY_POINT_UPDATED_AT, 0L).takeIf { it > 0L }
    }

    /**
     * 读账本：**键不存在**返回 null；**键存在但解析失败**抛 [ClockInLedgerCorrupt]。
     *
     * 两者绝不能混成一个 null：后者会被当成「今天还没写过账本」，于是可能把一次
     * 已经落上的提交再提一次（CODING_STANDARDS 第 3 条）。
     *
     * 旧版本还按日期存过随机种子（`seed_<epochDay>`）：ADR-0018 起不再读写，
     * 残留键原地保留、不报错、不迁移。
     */
    override suspend fun loadLedger(date: LocalDate): ClockInLedgerEntry? {
        val key = "entry_" + date.toEpochDay()
        if (!ledgerPrefs.contains(key)) return null
        val raw = ledgerPrefs.getString(key, null)
            ?: throw ClockInLedgerCorrupt("账本键 $key 存在但值为空")
        return try {
            decodeEntry(raw, date)
        } catch (error: Exception) {
            throw ClockInLedgerCorrupt("账本 $key 解析失败：" + error.javaClass.simpleName, error)
        }
    }

    override suspend fun saveLedger(entry: ClockInLedgerEntry) {
        val json = JSONObject()
            .put("date", entry.date.toString())
            .put("attemptAt", entry.attemptAt?.toString())
            .put("lat", entry.point.latitude)
            .put("lng", entry.point.longitude)
            .put("pointName", entry.point.name)
            .put("phase", entry.phase.name)
            .put("result", entry.result.name)
            .put("verifiedAt", entry.verifiedAt?.toString())
            .put("detail", entry.detail)
        ledgerPrefs.edit()
            .putString("entry_" + entry.date.toEpochDay(), json.toString())
            .apply()
        notifier.notifyChanged()
    }

    override suspend fun loadNotified(date: LocalDate): Set<String> =
        ledgerPrefs.getStringSet("notified_" + date.toEpochDay(), emptySet())
            ?.toSet()
            .orEmpty()

    override suspend fun markNotified(date: LocalDate, reason: String) {
        val key = "notified_" + date.toEpochDay()
        val current = ledgerPrefs.getStringSet(key, emptySet())?.toMutableSet() ?: mutableSetOf()
        current.add(reason)
        ledgerPrefs.edit().putStringSet(key, current).apply()
    }

    private fun decodeEntry(raw: String, date: LocalDate): ClockInLedgerEntry {
        val json = JSONObject(raw)
        val point = ClockInPoint(
            latitude = json.getDouble("lat"),
            longitude = json.getDouble("lng"),
            name = json.optString("pointName", ClockInPoint.DEFAULT.name),
        )
        return ClockInLedgerEntry(
            date = date,
            attemptAt = json.optString("attemptAt").takeIf { it.isNotBlank() }?.let(LocalDateTime::parse),
            point = point,
            phase = ClockInPhase.valueOf(json.getString("phase")),
            result = ClockInResult.valueOf(json.getString("result")),
            verifiedAt = json.optString("verifiedAt").takeIf { it.isNotBlank() }?.let(LocalDateTime::parse),
            detail = json.optString("detail"),
        )
    }

    /** 供调度器读取「今天时段」的展示缓存（只做界面提示，不参与提交授权）。 */
    fun cachedWindow(date: LocalDate): ClockInWindow? {
        val raw = ledgerPrefs.getString("window_" + date.toEpochDay(), null) ?: return null
        return runCatching {
            val json = JSONObject(raw)
            ClockInWindow(
                start = java.time.LocalTime.parse(json.getString("start")),
                end = java.time.LocalTime.parse(json.getString("end")),
            )
        }.getOrNull()
    }

    fun cacheWindow(date: LocalDate, window: ClockInWindow) {
        val json = JSONObject()
            .put("start", window.start.toString())
            .put("end", window.end.toString())
        ledgerPrefs.edit().putString("window_" + date.toEpochDay(), json.toString()).apply()
        notifier.notifyChanged()
    }

    companion object {
        private const val FILE_CONFIG = "clockin_config"
        private const val FILE_LEDGER = "clockin_ledger"

        private const val KEY_ENABLED = "enabled"
        private const val KEY_MAX_DELAY = "max_delay_minutes"
        private const val KEY_NOTIFY_SUCCESS = "notify_on_success"
        private const val KEY_POINT_LAT = "point_lat"
        private const val KEY_POINT_LNG = "point_lng"
        private const val KEY_POINT_NAME = "point_name"
        private const val KEY_POINT_UPDATED_AT = "point_updated_at"
    }
}
