package edu.swun.aci.signer

/**
 * 同步失败的**种类**：界面据此决定画什么（红字 / 琥珀提示 / 蓝色指引）。
 *
 * 为什么不能只有一句文案：三件事在用户那里的处置完全不同 ——
 *  - 密码错：必须回登录页重填，重填是**有效动作**；
 *  - 瑞数拦截（人机校验）：密码是对的，重填只会让用户改掉一个正确的密码；
 *  - 教务接口故障：与密码无关，等下一轮就好。
 *
 * 把它们压成同一条「同步失败」，用户就只能靠猜（CODING_STANDARDS 第 2 / 4 条）。
 * [wire] 是日志与界面共用的一份稳定口径，改名等于改契约。
 */
enum class LoginFailureKind(val wire: String) {
    /** CAS 明确拒绝：只有这一种配说「账号或密码错误」。 */
    WRONG_CREDENTIALS("wrong_credentials"),

    /** 本机没有保存凭据（首次登录 / 清过数据）。 */
    NO_CREDENTIAL("no_credential"),

    /** 密文解不开（换机 / Keystore 主密钥失效）。 */
    CREDENTIAL_CORRUPT("credential_corrupt"),

    /** 业务会话的旧票据没清干净，带着旧 CASTGC 重提会出错。 */
    COOKIE_RESIDUAL("cookie_residual"),

    /** 用户没开自动重登。 */
    AUTO_RELOGIN_OFF("auto_relogin_off"),

    /** 登录请求暂时没成功（弱网 / 超时）。 */
    TRANSIENT("transient"),

    /** 瑞数通行证没拿到：密码无辜，需要人机校验。 */
    RUSHI_BLOCKED("rushi_blocked"),

    /** 教务接口异常（非 200 / 非法 JSON）。 */
    API_ERROR("api_error"),

    /** 编排契约被破坏：OK 却走了 Failed。 */
    INTERNAL_INCONSISTENT("internal_inconsistent"),
}

/**
 * 同步失败 -> 界面上该显示什么、要不要用户重填密码（Slice 1 登录链路）。
 *
 * 为什么单独成一层：原型要求「密码错就红字『账号或密码错误』」，但同步失败有六种原因，
 * 把 [HealthState.SESSION_EXPIRED] 一律翻译成「密码错误」会让「瑞数拦截」「接口故障」
 * 的用户反复去改一个本来正确的密码。这里把「原因 -> 人话 + 是否重填」钉成一张表，
 * 界面只负责展示。
 *
 * [#126] 起把「一句话」拆成三段：**标题**（[title]）、**正文**（[message]）、
 * **下一步**（[hint]）。首页顶部只有一条横幅的位置，它需要一句 6 个字的标题就能
 * 分清「密码错了」和「教务抽风」；登录页则要把三行都写出来。
 */
data class LoginFailure(
    val kind: LoginFailureKind,
    /** 6 个字以内的短标题，给首页横幅 / 登录页顶部用。 */
    val title: String,
    /** 一句人话，解释发生了什么。 */
    val message: String,
    /** 下一步该做什么；不需要用户动手时给一句「等下一轮」。 */
    val hint: String,
    /** true = 需要用户回到登录页重填凭据；false = 留在原页提示，重填没用。 */
    val needsReentry: Boolean,
)

object LoginFailureMapper {

    fun of(outcome: MorningSyncOutcome.Failed): LoginFailure {
        val reason = outcome.sessionLossReason
        if (outcome.state == HealthState.SESSION_EXPIRED) {
            return when (reason) {
                SessionLossReason.CRED_REJECTED -> LoginFailure(
                    kind = LoginFailureKind.WRONG_CREDENTIALS,
                    title = "账号或密码错误",
                    message = "账号或密码错误",
                    hint = "核对学号与教务密码后重新输入；密码区分大小写。",
                    needsReentry = true,
                )
                SessionLossReason.NO_CREDENTIAL -> LoginFailure(
                    kind = LoginFailureKind.NO_CREDENTIAL,
                    title = "没有本机凭据",
                    message = "本机没有保存凭据，请重新登录",
                    hint = "用学号与教务密码登录一次，凭据只会加密保存在这台设备上。",
                    needsReentry = true,
                )
                SessionLossReason.CREDENTIAL_CORRUPT -> LoginFailure(
                    kind = LoginFailureKind.CREDENTIAL_CORRUPT,
                    title = "本机凭据失效",
                    message = "本机凭据已失效（换机或系统密钥变更），请重新登录",
                    hint = "这不是密码错误。重新保存一次凭据即可恢复自动重登。",
                    needsReentry = true,
                )
                SessionLossReason.COOKIE_RESIDUAL -> LoginFailure(
                    kind = LoginFailureKind.COOKIE_RESIDUAL,
                    title = "旧票据未清干净",
                    message = "旧登录信息没有清理干净，请重新登录一次",
                    hint = "重新登录会清掉残留的旧登录信息，不影响教务的安全验证。",
                    needsReentry = true,
                )
                SessionLossReason.AUTO_RELOGIN_OFF -> LoginFailure(
                    kind = LoginFailureKind.AUTO_RELOGIN_OFF,
                    title = "需要重新登录",
                    message = "登录已过期，请重新登录（这次会打开自动重登）",
                    hint = "登录成功后自动重登会默认打开，之后过期可以自动补一次。",
                    needsReentry = true,
                )
                SessionLossReason.TRANSIENT -> LoginFailure(
                    kind = LoginFailureKind.TRANSIENT,
                    title = "登录暂时没成功",
                    message = "登录请求暂时没成功，请检查网络后重试",
                    hint = "先确认网络能打开教务首页，再点一次登录；密码本身可能没问题。",
                    needsReentry = true,
                )
                null -> LoginFailure(
                    kind = LoginFailureKind.TRANSIENT,
                    title = "登录已失效",
                    message = "登录已失效，请重新登录",
                    hint = "未注明原因时按「暂时失败」处理，先重试一次。",
                    needsReentry = true,
                )
            }
        }
        return when (outcome.state) {
            HealthState.RUSHI_BLOCKED -> LoginFailure(
                kind = LoginFailureKind.RUSHI_BLOCKED,
                title = "需要人机校验",
                message = "教务要求人机校验：请点「打开教务官方登录页」走一次",
                hint = "这不是密码错误，不用改密码；在官方登录页完成校验后回来自动继续。",
                needsReentry = false,
            )
            HealthState.API_ERROR -> LoginFailure(
                kind = LoginFailureKind.API_ERROR,
                title = "教务接口异常",
                message = "教务接口返回异常，与你的密码无关，请稍后重试",
                hint = "先不用改密码，等一两分钟再试；一直失败说明教务侧在维护。",
                needsReentry = false,
            )
            // OK 却走到 Failed 是编排契约被破坏，显式说出来而不是装作没事。
            HealthState.OK -> LoginFailure(
                kind = LoginFailureKind.INTERNAL_INCONSISTENT,
                title = "同步结果异常",
                message = "同步结果异常（内部状态不一致），请稍后重试",
                hint = "这是客户端内部判定异常，与账号密码无关；复现请记下时间反馈。",
                needsReentry = false,
            )
            HealthState.SESSION_EXPIRED -> LoginFailure(
                kind = LoginFailureKind.TRANSIENT,
                title = "登录已失效",
                message = "登录已失效，请重新登录",
                hint = "重新登录一次即可恢复。",
                needsReentry = true,
            )
        }
    }

    /**
     * 同步过程中抛出的、没有被编排收成 [MorningSyncOutcome.Failed] 的异常。
     *
     * 这不是 CAS 拒绝。标红输入框等于让用户去改一个可能正确的密码；只写登录页
     * 文案、不写首页失败态，用户一返回横幅就没了。种类固定为 [LoginFailureKind.API_ERROR]，
     * 不要求重填。
     */
    fun unexpected(simpleName: String): LoginFailure {
        val name = simpleName.ifBlank { "Exception" }
        return LoginFailure(
            kind = LoginFailureKind.API_ERROR,
            title = "同步中断",
            message = "同步中断：" + name + "，请检查网络后重试",
            hint = "这不是密码错误，不用改密码。确认网络后再同步一次。",
            needsReentry = false,
        )
    }
}
