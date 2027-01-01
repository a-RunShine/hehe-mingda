package edu.swun.aci.app.ui.app.motion

/** Main-thread subscriptions to one platform setting. Idle consumers read a fresh first frame. */
internal class SharedMotionSetting(
    private val read: () -> Boolean,
    private val observe: (() -> Unit) -> (() -> Unit),
) {
    private val listeners = mutableSetOf<(Boolean) -> Unit>()
    private var cached = false
    private var stop: (() -> Unit)? = null

    fun current(): Boolean = if (listeners.isEmpty()) read() else cached

    fun subscribe(listener: (Boolean) -> Unit): () -> Unit {
        if (listeners.isEmpty()) {
            // Subscribe before the initial read so a simultaneous settings change isn't lost.
            stop = observe(::refresh)
            cached = read()
        }
        listeners += listener
        listener(cached)
        return {
            if (listeners.remove(listener) && listeners.isEmpty()) {
                stop?.invoke()
                stop = null
            }
        }
    }

    private fun refresh() {
        val latest = read()
        if (latest != cached) {
            cached = latest
            listeners.toList().forEach { it(latest) }
        }
    }
}
