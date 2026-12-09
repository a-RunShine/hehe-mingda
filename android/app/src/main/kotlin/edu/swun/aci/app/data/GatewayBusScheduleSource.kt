package edu.swun.aci.app.data

import android.content.Context
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.campus.bus.BusCache
import edu.swun.aci.campus.bus.BusCacheEntry
import edu.swun.aci.campus.bus.BusDaySchedule
import edu.swun.aci.campus.bus.BusDayType
import edu.swun.aci.campus.bus.BusDirection
import edu.swun.aci.campus.bus.BusFetch
import edu.swun.aci.campus.bus.BusSchedule
import edu.swun.aci.campus.bus.BusScheduleParse
import edu.swun.aci.campus.bus.BusScheduleParser
import edu.swun.aci.campus.bus.BusScheduleSource
import edu.swun.aci.campus.bus.BusSourceDeparture
import edu.swun.aci.signer.RedactedSummary
import edu.swun.aci.signer.session.CampusSession
import edu.swun.aci.signer.session.CampusSite
import edu.swun.aci.signer.session.HumanReason
import edu.swun.aci.signer.session.Method
import edu.swun.aci.signer.session.SiteReadiness
import edu.swun.aci.signer.session.SiteRequest
import edu.swun.aci.signer.session.SiteResponse
import java.io.File
import java.time.LocalDate
import java.time.LocalTime
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/**
 * 校车时刻原生网关适配器（#366）：调用 `/baseCampus/bustime/getBusTimes.do`，
 * 解析并交由 [BusScheduleParser.parse] 校验排序，不把坏数据静默吞掉。
 */
class GatewayBusScheduleSource(
    private val session: CampusSession,
    private val timesPath: String = PATH_BUS_TIMES,
) : BusScheduleSource {

    override suspend fun fetch(): BusFetch {
        when (val readiness = session.ensure(CampusSite.NATIVE_GATEWAY)) {
            SiteReadiness.Ready -> Unit
            is SiteReadiness.NeedsHuman -> return when (readiness.reason) {
                HumanReason.NO_CREDENTIAL -> BusFetch.NoData(ReadoutReason.NO_DATA)
                HumanReason.PAGE_CONTRACT_BROKEN -> BusFetch.Failure(
                    ReadoutReason.TRANSPORT,
                    RedactedSummary.scrub(readiness.detail),
                )
                else -> BusFetch.Failure(
                    ReadoutReason.SESSION,
                    RedactedSummary.scrub(readiness.detail),
                )
            }
        }

        val request = SiteRequest(path = timesPath, method = Method.POST, idempotent = true)
        return when (val resp = session.call(CampusSite.NATIVE_GATEWAY, request)) {
            is SiteResponse.Ok -> parsePayload(resp.json)
            is SiteResponse.SessionExpired,
            is SiteResponse.ShieldBlocked,
            -> BusFetch.Failure(ReadoutReason.SESSION, "校车接口需要重新验证会话")
            is SiteResponse.BusinessError -> BusFetch.Failure(
                ReadoutReason.TRANSPORT,
                RedactedSummary.scrub("业务错误 ${resp.code}: ${resp.message}"),
            )
            is SiteResponse.TransportFailed -> BusFetch.Failure(
                ReadoutReason.TRANSPORT,
                RedactedSummary.scrub(resp.detail),
            )
            is SiteResponse.SignedRejected -> BusFetch.Failure(
                ReadoutReason.TRANSPORT,
                RedactedSummary.scrub(resp.detail),
            )
        }
    }

    internal fun parsePayload(payload: JsonObject?): BusFetch {
        if (payload == null) return BusFetch.NoData(ReadoutReason.NO_DATA)
        val dataObj = payload["data"] as? JsonObject
        val items = (payload["data"] as? JsonArray)
            ?: (dataObj?.get("busTimeList") as? JsonArray)
            ?: (payload["busTimeList"] as? JsonArray)
            ?: (payload["list"] as? JsonArray)
            ?: (payload["items"] as? JsonArray)
            ?: (dataObj?.get("list") as? JsonArray)
            ?: (dataObj?.get("items") as? JsonArray)
            ?: return BusFetch.NoData(ReadoutReason.NO_DATA)

        if (items.isEmpty()) return BusFetch.NoData(ReadoutReason.NO_DATA)

        val rows = mutableListOf<BusSourceDeparture>()
        for (elem in items) {
            val obj = runCatching { elem.jsonObject }.getOrNull() ?: continue
            val timeStr = obj.str("startTime")
                ?: obj.str("departureTime")
                ?: obj.str("time")
                ?: obj.str("fcsj")
                ?: continue
            val dirRaw = obj.str("direction")
                ?: obj.str("lineName")
                ?: obj.str("routeName")
                ?: obj.str("lxmc")
                ?: ""
            val dayRaw = obj.str("dayType")
                ?: obj.str("busType")
                ?: obj.str("typeName")
                ?: obj.str("bc")
                ?: ""
            // 单行认不出「方向 / 日期类型」时跳过这一行，不拿一行坏数据否决整张时刻表：
            // 真实网关只要混进「教职工班车」这类标签就会发生。全部行都认不出才算 CORRUPT。
            val direction = when {
                dirRaw.contains("武侯") && !dirRaw.startsWith("武侯") -> BusDirection.AIRPORT_TO_WUHOU
                dirRaw.startsWith("武侯") -> BusDirection.WUHOU_TO_AIRPORT
                else -> null
            } ?: continue
            val dayType = when {
                dayRaw.contains("双休") || dayRaw.contains("周末") || dayRaw.contains("节假") ->
                    BusDayType.WEEKEND_HOLIDAY
                dayRaw.contains("工作日") || dayRaw.contains("平时") -> BusDayType.WEEKDAY
                else -> null
            } ?: continue
            rows += BusSourceDeparture(direction = direction, dayType = dayType, time = timeStr)
        }

        if (rows.isEmpty()) {
            return BusFetch.Failure(
                ReadoutReason.CORRUPT,
                "校车时刻表所有行都无法识别方向或日期类型",
            )
        }

        return when (val parsed = BusScheduleParser.parse(rows)) {
            is BusScheduleParse.Ok -> BusFetch.Ok(parsed.schedule)
            is BusScheduleParse.Malformed -> BusFetch.Failure(
                ReadoutReason.CORRUPT,
                parsed.problems.joinToString("; "),
            )
        }
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    companion object {
        const val PATH_BUS_TIMES: String = "/baseCampus/bustime/getBusTimes.do"
    }
}

/** 持久化校车时刻缓存（#366）。 */
class FileBusCache(
    private val cacheFile: File,
) : BusCache {

    constructor(context: Context) : this(File(context.filesDir, "campus-bus-cache/schedule.json"))

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = false }

    @Serializable
    private data class DayScheduleDto(
        val direction: String,
        val dayType: String,
        val times: List<String>,
    )

    @Serializable
    private data class CacheDto(
        val fetchedAtEpochMillis: Long,
        val days: List<DayScheduleDto>,
        val holidayDates: List<String>,
    )

    override fun read(): BusCacheEntry? = synchronized(lock) {
        if (!cacheFile.isFile) return null
        return try {
            val dto = json.decodeFromString<CacheDto>(cacheFile.readText(Charsets.UTF_8))
            val schedule = BusSchedule(
                days = dto.days.map { d ->
                    BusDaySchedule(
                        direction = BusDirection.valueOf(d.direction),
                        dayType = BusDayType.valueOf(d.dayType),
                        times = d.times.map { LocalTime.parse(it) },
                    )
                },
                holidayDates = dto.holidayDates.map { LocalDate.parse(it) }.toSet(),
            )
            BusCacheEntry(schedule = schedule, fetchedAtEpochMillis = dto.fetchedAtEpochMillis)
        } catch (_: Exception) {
            null
        }
    }

    override fun write(schedule: BusSchedule, fetchedAtEpochMillis: Long) = synchronized(lock) {
        cacheFile.parentFile?.mkdirs()
        val dto = CacheDto(
            fetchedAtEpochMillis = fetchedAtEpochMillis,
            days = schedule.days.map { d ->
                DayScheduleDto(
                    direction = d.direction.name,
                    dayType = d.dayType.name,
                    times = d.times.map { it.toString() },
                )
            },
            holidayDates = schedule.holidayDates.map { it.toString() },
        )
        cacheFile.writeText(json.encodeToString(dto), Charsets.UTF_8)
    }
}
