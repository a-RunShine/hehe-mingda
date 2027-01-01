package edu.swun.aci.app.ui.app

import edu.swun.aci.signer.InsightMotion

/** Keep the order of the artwork, but don't make students wait two seconds to read a report. */
internal object InsightSceneTiming {
    const val DurationMs = 480
    // Charts display at most seven weekdays. The last tuition bar is the longest authored beat.
    private val sourceEndMs = maxOf(InsightMotion.tuitionRow(6).second.endMs, InsightMotion.typeGold.endMs)

    fun linearProgress(scene: Float, beat: InsightMotion.Beat): Float {
        if (scene >= 1f) return 1f
        val elapsedInBeat = scene.coerceAtLeast(0f) * sourceEndMs - beat.delayMs
        if (beat.durationMs <= 0) return if (elapsedInBeat >= 0f) 1f else 0f
        return (elapsedInBeat / beat.durationMs).coerceIn(0f, 1f)
    }
}
