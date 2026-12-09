package edu.swun.aci.app.notify

/**
 * 通知占位符的运行时取值。空串与 null 一样，都不写进 [vars]，渲染时当成缺数据。
 *
 * [tuitionReady] 只在用户保存过学年学费、且金额大于 0 时为 true。
 * 界面上的默认演示金额不算。
 */
data class NotifyFacts(
    val course: String? = null,
    val room: String? = null,
    val time: String? = null,
    val method: String? = null,
    val allowed: String? = null,
    val attempts: Int? = null,
    val retry: Int? = null,
    val week: Int? = null,
    val day: String? = null,
    val battery: Int? = null,
    val minutes: Int? = null,
    val count: Int? = null,
    val names: String? = null,
    val done: Int? = null,
    val total: Int? = null,
    val note: String? = null,
    val building: String? = null,
    val distance: Int? = null,
    val legs: String? = null,
    val legParts: String? = null,
    val cost: String? = null,
    val amount: String? = null,
    val percent: Int? = null,
    val rest: String? = null,
    val left: Int? = null,
    val leftSlices: Int? = null,
    val slices: Int? = null,
    val share: String? = null,
    val reason: String? = null,
    val tuitionReady: Boolean = false,
) {

    fun vars(): Map<String, String?> {
        val out = LinkedHashMap<String, String?>()
        fun add(key: String, value: String?) {
            val v = value?.trim()
            if (!v.isNullOrEmpty()) out[key] = v
        }
        add("course", course)
        add("room", room)
        add("time", time)
        add("method", method)
        add("allowed", allowed)
        add("attempts", attempts?.toString())
        add("retry", retry?.toString())
        add("week", week?.toString())
        add("day", day)
        add("battery", battery?.toString())
        add("minutes", minutes?.toString())
        add("count", count?.toString())
        add("names", names)
        add("done", done?.toString())
        add("total", total?.toString())
        add("note", note)
        add("building", building)
        add("distance", distance?.toString())
        add("legs", legs)
        add("legParts", legParts)
        add("cost", cost)
        add("amount", amount)
        add("percent", percent?.toString())
        add("rest", rest)
        add("left", left?.toString())
        add("leftSlices", leftSlices?.toString())
        add("slices", slices?.toString())
        add("share", share)
        add("reason", reason)
        if (tuitionReady) out[NotificationCatalog.VAR_TUITION_READY] = "1"
        return out
    }
}

/**
 * 当前这一轮的通知事实。窗口开始时写入，收口时 [reset]，避免上一节的教室漏到下一节。
 */
object NotifyFactsHolder {

    @Volatile
    var current: NotifyFacts = NotifyFacts()

    @Volatile
    var phase: String = edu.swun.aci.signer.Notifier.PHASE_NEXT

    fun reset() {
        current = NotifyFacts()
        phase = edu.swun.aci.signer.Notifier.PHASE_NEXT
    }
}

/** 学年学费是否真的由用户保存过。默认演示金额（例如 6000）不算。 */
object TuitionGate {
    fun ready(configured: Boolean, annualFee: Int): Boolean = configured && annualFee > 0
}
