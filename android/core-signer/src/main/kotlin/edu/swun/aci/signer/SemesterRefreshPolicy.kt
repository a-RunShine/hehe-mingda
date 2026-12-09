package edu.swun.aci.signer

/**
 * 要不要重拉整学期，以及拉完之后写回哪一份课表。
 *
 * 这些判断原来写在界面层里：失败周会被当成「这学期就这些课」整份覆盖，
 * 服务端真的没有教师时又会因为「一条姓名都没有」每次前台同步都重拉。
 */
data class CachedSemesterSnapshot(
    val term: String,
    val syncedAtEpochMillis: Long,
    val schedule: SemesterSchedule,
    val teacherEnrichmentAttempted: Boolean,
)

object SemesterRefreshPolicy {

    /** 缓存超过这么久就重拉整学期，不管教师标记。 */
    const val STALE_MILLIS: Long = 7L * 24 * 60 * 60 * 1000

    data class Plan(
        val schedule: SemesterSchedule,
        val teacherEnrichmentAttempted: Boolean,
        val note: String,
    )

    /**
     * 没有缓存、换了学期、超过 [STALE_MILLIS]，或者还没问过教师且一条姓名都没有，才重拉。
     * 已经问过、服务端就是没给姓名时不再因为空白而反复重拉。
     */
    fun needsFullFetch(
        cached: CachedSemesterSnapshot?,
        term: String,
        nowEpochMillis: Long,
    ): Boolean {
        if (cached == null) return true
        if (cached.term != term) return true
        if (nowEpochMillis - cached.syncedAtEpochMillis > STALE_MILLIS) return true
        return !cached.teacherEnrichmentAttempted &&
            cached.schedule.items().none { it.jsxm.isNotBlank() }
    }

    /**
     * 决定落盘的课表。
     *
     * [full] 为 null 表示整学期请求抛了异常，调用方要另外记一条运行日志。
     * [failedWeeks] 大于 0 时，同一学期的已有课表只并入成功周，不整份换掉。
     */
    fun plan(
        cached: CachedSemesterSnapshot?,
        term: String,
        weekly: SemesterSchedule,
        full: SemesterSync.Outcome?,
        fetchAttempted: Boolean,
    ): Plan {
        val same = cached?.takeIf { it.term == term }
        if (full != null && full.failedWeeks > 0 && same != null) {
            return Plan(
                schedule = SemesterSync.mergeWeekInto(same.schedule, full.schedule),
                teacherEnrichmentAttempted = same.teacherEnrichmentAttempted,
                note = failureNote(full, hasCachedSameTerm = true),
            )
        }
        if (full != null && full.failedWeeks == 0 && full.courseCount > 0) {
            return Plan(
                schedule = full.schedule,
                teacherEnrichmentAttempted = true,
                note = successNote(full),
            )
        }
        if (full != null && full.failedWeeks == 0 && same == null) {
            return Plan(
                schedule = full.schedule,
                teacherEnrichmentAttempted = true,
                note = successNote(full),
            )
        }
        if (full != null && full.failedWeeks > 0) {
            return Plan(
                schedule = full.schedule,
                teacherEnrichmentAttempted = false,
                note = failureNote(full, hasCachedSameTerm = false),
            )
        }
        if (full != null && same != null) {
            return Plan(
                schedule = SemesterSync.mergeWeekInto(same.schedule, weekly),
                teacherEnrichmentAttempted = true,
                note = "整学期同步成功但没有新课块，已保留已有课表",
            )
        }
        if (same != null) {
            return Plan(
                schedule = SemesterSync.mergeWeekInto(same.schedule, weekly),
                teacherEnrichmentAttempted = same.teacherEnrichmentAttempted,
                note = if (fetchAttempted) {
                    "整学期同步没有拿到结果，已保留已有课表"
                } else {
                    "整学期：缓存仍在有效期内，跳过重拉"
                },
            )
        }
        return Plan(
            schedule = weekly,
            teacherEnrichmentAttempted = false,
            note = if (fetchAttempted) "整学期同步没有拿到结果，改用当周课表" else "",
        )
    }

    /** 整学期请求抛异常时的运行日志。只留异常类名，正文再过一遍脱敏。 */
    fun interruptedLog(errorClass: String): String =
        RedactedSummary.scrub(
            "整学期同步中断（" + errorClass + "），已保留已有课表，不影响早间同步",
        )

    private fun failureNote(full: SemesterSync.Outcome, hasCachedSameTerm: Boolean): String {
        val states = full.weekFailures.map { it.state.wire }.distinct().joinToString("、")
        val kept = if (hasCachedSameTerm) {
            "已保留原课表并并入成功周"
        } else {
            "已先保留拉到的部分课表"
        }
        return RedactedSummary.scrub(
            "整学期 " + full.failedWeeks + "/" + full.weeksRequested +
                " 周失败（" + states + "），" + kept,
        )
    }

    private fun successNote(full: SemesterSync.Outcome): String =
        "整学期课表：" + full.courseCount + " 门 / " + full.weeksWithData + "/" +
            full.weeksRequested + " 周有课，教师 " + full.teacherFilled + " 条" +
            if (full.teacherFailed > 0) "（" + full.teacherFailed + " 条详情失败）" else ""
}
