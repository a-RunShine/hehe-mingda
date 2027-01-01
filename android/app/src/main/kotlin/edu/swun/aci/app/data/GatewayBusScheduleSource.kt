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

        val typesResp = session.call(
            CampusSite.NATIVE_GATEWAY,
            SiteRequest(path = PATH_BUS_TYPES, method = Method.POST, idempotent = true),
        )
        if (typesResp is SiteResponse.Ok) {
            val typeList = (typesResp.json?.get("busTypeList") as? JsonArray)
            if (typeList != null && typeList.isNotEmpty()) {
                return fetchCascade(typeList)
            }
        } else {
            // 类型列表请求本身失败时不要静默退回旧接口：把真实失败原因透传出去。
            failureOf(typesResp, "校车类型列表")?.let { return it }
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

    private suspend fun fetchCascade(typeList: JsonArray): BusFetch {
        val allRows = mutableListOf<BusSourceDeparture>()
        var firstFailure: BusFetch.Failure? = null
        for (typeElem in typeList) {
            val typeObj = typeElem as? JsonObject ?: return corrupt("校车类型记录不完整")
            val typeId = (typeObj["id"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
                ?: return corrupt("校车类型缺少标识")
            val typeName = typeObj.str("typeName") ?: return corrupt("校车类型缺少名称")
            val dayType = when {
                typeName.contains("周六") || typeName.contains("周日") ||
                    typeName.contains("双休") || typeName.contains("周末") ||
                    typeName.contains("节假") ->
                    BusDayType.WEEKEND_HOLIDAY
                else -> BusDayType.WEEKDAY
            }
            val dateArg = if (dayType == BusDayType.WEEKEND_HOLIDAY) "周六" else "周一"

            val stationResp = session.call(
                CampusSite.NATIVE_GATEWAY,
                SiteRequest(
                    path = PATH_BUS_STATION,
                    method = Method.POST,
                    body = edu.swun.aci.signer.session.RequestBody.Json(
                        """{"type":$typeId,"newVersion":1}""",
                    ),
                    idempotent = true,
                ),
            )
            if (stationResp !is SiteResponse.Ok) {
                failureOf(stationResp, "校车站点列表")?.let { if (firstFailure == null) firstFailure = it }
                continue
            }
            val stations = (stationResp.json?.get("stationList") as? JsonArray)
                ?: return corrupt("校车站点列表缺失")

            for (stElem in stations) {
                val stObj = stElem as? JsonObject ?: return corrupt("校车站点记录不完整")
                val startStation = stObj.str("startStation") ?: return corrupt("校车起点缺失")
                val endStation = stObj.str("endStation") ?: return corrupt("校车终点缺失")
                // 航空港-武侯 往返：站点名可能是「武侯校区 -> 南区校医院旁」或「航空港校区 -> 武侯校区」
                val involvesWuhou = startStation.contains("武侯") || endStation.contains("武侯")
                val involvesAirport = startStation.contains("航空港") || endStation.contains("航空港") ||
                    startStation.contains("南区") || endEndContainsAirport(endStation)
                if (!involvesWuhou || !involvesAirport) continue
                // Only expected routes need usable request IDs; other services are ignored.
                val id = (stObj["id"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
                    ?: return corrupt("校车路线缺少标识")
                val otherId = (stObj["otherId"] as? JsonPrimitive)?.contentOrNull?.toIntOrNull()
                    ?: return corrupt("校车返程路线缺少标识")

                val forwardDir = if (startStation.contains("武侯")) {
                    BusDirection.WUHOU_TO_AIRPORT
                } else {
                    BusDirection.AIRPORT_TO_WUHOU
                }
                val reverseDir = if (forwardDir == BusDirection.WUHOU_TO_AIRPORT) {
                    BusDirection.AIRPORT_TO_WUHOU
                } else {
                    BusDirection.WUHOU_TO_AIRPORT
                }

                fetchBusDirection(id = id, otherId = otherId, typeId = typeId, dateArg = dateArg, direction = forwardDir, dayType = dayType, out = allRows)?.let {
                    if (firstFailure == null) firstFailure = it
                }
                fetchBusDirection(id = otherId, otherId = id, typeId = typeId, dateArg = dateArg, direction = reverseDir, dayType = dayType, out = allRows)?.let {
                    if (firstFailure == null) firstFailure = it
                }
            }
        }
        // A partial successful schedule cannot establish that a failed direction
        // has no buses. Keep a previous complete cache stale at the readout layer.
        firstFailure?.let { return it }
        if (allRows.isEmpty()) return BusFetch.NoData(ReadoutReason.NO_DATA)
        val deduped = allRows.distinctBy { Triple(it.direction, it.dayType, it.time) }
        return when (val parsed = BusScheduleParser.parse(deduped)) {
            is BusScheduleParse.Ok -> BusFetch.Ok(parsed.schedule)
            is BusScheduleParse.Malformed -> BusFetch.Failure(
                ReadoutReason.CORRUPT,
                "校车时刻数据格式异常",
            )
        }
    }

    private fun endEndContainsAirport(s: String): Boolean =
        s.contains("南区") || s.contains("图书馆") || s.contains("航空港")

    private suspend fun fetchBusDirection(
        id: Int,
        otherId: Int,
        typeId: Int,
        dateArg: String,
        direction: BusDirection,
        dayType: BusDayType,
        out: MutableList<BusSourceDeparture>,
    ): BusFetch.Failure? {
        val timesResp = session.call(
            CampusSite.NATIVE_GATEWAY,
            SiteRequest(
                path = timesPath,
                method = Method.POST,
                body = edu.swun.aci.signer.session.RequestBody.Json(
                    """{"id":$id,"otherId":$otherId,"typeId":$typeId,"date":"$dateArg"}""",
                ),
                idempotent = true,
            ),
        )
        if (timesResp !is SiteResponse.Ok) return failureOf(timesResp, "校车时刻")
        val timesJson = timesResp.json ?: return corrupt("校车时刻载荷缺失")
        val list = (timesJson["busTimeList"] as? JsonArray) ?: return corrupt("校车时刻列表缺失")
        for (item in list) {
            val obj = item as? JsonObject ?: return corrupt("班次记录格式异常")
            val rawTime = obj.str("startTime")
                ?: obj.str("departureTime")
                ?: obj.str("time")
                ?: obj.str("fcsj")
                ?: obj.str("busTime")
                ?: obj.str("fcTime")
                ?: obj.str("sendTime")
                ?: return corrupt("班次缺少发车时刻")
            val timeStr = normalizeBusTime(rawTime) ?: return corrupt("班次时刻格式异常")
            out += BusSourceDeparture(direction = direction, dayType = dayType, time = timeStr)
        }
        return null
    }

    /** 把非 Ok 的会话响应翻译成带真实原因的失败；Ok 返回 null。 */
    private fun failureOf(resp: SiteResponse, what: String): BusFetch.Failure? = when (resp) {
        is SiteResponse.Ok -> null
        is SiteResponse.SessionExpired -> BusFetch.Failure(
            ReadoutReason.SESSION,
            RedactedSummary.scrub("${what}需要重新验证会话：${resp.detail}"),
        )
        is SiteResponse.ShieldBlocked -> BusFetch.Failure(
            ReadoutReason.SESSION,
            RedactedSummary.scrub("${what}被盾牌拦截：${resp.detail}"),
        )
        is SiteResponse.BusinessError -> BusFetch.Failure(
            ReadoutReason.TRANSPORT,
            RedactedSummary.scrub("${what}业务错误 ${resp.code}: ${resp.message}"),
        )
        is SiteResponse.TransportFailed -> BusFetch.Failure(
            ReadoutReason.TRANSPORT,
            RedactedSummary.scrub("${what}网络失败：${resp.detail}"),
        )
        is SiteResponse.SignedRejected -> BusFetch.Failure(
            ReadoutReason.TRANSPORT,
            RedactedSummary.scrub("${what}签名被拒：${resp.detail}"),
        )
    }

    private fun normalizeBusTime(raw: String): String? {
        val m = TIME_PREFIX_RE.find(raw) ?: return null
        val hour = m.groupValues[1].toIntOrNull() ?: return null
        val minute = m.groupValues[2].toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return "%02d:%02d".format(hour, minute)
    }

    private fun corrupt(message: String): BusFetch.Failure = BusFetch.Failure(ReadoutReason.CORRUPT, message)

    internal fun parsePayload(payload: JsonObject?): BusFetch {
        if (payload == null) return corrupt("校车时刻载荷缺失")
        val dataObj = payload["data"] as? JsonObject
        val items = (payload["data"] as? JsonArray)
            ?: (dataObj?.get("busTimeList") as? JsonArray)
            ?: (payload["busTimeList"] as? JsonArray)
            ?: (payload["list"] as? JsonArray)
            ?: (payload["items"] as? JsonArray)
            ?: (dataObj?.get("list") as? JsonArray)
            ?: (dataObj?.get("items") as? JsonArray)
            ?: return corrupt("校车时刻列表缺失")

        if (items.isEmpty()) return BusFetch.NoData(ReadoutReason.NO_DATA)

        val rows = mutableListOf<BusSourceDeparture>()
        for (elem in items) {
            val obj = runCatching { elem.jsonObject }.getOrNull() ?: continue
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
            val timeStr = obj.str("startTime")
                ?: obj.str("departureTime")
                ?: obj.str("time")
                ?: obj.str("fcsj")
                ?: return corrupt("已识别路线的班次缺少发车时刻")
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
                "校车时刻数据格式异常",
            )
        }
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    companion object {
        const val PATH_BUS_TYPES: String = "/baseCampus/bustime/getBusTypes.do"
        const val PATH_BUS_STATION: String = "/baseCampus/bustime/getBusStation.do"
        const val PATH_BUS_TIMES: String = "/baseCampus/bustime/getBusTimes.do"
        private val TIME_PREFIX_RE = Regex("""^\s*(\d{1,2})[:：](\d{2})""")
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
