package edu.swun.aci.signer

/**
 * 全周课程元数据（真实学分）拉取的**合并与失败可见性**（#126 / #120 评审 M3）。
 *
 * ## 为什么单独成一层
 *
 * 旧实现写在 `MainActivity.refreshCourseMeta` 里：按 1..maxWeek 逐周请求
 * `schedule/queryCourseInfo`，最后一句 `if (merged.isEmpty()) return` ——
 * 全部周失败（断网 / 业务会话失效）时不写运行日志、不置失败标记，界面继续用
 * 「按节数近似」的学分。用户唯一能察觉的方式是洞察卡数字悄悄变了
 * （CODING_STANDARDS 第 3 条：静默降级必须升级成显式失败）。
 *
 * 抽出来之后，「这一轮拉到几周 / 欠了几周 / 事件怎么写」是纯函数，JVM 单测能钉死；
 * 壳层只做请求与落盘。请求本身仍然由调用方并发/串行发起（这里不碰网络）。
 */
object CourseMetaSync {

    /** 一周的拉取结果。失败必须带原因 —— 只说 false 等于让排查靠猜。 */
    sealed class Round {
        data class Success(val metas: List<CourseMeta>) : Round()
        data class Failure(val reason: String) : Round()
    }

    /**
     * 合并结果。
     *
     * [degraded] 的判据是「有任一周没拉到」，而不是「一门课都没拉到」：
     * 12 周里只成功 1 周同样会让学分少一半，界面必须能说清「这是降级数据」。
     */
    data class Merged(
        val metas: List<CourseMeta>,
        val okRounds: Int,
        val failedRounds: Int,
        val totalRounds: Int,
        /** 可直接追加进「最近运行日志」的文案：成功与降级各一份，永远非空。 */
        val event: String,
    ) {
        val degraded: Boolean get() = failedRounds > 0 || totalRounds == 0
    }

    /** 周次窗口：1..maxWeek，夹在 1..[MAX_WEEKS]。0 或负数按 1 处理（不返回空循环）。 */
    fun boundedWeeks(maxWeek: Int): Int = maxWeek.coerceIn(1, MAX_WEEKS)

    /**
     * 把一周 `queryCourseInfo` 的 HTTP 结果收成一轮。
     *
     * 200 且课程列表为空是「这一周没课」（假期、学期尾巴、周数配得比实际上课更长），
     * 记成 [Round.Success]，不能记成失败。失败只留给非 2xx。解析抛错由调用方
     * 单独收成 [Round.Failure]，不从这里猜。
     */
    fun classify(status: Int, metas: List<CourseMeta>, week: Int): Round {
        if (status !in 200..299) {
            return Round.Failure("第 " + week + " 周 HTTP " + status)
        }
        return Round.Success(metas)
    }

    /**
     * 合并逐周结果。
     *
     * 去重口径与教务一致：同课号（`kch`）多周出现时学分取**最大值** —— 学分是课程级
     * 属性，不同教学班之间不会相加，多周重复只是同一门课被重复返回。
     */
    fun merge(rounds: List<Round>): Merged {
        val merged = LinkedHashMap<String, CourseMeta>()
        var ok = 0
        var failed = 0
        var firstFailure = ""
        for (round in rounds) {
            when (round) {
                is Round.Success -> {
                    ok += 1
                    for (meta in round.metas) {
                        val key = meta.kch.ifEmpty { meta.kcm }
                        if (key.isEmpty()) continue
                        val prev = merged[key]
                        if (prev == null || meta.credits > prev.credits) merged[key] = meta
                    }
                }
                is Round.Failure -> {
                    failed += 1
                    if (firstFailure.isEmpty()) firstFailure = RedactedSummary.scrub(round.reason)
                }
            }
        }
        val total = rounds.size
        val metas = merged.values.toList()
        val reasonPart = if (firstFailure.isEmpty()) "" else "，首个失败原因：" + firstFailure
        val event = if (failed == 0 && total > 0) {
            "课程元数据就绪：" + metas.size + " 门真实学分（" + ok + "/" + total + " 周有响应）"
        } else {
            "课程元数据降级：" + metas.size + " 门真实学分（" + ok + "/" + total + " 周有响应，" +
                failed + " 周失败" + reasonPart + "）。学分卡片按已拉到的数据展示，缺的部分退回按节数近似"
        }
        return Merged(
            metas = metas,
            okRounds = ok,
            failedRounds = failed,
            totalRounds = total,
            event = event,
        )
    }

    /** 一个学期最多 30 周：配置异常大时也不会真的发 200 次请求。 */
    const val MAX_WEEKS: Int = 30
}
