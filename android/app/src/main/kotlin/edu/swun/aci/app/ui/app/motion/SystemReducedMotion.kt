package edu.swun.aci.app.ui.app.motion

import android.content.ContentResolver
import android.database.ContentObserver
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

private var platformSetting: SharedMotionSetting? = null

// Android has one application resolver per process; retain that resolver, never an Activity.
@Synchronized
private fun systemMotionSetting(resolver: ContentResolver): SharedMotionSetting {
    val key = Settings.Global.ANIMATOR_DURATION_SCALE
    return platformSetting ?: SharedMotionSetting(
        read = { Settings.Global.getFloat(resolver, key, 1f) == 0f },
        observe = { refresh ->
            val observer = object : ContentObserver(Handler(Looper.getMainLooper())) {
                override fun onChange(selfChange: Boolean) = refresh()
            }
            resolver.registerContentObserver(Settings.Global.getUriFor(key), false, observer)
            val stop = { resolver.unregisterContentObserver(observer) }
            stop
        },
    ).also { platformSetting = it }
}

/** Reads the first frame correctly and follows a live preference change without restarting the app. */
@Composable
internal fun rememberSystemReducedMotion(): Boolean {
    val resolver = LocalContext.current.applicationContext.contentResolver
    val setting = remember(resolver) { systemMotionSetting(resolver) }
    val reduced = remember(setting) { mutableStateOf(setting.current()) }
    DisposableEffect(setting) { onDispose(setting.subscribe { reduced.value = it }) }
    return reduced.value
}
