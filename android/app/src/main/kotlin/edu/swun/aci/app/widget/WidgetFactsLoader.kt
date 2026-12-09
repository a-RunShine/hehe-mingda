package edu.swun.aci.app.widget

import android.content.Context
import android.util.Log
import androidx.datastore.core.CorruptionException
import edu.swun.aci.app.data.AppStateStoreProvider
import edu.swun.aci.app.data.SemesterCache
import edu.swun.aci.app.ui.app.UiPreferences
import edu.swun.aci.app.ui.app.buildTodayRows
import edu.swun.aci.signer.CourseScheduleItem
import edu.swun.aci.signer.SignRecord
import edu.swun.aci.signer.TeachingWeek
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.runBlocking

/**
 * 组件进程里能读到的事实：有没有已验证登录、课表同步过没有、自动值守开没开、
 * 今天的课、今天的已签记录。
 *
 * 「已验证登录」与「本机凭据」是两件事：保存凭据失败时用户仍可进首页，
 * 组件不能因为读不到密文就说人家「未登录」（ADR-0011）。
 *
 * 课表只来自本机同步下来的整学期缓存或当日排期。安装包里不带课表。
 * 读不出来就当作还没同步，不拿一份空结果去冒充「今天无课」。
 */
data class WidgetFacts(
    val authenticated: Boolean,
    val scheduleSynced: Boolean,
    val dutyEnabled: Boolean,
    val lessons: List<WidgetLesson>,
    val signedAtByCourse: Map<String, String>,
    val nowMinutes: Int,
)

object WidgetFactsLoader {

    private const val TAG = "WidgetFacts"

    fun load(context: Context, now: LocalDateTime = LocalDateTime.now()): WidgetFacts {
        val app = context.applicationContext
        val zone = ZoneId.systemDefault()
        val today = now.toLocalDate()
        val authenticated = UiPreferences(app).loginVerified
        val nowMinutes = now.hour * 60 + now.minute
        val disk = readDisk(app, today)
        if (disk.broken) {
            return WidgetFacts(
                authenticated = authenticated,
                scheduleSynced = false,
                dutyEnabled = false,
                lessons = emptyList(),
                signedAtByCourse = emptyMap(),
                nowMinutes = nowMinutes,
            )
        }
        val lessons = lessonsFor(app, disk.dailyCourses, now, zone)
        return WidgetFacts(
            authenticated = authenticated,
            scheduleSynced = lessons != null,
            dutyEnabled = disk.dutyEnabled,
            lessons = lessons.orEmpty(),
            signedAtByCourse = WidgetSnapshotPlanner.marksFrom(disk.records, today, zone),
            nowMinutes = nowMinutes,
        )
    }

    private data class DiskRead(
        val dutyEnabled: Boolean,
        val records: List<SignRecord>,
        val dailyCourses: List<CourseScheduleItem>?,
        val broken: Boolean,
    )

    private fun readDisk(app: Context, today: java.time.LocalDate): DiskRead {
        val store = AppStateStoreProvider.get(app)
        return try {
            runBlocking {
                val duty = store.loadConfig().dutyEnabled
                val records = store.loadDailySignRecords(today)
                val daily = store.loadDailySchedule(today)
                DiskRead(
                    dutyEnabled = duty,
                    records = records,
                    dailyCourses = daily?.todayCourses,
                    broken = false,
                )
            }
        } catch (e: CorruptionException) {
            Log.w(TAG, "本地状态读不出来，组件按未同步画")
            DiskRead(false, emptyList(), null, true)
        }
    }

    /**
     * 有整学期缓存就按当前教学周滤今天，和首页同一条规则。
     * 没有整学期缓存、但早间同步留下了今天的排期，就用那一份。
     * 两份都没有返回 null（未同步），跟「滤完是空列表」（今天无课）分开。
     */
    private fun lessonsFor(
        app: Context,
        dailyCourses: List<CourseScheduleItem>?,
        now: LocalDateTime,
        zone: ZoneId,
    ): List<WidgetLesson>? {
        val cached = try {
            SemesterCache(app).load()
        } catch (e: CorruptionException) {
            Log.w(TAG, "整学期课表缓存读不出来，改看当日排期")
            null
        }
        if (cached != null) {
            val syncedOn = Instant.ofEpochMilli(cached.syncedAtEpochMillis).atZone(zone).toLocalDate()
            val week = TeachingWeek.resolve(
                syncedOn,
                cached.week,
                now.toLocalDate(),
                UiPreferences(app).maxWeek,
            )
            val rows = buildTodayRows(cached.schedule, week, now.dayOfWeek.value)
            return rows.map { row ->
                WidgetLesson(
                    name = row.name,
                    room = row.room,
                    startMinutes = edu.swun.aci.signer.InsightEngine.toMin(row.startTime),
                    endMinutes = edu.swun.aci.signer.InsightEngine.toMin(row.endTime),
                    startLabel = row.startTime,
                    periodLabel = if (row.startSection == row.endSection) {
                        "第" + row.startSection + "节"
                    } else {
                        "第" + row.startSection + "-" + row.endSection + "节"
                    },
                )
            }
        }
        if (dailyCourses != null) return WidgetSnapshotPlanner.lessonsFromItems(dailyCourses)
        return null
    }
}
