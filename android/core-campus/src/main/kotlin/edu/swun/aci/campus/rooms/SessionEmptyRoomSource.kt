package edu.swun.aci.campus.rooms

import edu.swun.aci.signer.session.CampusSession
import edu.swun.aci.signer.session.CampusSite
import edu.swun.aci.signer.session.HumanReason
import edu.swun.aci.signer.session.Method
import edu.swun.aci.signer.session.RequestBody
import edu.swun.aci.signer.session.SiteReadiness
import edu.swun.aci.signer.session.SiteRequest
import edu.swun.aci.signer.session.SiteResponse
import java.time.LocalDate
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 生产空闲教室来源（#365）：走 [CampusSession] 的 [CampusSite.JWXT] 站点，
 * 负责正方翻页、楼栋与教室字段拆分及响应/错误脱敏。
 */
class SessionEmptyRoomSource(
    private val session: CampusSession,
    private val path: String = DEFAULT_PATH,
    private val weekProvider: (LocalDate) -> Int = { 1 },
    private val campusCodeMap: Map<Campus, String> = DEFAULT_CAMPUS_CODES,
    private val showCount: Int = DEFAULT_SHOW_COUNT,
    private val maxPages: Int = DEFAULT_MAX_PAGES,
) : EmptyRoomSource {

    override suspend fun fetch(query: EmptyRoomQuery): EmptyRoomFetch {
        when (val readiness = session.ensure(CampusSite.JWXT)) {
            SiteReadiness.Ready -> Unit
            is SiteReadiness.NeedsHuman -> {
                val safeDetail = scrubSecrets("${readiness.reason}: ${readiness.detail}")
                return when (readiness.reason) {
                    HumanReason.PAGE_CONTRACT_BROKEN -> EmptyRoomFetch.TransportFailed(safeDetail)
                    HumanReason.NO_CREDENTIAL -> EmptyRoomFetch.NotSynced
                    else -> EmptyRoomFetch.SessionExpired
                }
            }
        }

        val campusId = campusCodeMap[query.campus].orEmpty()
        val week = weekProvider(query.date).coerceIn(1, 30)
        val weekMask = (1L shl (week - 1)).toString()
        val dayOfWeek = query.date.dayOfWeek.value.toString()
        val slotMask = slotBitmask(query.slot).toString()

        val allRecords = mutableListOf<EmptyRoomRecord>()
        var page = 1
        while (page <= maxPages) {
            val fields = linkedMapOf(
                "fwzt" to "cx",
                "xqh_id" to campusId,
                "zcd" to weekMask,
                "xqj" to dayOfWeek,
                "jcd" to slotMask,
                "jyfs" to "0",
                "queryModel.showCount" to showCount.toString(),
                "queryModel.currentPage" to page.toString(),
                "queryModel.sortName" to "cdbh",
                "queryModel.sortOrder" to "asc",
            )
            val request = SiteRequest(
                path = path,
                method = Method.POST,
                body = RequestBody.Form(fields),
                idempotent = true,
            )
            when (val response = session.call(CampusSite.JWXT, request)) {
                is SiteResponse.Ok -> {
                    val json = response.json
                        ?: return EmptyRoomFetch.TransportFailed("空教室接口未返回 JSON 载荷")
                    val pageResult = parsePage(json)
                    allRecords.addAll(pageResult.records)
                    val reachedEnd = pageResult.records.size < showCount ||
                        (pageResult.totalPage != null && page >= pageResult.totalPage)
                    if (reachedEnd) break
                    page++
                }
                is SiteResponse.SessionExpired,
                is SiteResponse.ShieldBlocked,
                -> return EmptyRoomFetch.SessionExpired
                is SiteResponse.BusinessError -> return EmptyRoomFetch.TransportFailed(
                    scrubSecrets("业务错误 ${response.code}: ${response.message}"),
                )
                is SiteResponse.TransportFailed -> return EmptyRoomFetch.TransportFailed(
                    scrubSecrets(response.detail),
                )
                is SiteResponse.SignedRejected -> return EmptyRoomFetch.TransportFailed(
                    scrubSecrets(response.detail),
                )
            }
        }
        return EmptyRoomFetch.Ok(allRecords)
    }

    internal data class ParsedPage(
        val records: List<EmptyRoomRecord>,
        val totalPage: Int?,
    )

    internal fun parsePage(json: JsonObject): ParsedPage {
        val items = (json["items"] as? JsonArray) ?: JsonArray(emptyList())
        val totalPage = (json["totalPage"] as? JsonPrimitive)?.intOrNull
        val records = items.mapNotNull { elem -> parseRecord(elem) }
        return ParsedPage(records = records, totalPage = totalPage)
    }

    private fun parseRecord(element: JsonElement): EmptyRoomRecord? {
        val obj = runCatching { element.jsonObject }.getOrNull() ?: return null
        val rawRoom = obj.stringField("cdmc") ?: obj.stringField("cdbh") ?: return null
        val rawBuilding = obj.stringField("lh")
            ?: obj.stringField("jxlmc")
            ?: obj.stringField("cdlbmc")
            ?: inferBuildingFromRoom(rawRoom)
        val area = obj.stringField("xqmc").orEmpty()
        val roomName = stripBuildingPrefix(rawRoom, rawBuilding)
        return EmptyRoomRecord(
            buildingName = rawBuilding.ifBlank { "教学楼" },
            buildingArea = area,
            roomName = roomName.ifBlank { rawRoom },
        )
    }

    private fun JsonObject.stringField(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

    private fun inferBuildingFromRoom(room: String): String {
        val dash = room.indexOf('-')
        return if (dash > 0) room.substring(0, dash).trim() else "教学楼"
    }

    private fun stripBuildingPrefix(room: String, building: String): String {
        if (building.isNotBlank() && room.startsWith(building) && room.length > building.length) {
            return room.removePrefix(building).trimStart('-', ' ')
        }
        return room
    }

    companion object {
        const val DEFAULT_PATH: String = "/jwglxt/cdjy/cdjy_cxKxcdlb.html?doType=query&gnmkdm=N2155"
        const val DEFAULT_SHOW_COUNT: Int = 100
        const val DEFAULT_MAX_PAGES: Int = 10

        val DEFAULT_CAMPUS_CODES: Map<Campus, String> = mapOf(
            Campus.AIRPORT to "1",
            Campus.WUHOU to "2",
            Campus.TAIPINGYUAN to "3",
        )

        fun slotBitmask(slot: SlotRange): Long {
            var mask = 0L
            for (s in slot.first..slot.last) {
                mask = mask or (1L shl (s - 1))
            }
            return mask
        }

        /** 脱敏：清除错误与日志细节中的 Cookie / Authorization / JSESSIONID / totpSecret。 */
        fun scrubSecrets(text: String): String = text
            .replace(Regex("(?i)(Cookie|Set-Cookie|Authorization)\\s*[:=]\\s*[^\\r\\n;]+"), "$1=<REDACTED>")
            .replace(Regex("(?i)Bearer\\s+[A-Za-z0-9._-]+"), "Bearer <REDACTED>")
            .replace(Regex("(?i)(JSESSIONID|totpSecret|password|passwd|pwd)\\s*[:=]\\s*[^\\s,;\"']+"), "$1=<REDACTED>")
    }
}
