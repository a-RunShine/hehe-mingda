package edu.swun.aci.app.data

import android.content.Context
import edu.swun.aci.campus.Readout
import edu.swun.aci.campus.ReadoutReason
import edu.swun.aci.app.ui.campus.calendar.SemesterCalendarCourses
import edu.swun.aci.campus.calendar.CalendarBoard
import edu.swun.aci.campus.calendar.CalendarBoardBuilder
import edu.swun.aci.campus.calendar.CalendarCourseSource
import edu.swun.aci.campus.calendar.CalendarFeed
import edu.swun.aci.campus.calendar.CalendarQuery
import edu.swun.aci.campus.calendar.CalendarSource
import edu.swun.aci.campus.calendar.CalendarSourceParser
import edu.swun.aci.campus.calendar.CalendarTerm
import edu.swun.aci.signer.RedactedSummary
import edu.swun.aci.signer.session.CampusSession
import edu.swun.aci.signer.session.CampusSite
import edu.swun.aci.signer.session.HumanReason
import edu.swun.aci.signer.session.Method
import edu.swun.aci.signer.session.SiteReadiness
import edu.swun.aci.signer.session.SiteRequest
import edu.swun.aci.signer.session.SiteResponse
import java.io.File
import java.time.Duration
import java.time.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * 校历原生网关数据源 + 持久化缓存（#366）：
 *  - 调用 `/oaCampus/sc/getXnXq.do` 并经 [CalendarSourceParser.parseCalendar] 解析；
 *  - TTL 内直接复用本地缓存，超过 TTL 回源失败时返回 [Readout.Stale]；
 *  - 通过 [CalendarBoardBuilder.build] 生成整月网格与今日高亮。
 */
class GatewayCalendarReadout(
    private val session: CampusSession,
    private val cacheFile: File,
    private val path: String = PATH_CALENDAR,
    private val ttlMillis: Long = DEFAULT_TTL_MILLIS,
    /** 本地已同步课表 → 校历有课圆点与每日课程；读不到时为空来源。 */
    private val coursesFor: () -> CalendarCourseSource = { CalendarCourseSource.NONE },
) {

    constructor(context: Context, session: CampusSession) : this(
        session = session,
        cacheFile = File(context.filesDir, "campus-calendar-cache/terms.json"),
        coursesFor = { localSemesterCourses(context) },
    )

    private val lock = Any()
    private val json = Json { ignoreUnknownKeys = false }

    @Serializable
    private data class TermDto(
        val id: String,
        val name: String,
        val startMondayIso: String,
        val weeks: Int,
    )

    @Serializable
    private data class CacheDto(
        val fetchedAtEpochMillis: Long,
        val terms: List<TermDto>,
    )

    suspend fun calendar(query: CalendarQuery, nowEpochMillis: Long): Readout<CalendarBoard> {
        val cached = readCache()
        val ageMillis = cached?.let { (nowEpochMillis - it.fetchedAtEpochMillis).coerceAtLeast(0L) }
        if (cached != null && ageMillis != null && ageMillis <= ttlMillis) {
            return buildBoard(query, cached.terms)
        }

        when (val readiness = session.ensure(CampusSite.NATIVE_GATEWAY)) {
            SiteReadiness.Ready -> Unit
            is SiteReadiness.NeedsHuman -> {
                if (cached != null && ageMillis != null) {
                    return staleBoard(query, cached.terms, ageMillis)
                }
                return when (readiness.reason) {
                    HumanReason.NO_CREDENTIAL -> Readout.Missing(ReadoutReason.NO_DATA)
                    HumanReason.PAGE_CONTRACT_BROKEN -> Readout.Failed(ReadoutReason.TRANSPORT)
                    else -> Readout.Failed(ReadoutReason.SESSION)
                }
            }
        }

        val request = SiteRequest(path = path, method = Method.POST, idempotent = true)
        return when (val resp = session.call(CampusSite.NATIVE_GATEWAY, request)) {
            is SiteResponse.Ok -> {
                val parsedTerms = parseTerms(resp.json)
                if (parsedTerms.isEmpty()) {
                    if (cached != null && ageMillis != null) {
                        staleBoard(query, cached.terms, ageMillis)
                    } else {
                        Readout.Missing(ReadoutReason.NO_DATA)
                    }
                } else {
                    // 先校验能构造出 CalendarSource 再落盘：坏数据进了缓存会 24 小时持续闪退。
                    val source = runCatching { CalendarSource(terms = parsedTerms) }.getOrNull()
                    if (source == null) {
                        if (cached != null && ageMillis != null) {
                            staleBoard(query, cached.terms, ageMillis)
                        } else {
                            Readout.Failed(ReadoutReason.CORRUPT)
                        }
                    } else {
                        writeCache(parsedTerms, nowEpochMillis)
                        buildBoard(query, parsedTerms)
                    }
                }
            }
            is SiteResponse.SessionExpired,
            is SiteResponse.ShieldBlocked,
            -> if (cached != null && ageMillis != null) {
                staleBoard(query, cached.terms, ageMillis)
            } else {
                Readout.Failed(ReadoutReason.SESSION)
            }
            is SiteResponse.BusinessError,
            is SiteResponse.TransportFailed,
            is SiteResponse.SignedRejected,
            -> if (cached != null && ageMillis != null) {
                staleBoard(query, cached.terms, ageMillis)
            } else {
                Readout.Failed(ReadoutReason.TRANSPORT)
            }
        }
    }

    internal fun parseTerms(payload: JsonObject?): List<CalendarTerm> {
        if (payload == null) return emptyList()
        val dataObj = payload["data"] as? JsonObject
        val calendarObj = (payload["calendar"] as? JsonObject) ?: (dataObj?.get("calendar") as? JsonObject)
        val termNameFallback = (payload["termName"] as? JsonPrimitive)?.contentOrNull
            ?: (dataObj?.get("termName") as? JsonPrimitive)?.contentOrNull

        val out = mutableListOf<CalendarTerm>()
        if (calendarObj != null) {
            val res = CalendarSourceParser.parseCalendar(calendarObj, termNameFallback)
            if (res is CalendarSourceParser.CalendarParseResult.Parsed) out += res.term
        }
        val list = (payload["xnXqList"] as? JsonArray)
            ?: (payload["data"] as? JsonArray)
            ?: (payload["list"] as? JsonArray)
            ?: (dataObj?.get("xnXqList") as? JsonArray)
            ?: (dataObj?.get("list") as? JsonArray)
        if (list != null) {
            for (elem in list) {
                val obj = elem as? JsonObject ?: continue
                val res = CalendarSourceParser.parseCalendar(obj, termNameFallback)
                if (res is CalendarSourceParser.CalendarParseResult.Parsed) {
                    out += res.term
                } else {
                    parseGatewayXnXqItem(obj)?.let { out += it }
                }
            }
        }
        return normalizeTerms(out)
    }

    /**
     * 按 id 去重 + 按开始日排序；相邻学期重叠时把较早的学期裁剪到较晚学期开学前一天，
     * 裁完不足一周的直接丢弃。保证返回的列表一定能构造出 [CalendarSource]。
     */
    internal fun normalizeTerms(terms: List<CalendarTerm>): List<CalendarTerm> {
        val seen = mutableSetOf<String>()
        val deduped = terms
            .filter { seen.add(it.id) }
            .sortedBy { it.start }
        val out = mutableListOf<CalendarTerm>()
        for (term in deduped) {
            val next = deduped.firstOrNull { it.start.isAfter(term.start) }
            if (next == null) {
                out += term
                continue
            }
            val weeks = (java.time.temporal.ChronoUnit.DAYS.between(term.start, next.start) / 7)
                .toInt()
                .coerceAtMost(term.weeks)
            if (weeks >= 1) {
                out += term.copy(weeks = weeks)
            }
        }
        // 裁剪后仍可能与前一项重叠（例如同一天开始但不同 id 的重复学期）。
        return out.filterIndexed { index, term ->
            index == 0 || out[index - 1].end.isBefore(term.start)
        }
    }

    private fun parseGatewayXnXqItem(obj: JsonObject): CalendarTerm? {
        val xn = (obj["xn"] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val xq = (obj["xq"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val describe = (obj["describe"] as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
        val startMs = (obj["startTime"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull() ?: return null
        val endMs = (obj["endTime"] as? JsonPrimitive)?.contentOrNull?.toLongOrNull()
        val zone = java.time.ZoneId.of("Asia/Shanghai")
        val startDate = java.time.Instant.ofEpochMilli(startMs).atZone(zone).toLocalDate()
            .with(java.time.temporal.TemporalAdjusters.previousOrSame(java.time.DayOfWeek.MONDAY))
        val weeks = if (endMs != null && endMs > startMs) {
            val endDate = java.time.Instant.ofEpochMilli(endMs).atZone(zone).toLocalDate()
            val days = java.time.temporal.ChronoUnit.DAYS.between(startDate, endDate).toInt() + 1
            ((days + 6) / 7).coerceIn(1, 30)
        } else {
            20
        }
        val id = if (xq.isNotEmpty()) "$xn-$xq" else xn
        val name = if (describe.isNotEmpty()) "$xn $describe" else id
        return CalendarTerm(id = id, name = name, start = startDate, weeks = weeks)
    }

    private fun buildBoard(query: CalendarQuery, terms: List<CalendarTerm>): Readout<CalendarBoard> {
        val source = runCatching { CalendarSource(terms = terms) }.getOrNull()
            ?: return Readout.Failed(ReadoutReason.CORRUPT)
        return CalendarBoardBuilder.build(
            feed = CalendarFeed.Loaded(source = source, age = Duration.ZERO),
            query = query,
            courses = safeCourses(),
            ttl = Duration.ofMillis(ttlMillis),
        )
    }

    private fun staleBoard(
        query: CalendarQuery,
        terms: List<CalendarTerm>,
        ageMillis: Long,
    ): Readout<CalendarBoard> {
        val source = runCatching { CalendarSource(terms = terms) }.getOrNull()
            ?: return Readout.Failed(ReadoutReason.CORRUPT)
        return CalendarBoardBuilder.build(
            feed = CalendarFeed.Loaded(source = source, age = Duration.ofMillis(ageMillis)),
            query = query,
            courses = safeCourses(),
            ttl = Duration.ofMillis(ttlMillis),
        )
    }

    private fun safeCourses(): CalendarCourseSource =
        runCatching { coursesFor() }.getOrDefault(CalendarCourseSource.NONE)

    private fun readCache(): Pair<Long, List<CalendarTerm>>? = synchronized(lock) {
        if (!cacheFile.isFile) return null
        return try {
            val dto = json.decodeFromString<CacheDto>(cacheFile.readText(Charsets.UTF_8))
            val terms = dto.terms.map {
                CalendarTerm(
                    id = it.id,
                    name = it.name,
                    start = LocalDate.parse(it.startMondayIso),
                    weeks = it.weeks,
                )
            }
            if (terms.isEmpty()) return null
            // 旧版本可能落盘过重叠/重复学期：读出来先校验，坏缓存当没有缓存处理。
            val normalized = normalizeTerms(terms)
            runCatching { CalendarSource(terms = normalized) }.getOrNull() ?: return null
            dto.fetchedAtEpochMillis to normalized
        } catch (_: Exception) {
            null
        }
    }

    private fun writeCache(terms: List<CalendarTerm>, atEpochMillis: Long) = synchronized(lock) {
        cacheFile.parentFile?.mkdirs()
        val dto = CacheDto(
            fetchedAtEpochMillis = atEpochMillis,
            terms = terms.map {
                TermDto(
                    id = it.id,
                    name = it.name,
                    startMondayIso = it.start.toString(),
                    weeks = it.weeks,
                )
            },
        )
        cacheFile.writeText(json.encodeToString(dto), Charsets.UTF_8)
    }

    private val Pair<Long, List<CalendarTerm>>.fetchedAtEpochMillis: Long get() = first
    private val Pair<Long, List<CalendarTerm>>.terms: List<CalendarTerm> get() = second

    companion object {
        const val PATH_CALENDAR: String = "/oaCampus/sc/getXnXq.do"
        const val DEFAULT_TTL_MILLIS: Long = 24L * 60L * 60L * 1000L

        /** 安全读取本地已同步课表：没同步或缓存损坏都退回空来源，不影响校历本身。 */
        private fun localSemesterCourses(context: Context): CalendarCourseSource {
            val cached = runCatching { SemesterCache(context).load() }.getOrNull() ?: return CalendarCourseSource.NONE
            if (cached.term.isBlank()) return CalendarCourseSource.NONE
            return SemesterCalendarCourses(cached.schedule, cached.term)
        }
    }
}
