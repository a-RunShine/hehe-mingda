package edu.swun.aci.app.seat

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import edu.swun.aci.app.ui.app.SeatHomeSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Only the local receipt and the clock can change the home ticket. Never starts a seat job. */
@Composable
internal fun rememberSeatHomeSummaries(context: Context, active: Boolean, revision: Int): List<SeatHomeSummary> {
    if (!active) return emptyList()
    val summaries by produceState(emptyList<SeatHomeSummary>(), context, revision) {
        callbackFlow {
            val prefs = context.getSharedPreferences(SharedPreferencesSeatLedgerPort.FILE_NAME, Context.MODE_PRIVATE)
            val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
                if (key == null || key.startsWith(SharedPreferencesSeatLedgerPort.KEY_PREFIX)) trySend(Unit)
            }
            prefs.registerOnSharedPreferenceChangeListener(listener)
            trySend(Unit)
            val ticker = launch {
                while (isActive) {
                    delay(60_000L - Math.floorMod(System.currentTimeMillis(), 60_000L))
                    trySend(Unit)
                }
            }
            awaitClose {
                ticker.cancel()
                prefs.unregisterOnSharedPreferenceChangeListener(listener)
            }
        }.conflate().collect {
            value = withContext(Dispatchers.IO) { SeatRuntime.homeSummaries(context) }
        }
    }
    return summaries
}
