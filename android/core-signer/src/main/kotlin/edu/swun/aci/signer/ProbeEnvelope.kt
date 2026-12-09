package edu.swun.aci.signer

/**
 * 桥接回调回来的**整包**（`{user: {...}, cal: {...}}`）的解释器。
 *
 * 为什么单独成一处：桥接回传的是两段同源 fetch 的结果，而旧实现只读 `user` 段，
 * `cal`（`schedule/school/time`）的结果被整个丢弃——于是「两条都探」只写在注释里。
 * 这里把「两段怎么合成一个健康结论」变成纯函数，JVM 单测直接断言，不需要真机。
 */
object ProbeEnvelope {

    /**
     * 从桥接回传的整包里取一个分段，组装成 [ProbeResponse]。
     *
     * 返回 `null` = 这个分段**缺失**（不是「探针失败」，是回传结构不对）。
     */
    fun segment(
        envelope: Map<String, Any?>?,
        name: String,
        requireUser: Boolean = false,
    ): ProbeResponse? {
        val raw = envelope?.get(name) as? Map<*, *> ?: return null
        val status = when (val value = raw["status"]) {
            is Number -> value.toInt()
            is String -> value.trim().toIntOrNull()
            else -> null
        }
        @Suppress("UNCHECKED_CAST")
        val json = raw["json"] as? Map<String, Any?>
        val text = raw["raw"] as? String
        val exc = (raw["exc"] as? String)?.takeIf { it.isNotEmpty() }
        return ProbeResponse(
            status = status,
            json = json,
            raw = text,
            exc = exc,
            requireUser = requireUser,
        )
    }

    /**
     * 两段合成一个健康结论。
     *
     * 判据（顺序即契约）：
     *  1. `user` 段缺失 → `api_error`（回传结构坏了，不是会话问题）；
     *  2. `user` 段不 OK → 用它的四态与 detail，并在 detail 里附上 `cal` 的形态；
     *  3. `user` OK 而 `cal` 段缺失 / 不 OK → 用 `cal` 的四态，detail 说明是 `cal` 出的问题；
     *  4. 两段都 OK → `ok`，detail 为空串。
     *
     * 为什么 user OK + cal 坏不能算健康：签到提交前必须知道周次上下文，
     * 「会话在但校历接口坏了」是必须报出来的异常，而不是静默放过。
     */
    fun combine(envelope: Map<String, Any?>, requireUser: Boolean = true): HealthResult {
        val user = segment(envelope, PageProbeScript.SEGMENT_USER, requireUser = requireUser)
            ?: return HealthResult(HealthState.API_ERROR, "探针回传缺少 user 段")
        val userResult = ProbeClassifier.classify(user)
        val cal = segment(envelope, PageProbeScript.SEGMENT_CAL)
        val calResult = cal?.let { ProbeClassifier.classify(it) }

        if (userResult.state != HealthState.OK) {
            val suffix = if (calResult == null) "cal=缺失" else "cal=" + calResult.state.wire
            return HealthResult(userResult.state, userResult.detail + "（" + suffix + "）")
        }
        if (calResult == null) {
            return HealthResult(HealthState.API_ERROR, "user 正常但探针回传缺少 cal 段")
        }
        if (calResult.state != HealthState.OK) {
            return HealthResult(
                calResult.state,
                "user 正常，但 cal=" + calResult.state.wire + "：" + calResult.detail,
            )
        }
        return HealthResult(HealthState.OK, "")
    }
}
