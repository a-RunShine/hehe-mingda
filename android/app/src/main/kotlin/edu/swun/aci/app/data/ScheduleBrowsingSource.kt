package edu.swun.aci.app.data

import edu.swun.aci.signer.SemesterSync

/** 未来学期的排课先发布在教务；历史浏览仍沿用既有考勤课表。 */
class ScheduleBrowsingSource(
    private val activeTerm: () -> String,
    private val academic: suspend (String, Int) -> SemesterSync.Outcome,
    private val attendance: suspend (String, Int) -> SemesterSync.Outcome,
) {
    suspend fun load(term: String, maxWeek: Int): SemesterSync.Outcome {
        return if (usesAcademic(term, activeTerm())) {
            academic(term, maxWeek)
        } else {
            attendance(term, maxWeek)
        }
    }

    companion object {
        fun usesAcademic(term: String, activeTerm: String): Boolean {
            val requested = termOrder(term) ?: return false
            val active = termOrder(activeTerm)
            return active == null || requested > active
        }

        private fun termOrder(term: String): Int? {
            val match = Regex("""^(\d{4})-(\d{4})-([123])$""").matchEntire(term.trim()) ?: return null
            val (first, second, semester) = match.destructured
            if (second.toInt() != first.toInt() + 1) return null
            return first.toInt() * 10 + semester.toInt()
        }
    }
}
