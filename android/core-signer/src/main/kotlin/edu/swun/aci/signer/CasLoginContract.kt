package edu.swun.aci.signer

/**
 * CAS 登录页契约。与 `cloud/login.py`（v0.0.3 / PR #67）逐条对齐。
 *
 * 这一份是「自动重登」唯一的判断依据，所以每个常量都要能回答：它错了会怎样？
 * 常量在这里而不只用一次，是因为**每个都要有真实读取点**：写了规矩却不参与执行的
 * 常量会让读者以为「有限重试已经实现」，而实际上一次都没重试。
 */
object CasLoginContract {

    /**
     * CAS 登录入口。
     *
     * 为什么 service 指向 `/jwmobile/auth/index` 而不是 `/jwmobile/index`
     * （2026-11-27 真机 22:18:37 实测 + `samples/jw/逆向分析报告.md:85`）：
     *  - `/jwmobile/index` 是静态 SPA 入口，不换票：CAS 重定向到 `/jwmobile/index?ticket=...` 后，
     *    后端接口仍直接回 `code=401`；
     *  - `/jwmobile/auth/index` 才是教务侧消费 CAS ticket 的端点，它验票后 302 到
     *    `/jwmobile/index?token=<JWT>` 并落 `Authorization` Cookie 与 `localStorage.EM_TOKEN`。
     */
    const val AUTH_CALLBACK_PATH: String = "/jwmobile/auth/"

    const val CAS_LOGIN_URL: String =
        "https://authserver.swun.edu.cn/authserver/login" +
            "?service=https%3A%2F%2Fktkq.swun.edu.cn%2Fjwmobile%2Fauth%2Findex"

    /**
     * 强制 CAS **展示**登录表单。
     *
     * 为什么需要 renew=true：CASTGC 的寿命（13~14 天）长于教务侧业务会话（#53 实测 < 9 小时）。
     * 于是会出现「CASTGC 还在 -> CAS 直接 302 跳回教务域 -> 教务 Authorization 已失效」
     * 的死循环：表单根本没渲染，填账密的地方都不存在。renew=true 让 CAS 忽略现有
     * 票据、重新要求凭据。
     */
    const val CAS_FORCE_LOGIN_URL: String = CAS_LOGIN_URL + "&renew=true"

    /** 提交按钮：CAS 页渲染完成的标志（没有它就别填表单）。 */
    const val SUBMIT_SELECTOR: String = "#login_submit"

    /** 用户名 / 密码输入框选择器。提交前要回读，所以必须与真实页面逐字一致。 */
    const val USERNAME_SELECTOR: String = "#username"
    const val PASSWORD_SELECTOR: String = "#password"

    /**
     * 登录失败提示。
     *
     * 我们这里**只认页面明确说「错」**这一种证据，不靠超时猜「凭据被拒」：
     * 超时可能是弱网，把弱网熔断成 cred_rejected 会让正确凭据被永久弃用。
     */
    const val ERROR_TIP_SELECTOR: String = "#showErrorTip"

    /**
     * 人机校验（验证码）选择器。
     *
     * **`#dllt` 绝不能出现在这张表里。** `dllt = generalLogin` 是正常登录表单固有的
     * 隐藏字段，提交后仍然留在页内。把它当「人机校验」的话，**每一次真实的自动重登**
     * 都会在提交后立刻熔断成 cred_rejected —— 而那份凭据其实完全正确。
     * 这是整份契约里代价最高的一条，单测里有专门一条断言钉住它。
     */
    val CAPTCHA_SELECTORS: List<String> = listOf(
        "#captchaImg",
        "#captcha",
        ".captcha",
        "#sliderCaptcha",
        "[id*=\"captcha\"]",
        "#smsCode",
        "#verifyCode",
        ".verify-code",
    )

    /**
     * 打开 CAS 页允许的瞬时失败次数（现场实测首开常 ERR_EMPTY_RESPONSE）。
     *
     * **这个常量真的被执行**：[edu.swun.aci.app.web.OffscreenWebViewProbe] 用它做
     * 有限重试，延迟用 [OPEN_RETRY_DELAY_MS]。
     */
    const val DEFAULT_MAX_OPEN_ATTEMPTS: Int = 6
    const val OPEN_RETRY_DELAY_MS: Long = 1_000L

    /** 提交后等跳转的上限；超时同样按「凭据没被接受」熔断，而不是无限等。 */
    const val SUBMIT_WAIT_MS: Long = 20_000L

    /** 登录后首页预热遇瞬时 rushi_blocked 的有限重开次数（ADR-0004）。 */
    const val MAX_WARMUP_RETRIES: Int = 2

    /** 凭据被拒的熔断原因串，写进 health / 通知。 */
    const val STOPPED_REASON_CRED_REJECTED: String = "cred_rejected"

    /** 页面契约破裂（表单缺失 / 填进去被框架回填清空）的熔断原因串。 */
    const val STOPPED_REASON_PAGE_CONTRACT_BROKEN: String = "page_contract_broken"

    /**
     * 自动重登最多只做**一次**表单提交。
     *
     * 依据 `cloud/login.py:722`：「以 renew=true 补做唯一一次受控表单提交；若首轮已提交过
     * 表单则绝不重试」。无限重试会把一次密码输错变成账号被锁。
     *
     * 同样有真实读取点：[edu.swun.aci.app.web.CasFormSubmitter] 以它为提交次数上限。
     */
    const val MAX_FORM_SUBMITS: Int = 1

    /** 页面是否出现了人机校验（出现了就不该盲目提交，直接判为需要人工）。 */
    fun hasCaptcha(presentSelectors: Collection<String>): Boolean =
        presentSelectors.any { it in CAPTCHA_SELECTORS }

    /** 页面是否明确报告了登录错误。 */
    fun hasErrorTip(errorTipText: String?): Boolean = !errorTipText.isNullOrBlank()

    /**
     * 这次「自动重登失败」是否算熔断（= 必须清凭据并停用自动重登）。
     *
     * 为什么把「页面契约破裂」也并进来：它与被拒、超时是**同一个处置**——不能重试、
     * 不能继续用这份凭据，必须先让人看一眼。分成两个出口的结果是同一类失败在
     * 不同代码路径上得到不同结论，正是双端漂移的典型形态。
     */
    fun isCircuitBreaker(reason: String?): Boolean =
        reason == STOPPED_REASON_CRED_REJECTED || reason == STOPPED_REASON_PAGE_CONTRACT_BROKEN

    /**
     * CAS 登录成功后的最终落地判定（纯函数）。
     *
     * 为什么只判 `JwcUrl.isJwcUrl` 还不够：CAS 先跳到 `/jwmobile/auth/index?ticket=...`，
     * 此时 `host` 已经是 `ktkq.swun.edu.cn`，但验票换 token 的二次跳转还没完成；
     * 立刻停等并发探针会撞上「`code=401`」或「瑞数二次导航」。必须等离开 [AUTH_CALLBACK_PATH]
     * 落到真正的业务入口后才算落地完成。
     */
    fun isLandingSettled(url: String?): Boolean {
        if (!JwcUrl.isJwcUrl(url)) return false
        return !WebDiagnostics.pathLabel(url).startsWith(AUTH_CALLBACK_PATH)
    }
}
