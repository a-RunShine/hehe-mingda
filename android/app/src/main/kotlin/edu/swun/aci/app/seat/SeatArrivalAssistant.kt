package edu.swun.aci.app.seat

import android.Manifest
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.core.content.ContextCompat
import edu.swun.aci.seat.*
import kotlinx.coroutines.*
import java.time.LocalDateTime
import kotlin.coroutines.resume

/**
 * Optional local geofence. The OS event is deliberately only a reason to query school records
 * and remind the reader; proximity is neither a seat scan nor proof of official attendance.
 */
internal object SeatArrivalAssistant {
    private const val PREF = "seat_arrival_reminder"
    private const val RADIUS_METERS = 45f
    private const val ACTION = "edu.swun.aci.seat.ARRIVAL_REMINDER"
    private val armed = mutableMapOf<LibraryArrivalZone, String>()
    private val handling = mutableSetOf<String>()
    private fun prefs(context: Context) = context.getSharedPreferences(PREF, Context.MODE_PRIVATE)
    private fun manager(context: Context) = context.getSystemService(LocationManager::class.java)
    fun preciseAllowed(context: Context) = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
        PackageManager.PERMISSION_GRANTED
    fun backgroundAllowed(context: Context) = preciseAllowed(context) &&
        (Build.VERSION.SDK_INT < 29 || ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION) ==
            PackageManager.PERMISSION_GRANTED)
    fun configured(context: Context, zone: LibraryArrivalZone) = point(context, zone) != null

    private data class Point(val lat: Double, val lon: Double)
    private fun point(context: Context, zone: LibraryArrivalZone): Point? {
        val parts = prefs(context).getString("point_${zone.name}", null)?.split(",") ?: return null
        if (parts.size != 2) return null
        val lat = parts[0].toDoubleOrNull()?.takeIf { it in -90.0..90.0 } ?: return null
        val lon = parts[1].toDoubleOrNull()?.takeIf { it in -180.0..180.0 } ?: return null
        return Point(lat, lon)
    }
    @Suppress("MissingPermission", "DEPRECATION")
    suspend fun calibrateHere(context: Context, zone: LibraryArrivalZone): Boolean {
        if (!preciseAllowed(context) || Build.VERSION.SDK_INT < 30) return false
        val locationManager = manager(context) ?: return false
        val provider = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).firstOrNull {
            runCatching { locationManager.isProviderEnabled(it) }.getOrDefault(false)
        } ?: return false
        val location: Location = withTimeoutOrNull(18_000) {
            suspendCancellableCoroutine { continuation ->
                val signal = CancellationSignal()
                continuation.invokeOnCancellation { signal.cancel() }
                try {
                    locationManager.getCurrentLocation(provider, signal, context.mainExecutor) { fix ->
                        if (continuation.isActive) continuation.resume(fix)
                    }
                } catch (_: Exception) {
                    if (continuation.isActive) continuation.resume(null)
                }
            }
        } ?: return false
        val age = SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos
        if (location.isFromMockProvider || !location.hasAccuracy() || location.accuracy > 30f ||
            age !in 0..20_000_000_000L) return false
        prefs(context).edit().putString("point_${zone.name}", "${location.latitude},${location.longitude}").apply()
        syncCurrent(context)
        return true
    }

    @Synchronized
    fun clear(context: Context, zone: LibraryArrivalZone) {
        prefs(context).edit().remove("point_${zone.name}").remove("notified_${zone.name}").apply()
        remove(context, zone)
    }

    fun syncCurrent(context: Context) {
        val now = LocalDateTime.now(SeatRules.SHANGHAI_ZONE)
        val snapshot = SeatRuntime.attendanceSnapshot(context, now)
        sync(context, if (snapshot.corrupted) emptyList() else SeatAttendancePlanner.groups(snapshot.segments, snapshot.attendance), now)
    }

    @Suppress("MissingPermission")
    @Synchronized
    fun sync(context: Context, groups: List<SeatAttendanceGroup>, now: LocalDateTime) {
        val targets = if (backgroundAllowed(context)) SeatArrivalPolicy.targets(groups, now) else emptyList()
        for (zone in LibraryArrivalZone.entries) {
            val target = targets.singleOrNull { it.zone == zone }
            val point = point(context, zone)
            if (target == null || point == null || prefs(context).getString("notified_${zone.name}", null) == target.identity) {
                remove(context, zone)
                continue
            }
            if (armed[zone] == target.identity) continue
            remove(context, zone)
            val duration = java.time.Duration.between(now, target.expiresAt).toMillis().coerceAtLeast(1)
            runCatching {
                val locationManager = manager(context) ?: return@runCatching
                locationManager.addProximityAlert(point.lat, point.lon, RADIUS_METERS, duration, pending(context, zone))
                armed[zone] = target.identity
            }
        }
    }

    private fun pending(context: Context, zone: LibraryArrivalZone): PendingIntent =
        PendingIntent.getBroadcast(context, 2350 + zone.ordinal,
            Intent(context, SeatArrivalReceiver::class.java).setAction(ACTION)
                .setData(Uri.parse("swun-aci://seat-arrival/${zone.name}")),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE)

    private fun remove(context: Context, zone: LibraryArrivalZone) {
        runCatching { manager(context)?.removeProximityAlert(pending(context, zone)) }
        armed.remove(zone)
    }

    fun receiveZone(intent: Intent): LibraryArrivalZone? =
        if (intent.action != ACTION || !intent.getBooleanExtra(LocationManager.KEY_PROXIMITY_ENTERING, false)) null
        else LibraryArrivalZone.entries.firstOrNull { it.name == intent.data?.lastPathSegment }

    suspend fun onArrival(context: Context, zone: LibraryArrivalZone) {
        val now = LocalDateTime.now(SeatRules.SHANGHAI_ZONE)
        if (!backgroundAllowed(context) || !configured(context, zone)) return
        val snapshot = SeatRuntime.attendanceSnapshot(context, now)
        if (snapshot.corrupted) return
        val target = SeatArrivalPolicy.targets(SeatAttendancePlanner.groups(snapshot.segments, snapshot.attendance), now)
            .singleOrNull { it.zone == zone } ?: return
        val key = target.identity
        synchronized(this) {
            if (prefs(context).getString("notified_${zone.name}", null) == key || !handling.add(key)) return
        }
        try {
            // The only network action here is the same read-only status reconciliation as the receipt.
            withTimeoutOrNull(6_000) {
                try { SeatRuntime.desk(context).refreshOfficialAttendance(target.group.date) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { /* A failed read still requires official verification. */ }
            }
            val fresh = SeatRuntime.attendanceSnapshot(context, LocalDateTime.now(SeatRules.SHANGHAI_ZONE))
            if (fresh.corrupted) return
            val match = SeatAttendancePlanner.groups(fresh.segments, fresh.attendance).singleOrNull {
                it.date == target.group.date && it.room.id == target.group.room.id && it.seat == target.group.seat &&
                    it.startMinute == target.group.startMinute &&
                    it.segments.firstOrNull()?.reserveId == target.group.segments.firstOrNull()?.reserveId
            } ?: return
            if (!backgroundAllowed(context) || !configured(context, zone) ||
                !edu.swun.aci.app.notify.NotificationHelper.hasPostNotificationPermission(context)) return
            val confirmed = match.checkInStatus == CheckInStatus.CHECKED_IN
            AndroidSeatNotifier(context).notify(SeatNotification(
                kind = if (confirmed) SeatNotificationKind.ATTENDANCE_SUCCESS else SeatNotificationKind.ATTENDANCE_UNVERIFIED,
                priority = if (confirmed) SeatNotificationPriority.QUIET_RESULT else SeatNotificationPriority.HIGH_ALERT,
                date = match.date, seat = match.seat,
                title = if (confirmed) "学校已确认签到" else "接近${zone.label} · 请核对签到",
                body = "${match.room.name} ${match.seat} 号。"+ if (confirmed) "学校记录已签到。"
                    else "按学习通现场提示办理；附近定位不是签到凭证。",
                nextAction = "查看我的预约",
            ))
            prefs(context).edit().putString("notified_${zone.name}", key).apply()
            synchronized(this) { remove(context, zone) }
        } finally {
            synchronized(this) { handling.remove(key) }
        }
    }
}

class SeatArrivalReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val zone = SeatArrivalAssistant.receiveZone(intent) ?: return
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try { SeatArrivalAssistant.onArrival(context.applicationContext, zone) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { /* The normal time-based reminder stays available. */ }
            finally { pending.finish() }
        }
    }
}
