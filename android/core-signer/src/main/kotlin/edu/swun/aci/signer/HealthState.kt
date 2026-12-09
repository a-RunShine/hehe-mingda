package edu.swun.aci.signer

/**
 * 健康四态。与 `tools/signer.py`（v0.0.3 / PR #67）的 `HEALTH_*` 常量严格一一对应。
 *
 * 为什么必须是四态而不是布尔：CODING_STANDARDS 第 2 条 —— 失败原因不同，处置也不同。
 *  - [OK]：业务会话可用，继续正常值守。
 *  - [RUSHI_BLOCKED]：瑞数挑战未通过（412 / 空体 400 / fetch 崩溃）。**可重试**：
 *    同上下文 reload 预热最多 2 次。
 *  - [SESSION_EXPIRED]：业务会话失效（302/401/403、loginOutFlag=1、缺 usertype/xh）。
 *    重试一万次也一样，必须换凭据 / 重新登录。
 *  - [API_ERROR]：其余非 200 或异常 JSON。通常是服务端抽风，可等待下一轮。
 */
enum class HealthState(val wire: String) {
    OK("ok"),
    RUSHI_BLOCKED("rushi_blocked"),
    SESSION_EXPIRED("session_expired"),
    API_ERROR("api_error"),
    ;

    /** 是否需要人工介入（重新登录 / 换凭据）。 */
    val needsHuman: Boolean
        get() = this == SESSION_EXPIRED

    /** 是否值得同上下文重试（只有瑞数拦截属于瞬时故障）。 */
    val retryable: Boolean
        get() = this == RUSHI_BLOCKED
}
