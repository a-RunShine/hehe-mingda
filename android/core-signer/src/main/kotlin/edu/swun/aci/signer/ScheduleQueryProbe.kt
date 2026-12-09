package edu.swun.aci.signer

/**
 * 只读 `POST schedule/querySchedule` 的解释器 —— 全屏页「今天有课却空白」的判据。
 *
 * 为什么 Slice 0 要加这一关：真机把全屏教务页渲出来了（顶部学期蓝条 + 底部 3 个 Tab），
 * 说明两个 GET 都通；但中间空着，而用户确认当天有课。两个 GET 只能证明「会话在、
 * 上下文拿得到」，证明不了 **POST + JSON 请求体** 这条链路（与 `cloud/login.py:270`
 * 的 Stage 1 第三关同源）。缺了它，「接口坏了」与「前端 JS 报错」在屏幕上完全同形。
 *
 * 脱敏口径：**只汇报条数与状态码**，绝不打印学号/姓名，也绝不打印课表条目内容
 * （条目里有课程名与教师名，同样属于身份信息）。
 */
object ScheduleQueryProbe {

    /** 学期与周次：POST 的请求体只由这两个值决定。 */
    data class Context(val term: String?, val week: Int?) {

        /** 两个值都拿到才允许发 POST：缺一个就是「上下文没齐」，不是「本周没课」。 */
        val ready: Boolean get() = !term.isNullOrBlank() && week != null && week > 0

        /** 诊断条上的短标签：`2026-2027-1 第13周`。 */
        val label: String
            get() = (term ?: "<学期未知>") + " 第" + (week?.toString() ?: "?") + "周"
    }

    /** 一次课表探针的结论：四态 + 可直接上屏/入日志的一行（已脱敏、已截断）。 */
    data class Outcome(
        val state: HealthState,
        val line: String,
        val detail: String = "",
    )

    /** 从 `schedule/school/time` 的响应里取学期与周次。
     *
     * 字段名优先级对齐 `cloud/login.py:338-341`：`todayWeekNum` 是主口径；
     * `dqzc` / `zc` 是同义字段（真机响应里会出现，但 Python 侧没用它们），
     * 作为退化来源。**拿不到就返回 null，绝不回退成第 1 周** ——
     * 静默回退会让「查不到周次」显示成「本周没课」。
     */
    fun contextOf(envelope: Map<String, Any?>?): Context {
        val cal = ProbeEnvelope.segment(envelope, PageProbeScript.SEGMENT_CAL)?.json ?: return Context(null, null)
        val data = (cal["data"] as? Map<*, *>) ?: cal
        val term = data["xnxqdm"]?.toString()?.trim()?.takeIf { it.isNotEmpty() }
        var week: Int? = null
        for (key in listOf("todayWeekNum", "dqzc", "zc")) {
            val candidate = intOf(data[key])
            if (candidate != null && candidate > 0) {
                week = candidate
                break
            }
        }
        return Context(term, week)
    }

    /**
     * 解释一次 `querySchedule` 的回传。
     *
     * 判据顺序即契约：段缺失 -> api_error（回传结构坏了）；分类器四态 -> 原样透出；
     * data 不是对象 -> api_error；否则按 `theorySchedule` + `changeSchedule` 数条数。
     */
    fun evaluate(envelope: Map<String, Any?>?, context: Context): Outcome {
        val segment = ProbeEnvelope.segment(envelope, PageProbeScript.SEGMENT_SCHEDULE)
            ?: return Outcome(
                HealthState.API_ERROR,
                "课表探针 api_error · 回传缺少 qs 段",
                "探针回传缺少 qs 段",
            )
        val classified = ProbeClassifier.classify(segment)
        if (classified.state != HealthState.OK) {
            return Outcome(
                classified.state,
                "课表探针 " + classified.state.wire + " · " + Scrub.clamp(classified.detail, 90),
                "schedule/querySchedule 异常：" + classified.detail,
            )
        }
        val json = segment.json
        val data = (json?.get("data") as? Map<*, *>)
            ?: return Outcome(
                HealthState.API_ERROR,
                "课表探针 api_error · data 不是对象",
                "schedule/querySchedule 返回非对象 data",
            )
        val theory = (data["theorySchedule"] as? List<*>)?.size ?: 0
        val change = (data["changeSchedule"] as? List<*>)?.size ?: 0
        val total = theory + change
        return Outcome(
            HealthState.OK,
            "课表 " + context.label + " · 本周 " + total + " 条（理论 " + theory + "/调课 " + change + "）",
            "",
        )
    }

    /** 上下文没齐时的显式结论：不发请求，也不冒充「本周没课」。 */
    fun skipped(context: Context): Outcome = Outcome(
        HealthState.API_ERROR,
        "课表探针跳过 · " + context.label + "（缺学期或周次）",
        "未拿到 term/week，未发 querySchedule",
    )

    /**
     * 把课表探针的结论并进整体健康结论。
     *
     * 只有「基础探针本来 OK、课表探针失败」才改写整体状态：基础探针已经异常时，
     * 它的结论更上游、更有诊断价值，不能被下游覆盖（那会让 412 变成一条课表错误）。
     */
    fun merge(base: HealthResult, outcome: Outcome): HealthResult = when {
        outcome.state == HealthState.OK -> base
        base.state != HealthState.OK -> base
        else -> HealthResult(outcome.state, "user/cal 正常，但 " + outcome.detail)
    }

    private fun intOf(value: Any?): Int? = when (value) {
        is Number -> value.toInt()
        is String -> value.trim().toIntOrNull()
        else -> null
    }
}

/** 一行诊断文案的脱敏 + 截断口径（多处复用，避免每处自己 `take(n)`）。 */
internal object Scrub {

    fun clamp(text: String?, limit: Int): String {
        val safe = RedactedSummary.scrub(text.orEmpty()).trim()
        return if (safe.length > limit) safe.take(limit - 1) + "…" else safe
    }
}

/**
 * 一轮探针的完整报告：健康结论 + 可上屏的附加行（课表探针）+ 「页面正在刷新」信号。
 *
 * @param redirected 等待回传期间页面**又起了一次导航**（瑞数 412 的二次刷新）。
 *   此时结论并未成立：注入的脚本连页面上下文一起被换掉了，回传永远不会来。
 *   把它与「超时」分开，[edu.swun.aci.app.web.OffscreenWebViewProbe.warmUpThenProbe]
 *   才能在几百毫秒内改为「等新页 finishing 后重试」，而不是干等 25 秒。
 */
data class ProbeReport(
    val result: HealthResult,
    val schedule: ScheduleQueryProbe.Outcome? = null,
    val redirected: Boolean = false,
)
