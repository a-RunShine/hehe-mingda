package edu.swun.aci.signer

/**
 * 一次「自动重登」的结果分类。
 *
 * 为什么不用布尔或健康四态：这里要区分的是**处置**，而处置比四态更细 --
 *  - [OK]：恢复成功，可以继续探活；
 *  - [CRED_REJECTED]：服务端明确拒绝（或要求人机校验）-> 告警 + **保留**本地加密凭据，
 *    本轮不再提交，由单轮 1 次的预算挡住紧循环；
 *  - [PAGE_CONTRACT_BROKEN]：CAS 表单缺失 / 填了被框架回填清空 / 提交后没跳回教务域
 *    -> 处置与 [CRED_REJECTED] **完全相同**（CODING_STANDARDS 第 2 条：同一类失败不许有两个结论）；
 *  - [COOKIE_RESIDUAL]：选择性清 Cookie 之后回读仍看到白名单名字 -> 显式失败，
 *    绝不静默当成功；
 *  - [NO_CREDENTIAL]：压根没存过凭据，提示用户先保存，不碰凭据；
 *  - [CREDENTIAL_CORRUPT]：密文读不出来（换机后主密钥失效）-> 高优告警并清掉废密文；
 *  - [NOT_READY]：离屏 WebView 还没建好，属于调用顺序问题，不是凭据问题。
 *
 * 2026-11-30 / `#91`：Android 侧取消了「被拒即持久化熔断 + 删密」。
 * [isCircuitBreaker] 仍保留 —— 它描述的是「这个结果不能重试」，`cloud/` 的 Python
 * 无人值守脚本与 :app 的既有调用点还依赖这条语义；Android 的 core 恢复链改为
 * 「不熔断、只告警」并用 [toSessionLossReason] 把处置讲清楚。
 */
enum class ReloginOutcome(val wire: String) {
    OK("ok"),
    CRED_REJECTED(CasLoginContract.STOPPED_REASON_CRED_REJECTED),
    PAGE_CONTRACT_BROKEN(CasLoginContract.STOPPED_REASON_PAGE_CONTRACT_BROKEN),
    COOKIE_RESIDUAL("cookie_residual"),
    NO_CREDENTIAL("no_credential"),
    CREDENTIAL_CORRUPT("credential_corrupt"),
    NOT_READY("not_ready"),
    ;

    /**
     * 是否是「不可重试」的失败。
     *
     * 名称沿用 `cloud/`（`login.py` 的 `EXIT_CRED_REJECTED` 熔断语义）与本枚举既有调用点。
     * **2026-11-30 / `#91` 起 Android 的恢复链不再据此清凭据或停用自动重登**，
     * 它只表示「这份结果不值得在同一次同步 / 同一个窗口里再试」。
     */
    val isCircuitBreaker: Boolean
        get() = this == CRED_REJECTED || this == PAGE_CONTRACT_BROKEN

    /** 映射到调用点真正要处置的会话丢失原因（CODING_STANDARDS 第 2 条）。 */
    fun toSessionLossReason(): SessionLossReason = when (this) {
        OK -> SessionLossReason.TRANSIENT
        CRED_REJECTED, PAGE_CONTRACT_BROKEN -> SessionLossReason.CRED_REJECTED
        COOKIE_RESIDUAL -> SessionLossReason.COOKIE_RESIDUAL
        NO_CREDENTIAL -> SessionLossReason.NO_CREDENTIAL
        CREDENTIAL_CORRUPT -> SessionLossReason.CREDENTIAL_CORRUPT
        NOT_READY -> SessionLossReason.TRANSIENT
    }

    /** 是否值得发高优（IMPORTANCE_HIGH）告警，而不是普通摘要。 */
    val needsAlert: Boolean
        get() = this != OK
}

/** 自动重登的完整结果。detail 一定已经过脱敏（由 [RedactedSummary.scrub] 保证）。 */
data class ReloginResult(
    val outcome: ReloginOutcome,
    val detail: String = "",
) {
    val ok: Boolean get() = outcome == ReloginOutcome.OK

    /** 是否熔断（清凭据 + 停用自动重登）。转发枚举的判据，调用点不必自己拼。 */
    val isCircuitBreaker: Boolean get() = outcome.isCircuitBreaker

    companion object {
        /** 恢复成功。**不要叫 `ok()`**：与实例属性 `ok` 同名会让调用点读起来像布尔判断。 */
        fun success(): ReloginResult = ReloginResult(ReloginOutcome.OK, "")
    }
}
